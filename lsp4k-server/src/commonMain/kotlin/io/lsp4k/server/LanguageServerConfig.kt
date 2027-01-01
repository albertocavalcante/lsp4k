package io.lsp4k.server

import io.jsonrpc4k.core.BoundedDispatchPolicy
import io.jsonrpc4k.core.InboundResourceLimits
import io.jsonrpc4k.core.MessageObserver
import io.jsonrpc4k.core.NotificationErrorHandler
import io.jsonrpc4k.core.OutboundResourceLimits
import io.jsonrpc4k.core.RequestErrorHandler
import io.jsonrpc4k.transport.Transport
import io.lsp4k.protocol.InitializeParams
import io.lsp4k.protocol.InitializeResult
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.PositionEncodingKind
import io.lsp4k.protocol.ServerCapabilities
import io.lsp4k.protocol.ServerInfo
import io.lsp4k.protocol.SetTraceParams
import io.lsp4k.server.transport.SessionLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.JsonElement

/**
 * Marks DSL classes used for configuring an LSP language server.
 */
@DslMarker
public annotation class LspServerDsl

/**
 * Handles one inbound request from its raw JSON parameters.
 *
 * The builder DSL adapts every typed handler to this interface; [LanguageServerBuilder.onRequest] registers
 * custom methods directly.
 */
public fun interface ServerRequestHandler {
    /**
     * Handles the request described by [context]. [params] is the raw `params` member, or null when it was
     * omitted. The returned element becomes the `result` member; null encodes as JSON `null`.
     */
    public suspend fun handle(
        context: RequestContext,
        params: JsonElement?,
    ): JsonElement?
}

/**
 * Handles one inbound notification from its raw JSON parameters.
 */
public fun interface ServerNotificationHandler {
    /** Handles the notification; [params] is the raw `params` member, or null when it was omitted. */
    public suspend fun handle(
        context: HandlerContext,
        params: JsonElement?,
    )
}

/**
 * Hooks for the lifecycle methods. The server runs the lifecycle state machine itself, so these methods
 * never appear in [LanguageServerConfig.requestHandlers] or [LanguageServerConfig.notificationHandlers].
 *
 * @property initialize Computes the `initialize` result. When null, the server answers with the configured
 *   capabilities and server info.
 * @property initialized Runs once, for the first `initialized` notification after a successful `initialize`.
 * @property shutdown Runs when `shutdown` is accepted, before the server answers it.
 * @property exit Receives the exit code (0 after `shutdown`, otherwise 1) when `exit` arrives, after pending
 *   output was flushed and before the session closes.
 * @property setTrace Runs after `$/setTrace` updated [LanguageServer.traceLevel].
 */
public data class LifecycleHandlers(
    val initialize: (suspend RequestContext.(InitializeParams) -> InitializeResult)? = null,
    val initialized: (suspend HandlerContext.() -> Unit)? = null,
    val shutdown: (suspend RequestContext.() -> Unit)? = null,
    val exit: ((exitCode: Int) -> Unit)? = null,
    val setTrace: (suspend HandlerContext.(SetTraceParams) -> Unit)? = null,
)

/**
 * Immutable snapshot of a fully configured language server, produced by [languageServer] and run by [start].
 *
 * @property serverInfo Optional name and version metadata advertised in the default `initialize` result.
 * @property capabilities The capabilities advertised in the default `initialize` result.
 * @property requestHandlers Request handlers keyed by JSON-RPC method name.
 * @property notificationHandlers Notification handlers keyed by JSON-RPC method name.
 * @property lifecycle Hooks for `initialize`, `initialized`, `shutdown`, `exit` and `$/setTrace`.
 * @property positionEncodingPreference When set, the default `initialize` result advertises the encoding negotiated
 *   from this server preference and the client's offer (see [negotiatePositionEncoding]); null leaves
 *   [capabilities] as configured. A custom initialize hook is not affected.
 * @property onRequestError Optional hook invoked when a request handler throws an unexpected exception.
 * @property onNotificationError Optional hook invoked when a notification handler throws an exception.
 * @property messageObservers Wire-level message observers invoked in registration order for inbound and
 *   outbound JSON-RPC messages.
 * @property requestInterceptors Server request interceptors applied in onion order (first registered is outermost).
 * @property notificationInterceptors Server notification interceptors applied in onion order (first registered
 *   is outermost).
 */
public data class LanguageServerConfig(
    val serverInfo: ServerInfo?,
    val capabilities: ServerCapabilities,
    val requestHandlers: Map<String, ServerRequestHandler>,
    val notificationHandlers: Map<String, ServerNotificationHandler>,
    val lifecycle: LifecycleHandlers = LifecycleHandlers(),
    val positionEncodingPreference: List<PositionEncodingKind>? = null,
    val onRequestError: RequestErrorHandler? = null,
    val onNotificationError: NotificationErrorHandler? = null,
    public val messageObservers: List<MessageObserver> = emptyList(),
    public val requestInterceptors: List<RequestInterceptor> = emptyList(),
    public val notificationInterceptors: List<NotificationInterceptor> = emptyList(),
)

private val reservedRequestMethods: Set<String> = setOf(LspMethods.INITIALIZE, LspMethods.SHUTDOWN)

private val reservedNotificationMethods: Set<String> =
    setOf(
        LspMethods.INITIALIZED,
        LspMethods.EXIT,
        LspMethods.SET_TRACE,
        LspMethods.CANCEL_REQUEST,
    )

internal fun requireNotReservedRequest(method: String) {
    require(method !in reservedRequestMethods) {
        "Cannot register a custom request handler for reserved server method: $method"
    }
}

internal fun requireNotReservedNotification(method: String) {
    require(method !in reservedNotificationMethods) {
        "Cannot register a custom notification handler for reserved server method: $method"
    }
}

/**
 * Notification methods the server dispatches on the jsonrpc4k control lane
 * ([BoundedDispatchPolicy.controlNotifications]) instead of as barriers: `window/workDoneProgress/cancel`, so that a
 * running request handler observes [WorkDoneProgress.isCancelled] for its work done progress. [start] adds them to
 * every policy it is given.
 */
public val SERVER_CONTROL_NOTIFICATIONS: Set<String> = setOf(LspMethods.WINDOW_WORK_DONE_PROGRESS_CANCEL)

/**
 * Default for [start]: 16 concurrent request handlers and 1024 queued messages, the most jsonrpc4k allows, the
 * default 5 second drain timeout and [SERVER_CONTROL_NOTIFICATIONS] on the control lane.
 */
public val DEFAULT_DISPATCH_POLICY: BoundedDispatchPolicy =
    BoundedDispatchPolicy(maxConcurrentRequests = 16, maxQueuedMessages = 1024, controlNotifications = SERVER_CONTROL_NOTIFICATIONS)

internal fun LanguageServerBuilder.toConfig(): LanguageServerConfig =
    LanguageServerConfig(
        serverInfo = serverInfo,
        capabilities = capabilities,
        requestHandlers = registry.requests.toMap(),
        notificationHandlers = registry.notifications.toMap(),
        lifecycle = lifecycle,
        positionEncodingPreference = positionEncodingPreference,
        onRequestError = requestErrorHandler,
        onNotificationError = notificationErrorHandler,
        messageObservers = messageObservers.toList(),
        requestInterceptors = requestInterceptors.toList(),
        notificationInterceptors = notificationInterceptors.toList(),
    )

/**
 * DSL entry point for creating a [LanguageServerConfig].
 *
 * Example:
 * ```kotlin
 * val config = languageServer {
 *     serverInfo("my-server", "1.0.0")
 *     capabilities {
 *         hoverProvider = true
 *     }
 *     textDocument {
 *         hover { params -> Hover(HoverContents.Markup(MarkupContent(MarkupKind.PlainText, "Hello!"))) }
 *     }
 * }
 * ```
 */
public fun languageServer(block: LanguageServerBuilder.() -> Unit): LanguageServerConfig = LanguageServerBuilder().apply(block).toConfig()

/**
 * Starts a language server with the given [transport] and optional [scope].
 *
 * The returned [LanguageServer] is fully wired: incoming transport data is decoded and dispatched, and outgoing
 * messages are forwarded to the transport. The supplied scope and transport remain caller-owned; closing a
 * session does not close the transport.
 *
 * Dispatch is concurrent and bounded by [policy] (jsonrpc4k bounded dispatch). Request handlers run
 * concurrently, up to [BoundedDispatchPolicy.maxConcurrentRequests]; a request that arrives while
 * [BoundedDispatchPolicy.maxQueuedMessages] are queued is answered with a server busy error. Notifications are
 * barriers: every earlier request finishes before a notification runs, and later messages wait for it, so
 * `didOpen`, `didChange` and `didClose` run in wire order and a request sees the effect of every notification
 * that preceded it. Responses and `$/cancelRequest` bypass the queue: a cancelled request is answered with
 * `RequestCancelled` (-32800) and its handler is cancelled. Pass `BoundedDispatchPolicy(1, ...)` to run requests
 * one at a time. Handlers may await requests to the client; nested chains of such waits can still use up the
 * concurrency limit.
 *
 * The notifications in [SERVER_CONTROL_NOTIFICATIONS], added to [policy] whatever its own
 * [BoundedDispatchPolicy.controlNotifications], skip the barrier: they run as soon as they arrive, in arrival order
 * among themselves and beside the running request handlers. A `window/workDoneProgress/cancel` therefore reaches
 * the request whose progress it cancels while that request runs, and a custom handler registered for it can run
 * concurrently with request handlers. Methods that [policy] lists as well are added, not replaced.
 *
 * When the transport's input ends, the session stops admitting messages, waits for the requests and notifications
 * already admitted (at most [BoundedDispatchPolicy.drainTimeout], after which the remaining requests are cancelled
 * and answered `RequestCancelled`), writes the queued responses and then ends. A client that closes its output right
 * after its last request therefore still receives the response. Queuing the cancellation errors and writing the
 * queued frames are each bounded by the larger of [BoundedDispatchPolicy.drainTimeout] and one second, so termination
 * after the end of input takes at most [BoundedDispatchPolicy.drainTimeout] plus twice the larger of the drain timeout
 * and one second, even when the transport's send blocks. A zero drain timeout cancels the running handlers at once,
 * still queues their `RequestCancelled` errors and writes the queued responses within those one-second bounds.
 *
 * @param policy Concurrency, queue and drain limits; defaults to [DEFAULT_DISPATCH_POLICY].
 * @param inboundLimits Optional framed input and application byte limits; null leaves input unbounded.
 * @param outboundLimits Optional framed output, retained-byte, producer and control-reserve limits; null leaves output
 *   unbounded.
 */
public suspend fun LanguageServerConfig.start(
    transport: Transport,
    scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    policy: BoundedDispatchPolicy = DEFAULT_DISPATCH_POLICY,
    inboundLimits: InboundResourceLimits? = null,
    outboundLimits: OutboundResourceLimits? = null,
): LanguageServer {
    requestHandlers.keys.forEach(::requireNotReservedRequest)
    notificationHandlers.keys.forEach(::requireNotReservedNotification)
    val hooks = buildConnectionHooks(onRequestError, onNotificationError, messageObservers)
    val session = SessionLifecycle(scope, policy, inboundLimits, outboundLimits, hooks)
    val server = LanguageServer(this, session.connection, session)
    var started = false
    try {
        server.setup()
        session.start(transport)
        started = true
    } finally {
        if (!started) session.close()
    }
    return server
}
