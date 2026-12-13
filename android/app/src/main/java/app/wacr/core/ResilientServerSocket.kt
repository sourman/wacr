package app.wacr.core

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress

/**
 * A listening socket whose accept() cannot spin. NanoHTTPD's accept loop retries at once when
 * accept() throws and only stops when the socket reports closed, so a socket that keeps failing
 * (for example after the interface it was bound to went away) pins a CPU core. Here a failed
 * accept() sleeps with exponential backoff ([BACKOFF_START_MS] up to [BACKOFF_MAX_MS]) before it
 * rethrows, and after [REBIND_AFTER] failures in a row the delegate is closed and bound again to
 * the same address. A close() from stop() is passed on without any wait.
 */
class ResilientServerSocket(
    private val factory: () -> ServerSocket = { ServerSocket() },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val onError: (error: Exception, streak: Int, waitMs: Long) -> Unit = { _, _, _ -> },
    private val onRebind: (ok: Boolean, error: Exception?) -> Unit = { _, _ -> },
) : ServerSocket() {
    @Volatile private var delegate: ServerSocket? = null
    @Volatile private var closedByUs = false
    private var boundTo: SocketAddress? = null
    private var reuse = true
    private var streak = 0

    override fun setReuseAddress(on: Boolean) {
        reuse = on
    }

    override fun bind(endpoint: SocketAddress?) {
        boundTo = endpoint
        delegate = open(endpoint)
    }

    override fun bind(endpoint: SocketAddress?, backlog: Int) = bind(endpoint)

    private fun open(endpoint: SocketAddress?): ServerSocket {
        val s = factory()
        try {
            s.reuseAddress = reuse
            s.bind(endpoint)
        } catch (e: IOException) {
            try {
                s.close()
            } catch (_: IOException) {
            }
            throw e
        }
        return s
    }

    override fun accept(): Socket {
        val d = delegate ?: throw IOException("not bound")
        try {
            val c = d.accept()
            streak = 0
            return c
        } catch (e: IOException) {
            if (closedByUs) throw e
            streak += 1
            val wait = backoffMs(streak)
            onError(e, streak, wait)
            sleep(wait)
            if (closedByUs) throw e
            if (streak >= REBIND_AFTER) rebind()
            throw e
        }
    }

    private fun rebind() {
        val old = delegate
        try {
            old?.close()
        } catch (_: IOException) {
        }
        try {
            delegate = open(boundTo)
            onRebind(true, null)
        } catch (e: IOException) {
            delegate = old
            onRebind(false, e)
        }
    }

    override fun close() {
        closedByUs = true
        try {
            delegate?.close()
        } catch (_: IOException) {
        }
        super.close()
    }

    override fun isClosed(): Boolean = closedByUs
    override fun isBound(): Boolean = delegate?.isBound == true
    override fun getLocalPort(): Int = delegate?.localPort ?: -1
    override fun getInetAddress(): InetAddress? = delegate?.inetAddress

    companion object {
        const val BACKOFF_START_MS = 1_000L
        const val BACKOFF_MAX_MS = 30_000L
        const val REBIND_AFTER = 3

        fun backoffMs(streak: Int): Long {
            val shift = (streak - 1).coerceIn(0, 5)
            return minOf(BACKOFF_START_MS shl shift, BACKOFF_MAX_MS)
        }
    }
}
