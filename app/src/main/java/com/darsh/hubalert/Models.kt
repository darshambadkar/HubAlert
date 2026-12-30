package com.darsh.hubalert

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject

/** One detection shown in the overlay. */
data class Alert(
    val id: Long,
    val key: String?,          // notification key in the shade, null for test alerts
    val pkg: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val photo: Bitmap?,
    val time: Long,
    val contentIntent: PendingIntent?,
    val isTest: Boolean = false,
    /** Rough height of the app's own banner at the top of the screen (heads-up), 0 when it shows none. */
    val bannerDp: Int = 0,
)

object ScreenState {
    /** True when the screen is off or the lock screen is showing. */
    fun isLockedOrOff(ctx: Context): Boolean {
        val pm = ctx.getSystemService(PowerManager::class.java)
        val km = ctx.getSystemService(KeyguardManager::class.java)
        return !pm.isInteractive || km.isKeyguardLocked
    }
}

object TargetApps {
    data class App(val label: String, val pkg: String)

    private val labels = HashMap<String, String>()

    fun label(ctx: Context, pkg: String): String? {
        labels[pkg]?.let { return it }
        return try {
            val pm = ctx.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().also { labels[pkg] = it }
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    fun isTarget(ctx: Context, pkg: String): Boolean = pkg == Prefs(ctx).targetPackage

    fun isInstalled(ctx: Context, pkg: String): Boolean = label(ctx, pkg) != null

    /** Apps with a launcher icon, Godrej apps first. */
    fun launchableApps(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != ctx.packageName }
            .distinctBy { it.pkg }
            .sortedWith(compareBy<App>({ !it.pkg.contains("godrej", true) && !it.label.contains("godrej", true) }, { it.label.lowercase() }))
    }

    fun component(ctx: Context, cls: Class<*>) = ComponentName(ctx, cls)
}

/** The last notifications from the watched app, so you can see what was matched. */
object AlertLog {
    data class Entry(
        val time: Long,
        val title: String,
        val text: String,
        val photo: String,
        val result: String,
    )

    private const val MAX = 25

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("log", Context.MODE_PRIVATE)

    fun add(ctx: Context, e: Entry) {
        val list = all(ctx).toMutableList()
        list.add(0, e)
        val arr = JSONArray()
        list.take(MAX).forEach {
            arr.put(
                JSONObject()
                    .put("time", it.time).put("title", it.title).put("text", it.text)
                    .put("photo", it.photo).put("result", it.result)
            )
        }
        sp(ctx).edit().putString("entries", arr.toString()).apply()
    }

    fun all(ctx: Context): List<Entry> {
        val raw = sp(ctx).getString("entries", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Entry(
                    o.optLong("time"), o.optString("title"), o.optString("text"),
                    o.optString("photo"), o.optString("result"),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun clear(ctx: Context) = sp(ctx).edit().remove("entries").apply()
}
