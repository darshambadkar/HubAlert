package com.darsh.hubalert

import android.content.Context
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
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.widget.EditText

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
            mp.setOnPreparedListener { it.start() }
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
            AlertController.fire(
                app,
                Alert(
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
            )
        }, delayMs)
    }

    private fun samplePhoto(): Bitmap {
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

object Ui {
    /** Draw behind the status and navigation bars on every Android version. */
    @Suppress("DEPRECATION")
    fun edgeToEdge(w: Window) {
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false)
        } else {
            w.decorView.systemUiVisibility = w.decorView.systemUiVisibility or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        w.statusBarColor = Color.TRANSPARENT
        w.navigationBarColor = Color.TRANSPARENT
    }

    /** Adds the system bar sizes to the view's own padding. */
    fun padForSystemBars(v: View) {
        val l = v.paddingLeft
        val t = v.paddingTop
        val r = v.paddingRight
        val btm = v.paddingBottom
        v.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                view.setPadding(l + i.left, t + i.top, r + i.right, btm + maxOf(i.bottom, ime))
                // Keep the field being typed in visible above the keyboard.
                if (ime > 0) view.post {
                    view.findFocus()?.let { f -> f.requestRectangleOnScreen(android.graphics.Rect(0, 0, f.width, f.height)) }
                }
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    l + insets.systemWindowInsetLeft, t + insets.systemWindowInsetTop,
                    r + insets.systemWindowInsetRight, btm + insets.systemWindowInsetBottom
                )
            }
            insets
        }
        v.requestApplyInsets()
    }

    fun EditText.onTextChanged(cb: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = cb(s?.toString().orEmpty())
        })
    }
}
