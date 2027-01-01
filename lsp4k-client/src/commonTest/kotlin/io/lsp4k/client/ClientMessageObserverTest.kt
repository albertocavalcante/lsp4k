package io.lsp4k.client

import io.jsonrpc4k.core.ConnectionHooks
import io.jsonrpc4k.core.JsonRpcException
import io.jsonrpc4k.core.Message
import io.jsonrpc4k.core.MessageDirection
import io.jsonrpc4k.core.MessageObserver
import io.jsonrpc4k.core.NotificationMessage
import io.jsonrpc4k.core.OutboundResourceLimits
import io.jsonrpc4k.core.RequestHandler
import io.jsonrpc4k.core.RequestMessage
import io.jsonrpc4k.core.ResponseError
import io.jsonrpc4k.core.ResponseMessage
import io.kotest.matchers.shouldBe
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.ShowDocumentResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

private data class ClientObservedEvent(
    val direction: MessageDirection,
    val message: Message,
)

class ClientMessageObserverTest {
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
        composed!!.onMessage(MessageDirection.Outbound, NotificationMessage("custom/ping"))
        events shouldBe listOf("first", "second")

        val cancelling =
            composeMessageObservers(
                listOf(
                    MessageObserver { _, _ -> throw CancellationException("cancelled") },
                    MessageObserver { _, _ -> events += "unreachable" },
                ),
            )
        assertFailsWith<CancellationException> {
            cancelling!!.onMessage(MessageDirection.Outbound, NotificationMessage("custom/ping"))
        }
        events shouldBe listOf("first", "second")
    }

    @Test
    fun `single observer sees inbound and outbound messages across standard custom and error calls`() =
        runTest {
            val observed = mutableListOf<ClientObservedEvent>()
            val peer = TestPeer(backgroundScope)
            peer.connection.onRequest("server/echo", RequestHandler { params -> params })
            peer.connection.onRequest(
                "server/fail",
                RequestHandler { throw JsonRpcException(ResponseError.INVALID_PARAMS, "bad") },
            )

            val client =
                languageClient {
                    onMessage { direction, message ->
                        observed += ClientObservedEvent(direction, message)
                    }
                    window {
                        showMessage { _ -> }
                        showDocument { ShowDocumentResult(success = true) }
                    }
                    onRequest("client/fail", RequestHandler { throw JsonRpcException(ResponseError.INTERNAL_ERROR, "nope") })
                }.start(peer.transport, backgroundScope)

            // Client -> Server request (success)
            client.server.request("server/echo", JsonPrimitive("hi")) shouldBe JsonPrimitive("hi")
            // Client -> Server request (error response inbound)
            assertFailsWith<JsonRpcException> {
                client.server.request("server/fail", null)
            }
            // Client -> Server notification
            client.server.notify("client/ping", JsonPrimitive(1))
            // Server -> Client standard notification and request
            peer.send(LspMethods.WINDOW_SHOW_MESSAGE, """{"type":3,"message":"hello"}""")
            peer.call(LspMethods.WINDOW_SHOW_DOCUMENT, """{"uri":"file:///a.kt"}""")
            // Server -> Client request failing (error response outbound)
            assertFailsWith<JsonRpcException> {
                peer.call("client/fail", null)
            }

            val sawOutEcho =
                observed.any {
                    it.direction == MessageDirection.Outbound &&
                        (it.message as? RequestMessage)?.method == "server/echo"
                }
            val sawInEchoResp =
                observed.any {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? ResponseMessage)?.result == JsonPrimitive("hi")
                }
            val sawInErrResp =
                observed.any {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? ResponseMessage)?.error?.code == ResponseError.INVALID_PARAMS
                }
            val sawOutNotif =
                observed.any {
                    it.direction == MessageDirection.Outbound &&
                        (it.message as? NotificationMessage)?.method == "client/ping"
                }
            val sawInShowMessage =
                observed.any {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? NotificationMessage)?.method == LspMethods.WINDOW_SHOW_MESSAGE
                }
            val sawInShowDocument =
                observed.any {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? RequestMessage)?.method == LspMethods.WINDOW_SHOW_DOCUMENT
                }
            val sawOutErrResp =
                observed.any {
                    it.direction == MessageDirection.Outbound &&
                        (it.message as? ResponseMessage)?.error?.code == ResponseError.INTERNAL_ERROR
                }

            sawOutEcho shouldBe true
            sawInEchoResp shouldBe true
            sawInErrResp shouldBe true
            sawOutNotif shouldBe true
            sawInShowMessage shouldBe true
            sawInShowDocument shouldBe true
            sawOutErrResp shouldBe true

            // Verify ordering: outbound server/echo request precedes its inbound response.
            val echoOutIdx =
                observed.indexOfFirst {
                    it.direction == MessageDirection.Outbound &&
                        (it.message as? RequestMessage)?.method == "server/echo"
                }
            val echoId = (observed[echoOutIdx].message as RequestMessage).id
            val echoInIdx =
                observed.indexOfFirst {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? ResponseMessage)?.id == echoId
                }
            (echoOutIdx in 0 until echoInIdx) shouldBe true

            client.close()
        }

    @Test
    fun `multiple observers fire in registration order and isolate exceptions`() =
        runTest {
            val trace = mutableListOf<String>()
            val peer = TestPeer(backgroundScope)
            peer.connection.onRequest("server/ping", RequestHandler { JsonPrimitive("pong") })

            val client =
                languageClient {
                    onMessage { direction, message ->
                        if (message is RequestMessage && message.method == "server/ping") {
                            trace += "obs1:$direction"
                            error("client observer 1 boom")
                        }
                    }
                    onMessage { direction, message ->
                        if (message is RequestMessage && message.method == "server/ping") {
                            trace += "obs2:$direction"
                        }
                    }
                    onMessage { direction, message ->
                        if (message is RequestMessage && message.method == "server/ping") {
                            trace += "obs3:$direction"
                        }
                    }
                }.start(peer.transport, backgroundScope)

            client.server.request("server/ping", null) shouldBe JsonPrimitive("pong")
            client.server.request("server/ping", null) shouldBe JsonPrimitive("pong")

            trace shouldBe
                listOf(
                    "obs1:Outbound",
                    "obs2:Outbound",
                    "obs3:Outbound",
                    "obs1:Outbound",
                    "obs2:Outbound",
                    "obs3:Outbound",
                )
            client.close()
        }

    @Test
    fun `message observers work with bounded outbound limits`() =
        runTest {
            val observed = mutableListOf<ClientObservedEvent>()
            val peer = TestPeer(backgroundScope)
            peer.connection.onRequest("server/echo", RequestHandler { params -> params })
            peer.connection.onRequest(LspMethods.SHUTDOWN, RequestHandler { null })

            val client =
                languageClient {
                    onMessage { direction, message ->
                        observed += ClientObservedEvent(direction, message)
                    }
                }.start(
                    transport = peer.transport,
                    scope = backgroundScope,
                    outboundLimits = outboundLimits(),
                )

            client.server.request("server/echo", JsonPrimitive("bounded")) shouldBe JsonPrimitive("bounded")
            client.shutdown()

            val sawOutReq =
                observed.any {
                    it.direction == MessageDirection.Outbound &&
                        (it.message as? RequestMessage)?.method == "server/echo"
                }
            val sawInResp =
                observed.any {
                    it.direction == MessageDirection.Inbound &&
                        (it.message as? ResponseMessage)?.result == JsonPrimitive("bounded")
                }
            val sawExit =
                observed.any {
                    it.direction == MessageDirection.Outbound &&
                        (it.message as? NotificationMessage)?.method == LspMethods.EXIT
                }

            sawOutReq shouldBe true
            sawInResp shouldBe true
            sawExit shouldBe true
        }
}
