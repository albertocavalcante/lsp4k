package io.lsp4k.client

import io.jsonrpc4k.core.JsonRpcException
import io.jsonrpc4k.core.NotificationHandler
import io.jsonrpc4k.core.RequestHandler
import io.jsonrpc4k.core.ResponseError
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CustomServerCallsTest {
    @Serializable
    private data class SessionParams(
        val uri: String,
        val active: Boolean,
    )

    @Serializable
    private data class AstParams(
        val uri: String,
    )

    @Serializable
    private data class AstResult(
        val rootKind: String,
        val count: Int,
    )

    @Test
    fun `raw and typed custom notifications reach the server`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            val received = Channel<Received>(Channel.UNLIMITED)
            peer.connection.onNotification(
                "groovy/documentAnalysisSession",
                NotificationHandler { params -> received.send(Received("groovy/documentAnalysisSession", params)) },
            )
            peer.connection.onNotification(
                "groovy/ping",
                NotificationHandler { params -> received.send(Received("groovy/ping", params)) },
            )
            val client = languageClient {}.start(peer.transport, backgroundScope)

            val rawParams = Json.parseToJsonElement("""{"uri":"file:///A.groovy","active":true}""")
            client.server.notify("groovy/documentAnalysisSession", rawParams)
            val first = received.receive()
            assertEquals("groovy/documentAnalysisSession", first.method)
            assertEquals(rawParams, first.params)

            client.server.notify("groovy/ping")
            val second = received.receive()
            assertEquals("groovy/ping", second.method)
            assertNull(second.params)

            val typedParams = SessionParams("file:///B.groovy", active = false)
            client.server.notify("groovy/documentAnalysisSession", typedParams, SessionParams.serializer())
            val third = received.receive()
            assertEquals("groovy/documentAnalysisSession", third.method)
            assertEquals(Json.parseToJsonElement("""{"uri":"file:///B.groovy","active":false}"""), third.params)

            client.close()
        }

    @Test
    fun `raw and typed custom requests return results and map json null to null`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            peer.connection.onRequest(
                "groovy/ast",
                RequestHandler { params ->
                    val uri = params?.toString().orEmpty()
                    if ("empty" in uri) {
                        JsonNull
                    } else {
                        Json.parseToJsonElement("""{"rootKind":"ModuleNode","count":3}""")
                    }
                },
            )
            peer.connection.onRequest(
                "groovy/noParams",
                RequestHandler { params ->
                    assertNull(params)
                    JsonNull
                },
            )
            val client = languageClient {}.start(peer.transport, backgroundScope)

            val raw = client.server.request("groovy/ast", Json.parseToJsonElement("""{"uri":"file:///Main.groovy"}"""))
            assertEquals(Json.parseToJsonElement("""{"rootKind":"ModuleNode","count":3}"""), raw)

            val rawNull = client.server.request("groovy/noParams")
            assertNull(rawNull)

            val typed =
                client.server.request(
                    "groovy/ast",
                    AstParams("file:///Main.groovy"),
                    AstParams.serializer(),
                    AstResult.serializer(),
                )
            assertEquals(AstResult("ModuleNode", 3), typed)

            val typedNull =
                client.server.request(
                    "groovy/ast",
                    AstParams("file:///empty.groovy"),
                    AstParams.serializer(),
                    AstResult.serializer(),
                )
            assertNull(typedNull)

            client.close()
        }

    @Test
    fun `custom request propagates server error responses`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            peer.connection.onRequest(
                "groovy/runtimeFacts",
                RequestHandler {
                    throw JsonRpcException(ResponseError.INVALID_PARAMS, "missing uri")
                },
            )
            val client = languageClient {}.start(peer.transport, backgroundScope)

            val rawError =
                assertFailsWith<JsonRpcException> {
                    client.server.request("groovy/runtimeFacts", Json.parseToJsonElement("""{}"""))
                }
            assertEquals(ResponseError.INVALID_PARAMS, rawError.code)

            val typedError =
                assertFailsWith<JsonRpcException> {
                    client.server.request(
                        "groovy/runtimeFacts",
                        AstParams("file:///Bad.groovy"),
                        AstParams.serializer(),
                        AstResult.serializer(),
                    )
                }
            assertEquals(ResponseError.INVALID_PARAMS, typedError.code)

            val notFound =
                assertFailsWith<JsonRpcException> {
                    client.server.request("groovy/unknown")
                }
            assertEquals(ResponseError.METHOD_NOT_FOUND, notFound.code)

            client.close()
        }

    @Test
    fun `blank custom methods are rejected`() =
        runTest {
            val peer = TestPeer(backgroundScope)
            val client = languageClient {}.start(peer.transport, backgroundScope)
            val raw: JsonElement = Json.parseToJsonElement("""{"x":1}""")
            val session = SessionParams("file:///A.groovy", active = true)
            val ast = AstParams("file:///A.groovy")

            listOf("", " ", "\t\n").forEach { blank ->
                assertFailsWith<IllegalArgumentException> { client.server.notify(blank) }
                assertFailsWith<IllegalArgumentException> { client.server.notify(blank, raw) }
                assertFailsWith<IllegalArgumentException> {
                    client.server.notify(blank, session, SessionParams.serializer())
                }
                assertFailsWith<IllegalArgumentException> { client.server.request(blank) }
                assertFailsWith<IllegalArgumentException> { client.server.request(blank, raw) }
                assertFailsWith<IllegalArgumentException> {
                    client.server.request(blank, ast, AstParams.serializer(), AstResult.serializer())
                }
            }

            client.close()
        }
}
