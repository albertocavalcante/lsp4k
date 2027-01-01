package io.lsp4k.client

import io.jsonrpc4k.core.JsonRpcCodec
import io.lsp4k.protocol.Either
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.ProgressParams
import io.lsp4k.protocol.ProgressToken
import io.lsp4k.protocol.WorkDoneProgressBegin
import io.lsp4k.protocol.WorkDoneProgressEnd
import io.lsp4k.protocol.WorkDoneProgressReport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

class ProgressStreamsTest {
    private val token: ProgressToken = Either.right("work")

    @Test
    fun `work done flow yields begin report end and then completes`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            val client = languageClient {}.start(peer.transport, backgroundScope)
            val updates = mutableListOf<WorkDoneUpdate>()
            val collector =
                launch(start = CoroutineStart.UNDISPATCHED) { client.progress.workDone(token).toList(updates) }

            peer.send(LspMethods.PROGRESS, """{"token":"other","value":{"kind":"begin","title":"ignored"}}""")
            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"begin","title":"Index","percentage":0}}""")
            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"report","message":"half","percentage":50}}""")
            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"end","message":"done"}}""")
            collector.join()

            assertEquals(
                listOf(
                    WorkDoneUpdate.Begin(WorkDoneProgressBegin(title = "Index", percentage = 0)),
                    WorkDoneUpdate.Report(WorkDoneProgressReport(message = "half", percentage = 50)),
                    WorkDoneUpdate.End(WorkDoneProgressEnd(message = "done")),
                ),
                updates,
            )
            client.close()
        }

    @Test
    fun `partial results are decoded and keyed by integer token`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            val client = languageClient {}.start(peer.transport, backgroundScope)
            val intToken: ProgressToken = Either.left(7)
            val batches =
                async(start = CoroutineStart.UNDISPATCHED) {
                    client.progress
                        .partialResults<List<String>>(intToken)
                        .take(2)
                        .toList()
                }

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":["wrong"]}""")
            peer.send(LspMethods.PROGRESS, """{"token":7,"value":["a","b"]}""")
            peer.send(LspMethods.PROGRESS, """{"token":7,"value":["c"]}""")

            assertEquals(listOf(listOf("a", "b"), listOf("c")), batches.await())
            client.close()
        }

    @Test
    fun `all streams every token and values stays raw`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            val client = languageClient {}.start(peer.transport, backgroundScope)
            val first = async(start = CoroutineStart.UNDISPATCHED) { client.progress.all.first() }
            val raw = async(start = CoroutineStart.UNDISPATCHED) { client.progress.values(token).first() }

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"x":1}}""")

            assertEquals(token, first.await().token)
            assertEquals(Json.parseToJsonElement("""{"x":1}"""), raw.await())
            client.close()
        }

    @Test
    fun `an unknown work done kind fails the flow`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            val client = languageClient {}.start(peer.transport, backgroundScope)
            val outcome =
                async(start = CoroutineStart.UNDISPATCHED) { runCatching { client.progress.workDone(token).first() } }

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"bogus"}}""")

            assertIs<SerializationException>(outcome.await().exceptionOrNull())
            client.close()
        }

    @Test
    fun `early work done begin report and end before subscription are replayed and complete`() =
        runTest {
            val received = Channel<Unit>(Channel.UNLIMITED)
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onProgress { received.send(Unit) }
                }.start(peer.transport, backgroundScope)

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"begin","title":"Index","percentage":0}}""")
            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"report","message":"half","percentage":50}}""")
            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"end","message":"done"}}""")
            repeat(3) { withTimeout(5.seconds) { received.receive() } }

            val updates = withTimeout(5.seconds) { client.progress.workDone(token).toList() }

            assertEquals(
                listOf(
                    WorkDoneUpdate.Begin(WorkDoneProgressBegin(title = "Index", percentage = 0)),
                    WorkDoneUpdate.Report(WorkDoneProgressReport(message = "half", percentage = 50)),
                    WorkDoneUpdate.End(WorkDoneProgressEnd(message = "done")),
                ),
                updates,
            )
            client.close()
        }

    @Test
    fun `early work done begin before subscription followed by live report and end arrives in order`() =
        runTest {
            val received = Channel<Unit>(Channel.UNLIMITED)
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onProgress { received.send(Unit) }
                }.start(peer.transport, backgroundScope)

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"begin","title":"Index","percentage":0}}""")
            withTimeout(5.seconds) { received.receive() }

            val updates = mutableListOf<WorkDoneUpdate>()
            val collector =
                launch(start = CoroutineStart.UNDISPATCHED) { client.progress.workDone(token).toList(updates) }

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"report","message":"half","percentage":50}}""")
            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"end","message":"done"}}""")
            withTimeout(5.seconds) { collector.join() }

            assertEquals(
                listOf(
                    WorkDoneUpdate.Begin(WorkDoneProgressBegin(title = "Index", percentage = 0)),
                    WorkDoneUpdate.Report(WorkDoneProgressReport(message = "half", percentage = 50)),
                    WorkDoneUpdate.End(WorkDoneProgressEnd(message = "done")),
                ),
                updates,
            )
            client.close()
        }

    @Test
    fun `early progress arriving before work done create handler subscribes is preserved`() =
        runTest {
            val createEntered = CompletableDeferred<Unit>()
            val allowSubscribe = CompletableDeferred<Unit>()
            val collectorReady = CompletableDeferred<Job>()
            val received = Channel<Unit>(Channel.UNLIMITED)
            val updates = mutableListOf<WorkDoneUpdate>()
            val peer = TestPeer(backgroundScope)
            lateinit var client: LanguageClientSession
            client =
                languageClient {
                    window {
                        workDoneProgressCreate { params ->
                            createEntered.complete(Unit)
                            allowSubscribe.await()
                            collectorReady.complete(
                                backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    client.progress.workDone(params.token).toList(updates)
                                },
                            )
                        }
                    }
                    onProgress { received.send(Unit) }
                }.start(peer.transport, backgroundScope)

            val createCall = async { peer.call(LspMethods.WINDOW_WORK_DONE_PROGRESS_CREATE, """{"token":"work"}""") }
            withTimeout(5.seconds) { createEntered.await() }

            // Server sends progress on the control lane without waiting for create to return or subscribe.
            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"begin","title":"Index","percentage":0}}""")
            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"report","message":"half","percentage":50}}""")
            repeat(2) { withTimeout(5.seconds) { received.receive() } }

            allowSubscribe.complete(Unit)
            withTimeout(5.seconds) { createCall.await() }
            val collector = withTimeout(5.seconds) { collectorReady.await() }

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":{"kind":"end","message":"done"}}""")
            withTimeout(5.seconds) { collector.join() }

            assertEquals(
                listOf(
                    WorkDoneUpdate.Begin(WorkDoneProgressBegin(title = "Index", percentage = 0)),
                    WorkDoneUpdate.Report(WorkDoneProgressReport(message = "half", percentage = 50)),
                    WorkDoneUpdate.End(WorkDoneProgressEnd(message = "done")),
                ),
                updates,
            )
            client.close()
        }

    @Test
    fun `early partial results before subscription are buffered and decoded in order`() =
        runTest {
            val received = Channel<Unit>(Channel.UNLIMITED)
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onProgress { received.send(Unit) }
                }.start(peer.transport, backgroundScope)
            val intToken: ProgressToken = Either.left(7)

            peer.send(LspMethods.PROGRESS, """{"token":7,"value":["a","b"]}""")
            peer.send(LspMethods.PROGRESS, """{"token":7,"value":["c"]}""")
            repeat(2) { withTimeout(5.seconds) { received.receive() } }

            val batches =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5.seconds) {
                        client.progress
                            .partialResults<List<String>>(intToken)
                            .take(3)
                            .toList()
                    }
                }

            peer.send(LspMethods.PROGRESS, """{"token":7,"value":["d"]}""")

            assertEquals(listOf(listOf("a", "b"), listOf("c"), listOf("d")), batches.await())
            client.close()
        }

    @Test
    fun `multiple subscribers share live updates after first drains early buffer`() =
        runTest {
            val received = Channel<Unit>(Channel.UNLIMITED)
            val peer = TestPeer(backgroundScope)
            val client =
                languageClient {
                    onProgress { received.send(Unit) }
                }.start(peer.transport, backgroundScope)

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":1}""")
            withTimeout(5.seconds) { received.receive() }

            val first =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5.seconds) {
                        client.progress
                            .values(token)
                            .take(2)
                            .toList()
                    }
                }
            val second =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5.seconds) {
                        client.progress
                            .values(token)
                            .take(1)
                            .toList()
                    }
                }

            peer.send(LspMethods.PROGRESS, """{"token":"work","value":2}""")

            assertEquals(listOf(Json.parseToJsonElement("1"), Json.parseToJsonElement("2")), first.await())
            assertEquals(listOf(Json.parseToJsonElement("2")), second.await())
            client.close()
        }

    @Test
    fun `exceeding max buffered tokens evicts the oldest unsubscribed token`() =
        runTest {
            val streams = ProgressStreams(JsonRpcCodec.defaultJson)
            for (index in 0..ProgressStreams.MAX_BUFFERED_TOKENS) {
                streams.publish(ProgressParams(token = Either.left(index), value = JsonPrimitive(index)))
            }

            // Oldest unsubscribed token (0) was evicted, so a new subscriber only sees subsequent live values.
            val evicted =
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5.seconds) { streams.values(Either.left(0)).first() }
                }
            streams.publish(ProgressParams(token = Either.left(0), value = JsonPrimitive(999)))
            assertEquals(JsonPrimitive(999), evicted.await())

            // Oldest surviving token (1) and newest token still replay their early values.
            assertEquals(
                JsonPrimitive(1),
                withTimeout(5.seconds) { streams.values(Either.left(1)).first() },
            )
            assertEquals(
                JsonPrimitive(ProgressStreams.MAX_BUFFERED_TOKENS),
                withTimeout(5.seconds) { streams.values(Either.left(ProgressStreams.MAX_BUFFERED_TOKENS)).first() },
            )
        }

    @Test
    fun `exceeding buffer capacity for one token drops oldest early values`() =
        runTest {
            val streams = ProgressStreams(JsonRpcCodec.defaultJson)
            val overflow = 5
            val total = ProgressStreams.BUFFER_CAPACITY + overflow
            for (index in 0 until total) {
                streams.publish(ProgressParams(token = token, value = JsonPrimitive(index)))
            }

            val received =
                withTimeout(5.seconds) {
                    streams.values(token).take(ProgressStreams.BUFFER_CAPACITY).toList()
                }

            assertEquals((overflow until total).map { JsonPrimitive(it) }, received)
        }
}
