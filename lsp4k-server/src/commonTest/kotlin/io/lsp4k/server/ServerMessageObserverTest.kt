package io.lsp4k.server

import io.jsonrpc4k.core.ConnectionHooks
import io.jsonrpc4k.core.JsonRpcException
import io.jsonrpc4k.core.Message
import io.jsonrpc4k.core.MessageDirection
import io.jsonrpc4k.core.MessageObserver
import io.jsonrpc4k.core.NotificationMessage
import io.jsonrpc4k.core.OutboundResourceLimits
import io.jsonrpc4k.core.RequestId
import io.jsonrpc4k.core.RequestMessage
import io.jsonrpc4k.core.ResponseError
import io.jsonrpc4k.core.ResponseMessage
import io.kotest.matchers.shouldBe
import io.lsp4k.protocol.DidOpenTextDocumentParams
import io.lsp4k.protocol.Hover
import io.lsp4k.protocol.HoverContents
import io.lsp4k.protocol.HoverParams
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.MarkupContent
import io.lsp4k.protocol.MarkupKind
import io.lsp4k.protocol.Position
import io.lsp4k.protocol.TextDocumentIdentifier
import io.lsp4k.protocol.TextDocumentItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

private data class ObservedWireEvent(
    val direction: MessageDirection,
    val message: Message,
)

class ServerMessageObserverTest {
    private fun outboundLimits(): OutboundResourceLimits =
        OutboundResourceLimits(
            maxFrameWireBytes = 4096,
            maxRetainedWireBytes = 16384,
            maxOutstandingFrames = 16,
            maxPendingProducers = 8,
            controlReserveBytes = 1024,
            controlReserveFrames = 4,
            maxNodes = 1024,
            maxJsonNesting = 32,
        )

    @Test
    fun `composeMessageObservers handles empty single and multiple observers`() {
        assertNull(composeMessageObservers(emptyList()))
        assertSame(ConnectionHooks.None, buildConnectionHooks(null, null, emptyList()))

        val single = MessageObserver { _, _ -> }
        assertSame(single, composeMessageObservers(listOf(single)))

        val events = mutableListOf<String>()
        val composed =
            composeMessageObservers(
                listOf(
                    MessageObserver { _, _ ->
                        events += "first"
                        error("observer failure")
                    },
                    MessageObserver { _, _ -> events += "second" },
                ),
            )
        composed!!.onMessage(MessageDirection.Inbound, NotificationMessage("custom/ping"))
        events shouldBe listOf("first", "second")

        val cancelling =
            composeMessageObservers(
                listOf(
                    MessageObserver { _, _ -> throw CancellationException("cancelled") },
                    MessageObserver { _, _ -> events += "unreachable" },
                ),
            )
        assertFailsWith<CancellationException> {
            cancelling!!.onMessage(MessageDirection.Inbound, NotificationMessage("custom/ping"))
        }
        events shouldBe listOf("first", "second")
    }

    @Test
    fun `single observer sees inbound and outbound messages across standard custom and error calls`() =
        runTest {
            val observed = mutableListOf<ObservedWireEvent>()
            val peer =
                startPeer(backgroundScope) {
                    onMessage { direction, message ->
                        observed += ObservedWireEvent(direction, message)
                    }
                    textDocument {
                        didOpen { _ -> }
                        hover { Hover(HoverContents.Markup(MarkupContent(MarkupKind.PlainText, "doc"))) }
                    }
                    onRequest("custom/echo") { params -> params }
                    onRequest("custom/fail") {
                        throw JsonRpcException(ResponseError.INVALID_PARAMS, "bad param")
                    }
                }

            peer.initialize().result()
            peer.send(
                LspMethods.TEXT_DOCUMENT_DID_OPEN,
                DidOpenTextDocumentParams(TextDocumentItem("file:///a.kt", "kotlin", 1, "val x = 1")),
            )
            peer
                .request(
                    LspMethods.TEXT_DOCUMENT_HOVER,
                    wire(HoverParams(TextDocumentIdentifier("file:///a.kt"), Position(0, 0))),
                ).result()
            peer.request("custom/echo", JsonPrimitive("hello")).result() shouldBe JsonPrimitive("hello")
            peer.request("custom/fail").errorCode() shouldBe ResponseError.INVALID_PARAMS
            peer.server.client.notify("server/ping", JsonPrimitive(7))
            peer.notifications.receive()
            peer.sync()

            val summary =
                observed.map { event ->
                    when (val msg = event.message) {
                        is RequestMessage -> "${event.direction}:REQ:${msg.method}"
                        is NotificationMessage -> "${event.direction}:NOTIF:${msg.method}"
                        is ResponseMessage -> "${event.direction}:RESP:${if (msg.error != null) "ERR" else "OK"}"
                    }
                }

            summary.contains("Inbound:REQ:${LspMethods.INITIALIZE}") shouldBe true
            summary.contains("Outbound:RESP:OK") shouldBe true
            summary.contains("Inbound:NOTIF:${LspMethods.INITIALIZED}") shouldBe true
            summary.contains("Inbound:NOTIF:${LspMethods.TEXT_DOCUMENT_DID_OPEN}") shouldBe true
            summary.contains("Inbound:REQ:${LspMethods.TEXT_DOCUMENT_HOVER}") shouldBe true
            summary.contains("Inbound:REQ:custom/echo") shouldBe true
            summary.contains("Inbound:REQ:custom/fail") shouldBe true
            summary.contains("Outbound:RESP:ERR") shouldBe true
            summary.contains("Outbound:NOTIF:server/ping") shouldBe true

            // Verify relative order for request -> response on custom/echo and custom/fail.
            val echoReqIndex =
                observed.indexOfFirst {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? RequestMessage)?.method == "custom/echo"
                }
            val echoId = (observed[echoReqIndex].message as RequestMessage).id
            val echoRespIndex =
                observed.indexOfFirst {
                    it.direction == MessageDirection.Outbound &&
                        (it.message as? ResponseMessage)?.id == echoId
                }
            (echoReqIndex in 0 until echoRespIndex) shouldBe true

            val failReqIndex =
                observed.indexOfFirst {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? RequestMessage)?.method == "custom/fail"
                }
            val failId = (observed[failReqIndex].message as RequestMessage).id
            val failRespIndex =
                observed.indexOfFirst {
                    val resp = it.message as? ResponseMessage
                    it.direction == MessageDirection.Outbound &&
                        resp?.id == failId &&
                        resp.error?.code == ResponseError.INVALID_PARAMS
                }
            (failReqIndex in 0 until failRespIndex) shouldBe true

            peer.server.close()
        }

    @Test
    fun `multiple observers fire in registration order and isolate exceptions`() =
        runTest {
            val trace = mutableListOf<String>()
            val peer =
                startPeer(backgroundScope) {
                    onMessage { direction, message ->
                        if (message is RequestMessage && message.method == "custom/ping") {
                            trace += "obs1:$direction"
                            error("observer 1 boom")
                        }
                    }
                    onMessage { direction, message ->
                        if (message is RequestMessage && message.method == "custom/ping") {
                            trace += "obs2:$direction"
                        }
                    }
                    onMessage { direction, message ->
                        if (message is RequestMessage && message.method == "custom/ping") {
                            trace += "obs3:$direction"
                        }
                    }
                    onRequest("custom/ping") { JsonPrimitive("pong") }
                }

            peer.initialize().result()
            peer.request("custom/ping").result() shouldBe JsonPrimitive("pong")
            peer.request("custom/ping").result() shouldBe JsonPrimitive("pong")

            trace shouldBe
                listOf(
                    "obs1:Inbound",
                    "obs2:Inbound",
                    "obs3:Inbound",
                    "obs1:Inbound",
                    "obs2:Inbound",
                    "obs3:Inbound",
                )
            peer.server.close()
        }

    @Test
    fun `message observers work with bounded outbound limits`() =
        runTest {
            val observed = mutableListOf<ObservedWireEvent>()
            val peer = ClientPeer(backgroundScope)
            peer.server =
                languageServer {
                    onMessage { direction, message ->
                        observed += ObservedWireEvent(direction, message)
                    }
                    onRequest("custom/echo") { params -> params }
                }.start(
                    transport = peer.transport,
                    scope = backgroundScope,
                    outboundLimits = outboundLimits(),
                )

            peer.initialize().result()
            val reqId = RequestId.of("bounded-1")
            peer.requestWithId(reqId, "custom/echo", JsonPrimitive("ok")).result() shouldBe JsonPrimitive("ok")
            peer.server.client.notify("server/hello", JsonPrimitive(1))
            peer.notifications.receive()
            peer.sync()

            val sawReq =
                observed.any {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? RequestMessage)?.id == reqId
                }
            val sawResp =
                observed.any {
                    val resp = it.message as? ResponseMessage
                    it.direction == MessageDirection.Outbound &&
                        resp?.id == reqId &&
                        resp.result == JsonPrimitive("ok")
                }
            val sawNotif =
                observed.any {
                    it.direction == MessageDirection.Outbound &&
                        (it.message as? NotificationMessage)?.method == "server/hello"
                }

            sawReq shouldBe true
            sawResp shouldBe true
            sawNotif shouldBe true
            peer.server.close()
        }
}
