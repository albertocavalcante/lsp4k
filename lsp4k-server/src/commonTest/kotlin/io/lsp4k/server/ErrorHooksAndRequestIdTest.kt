package io.lsp4k.server

import io.jsonrpc4k.core.JsonRpcException
import io.jsonrpc4k.core.RequestId
import io.jsonrpc4k.core.ResponseError
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.lsp4k.protocol.CompletionItem
import io.lsp4k.protocol.CompletionParams
import io.lsp4k.protocol.CompletionResult
import io.lsp4k.protocol.DidOpenTextDocumentParams
import io.lsp4k.protocol.HoverParams
import io.lsp4k.protocol.InitializeResult
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.Position
import io.lsp4k.protocol.ServerCapabilities
import io.lsp4k.protocol.TextDocumentIdentifier
import io.lsp4k.protocol.TextDocumentItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test

private class DomainFailure(
    message: String,
    val errorCode: Int,
) : IllegalStateException(message)

class ErrorHooksAndRequestIdTest {
    @Test
    fun `onRequestError maps domain exception to custom ResponseError`() =
        runTest {
            var observedMethod: String? = null
            var observedId: RequestId? = null
            var observedError: Throwable? = null
            val peer =
                startPeer(backgroundScope) {
                    onRequestError { method, id, error ->
                        observedMethod = method
                        observedId = id
                        observedError = error
                        if (error is DomainFailure) {
                            ResponseError(
                                code = error.errorCode,
                                message = "Domain error: ${error.message}",
                                data = buildJsonObject { put("origin", "domain") },
                            )
                        } else {
                            null
                        }
                    }
                    textDocument {
                        hover { throw DomainFailure("symbol missing", -32042) }
                    }
                }
            peer.initialize()

            val hoverId = RequestId.of("hover-err-1")
            val response =
                peer.requestWithId(
                    hoverId,
                    LspMethods.TEXT_DOCUMENT_HOVER,
                    wire(HoverParams(TextDocumentIdentifier("file:///a.kt"), Position(0, 0))),
                )

            val error = response["error"]!!.jsonObject
            error["code"]!!.jsonPrimitive.content.toInt() shouldBe -32042
            error["message"]!!.jsonPrimitive.content shouldBe "Domain error: symbol missing"
            error["data"] shouldBe buildJsonObject { put("origin", "domain") }
            observedMethod shouldBe LspMethods.TEXT_DOCUMENT_HOVER
            observedId shouldBe hoverId
            (observedError is DomainFailure) shouldBe true
            peer.server.close()
        }

    @Test
    fun `onRequestError returning null falls back to internal error without leaking message`() =
        runTest {
            var hookInvoked = false
            val peer =
                startPeer(backgroundScope) {
                    onRequestError { _, _, _ ->
                        hookInvoked = true
                        null
                    }
                    onRequest("custom/secretFailure") { _ ->
                        error("super-secret-database-password")
                    }
                }
            peer.initialize()

            val response = peer.request("custom/secretFailure")

            hookInvoked shouldBe true
            val error = response["error"]!!.jsonObject
            error["code"]!!.jsonPrimitive.content.toInt() shouldBe ResponseError.INTERNAL_ERROR
            error["message"]!!.jsonPrimitive.content shouldNotContain "super-secret-database-password"
            peer.server.close()
        }

    @Test
    fun `onRequestError throwing an exception falls back safely to internal error`() =
        runTest {
            val peer =
                startPeer(backgroundScope) {
                    onRequestError { _, _, _ ->
                        error("hook-exploded-secret")
                    }
                    onRequest("custom/fail") { _ ->
                        error("handler-exploded-secret")
                    }
                    onRequest("custom/ok") { _ -> JsonPrimitive("alive") }
                }
            peer.initialize()

            val failed = peer.request("custom/fail")
            val error = failed["error"]!!.jsonObject
            error["code"]!!.jsonPrimitive.content.toInt() shouldBe ResponseError.INTERNAL_ERROR
            error["message"]!!.jsonPrimitive.content shouldNotContain "hook-exploded-secret"
            error["message"]!!.jsonPrimitive.content shouldNotContain "handler-exploded-secret"

            peer.request("custom/ok").result() shouldBe JsonPrimitive("alive")
            peer.server.close()
        }

    @Test
    fun `JsonRpcException thrown by handler bypasses onRequestError`() =
        runTest {
            var hookInvoked = false
            val peer =
                startPeer(backgroundScope) {
                    onRequestError { _, _, _ ->
                        hookInvoked = true
                        ResponseError(-32099, "should not be used")
                    }
                    textDocument {
                        hover {
                            throw JsonRpcException(
                                code = ResponseError.CONTENT_MODIFIED,
                                message = "Document changed",
                                data = JsonPrimitive("v2"),
                            )
                        }
                    }
                }
            peer.initialize()

            val response =
                peer.request(
                    LspMethods.TEXT_DOCUMENT_HOVER,
                    wire(HoverParams(TextDocumentIdentifier("file:///a.kt"), Position(0, 0))),
                )

            hookInvoked shouldBe false
            val error = response["error"]!!.jsonObject
            error["code"]!!.jsonPrimitive.content.toInt() shouldBe ResponseError.CONTENT_MODIFIED
            error["message"]!!.jsonPrimitive.content shouldBe "Document changed"
            error["data"] shouldBe JsonPrimitive("v2")
            peer.server.close()
        }

    @Test
    fun `cancelRequest and CancellationException bypass onRequestError`() =
        runTest {
            var hookInvoked = false
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val peer =
                startPeer(backgroundScope) {
                    onRequestError { _, _, _ ->
                        hookInvoked = true
                        ResponseError(-32099, "should not be used")
                    }
                    onRequest("custom/slow") { _ ->
                        started.complete(Unit)
                        gate.await()
                        JsonPrimitive("done")
                    }
                    onRequest("custom/throwCancel") { _ ->
                        throw CancellationException("caller cancelled")
                    }
                }
            peer.initialize()

            val (slowId, slowResponse) = peer.begin("custom/slow")
            started.await()
            peer.cancel(slowId)
            slowResponse.await().errorCode() shouldBe ResponseError.REQUEST_CANCELLED

            val thrownCancel = peer.request("custom/throwCancel")
            thrownCancel.errorCode() shouldBe ResponseError.REQUEST_CANCELLED

            hookInvoked shouldBe false
            peer.server.close()
        }

    @Test
    fun `onNotificationError receives uncaught exceptions from standard and custom notifications`() =
        runTest {
            val captured = Channel<Pair<String, String>>(Channel.UNLIMITED)
            val peer =
                startPeer(backgroundScope) {
                    onNotificationError { method, exception ->
                        captured.trySend(method to (exception.message ?: ""))
                    }
                    textDocument {
                        didOpen { _ -> error("didOpen failed") }
                    }
                    onNotification("custom/notify") { _ ->
                        throw IllegalArgumentException("custom notify failed")
                    }
                    onRequest("custom/ping") { _ -> JsonPrimitive("pong") }
                }
            peer.initialize()

            peer.send(
                LspMethods.TEXT_DOCUMENT_DID_OPEN,
                DidOpenTextDocumentParams(
                    TextDocumentItem(
                        uri = "file:///a.kt",
                        languageId = "kotlin",
                        version = 1,
                        text = "fun main() {}",
                    ),
                ),
            )
            peer.notify("custom/notify", JsonObject(emptyMap()))

            captured.receive() shouldBe (LspMethods.TEXT_DOCUMENT_DID_OPEN to "didOpen failed")
            captured.receive() shouldBe ("custom/notify" to "custom notify failed")
            peer.request("custom/ping").result() shouldBe JsonPrimitive("pong")
            peer.server.close()
        }

    @Test
    fun `RequestContext requestId matches numeric and string IDs across all request kinds`() =
        runTest {
            val observed = mutableListOf<Pair<String, RequestId>>()
            val peer =
                startPeer(backgroundScope) {
                    onInitialize { _ ->
                        observed += method to requestId
                        InitializeResult(capabilities = ServerCapabilities())
                    }
                    textDocument {
                        hover { _ ->
                            observed += method to requestId
                            null
                        }
                        completion { _ ->
                            observed += method to requestId
                            CompletionResult.Items(listOf(CompletionItem("foo")))
                        }
                    }
                    onRequest("custom/echoId") { _ ->
                        observed += method to requestId
                        JsonPrimitive(requestId.toString())
                    }
                    onShutdown {
                        observed += method to requestId
                    }
                }

            val initId = RequestId.of("init-req-1")
            peer.requestWithId(initId, LspMethods.INITIALIZE, wire(initializeParams())).result()
            peer.notify(LspMethods.INITIALIZED, JsonObject(emptyMap()))

            val hoverNumericId = RequestId.of(42L)
            peer
                .requestWithId(
                    hoverNumericId,
                    LspMethods.TEXT_DOCUMENT_HOVER,
                    wire(HoverParams(TextDocumentIdentifier("file:///a.kt"), Position(0, 0))),
                ).result()

            val hoverStringId = RequestId.of("hover-str-2")
            peer
                .requestWithId(
                    hoverStringId,
                    LspMethods.TEXT_DOCUMENT_HOVER,
                    wire(HoverParams(TextDocumentIdentifier("file:///a.kt"), Position(0, 1))),
                ).result()

            val completionId = RequestId.of("comp-str-3")
            peer
                .requestWithId(
                    completionId,
                    LspMethods.TEXT_DOCUMENT_COMPLETION,
                    wire(CompletionParams(TextDocumentIdentifier("file:///a.kt"), Position(0, 2))),
                ).result()

            val customNumericId = RequestId.of(777L)
            peer.requestWithId(customNumericId, "custom/echoId").result() shouldBe JsonPrimitive("777")

            val customStringId = RequestId.of("custom-req-4")
            peer.requestWithId(customStringId, "custom/echoId").result() shouldBe JsonPrimitive("custom-req-4")

            val shutdownId = RequestId.of(999L)
            peer.requestWithId(shutdownId, LspMethods.SHUTDOWN).result()

            observed shouldBe
                listOf(
                    LspMethods.INITIALIZE to initId,
                    LspMethods.TEXT_DOCUMENT_HOVER to hoverNumericId,
                    LspMethods.TEXT_DOCUMENT_HOVER to hoverStringId,
                    LspMethods.TEXT_DOCUMENT_COMPLETION to completionId,
                    "custom/echoId" to customNumericId,
                    "custom/echoId" to customStringId,
                    LspMethods.SHUTDOWN to shutdownId,
                )
            peer.server.close()
        }

    @Test
    fun `RequestContext requestId stays isolated across concurrent numeric and string requests`() =
        runTest {
            val entered = Channel<RequestId>(Channel.UNLIMITED)
            val release = CompletableDeferred<Unit>()
            val peer =
                startPeer(backgroundScope) {
                    onRequest("custom/concurrent") { _ ->
                        val myId = requestId
                        entered.send(myId)
                        release.await()
                        buildJsonObject {
                            put(
                                "kind",
                                when (myId) {
                                    is RequestId.NumberId -> "number"
                                    is RequestId.StringId -> "string"
                                },
                            )
                            put("value", myId.toString())
                        }
                    }
                }
            peer.initialize()

            val ids =
                listOf(
                    RequestId.of(101L),
                    RequestId.of("alpha"),
                    RequestId.of(202L),
                    RequestId.of("beta"),
                )
            val responses = ids.map { id -> id to peer.beginWithId(id, "custom/concurrent") }
            repeat(ids.size) { entered.receive() }
            release.complete(Unit)

            for ((id, deferred) in responses) {
                val result = deferred.await().result().jsonObject
                val expectedKind = if (id is RequestId.NumberId) "number" else "string"
                result["kind"]!!.jsonPrimitive.content shouldBe expectedKind
                result["value"]!!.jsonPrimitive.content shouldBe id.toString()
            }
            peer.server.close()
        }
}
