package io.lsp4k.server

import io.jsonrpc4k.core.JsonRpcException
import io.jsonrpc4k.core.ResponseError
import io.lsp4k.protocol.LspMethods
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds

class CustomClientCallsTest {
    @Serializable
    private data class StatusNotification(
        val state: String,
        val ready: Boolean,
    )

    @Serializable
    private data class InspectParams(
        val uri: String,
        val depth: Int,
    )

    @Serializable
    private data class InspectResult(
        val summary: String,
        val nodes: Int,
    )

    @Test
    fun `raw and typed custom notifications reach the client`() =
        runTest {
            val peer = startPeer(backgroundScope) {}
            peer.initialize()
            val client = peer.server.client

            client.notify("groovy/status", json("""{"state":"indexing","percent":50}"""))
            assertMessage(peer.notifications.receive(), "groovy/status", """{"state":"indexing","percent":50}""")

            client.notify("groovy/ping")
            val emptyParams = peer.notifications.receive()
            assertEquals("groovy/ping", emptyParams.method())
            assertNull(emptyParams["params"])

            client.notify("groovy/status", StatusNotification("ready", true), StatusNotification.serializer())
            assertMessage(peer.notifications.receive(), "groovy/status", """{"state":"ready","ready":true}""")
        }

    @Test
    fun `raw and typed custom requests return results and map json null to null`() =
        runTest {
            val peer = startPeer(backgroundScope) {}
            peer.initialize()
            val client = peer.server.client

            val raw =
                peer.answer(this, "groovy/inspect", json("""{"uri":"file:///A.groovy"}"""), json("""{"ok":true}""")) {
                    client.request("groovy/inspect", json("""{"uri":"file:///A.groovy"}"""))
                }
            assertEquals(json("""{"ok":true}"""), raw)

            val rawNull =
                peer.answer(this, "groovy/inspect", null, JsonNull) {
                    client.request("groovy/inspect")
                }
            assertNull(rawNull)

            val params = InspectParams("file:///A.groovy", depth = 2)
            val typed =
                peer.answer(this, "groovy/inspect", wire(params), json("""{"summary":"ClassNode","nodes":4}""")) {
                    client.request("groovy/inspect", params, InspectParams.serializer(), InspectResult.serializer())
                }
            assertEquals(InspectResult("ClassNode", 4), typed)

            val typedNull =
                peer.answer(this, "groovy/inspect", wire(params), JsonNull) {
                    client.request("groovy/inspect", params, InspectParams.serializer(), InspectResult.serializer())
                }
            assertNull(typedNull)
        }

    @Test
    fun `custom request propagates client error responses`() =
        runTest {
            val peer = startPeer(backgroundScope) {}
            peer.initialize()
            val client = peer.server.client

            val rawError =
                async {
                    assertFailsWith<JsonRpcException> {
                        client.request("groovy/fail", json("""{"id":1}"""))
                    }
                }
            val rawReq = peer.requests.receive()
            assertEquals("groovy/fail", rawReq.method())
            peer.respondError(rawReq, ResponseError.INVALID_PARAMS, "bad custom params")
            assertEquals(ResponseError.INVALID_PARAMS, rawError.await().code)

            val params = InspectParams("file:///B.groovy", depth = 1)
            val typedError =
                async {
                    assertFailsWith<JsonRpcException> {
                        client.request("groovy/failTyped", params, InspectParams.serializer(), InspectResult.serializer())
                    }
                }
            val typedReq = peer.requests.receive()
            assertEquals("groovy/failTyped", typedReq.method())
            peer.respondError(typedReq, ResponseError.INTERNAL_ERROR, "boom")
            assertEquals(ResponseError.INTERNAL_ERROR, typedError.await().code)
        }

    @Test
    fun `custom request timeout fails and cancels on the client`() =
        runTest {
            val peer = startPeer(backgroundScope) {}
            peer.initialize()
            val client = peer.server.client

            val error =
                async {
                    assertFailsWith<JsonRpcException> {
                        client.request("groovy/slow", json("""{"wait":true}"""), timeout = 200.milliseconds)
                    }
                }
            val req = peer.requests.receive()
            assertEquals("groovy/slow", req.method())

            assertEquals(ResponseError.REQUEST_CANCELLED, error.await().code)

            val cancel = peer.notifications.receive()
            assertEquals(LspMethods.CANCEL_REQUEST, cancel.method())
            assertEquals(req["id"], cancel.params()["id"])
        }

    @Test
    fun `cancelling custom request caller sends cancel notification`() =
        runTest {
            val peer = startPeer(backgroundScope) {}
            peer.initialize()
            val client = peer.server.client

            var sawCancellation = false
            val job =
                launch {
                    try {
                        client.request(
                            "groovy/await",
                            InspectParams("file:///C.groovy", depth = 3),
                            InspectParams.serializer(),
                            InspectResult.serializer(),
                        )
                    } catch (cancelled: CancellationException) {
                        sawCancellation = true
                        throw cancelled
                    }
                }
            val req = peer.requests.receive()
            assertEquals("groovy/await", req.method())

            job.cancelAndJoin()
            assertEquals(true, sawCancellation)

            val cancel = peer.notifications.receive()
            assertEquals(LspMethods.CANCEL_REQUEST, cancel.method())
            assertEquals(req["id"], cancel.params()["id"])
        }

    @Test
    fun `blank custom methods are rejected`() =
        runTest {
            val peer = startPeer(backgroundScope) {}
            peer.initialize()
            val client = peer.server.client
            val payload = StatusNotification("ready", true)
            val params = InspectParams("file:///A.groovy", depth = 1)

            listOf("", " ", "\t\n").forEach { blank ->
                assertFailsWith<IllegalArgumentException> { client.notify(blank) }
                assertFailsWith<IllegalArgumentException> { client.notify(blank, json("""{"a":1}""")) }
                assertFailsWith<IllegalArgumentException> {
                    client.notify(blank, payload, StatusNotification.serializer())
                }
                assertFailsWith<IllegalArgumentException> { client.request(blank) }
                assertFailsWith<IllegalArgumentException> { client.request(blank, json("""{"a":1}""")) }
                assertFailsWith<IllegalArgumentException> {
                    client.request(blank, params, InspectParams.serializer(), InspectResult.serializer())
                }
            }
        }
}
