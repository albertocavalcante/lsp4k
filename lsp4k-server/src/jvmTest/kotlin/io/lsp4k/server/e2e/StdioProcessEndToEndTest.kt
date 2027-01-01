package io.lsp4k.server.e2e

import io.jsonrpc4k.core.JsonRpcCodec
import io.jsonrpc4k.core.NotificationHandler
import io.jsonrpc4k.transport.ProcessTransport
import io.jsonrpc4k.transport.StderrMode
import io.jsonrpc4k.transport.StreamTransport
import io.jsonrpc4k.transport.Transport
import io.lsp4k.client.LanguageClientConfig
import io.lsp4k.client.languageClient
import io.lsp4k.client.start
import io.lsp4k.protocol.DidOpenTextDocumentParams
import io.lsp4k.protocol.DocumentSymbolParams
import io.lsp4k.protocol.Hover
import io.lsp4k.protocol.HoverContents
import io.lsp4k.protocol.HoverParams
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.MarkupContent
import io.lsp4k.protocol.MarkupKind
import io.lsp4k.protocol.Position
import io.lsp4k.protocol.TextDocumentIdentifier
import io.lsp4k.protocol.TextDocumentItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

private const val DOC_URI = "file:///stdio-e2e.txt"
private const val DOC_TEXT = "hello world"
private const val EOF_DRAIN_DELAY_MS = 300L
private const val DESTROY_WAIT_SECONDS = 5L
private const val STDERR_BUFFER_SIZE = 4096
private val TEST_TIMEOUT = 30.seconds

/** Environment variables stripped from the child JVM so it does not emit tool-option notices. */
private val QUIET_JVM: Map<String, String?> =
    mapOf(
        "JDK_JAVA_OPTIONS" to null,
        "JAVA_TOOL_OPTIONS" to null,
        "_JAVA_OPTIONS" to null,
    )

class StdioProcessEndToEndTest {
    private val wireJson = JsonRpcCodec.defaultJson

    @Test
    fun `full session shuts down and exits with code 0 while stdin stays open using StreamTransport`() =
        runBlocking(Dispatchers.Default) {
            exerciseFullSession(STDIO_MODE_STREAM)
        }

    @Test
    fun `full session shuts down and exits with code 0 while stdin stays open using TransportFactory stdio`() =
        runBlocking(Dispatchers.Default) {
            exerciseFullSession(STDIO_MODE_FACTORY)
        }

    @Test
    fun `premature exit without shutdown exits with code 1 while stdin stays open`() =
        runBlocking(Dispatchers.Default) {
            val stderr = StderrBuffer()
            withStderrDiagnostics(stderr) {
                withTimeout(TEST_TIMEOUT) {
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    val statuses = Channel<StatusNotification>(Channel.UNLIMITED)
                    val transport = startChildTransport(STDIO_MODE_STREAM, stderr)
                    try {
                        val session = createClientConfig(statuses).start(transport, scope)
                        try {
                            val initialized = session.initialize()
                            assertEquals("stdio-e2e-server", initialized.serverInfo?.name)
                            assertEquals(StatusNotification("ready", STDIO_MODE_STREAM), statuses.receive())

                            // Send exit directly without shutdown and keep stdin open until the child exits.
                            session.server.notify(LspMethods.EXIT)

                            val exitCode = transport.awaitExit()
                            assertEquals(1, exitCode)
                            stderr.awaitContains(STARTUP_STDERR_MARKER)
                        } finally {
                            session.close()
                        }
                    } finally {
                        scope.cancel()
                        transport.close()
                    }
                }
            }
        }

    @Test
    fun `stdin EOF without exit drains in-flight response and exits with code 1`() =
        runBlocking(Dispatchers.Default) {
            val stderr = StderrBuffer()
            withStderrDiagnostics(stderr) {
                withTimeout(TEST_TIMEOUT) {
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    val statuses = Channel<StatusNotification>(Channel.UNLIMITED)
                    val process = startChildProcess(STDIO_MODE_STREAM)
                    drainStream(process.errorStream, "stdio-e2e-stderr-${process.pid()}", stderr)
                    val exitDeferred = awaitProcessExit(process)
                    val echoSent = CompletableDeferred<Unit>()
                    val baseTransport = StreamTransport(process.inputStream, process.outputStream)
                    val observingTransport =
                        ObservingSendTransport(baseTransport) { bytes ->
                            if (METHOD_CUSTOM_ECHO in bytes.decodeToString()) {
                                echoSent.complete(Unit)
                            }
                        }

                    try {
                        val session = createClientConfig(statuses).start(observingTransport, scope)
                        try {
                            val initialized = session.initialize()
                            assertEquals("stdio-e2e-server", initialized.serverInfo?.name)
                            assertEquals(StatusNotification("ready", STDIO_MODE_STREAM), statuses.receive())

                            val pendingEcho =
                                async {
                                    session.server.request(
                                        METHOD_CUSTOM_ECHO,
                                        EchoRequest("drain-over-pipe", delayMs = EOF_DRAIN_DELAY_MS),
                                        EchoRequest.serializer(),
                                        EchoResponse.serializer(),
                                    )
                                }

                            // Wait until the full request frame is flushed into the pipe, then half-close stdin only.
                            echoSent.await()
                            withContext(Dispatchers.IO) {
                                process.outputStream.close()
                            }

                            assertEquals(EchoResponse("drain-over-pipe", STDIO_MODE_STREAM), pendingEcho.await())
                            assertEquals(1, exitDeferred.await())
                            assertNull(session.awaitTermination())
                            stderr.awaitContains(STARTUP_STDERR_MARKER)
                        } finally {
                            session.close()
                        }
                    } finally {
                        scope.cancel()
                        observingTransport.close()
                        destroyProcessIfAlive(process)
                    }
                }
            }
        }

    private suspend fun exerciseFullSession(mode: String) {
        val stderr = StderrBuffer()
        withStderrDiagnostics(stderr) {
            withTimeout(TEST_TIMEOUT) {
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val statuses = Channel<StatusNotification>(Channel.UNLIMITED)
                val slowStarted = CompletableDeferred<Unit>()
                val transport = startChildTransport(mode, stderr)
                try {
                    val session = createClientConfig(statuses, slowStarted).start(transport, scope)
                    try {
                        val initialized = session.initialize()
                        assertEquals("stdio-e2e-server", initialized.serverInfo?.name)
                        assertEquals(StatusNotification("ready", mode), statuses.receive())

                        session.server.textDocument.didOpen(
                            DidOpenTextDocumentParams(TextDocumentItem(DOC_URI, "text", 1, DOC_TEXT)),
                        )
                        val hover =
                            session.server.textDocument.hover(
                                HoverParams(TextDocumentIdentifier(DOC_URI), Position(0, 0)),
                            )
                        assertEquals(
                            Hover(HoverContents.Markup(MarkupContent(MarkupKind.PlainText, "hover:hello"))),
                            hover,
                        )

                        val echo =
                            session.server.request(
                                METHOD_CUSTOM_ECHO,
                                EchoRequest("ping"),
                                EchoRequest.serializer(),
                                EchoResponse.serializer(),
                            )
                        assertEquals(EchoResponse("ping", mode), echo)

                        val slow =
                            async {
                                session.server.textDocument.documentSymbol(
                                    DocumentSymbolParams(TextDocumentIdentifier(DOC_URI)),
                                )
                            }
                        slowStarted.await()
                        slow.cancelAndJoin()
                        assertEquals(JsonPrimitive(true), session.server.request(METHOD_AWAIT_SLOW_CANCELLED))

                        // shutdown() sends shutdown + exit and closes the client session without closing transport.
                        // Stdin remains intentionally open here; the child must still terminate promptly with code 0.
                        session.shutdown()
                        assertEquals(0, transport.awaitExit())
                        stderr.awaitContains(STARTUP_STDERR_MARKER)
                    } finally {
                        session.close()
                    }
                } finally {
                    scope.cancel()
                    transport.close()
                }
            }
        }
    }

    private fun createClientConfig(
        statuses: Channel<StatusNotification>,
        slowStarted: CompletableDeferred<Unit>? = null,
    ): LanguageClientConfig =
        languageClient {
            clientInfo("stdio-e2e-client", "1.0.0")
            onNotification(
                METHOD_CUSTOM_STATUS,
                NotificationHandler { params ->
                    val status = wireJson.decodeFromJsonElement(StatusNotification.serializer(), checkNotNull(params))
                    statuses.send(status)
                },
            )
            if (slowStarted != null) {
                onNotification(
                    METHOD_SLOW_STARTED,
                    NotificationHandler { _ -> slowStarted.complete(Unit) },
                )
            }
        }

    private suspend fun startChildTransport(
        mode: String,
        stderr: StderrBuffer,
    ): ProcessTransport =
        ProcessTransport.start(
            command = childCommand(mode),
            environment = QUIET_JVM,
            stderr = StderrMode.Pipe { chunk -> stderr.append(chunk) },
        )

    private fun startChildProcess(mode: String): Process {
        val builder = ProcessBuilder(childCommand(mode))
        val environment = builder.environment()
        QUIET_JVM.keys.forEach { environment.remove(it) }
        return builder.start()
    }

    private fun childCommand(mode: String): List<String> =
        listOf(
            javaExecutable(),
            "-Xmx128m",
            "-XX:+UseSerialGC",
            "-XX:TieredStopAtLevel=1",
            "-cp",
            System.getProperty("java.class.path"),
            StdioTestServerMain::class.java.name,
            mode,
        )
}

private fun javaExecutable(): String {
    val binDir = Path.of(System.getProperty("java.home"), "bin")
    val windowsJava = binDir.resolve("java.exe")
    return if (Files.isRegularFile(windowsJava)) {
        windowsJava.toString()
    } else {
        binDir.resolve("java").toString()
    }
}

private fun awaitProcessExit(process: Process): CompletableDeferred<Int> {
    val deferred = CompletableDeferred<Int>()
    process.onExit().whenComplete { exited, failure ->
        if (failure == null) {
            deferred.complete(exited.exitValue())
        } else {
            deferred.completeExceptionally(failure)
        }
    }
    return deferred
}

private fun drainStream(
    stream: InputStream,
    threadName: String,
    buffer: StderrBuffer,
) {
    thread(isDaemon = true, name = threadName) {
        val chunk = ByteArray(STDERR_BUFFER_SIZE)
        try {
            var count = stream.read(chunk)
            while (count >= 0) {
                if (count > 0) buffer.append(chunk.copyOf(count))
                count = stream.read(chunk)
            }
        } catch (ignored: IOException) {
            // Stream closed during teardown.
        } finally {
            try {
                stream.close()
            } catch (ignored: IOException) {
                // Best-effort close on teardown.
            }
        }
    }
}

private fun destroyProcessIfAlive(process: Process) {
    if (process.isAlive) {
        process.destroyForcibly()
        process.waitFor(DESTROY_WAIT_SECONDS, TimeUnit.SECONDS)
    }
}

private suspend fun withStderrDiagnostics(
    stderr: StderrBuffer,
    block: suspend () -> Unit,
) {
    var succeeded = false
    try {
        block()
        succeeded = true
    } finally {
        if (!succeeded) {
            val captured = stderr.text()
            if (captured.isNotBlank()) {
                System.err.println("--- child stderr ---\n$captured\n--- end child stderr ---")
            }
        }
    }
}

private class StderrBuffer {
    private val bytes = ByteArrayOutputStream()
    private val content = MutableStateFlow("")

    @Synchronized
    fun append(chunk: ByteArray) {
        bytes.write(chunk)
        content.value = bytes.toString(Charsets.UTF_8)
    }

    fun text(): String = content.value

    suspend fun awaitContains(needle: String) {
        content.first { needle in it }
    }
}

private class ObservingSendTransport(
    private val delegate: Transport,
    private val onSendComplete: (ByteArray) -> Unit,
) : Transport {
    override val incoming: Flow<ByteArray>
        get() = delegate.incoming

    override val isConnected: Boolean
        get() = delegate.isConnected

    override suspend fun send(data: ByteArray) {
        delegate.send(data)
        onSendComplete(data)
    }

    override suspend fun close() {
        delegate.close()
    }
}
