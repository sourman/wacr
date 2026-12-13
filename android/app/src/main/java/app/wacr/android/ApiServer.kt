package app.wacr.android

import android.os.SystemClock
import app.wacr.core.Diag
import app.wacr.core.ResilientServerSocket
import app.wacr.core.ApiRouter
import fi.iki.elonen.NanoHTTPD

/** NanoHTTPD adapter: reads the raw body and hands everything to the pure ApiRouter. */
class ApiServer(host: String, port: Int, private val router: ApiRouter) : NanoHTTPD(host, port) {
    private var lastErrLogMs = 0L
    private var errsSinceLog = 0

    init {
        // NanoHTTPD retries accept() at once and never pauses; this socket backs off and rebinds instead.
        setServerSocketFactory(ServerSocketFactory {
            ResilientServerSocket(onError = ::acceptFailed, onRebind = ::rebound)
        })
    }

    private fun acceptFailed(e: Exception, streak: Int, waitMs: Long) {
        Diag.inc("api.accept.err." + e.javaClass.simpleName)
        errsSinceLog += 1
        val now = SystemClock.elapsedRealtime()
        if (streak == 1 || now - lastErrLogMs >= 60_000) {
            lastErrLogMs = now
            DiagLog.event("api accept failed streak=$streak errors=$errsSinceLog wait=${waitMs}ms ${e.javaClass.simpleName}: ${e.message}")
            errsSinceLog = 0
        }
    }

    private fun rebound(ok: Boolean, e: Exception?) {
        Diag.inc(if (ok) "api.rebind.ok" else "api.rebind.fail")
        DiagLog.event("api server rebind ok=$ok ${e?.javaClass?.simpleName ?: ""} ${e?.message ?: ""}".trim())
    }

    override fun serve(session: IHTTPSession): Response {
        val len = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (len > MAX_BODY) return json(413, """{"ok":false,"error":"body_too_large"}""")
        val body = if (len > 0) {
            val buf = ByteArray(len.toInt())
            var off = 0
            while (off < buf.size) {
                val n = session.inputStream.read(buf, off, buf.size - off)
                if (n < 0) break
                off += n
            }
            String(buf, 0, off, Charsets.UTF_8)
        } else {
            null
        }
        val q = session.parameters.mapValues { it.value.firstOrNull().orEmpty() }
        val key = "api.local." + Diag.pathKey(session.uri)
        val r = Diag.timed(key) {
            router.handle(session.method.name, session.uri, q, session.headers["authorization"], body)
        }
        Diag.inc("api.local.status." + r.status)
        if (r.bytes != null) {
            val status = object : Response.IStatus {
                override fun getDescription() = "${r.status} ${REASONS[r.status] ?: "Status"}"
                override fun getRequestStatus() = r.status
            }
            val mime = r.contentType ?: "application/octet-stream"
            val resp = newFixedLengthResponse(status, mime, java.io.ByteArrayInputStream(r.bytes), r.bytes.size.toLong())
            r.headers.forEach { (k, v) -> resp.addHeader(k, v) }
            return resp
        }
        return json(r.status, r.body.toString())
    }

    private fun json(code: Int, body: String): Response {
        val status = object : Response.IStatus {
            override fun getDescription() = "$code ${REASONS[code] ?: "Status"}"
            override fun getRequestStatus() = code
        }
        return newFixedLengthResponse(status, "application/json; charset=utf-8", body)
    }

    companion object {
        const val MAX_BODY = 24L * 1024 * 1024
        val REASONS = mapOf(
            200 to "OK", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found",
            405 to "Method Not Allowed", 409 to "Conflict", 413 to "Payload Too Large", 429 to "Too Many Requests",
            500 to "Internal Server Error", 502 to "Bad Gateway",
        )
    }
}
