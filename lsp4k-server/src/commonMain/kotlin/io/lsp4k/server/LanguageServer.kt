package io.lsp4k.server

import io.jsonrpc4k.core.Connection
import io.jsonrpc4k.core.RequestId
import io.lsp4k.protocol.InitializeParams
import io.lsp4k.protocol.InitializeResult
import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.PositionEncodingKind
import io.lsp4k.protocol.ServerCapabilities
import io.lsp4k.protocol.SetTraceParams
import io.lsp4k.protocol.TraceValue
import io.lsp4k.protocol.WorkDoneProgressCancelParams
import io.lsp4k.server.transport.SessionLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonElement
import kotlin.concurrent.Volatile

/**
 * A running language server instance.
 *
 * Created by [LanguageServerConfig.start]. It runs the LSP lifecycle state machine ([state]) and dispatches
 * inbound messages to the configured handlers with bounded concurrency: requests run concurrently,
 * notifications run in wire order after every earlier request finished, and a cancelled request is answered
 * with `RequestCancelled` (-32800):
 *
 * - Handlers may await client requests. The `initialized` hook additionally runs outside the dispatch queue,
 *   so a long running hook does not delay later messages.
 * - Before a successful `initialize`, requests fail with `ServerNotInitialized` (-32002) and notifications other
 *   than `exit` are dropped. A failed `initialize` may be retried; a second successful one is rejected with
 *   `InvalidRequest` (-32600).
 * - After `shutdown`, requests (including another `shutdown`) fail with `InvalidRequest` and notifications other
 *   than `exit` are dropped.
 * - `exit` is accepted in every state. It flushes pending output, records [exitCode] (0 after `shutdown`,
 *   otherwise 1), runs the exit hook and closes the session; the application decides whether to end its process.
 */
public class LanguageServer internal constructor(
    private val config: LanguageServerConfig,
    private val connection: Connection,
    private val session: SessionLifecycle,
) {
    private val lifecycle = ServerLifecycle()
    private val progress = ProgressRegistry()
    private val sender = ClientSender(connection)

    private class InitializeAttempt {
        var decoded: InitializeParams? = null
        var encoding: PositionEncodingKind = PositionEncodingKind.UTF16
        var completed: Boolean = false
    }

    private data class InitializeOutcome(
        val encoded: JsonElement,
        val decoded: InitializeParams,
        val encoding: PositionEncodingKind,
    )

    private var activeInitAttempt: InitializeAttempt? = null

    private val initializeHandler: ServerRequestHandler? =
        if (config.requestInterceptors.isEmpty()) {
            null
        } else {
            config.requestInterceptors.composeFor(
                LspMethods.INITIALIZE,
                ServerRequestHandler { context, params ->
                    val outcome = buildInitializeOutcome(params) { hook, decoded -> context.hook(decoded) }
                    val attempt = checkNotNull(activeInitAttempt)
                    attempt.decoded = outcome.decoded
                    attempt.encoding = outcome.encoding
                    attempt.completed = true
                    outcome.encoded
                },
            )
        }

    private val shutdownHandler: ServerRequestHandler? =
        if (config.requestInterceptors.isEmpty()) {
            null
        } else {
            config.requestInterceptors.composeFor(
                LspMethods.SHUTDOWN,
                ServerRequestHandler { context, _ ->
                    lifecycle.shutdown()
                    config.lifecycle.shutdown?.invoke(context)
                    null
                },
            )
        }

    private val initializedHandler: ServerNotificationHandler? =
        if (config.notificationInterceptors.isEmpty()) {
            null
        } else {
            config.notificationInterceptors.composeFor(
                LspMethods.INITIALIZED,
                ServerNotificationHandler { context, _ -> config.lifecycle.initialized?.invoke(context) },
            )
        }

    private val setTraceHandler: ServerNotificationHandler? =
        if (config.notificationInterceptors.isEmpty()) {
            null
        } else {
            config.notificationInterceptors.composeFor(
                LspMethods.SET_TRACE,
                ServerNotificationHandler { context, params -> runSetTraceTerminal(context, params) },
            )
        }

    private val cancelProgressHandler: ServerNotificationHandler? =
        config.notificationHandlers[LspMethods.WINDOW_WORK_DONE_PROGRESS_CANCEL]?.let {
            config.notificationInterceptors.composeFor(LspMethods.WINDOW_WORK_DONE_PROGRESS_CANCEL, it)
        }

    /** The lifecycle state; see [ServerState]. */
    public val state: StateFlow<ServerState> = lifecycle.state

    /** The trace level from `initialize` or the latest `$/setTrace`; [LanguageClient.logTrace] follows it. */
    @Volatile
    public var traceLevel: TraceValue = TraceValue.Off
        private set

    /** The parameters of the successful `initialize` request, including the client capabilities; null before it. */
    public val initializeParams: InitializeParams? get() = lifecycle.initializeParams

    @Volatile
    private var positionEncodingInEffect: PositionEncodingKind = PositionEncodingKind.UTF16

    /**
     * The position encoding the successful `initialize` result advertised, UTF-16 before it or when the result
     * names none. Use it for [TextDocuments] and offset arithmetic.
     */
    public val positionEncoding: PositionEncodingKind get() = positionEncodingInEffect

    /**
     * The exit code the client asked for: 0 when `exit` followed `shutdown`, 1 when it did not, and null while no
     * `exit` arrived (for example after end of input or [close]). Read it after [awaitTermination].
     */
    public val exitCode: Int? get() = lifecycle.exitCode

    /** Proxy for requests and notifications sent to the client. */
    public val client: LanguageClient = LanguageClient(sender, progress) { traceLevel }

    internal suspend fun setup() {
        connection.onRequestWithId(LspMethods.INITIALIZE) { id, params -> initialize(id, params) }
        connection.onNotification(LspMethods.INITIALIZED) { params -> initialized(params) }
        connection.onRequestWithId(LspMethods.SHUTDOWN) { id, params -> shutdown(id, params) }
        connection.onNotification(LspMethods.EXIT) { _ -> exit() }
        connection.onNotification(LspMethods.SET_TRACE) { params -> setTrace(params) }
        connection.onNotification(LspMethods.WINDOW_WORK_DONE_PROGRESS_CANCEL) { params -> cancelProgress(params) }
        config.requestHandlers.forEach { (method, handler) ->
            val effectiveHandler = config.requestInterceptors.composeFor(method, handler)
            connection.onRequestWithId(method) { id, params -> dispatchRequest(id, method, effectiveHandler, params) }
        }
        config.notificationHandlers.forEach { (method, handler) ->
            if (method != LspMethods.WINDOW_WORK_DONE_PROGRESS_CANCEL) {
                val effectiveHandler = config.notificationInterceptors.composeFor(method, handler)
                connection.onNotification(method) { params -> dispatchNotification(effectiveHandler, params) }
            }
        }
    }

    /** Stops immediately, canceling pending work and discarding unsent frames; the transport remains caller-owned. */
    public fun close(): Unit = session.close()

    /**
     * Waits for session jobs to stop. Returns the first read, write, or terminal connection failure
     * (including protocol and resource-limit failures), or null on EOF, explicit close, graceful exit,
     * or parent cancellation. The transport remains caller-owned and its suspending operations must
     * cooperate with coroutine cancellation. If a borrowed transport blocks in a non-interruptible
     * read, its owner may need to close it to unblock.
     */
    public suspend fun awaitTermination(): Throwable? = session.awaitTermination()

    private suspend fun initialize(
        requestId: RequestId,
        params: JsonElement?,
    ): JsonElement? =
        lifecycle.initialize { markCompleted ->
            val intercepted = initializeHandler
            if (intercepted == null) {
                val outcome =
                    buildInitializeOutcome(params) { hook, decoded ->
                        val context = requestContext(requestId, LspMethods.INITIALIZE, params)
                        runHandler(context) { context.hook(decoded) }
                    }
                lifecycle.initializeParams = outcome.decoded
                positionEncodingInEffect = outcome.encoding
                markCompleted()
                outcome.encoded
            } else {
                val attempt = InitializeAttempt()
                activeInitAttempt = attempt
                try {
                    val context = requestContext(requestId, LspMethods.INITIALIZE, params)
                    val result = runHandler(context) { intercepted.handle(context, params) }
                    if (attempt.completed) {
                        lifecycle.initializeParams = attempt.decoded
                        positionEncodingInEffect = attempt.encoding
                        markCompleted()
                    }
                    result
                } finally {
                    activeInitAttempt = null
                }
            }
        }

    private suspend fun buildInitializeOutcome(
        params: JsonElement?,
        invokeHook: suspend (
            suspend RequestContext.(InitializeParams) -> InitializeResult,
            InitializeParams,
        ) -> InitializeResult,
    ): InitializeOutcome {
        val decoded = decodeParams(LspMethods.INITIALIZE, InitializeParams.serializer(), params)
        // The requested trace level applies as soon as the request is decoded, so the hook can already log with
        // it and it stays after a failed attempt; an omitted level defaults to off, including on a retry.
        traceLevel = decoded.trace ?: TraceValue.Off
        val hook = config.lifecycle.initialize
        val result =
            if (hook == null) {
                InitializeResult(capabilities = defaultCapabilities(decoded), serverInfo = config.serverInfo)
            } else {
                invokeHook(hook, decoded)
            }
        val encoded = wireJson.encodeToJsonElement(InitializeResult.serializer(), result)
        val encoding = result.capabilities.positionEncoding ?: PositionEncodingKind.UTF16
        return InitializeOutcome(encoded, decoded, encoding)
    }

    private fun defaultCapabilities(params: InitializeParams): ServerCapabilities {
        val preference = config.positionEncodingPreference ?: return config.capabilities
        return config.capabilities.copy(positionEncoding = params.negotiatePositionEncoding(preference))
    }

    private suspend fun initialized(params: JsonElement?) {
        if (!lifecycle.markInitialized()) return
        val intercepted = initializedHandler
        val hook = config.lifecycle.initialized
        if (intercepted == null && hook == null) return
        val context = HandlerContext(this)
        // Off the receive loop, so the hook can await client requests such as registerCapability; it starts
        // inline and only continues in the session scope once it suspends. A failure ends the session.
        session.launchUndispatched {
            try {
                if (intercepted != null) {
                    intercepted.handle(context, params)
                } else {
                    checkNotNull(hook).invoke(context)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                session.fail(failure)
            }
        }
    }

    private suspend fun shutdown(
        requestId: RequestId,
        params: JsonElement?,
    ): JsonElement? {
        val intercepted = shutdownHandler
        if (intercepted != null) {
            lifecycle.requireServing(LspMethods.SHUTDOWN)
            val context = requestContext(requestId, LspMethods.SHUTDOWN, params)
            return runHandler(context) { intercepted.handle(context, params) }
        }
        lifecycle.shutdown()
        val hook = config.lifecycle.shutdown ?: return null
        val context = requestContext(requestId, LspMethods.SHUTDOWN, params)
        runHandler(context) { context.hook() }
        return null
    }

    private suspend fun exit() {
        val code = lifecycle.exit()
        try {
            connection.flushOutgoing()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            session.fail(failure.cause ?: failure)
            throw failure
        } finally {
            try {
                config.lifecycle.exit?.invoke(code)
            } finally {
                session.close()
            }
        }
    }

    private suspend fun setTrace(params: JsonElement?) {
        if (!lifecycle.isServing) return
        val intercepted = setTraceHandler
        if (intercepted != null) {
            intercepted.handle(HandlerContext(this), params)
        } else {
            val decoded = decodeParams(LspMethods.SET_TRACE, SetTraceParams.serializer(), params)
            traceLevel = decoded.value
            val hook = config.lifecycle.setTrace ?: return
            HandlerContext(this).hook(decoded)
        }
    }

    private suspend fun runSetTraceTerminal(
        context: HandlerContext,
        params: JsonElement?,
    ) {
        val decoded = decodeParams(LspMethods.SET_TRACE, SetTraceParams.serializer(), params)
        traceLevel = decoded.value
        config.lifecycle.setTrace?.invoke(context, decoded)
    }

    private suspend fun cancelProgress(params: JsonElement?) {
        if (!lifecycle.isServing) return
        val method = LspMethods.WINDOW_WORK_DONE_PROGRESS_CANCEL
        progress.cancel(decodeParams(method, WorkDoneProgressCancelParams.serializer(), params).token)
        val handler = cancelProgressHandler ?: return
        val context = HandlerContext(this)
        handler.handle(context, params)
    }

    private suspend fun dispatchRequest(
        requestId: RequestId,
        method: String,
        handler: ServerRequestHandler,
        params: JsonElement?,
    ): JsonElement? {
        lifecycle.requireServing(method)
        val context = requestContext(requestId, method, params)
        return runHandler(context) { handler.handle(context, params) }
    }

    private suspend fun dispatchNotification(
        handler: ServerNotificationHandler,
        params: JsonElement?,
    ) {
        if (!lifecycle.isServing) return
        val context = HandlerContext(this)
        handler.handle(context, params)
    }

    private fun requestContext(
        requestId: RequestId,
        method: String,
        params: JsonElement?,
    ): RequestContext {
        val workDone = progressTokenOf(params, WORK_DONE_TOKEN)?.let { WorkDoneProgress(it, sender, progress) }
        return RequestContext(this, requestId, method, workDone)
    }

    /** Runs a request handler and ends its request-bound work done progress if the handler left it running. */
    private suspend fun <T> runHandler(
        context: RequestContext,
        block: suspend () -> T,
    ): T =
        try {
            block()
        } finally {
            if (currentCoroutineContext().isActive) context.workDoneProgress?.endIfRunning()
        }
}
