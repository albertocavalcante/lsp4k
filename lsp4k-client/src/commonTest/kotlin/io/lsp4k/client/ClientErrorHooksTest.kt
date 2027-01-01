package io.lsp4k.client

import io.jsonrpc4k.core.JsonRpcException
import io.jsonrpc4k.core.NotificationHandler
import io.jsonrpc4k.core.RequestHandler
import io.jsonrpc4k.core.RequestId
import io.jsonrpc4k.core.ResponseError
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.lsp4k.protocol.LspMethods
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertFailsWith

private class ClientDomainFailure(
    message: String,
    val errorCode: Int,
) : IllegalStateException(message)

class ClientErrorHooksTest {
    @Test
    fun `onRequestError maps domain exception on server to client request`() =
        runTest {
            var observedMethod: String? = null
            var observedId: RequestId? = null
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onRequestError { method, id, error ->
                        observedMethod = method
                        observedId = id
                        if (error is ClientDomainFailure) {
                            ResponseError(
                                code = error.errorCode,
                                message = "Client domain error: ${error.message}",
                                data = buildJsonObject { put("source", "client") },
                            )
                        } else {
                            null
                        }
                    }
                    window {
                        showDocument { throw ClientDomainFailure("cannot open URI", -32055) }
                    }
                }.start(peer.transport, backgroundScope)

            val failure =
                assertFailsWith<JsonRpcException> {
                    peer.call(LspMethods.WINDOW_SHOW_DOCUMENT, """{"uri":"file:///a.kt"}""")
                }

            failure.code shouldBe -32055
            failure.message shouldBe "Client domain error: cannot open URI"
            failure.data shouldBe buildJsonObject { put("source", "client") }
            observedMethod shouldBe LspMethods.WINDOW_SHOW_DOCUMENT
            (observedId is RequestId.NumberId) shouldBe true
            client.close()
        }

    @Test
    fun `onRequestError returning null falls back to internal error without leaking message`() =
        runTest {
            var hookInvoked = false
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onRequestError { _, _, _ ->
                        hookInvoked = true
                        null
                    }
                    onRequest(
                        "client/secret",
                        RequestHandler { error("top-secret-client-token") },
                    )
                }.start(peer.transport, backgroundScope)

            val failure =
                assertFailsWith<JsonRpcException> {
                    peer.call("client/secret", null)
                }

            hookInvoked shouldBe true
            failure.code shouldBe ResponseError.INTERNAL_ERROR
            failure.message shouldNotContain "top-secret-client-token"
            client.close()
        }

    @Test
    fun `onRequestError throwing an exception falls back safely to internal error`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onRequestError { _, _, _ ->
                        error("client-hook-secret")
                    }
                    onRequest(
                        "client/fail",
                        RequestHandler { error("client-handler-secret") },
                    )
                    onRequest(
                        "client/ping",
                        RequestHandler { JsonPrimitive("pong") },
                    )
                }.start(peer.transport, backgroundScope)

            val failure =
                assertFailsWith<JsonRpcException> {
                    peer.call("client/fail", null)
                }
            failure.code shouldBe ResponseError.INTERNAL_ERROR
            failure.message shouldNotContain "client-hook-secret"
            failure.message shouldNotContain "client-handler-secret"

            peer.call("client/ping", null) shouldBe JsonPrimitive("pong")
            client.close()
        }

    @Test
    fun `JsonRpcException thrown by client request handler bypasses onRequestError`() =
        runTest {
            var hookInvoked = false
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onRequestError { _, _, _ ->
                        hookInvoked = true
                        ResponseError(-32099, "should not be used")
                    }
                    window {
                        showDocument {
                            throw JsonRpcException(
                                code = ResponseError.INVALID_PARAMS,
                                message = "Bad URI",
                                data = JsonPrimitive("bad"),
                            )
                        }
                    }
                }.start(peer.transport, backgroundScope)

            val failure =
                assertFailsWith<JsonRpcException> {
                    peer.call(LspMethods.WINDOW_SHOW_DOCUMENT, """{"uri":"file:///a.kt"}""")
                }

            hookInvoked shouldBe false
            failure.code shouldBe ResponseError.INVALID_PARAMS
            failure.message shouldBe "Bad URI"
            failure.data shouldBe JsonPrimitive("bad")
            client.close()
        }

    @Test
    fun `onNotificationError receives uncaught exceptions from standard and custom notification handlers`() =
        runTest {
            val captured = Channel<Pair<String, String>>(Channel.UNLIMITED)
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onNotificationError { method, exception ->
                        captured.trySend(method to (exception.message ?: ""))
                    }
                    window {
                        showMessage { _ -> error("showMessage failed") }
                    }
                    onNotification(
                        "custom/clientNotify",
                        NotificationHandler { throw IllegalStateException("custom client notify failed") },
                    )
                    onRequest(
                        "client/ping",
                        RequestHandler { JsonPrimitive("ok") },
                    )
                }.start(peer.transport, backgroundScope)

            peer.send(LspMethods.WINDOW_SHOW_MESSAGE, """{"type":3,"message":"hi"}""")
            peer.send("custom/clientNotify", """{}""")

            captured.receive() shouldBe (LspMethods.WINDOW_SHOW_MESSAGE to "showMessage failed")
            captured.receive() shouldBe ("custom/clientNotify" to "custom client notify failed")
            peer.call("client/ping", null) shouldBe JsonPrimitive("ok")
            client.close()
        }
}
