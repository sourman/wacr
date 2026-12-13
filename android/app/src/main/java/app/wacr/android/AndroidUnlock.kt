package app.wacr.android

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.annotation.RequiresApi
import app.wacr.core.ScreenGate
import app.wacr.core.ScreenProbe
import app.wacr.core.SignalWait
import app.wacr.core.UnlockWait
import app.wacr.core.UnlockWaiter

/**
 * Posts a lock-screen notification and waits until the display is on and the keyguard is down.
 * The wait parks on [Intent.ACTION_SCREEN_ON], [Intent.ACTION_USER_PRESENT],
 * [Intent.ACTION_USER_UNLOCKED], display changes, and (API 33+) keyguard callbacks.
 * It does not poll the screen.
 */
class AndroidUnlockWaiter(private val ctx: Context, private val screen: ScreenProbe) : UnlockWaiter {
    override fun await(phrase: String, timeoutS: Int): UnlockWait {
        if (timeoutS <= 0) return UnlockWait(false, 0)
        if (ScreenGate.blockReason(screen.read()) == null) return UnlockWait(true, 0)
        val note = UnlockNote(ctx)
        note.show(phrase)
        val start = SystemClock.elapsedRealtime()
        val deadline = start + timeoutS * 1000L
        val lock = Object()
        var dirty = false
        fun fire() {
            synchronized(lock) {
                dirty = true
                lock.notifyAll()
            }
        }
        fun park(timeoutMs: Long) {
            synchronized(lock) {
                var left = timeoutMs
                while (!dirty && left > 0) {
                    val t0 = SystemClock.elapsedRealtime()
                    lock.wait(left)
                    left -= SystemClock.elapsedRealtime() - t0
                }
                dirty = false
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                fire()
            }
        }
        var registered = false
        var keyguardListener: Any? = null
        var displayListener: DisplayManager.DisplayListener? = null
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_USER_UNLOCKED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(receiver, filter)
            }
            registered = true
            if (Build.VERSION.SDK_INT >= 33) {
                keyguardListener = KeyguardWatch.register(ctx) { fire() }
            }
            val dm = ctx.getSystemService(DisplayManager::class.java)
            if (dm != null) {
                var lastState = -1
                val listener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) {}
                    override fun onDisplayRemoved(displayId: Int) {}
                    override fun onDisplayChanged(displayId: Int) {
                        val state = dm.getDisplay(displayId)?.state ?: return
                        if (state == lastState) return
                        lastState = state
                        fire()
                    }
                }
                dm.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
                displayListener = listener
            }
            val unlocked = SignalWait(
                clock = { SystemClock.elapsedRealtime() },
                awaitSignal = { timeoutMs -> park(timeoutMs) },
                clear = { ScreenGate.blockReason(screen.read()) == null },
            ).awaitClear(deadline)
            return UnlockWait(unlocked, elapsed(start).coerceAtMost(timeoutS))
        } finally {
            if (registered) {
                try {
                    ctx.unregisterReceiver(receiver)
                } catch (_: Exception) {
                }
            }
            if (Build.VERSION.SDK_INT >= 33 && keyguardListener != null) {
                try {
                    KeyguardWatch.unregister(ctx, keyguardListener)
                } catch (_: Exception) {
                }
            }
            if (displayListener != null) {
                try {
                    ctx.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayListener)
                } catch (_: Exception) {
                }
            }
            note.cancel()
        }
    }

    private fun elapsed(start: Long): Int =
        ((SystemClock.elapsedRealtime() - start) / 1000L).toInt().coerceAtLeast(0)
}

/** API 33 keyguard callback. Kept off [AndroidUnlockWaiter] so older devices never load the type. */
@RequiresApi(33)
private object KeyguardWatch {
    fun register(ctx: Context, fire: () -> Unit): Any? {
        val km = ctx.getSystemService(KeyguardManager::class.java) ?: return null
        val listener = KeyguardManager.KeyguardLockedStateListener { fire() }
        km.addKeyguardLockedStateListener(ctx.mainExecutor, listener)
        return listener
    }

    fun unregister(ctx: Context, listener: Any?) {
        val km = ctx.getSystemService(KeyguardManager::class.java) ?: return
        km.removeKeyguardLockedStateListener(listener as KeyguardManager.KeyguardLockedStateListener)
    }
}

/** High-priority, lock-screen-visible prompt. Cancelled when the wait ends. */
private class UnlockNote(private val ctx: Context) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    fun show(phrase: String) {
        val channel = NotificationChannel(CHANNEL, "wacr needs unlock", NotificationManager.IMPORTANCE_HIGH)
        channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        channel.description = "Shown when wacr is waiting for the phone to be unlocked"
        nm.createNotificationChannel(channel)
        val open = Intent(ctx, UnlockPromptActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            ctx,
            0,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = "wacr needs the phone unlocked to $phrase"
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(text)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .build()
        nm.notify(ID, n)
    }

    fun cancel() {
        nm.cancel(ID)
    }

    companion object {
        const val CHANNEL = "wacr-unlock"
        const val ID = 7
    }
}

/** Turns the screen on for the unlock prompt when a full-screen intent is allowed. Does not stay open. */
class UnlockPromptActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        finish()
    }
}
