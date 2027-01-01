package io.lsp4k.client

import io.lsp4k.protocol.LspMethods
import io.lsp4k.protocol.ProgressParams
import io.lsp4k.protocol.ProgressToken
import io.lsp4k.protocol.WorkDoneProgressBegin
import io.lsp4k.protocol.WorkDoneProgressEnd
import io.lsp4k.protocol.WorkDoneProgressReport
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer

/**
 * One value of a work done progress stream.
 */
public sealed interface WorkDoneUpdate {
    /** The operation started. */
    public data class Begin(
        val value: WorkDoneProgressBegin,
    ) : WorkDoneUpdate

    /** The operation reported intermediate progress. */
    public data class Report(
        val value: WorkDoneProgressReport,
    ) : WorkDoneUpdate

    /** The operation finished; the stream completes after this value. */
    public data class End(
        val value: WorkDoneProgressEnd,
    ) : WorkDoneUpdate
}

/**
 * Consumes `$/progress` notifications as [Flow]s keyed by progress token.
 *
 * [all] is a hot stream emitting every notification to active collectors as it arrives.
 *
 * Per-token streams ([values], [partialResults], and [workDone]) buffer early notifications that
 * arrive before the first subscriber attaches for that token, up to [BUFFER_CAPACITY] values per
 * token (dropping the oldest values on overflow) across at most [MAX_BUFFERED_TOKENS] unsubscribed
 * tokens (evicting the oldest unsubscribed token FIFO). Because `$/progress` runs on the control
 * lane ([CLIENT_CONTROL_NOTIFICATIONS]), notifications sent before a caller finishes subscribing or
 * before the `window/workDoneProgress/create` response is sent are still delivered in wire order to
 * the first subscriber, which drains the buffered values before receiving subsequent live updates.
 *
 * Once at least one subscriber is active for a token, incoming notifications are delivered directly
 * to every active subscriber without entering the early buffer. A slow subscriber that falls more
 * than [BUFFER_CAPACITY] notifications behind loses the oldest buffered values.
 */
public class ProgressStreams internal constructor(
    @PublishedApi internal val json: Json,
) {
    private val hub =
        MutableSharedFlow<ProgressParams<JsonElement>>(
            extraBufferCapacity = BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    private val mutex = Mutex()
    private val subscribers = mutableMapOf<ProgressToken, MutableSet<Channel<JsonElement>>>()
    private val earlyBuffers = LinkedHashMap<ProgressToken, ArrayDeque<JsonElement>>()

    /** Every `$/progress` notification received, for any token. */
    public val all: Flow<ProgressParams<JsonElement>> = hub.asSharedFlow()

    internal suspend fun publish(params: ProgressParams<JsonElement>) {
        mutex.withLock {
            hub.tryEmit(params)
            val active = subscribers[params.token]
            if (!active.isNullOrEmpty()) {
                for (channel in active) {
                    channel.trySend(params.value)
                }
            } else {
                bufferEarlyLocked(params.token, params.value)
            }
        }
    }

    /** Raw progress values reported for [token]. */
    public fun values(token: ProgressToken): Flow<JsonElement> =
        flow {
            val channel = Channel<JsonElement>(BUFFER_CAPACITY, BufferOverflow.DROP_OLDEST)
            var registered = false
            try {
                val early =
                    mutex.withLock {
                        subscribers.getOrPut(token) { mutableSetOf() }.add(channel)
                        registered = true
                        earlyBuffers.remove(token)?.toList().orEmpty()
                    }
                for (value in early) {
                    emit(value)
                }
                for (value in channel) {
                    emit(value)
                }
            } finally {
                if (registered) {
                    unregister(token, channel)
                }
                channel.close()
            }
        }

    /** Partial results for [token], each decoded with [serializer] (for example a list of locations). */
    public fun <T> partialResults(
        token: ProgressToken,
        serializer: KSerializer<T>,
    ): Flow<T> = values(token).map { json.decodeFromJsonElement(serializer, it) }

    /** Partial results for [token] decoded as [T]. */
    public inline fun <reified T> partialResults(token: ProgressToken): Flow<T> = partialResults(token, serializer<T>())

    /**
     * Work done progress for [token]: a begin, any number of reports, then an end, after which the
     * flow completes.
     */
    public fun workDone(token: ProgressToken): Flow<WorkDoneUpdate> =
        values(token)
            .map { decodeWorkDone(it) }
            .transform<WorkDoneUpdate, WorkDoneUpdate?> {
                emit(it)
                if (it is WorkDoneUpdate.End) emit(null)
            }.takeWhile { it != null }
            .filterNotNull()

    private fun bufferEarlyLocked(
        token: ProgressToken,
        value: JsonElement,
    ) {
        val queue =
            earlyBuffers[token] ?: run {
                if (earlyBuffers.size >= MAX_BUFFERED_TOKENS) {
                    earlyBuffers.remove(earlyBuffers.keys.first())
                }
                ArrayDeque<JsonElement>().also { earlyBuffers[token] = it }
            }
        if (queue.size >= BUFFER_CAPACITY) {
            queue.removeFirst()
        }
        queue.addLast(value)
    }

    private suspend fun unregister(
        token: ProgressToken,
        channel: Channel<JsonElement>,
    ) {
        withContext(NonCancellable) {
            mutex.withLock {
                val active = subscribers[token]
                if (active != null) {
                    active.remove(channel)
                    if (active.isEmpty()) {
                        subscribers.remove(token)
                    }
                }
            }
        }
    }

    private fun decodeWorkDone(value: JsonElement): WorkDoneUpdate {
        val kind = ((value as? JsonObject)?.get("kind") as? JsonPrimitive)?.content
        return when (kind) {
            "begin" -> WorkDoneUpdate.Begin(json.decodeFromJsonElement(WorkDoneProgressBegin.serializer(), value))
            "report" -> WorkDoneUpdate.Report(json.decodeFromJsonElement(WorkDoneProgressReport.serializer(), value))
            "end" -> WorkDoneUpdate.End(json.decodeFromJsonElement(WorkDoneProgressEnd.serializer(), value))
            else -> throw SerializationException("Unknown work done progress kind for ${LspMethods.PROGRESS}: $kind")
        }
    }

    internal companion object {
        const val BUFFER_CAPACITY: Int = 1024
        const val MAX_BUFFERED_TOKENS: Int = 256
    }
}
