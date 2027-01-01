package io.lsp4k.server

import io.jsonrpc4k.core.BoundedDispatchPolicy
import io.jsonrpc4k.core.InboundResourceLimits
import io.jsonrpc4k.core.JsonRpcCodec
import io.jsonrpc4k.core.JsonRpcMessageDecoder
import io.jsonrpc4k.core.JsonRpcProtocolException
import io.jsonrpc4k.core.Message
import io.jsonrpc4k.core.NotificationMessage
import io.jsonrpc4k.core.OutboundResourceLimits
import io.jsonrpc4k.core.Payload
import io.jsonrpc4k.core.RequestId
import io.jsonrpc4k.core.RequestMessage
import io.jsonrpc4k.core.ResponseMessage
import io.jsonrpc4k.transport.Transport
import io.lsp4k.protocol.InitializeParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class OutboundResourceLimitsTest {
    private fun standardOutboundLimits(
        maxFrameWireBytes: Int = 512,
        maxRetainedWireBytes: Int = 2048,
        maxOutstandingFrames: Int = 8,
        controlReserveFrames: Int = 4,
    ): OutboundResourceLimits =
        OutboundResourceLimits(
            maxFrameWireBytes = maxFrameWireBytes,
            maxRetainedWireBytes = maxRetainedWireBytes,
            maxOutstandingFrames = maxOutstandingFrames,
            maxPendingProducers = 8,
            controlReserveBytes = 512,
            controlReserveFrames = controlReserveFrames,
            maxNodes = 1024,
            maxJsonNesting = 32,
        )

    @Test
    fun `server with outbound limits only handles normal requests and notifications`() =
        runTest {
            val parent = SupervisorJob()
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val peer = ClientPeer(scope)
            try {
                peer.server =
                    languageServer {
                        onRequest("test/echo") { params -> params }
                    }.start(
                        transport = peer.transport,
                        scope = scope,
                        inboundLimits = null,
                        outboundLimits = standardOutboundLimits(),
                    )
                peer.initialize()

                val response = peer.request("test/echo", json("""{"ok":true}"""))
                assertEquals(json("""{"ok":true}"""), response.result())

                peer.server.client.notify("test/ping", json("""{"seq":1}"""))
                assertMessage(peer.notifications.receive(), "test/ping", """{"seq":1}""")

                peer.server.close()
                assertNull(withTimeout(1.seconds) { peer.server.awaitTermination() })
                assertTrue(parent.isActive)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `server with both inbound and outbound limits enforces both`() =
        runTest {
            val parent = SupervisorJob()
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ControlledTransport()
            val inboundLimits =
                InboundResourceLimits(
                    maxFrameBodyBytes = 256,
                    maxJsonNesting = 16,
                    maxApplicationBodyBytes = 512,
                )
            val outboundLimits = standardOutboundLimits(maxFrameWireBytes = 256, maxRetainedWireBytes = 512)
            try {
                val server =
                    languageServer {
                        onRequest("test/echo") { params -> params }
                    }.start(
                        transport = transport,
                        scope = scope,
                        inboundLimits = inboundLimits,
                        outboundLimits = outboundLimits,
                    )
                initializeOver(transport)

                val smallRequest = RequestMessage(RequestId.of(2), "test/echo", json("""{"v":"ok"}"""))
                transport.inbound.send(JsonRpcCodec.Default.encode(smallRequest))
                val reply = decodeSingleFrame(withTimeout(1.seconds) { transport.sent.receive() }) as ResponseMessage
                assertEquals(RequestId.of(2), reply.id)
                assertEquals(json("""{"v":"ok"}"""), reply.result)

                assertFailsWith<JsonRpcProtocolException> {
                    server.client.notify("test/huge", JsonPrimitive("x".repeat(400)))
                }

                val oversizedInbound = RequestMessage(RequestId.of(3), "test/echo", JsonPrimitive("y".repeat(400)))
                transport.inbound.send(JsonRpcCodec.Default.encode(oversizedInbound))
                val terminal = withTimeout(1.seconds) { server.awaitTermination() }
                assertIs<JsonRpcProtocolException>(terminal)
                assertTrue(parent.isActive)
                assertFalse(transport.closed)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `oversized outbound notification fails caller without killing session or parent scope`() =
        runTest {
            val parent = SupervisorJob()
            val sibling = SupervisorJob(parent)
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val peer = ClientPeer(scope)
            try {
                peer.server =
                    languageServer {
                        onRequest("test/ping") { JsonPrimitive("pong") }
                    }.start(
                        transport = peer.transport,
                        scope = scope,
                        outboundLimits = standardOutboundLimits(maxFrameWireBytes = 256, maxRetainedWireBytes = 512),
                    )
                peer.initialize()

                assertFailsWith<JsonRpcProtocolException> {
                    peer.server.client.notify("test/big", JsonPrimitive("a".repeat(400)))
                }

                val response = peer.request("test/ping")
                assertEquals(JsonPrimitive("pong"), response.result())
                assertTrue(parent.isActive)
                assertTrue(sibling.isActive)

                peer.server.close()
                assertNull(withTimeout(1.seconds) { peer.server.awaitTermination() })
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `oversized outbound response propagates failure through awaitTermination without cancelling parent`() =
        runTest {
            val parent = SupervisorJob()
            val sibling = SupervisorJob(parent)
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ControlledTransport()
            try {
                val server =
                    languageServer {
                        onRequest("test/huge") { JsonPrimitive("z".repeat(400)) }
                    }.start(
                        transport = transport,
                        scope = scope,
                        outboundLimits = standardOutboundLimits(maxFrameWireBytes = 256, maxRetainedWireBytes = 512),
                    )
                initializeOver(transport)

                transport.inbound.send(JsonRpcCodec.Default.encode(RequestMessage(RequestId.of(2), "test/huge")))
                val terminal = withTimeout(1.seconds) { server.awaitTermination() }
                assertIs<JsonRpcProtocolException>(terminal)
                assertTrue(parent.isActive)
                assertTrue(sibling.isActive)
                assertFalse(transport.closed)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `backpressure pauses outbound sends until transport drains and resumes cleanly`() =
        runTest {
            val parent = SupervisorJob()
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ControlledTransport()
            try {
                val server =
                    languageServer {}.start(
                        transport = transport,
                        scope = scope,
                        outboundLimits =
                            standardOutboundLimits(
                                maxFrameWireBytes = 256,
                                maxRetainedWireBytes = 512,
                                maxOutstandingFrames = 1,
                            ),
                    )
                initializeOver(transport)

                transport.pauseNextSend()
                val first = async { server.client.notify("test/one", JsonPrimitive(1)) }
                withTimeout(1.seconds) { transport.sendPaused.await() }
                withTimeout(1.seconds) { first.await() }

                val second = async { server.client.notify("test/two", JsonPrimitive(2)) }
                runCurrent()
                assertFalse(second.isCompleted)

                transport.resumeSend()
                withTimeout(1.seconds) { second.await() }

                val frameOne = decodeSingleFrame(withTimeout(1.seconds) { transport.sent.receive() }) as NotificationMessage
                val frameTwo = decodeSingleFrame(withTimeout(1.seconds) { transport.sent.receive() }) as NotificationMessage
                assertEquals("test/one", frameOne.method)
                assertEquals("test/two", frameTwo.method)

                server.close()
                assertNull(withTimeout(1.seconds) { server.awaitTermination() })
                assertTrue(parent.isActive)
                assertFalse(transport.closed)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `control reserve exhaustion propagates terminal failure without cancelling parent or closing transport`() =
        runTest {
            val parent = SupervisorJob()
            val sibling = SupervisorJob(parent)
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ControlledTransport()
            val firstEntered = CompletableDeferred<Unit>()
            val secondEntered = CompletableDeferred<Unit>()
            val holdHandlers = CompletableDeferred<Unit>()
            try {
                val server =
                    languageServer {
                        onRequest("test/block") { params ->
                            if (params == JsonPrimitive(1)) firstEntered.complete(Unit) else secondEntered.complete(Unit)
                            holdHandlers.await()
                            JsonPrimitive("done")
                        }
                    }.start(
                        transport = transport,
                        scope = scope,
                        policy = BoundedDispatchPolicy(maxConcurrentRequests = 2, maxQueuedMessages = 4),
                        outboundLimits =
                            standardOutboundLimits(
                                maxFrameWireBytes = 256,
                                maxRetainedWireBytes = 512,
                                maxOutstandingFrames = 2,
                                controlReserveFrames = 1,
                            ),
                    )
                initializeOver(transport)

                transport.inbound.send(JsonRpcCodec.Default.encode(RequestMessage(RequestId.of(10), "test/block", JsonPrimitive(1))))
                transport.inbound.send(JsonRpcCodec.Default.encode(RequestMessage(RequestId.of(11), "test/block", JsonPrimitive(2))))
                withTimeout(1.seconds) { firstEntered.await() }
                withTimeout(1.seconds) { secondEntered.await() }

                transport.pauseNextSend()
                transport.inbound.send(
                    JsonRpcCodec.Default.encode(
                        NotificationMessage("\$/cancelRequest", buildJsonObject { put("id", 10) }),
                    ),
                )
                withTimeout(1.seconds) { transport.sendPaused.await() }

                transport.inbound.send(
                    JsonRpcCodec.Default.encode(
                        NotificationMessage("\$/cancelRequest", buildJsonObject { put("id", 11) }),
                    ),
                )
                val terminal = withTimeout(1.seconds) { server.awaitTermination() }
                assertNotNull(terminal)
                assertIs<IllegalStateException>(terminal)
                assertTrue(terminal.message?.contains("control", ignoreCase = true) == true, "Unexpected cause: $terminal")
                assertTrue(parent.isActive)
                assertTrue(sibling.isActive)
                assertFalse(transport.closed)
            } finally {
                holdHandlers.complete(Unit)
                parent.cancel()
            }
        }

    @Test
    fun `collector send failure with outbound limits propagates cause without cancelling parent`() =
        runTest {
            val parent = SupervisorJob()
            val sibling = SupervisorJob(parent)
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val failure = IllegalStateException("transport write failed")
            val transport = ControlledTransport()
            try {
                val server =
                    languageServer {}.start(
                        transport = transport,
                        scope = scope,
                        outboundLimits = standardOutboundLimits(),
                    )
                initializeOver(transport)

                transport.failNextSend = failure
                server.client.notify("test/trigger", JsonPrimitive(1))
                val terminal = withTimeout(1.seconds) { server.awaitTermination() }
                assertTrue(generateSequence(terminal) { it.cause }.take(8).any { it === failure })
                assertTrue(parent.isActive)
                assertTrue(sibling.isActive)
                assertFalse(transport.closed)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `retained byte backpressure pauses outbound sends until transport drains`() =
        runTest {
            val parent = SupervisorJob()
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ControlledTransport()
            val payload = JsonPrimitive("p".repeat(120))
            try {
                val server =
                    languageServer {}.start(
                        transport = transport,
                        scope = scope,
                        outboundLimits =
                            standardOutboundLimits(
                                maxFrameWireBytes = 256,
                                maxRetainedWireBytes = 256,
                                maxOutstandingFrames = 4,
                            ),
                    )
                initializeOver(transport)

                transport.pauseNextSend()
                val first = async { server.client.notify("test/one", payload) }
                withTimeout(1.seconds) { transport.sendPaused.await() }
                withTimeout(1.seconds) { first.await() }

                val second = async { server.client.notify("test/two", payload) }
                runCurrent()
                assertFalse(second.isCompleted)

                transport.resumeSend()
                withTimeout(1.seconds) { second.await() }

                val frameOne = decodeSingleFrame(withTimeout(1.seconds) { transport.sent.receive() }) as NotificationMessage
                val frameTwo = decodeSingleFrame(withTimeout(1.seconds) { transport.sent.receive() }) as NotificationMessage
                assertEquals("test/one", frameOne.method)
                assertEquals("test/two", frameTwo.method)

                server.close()
                assertNull(withTimeout(1.seconds) { server.awaitTermination() })
                assertTrue(parent.isActive)
                assertFalse(transport.closed)
            } finally {
                parent.cancel()
            }
        }

    private suspend fun initializeOver(transport: ControlledTransport) {
        val initParams = testJson.encodeToJsonElement(InitializeParams.serializer(), initializeParams())
        transport.inbound.send(JsonRpcCodec.Default.encode(RequestMessage(RequestId.of(1), "initialize", initParams)))
        val initResponse = decodeSingleFrame(withTimeout(1.seconds) { transport.sent.receive() }) as ResponseMessage
        assertEquals(RequestId.of(1), initResponse.id)
        assertNull(initResponse.error)
        transport.inbound.send(JsonRpcCodec.Default.encode(NotificationMessage("initialized", json("{}"))))
    }
}

private class ControlledTransport : Transport {
    val inbound = Channel<ByteArray>(Channel.UNLIMITED)
    val sent = Channel<ByteArray>(Channel.UNLIMITED)
    var sendPaused = CompletableDeferred<Unit>()
        private set
    private var releaseSend: CompletableDeferred<Unit>? = null
    var failNextSend: Throwable? = null
    var closed = false

    override val incoming: Flow<ByteArray> = inbound.receiveAsFlow()
    override val isConnected: Boolean get() = !closed

    fun pauseNextSend() {
        sendPaused = CompletableDeferred()
        releaseSend = CompletableDeferred()
    }

    fun resumeSend() {
        releaseSend?.complete(Unit)
        releaseSend = null
    }

    override suspend fun send(data: ByteArray) {
        failNextSend?.let { failure ->
            failNextSend = null
            throw failure
        }
        val gate = releaseSend
        if (gate != null) {
            sendPaused.complete(Unit)
            gate.await()
        }
        sent.send(data)
    }

    override suspend fun close() {
        closed = true
    }
}

private fun decodeSingleFrame(data: ByteArray): Message = (JsonRpcMessageDecoder().feed(data).single() as Payload.Single).message
