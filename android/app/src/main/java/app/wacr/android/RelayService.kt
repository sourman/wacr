package app.wacr.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log

/**
 * Keeps the process alive for the local API. The foreground notification is posted once and not
 * updated on a timer. Webhook retries and listener rebind are scheduled only when there is work.
 */
class RelayService : Service() {
    private var server: ApiServer? = null
    private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        if (intent?.action == ACTION_RESTART) stopServer()
        startServer()
        Relay.get(this).ensureListenerWatch()
        return START_STICKY
    }

    private fun startServer() {
        if (server?.isAlive == true) return
        val r = Relay.get(this)
        try {
            // 30s is the accepted socket's read timeout. accept() itself blocks.
            server = ApiServer(r.config.bindHost, r.config.port, r.router).also { it.start(30_000, false) }
            lastServerError = null
        } catch (e: Exception) {
            lastServerError = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(Relay.TAG, "api server failed to start", e)
        }
    }

    private fun stopServer() {
        server?.stop()
        server = null
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }

    private fun startInForeground() {
        if (inForeground) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "wacr relay", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("wacr relay running")
            .setContentText("Local API and WhatsApp listener")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
        inForeground = true
    }

    companion object {
        const val CHANNEL = "wacr"
        const val ACTION_RESTART = "app.wacr.RESTART"
        @Volatile var lastServerError: String? = null

        fun start(ctx: Context, restart: Boolean = false) {
            val i = Intent(ctx, RelayService::class.java)
            if (restart) i.action = ACTION_RESTART
            ctx.startForegroundService(i)
        }
    }
}
