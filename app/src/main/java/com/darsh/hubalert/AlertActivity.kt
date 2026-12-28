package com.darsh.hubalert

import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Date
import kotlin.math.ceil

/** Full-screen overlay shown over the lock screen with the snapshot and a Dismiss button. */
class AlertActivity : AppCompatActivity() {

    private companion object {
        const val TAG = "HubAlert"
    }

    private lateinit var prefs: Prefs
    private lateinit var badge: TextView
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var meta: TextView
    private lateinit var photoFrame: View
    private lateinit var photo: ImageView
    private lateinit var noPhoto: TextView
    private lateinit var countdown: TextView
    private lateinit var progress: LinearProgressIndicator

    private var deadline = 0L
    private var totalMs = 30_000L
    private var closing = false
    private var shownId = -1L
    private var receiverRegistered = false

    private val tick = object : Runnable {
        override fun run() {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) {
                onTimeout()
                return
            }
            val secs = ceil(left / 1000.0).toInt()
            countdown.text = "Screen turns off in $secs s"
            progress.setProgressCompat((left * 1000 / totalMs).toInt(), false)
            AlertController.main.postDelayed(this, 100)
        }
    }

    /** If you press the power button yourself, just close quietly. */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!closing) close(turnOff = false, clearFromShade = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            SystemBarStyle.dark(Color.TRANSPARENT),
            SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_alert)
        Ui.padForInsets(findViewById(R.id.content))

        prefs = Prefs(this)
        badge = findViewById(R.id.badge)
        title = findViewById(R.id.title)
        body = findViewById(R.id.body)
        meta = findViewById(R.id.meta)
        photoFrame = findViewById(R.id.photo_frame)
        photo = findViewById(R.id.photo)
        noPhoto = findViewById(R.id.no_photo)
        countdown = findViewById(R.id.countdown)
        progress = findViewById(R.id.progress)
        findViewById<View>(R.id.dismiss).setOnClickListener { dismiss() }
        photoFrame.setOnClickListener { openInApp() }
        findViewById<View>(R.id.open_hint).setOnClickListener { openInApp() }

        // Back does nothing: use Dismiss, or let the timer run out.
        onBackPressedDispatcher.addCallback(this) {}

        val a = AlertController.current
        if (a == null) {
            finishAndRemoveTask()
            return
        }
        AlertController.overlay = this
        // The launch notification has done its job; keep the shade clean.
        getSystemService(android.app.NotificationManager::class.java).cancel(AlertController.NOTIF_ID)

        ContextCompat.registerReceiver(
            this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true

        showAlert(a, fresh = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val a = AlertController.current ?: return
        if (a.id != shownId) showAlert(a, fresh = true)
    }

    fun showAlert(a: Alert, fresh: Boolean) {
        if (closing) return
        Log.i(TAG, "Overlay showing \"${a.title}\" photo=${a.photo != null} fresh=$fresh")
        shownId = a.id
        badge.text = if (prefs.matchAll && !a.isTest) "Security alert" else "Person detected"
        findViewById<TextView>(R.id.open_hint).text = "Open in ${a.appLabel}"
        title.text = a.title.ifBlank { "Person detected" }
        body.text = a.text
        body.visibility = if (a.text.isBlank()) View.GONE else View.VISIBLE
        meta.text = "${a.appLabel} · ${DateFormat.getTimeFormat(this).format(Date(a.time))}"
        if (a.photo != null) {
            photo.setImageBitmap(a.photo)
            noPhoto.visibility = View.GONE
        } else {
            photo.setImageDrawable(null)
            noPhoto.visibility = View.VISIBLE
        }
        if (fresh) {
            startCountdown()
            SoundPlayer.play(this)
            SoundPlayer.vibrate(this)
        }
    }

    private fun startCountdown() {
        totalMs = prefs.timeoutSec * 1000L
        deadline = SystemClock.elapsedRealtime() + totalMs
        AlertController.main.removeCallbacks(tick)
        AlertController.main.post(tick)
    }

    private fun onTimeout() = close(turnOff = true, clearFromShade = false)

    private fun dismiss() = close(turnOff = prefs.offOnDismiss, clearFromShade = true)

    private fun close(turnOff: Boolean, clearFromShade: Boolean) {
        if (closing) return
        closing = true
        AlertController.main.removeCallbacks(tick)
        SoundPlayer.stop()
        val keys = AlertController.shownKeys.toList()
        if (clearFromShade) HubListenerService.dismissKeys(keys)
        AlertController.endSession(this)
        if (AlertController.overlay === this) AlertController.overlay = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val off = turnOff && ScreenControl.turnOff(this)
        Log.i(TAG, "Overlay closed: turnOff=$turnOff screenOff=$off clearedFromShade=${if (clearFromShade) keys.size else 0}")
        if (turnOff && !off) {
            Toast.makeText(
                this, "Turn on the Hub Alert screen-off service so the screen can be switched off",
                Toast.LENGTH_LONG
            ).show()
        }
        finishAndRemoveTask()
    }

    /** Tap on the photo: unlock and open the alert in Secure Hub. */
    private fun openInApp() {
        val a = AlertController.current ?: return
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) {
            launchTarget(a)
            return
        }
        AlertController.main.removeCallbacks(tick)
        countdown.text = "Unlock to open ${a.appLabel}"
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = launchTarget(a)
            override fun onDismissCancelled() = startCountdown()
            override fun onDismissError() = startCountdown()
        })
    }

    private fun launchTarget(a: Alert) {
        var opened = false
        a.contentIntent?.let { pi ->
            try {
                val opts = if (Build.VERSION.SDK_INT >= 34) {
                    @Suppress("DEPRECATION")
                    ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                        .toBundle()
                } else null
                pi.send(this, 0, null, null, null, null, opts)
                opened = true
            } catch (e: Exception) {
                // fall back to the launcher icon below
            }
        }
        if (!opened) {
            packageManager.getLaunchIntentForPackage(a.pkg)?.let {
                try {
                    startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (ignored: Exception) {
                }
            }
        }
        close(turnOff = false, clearFromShade = false)
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenOffReceiver)
            } catch (ignored: Exception) {
            }
        }
        AlertController.main.removeCallbacks(tick)
        if (AlertController.overlay === this) {
            AlertController.overlay = null
            if (!closing) {
                SoundPlayer.stop()
                AlertController.endSession(this)
            }
        }
        super.onDestroy()
    }
}
