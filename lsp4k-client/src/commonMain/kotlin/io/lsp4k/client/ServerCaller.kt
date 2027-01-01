package io.lsp4k.client

import io.jsonrpc4k.core.Connection
import io.jsonrpc4k.core.JsonRpcCodec
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.serializer

/**
 * Typed request and notification sender shared by the namespaced call groups of a [ServerProxy].
 */
internal class ServerCaller(
    private val connection: Connection,
) {
    val json = JsonRpcCodec.defaultJson

    suspend inline fun <reified P, reified R> request(
        method: String,
        params: P,
    ): R? {
        val result = requestRaw(method, params)
        return result?.let { json.decodeFromJsonElement(serializer<R>(), it) }
    }

    suspend fun <P, R : Any> request(
        method: String,
        params: P,
        paramsSerializer: KSerializer<P>,
        resultSerializer: KSerializer<R>,
    ): R? {
        val result = send(method, json.encodeToJsonElement(paramsSerializer, params))
        return result?.let { json.decodeFromJsonElement(resultSerializer, it) }
    }

    suspend inline fun <reified P> requestRaw(
        method: String,
        params: P,
    ): JsonElement? = send(method, json.encodeToJsonElement(serializer<P>(), params))

    suspend inline fun <reified P> notify(
        method: String,
        params: P,
    ) {
        sendNotification(method, json.encodeToJsonElement(serializer<P>(), params))
    }

    suspend fun <P> notify(
        method: String,
        params: P,
        serializer: KSerializer<P>,
    ) {
        sendNotification(method, json.encodeToJsonElement(serializer, params))
    }

    /** Sends a request and returns its result, mapping JSON `null` to null. */
    suspend fun send(
        method: String,
        params: JsonElement?,
    ): JsonElement? {
        val result = connection.request<JsonElement>(method, params)
        return if (result is JsonNull) null else result
    }

    suspend fun sendNotification(
        method: String,
        params: JsonElement?,
    ) {
        connection.notify(method, params)
    }
}
