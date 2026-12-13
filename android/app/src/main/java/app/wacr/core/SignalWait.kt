package app.wacr.core

/**
 * Park until [clear] is true or [deadlineMs] passes.
 * [awaitSignal] must block for the full timeout unless a callback wakes it.
 * It is not a short poll: the timeout handed to it is the time still left.
 */
class SignalWait(
    private val clock: () -> Long,
    private val awaitSignal: (timeoutMs: Long) -> Unit,
    private val clear: () -> Boolean,
) {
    fun awaitClear(deadlineMs: Long): Boolean {
        while (clock() < deadlineMs) {
            if (clear()) return true
            val left = deadlineMs - clock()
            if (left <= 0) break
            awaitSignal(left)
        }
        return clear()
    }
}
