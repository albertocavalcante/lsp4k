package io.lsp4k.server.e2e

import io.jsonrpc4k.core.JsonRpcCodec
import io.jsonrpc4k.transport.StreamTransport
import io.jsonrpc4k.transport.Transport
import io.jsonrpc4k.transport.TransportFactory
import io.lsp4k.protocol.Hover
import io.lsp4k.protocol.HoverContents
import io.lsp4k.protocol.HoverParams
import io.lsp4k.protocol.MarkupContent
import io.lsp4k.protocol.MarkupKind
import io.lsp4k.protocol.PositionEncodingKind
import io.lsp4k.server.LanguageServerConfig
import io.lsp4k.server.TextDocuments
import io.lsp4k.server.languageServer
import io.lsp4k.server.start
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlin.system.exitProcess

internal const val STDIO_MODE_STREAM = "stream"
internal const val STDIO_MODE_FACTORY = "factory"
internal const val STARTUP_STDERR_MARKER = "stdio-e2e-server: redirected stdout to stderr"
internal const val METHOD_CUSTOM_STATUS = "custom/status"
internal const val METHOD_CUSTOM_ECHO = "custom/echo"
internal const val METHOD_SLOW_STARTED = "custom/slowStarted"
internal const val METHOD_AWAIT_SLOW_CANCELLED = "custom/awaitSlowCancelled"

@Serializable
internal data class StatusNotification(
    val state: String,
    val mode: String,
)

@Serializable
internal data class EchoRequest(
    val message: String,
    val delayMs: Long = 0L,
)

@Serializable
internal data class EchoResponse(
    val echo: String,
    val mode: String,
)

/**
 * Child-process stdio language server entry point used by [StdioProcessEndToEndTest].
 *
 * Mirrors the production stdio startup sequence: captures the real standard streams (either directly for
 * [StreamTransport] or via [TransportFactory.stdio]), immediately redirects [System.out] to [System.err] and writes a
 * startup log line so any stray stdout writes cannot corrupt JSON-RPC framing, serves the LSP session until
 * termination, and exits with `server.exitCode ?: 1`.
 */
public object StdioTestServerMain {
    private val wireJson = JsonRpcCodec.defaultJson

    @JvmStatic
    public fun main(args: Array<String>) {
        val mode = args.firstOrNull() ?: STDIO_MODE_STREAM
        val transport = createStdioTransport(mode)
        val exitCode =
            runBlocking(Dispatchers.Default) {
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val server = buildServerConfig(mode).start(transport, scope)
                    val failure = server.awaitTermination()
                    if (failure != null) {
                        System.err.println("stdio-e2e-server: termination failure: ${failure::class.simpleName}: ${failure.message}")
                        System.err.flush()
                    }
                    server.exitCode ?: 1
                } finally {
                    try {
                        transport.close()
                    } finally {
                        scope.cancel()
                    }
                }
            }
        exitProcess(exitCode)
    }

    private fun createStdioTransport(mode: String): Transport =
        when (mode) {
            STDIO_MODE_STREAM -> {
                val input = System.`in`
                val output = System.out
                System.setOut(System.err)
                System.out.println(STARTUP_STDERR_MARKER)
                System.out.flush()
                StreamTransport(input, output)
            }

            STDIO_MODE_FACTORY -> {
                val transport = TransportFactory.stdio()
                System.setOut(System.err)
                System.out.println(STARTUP_STDERR_MARKER)
                System.out.flush()
                transport
            }

            else -> error("Unknown stdio mode: $mode")
        }

    private fun buildServerConfig(mode: String): LanguageServerConfig {
        val documents = TextDocuments(PositionEncodingKind.UTF16)
        val slowCancelled = CompletableDeferred<Unit>()

        return languageServer {
            serverInfo("stdio-e2e-server", "1.0.0")
            capabilities {
                hoverProvider = true
                documentSymbolProvider = true
            }
            onInitialized {
                client.notify(
                    METHOD_CUSTOM_STATUS,
                    StatusNotification(state = "ready", mode = mode),
                    StatusNotification.serializer(),
                )
            }
            textDocument {
                didOpen { params -> documents.didOpen(params) }
                hover { params -> hoverAt(documents, params) }
                documentSymbol { _ ->
                    client.notify(METHOD_SLOW_STARTED)
                    try {
                        awaitCancellation()
                    } catch (cancelled: CancellationException) {
                        slowCancelled.complete(Unit)
                        throw cancelled
                    }
                }
            }
            onRequest(METHOD_CUSTOM_ECHO) { params ->
                val request = wireJson.decodeFromJsonElement(EchoRequest.serializer(), checkNotNull(params))
                if (request.delayMs > 0L) {
                    delay(request.delayMs)
                }
                wireJson.encodeToJsonElement(
                    EchoResponse.serializer(),
                    EchoResponse(echo = request.message, mode = mode),
                )
            }
            onRequest(METHOD_AWAIT_SLOW_CANCELLED) { _ ->
                slowCancelled.await()
                JsonPrimitive(true)
            }
        }
    }

    private suspend fun hoverAt(
        documents: TextDocuments,
        params: HoverParams,
    ): Hover? {
        val document = documents.get(params.textDocument.uri) ?: return null
        val offset = document.offsetAt(params.position)
        val word = document.text.substring(offset).takeWhile { !it.isWhitespace() }
        return Hover(HoverContents.Markup(MarkupContent(MarkupKind.PlainText, "hover:$word")))
    }
}
