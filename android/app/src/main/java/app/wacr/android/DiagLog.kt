package app.wacr.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.wacr.core.Diag
import app.wacr.core.ProcStat
import app.wacr.core.ThreadTicks
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight diagnostics, logcat tag "wacr-diag" plus files/diag/diag.log (rotated at 256 KiB, one
 * backup). Every 5 minutes of awake time it writes one summary: process CPU, the hottest threads by
 * name, and the [Diag] counters. The timer uses a plain executor (monotonic clock), so it never wakes
 * the device from sleep; a screen change also flushes a summary. State transitions are logged as
 * events, capped per interval. Logging only.
 */
object DiagLog {
    const val TAG = "wacr-diag"
    private const val INTERVAL_MIN = 5L
    private const val MAX_FILE = 256 * 1024L
    private const val MAX_EVENTS_PER_INTERVAL = 40

    private val exec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "wacr-diag").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val events = AtomicInteger(0)
    @Volatile private var started = false
    @Volatile private var dir: File? = null
    @Volatile private var lastThreads: Map<Int, ThreadTicks> = emptyMap()
    @Volatile private var lastCpuMs = 0L
    @Volatile private var lastUptime = 0L
    @Volatile private var lastRealtime = 0L
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun start(ctx: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            dir = File(ctx.filesDir, "diag").apply { mkdirs() }
            lastThreads = readThreads()
            lastCpuMs = Process.getElapsedCpuTime()
            lastUptime = SystemClock.uptimeMillis()
            lastRealtime = SystemClock.elapsedRealtime()
            registerScreen(ctx.applicationContext)
            exec.scheduleWithFixedDelay({ summary("timer") }, INTERVAL_MIN, INTERVAL_MIN, TimeUnit.MINUTES)
            event("process start pid=${Process.myPid()} sdk=${Build.VERSION.SDK_INT}")
        }
    }

    /** A state transition. Cheap; capped per interval so a storm cannot flood the log. */
    fun event(msg: String) {
        Diag.inc("diag.event")
        val n = events.incrementAndGet()
        if (n > MAX_EVENTS_PER_INTERVAL) {
            if (n == MAX_EVENTS_PER_INTERVAL + 1) write("event cap reached; further events counted only")
            return
        }
        write("event $msg")
    }

    private fun registerScreen(app: Context) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val a = i?.action ?: return
                val pm = app.getSystemService(PowerManager::class.java)
                val label = when (a) {
                    Intent.ACTION_SCREEN_ON -> "screen_on"
                    Intent.ACTION_SCREEN_OFF -> "screen_off"
                    PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> "doze=${pm?.isDeviceIdleMode}"
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> "power_save=${pm?.isPowerSaveMode}"
                    else -> a
                }
                exec.execute { summary(label) }
            }
        }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(r, f)
        } catch (e: Exception) {
            Log.w(TAG, "screen receiver", e)
        }
    }

    private fun summary(reason: String) {
        try {
            val now = SystemClock.uptimeMillis()
            val real = SystemClock.elapsedRealtime()
            val cpu = Process.getElapsedCpuTime()
            val threads = readThreads()
            val top = ProcStat.topDeltas(lastThreads, threads)
            val awake = now - lastUptime
            val wall = real - lastRealtime
            val cpuD = cpu - lastCpuMs
            val pct = if (wall > 0) cpuD * 1000 / wall else 0
            val topStr = if (top.isEmpty()) "-" else top.joinToString(",") { "${it.first}:${it.second * 10}ms" }
            val dropped = (events.getAndSet(0) - MAX_EVENTS_PER_INTERVAL).coerceAtLeast(0)
            write(
                "summary reason=$reason wall=${wall / 1000}s awake=${awake / 1000}s cpu=${cpuD}ms " +
                    "cpu_permille_wall=$pct threads=${threads.size} top=[$topStr] " +
                    "events_dropped=$dropped counts: ${Diag.format(Diag.drain())}",
            )
            lastThreads = threads
            lastCpuMs = cpu
            lastUptime = now
            lastRealtime = real
        } catch (e: Exception) {
            Log.w(TAG, "summary failed", e)
        }
    }

    private fun readThreads(): Map<Int, ThreadTicks> {
        val out = HashMap<Int, ThreadTicks>()
        val tasks = File("/proc/self/task").listFiles() ?: return out
        for (t in tasks) {
            val tid = t.name.toIntOrNull() ?: continue
            try {
                ProcStat.parse(tid, File(t, "stat").readText())?.let { out[tid] = it }
            } catch (_: Exception) {
            }
        }
        return out
    }

    @Synchronized
    private fun write(line: String) {
        Log.i(TAG, line)
        val d = dir ?: return
        try {
            val f = File(d, "diag.log")
            if (f.length() > MAX_FILE) {
                val old = File(d, "diag.log.1")
                old.delete()
                f.renameTo(old)
            }
            f.appendText(fmt.format(Date()) + " " + line + "\n")
        } catch (_: Exception) {
        }
    }
}
