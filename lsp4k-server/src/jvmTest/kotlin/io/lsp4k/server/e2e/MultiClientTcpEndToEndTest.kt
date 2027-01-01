package io.lsp4k.server.e2e

import io.jsonrpc4k.core.JsonRpcCodec
import io.jsonrpc4k.core.NotificationHandler
import io.jsonrpc4k.transport.TcpListener
import io.jsonrpc4k.transport.TcpSocket
import io.jsonrpc4k.transport.Transport
import io.jsonrpc4k.transport.TransportException
import io.lsp4k.client.LanguageClientSession
import io.lsp4k.client.languageClient
import io.lsp4k.client.start
import io.lsp4k.protocol.DidOpenTextDocumentParams
import io.lsp4k.protocol.Hover
import io.lsp4k.protocol.HoverContents
import io.lsp4k.protocol.HoverParams
import io.lsp4k.protocol.MarkupContent
import io.lsp4k.protocol.MarkupKind
import io.lsp4k.protocol.Position
import io.lsp4k.protocol.PositionEncodingKind
import io.lsp4k.protocol.TextDocumentIdentifier
import io.lsp4k.protocol.TextDocumentItem
import io.lsp4k.server.LanguageServer
import io.lsp4k.server.LanguageServerConfig
import io.lsp4k.server.ServerState
import io.lsp4k.server.TextDocuments
import io.lsp4k.server.languageServer
import io.lsp4k.server.start
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val MULTI_TCP_URI = "file:///shared-document.txt"
private const val TCP_METHOD_STATUS = "custom/status"
private const val TCP_METHOD_ECHO = "custom/echo"
private const val TCP_METHOD_PING_STATUS = "custom/pingStatus"
private val MULTI_TCP_TIMEOUT = 30.seconds

@Serializable
private data class TcpSessionStatus(
    val sessionId: Int,
    val state: String,
)

@Serializable
private data class TcpEchoRequest(
    val message: String,
)

@Serializable
private data class TcpEchoResponse(
    val sessionId: Int,
    val echo: String,
)

private data class AcceptedSessionRecord(
    val sessionId: Int,
    val server: LanguageServer,
    val terminated: CompletableDeferred<Throwable?>,
)

private class ConnectedClient(
    val transport: Transport,
    val session: LanguageClientSession,
    val statuses: Channel<TcpSessionStatus>,
)

class MultiClientTcpEndToEndTest {
    private val wireJson = JsonRpcCodec.defaultJson

    @Test
    fun `single tcp listener serves concurrent and sequential isolated sessions cleanly`() =
        runBlocking(Dispatchers.Default) {
            withTimeout(MULTI_TCP_TIMEOUT) {
                val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val listener = TcpListener.bind("127.0.0.1", 0)
                val nextSessionId = AtomicInteger(0)
                val records = ConcurrentHashMap<Int, CompletableDeferred<AcceptedSessionRecord>>()
                val sessionJobs = CopyOnWriteArrayList<Job>()

                val acceptJob =
                    serverScope.launch {
                        while (isActive) {
                            val socket =
                                try {
                                    listener.accept()
                                } catch (ignored: TransportException) {
                                    break
                                }
                            val sessionId = nextSessionId.incrementAndGet()
                            val recordDeferred = CompletableDeferred<AcceptedSessionRecord>()
                            records[sessionId] = recordDeferred
                            val job =
                                serverScope.launch {
                                    val terminated = CompletableDeferred<Throwable?>()
                                    val server = buildSessionConfig(sessionId).start(socket, this)
                                    recordDeferred.complete(AcceptedSessionRecord(sessionId, server, terminated))
                                    try {
                                        val failure = server.awaitTermination()
                                        terminated.complete(failure)
                                    } finally {
                                        socket.close()
                                    }
                                }
                            sessionJobs.add(job)
                        }
                    }

                try {
                    // Client 1 and Client 2 connect and initialize concurrently against the same listener.
                    val client1Deferred = async { connectAndInitialize(listener.port, "client-1", clientScope) }
                    val client2Deferred = async { connectAndInitialize(listener.port, "client-2", clientScope) }
                    val client1 = client1Deferred.await()
                    val client2 = client2Deferred.await()

                    try {
                        val status1 = client1.statuses.receive()
                        val status2 = client2.statuses.receive()
                        assertEquals("ready", status1.state)
                        assertEquals("ready", status2.state)
                        assertNotEquals(status1.sessionId, status2.sessionId)

                        // Both clients open the same URI with different contents to prove per-session isolation.
                        openAndVerifyHover(client1, "alpha-client-1", status1.sessionId)
                        openAndVerifyHover(client2, "beta-client-2", status2.sessionId)

                        verifyEcho(client1, "hello-1", status1.sessionId)
                        verifyEcho(client2, "hello-2", status2.sessionId)

                        // Client 1 shuts down and exits; only Client 1's server session terminates.
                        client1.session.shutdown()
                        val record1 = checkNotNull(records[status1.sessionId]).await()
                        assertNull(record1.terminated.await())
                        assertEquals(0, record1.server.exitCode)
                        assertEquals(ServerState.Exited, record1.server.state.value)

                        // Client 2 keeps serving requests and notifications cleanly after Client 1 exited.
                        val record2 = checkNotNull(records[status2.sessionId]).await()
                        assertEquals(ServerState.Initialized, record2.server.state.value)
                        assertEquals(
                            Hover(
                                HoverContents.Markup(
                                    MarkupContent(MarkupKind.PlainText, "session=${status2.sessionId}:beta-client-2"),
                                ),
                            ),
                            client2.session.server.textDocument.hover(
                                HoverParams(TextDocumentIdentifier(MULTI_TCP_URI), Position(0, 0)),
                            ),
                        )
                        verifyEcho(client2, "still-alive", status2.sessionId)
                        client2.session.server.notify(TCP_METHOD_PING_STATUS)
                        assertEquals(TcpSessionStatus(status2.sessionId, "alive"), client2.statuses.receive())

                        client2.session.shutdown()
                        assertNull(record2.terminated.await())
                        assertEquals(0, record2.server.exitCode)
                        assertEquals(ServerState.Exited, record2.server.state.value)
                    } finally {
                        client1.session.close()
                        client2.session.close()
                        client1.transport.close()
                        client2.transport.close()
                    }

                    // Client 3 connects sequentially afterward to the same listener and completes a full session.
                    val client3 = connectAndInitialize(listener.port, "client-3", clientScope)
                    try {
                        val status3 = client3.statuses.receive()
                        assertEquals("ready", status3.state)
                        assertTrue(status3.sessionId >= 3)

                        openAndVerifyHover(client3, "gamma-client-3", status3.sessionId)
                        verifyEcho(client3, "sequential-ok", status3.sessionId)

                        client3.session.shutdown()
                        val record3 = checkNotNull(records[status3.sessionId]).await()
                        assertNull(record3.terminated.await())
                        assertEquals(0, record3.server.exitCode)
                        assertEquals(ServerState.Exited, record3.server.state.value)
                    } finally {
                        client3.session.close()
                        client3.transport.close()
                    }

                    // Closing the listener terminates the accept loop and all per-client session jobs cleanly.
                    listener.close()
                    acceptJob.join()
                    sessionJobs.forEach { it.join() }
                    assertEquals(3, records.size)
                } finally {
                    listener.close()
                    acceptJob.cancel()
                    clientScope.cancel()
                    serverScope.cancel()
                }
            }
        }

    private fun buildSessionConfig(sessionId: Int): LanguageServerConfig {
        val documents = TextDocuments(PositionEncodingKind.UTF16)
        return languageServer {
            serverInfo("tcp-multi-server", "1.0.0")
            capabilities {
                hoverProvider = true
            }
            onInitialized {
                client.notify(
                    TCP_METHOD_STATUS,
                    TcpSessionStatus(sessionId = sessionId, state = "ready"),
                    TcpSessionStatus.serializer(),
                )
            }
            textDocument {
                didOpen { params -> documents.didOpen(params) }
                hover { params ->
                    val text = documents.get(params.textDocument.uri)?.text ?: return@hover null
                    Hover(HoverContents.Markup(MarkupContent(MarkupKind.PlainText, "session=$sessionId:$text")))
                }
            }
            onNotification(TCP_METHOD_PING_STATUS) { _ ->
                client.notify(
                    TCP_METHOD_STATUS,
                    TcpSessionStatus(sessionId = sessionId, state = "alive"),
                    TcpSessionStatus.serializer(),
                )
            }
            onRequest(TCP_METHOD_ECHO) { params ->
                val request = wireJson.decodeFromJsonElement(TcpEchoRequest.serializer(), checkNotNull(params))
                wireJson.encodeToJsonElement(
                    TcpEchoResponse.serializer(),
                    TcpEchoResponse(sessionId = sessionId, echo = request.message),
                )
            }
        }
    }

    private suspend fun connectAndInitialize(
        port: Int,
        name: String,
        scope: CoroutineScope,
    ): ConnectedClient {
        val transport = TcpSocket.connect("127.0.0.1", port)
        val statuses = Channel<TcpSessionStatus>(Channel.UNLIMITED)
        var session: LanguageClientSession? = null
        var succeeded = false
        try {
            val startedSession =
                languageClient {
                    clientInfo(name, "1.0.0")
                    onNotification(
                        TCP_METHOD_STATUS,
                        NotificationHandler { params ->
                            val status = wireJson.decodeFromJsonElement(TcpSessionStatus.serializer(), checkNotNull(params))
                            statuses.send(status)
                        },
                    )
                }.start(transport, scope)
            session = startedSession
            val initialized = startedSession.initialize()
            assertEquals("tcp-multi-server", initialized.serverInfo?.name)
            succeeded = true
            return ConnectedClient(transport, startedSession, statuses)
        } finally {
            if (!succeeded) {
                session?.close()
                transport.close()
            }
        }
    }

    private suspend fun openAndVerifyHover(
        client: ConnectedClient,
        content: String,
        expectedSessionId: Int,
    ) {
        client.session.server.textDocument.didOpen(
            DidOpenTextDocumentParams(TextDocumentItem(MULTI_TCP_URI, "text", 1, content)),
        )
        val hover =
            client.session.server.textDocument.hover(
                HoverParams(TextDocumentIdentifier(MULTI_TCP_URI), Position(0, 0)),
            )
        assertEquals(
            Hover(HoverContents.Markup(MarkupContent(MarkupKind.PlainText, "session=$expectedSessionId:$content"))),
            hover,
        )
    }

    private suspend fun verifyEcho(
        client: ConnectedClient,
        message: String,
        expectedSessionId: Int,
    ) {
        val response =
            client.session.server.request(
                TCP_METHOD_ECHO,
                TcpEchoRequest(message),
                TcpEchoRequest.serializer(),
                TcpEchoResponse.serializer(),
            )
        assertEquals(TcpEchoResponse(sessionId = expectedSessionId, echo = message), response)
    }
}
