package io.lsp4k.client

import io.jsonrpc4k.core.BoundedDispatchPolicy
import io.jsonrpc4k.core.InboundResourceLimits
import io.jsonrpc4k.core.JsonRpcCodec
import io.jsonrpc4k.core.JsonRpcMessageDecoder
import io.jsonrpc4k.core.JsonRpcProtocolException
import io.jsonrpc4k.core.Message
import io.jsonrpc4k.core.NotificationMessage
import io.jsonrpc4k.core.OutboundResourceLimits
import io.jsonrpc4k.core.Payload
import io.jsonrpc4k.core.RequestHandler
import io.jsonrpc4k.core.RequestId
import io.jsonrpc4k.core.RequestMessage
import io.jsonrpc4k.core.ResponseMessage
import io.jsonrpc4k.transport.Transport
import io.lsp4k.protocol.LspMethods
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
    fun `client with outbound limits rejects oversized request and stays healthy`() =
        runTest {
            val parent = SupervisorJob()
            val sibling = SupervisorJob(parent)
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val peer = TestPeer(scope)
            peer.connection.onRequest("test/echo", RequestHandler { params -> params })
            peer.connection.onRequest(LspMethods.SHUTDOWN, RequestHandler { null })
            try {
                val client =
                    languageClient {}.start(
                        transport = peer.transport,
                        scope = scope,
                        inboundLimits = null,
                        outboundLimits = standardOutboundLimits(maxFrameWireBytes = 256, maxRetainedWireBytes = 512),
                    )

                assertFailsWith<JsonRpcProtocolException> {
                    client.server.request("test/echo", JsonPrimitive("x".repeat(400)))
                }

                val ok = withTimeout(1.seconds) { client.server.request("test/echo", JsonPrimitive("small")) }
                assertEquals(JsonPrimitive("small"), ok)

                withTimeout(1.seconds) { client.shutdown() }
                assertNull(withTimeout(1.seconds) { client.awaitTermination() })
                assertTrue(parent.isActive)
                assertTrue(sibling.isActive)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `client with both inbound and outbound limits enforces both`() =
        runTest {
            val parent = SupervisorJob()
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ClientControlledTransport()
            val inboundLimits =
                InboundResourceLimits(
                    maxFrameBodyBytes = 256,
                    maxJsonNesting = 16,
                    maxApplicationBodyBytes = 512,
                )
            val outboundLimits = standardOutboundLimits(maxFrameWireBytes = 256, maxRetainedWireBytes = 512)
            try {
                val client =
                    languageClient {}.start(
                        transport = transport,
                        scope = scope,
                        inboundLimits = inboundLimits,
                        outboundLimits = outboundLimits,
                    )

                assertFailsWith<JsonRpcProtocolException> {
                    client.server.request("test/huge", JsonPrimitive("a".repeat(400)))
                }

                val oversizedInbound = NotificationMessage("window/logMessage", JsonPrimitive("b".repeat(400)))
                transport.inbound.send(JsonRpcCodec.Default.encode(oversizedInbound))
                val terminal = withTimeout(1.seconds) { client.awaitTermination() }
                assertIs<JsonRpcProtocolException>(terminal)
                assertTrue(parent.isActive)
                assertFalse(transport.closed)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `client backpressure resumes once transport drains and shuts down cleanly`() =
        runTest {
            val parent = SupervisorJob()
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ClientControlledTransport(autoAnswerShutdown = true)
            try {
                val client =
                    languageClient {}.start(
                        transport = transport,
                        scope = scope,
                        inboundLimits = null,
                        outboundLimits =
                            standardOutboundLimits(
                                maxFrameWireBytes = 256,
                                maxRetainedWireBytes = 512,
                                maxOutstandingFrames = 1,
                            ),
                    )

                transport.pauseNextSend()
                val first = async { client.server.notify("test/one", JsonPrimitive(1)) }
                withTimeout(1.seconds) { transport.sendPaused.await() }
                withTimeout(1.seconds) { first.await() }

                val second = async { client.server.notify("test/two", JsonPrimitive(2)) }
                runCurrent()
                assertFalse(second.isCompleted)

                transport.resumeSend()
                withTimeout(1.seconds) { second.await() }

                val firstFrame = decodeClientFrame(withTimeout(1.seconds) { transport.sent.receive() }) as NotificationMessage
                val secondFrame = decodeClientFrame(withTimeout(1.seconds) { transport.sent.receive() }) as NotificationMessage
                assertEquals("test/one", firstFrame.method)
                assertEquals("test/two", secondFrame.method)

                withTimeout(1.seconds) { client.shutdown() }
                assertNull(withTimeout(1.seconds) { client.awaitTermination() })
                assertTrue(parent.isActive)
                assertFalse(transport.closed)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `client control reserve exhaustion propagates terminal failure without cancelling parent`() =
        runTest {
            val parent = SupervisorJob()
            val sibling = SupervisorJob(parent)
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ClientControlledTransport()
            val firstEntered = CompletableDeferred<Unit>()
            val secondEntered = CompletableDeferred<Unit>()
            val holdHandlers = CompletableDeferred<Unit>()
            try {
                val client =
                    languageClient {
                        onRequest("server/block") { params ->
                            if (params == JsonPrimitive(1)) firstEntered.complete(Unit) else secondEntered.complete(Unit)
                            holdHandlers.await()
                            JsonPrimitive("done")
                        }
                    }.start(
                        transport = transport,
                        scope = scope,
                        policy = BoundedDispatchPolicy(maxConcurrentRequests = 2, maxQueuedMessages = 4),
                        inboundLimits = null,
                        outboundLimits =
                            standardOutboundLimits(
                                maxFrameWireBytes = 256,
                                maxRetainedWireBytes = 512,
                                maxOutstandingFrames = 2,
                                controlReserveFrames = 1,
                            ),
                    )

                transport.inbound.send(JsonRpcCodec.Default.encode(RequestMessage(RequestId.of(10), "server/block", JsonPrimitive(1))))
                transport.inbound.send(JsonRpcCodec.Default.encode(RequestMessage(RequestId.of(11), "server/block", JsonPrimitive(2))))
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
                val terminal = withTimeout(1.seconds) { client.awaitTermination() }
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
    fun `oversized outbound response propagates failure through awaitTermination without cancelling parent`() =
        runTest {
            val parent = SupervisorJob()
            val sibling = SupervisorJob(parent)
            val scope = CoroutineScope(parent + StandardTestDispatcher(testScheduler))
            val transport = ClientControlledTransport()
            try {
                val client =
                    languageClient {
                        onRequest("server/huge") { JsonPrimitive("z".repeat(400)) }
                    }.start(
                        transport = transport,
                        scope = scope,
                        outboundLimits = standardOutboundLimits(maxFrameWireBytes = 256, maxRetainedWireBytes = 512),
                    )

                transport.inbound.send(JsonRpcCodec.Default.encode(RequestMessage(RequestId.of(2), "server/huge")))
                val terminal = withTimeout(1.seconds) { client.awaitTermination() }
                assertIs<JsonRpcProtocolException>(terminal)
                assertTrue(parent.isActive)
                assertTrue(sibling.isActive)
                assertFalse(transport.closed)
            } finally {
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
            val transport = ClientControlledTransport()
            try {
                val client =
                    languageClient {}.start(
                        transport = transport,
                        scope = scope,
                        outboundLimits = standardOutboundLimits(),
                    )

                transport.failNextSend = failure
                client.server.notify("test/trigger", JsonPrimitive(1))
                val terminal = withTimeout(1.seconds) { client.awaitTermination() }
                assertTrue(generateSequence(terminal) { it.cause }.take(8).any { it === failure })
                assertTrue(parent.isActive)
                assertTrue(sibling.isActive)
                assertFalse(transport.closed)
            } finally {
                parent.cancel()
            }
        }
}

private class ClientControlledTransport(
    private val autoAnswerShutdown: Boolean = false,
) : Transport {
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
        if (autoAnswerShutdown) {
            val decoded = decodeClientFrame(data)
            if (decoded is RequestMessage && decoded.method == LspMethods.SHUTDOWN) {
                inbound.send(JsonRpcCodec.Default.encode(ResponseMessage.success(decoded.id, null)))
                return
            }
        }
        sent.send(data)
    }

    override suspend fun close() {
        closed = true
    }
}

private fun decodeClientFrame(data: ByteArray): Message = (JsonRpcMessageDecoder().feed(data).single() as Payload.Single).message
