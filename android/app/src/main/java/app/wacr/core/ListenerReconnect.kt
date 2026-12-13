package app.wacr.core

/**
 * Backoff after a notification-listener disconnect. The first wait is [BASE_MS], then it doubles,
 * capped at [MAX_MS]. Nothing in this schedule runs while the listener is connected.
 */
object ListenerReconnect {
    const val BASE_MS = 30_000L
    const val MAX_MS = 15 * 60 * 1000L

    fun delayMs(attempt: Int): Long {
        val shift = attempt.coerceIn(0, 10)
        return minOf(BASE_MS shl shift, MAX_MS)
    }
}
