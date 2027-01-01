package io.lsp4k.server

import kotlinx.serialization.json.JsonElement

/**
 * Intercepts inbound JSON-RPC requests handled by a [LanguageServer].
 *
 * Interceptors run in onion order (first registered is outermost) inside the request coroutine with
 * [RequestContext] as receiver, so `requestId`, `method`, `client`, `server`, and `workDoneProgress` are
 * directly in scope, and structured-concurrency helpers such as `withContext(...)` propagate naturally to
 * downstream interceptors and the handler.
 *
 * Lifecycle gating always runs before interceptors: requests rejected as `ServerNotInitialized` (-32002) or
 * `InvalidRequest` (-32600) do not invoke interceptors. Accepted `initialize` and `shutdown` requests are
 * wrapped; if an interceptor short-circuits `initialize` or `shutdown` without calling `proceed`, the server
 * does not transition to [ServerState.Initialized] or [ServerState.ShutDown].
 *
 * Exceptions thrown by an interceptor follow the same JSON-RPC error rules as request handlers:
 * [io.jsonrpc4k.core.JsonRpcException] and cancellation preserve their protocol semantics, and unexpected
 * exceptions flow to [LanguageServerConfig.onRequestError].
 */
public fun interface RequestInterceptor {
    /**
     * Intercepts a request for [method] with raw JSON [params].
     *
     * Invoke [proceed] to continue to the next interceptor or the target handler (optionally passing modified
     * parameters), or return a [JsonElement] directly to short-circuit execution.
     */
    public suspend fun RequestContext.intercept(
        method: String,
        params: JsonElement?,
        proceed: suspend (JsonElement?) -> JsonElement?,
    ): JsonElement?
}

/**
 * Intercepts inbound JSON-RPC notifications handled by a [LanguageServer].
 *
 * Interceptors run in onion order (first registered is outermost) inside the notification coroutine with
 * [HandlerContext] as receiver, so `client` and `server` are directly in scope, and structured-concurrency
 * helpers such as `withContext(...)` propagate naturally to downstream interceptors and the handler.
 *
 * Lifecycle gating always runs before interceptors: notifications dropped before `initialize` or after
 * `shutdown` do not invoke interceptors. Standard and custom registered notifications, `initialized`, and
 * `$/setTrace` are wrapped. `exit` always bypasses interceptors so session termination cannot be blocked,
 * and `$/cancelRequest` is consumed by jsonrpc4k before server dispatch; register a wire
 * [io.jsonrpc4k.core.MessageObserver] via [LanguageServerBuilder.onMessage] to observe those messages.
 *
 * Exceptions thrown by an interceptor for ordinary notifications and `$/setTrace` flow to
 * [LanguageServerConfig.onNotificationError]. Because `initialized` runs off the receive loop, an uncaught
 * exception there fails the session just like an exception in [LanguageServerBuilder.onInitialized].
 */
public fun interface NotificationInterceptor {
    /**
     * Intercepts a notification for [method] with raw JSON [params].
     *
     * Invoke [proceed] to continue to the next interceptor or the target handler (optionally passing modified
     * parameters), or return without calling [proceed] to short-circuit execution.
     */
    public suspend fun HandlerContext.intercept(
        method: String,
        params: JsonElement?,
        proceed: suspend (JsonElement?) -> Unit,
    )
}

/**
 * Pre-composes [this] interceptor list around [handler] for [method] once at server setup.
 * Returns [handler] unchanged when empty for a zero-overhead fast path.
 */
internal fun List<RequestInterceptor>.composeFor(
    method: String,
    handler: ServerRequestHandler,
): ServerRequestHandler {
    if (isEmpty()) return handler
    return foldRight(handler) { interceptor, next ->
        ServerRequestHandler { context, params ->
            with(interceptor) {
                context.intercept(method, params) { nextParams ->
                    next.handle(context, nextParams)
                }
            }
        }
    }
}

/**
 * Pre-composes [this] interceptor list around [handler] for [method] once at server setup.
 * Returns [handler] unchanged when empty for a zero-overhead fast path.
 */
internal fun List<NotificationInterceptor>.composeFor(
    method: String,
    handler: ServerNotificationHandler,
): ServerNotificationHandler {
    if (isEmpty()) return handler
    return foldRight(handler) { interceptor, next ->
        ServerNotificationHandler { context, params ->
            with(interceptor) {
                context.intercept(method, params) { nextParams ->
                    next.handle(context, nextParams)
                }
            }
        }
    }
}
