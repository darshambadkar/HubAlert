package com.darsh.hubalert

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.darsh.hubalert.Ui.onTextChanged
import java.util.Date

class MainActivity : Activity() {

    private lateinit var prefs: Prefs

    private class Step(
        val title: String,
        val desc: String,
        val done: Boolean,
        /** 0 = required, 1 = recommended, 2 = optional */
        val level: Int,
        val button: String,
        val action: () -> Unit,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.edgeToEdge(window)
        setContentView(R.layout.activity_main)
        Ui.padForSystemBars(findViewById(R.id.scroll))
        prefs = Prefs(this)
        AlertController.ensureChannel(this)
        bindSettings()
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
        refreshTarget()
        refreshSound()
        refreshLog()
        // If Android stopped the listener (e.g. after an update), ask it to reconnect.
        val nm = getSystemService(NotificationManager::class.java)
        val comp = ComponentName(this, HubListenerService::class.java)
        if (nm.isNotificationListenerAccessGranted(comp) && !HubListenerService.isConnected) {
            try {
                NotificationListenerService.requestRebind(comp)
            } catch (ignored: Exception) {
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (AlertController.overlay == null) SoundPlayer.stop()
    }

    // ---------------------------------------------------------------- settings

    private fun bindSettings() {
        switch(R.id.sw_enabled, prefs.enabled) { prefs.enabled = it }
        switch(R.id.sw_match_all, prefs.matchAll) { prefs.matchAll = it; updateKeywordState() }
        switch(R.id.sw_require_photo, prefs.requirePhoto) { prefs.requirePhoto = it }
        switch(R.id.sw_off_dismiss, prefs.offOnDismiss) { prefs.offOnDismiss = it }
        switch(R.id.sw_bypass, prefs.bypassSilent) { prefs.bypassSilent = it }
        switch(R.id.sw_vibrate, prefs.vibrate) { prefs.vibrate = it }

        findViewById<EditText>(R.id.et_keywords).apply {
            setText(prefs.keywords)
            onTextChanged { prefs.keywords = it }
        }
        findViewById<EditText>(R.id.et_timeout).apply {
            setText(prefs.timeoutSec.toString())
            onTextChanged { s -> s.toIntOrNull()?.let { prefs.timeoutSec = it } }
            setOnFocusChangeListener { _, has -> if (!has) setText(prefs.timeoutSec.toString()) }
        }
        updateKeywordState()

        click(R.id.btn_target) { pickTarget() }
        click(R.id.btn_sound) { pickSystemSound() }
        click(R.id.btn_sound_file) { pickSoundFile() }
        click(R.id.btn_sound_preview) { SoundPlayer.play(this) }
        click(R.id.btn_test_now) { TestAlert.fire(this, 300) }
        click(R.id.btn_test_delay) {
            TestAlert.fire(this, 10_000)
            toast("Lock your phone now. The test alert appears in 10 seconds.")
        }
        click(R.id.btn_clear_log) { AlertLog.clear(this); refreshLog() }
        click(R.id.btn_app_info) {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri()))
        }
    }

    private fun updateKeywordState() {
        findViewById<EditText>(R.id.et_keywords).isEnabled = !prefs.matchAll
    }

    private fun switch(id: Int, value: Boolean, onChange: (Boolean) -> Unit) {
        findViewById<Switch>(id).apply {
            isChecked = value
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
    }

    private fun click(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }

    // ---------------------------------------------------------------- setup checklist

    private fun refreshSetup() {
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val steps = mutableListOf<Step>()

        steps += Step(
            "Notification access",
            "Lets Hub Alert see Secure Hub's alerts and clear them when you tap Dismiss.",
            nm.isNotificationListenerAccessGranted(ComponentName(this, HubListenerService::class.java)),
            0, "Grant"
        ) { openListenerSettings() }

        if (Build.VERSION.SDK_INT >= 33) {
            steps += Step(
                "Allow notifications",
                "Needed to open the overlay on the lock screen.",
                nm.areNotificationsEnabled(), 0, "Allow"
            ) { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF) }
        }

        if (Build.VERSION.SDK_INT >= 34) {
            steps += Step(
                "Full-screen alerts",
                "Lets the overlay open over the lock screen and wake the screen.",
                nm.canUseFullScreenIntent(), 0, "Allow"
            ) {
                if (!open(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri()))) openAppInfo()
            }
        }

        steps += Step(
            "Screen-off service",
            "Turns the screen off after Dismiss or the timer. In Accessibility, open " +
                "Hub Alert (it may be under \"Downloaded apps\") and turn it on.",
            ScreenControl.accessibilityEnabled(this), 0, "Turn on"
        ) { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

        steps += Step(
            "Display over other apps",
            "Recommended. A backup way to open the overlay.",
            Settings.canDrawOverlays(this), 1, "Allow"
        ) { open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri())) }

        steps += Step(
            "No battery restrictions",
            "Recommended. Stops Android from putting Hub Alert to sleep.",
            pm.isIgnoringBatteryOptimizations(packageName), 1, "Allow"
        ) {
            @Suppress("BatteryLife")
            val ok = open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri()))
            if (!ok) open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }

        val admin = ScreenControl.adminActive(this)
        steps += Step(
            "Backup screen-off (device admin)",
            if (admin) "On. After it locks, your phone may ask for the PIN instead of fingerprint."
            else "Optional. Only use this if the screen-off service keeps turning itself off. " +
                "After it locks, your phone may ask for the PIN instead of fingerprint.",
            admin, 2, if (admin) "Remove" else "Turn on"
        ) {
            if (admin) {
                getSystemService(DevicePolicyManager::class.java).removeActiveAdmin(ScreenControl.adminComponent(this))
                AlertController.main.postDelayed({ refreshSetup() }, 500)
            } else {
                open(
                    Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, ScreenControl.adminComponent(this))
                        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Used only to turn the screen off after an alert.")
                )
            }
        }

        val list = findViewById<LinearLayout>(R.id.setup_list)
        list.removeAllViews()
        val inflater = LayoutInflater.from(this)
        steps.forEachIndexed { i, s ->
            if (i > 0) list.addView(divider())
            val row = inflater.inflate(R.layout.item_step, list, false)
            val icon = row.findViewById<TextView>(R.id.step_icon)
            row.findViewById<TextView>(R.id.step_title).text = s.title
            row.findViewById<TextView>(R.id.step_desc).text = s.desc
            val btn = row.findViewById<Button>(R.id.step_btn)
            btn.text = s.button
            btn.setOnClickListener { s.action() }
            when {
                s.done -> {
                    icon.text = "✓"
                    icon.backgroundTintList = ColorStateList.valueOf(getColor(R.color.ok))
                    btn.visibility = if (s.level == 2) View.VISIBLE else View.GONE
                }
                s.level == 0 -> {
                    icon.text = "!"
                    icon.backgroundTintList = ColorStateList.valueOf(getColor(R.color.warn))
                }
                else -> {
                    icon.text = "•"
                    icon.backgroundTintList = ColorStateList.valueOf(getColor(R.color.idle))
                }
            }
            list.addView(row)
        }

        val missing = steps.count { it.level == 0 && !it.done }
        val status = findViewById<TextView>(R.id.setup_status)
        status.text = if (missing == 0) "Ready. Alerts will appear on your lock screen."
        else "$missing required step${if (missing > 1) "s" else ""} left"
        status.setTextColor(getColor(if (missing == 0) R.color.ok else R.color.warn))

        findViewById<View>(R.id.restricted_card).visibility =
            if (Build.VERSION.SDK_INT >= 33) View.VISIBLE else View.GONE
        findViewById<View>(R.id.xiaomi_note).visibility =
            if (Build.MANUFACTURER.equals("xiaomi", true)) View.VISIBLE else View.GONE
    }

    private fun divider() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        setBackgroundColor(getColor(R.color.divider))
    }

    private fun openListenerSettings() {
        if (Build.VERSION.SDK_INT >= 30) {
            val i = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(this, HubListenerService::class.java).flattenToString()
            )
            if (open(i)) return
        }
        open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun openAppInfo() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri()))

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF && grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            // Android stops showing the prompt after two refusals; send the user to settings.
            open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        refreshSetup()
    }

    // ---------------------------------------------------------------- watched app

    private fun refreshTarget() {
        val pkg = prefs.targetPackage
        val label = TargetApps.label(this, pkg)
        findViewById<TextView>(R.id.target_name).text = label ?: "Not installed"
        findViewById<TextView>(R.id.target_pkg).text =
            if (label != null) pkg else "$pkg was not found on this phone. Tap Change to pick the app."
    }

    private fun pickTarget() {
        val apps = TargetApps.launchableApps(this)
        val names = apps.map { "${it.label}\n${it.pkg}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Which app sends the alerts?")
            .setItems(names) { _, i -> prefs.targetPackage = apps[i].pkg; refreshTarget() }
            .setNeutralButton("Reset to Secure Hub") { _, _ ->
                prefs.targetPackage = Prefs.DEFAULT_PACKAGE
                refreshTarget()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- sound

    private fun refreshSound() {
        findViewById<TextView>(R.id.sound_name).text = SoundPlayer.name(this, prefs.soundUri())
    }

    private fun pickSystemSound() {
        val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_NOTIFICATION_URI)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, prefs.soundUri())
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Alert sound")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_SOUND)
        } catch (e: ActivityNotFoundException) {
            toast("No sound picker on this phone. Use Audio file instead.")
        }
    }

    private fun pickSoundFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("audio/*")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_SOUND_FILE)
        } catch (e: ActivityNotFoundException) {
            toast("No file picker available")
        }
    }

    @Deprecated("Platform API is fine here")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_SOUND -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= 33)
                    data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
                else data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                prefs.setSoundUri(uri)
            }
            REQ_SOUND_FILE -> {
                val uri = data?.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (ignored: Exception) {
                }
                prefs.setSoundUri(uri)
            }
        }
        refreshSound()
    }

    // ---------------------------------------------------------------- log

    private fun refreshLog() {
        val list = findViewById<LinearLayout>(R.id.log_list)
        list.removeAllViews()
        val entries = AlertLog.all(this)
        if (entries.isEmpty()) {
            list.addView(logText("Nothing yet. Notifications from the watched app will be listed here, " +
                "so you can see what was shown and why.", R.color.text2))
            return
        }
        val fmt = DateFormat.getTimeFormat(this)
        val dfmt = DateFormat.getMediumDateFormat(this)
        entries.forEachIndexed { i, e ->
            if (i > 0) list.addView(divider())
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val p = dp(14)
                setPadding(p, dp(10), p, dp(10))
            }
            val photo = when (e.photo) {
                "photo" -> "photo"
                "thumbnail" -> "small image"
                else -> "no image"
            }
            box.addView(logText("${dfmt.format(Date(e.time))} ${fmt.format(Date(e.time))} · $photo", R.color.text2, 12f))
            box.addView(logText(e.title.ifBlank { "(no title)" }, R.color.text, 15f))
            if (e.text.isNotBlank()) box.addView(logText(e.text, R.color.text2, 13f))
            box.addView(logText(e.result, if (e.result.startsWith("Shown")) R.color.ok else R.color.warn, 13f))
            list.addView(box)
        }
    }

    private fun logText(s: String, color: Int, size: Float = 14f) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(getColor(color))
        if (color == R.color.text2 && size == 14f) setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    // ---------------------------------------------------------------- utils

    private fun pkgUri(): Uri = Uri.parse("package:$packageName")

    private fun open(i: Intent): Boolean = try {
        startActivity(i)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_NOTIF = 10
        private const val REQ_SOUND = 11
        private const val REQ_SOUND_FILE = 12
    }
}
