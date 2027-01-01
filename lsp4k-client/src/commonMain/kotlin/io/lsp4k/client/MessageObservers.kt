package io.lsp4k.client

import io.jsonrpc4k.core.ConnectionHooks
import io.jsonrpc4k.core.MessageObserver
import io.jsonrpc4k.core.NotificationErrorHandler
import io.jsonrpc4k.core.RequestErrorHandler
import kotlin.coroutines.cancellation.CancellationException

/**
 * Composes zero or more [MessageObserver]s into a single observer invoked in registration order.
 *
 * - Empty list returns `null` so [ConnectionHooks.None] can be reused with zero wire-observation overhead.
 * - Single observer returns that observer directly without wrapper allocation.
 * - Multiple observers invoke each observer in order, isolating non-[CancellationException] [Exception]s
 *   per observer so one failing observer never prevents subsequent observers from seeing the message.
 */
internal fun composeMessageObservers(observers: List<MessageObserver>): MessageObserver? =
    when (observers.size) {
        0 -> null
        1 -> observers[0]
        else -> {
            val snapshot = observers.toList()
            MessageObserver { direction, message ->
                for (observer in snapshot) {
                    try {
                        observer.onMessage(direction, message)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Isolate individual observer failures so later observers still receive the message.
                    }
                }
            }
        }
    }

internal fun buildConnectionHooks(
    onRequestError: RequestErrorHandler?,
    onNotificationError: NotificationErrorHandler?,
    messageObservers: List<MessageObserver>,
): ConnectionHooks {
    val composedObserver = composeMessageObservers(messageObservers)
    return if (onRequestError == null && onNotificationError == null && composedObserver == null) {
        ConnectionHooks.None
    } else {
        ConnectionHooks(
            onRequestError = onRequestError,
            onNotificationError = onNotificationError,
            onMessage = composedObserver,
        )
    }
}
