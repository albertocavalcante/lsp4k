package io.lsp4k.server

import io.jsonrpc4k.core.JsonRpcException
import io.jsonrpc4k.core.RequestId
import io.jsonrpc4k.core.ResponseError
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.lsp4k.protocol.DidOpenTextDocumentParams
import io.lsp4k.protocol.Either
import io.lsp4k.protocol.Hover
import io.lsp4k.protocol.HoverContents
import io.lsp4k.protocol.HoverParams
import io.lsp4k.protocol.InitializeResult
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.MarkupContent
import io.lsp4k.protocol.MarkupKind
import io.lsp4k.protocol.Position
import io.lsp4k.protocol.ServerCapabilities
import io.lsp4k.protocol.SetTraceParams
import io.lsp4k.protocol.TextDocumentIdentifier
import io.lsp4k.protocol.TextDocumentItem
import io.lsp4k.protocol.TraceValue
import io.lsp4k.protocol.WorkDoneProgressCancelParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

private class TraceTag(
    val value: String,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TraceTag>
}

class ServerInterceptorsTest {
    @Test
    fun `empty interceptor lists preserve handler instances without wrapping`() {
        val requestHandler = ServerRequestHandler { _, _ -> null }
        val notificationHandler = ServerNotificationHandler { _, _ -> }

        assertSame(requestHandler, emptyList<RequestInterceptor>().composeFor("custom/req", requestHandler))
        assertSame(notificationHandler, emptyList<NotificationInterceptor>().composeFor("custom/notif", notificationHandler))
    }

    @Test
    fun `request interceptors execute in onion order with RequestContext in scope`() =
        runTest {
            val events = mutableListOf<String>()
            val peer =
                startPeer(backgroundScope) {
                    interceptRequest { method, params, proceed ->
                        if (method == "custom/work") {
                            events += "i1-in:$method:$requestId:${this.method}"
                            val out = proceed(params)
                            events += "i1-out:$method"
                            out
                        } else {
                            proceed(params)
                        }
                    }
                    interceptRequest { method, params, proceed ->
                        if (method == "custom/work") {
                            events += "i2-in:$method:${client === server.client}"
                            val out = proceed(params)
                            events += "i2-out:$method"
                            out
                        } else {
                            proceed(params)
                        }
                    }
                    onRequest("custom/work") { _ ->
                        events += "handler:$requestId"
                        JsonPrimitive("ok")
                    }
                }

            peer.initialize().result()
            val id = RequestId.of("req-onion-1")
            peer.requestWithId(id, "custom/work").result() shouldBe JsonPrimitive("ok")

            events shouldBe
                listOf(
                    "i1-in:custom/work:req-onion-1:custom/work",
                    "i2-in:custom/work:true",
                    "handler:req-onion-1",
                    "i2-out:custom/work",
                    "i1-out:custom/work",
                )
            peer.server.close()
        }

    @Test
    fun `notification interceptors execute in onion order with HandlerContext in scope`() =
        runTest {
            val events = mutableListOf<String>()
            val peer =
                startPeer(backgroundScope) {
                    interceptNotification { method, params, proceed ->
                        if (method == LspMethods.TEXT_DOCUMENT_DID_OPEN) {
                            events += "i1-in:$method:${client === server.client}"
                            proceed(params)
                            events += "i1-out:$method"
                        } else {
                            proceed(params)
                        }
                    }
                    interceptNotification { method, params, proceed ->
                        if (method == LspMethods.TEXT_DOCUMENT_DID_OPEN) {
                            events += "i2-in:$method"
                            proceed(params)
                            events += "i2-out:$method"
                        } else {
                            proceed(params)
                        }
                    }
                    textDocument {
                        didOpen { params ->
                            events += "handler:${params.textDocument.uri}"
                        }
                    }
                }

            peer.initialize().result()
            peer.send(
                LspMethods.TEXT_DOCUMENT_DID_OPEN,
                DidOpenTextDocumentParams(TextDocumentItem("file:///onion.kt", "kotlin", 1, "fun a() {}")),
            )
            peer.sync()

            events shouldBe
                listOf(
                    "i1-in:${LspMethods.TEXT_DOCUMENT_DID_OPEN}:true",
                    "i2-in:${LspMethods.TEXT_DOCUMENT_DID_OPEN}",
                    "handler:file:///onion.kt",
                    "i2-out:${LspMethods.TEXT_DOCUMENT_DID_OPEN}",
                    "i1-out:${LspMethods.TEXT_DOCUMENT_DID_OPEN}",
                )
            peer.server.close()
        }

    @Test
    fun `withContext inside interceptors propagates coroutine context to downstream interceptors and handlers`() =
        runTest {
            val observed = mutableListOf<String>()
            val peer =
                startPeer(backgroundScope) {
                    interceptRequest { method, params, proceed ->
                        if (method == "custom/ctx") {
                            withContext(TraceTag("req-trace-42")) {
                                proceed(params)
                            }
                        } else {
                            proceed(params)
                        }
                    }
                    interceptRequest { method, params, proceed ->
                        if (method == "custom/ctx") {
                            observed += "req-i2:${currentCoroutineContext()[TraceTag]?.value}"
                        }
                        proceed(params)
                    }
                    onRequest("custom/ctx") { _ ->
                        val tag = currentCoroutineContext()[TraceTag]?.value
                        observed += "req-handler:$tag"
                        JsonPrimitive(tag ?: "missing")
                    }

                    interceptNotification { method, params, proceed ->
                        if (method == "custom/ctxNotif") {
                            withContext(TraceTag("notif-trace-99")) {
                                proceed(params)
                            }
                        } else {
                            proceed(params)
                        }
                    }
                    interceptNotification { method, params, proceed ->
                        if (method == "custom/ctxNotif") {
                            observed += "notif-i2:${currentCoroutineContext()[TraceTag]?.value}"
                        }
                        proceed(params)
                    }
                    onNotification("custom/ctxNotif") { _ ->
                        observed += "notif-handler:${currentCoroutineContext()[TraceTag]?.value}"
                    }
                }

            peer.initialize().result()
            peer.request("custom/ctx").result() shouldBe JsonPrimitive("req-trace-42")
            peer.notify("custom/ctxNotif", JsonObject(emptyMap()))
            peer.sync()

            observed shouldBe
                listOf(
                    "req-i2:req-trace-42",
                    "req-handler:req-trace-42",
                    "notif-i2:notif-trace-99",
                    "notif-handler:notif-trace-99",
                )
            peer.server.close()
        }

    @Test
    fun `short circuiting in request and notification interceptors skips downstream interceptors and handlers`() =
        runTest {
            var downstreamRan = false
            var handlerRan = false
            val peer =
                startPeer(backgroundScope) {
                    interceptRequest { method, params, proceed ->
                        if (method == "custom/short") {
                            JsonPrimitive("cached")
                        } else {
                            proceed(params)
                        }
                    }
                    interceptRequest { method, params, proceed ->
                        if (method == "custom/short") downstreamRan = true
                        proceed(params)
                    }
                    onRequest("custom/short") { _ ->
                        handlerRan = true
                        JsonPrimitive("live")
                    }

                    interceptNotification { method, params, proceed ->
                        if (method == "custom/drop") {
                            // Short-circuit by returning without calling proceed.
                            return@interceptNotification
                        }
                        proceed(params)
                    }
                    interceptNotification { method, params, proceed ->
                        if (method == "custom/drop") downstreamRan = true
                        proceed(params)
                    }
                    onNotification("custom/drop") { _ ->
                        handlerRan = true
                    }
                }

            peer.initialize().result()
            peer.request("custom/short").result() shouldBe JsonPrimitive("cached")
            peer.notify("custom/drop", JsonObject(emptyMap()))
            peer.sync()

            downstreamRan shouldBe false
            handlerRan shouldBe false
            peer.server.close()
        }

    @Test
    fun `interceptors can modify params and transform results for standard and custom handlers`() =
        runTest {
            val receivedUris = mutableListOf<String>()
            val peer =
                startPeer(backgroundScope) {
                    interceptRequest { method, params, proceed ->
                        when (method) {
                            LspMethods.TEXT_DOCUMENT_HOVER -> {
                                val rewritten =
                                    wire(HoverParams(TextDocumentIdentifier("file:///rewritten.kt"), Position(3, 4)))
                                val result = proceed(rewritten)
                                buildJsonObject {
                                    put("wrapped", true)
                                    put("original", result ?: JsonNull)
                                }
                            }
                            "custom/double" -> {
                                val n = params!!.jsonPrimitive.content.toInt()
                                val res = proceed(JsonPrimitive(n + 1))
                                JsonPrimitive(res!!.jsonPrimitive.content.toInt() * 10)
                            }
                            else -> proceed(params)
                        }
                    }
                    textDocument {
                        hover { params ->
                            receivedUris += "${params.textDocument.uri}@${params.position.line}:${params.position.character}"
                            Hover(HoverContents.Markup(MarkupContent(MarkupKind.PlainText, "ok")))
                        }
                        didOpen { params ->
                            receivedUris += "open:${params.textDocument.uri}"
                        }
                    }
                    onRequest("custom/double") { params ->
                        JsonPrimitive(params!!.jsonPrimitive.content.toInt() * 2)
                    }
                    interceptNotification { method, params, proceed ->
                        if (method == LspMethods.TEXT_DOCUMENT_DID_OPEN) {
                            val rewritten =
                                wire(
                                    DidOpenTextDocumentParams(
                                        TextDocumentItem("file:///patched.kt", "kotlin", 1, "patched"),
                                    ),
                                )
                            proceed(rewritten)
                        } else {
                            proceed(params)
                        }
                    }
                }

            peer.initialize().result()
            val hoverResp =
                peer
                    .request(
                        LspMethods.TEXT_DOCUMENT_HOVER,
                        wire(HoverParams(TextDocumentIdentifier("file:///original.kt"), Position(0, 0))),
                    ).result()
                    .jsonObject
            hoverResp["wrapped"] shouldBe JsonPrimitive(true)
            hoverResp["original"]!!.jsonObject["contents"]!!.jsonObject["value"] shouldBe JsonPrimitive("ok")

            // (5 + 1) * 2 * 10 = 120
            peer.request("custom/double", JsonPrimitive(5)).result() shouldBe JsonPrimitive(120)

            peer.send(
                LspMethods.TEXT_DOCUMENT_DID_OPEN,
                DidOpenTextDocumentParams(TextDocumentItem("file:///orig.kt", "kotlin", 1, "orig")),
            )
            peer.sync()

            receivedUris shouldBe listOf("file:///rewritten.kt@3:4", "open:file:///patched.kt")
            peer.server.close()
        }

    @Test
    fun `exceptions thrown in interceptors flow through error hooks and preserve JsonRpcException and cancellation`() =
        runTest {
            val requestErrors = mutableListOf<String>()
            val notificationErrors = Channel<Pair<String, String>>(Channel.UNLIMITED)
            val peer =
                startPeer(backgroundScope) {
                    onRequestError { method, _, error ->
                        requestErrors += "$method:${error.message}"
                        if (error is IllegalStateException) {
                            ResponseError(-32050, "mapped-interceptor-error")
                        } else {
                            null
                        }
                    }
                    onNotificationError { method, exception ->
                        notificationErrors.trySend(method to (exception.message ?: ""))
                    }
                    interceptRequest { method, params, proceed ->
                        when (method) {
                            "custom/boom" -> error("interceptor-secret")
                            "custom/rpcErr" -> throw JsonRpcException(ResponseError.CONTENT_MODIFIED, "stale")
                            "custom/cancel" -> throw CancellationException("cancelled-in-interceptor")
                            else -> proceed(params)
                        }
                    }
                    interceptNotification { method, params, proceed ->
                        if (method == "custom/notifBoom") {
                            require(false) { "notif-interceptor-boom" }
                        }
                        proceed(params)
                    }
                    onRequest("custom/boom") { JsonPrimitive("nope") }
                    onRequest("custom/rpcErr") { JsonPrimitive("nope") }
                    onRequest("custom/cancel") { JsonPrimitive("nope") }
                    onNotification("custom/notifBoom") { _ -> }
                    onRequest("custom/alive") { JsonPrimitive("yes") }
                }

            peer.initialize().result()

            val boom = peer.request("custom/boom")
            boom["error"]!!
                .jsonObject["code"]!!
                .jsonPrimitive.content
                .toInt() shouldBe -32050
            boom["error"]!!.jsonObject["message"]!!.jsonPrimitive.content shouldBe "mapped-interceptor-error"
            boom["error"]!!.jsonObject["message"]!!.jsonPrimitive.content shouldNotContain "interceptor-secret"

            val rpcErr = peer.request("custom/rpcErr")
            rpcErr.errorCode() shouldBe ResponseError.CONTENT_MODIFIED
            rpcErr["error"]!!.jsonObject["message"]!!.jsonPrimitive.content shouldBe "stale"

            val cancelled = peer.request("custom/cancel")
            cancelled.errorCode() shouldBe ResponseError.REQUEST_CANCELLED

            peer.notify("custom/notifBoom", JsonObject(emptyMap()))
            notificationErrors.receive() shouldBe ("custom/notifBoom" to "notif-interceptor-boom")

            requestErrors shouldBe listOf("custom/boom:interceptor-secret")
            peer.request("custom/alive").result() shouldBe JsonPrimitive("yes")
            peer.server.close()
        }

    @Test
    fun `lifecycle gating runs before interceptors and short circuiting initialize or shutdown preserves state`() =
        runTest {
            val interceptedRequests = mutableListOf<String>()
            val interceptedNotifications = mutableListOf<String>()
            var blockInit = true
            var blockShutdown = true
            var shutdownHookRuns = 0
            var exitCodeObserved: Int? = null

            val peer =
                startPeer(backgroundScope) {
                    interceptRequest { method, params, proceed ->
                        interceptedRequests += method
                        when {
                            method == LspMethods.INITIALIZE && blockInit -> {
                                buildJsonObject { put("shortCircuited", true) }
                            }
                            method == LspMethods.SHUTDOWN && blockShutdown -> {
                                JsonPrimitive("blocked-shutdown")
                            }
                            else -> proceed(params)
                        }
                    }
                    interceptNotification { method, params, proceed ->
                        interceptedNotifications += method
                        if (method == LspMethods.EXIT) {
                            error("exit must never reach notification interceptors")
                        }
                        proceed(params)
                    }
                    onInitialize { _ -> InitializeResult(capabilities = ServerCapabilities()) }
                    onShutdown { shutdownHookRuns++ }
                    onExit { code -> exitCodeObserved = code }
                    onRequest("custom/ping") { JsonPrimitive("pong") }
                    onNotification("custom/note") { _ -> }
                }

            // Before initialize: requests fail with ServerNotInitialized, notifications are dropped; interceptors do not run.
            peer.request("custom/ping").errorCode() shouldBe ResponseError.SERVER_NOT_INITIALIZED
            peer.notify("custom/note", JsonObject(emptyMap()))
            peer.sync()
            interceptedRequests shouldBe emptyList()
            interceptedNotifications shouldBe emptyList()

            // Short-circuiting initialize must NOT transition server to Initialized.
            val blockedInit = peer.request(LspMethods.INITIALIZE, wire(initializeParams()))
            blockedInit.result() shouldBe buildJsonObject { put("shortCircuited", true) }
            peer.server.state.value shouldBe ServerState.Uninitialized
            assertNull(peer.server.initializeParams)

            // Retry initialize with proceeding enabled: now server initializes.
            blockInit = false
            peer.initialize().result()
            peer.server.state.value shouldBe ServerState.Initialized
            peer.send(LspMethods.SET_TRACE, SetTraceParams(TraceValue.Verbose))
            peer.sync()
            peer.server.traceLevel shouldBe TraceValue.Verbose

            // Short-circuiting shutdown must NOT transition to ShutDown or invoke onShutdown.
            peer.request(LspMethods.SHUTDOWN).result() shouldBe JsonPrimitive("blocked-shutdown")
            peer.server.state.value shouldBe ServerState.Initialized
            shutdownHookRuns shouldBe 0
            peer.request("custom/ping").result() shouldBe JsonPrimitive("pong")

            // Allowing shutdown transitions to ShutDown and runs onShutdown.
            blockShutdown = false
            peer.request(LspMethods.SHUTDOWN).result() shouldBe JsonNull
            peer.server.state.value shouldBe ServerState.ShutDown
            shutdownHookRuns shouldBe 1

            // Post-shutdown requests/notifications are rejected/dropped before interceptors run.
            val countBeforePostShutdown = interceptedRequests.size
            val notifCountBeforePostShutdown = interceptedNotifications.size
            peer.request("custom/ping").errorCode() shouldBe ResponseError.INVALID_REQUEST
            peer.notify("custom/note", JsonObject(emptyMap()))
            peer.sync()
            interceptedRequests.size shouldBe countBeforePostShutdown
            interceptedNotifications.size shouldBe notifCountBeforePostShutdown

            // Exit bypasses notification interceptors and closes the session cleanly with code 0.
            peer.notify(LspMethods.EXIT)
            assertNull(peer.server.awaitTermination())
            exitCodeObserved shouldBe 0
            peer.server.exitCode shouldBe 0
            peer.server.state.value shouldBe ServerState.Exited

            interceptedNotifications shouldBe listOf(LspMethods.INITIALIZED, LspMethods.SET_TRACE)
        }

    @Test
    fun `throwing in request interceptor after initialize proceed leaves server uninitialized`() =
        runTest {
            var failAfterProceed = true
            val peer =
                startPeer(backgroundScope) {
                    interceptRequest { method, params, proceed ->
                        val result = proceed(params)
                        if (method == LspMethods.INITIALIZE && failAfterProceed) {
                            error("post-proceed failure")
                        }
                        result
                    }
                }

            val failed = peer.request(LspMethods.INITIALIZE, wire(initializeParams()))
            failed.errorCode() shouldBe ResponseError.INTERNAL_ERROR
            peer.server.state.value shouldBe ServerState.Uninitialized
            assertNull(peer.server.initializeParams)

            failAfterProceed = false
            peer.initialize().result()
            peer.server.state.value shouldBe ServerState.Initialized
            peer.server.close()
        }

    @Test
    fun `notification interceptors wrap registered workDoneProgressCancel handler`() =
        runTest {
            val events = mutableListOf<String>()
            val peer =
                startPeer(backgroundScope) {
                    interceptNotification { method, params, proceed ->
                        if (method == LspMethods.WINDOW_WORK_DONE_PROGRESS_CANCEL) {
                            events += "before"
                            proceed(params)
                            events += "after"
                        } else {
                            proceed(params)
                        }
                    }
                    window {
                        workDoneProgressCancel { params ->
                            events += "handler:${params.token.right}"
                        }
                    }
                }

            peer.initialize().result()
            peer.send(
                LspMethods.WINDOW_WORK_DONE_PROGRESS_CANCEL,
                WorkDoneProgressCancelParams(Either.right("tok-1")),
            )
            peer.sync()

            events shouldBe listOf("before", "handler:tok-1", "after")
            peer.server.close()
        }
}
