package com.darsh.hubalert

import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/** Watches Secure Hub's notifications and can clear them from the shade. */
class HubListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "HubAlert"

        @Volatile
        private var instance: HubListenerService? = null

        val isConnected: Boolean get() = instance != null

        /** Removes these notifications (and any group summary left empty) from the shade. */
        fun dismissKeys(keys: Collection<String>) {
            if (keys.isEmpty()) return
            instance?.cancelKeys(keys)
        }

        private var lastSig: String? = null
        private var lastSigAt = 0L

        // Typical heights of Android's notification banner, with a little to spare.
        private const val BANNER_DP = 104
        private const val BANNER_WITH_BUTTONS_DP = 156
    }

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        sbn ?: return
        try {
            handle(sbn, rankingMap)
        } catch (t: Throwable) {
            Log.e(TAG, "Could not handle notification", t)
        }
    }

    private fun handle(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        if (sbn.packageName == packageName) return
        val prefs = Prefs(this)
        if (sbn.packageName != prefs.targetPackage) return
        // Sleep mode: stop here. No parsing, no logging, no overlay.
        if (prefs.isSleepingNow()) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return

        val p = NotificationParser.parse(this, sbn)
        if (p.allText.isBlank() && p.photo == null) return

        // The same notification is often re-posted (e.g. once the image has downloaded).
        // Skip exact repeats; let through updates that add a photo or change the text.
        val sig = "${sbn.key}|${p.title}|${p.text}|${p.photoKind}"
        // Uptime, not the wall clock: a clock change must not hide a real alert.
        val tick = SystemClock.elapsedRealtime()
        if (sig == lastSig && tick - lastSigAt < 120_000) return
        lastSig = sig
        lastSigAt = tick
        val now = System.currentTimeMillis()

        // Phone in use: a pop-up over the app you are in. While the lock screen overlay is up it is
        // what keeps the screen on, so a newer alert updates the overlay instead.
        val unlocked = !ScreenState.isLockedOrOff(this) && AlertController.overlay == null
        val rejected = when {
            !prefs.enabled -> "Not shown: alerts are turned off"
            else -> prefs.rejectReason(p.allText, p.photo != null)
                ?: if (unlocked) PopupAlert.unavailableReason(this)?.let { "Not shown: phone was unlocked ($it)" } else null
        }

        val result = rejected ?: if (unlocked) "Shown as pop-up" else "Shown on lock screen"
        AlertLog.add(this, AlertLog.Entry(now, p.title, p.text, p.photoKind, result))
        Log.i(TAG, "Notification \"${p.title}\" (${p.photoKind}): $result")
        if (rejected != null) return

        val label = TargetApps.label(this, sbn.packageName) ?: "Secure Hub"
        val alert = Alert(
            id = AlertController.newId(),
            key = sbn.key,
            pkg = sbn.packageName,
            appLabel = label,
            title = p.title,
            text = p.text,
            photo = p.photo,
            time = sbn.postTime,
            contentIntent = n.contentIntent,
            bannerDp = if (unlocked) bannerDp(sbn, rankingMap) else 0,
        )
        if (unlocked) PopupAlert.show(this, alert) else AlertController.fire(this, alert)
    }

    /**
     * Whether Android also shows Secure Hub's own banner at the top of the screen for this
     * notification, and roughly how tall it is. The pop-up then sits below the banner, so the banner
     * never covers the photo. 0 when Android won't show a banner (Secure Hub's "Pop on screen" is
     * off, or Do Not Disturb hides banners).
     */
    private fun bannerDp(sbn: StatusBarNotification, map: RankingMap?): Int {
        val r = Ranking()
        val known = try {
            (map ?: currentRanking)?.getRanking(sbn.key, r) == true
        } catch (e: Exception) {
            false
        }
        val buttons = !sbn.notification?.actions.isNullOrEmpty()
        val height = if (buttons) BANNER_WITH_BUTTONS_DP else BANNER_DP
        if (!known) return height // can't tell: keep the photo clear just in case
        if (r.importance < NotificationManager.IMPORTANCE_HIGH) return 0
        if (r.suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK != 0) return 0
        return height
    }

    private fun cancelKeys(keys: Collection<String>) {
        for (k in keys) {
            try {
                cancelNotification(k)
            } catch (e: Exception) {
                Log.w(TAG, "cancelNotification failed", e)
            }
        }
        // If the app grouped its notifications, the now-empty group summary can stay behind.
        try {
            val target = Prefs(this).targetPackage
            val left = activeNotifications?.filter { it.packageName == target && it.key !in keys } ?: return
            left.filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 }.forEach { s ->
                val hasChildren = left.any { it.key != s.key && it.groupKey == s.groupKey }
                if (!hasChildren) cancelNotification(s.key)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Summary cleanup failed", e)
        }
    }
}
