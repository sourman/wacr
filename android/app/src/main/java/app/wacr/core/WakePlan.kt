package app.wacr.core

/** How long a burst of webhook posts waits so one wake can carry all of them. */
object WebhookTiming {
    const val BURST_MS = 500L
    const val SEEN_FLUSH_MS = 2_000L
}

/**
 * Decides whether a pending wake should be replaced.
 * A trailing wake (a new message) settles [wantDelayMs] after the latest event, and a far-future
 * retry is pulled in. A non-trailing wake (the queue's next retry) never cancels a sooner one.
 * A negative pending delay means that wake is already due, so it is replaced.
 */
class WakePlan(private val slackMs: Long = 50) {
    fun decide(pendingDelayMs: Long?, wantDelayMs: Long, trailing: Boolean): Long? {
        val want = wantDelayMs.coerceAtLeast(0)
        if (pendingDelayMs == null || pendingDelayMs < 0) return want
        if (trailing) {
            if (pendingDelayMs in (want - slackMs)..want) return null
            return want
        }
        if (pendingDelayMs <= want) return null
        return want
    }
}
