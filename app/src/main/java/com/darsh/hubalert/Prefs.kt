package com.darsh.hubalert

import android.content.Context
import android.net.Uri
import android.provider.Settings
import java.util.Calendar

/** All user settings, stored in SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Package of the app whose notifications we watch. */
    var targetPackage: String
        get() = sp.getString("target_pkg", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_PACKAGE
        set(v) = sp.edit().putString("target_pkg", v.trim()).apply()

    var keywords: String
        get() = sp.getString("keywords", DEFAULT_KEYWORDS) ?: DEFAULT_KEYWORDS
        set(v) = sp.edit().putString("keywords", v).apply()

    /** Show the overlay for every notification from the app, ignoring keywords. */
    var matchAll: Boolean
        get() = sp.getBoolean("match_all", false)
        set(v) = sp.edit().putBoolean("match_all", v).apply()

    var requirePhoto: Boolean
        get() = sp.getBoolean("require_photo", false)
        set(v) = sp.edit().putBoolean("require_photo", v).apply()

    var timeoutSec: Int
        get() = sp.getInt("timeout_sec", 30).coerceIn(MIN_TIMEOUT, MAX_TIMEOUT)
        set(v) = sp.edit().putInt("timeout_sec", v.coerceIn(MIN_TIMEOUT, MAX_TIMEOUT)).apply()

    var offOnDismiss: Boolean
        get() = sp.getBoolean("off_on_dismiss", true)
        set(v) = sp.edit().putBoolean("off_on_dismiss", v).apply()

    /** While the phone is unlocked, show a small pop-up over other apps instead of nothing. */
    var popupWhenUnlocked: Boolean
        get() = sp.getBoolean("popup_unlocked", true)
        set(v) = sp.edit().putBoolean("popup_unlocked", v).apply()

    var bypassSilent: Boolean
        get() = sp.getBoolean("bypass_silent", false)
        set(v) = sp.edit().putBoolean("bypass_silent", v).apply()

    var vibrate: Boolean
        get() = sp.getBoolean("vibrate", true)
        set(v) = sp.edit().putBoolean("vibrate", v).apply()

    /** Sleep mode: between these times (minutes after midnight) the app does nothing. */
    var sleepEnabled: Boolean
        get() = sp.getBoolean("sleep_enabled", false)
        set(v) = sp.edit().putBoolean("sleep_enabled", v).apply()

    var sleepStart: Int
        get() = sp.getInt("sleep_start", 23 * 60)
        set(v) = sp.edit().putInt("sleep_start", v.coerceIn(0, 24 * 60 - 1)).apply()

    var sleepEnd: Int
        get() = sp.getInt("sleep_end", 7 * 60)
        set(v) = sp.edit().putInt("sleep_end", v.coerceIn(0, 24 * 60 - 1)).apply()

    /** True when sleep mode is on and the time is inside its window (which may cross midnight). */
    fun isSleepingNow(now: Calendar = Calendar.getInstance()): Boolean {
        if (!sleepEnabled) return false
        val m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val s = sleepStart
        val e = sleepEnd
        return when {
            s == e -> false
            s < e -> m in s until e
            else -> m >= s || m < e
        }
    }

    /** The alert sound, or null for silent. Defaults to the phone's notification sound. */
    fun soundUri(): Uri? = when (val s = sp.getString("sound_uri", null)) {
        null -> Settings.System.DEFAULT_NOTIFICATION_URI
        "" -> null
        else -> Uri.parse(s)
    }

    fun setSoundUri(uri: Uri?) = sp.edit().putString("sound_uri", uri?.toString() ?: "").apply()

    fun keywordList(): List<String> =
        keywords.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** Returns null when the notification should be shown, or the reason it should not. */
    fun rejectReason(text: String, hasPhoto: Boolean): String? {
        if (requirePhoto && !hasPhoto) return "Not shown: no photo in notification"
        if (matchAll) return null
        val words = keywordList()
        if (words.isEmpty()) return null
        return if (words.any { text.contains(it, ignoreCase = true) }) null
        else "Not shown: no keyword matched"
    }

    companion object {
        const val DEFAULT_PACKAGE = "com.godrej.securehub"
        const val DEFAULT_KEYWORDS = "human, person, people"
        const val MIN_TIMEOUT = 5
        const val MAX_TIMEOUT = 600
    }
}
