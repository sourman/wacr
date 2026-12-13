package app.wacr.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import app.wacr.core.BindHosts
import app.wacr.core.CommandJournal
import app.wacr.core.CommandLoop
import app.wacr.core.CommandPollPolicy
import app.wacr.core.FileJournalStore
import app.wacr.core.HttpCommandTransport
import app.wacr.core.RelayUrl
import java.io.File

/**
 * Keeps the process alive for the local API. Webhook retries are armed only when the queue has a
 * pending post. The notification listener rebinds from [WaNotificationListener.onListenerDisconnected],
 * not from a timer. The command thread starts only when a relay URL is set.
 */
class RelayService : Service() {
    private var server: ApiServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DiagLog.start(applicationContext)
        DiagLog.event("service start action=${intent?.action} flags=$flags id=$startId")
        startInForeground()
        if (intent?.action == ACTION_RESTART) stopServer()
        startServer()
        try {
            Relay.get(this).kick()
        } catch (e: Exception) {
            Log.w(Relay.TAG, "webhook drain", e)
        }
        startCommandLoop()
        return START_STICKY
    }

    private fun startServer() {
        if (server?.isAlive == true) return
        val r = Relay.get(this)
        try {
            val listen = BindHosts.listenAddress(r.config.bindHost)
            DiagLog.event("api server bind configured=${r.config.bindHost} listen=$listen port=${r.config.port}")
            server = ApiServer(listen, r.config.port, r.router).also { it.start(30_000, false) }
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
        DiagLog.event("service destroyed")
        commandLoop?.requestStop()
        stopServer()
        super.onDestroy()
    }

    private fun startCommandLoop() {
        synchronized(RelayService::class.java) {
            val r = Relay.get(this)
            if (RelayUrl.normalize(r.config.relayUrl).isEmpty()) {
                DiagLog.event("command loop off: relay url empty")
                commandLoop?.nudge()
                return
            }
            if (commandThread?.isAlive == true) return
            val gate = CommandPollGate(this)
            val loop = CommandLoop(
                baseUrl = { r.config.relayUrl },
                token = { r.config.token },
                router = r.router,
                transport = HttpCommandTransport { r.config.relayUrl },
                journal = CommandJournal(FileJournalStore(File(filesDir, "command-journal.json")), { System.currentTimeMillis() }),
                onStatus = { commandStatus = it },
                sleep = { Thread.sleep(it) },
                random = { Math.random() },
                idleGapMs = CommandPollPolicy.IDLE_GAP_MS,
                pollAllowed = { gate.allows() },
                awaitPollAllowed = { gate.park() },
                onStop = { gate.release() },
                onWake = { gate.nudge() },
            )
            commandLoop = loop
            DiagLog.event("command loop starting")
            commandThread = Thread({
                loop.run()
                DiagLog.event("command loop exited")
            }, "wacr-commands").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "wacr relay", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("wacr relay running")
            .setContentText("Local API, command relay, and WhatsApp listener")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
    }

    companion object {
        const val CHANNEL = "wacr"
        const val ACTION_RESTART = "app.wacr.RESTART"
        @Volatile var lastServerError: String? = null
        @Volatile var commandStatus: String = ""
        @Volatile private var commandLoop: CommandLoop? = null
        private var commandThread: Thread? = null

        fun start(ctx: Context, restart: Boolean = false) {
            val i = Intent(ctx, RelayService::class.java)
            if (restart) i.action = ACTION_RESTART
            ctx.startForegroundService(i)
        }
    }
}

/**
 * Blocks the command thread while the screen is off or the device is in Doze.
 * Wakes on screen-on, leaving idle, [nudge], or [release]. No periodic timer.
 */
internal class CommandPollGate(private val ctx: Context) {
    private val lock = Object()
    @Volatile private var released = false
    @Volatile private var nudged = false

    fun allows(): Boolean {
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return true
        return CommandPollPolicy.allows(pm.isInteractive, pm.isDeviceIdleMode)
    }

    fun release() {
        released = true
        wake()
    }

    fun nudge() {
        synchronized(lock) {
            nudged = true
            lock.notifyAll()
        }
    }

    fun park() {
        if (released || allows()) return
        DiagLog.event("command gate parked")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) = wake()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, filter)
        }
        try {
            synchronized(lock) {
                while (!released && !allows() && !nudged) lock.wait()
                DiagLog.event("command gate woke released=$released allows=${allows()} nudged=$nudged")
                nudged = false
            }
        } finally {
            try {
                ctx.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        }
    }

    private fun wake() {
        synchronized(lock) { lock.notifyAll() }
    }
}
