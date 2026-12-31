package com.darsh.hubalert

import android.Manifest
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.util.Calendar
import java.util.Date
import com.google.android.material.R as M

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { Prefs(this) }
    private var missingSteps = 0

    private class Step(
        val title: String,
        val desc: String,
        val done: Boolean,
        /** 0 = required, 1 = recommended, 2 = optional */
        val level: Int,
        val button: String,
        val action: () -> Unit,
    )

    private val pickRingtone = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            val uri = r.data?.let {
                IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            }
            prefs.setSoundUri(uri)
            refreshSound()
        }
    }

    private val pickAudioFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (ignored: Exception) {
            }
            prefs.setSoundUri(uri)
            refreshSound()
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Android stops showing the prompt after two refusals; send the user to settings instead.
        if (!granted) {
            open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        refreshSetup()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Ui.padForInsets(findViewById(R.id.scroll), top = false)
        AlertController.ensureChannel(this)
        bindSettings()
        showVersion()
    }

    /** So it is easy to check which version is installed. */
    private fun showVersion() {
        val name = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            null
        }
        findViewById<TextView>(R.id.app_version).text = "Hub Alert ${name ?: ""}".trim()
    }

    /** Keeps the status card right (e.g. "Sleep mode") while this screen stays open. */
    private val clockReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        val clock = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(this, clockReceiver, clock, ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshSetup()
        refreshTarget()
        refreshSound()
        refreshSleep()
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
        unregisterReceiver(clockReceiver)
        if (AlertController.overlay == null) SoundPlayer.stop()
    }

    // ---------------------------------------------------------------- settings

    private fun bindSettings() {
        switch(R.id.sw_enabled, prefs.enabled) { prefs.enabled = it; refreshStatus() }
        switch(R.id.sw_match_all, prefs.matchAll) { prefs.matchAll = it; updateKeywordState() }
        switch(R.id.sw_require_photo, prefs.requirePhoto) { prefs.requirePhoto = it }
        switch(R.id.sw_off_dismiss, prefs.offOnDismiss) { prefs.offOnDismiss = it }
        switch(R.id.sw_popup, prefs.popupWhenUnlocked) { prefs.popupWhenUnlocked = it; refreshStatus() }
        switch(R.id.sw_bypass, prefs.bypassSilent) { prefs.bypassSilent = it }
        switch(R.id.sw_vibrate, prefs.vibrate) { prefs.vibrate = it }
        switch(R.id.sw_sleep, prefs.sleepEnabled) { prefs.sleepEnabled = it; refreshSleep(); refreshStatus() }

        findViewById<EditText>(R.id.et_keywords).apply {
            setText(prefs.keywords)
            doAfterTextChanged { prefs.keywords = it?.toString().orEmpty() }
        }
        findViewById<EditText>(R.id.et_timeout).apply {
            setText(prefs.timeoutSec.toString())
            doAfterTextChanged { s -> s?.toString()?.toIntOrNull()?.let { prefs.timeoutSec = it } }
            setOnFocusChangeListener { _, has -> if (!has) setText(prefs.timeoutSec.toString()) }
        }
        updateKeywordState()

        click(R.id.btn_target) { pickTarget() }
        click(R.id.btn_sound) { pickSystemSound() }
        click(R.id.btn_sound_file) {
            try {
                pickAudioFile.launch(arrayOf("audio/*"))
            } catch (e: ActivityNotFoundException) {
                snack("No file picker available")
            }
        }
        click(R.id.btn_sound_preview) { SoundPlayer.play(this) }
        click(R.id.btn_sleep_start) { pickSleepTime(start = true) }
        click(R.id.btn_sleep_end) { pickSleepTime(start = false) }
        click(R.id.btn_test_now) { TestAlert.fire(this, 300) }
        click(R.id.btn_test_delay) {
            TestAlert.fire(this, 10_000)
            snack("Lock your phone now. The test alert appears in 10 seconds.")
        }
        click(R.id.btn_clear_log) { AlertLog.clear(this); refreshLog() }
        click(R.id.btn_app_info) { openAppInfo() }
    }

    private fun updateKeywordState() {
        findViewById<View>(R.id.til_keywords).isEnabled = !prefs.matchAll
    }

    private fun switch(id: Int, value: Boolean, onChange: (Boolean) -> Unit) {
        findViewById<MaterialSwitch>(id).apply {
            isChecked = value
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
    }

    private fun click(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }

    // ---------------------------------------------------------------- status card

    private fun refreshStatus() {
        val card = findViewById<MaterialCardView>(R.id.status_card)
        val icon = findViewById<ImageView>(R.id.status_icon)
        val title = findViewById<TextView>(R.id.status_title)
        val text = findViewById<TextView>(R.id.status_text)

        val (bgAttr, fgAttr) = when {
            missingSteps > 0 -> M.attr.colorErrorContainer to M.attr.colorOnErrorContainer
            !prefs.enabled -> M.attr.colorSurfaceContainerHighest to M.attr.colorOnSurface
            prefs.isSleepingNow() -> M.attr.colorSecondaryContainer to M.attr.colorOnSecondaryContainer
            else -> M.attr.colorPrimaryContainer to M.attr.colorOnPrimaryContainer
        }
        when {
            missingSteps > 0 -> {
                icon.setImageResource(R.drawable.ic_error)
                title.text = "$missingSteps setup step${if (missingSteps > 1) "s" else ""} left"
                text.text = "Finish the setup below so alerts can appear on your lock screen."
            }
            !prefs.enabled -> {
                icon.setImageResource(R.drawable.ic_circle_outline)
                title.text = "Alerts are off"
                text.text = "Turn alerts on to show Secure Hub detections on your lock screen."
            }
            prefs.isSleepingNow() -> {
                icon.setImageResource(R.drawable.ic_bedtime)
                title.text = "Sleep mode"
                text.text = "Resting until ${timeText(prefs.sleepEnd)}. No alerts until then."
            }
            else -> {
                icon.setImageResource(R.drawable.ic_check_circle)
                title.text = "Ready"
                text.text = if (PopupAlert.unavailableReason(this) == null) {
                    "Person alerts from Secure Hub will appear on your lock screen, and as a pop-up while you use your phone."
                } else {
                    "Person alerts from Secure Hub will appear on your lock screen."
                }
            }
        }
        val bg = MaterialColors.getColor(card, bgAttr)
        val fg = MaterialColors.getColor(card, fgAttr)
        card.setCardBackgroundColor(bg)
        icon.imageTintList = ColorStateList.valueOf(fg)
        title.setTextColor(fg)
        text.setTextColor(fg)
        findViewById<TextView>(R.id.sw_enabled).setTextColor(fg)
        findViewById<MaterialDivider>(R.id.status_divider).dividerColor =
            MaterialColors.compositeARGBWithAlpha(fg, 40)
    }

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
            ) { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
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
            "Turns the screen off after Dismiss or the timer, and shows the pop-up above " +
                "notification banners. In Accessibility, open Hub Alert (it may be under " +
                "\"Downloaded apps\") and turn it on.",
            ScreenControl.accessibilityEnabled(this), 0, "Turn on"
        ) { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

        steps += Step(
            "Display over other apps",
            "Recommended. A backup way to show the pop-up (below notification banners) and to open the overlay.",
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
            "Backup screen-off",
            if (admin) "On (device admin). After it locks, your phone may ask for the PIN instead of fingerprint."
            else "Optional. Only if the screen-off service keeps turning itself off. Uses device admin, " +
                "so after it locks your phone may ask for the PIN instead of fingerprint.",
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
            val icon = row.findViewById<ImageView>(R.id.step_icon)
            row.findViewById<TextView>(R.id.step_title).text = s.title
            row.findViewById<TextView>(R.id.step_desc).text = s.desc
            val btn = row.findViewById<Button>(R.id.step_btn)
            btn.text = s.button
            btn.setOnClickListener { s.action() }
            val (res, attr) = when {
                s.done -> R.drawable.ic_check_circle to androidx.appcompat.R.attr.colorPrimary
                s.level == 0 -> R.drawable.ic_error to androidx.appcompat.R.attr.colorError
                else -> R.drawable.ic_circle_outline to M.attr.colorOutline
            }
            icon.setImageResource(res)
            icon.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(icon, attr))
            btn.visibility = if (s.done && s.level != 2) View.GONE else View.VISIBLE
            list.addView(row)
        }

        missingSteps = steps.count { it.level == 0 && !it.done }
        refreshStatus()

        findViewById<View>(R.id.restricted_card).visibility =
            if (Build.VERSION.SDK_INT >= 33 && missingSteps > 0) View.VISIBLE else View.GONE
        findViewById<View>(R.id.xiaomi_note).visibility =
            if (Build.MANUFACTURER.equals("xiaomi", true)) View.VISIBLE else View.GONE
    }

    private fun divider() = MaterialDivider(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        dividerInsetStart = dp(60)
        dividerInsetEnd = dp(20)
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

    // ---------------------------------------------------------------- watched app

    private fun refreshTarget() {
        val pkg = prefs.targetPackage
        val label = TargetApps.label(this, pkg)
        findViewById<TextView>(R.id.target_name).text = label ?: "Not installed"
        findViewById<TextView>(R.id.target_pkg).text =
            if (label != null) pkg else "$pkg isn't on this phone. Tap Change to pick the app."
        val icon = findViewById<ImageView>(R.id.target_icon)
        try {
            icon.setImageDrawable(packageManager.getApplicationIcon(pkg))
            icon.imageTintList = null
        } catch (e: Exception) {
            icon.setImageResource(R.drawable.ic_shield)
            icon.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(icon, M.attr.colorOnSurfaceVariant))
        }
    }

    private fun pickTarget() {
        val apps = TargetApps.launchableApps(this)
        val names = apps.map { "${it.label}\n${it.pkg}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Which app sends the alerts?")
            .setItems(names) { _, i -> prefs.targetPackage = apps[i].pkg; refreshTarget() }
            .setNeutralButton("Reset to Secure Hub") { _, _ ->
                prefs.targetPackage = Prefs.DEFAULT_PACKAGE
                refreshTarget()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- sleep mode

    private fun refreshSleep() {
        findViewById<Button>(R.id.btn_sleep_start).text = "From ${timeText(prefs.sleepStart)}"
        findViewById<Button>(R.id.btn_sleep_end).text = "Until ${timeText(prefs.sleepEnd)}"
        findViewById<View>(R.id.sleep_times).alpha = if (prefs.sleepEnabled) 1f else 0.5f
    }

    private fun pickSleepTime(start: Boolean) {
        val current = if (start) prefs.sleepStart else prefs.sleepEnd
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(if (DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H)
            .setHour(current / 60)
            .setMinute(current % 60)
            .setTitleText(if (start) "Sleep mode starts at" else "Sleep mode ends at")
            .build()
        picker.addOnPositiveButtonClickListener {
            val v = picker.hour * 60 + picker.minute
            if (start) prefs.sleepStart = v else prefs.sleepEnd = v
            refreshSleep()
            refreshStatus()
        }
        picker.show(supportFragmentManager, "sleep_time")
    }

    private fun timeText(minutes: Int): String {
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
        }
        return DateFormat.getTimeFormat(this).format(c.time)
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
            pickRingtone.launch(i)
        } catch (e: ActivityNotFoundException) {
            snack("No sound picker on this phone. Use Audio file instead.")
        }
    }

    // ---------------------------------------------------------------- log

    private fun refreshLog() {
        val list = findViewById<LinearLayout>(R.id.log_list)
        list.removeAllViews()
        val entries = AlertLog.all(this)
        if (entries.isEmpty()) {
            list.addView(text(
                "Nothing yet. Notifications from the watched app are listed here, so you can see what was shown and why.",
                M.attr.textAppearanceBodyMedium, M.attr.colorOnSurfaceVariant
            ).apply { setPadding(dp(20), dp(18), dp(20), dp(18)) })
            return
        }
        val tf = DateFormat.getTimeFormat(this)
        val df = DateFormat.getMediumDateFormat(this)
        entries.forEachIndexed { i, e ->
            if (i > 0) list.addView(MaterialDivider(this).apply { dividerInsetStart = dp(20); dividerInsetEnd = dp(20) })
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(14), dp(20), dp(14))
            }
            val photo = when (e.photo) {
                "photo" -> "photo"
                "thumbnail" -> "small image"
                else -> "no image"
            }
            box.addView(text("${df.format(Date(e.time))}, ${tf.format(Date(e.time))} · $photo",
                M.attr.textAppearanceLabelMedium, M.attr.colorOnSurfaceVariant))
            box.addView(text(e.title.ifBlank { "(no title)" }, M.attr.textAppearanceTitleSmall, M.attr.colorOnSurface))
            if (e.text.isNotBlank()) box.addView(text(e.text, M.attr.textAppearanceBodyMedium, M.attr.colorOnSurfaceVariant))
            box.addView(text(
                e.result, M.attr.textAppearanceLabelLarge,
                if (e.result.startsWith("Shown")) androidx.appcompat.R.attr.colorPrimary else M.attr.colorOnSurfaceVariant
            ).apply { setPadding(0, dp(4), 0, 0) })
            list.addView(box)
        }
    }

    private fun text(s: String, appearanceAttr: Int, colorAttr: Int) = TextView(this).apply {
        text = s
        val tv = android.util.TypedValue()
        if (theme.resolveAttribute(appearanceAttr, tv, true)) setTextAppearance(tv.resourceId)
        setTextColor(MaterialColors.getColor(this, colorAttr))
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

    private fun snack(s: String) = Snackbar.make(findViewById(R.id.coordinator), s, Snackbar.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
