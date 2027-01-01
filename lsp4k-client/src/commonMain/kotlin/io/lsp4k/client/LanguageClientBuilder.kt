package io.lsp4k.client

import io.jsonrpc4k.core.JsonRpcCodec
import io.jsonrpc4k.core.MessageObserver
import io.jsonrpc4k.core.NotificationErrorHandler
import io.jsonrpc4k.core.NotificationHandler
import io.jsonrpc4k.core.RequestErrorHandler
import io.jsonrpc4k.core.RequestHandler
import io.lsp4k.protocol.ClientCapabilities
import io.lsp4k.protocol.ClientInfo
import io.lsp4k.protocol.LogTraceParams
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.ProgressParams
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/**
 * Marks the language client DSL scope.
 */
@DslMarker
public annotation class LspClientDsl

/**
 * Configuration for a language client.
 *
 * @property clientInfo Optional name and version metadata advertised during `initialize`.
 * @property capabilities Client capabilities advertised during `initialize`.
 * @property rootUri Optional workspace root URI advertised during `initialize`.
 * @property notificationHandlers Server-to-client notification handlers keyed by JSON-RPC method name.
 * @property requestHandlers Server-to-client request handlers keyed by JSON-RPC method name.
 * @property onRequestError Optional hook invoked when a server-to-client request handler throws an unexpected exception.
 * @property onNotificationError Optional hook invoked when a server-to-client notification handler throws an exception.
 * @property messageObservers Wire-level message observers invoked in registration order for inbound and
 *   outbound JSON-RPC messages.
 */
public data class LanguageClientConfig(
    val clientInfo: ClientInfo?,
    val capabilities: ClientCapabilities,
    val rootUri: String?,
    val notificationHandlers: Map<String, NotificationHandler>,
    val requestHandlers: Map<String, RequestHandler>,
    val onRequestError: RequestErrorHandler? = null,
    val onNotificationError: NotificationErrorHandler? = null,
    public val messageObservers: List<MessageObserver> = emptyList(),
)

/**
 * Builder for language client configuration.
 *
 * Handlers for server-to-client requests and notifications are registered by namespace:
 * [window], [workspace], [textDocument] and [client], plus the `$/` notifications [onProgress],
 * [onLogTrace] and `telemetry/event` ([onTelemetryEvent]). Methods outside the specification can
 * be added with [onRequest] and [onNotification].
 *
 * `$/cancelRequest` has no hook: the jsonrpc4k dispatcher consumes the inbound notification.
 */
@LspClientDsl
public class LanguageClientBuilder {
    private var clientInfo: ClientInfo? = null
    private var capabilities = ClientCapabilities()
    private var rootUri: String? = null
    private val notificationHandlers = mutableMapOf<String, NotificationHandler>()
    private val requestHandlers = mutableMapOf<String, RequestHandler>()
    private var requestErrorHandler: RequestErrorHandler? = null
    private var notificationErrorHandler: NotificationErrorHandler? = null
    private val messageObservers = mutableListOf<MessageObserver>()
    private val json = JsonRpcCodec.defaultJson

    /**
     * Set client information.
     */
    public fun clientInfo(
        name: String,
        version: String? = null,
    ) {
        clientInfo = ClientInfo(name, version)
    }

    /**
     * Set the root URI for the workspace.
     */
    public fun rootUri(uri: String) {
        rootUri = uri
    }

    /**
     * Configure client capabilities.
     */
    public fun capabilities(block: ClientCapabilities.() -> Unit) {
        capabilities = ClientCapabilities().apply(block)
    }

    /** Sets the immutable client capabilities advertised during initialization. */
    public fun capabilities(value: ClientCapabilities) {
        capabilities = value
    }

    /** Registers handlers for the `window` namespace requests and notifications. */
    public fun window(block: WindowHandlersBuilder.() -> Unit) {
        WindowHandlersBuilder(requestHandlers, notificationHandlers).apply(block)
    }

    /** Registers handlers for the `workspace` namespace requests, including every refresh request. */
    public fun workspace(block: WorkspaceHandlersBuilder.() -> Unit) {
        WorkspaceHandlersBuilder(requestHandlers, notificationHandlers).apply(block)
    }

    /** Registers handlers for the `textDocument` namespace notifications. */
    public fun textDocument(block: TextDocumentHandlersBuilder.() -> Unit) {
        TextDocumentHandlersBuilder(requestHandlers, notificationHandlers).apply(block)
    }

    /** Registers handlers for `client/registerCapability` and `client/unregisterCapability`. */
    public fun client(block: ClientCapabilityHandlersBuilder.() -> Unit) {
        ClientCapabilityHandlersBuilder(requestHandlers, notificationHandlers).apply(block)
    }

    /**
     * Handle telemetry/event notifications. A notification without params is delivered as JSON null.
     */
    public fun onTelemetryEvent(handler: suspend (JsonElement) -> Unit) {
        notificationHandlers.putUniqueHandler(
            "Notification",
            LspMethods.TELEMETRY_EVENT,
            NotificationHandler { params -> handler(params ?: JsonNull) },
        )
    }

    /**
     * Handle `$/logTrace` notifications.
     */
    public fun onLogTrace(handler: suspend (LogTraceParams) -> Unit) {
        notificationHandlers.putUniqueHandler(
            "Notification",
            LspMethods.LOG_TRACE,
            NotificationHandler { params ->
                val typed = params?.let { json.decodeFromJsonElement(LogTraceParams.serializer(), it) }
                if (typed != null) handler(typed)
            },
        )
    }

    /**
     * Handle `$/progress` notifications. Use [LanguageClientSession.progress] to consume progress as
     * flows keyed by token; both receive every notification.
     */
    public fun onProgress(handler: suspend (ProgressParams<JsonElement>) -> Unit) {
        notificationHandlers.putUniqueHandler(
            "Notification",
            LspMethods.PROGRESS,
            NotificationHandler { params ->
                val typed = params?.let { decodeProgress(it) }
                if (typed != null) handler(typed)
            },
        )
    }

    /**
     * Add a custom notification handler.
     */
    public fun onNotification(
        method: String,
        handler: NotificationHandler,
    ) {
        notificationHandlers.putUniqueHandler("Notification", method, handler)
    }

    /**
     * Add a custom request handler.
     */
    public fun onRequest(
        method: String,
        handler: RequestHandler,
    ) {
        requestHandlers.putUniqueHandler("Request", method, handler)
    }

    /**
     * Registers a hook invoked when a server-to-client request handler throws an unexpected exception.
     *
     * Returning a non-null [ResponseError][io.jsonrpc4k.core.ResponseError] sends that error to the server; returning
     * `null` (or throwing from this hook) falls back to a generic internal error (-32603) without leaking exception
     * details. [JsonRpcException][io.jsonrpc4k.core.JsonRpcException] and cancellation bypass this hook.
     */
    public fun onRequestError(handler: RequestErrorHandler) {
        require(requestErrorHandler == null) { "A request error handler is already registered" }
        requestErrorHandler = handler
    }

    /**
     * Registers a hook invoked when a server-to-client notification handler throws an exception.
     */
    public fun onNotificationError(handler: NotificationErrorHandler) {
        require(notificationErrorHandler == null) { "A notification error handler is already registered" }
        notificationErrorHandler = handler
    }

    /**
     * Registers a wire-level [MessageObserver] notified of every decoded inbound and sent outbound JSON-RPC
     * message on the underlying connection.
     *
     * Repeatable: observers are invoked in registration order. Non-cancellation exceptions thrown by an
     * observer are isolated so subsequent observers still run and the connection stays healthy.
     */
    public fun onMessage(observer: MessageObserver) {
        messageObservers += observer
    }

    internal fun build(): LanguageClientConfig =
        LanguageClientConfig(
            clientInfo = clientInfo,
            capabilities = capabilities,
            rootUri = rootUri,
            notificationHandlers = notificationHandlers.toMap(),
            requestHandlers = requestHandlers.toMap(),
            onRequestError = requestErrorHandler,
            onNotificationError = notificationErrorHandler,
            messageObservers = messageObservers.toList(),
        )
}

internal fun decodeProgress(params: JsonElement): ProgressParams<JsonElement> =
    JsonRpcCodec.defaultJson.decodeFromJsonElement(
        ProgressParams.serializer(JsonElement.serializer()),
        params,
    )

/**
 * DSL entry point for creating a language client.
 */
public fun languageClient(block: LanguageClientBuilder.() -> Unit): LanguageClientConfig = LanguageClientBuilder().apply(block).build()
