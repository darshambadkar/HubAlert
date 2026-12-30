package com.darsh.hubalert

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Plays the chosen alert sound once. */
object SoundPlayer {
    private var player: MediaPlayer? = null

    fun play(ctx: Context) {
        stop()
        val prefs = Prefs(ctx)
        val uri = prefs.soundUri() ?: return
        val attrs = AudioAttributes.Builder()
            .setUsage(if (prefs.bypassSilent) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(attrs)
            mp.setDataSource(ctx.applicationContext, uri)
            mp.setOnPreparedListener {
                it.start()
                Log.i("HubAlert", "Alert sound playing (${if (prefs.bypassSilent) "alarm" else "notification"} volume)")
            }
            mp.setOnCompletionListener { release(it) }
            mp.setOnErrorListener { p, _, _ -> release(p); true }
            mp.prepareAsync()
        } catch (e: Exception) {
            player?.let { release(it) }
            try {
                RingtoneManager.getRingtone(ctx, uri)?.apply { audioAttributes = attrs }?.play()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun release(p: MediaPlayer) {
        try {
            p.release()
        } catch (ignored: Exception) {
        }
        if (player === p) player = null
    }

    fun stop() {
        player?.let { release(it) }
    }

    fun vibrate(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.vibrate) return
        val am = ctx.getSystemService(AudioManager::class.java)
        if (am.ringerMode == AudioManager.RINGER_MODE_SILENT && !prefs.bypassSilent) return
        val v: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
            ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Vibrator::class.java)
        }
        try {
            v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 220, 140, 220), -1))
        } catch (ignored: Exception) {
        }
    }

    fun name(ctx: Context, uri: Uri?): String {
        if (uri == null) return "Silent"
        if (uri == Settings.System.DEFAULT_NOTIFICATION_URI) return "Phone's default notification sound"
        if (uri.authority == "media") {
            try {
                RingtoneManager.getRingtone(ctx, uri)?.getTitle(ctx)?.let { return it }
            } catch (ignored: Exception) {
            }
        }
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0)?.let { n -> return n }
            }
        } catch (ignored: Exception) {
        }
        return uri.lastPathSegment ?: "Custom sound"
    }
}

/** A fake detection, to try the overlay without waiting for a real one. */
object TestAlert {
    fun fire(ctx: Context, delayMs: Long) {
        val app = ctx.applicationContext
        AlertController.main.postDelayed({
            val pkg = Prefs(app).targetPackage
            val alert = Alert(
                id = AlertController.newId(),
                key = null,
                pkg = pkg,
                appLabel = TargetApps.label(app, pkg) ?: "Godrej Secure Hub",
                title = "Human detected (test)",
                text = "Front door camera · this is only a test",
                photo = samplePhoto(),
                time = System.currentTimeMillis(),
                contentIntent = null,
                isTest = true,
            )
            // Same choice as a real alert: a pop-up while the phone is in use, else the lock screen overlay.
            val unlocked = !ScreenState.isLockedOrOff(app) && AlertController.overlay == null
            if (unlocked && PopupAlert.unavailableReason(app) == null) PopupAlert.show(app, alert)
            else AlertController.fire(app, alert)
        }, delayMs)
    }

    internal fun samplePhoto(): Bitmap {
        val w = 960
        val h = 720
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.rgb(58, 70, 86), Color.rgb(24, 28, 36), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = Color.rgb(150, 160, 175)
        c.drawCircle(w / 2f, h * 0.36f, 82f, p)
        c.drawRoundRect(RectF(w / 2f - 160f, h * 0.52f, w / 2f + 160f, h + 60f), 120f, 120f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 6f
        p.color = Color.rgb(255, 90, 95)
        c.drawRect(RectF(w / 2f - 210f, h * 0.18f, w / 2f + 210f, h - 20f), p)
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        p.textSize = 34f
        c.drawText("TEST  ·  CAM 1", 28f, 54f, p)
        return b
    }
}

/** Opens an alert in the watched app: the notification's own action if it has one, else the app. */
object AppOpener {
    fun open(ctx: Context, a: Alert): Boolean {
        a.contentIntent?.let { pi ->
            try {
                val opts = if (Build.VERSION.SDK_INT >= 34) {
                    @Suppress("DEPRECATION")
                    ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                        .toBundle()
                } else {
                    null
                }
                pi.send(ctx, 0, null, null, null, null, opts)
                return true
            } catch (e: Exception) {
                Log.w("HubAlert", "Could not open the notification's own action", e)
            }
        }
        val launch = ctx.packageManager.getLaunchIntentForPackage(a.pkg) ?: return false
        return try {
            ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            Log.w("HubAlert", "Could not open ${a.pkg}", e)
            false
        }
    }
}

object Ui {
    /**
     * Pads a view by the system bars (and keyboard) so content isn't hidden behind them.
     * [top]/[bottom] choose which edges to pad; the view's own padding is kept.
     */
    fun padForInsets(v: View, top: Boolean = true, bottom: Boolean = true) {
        val l = v.paddingLeft
        val t = v.paddingTop
        val r = v.paddingRight
        val b = v.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.setPadding(
                l + bars.left,
                t + if (top) bars.top else 0,
                r + bars.right,
                b + if (bottom) maxOf(bars.bottom, ime) else 0,
            )
            insets
        }
        ViewCompat.requestApplyInsets(v)
    }
}
