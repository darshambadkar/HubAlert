package com.darsh.hubalert

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log

/** Holds the alert being shown and opens the overlay over the lock screen. */
object AlertController {
    private const val TAG = "HubAlert"
    const val CHANNEL_ID = "overlay_launch"
    const val NOTIF_ID = 4711

    val main = Handler(Looper.getMainLooper())

    @Volatile
    var current: Alert? = null
        internal set

    /** Notification keys shown since the overlay opened; Dismiss clears all of them. */
    val shownKeys = LinkedHashSet<String>()

    /** The overlay activity while it is open. */
    var overlay: AlertActivity? = null

    private var lastId = 0L
    fun newId(): Long = synchronized(this) { lastId = maxOf(lastId + 1, System.currentTimeMillis()); lastId }

    fun fire(ctx: Context, alert: Alert) {
        val app = ctx.applicationContext
        main.post {
            PopupAlert.hideNow("lock screen alert")
            val ov = overlay
            if (ov != null && !ov.isFinishing) {
                val prev = current
                val sameNotification = prev?.key != null && prev.key == alert.key
                current = alert
                alert.key?.let { shownKeys.add(it) }
                // An update of the same notification (e.g. photo arrived) keeps the timer running.
                ov.showAlert(alert, fresh = !sameNotification)
                return@post
            }
            shownKeys.clear()
            alert.key?.let { shownKeys.add(it) }
            current = alert
            launch(app)
        }
    }

    fun endSession(ctx: Context) {
        current = null
        shownKeys.clear()
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
    }

    private fun launch(ctx: Context) {
        val intent = Intent(ctx, AlertActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        // Phone unlocked (only happens for "Show now" tests): just open it.
        if (!ScreenState.isLockedOrOff(ctx)) {
            Log.i(TAG, "Opening overlay directly (phone unlocked)")
            startDirect(ctx, intent)
            return
        }

        if (fullScreenIntentUsable(ctx)) {
            Log.i(TAG, "Opening overlay with a full-screen notification")
            postFullScreenNotification(ctx, intent)
            // If the system showed a banner instead of opening the overlay, open it ourselves.
            main.postDelayed({
                if (overlay == null && current != null) {
                    Log.i(TAG, "Full-screen notification did not open the overlay; opening it directly")
                    startDirect(ctx, intent)
                }
            }, 1500)
        } else {
            Log.i(TAG, "Full-screen notifications unavailable; opening overlay directly")
            startDirect(ctx, intent)
        }
    }

    private fun fullScreenIntentUsable(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent()) return false
        ensureChannel(ctx)
        val ch = nm.getNotificationChannel(CHANNEL_ID)
        return ch != null && ch.importance >= NotificationManager.IMPORTANCE_HIGH
    }

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "Lock screen overlay", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Used to open the detection overlay over the lock screen. Keep it on."
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(ch)
    }

    private fun postFullScreenNotification(ctx: Context, intent: Intent) {
        val a = current
        val pi = PendingIntent.getActivity(
            ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(a?.title?.ifBlank { null } ?: "Person detected")
            .setContentText(a?.text?.ifBlank { null } ?: a?.appLabel ?: "Secure Hub")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not post overlay notification", e)
            startDirect(ctx, intent)
        }
    }

    @Suppress("DEPRECATION")
    private fun startDirect(ctx: Context, intent: Intent) {
        val pm = ctx.getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) {
            try {
                pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "hubalert:wake"
                ).acquire(5_000)
            } catch (e: Exception) {
                Log.w(TAG, "Wake lock failed", e)
            }
        }
        try {
            ctx.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start overlay", e)
        }
    }
}
