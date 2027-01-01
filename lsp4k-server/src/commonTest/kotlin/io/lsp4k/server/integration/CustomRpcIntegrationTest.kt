package io.lsp4k.server.integration

import io.jsonrpc4k.core.JsonRpcCodec
import io.jsonrpc4k.core.JsonRpcException
import io.jsonrpc4k.core.NotificationHandler
import io.jsonrpc4k.core.RequestHandler
import io.jsonrpc4k.core.ResponseError
import io.jsonrpc4k.transport.Transport
import io.lsp4k.client.languageClient
import io.lsp4k.client.start
import io.lsp4k.server.languageServer
import io.lsp4k.server.start
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds

class CustomRpcIntegrationTest {
    private val wireJson = JsonRpcCodec.defaultJson

    @Serializable
    private data class GroovyStatus(
        val state: String,
        val filesIndexed: Int,
    )

    @Serializable
    private data class DocumentAnalysisSession(
        val uri: String,
        val enabled: Boolean,
    )

    @Serializable
    private data class AstQuery(
        val uri: String,
        val includeComments: Boolean = false,
    )

    @Serializable
    private data class AstResponse(
        val uri: String,
        val nodeCount: Int,
    )

    @Serializable
    private data class ClientPrompt(
        val title: String,
    )

    @Serializable
    private data class ClientAnswer(
        val accepted: Boolean,
    )

    @Test
    fun `server and client exchange raw and typed custom notifications over framed transport`() =
        runTest {
            val (clientTransport, serverTransport) = framedPair()
            val serverSeen = Channel<Pair<String, JsonElement?>>(Channel.UNLIMITED)
            val clientSeen = Channel<Pair<String, JsonElement?>>(Channel.UNLIMITED)

            val server =
                languageServer {
                    onNotification("groovy/documentAnalysisSession") { params ->
                        serverSeen.send("groovy/documentAnalysisSession" to params)
                    }
                    onNotification("groovy/clientRaw") { params ->
                        serverSeen.send("groovy/clientRaw" to params)
                    }
                }.start(serverTransport, backgroundScope)

            val client =
                languageClient {
                    onNotification(
                        "groovy/status",
                        NotificationHandler { params -> clientSeen.send("groovy/status" to params) },
                    )
                    onNotification(
                        "groovy/documentAnalysis",
                        NotificationHandler { params -> clientSeen.send("groovy/documentAnalysis" to params) },
                    )
                }.start(clientTransport, backgroundScope)

            client.initialize()

            val status = GroovyStatus(state = "ready", filesIndexed = 12)
            server.client.notify("groovy/status", status, GroovyStatus.serializer())
            val (statusMethod, statusPayload) = clientSeen.receive()
            assertEquals("groovy/status", statusMethod)
            assertEquals(status, wireJson.decodeFromJsonElement(GroovyStatus.serializer(), checkNotNull(statusPayload)))

            val rawAnalysis = Json.parseToJsonElement("""{"uri":"file:///A.groovy","issues":0}""")
            server.client.notify("groovy/documentAnalysis", rawAnalysis)
            val (analysisMethod, analysisPayload) = clientSeen.receive()
            assertEquals("groovy/documentAnalysis", analysisMethod)
            assertEquals(rawAnalysis, analysisPayload)

            val session = DocumentAnalysisSession(uri = "file:///A.groovy", enabled = true)
            client.server.notify("groovy/documentAnalysisSession", session, DocumentAnalysisSession.serializer())
            val (sessionMethod, sessionPayload) = serverSeen.receive()
            assertEquals("groovy/documentAnalysisSession", sessionMethod)
            assertEquals(session, wireJson.decodeFromJsonElement(DocumentAnalysisSession.serializer(), checkNotNull(sessionPayload)))

            client.server.notify("groovy/clientRaw")
            val (rawMethod, rawPayload) = serverSeen.receive()
            assertEquals("groovy/clientRaw", rawMethod)
            assertNull(rawPayload)

            client.close()
            server.close()
        }

    @Test
    fun `client and server exchange raw and typed custom requests with null and errors`() =
        runTest {
            val (clientTransport, serverTransport) = framedPair()

            val server =
                languageServer {
                    onRequest("groovy/ast") { params ->
                        val query = wireJson.decodeFromJsonElement(AstQuery.serializer(), checkNotNull(params))
                        if (query.uri.endsWith("Empty.groovy")) {
                            null
                        } else {
                            wireJson.encodeToJsonElement(AstResponse.serializer(), AstResponse(query.uri, 7))
                        }
                    }
                    onRequest("groovy/runtimeFacts") { params ->
                        if (params == null) {
                            throw JsonRpcException(ResponseError.INVALID_PARAMS, "facts query required")
                        }
                        Json.parseToJsonElement("""{"jdk":17}""")
                    }
                    onRequest("groovy/askClient") { params ->
                        client.request("groovy/clientConfirm", params)
                    }
                }.start(serverTransport, backgroundScope)

            val client =
                languageClient {
                    onRequest(
                        "groovy/clientConfirm",
                        RequestHandler { params ->
                            val prompt = wireJson.decodeFromJsonElement(ClientPrompt.serializer(), checkNotNull(params))
                            when (prompt.title) {
                                "decline" -> null
                                "error" -> throw JsonRpcException(ResponseError.INTERNAL_ERROR, "client declined")
                                else -> wireJson.encodeToJsonElement(ClientAnswer.serializer(), ClientAnswer(accepted = true))
                            }
                        },
                    )
                }.start(clientTransport, backgroundScope)

            client.initialize()

            val ast =
                client.server.request(
                    "groovy/ast",
                    AstQuery("file:///App.groovy", includeComments = true),
                    AstQuery.serializer(),
                    AstResponse.serializer(),
                )
            assertEquals(AstResponse("file:///App.groovy", 7), ast)

            val emptyAst =
                client.server.request(
                    "groovy/ast",
                    AstQuery("file:///Empty.groovy"),
                    AstQuery.serializer(),
                    AstResponse.serializer(),
                )
            assertNull(emptyAst)

            val facts = client.server.request("groovy/runtimeFacts", Json.parseToJsonElement("""{"scope":"main"}"""))
            assertEquals(Json.parseToJsonElement("""{"jdk":17}"""), facts)

            val factsError =
                assertFailsWith<JsonRpcException> {
                    client.server.request("groovy/runtimeFacts")
                }
            assertEquals(ResponseError.INVALID_PARAMS, factsError.code)

            val answer =
                server.client.request(
                    "groovy/clientConfirm",
                    ClientPrompt("allow"),
                    ClientPrompt.serializer(),
                    ClientAnswer.serializer(),
                )
            assertEquals(ClientAnswer(accepted = true), answer)

            val nullAnswer =
                server.client.request(
                    "groovy/clientConfirm",
                    ClientPrompt("decline"),
                    ClientPrompt.serializer(),
                    ClientAnswer.serializer(),
                )
            assertNull(nullAnswer)

            val clientError =
                assertFailsWith<JsonRpcException> {
                    server.client.request(
                        "groovy/clientConfirm",
                        ClientPrompt("error"),
                        ClientPrompt.serializer(),
                        ClientAnswer.serializer(),
                    )
                }
            assertEquals(ResponseError.INTERNAL_ERROR, clientError.code)

            val reentrant =
                client.server.request("groovy/askClient", Json.parseToJsonElement("""{"title":"allow"}"""))
            assertEquals(Json.parseToJsonElement("""{"accepted":true}"""), reentrant)

            client.close()
            server.close()
        }

    @Test
    fun `server custom request timeout cancels client handler`() =
        runTest {
            val (clientTransport, serverTransport) = framedPair()
            val handlerStarted = CompletableDeferred<Unit>()
            val handlerCancelled = CompletableDeferred<Unit>()

            val server = languageServer {}.start(serverTransport, backgroundScope)
            val client =
                languageClient {
                    onRequest(
                        "groovy/slowClient",
                        RequestHandler {
                            handlerStarted.complete(Unit)
                            try {
                                awaitCancellation()
                            } catch (cancelled: CancellationException) {
                                handlerCancelled.complete(Unit)
                                throw cancelled
                            }
                        },
                    )
                }.start(clientTransport, backgroundScope)

            client.initialize()

            val error =
                assertFailsWith<JsonRpcException> {
                    server.client.request("groovy/slowClient", timeout = 200.milliseconds)
                }
            assertEquals(ResponseError.REQUEST_CANCELLED, error.code)
            handlerStarted.await()
            handlerCancelled.await()

            client.close()
            server.close()
        }
}

private fun framedPair(): Pair<Transport, Transport> {
    val toClient = Channel<ByteArray>(Channel.UNLIMITED)
    val toServer = Channel<ByteArray>(Channel.UNLIMITED)
    return FramedChannelTransport(toClient, toServer) to FramedChannelTransport(toServer, toClient)
}

private class FramedChannelTransport(
    incomingChannel: Channel<ByteArray>,
    private val outgoingChannel: Channel<ByteArray>,
) : Transport {
    override val incoming: Flow<ByteArray> = incomingChannel.receiveAsFlow()
    override val isConnected: Boolean = true

    override suspend fun send(data: ByteArray) {
        outgoingChannel.send(data)
    }

    override suspend fun close() {
        outgoingChannel.close()
    }
}
