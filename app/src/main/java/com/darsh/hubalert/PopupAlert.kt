package com.darsh.hubalert

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.util.AttributeSet
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.DisplayCutout
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.Surface
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Date
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The pop-up shown over other apps ("Display over other apps") while the phone is unlocked.
 * It grows out of the front camera hole, is mostly the photo at the photo's own shape, has
 * Dismiss and Open app side by side, and hides itself after [SHOW_MS].
 */
object PopupAlert {
    const val SHOW_MS = 15_000L

    private var popup: Popup? = null

    /** One window context for the whole process, so window tokens are not created per alert. */
    @SuppressLint("StaticFieldLeak") // application-scoped
    private var windowCtx: Context? = null

    val isShowing: Boolean get() = popup?.closing == false

    /** Why the pop-up can't be used, or null when it can. */
    fun unavailableReason(ctx: Context): String? = when {
        !Prefs(ctx).popupWhenUnlocked -> "pop-up is turned off"
        ScreenOffService.instance == null && !Settings.canDrawOverlays(ctx) ->
            "pop-up needs the Screen-off service or Display over other apps"
        else -> null
    }

    /** Shows [a], or updates the pop-up that is already on screen. */
    fun show(ctx: Context, a: Alert) {
        val app = ctx.applicationContext
        AlertController.main.post {
            val p = popup
            if (p != null && !p.closing) {
                p.update(a)
                return@post
            }
            p?.removeNow()
            // Through the Screen-off (accessibility) service the pop-up is drawn above everything,
            // notification banners and the status bar included. "Display over other apps" windows
            // always stay below banners, so that is only the backup.
            val service = ScreenOffService.instance
            if (service == null && !Settings.canDrawOverlays(app)) {
                Log.w("HubAlert", "Could not show the pop-up: no Screen-off service and no Display over other apps")
                return@post
            }
            popup = try {
                Popup(app, service ?: windowContext(app), a, aboveBanners = service != null).also { it.open() }
            } catch (e: Exception) {
                Log.w("HubAlert", "Could not show the pop-up", e)
                null
            }
        }
    }

    /** Takes the pop-up away at once and leaves Secure Hub's notification alone. */
    fun hideNow(reason: String) {
        popup?.close(reason, clearFromShade = false, animate = false)
    }

    /** The Screen-off service was turned off: Android removes its windows, so let go of the pop-up. */
    fun serviceStopped() {
        AlertController.main.post {
            popup?.takeIf { it.aboveBanners }?.close("screen-off service stopped", clearFromShade = false, animate = false)
        }
    }

    internal fun removed(p: Popup) {
        if (popup === p) popup = null
    }

    private fun windowContext(app: Context): Context {
        windowCtx?.let { return it }
        val c = if (Build.VERSION.SDK_INT >= 30) {
            val d = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            app.createDisplayContext(d).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            app
        }
        windowCtx = c
        return c
    }
}

/** One pop-up on screen. Lives on the main thread. */
internal class Popup(
    private val app: Context,
    base: Context,
    private var alert: Alert,
    /** Shown through the accessibility service: above notification banners and the status bar. */
    val aboveBanners: Boolean,
) {

    private companion object {
        const val TAG = "HubAlert"
        val RESIZE: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

        // Coming in: a black drop swells out of the camera hole, then springs open into the card.
        const val EMERGE_MS = 170f
        const val SPRING_MS = 720f
        /** Lets the card overshoot its size by about a tenth and settle back: the bounce. */
        val SPRING = Spring(damping = 0.58, peakMs = 260.0, durationMs = SPRING_MS.toDouble())
        /** How much of the spring's overshoot becomes extra size (all of it would push the card off screen). */
        const val BOUNCE = 0.45f

        // Going away: a small breath in, back down to the drop, then up into the hole.
        const val INHALE_MS = 90f
        const val SHRINK_MS = 240f
        const val SWALLOW_MS = 150f
        const val INHALE = 0.035f
        val DECELERATE: TimeInterpolator = PathInterpolator(0.2f, 0.8f, 0.4f, 1f)
        val ACCELERATE: TimeInterpolator = PathInterpolator(0.5f, 0f, 0.85f, 0.6f)

        /**
         * The drop is a capsule stretched down out of the hole, a little wider than it so the hole sits
         * inside its rounded top: its width, and how far it reaches below the hole, in hole diameters.
         */
        const val DROP_WIDTH = 1.2f
        const val DROP_REACH = 0.6f

        /**
         * Camera holes measured from phones' own display settings (config_mainBuiltInDisplayCutout),
         * for when the phone doesn't tell apps where its hole is, or only gives the box around it.
         */
        val KNOWN_HOLES = listOf(
            // OnePlus Nord CE 2 Lite 5G (OP535DL1, "oscar"; CPH2381, CPH2409): a 68 px circle centred
            // 99 px from the left and 68.5 px from the top of its 1080 x 2412 screen.
            KnownHole(setOf("OP535DL1", "oscar"), setOf("CPH2381", "CPH2409"), 1080, 99f, 68.5f, 34f),
        )
    }

    var closing = false
        private set

    private val ctx: Context =
        DynamicColors.wrapContextIfAvailable(ContextThemeWrapper(base, R.style.Theme_HubAlert_Overlay))
    private val wm = base.getSystemService(WindowManager::class.java)
    private val dp = ctx.resources.displayMetrics.density

    @SuppressLint("InflateParams") // a window root has no parent
    private val root: View = LayoutInflater.from(ctx).inflate(R.layout.popup_alert, null)
    private val morph: MorphLayout = root.findViewById(R.id.popup_morph)
    private val card: LinearLayout = root.findViewById(R.id.popup_card)
    private val photoFrame: View = root.findViewById(R.id.popup_photo_frame)
    private val photo: ImageView = root.findViewById(R.id.popup_photo)
    private val noPhoto: TextView = root.findViewById(R.id.popup_no_photo)
    private val progress: LinearProgressIndicator = root.findViewById(R.id.popup_progress)
    private val dismiss: View = root.findViewById(R.id.popup_dismiss)
    private val openApp: View = root.findViewById(R.id.popup_open)

    private val surface = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainer, Color.DKGRAY)

    /** The camera hole, in window coordinates (a circle). The card comes out of it and goes back into it. */
    private val hole = RectF()
    /** Where [hole] came from, for the log: the phone's cutout, the list of known phones, or a guess. */
    private var holeFrom = ""
    /** A black drop stretched out of the hole: the first step coming in and the last going out. */
    private val drop = RectF()
    /** Where the window really is on screen (it should be the top-left corner). */
    private val windowAt = IntArray(2)
    private val fullElevation = morph.elevation

    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (aboveBanners) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        },
        // What you see never takes a touch or the keyboard: touches go through it to the app or the
        // status bar, except on the card, where the touch area below passes them in.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "HubAlertPopup"
        windowAnimations = 0
        // Draw up into the camera hole area so the animation can start right at the hole.
        layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= 30) {
            fitInsetsTypes = 0
            fitInsetsSides = 0
        }
    }

    /**
     * An invisible window exactly over the card that takes its touches and hands them to the card.
     * The window you see never has to move or change size (which on Android can show a frame of the
     * card in the wrong place), yet touches around the card still reach what is underneath.
     */
    @SuppressLint("ClickableViewAccessibility") // the touches are clicks on the card's own buttons
    private val touchArea = View(ctx).apply {
        setOnTouchListener { _, ev ->
            handOver(ev)
            true
        }
        // For screen readers, which can't reach the window you see: the same two buttons.
        ViewCompat.addAccessibilityAction(this, "Dismiss") { _, _ ->
            close("dismiss", clearFromShade = true)
            true
        }
        ViewCompat.addAccessibilityAction(this, "Open app") { _, _ ->
            openInApp()
            true
        }
    }

    private val touchLp = WindowManager.LayoutParams(
        0,
        0,
        lp.type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSPARENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "HubAlertPopupTouch"
        windowAnimations = 0
        layoutInDisplayCutoutMode = lp.layoutInDisplayCutoutMode
        if (Build.VERSION.SDK_INT >= 30) {
            fitInsetsTypes = 0
            fitInsetsSides = 0
        }
    }

    private val keys = LinkedHashSet<String>()
    private var added = false
    private var touchAdded = false
    /** Height of the window: the top of the screen down to just below the card. */
    private var fullHeight = 0
    private var drawn = false
    private var deadline = 0L
    private var anim: ValueAnimator? = null
    private var receiverOn = false

    private val timeout = Runnable { close("timeout", clearFromShade = false) }

    /**
     * Moves the countdown bar a few times a second; each step is a redraw, so not more often.
     * Also notices the power button straight away: Android marks the phone as not in use the moment
     * it is pressed, before the display (which the listeners below wait for) has gone off.
     */
    private val tick = object : Runnable {
        override fun run() {
            if (!power.isInteractive) {
                close("screen-off", clearFromShade = false, animate = false)
                return
            }
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return
            progress.setProgressCompat((left * 1000 / PopupAlert.SHOW_MS).toInt(), false)
            AlertController.main.postDelayed(this, 250)
        }
    }

    /**
     * Pressing power while it shows: take it away quietly, keep the notification.
     * The display listener hears it the moment the screen goes off; Android's screen-off broadcast
     * can take several seconds on a busy phone, so it is only the backup.
     */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = close("screen-off", clearFromShade = false, animate = false)
    }
    private val displays = app.getSystemService(DisplayManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val displayWatch = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && screenOffNow()) {
                close("screen-off", clearFromShade = false, animate = false)
            }
        }
    }

    private fun screenOffNow(): Boolean {
        if (!power.isInteractive) return true
        return when (displays.getDisplay(Display.DEFAULT_DISPLAY)?.state) {
            Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> true
            else -> false
        }
    }

    init {
        dismiss.setOnClickListener { close("dismiss", clearFromShade = true) }
        openApp.setOnClickListener { openInApp() }
        photoFrame.setOnClickListener { openInApp() }
    }

    fun open() {
        bind(alert)
        layout(alert)
        alert.key?.let { keys.add(it) }
        // Start as a black dot exactly over the camera hole, with no shadow (it would ring the hole).
        frame(hole, hole.width() / 2f, 0f, 0f, 0f)
        wm.addView(root, lp)
        added = true
        try {
            wm.addView(touchArea, touchLp)
            touchAdded = true
        } catch (e: Exception) {
            Log.w(TAG, "Could not add the pop-up's touch area", e)
        }
        ContextCompat.registerReceiver(
            app, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        displays.registerDisplayListener(displayWatch, AlertController.main)
        receiverOn = true
        Log.i(TAG, "Pop-up showing \"${alert.title}\" photo=${alert.photo != null} fresh=true onTop=$aboveBanners")
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                drawn = true
                if (closing) return true
                followWindow()
                placeTouchArea(apply = true)
                logLayout()
                animateIn()
                return true
            }
        })
        startTimer()
        SoundPlayer.play(app)
        SoundPlayer.vibrate(app)
    }

    /** A newer alert, or the same one again with its photo: update in place. */
    fun update(a0: Alert) {
        val same = alert.key != null && alert.key == a0.key
        // An update of the same notification brings no new banner: keep the card where it is.
        val a = if (same) a0.copy(bannerDp = alert.bannerDp) else a0
        alert = a
        a.key?.let { keys.add(it) }
        bind(a)
        val old = morph.currentRect(RectF())
        val oldRadius = morph.currentRadius
        layout(a)
        wm.updateViewLayout(root, lp)
        placeTouchArea(apply = true)
        // If it is not on screen yet, it simply comes out of the camera hole at the new size.
        if (drawn) {
            // Glide from the old size to the new one (e.g. the photo arrived and has another shape).
            card.scaleX = 1f
            card.scaleY = 1f
            play(300f, { t ->
                val u = RESIZE.getInterpolation(t / 300f)
                frame(lerp(old, morph.to, u, shapeA), lerp(oldRadius, morph.toRadius, u), 1f, 1f, 1f)
            }) {}
        }
        Log.i(TAG, "Pop-up showing \"${a.title}\" photo=${a.photo != null} fresh=${!same} onTop=$aboveBanners")
        root.post { if (!closing) logLayout() }
        if (!same) {
            startTimer()
            SoundPlayer.play(app)
            SoundPlayer.vibrate(app)
        }
    }

    fun close(reason: String, clearFromShade: Boolean, animate: Boolean = true) {
        if (closing) return
        closing = true
        AlertController.main.removeCallbacks(tick)
        AlertController.main.removeCallbacks(timeout)
        SoundPlayer.stop()
        unregister()
        val ks = keys.toList()
        if (clearFromShade) HubListenerService.dismissKeys(ks)
        keys.clear()
        val late = if (reason == "timeout") " late=${SystemClock.elapsedRealtime() - deadline}ms" else ""
        Log.i(TAG, "Pop-up closed: reason=$reason clearedFromShade=${if (clearFromShade) ks.size else 0}$late")
        if (!animate) {
            removeNow()
            return
        }
        // Back into the camera hole; touches already go to what's underneath.
        removeTouchArea()
        animateOut { removeNow() }
    }

    fun removeNow() {
        closing = true
        anim?.cancel()
        AlertController.main.removeCallbacks(tick)
        AlertController.main.removeCallbacks(timeout)
        unregister()
        removeTouchArea()
        if (added) {
            added = false
            try {
                wm.removeViewImmediate(root)
            } catch (e: Exception) {
                Log.w(TAG, "Could not remove the pop-up", e)
            }
        }
        PopupAlert.removed(this)
    }

    private fun openInApp() {
        if (closing) return
        val a = alert
        val opened = AppOpener.open(app, a)
        Log.i(TAG, "Pop-up Open app: opened=$opened")
        if (!opened) Toast.makeText(app, "Couldn't open ${a.appLabel}", Toast.LENGTH_SHORT).show()
        close("open-app", clearFromShade = false)
    }

    private fun startTimer() {
        deadline = SystemClock.elapsedRealtime() + PopupAlert.SHOW_MS
        AlertController.main.removeCallbacks(tick)
        AlertController.main.removeCallbacks(timeout)
        AlertController.main.postDelayed(timeout, PopupAlert.SHOW_MS)
        AlertController.main.post(tick)
    }

    private fun unregister() {
        if (!receiverOn) return
        receiverOn = false
        displays.unregisterDisplayListener(displayWatch)
        try {
            app.unregisterReceiver(screenOff)
        } catch (ignored: Exception) {
        }
    }

    private fun bind(a: Alert) {
        // Nothing is written over the photo; the words are only read out by screen readers.
        val time = DateFormat.getTimeFormat(app).format(Date(a.time))
        photoFrame.contentDescription = listOf(a.title.ifBlank { "Person detected" }, a.text, a.appLabel, time)
            .filter { it.isNotBlank() }.joinToString(", ")
        touchArea.contentDescription = photoFrame.contentDescription
        if (a.photo != null) {
            photo.setImageBitmap(a.photo)
            noPhoto.visibility = View.GONE
        } else {
            photo.setImageDrawable(null)
            noPhoto.visibility = View.VISIBLE
        }
    }

    // ------------------------------------------------------------------ layout

    private class Screen(val w: Int, val h: Int, val insets: Rect, val cutout: DisplayCutout?)

    private fun screen(): Screen {
        if (Build.VERSION.SDK_INT >= 30) {
            val m = wm.maximumWindowMetrics
            val wi = m.windowInsets
            val i = wi.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return Screen(m.bounds.width(), m.bounds.height(), Rect(i.left, i.top, i.right, i.bottom), wi.displayCutout)
        }
        @Suppress("DEPRECATION")
        val d = wm.defaultDisplay
        val p = Point()
        @Suppress("DEPRECATION")
        d.getRealSize(p)
        val cut = if (Build.VERSION.SDK_INT >= 29) d.cutout else null
        val top = maxOf(systemDimen("status_bar_height"), cut?.safeInsetTop ?: 0)
        val bottom = if (p.y >= p.x) systemDimen("navigation_bar_height") else 0
        return Screen(p.x, p.y, Rect(0, top, 0, bottom), cut)
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun systemDimen(name: String): Int {
        val res = app.resources
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id != 0) res.getDimensionPixelSize(id) else 0
    }

    /** Where the front camera hole is. On phones without one, a spot at the top left. */
    /**
     * Finds the camera hole. Best is the phone's own outline of it; if the phone only gives the box
     * the hole sits in (or nothing), a phone measured beforehand uses its known hole; else a guess.
     */
    private fun findHole(s: Screen) {
        val c = s.cutout
        var box: RectF? = null
        if (c != null && Build.VERSION.SDK_INT >= 31) {
            c.cutoutPath?.let { path ->
                val b = RectF()
                path.computeBounds(b, true)
                if (!b.isEmpty) box = b
            }
        }
        if (box == null && c != null) c.boundingRects.filter { !it.isEmpty }.minByOrNull { it.top }?.let { box = RectF(it) }
        val b = box
        val known = knownHole(s)
        val r = when {
            b != null && looksLikeHole(b, s) -> b.also { holeFrom = "phone" }
            known != null -> known.also { holeFrom = "known phone" }
            b != null -> b.also { holeFrom = "phone box" }
            else -> {
                holeFrom = "guess"
                val bar = if (s.insets.top > 0) s.insets.top.toFloat() else 24 * dp
                RectF(s.insets.left + bar * 0.75f, bar * 0.25f, s.insets.left + bar * 1.25f, bar * 0.75f)
            }
        }
        val d = min(r.width(), r.height())
        val cx = r.centerX() - windowAt[0]
        val cy = r.centerY() - windowAt[1]
        hole.set(cx - d / 2, cy - d / 2, cx + d / 2, cy + d / 2)
        val half = d * DROP_WIDTH / 2
        drop.set(cx - half, cy - half, cx + half, cy + d / 2 + d * DROP_REACH)
    }

    /** A camera hole is round and away from the screen's edges; a box from the corner is only the area around it. */
    private fun looksLikeHole(b: RectF, s: Screen): Boolean =
        abs(b.width() - b.height()) <= 0.2f * max(b.width(), b.height()) &&
            b.left > 1f && b.top > 1f && b.right < s.w - 1f

    private fun knownHole(s: Screen): RectF? {
        val k = KNOWN_HOLES.firstOrNull { Build.DEVICE in it.devices || Build.PRODUCT in it.devices || Build.MODEL in it.models }
            ?: return null
        // Measured upright; the same hole at another screen resolution scales with the width.
        if (displays.getDisplay(Display.DEFAULT_DISPLAY)?.rotation != Surface.ROTATION_0 || s.w > s.h) return null
        val f = s.w.toFloat() / k.screenW
        return RectF((k.cx - k.r) * f, (k.cy - k.r) * f, (k.cx + k.r) * f, (k.cy + k.r) * f)
    }

    /** The hole is in screen coordinates; if the phone put the window anywhere but the corner, follow it. */
    private fun followWindow() {
        val at = IntArray(2)
        morph.getLocationOnScreen(at)
        if (at[0] == windowAt[0] && at[1] == windowAt[1]) return
        Log.i(TAG, "Pop-up window is at ${at[0]},${at[1]}, not the screen corner: moving the hole to match")
        val dx = (at[0] - windowAt[0]).toFloat()
        val dy = (at[1] - windowAt[1]).toFloat()
        at.copyInto(windowAt)
        hole.offset(-dx, -dy)
        drop.offset(-dx, -dy)
    }

    /** Sizes the card so it is mostly photo, at the photo's shape, within the top half of the screen. */
    private fun layout(a: Alert) {
        val s = screen()
        findHole(s)
        val margin = (12 * dp).roundToInt()
        val availW = s.w - s.insets.left - s.insets.right - 2 * margin
        val cardW = min(availW, (560 * dp).roundToInt())
        val left = s.insets.left + margin + (availW - cardW) / 2
        val highest = maxOf(s.insets.top, hole.bottom.roundToInt()) + (8 * dp).roundToInt()
        // Drawn above banners, the card sits at the top. Only as a "Display over other apps" window,
        // which Secure Hub's own banner would cover for its first few seconds, does it start below
        // that banner. Android puts the banner just under the status bar.
        val belowBanner = if (!aboveBanners && a.bannerDp > 0) s.insets.top + ((8 + a.bannerDp + 8) * dp).roundToInt() else 0
        val top = maxOf(highest, belowBanner)
        val innerW = cardW - card.paddingLeft - card.paddingRight

        // Height of everything except the photo.
        setPhotoSize(innerW, 0)
        card.measure(
            View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val chrome = card.measuredHeight

        val portrait = s.h >= s.w
        // Upper half of the screen; moved down below the banner, it may reach a little further so the
        // photo keeps its size.
        val maxBottom = if (portrait) {
            minOf(s.h / 2 + (top - highest), (s.h * 0.62f).roundToInt())
        } else {
            s.h - s.insets.bottom - margin
        }
        val maxPhotoH = maxOf(maxBottom - top - chrome, (120 * dp).roundToInt())
        val bmp = a.photo
        val aspect = if (bmp != null && bmp.width > 0 && bmp.height > 0) bmp.width.toFloat() / bmp.height else 16f / 9f
        var pw = innerW
        var ph = (innerW / aspect).roundToInt()
        if (ph > maxPhotoH) {
            ph = maxPhotoH
            pw = (ph * aspect).roundToInt()
        }
        setPhotoSize(pw, ph)
        val cardH = chrome + ph

        card.layoutParams = FrameLayout.LayoutParams(cardW, cardH).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = left
            topMargin = top
        }
        morph.to.set(left.toFloat(), top.toFloat(), (left + cardW).toFloat(), (top + cardH).toFloat())
        morph.toRadius = 28 * dp
        // Full width from the top of the screen, so the card can grow out of the camera hole.
        fullHeight = top + cardH + (24 * dp).roundToInt()
        morph.layoutParams = FrameLayout.LayoutParams(s.w, fullHeight)
        lp.x = 0
        lp.y = 0
        lp.width = WindowManager.LayoutParams.MATCH_PARENT
        lp.height = fullHeight
        placeTouchArea(apply = false)
    }

    /** Puts the touch area exactly over the card (on screen). */
    private fun placeTouchArea(apply: Boolean) {
        val r = morph.to
        touchLp.x = r.left.roundToInt() + windowAt[0]
        touchLp.y = r.top.roundToInt() + windowAt[1]
        touchLp.width = r.width().roundToInt()
        touchLp.height = r.height().roundToInt()
        if (apply && touchAdded) wm.updateViewLayout(touchArea, touchLp)
    }

    /** A touch on the touch area, handed to the card in the window you see (same place on screen). */
    private fun handOver(ev: MotionEvent) {
        if (closing) return
        val e = MotionEvent.obtain(ev)
        e.offsetLocation((touchLp.x - windowAt[0]).toFloat(), (touchLp.y - windowAt[1]).toFloat())
        root.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun removeTouchArea() {
        if (!touchAdded) return
        touchAdded = false
        try {
            wm.removeViewImmediate(touchArea)
        } catch (e: Exception) {
            Log.w(TAG, "Could not remove the pop-up's touch area", e)
        }
    }

    private fun setPhotoSize(w: Int, h: Int) {
        val p = photoFrame.layoutParams as LinearLayout.LayoutParams
        p.width = w
        p.height = h
        p.gravity = Gravity.CENTER_HORIZONTAL
        photoFrame.layoutParams = p
    }

    private fun logLayout() {
        fun box(v: View): String {
            val xy = IntArray(2)
            v.getLocationOnScreen(xy)
            return "${xy[0]},${xy[1]},${xy[0] + v.width},${xy[1] + v.height}"
        }
        val win = IntArray(2)
        morph.getLocationOnScreen(win)
        fun r(f: RectF) = "${(f.left + win[0]).roundToInt()},${(f.top + win[1]).roundToInt()}," +
            "${(f.right + win[0]).roundToInt()},${(f.bottom + win[1]).roundToInt()}"
        Log.i(
            TAG,
            "Pop-up layout: hole=${r(hole)} holeFrom=$holeFrom drop=${r(drop)} card=${r(morph.to)} " +
                "photo=${box(photoFrame)} dismiss=${box(dismiss)} open=${box(openApp)} banner=${alert.bannerDp}dp " +
                "onTop=$aboveBanners"
        )
    }

    // ------------------------------------------------------------------ animation

    private val shapeA = RectF()
    private val shapeB = RectF()
    private val outFrom = RectF()
    private var outFromRadius = 0f
    private var outFromColor = 1f
    private var outFromContent = 1f
    private var outFromLift = 1f
    private var colorNow = 0f
    private var bounced = false

    /**
     * Draws one step: the shape [r] with corners [radius]; its color from black (like the hole, at 0)
     * to the card's own (1); the photo and buttons from hidden to shown; the shadow from none to full.
     */
    private fun frame(r: RectF, radius: Float, color: Float, content: Float, lift: Float) {
        morph.setShape(r, radius)
        colorNow = color.coerceIn(0f, 1f)
        morph.setBackgroundColor(ColorUtils.blendARGB(Color.BLACK, surface, colorNow))
        card.alpha = content.coerceIn(0f, 1f)
        morph.elevation = fullElevation * lift.coerceIn(0f, 1f)
    }

    /** The photo and buttons swell and settle with the card's bounce. */
    private fun scaleContent(k: Float) {
        card.pivotX = card.width / 2f
        card.pivotY = card.height / 2f
        card.scaleX = k
        card.scaleY = k
    }

    /**
     * Out of the camera hole: a black drop swells out of it, then springs open into the card,
     * overshooting a little and settling (the bounce). Color, photo and shadow come in on the way.
     */
    private fun animateIn() {
        bounced = false
        play(EMERGE_MS + SPRING_MS, ::enterStep) {
            scaleContent(1f)
            frame(morph.to, morph.toRadius, 1f, 1f, 1f)
        }
    }

    private fun enterStep(t: Float) {
        if (t < EMERGE_MS) {
            val r = lerp(hole, drop, DECELERATE.getInterpolation(t / EMERGE_MS), shapeA)
            frame(r, r.width() / 2f, 0f, 0f, 0f)
            return
        }
        val s = SPRING.getInterpolation((t - EMERGE_MS) / SPRING_MS)
        if (s >= 1f) bounced = true
        if (bounced) {
            // Fully open: from here it only swells and settles around its own centre.
            val k = 1f + (s - 1f) * BOUNCE
            scaleContent(k)
            frame(grow(morph.to, k, shapeA), morph.toRadius, 1f, 1f, 1f)
        } else {
            frame(lerp(drop, morph.to, s, shapeA), lerp(drop.width() / 2f, morph.toRadius, s), (s - 0.08f) / 0.4f, (s - 0.45f) / 0.45f, s)
        }
    }

    /** Back into the camera hole: a small breath in, down to the black drop, then up into the hole. */
    private fun animateOut(done: () -> Unit) {
        morph.currentRect(outFrom)
        outFromRadius = morph.currentRadius
        outFromColor = colorNow
        outFromContent = card.alpha
        outFromLift = morph.elevation / fullElevation.coerceAtLeast(0.01f)
        val startScale = card.scaleX
        play(INHALE_MS + SHRINK_MS + SWALLOW_MS, { t -> exitStep(t, startScale) }) { done() }
    }

    private fun exitStep(t: Float, startScale: Float) {
        when {
            t < INHALE_MS -> {
                val u = DECELERATE.getInterpolation(t / INHALE_MS)
                scaleContent(startScale * (1f + INHALE * u))
                frame(grow(outFrom, 1f + INHALE * u, shapeA), outFromRadius, outFromColor, outFromContent * (1f - u), outFromLift)
            }
            t < INHALE_MS + SHRINK_MS -> {
                val u = ACCELERATE.getInterpolation((t - INHALE_MS) / SHRINK_MS)
                val r = lerp(grow(outFrom, 1f + INHALE, shapeB), drop, u, shapeA)
                frame(r, lerp(outFromRadius, drop.width() / 2f, u), outFromColor * (1f - u / 0.6f), 0f, outFromLift * (1f - u))
            }
            else -> {
                // Smaller than the hole at the end, so nothing is left showing around it.
                val u = ACCELERATE.getInterpolation(((t - INHALE_MS - SHRINK_MS) / SWALLOW_MS).coerceAtMost(1f))
                val r = lerp(drop, grow(hole, 0.9f, shapeB), u, shapeA)
                frame(r, r.width() / 2f, 0f, 0f, 0f)
            }
        }
    }

    /** Calls [step] with the time in ms (as at normal animation speed) over [ms], then [end]. */
    private fun play(ms: Float, step: (Float) -> Unit, end: () -> Unit) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, ms).apply {
            duration = ms.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { step(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) end()
                }
            })
            start()
        }
    }

    private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f

    private fun lerp(a: RectF, b: RectF, f: Float, out: RectF): RectF {
        out.set(lerp(a.left, b.left, f), lerp(a.top, b.top, f), lerp(a.right, b.right, f), lerp(a.bottom, b.bottom, f))
        return out
    }

    /** [r] made [k] times its size around its centre. */
    private fun grow(r: RectF, k: Float, out: RectF): RectF {
        val hw = r.width() / 2f * k
        val hh = r.height() / 2f * k
        val cx = r.centerX()
        val cy = r.centerY()
        out.set(cx - hw, cy - hh, cx + hw, cy + hh)
        return out
    }
}

/** A camera hole measured on a phone ([devices] are Build.DEVICE or PRODUCT names), in its pixels. */
internal class KnownHole(
    val devices: Set<String>,
    val models: Set<String>,
    val screenW: Int,
    val cx: Float,
    val cy: Float,
    val r: Float,
)

/**
 * A spring let go at 0 and pulled to 1. With [damping] below 1 it overshoots and settles: a bounce.
 * It is furthest past 1 at [peakMs]; [durationMs] is the whole animation, by when it has settled.
 */
internal class Spring(private val damping: Double, peakMs: Double, private val durationMs: Double) : TimeInterpolator {
    private val wd = PI / (peakMs / 1000.0)
    private val wn = wd / sqrt(1 - damping * damping)

    override fun getInterpolation(x: Float): Float {
        if (x >= 1f) return 1f
        val t = x * durationMs / 1000.0
        val e = exp(-damping * wn * t)
        return (1 - e * (cos(wd * t) + damping * wn / wd * sin(wd * t))).toFloat()
    }
}

/**
 * Holds the card. Its visible shape (and shadow) is a rounded rectangle set step by step by the
 * animation: the camera hole (a circle) at first, then the card ([to]).
 */
class MorphLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    /** Where the card sits once open, and its corner radius. */
    val to = RectF()
    var toRadius = 0f

    private val shape = RectF()
    var currentRadius = 0f
        private set

    fun setShape(r: RectF, radius: Float) {
        shape.set(r)
        currentRadius = radius
        invalidateOutline()
    }

    fun currentRect(out: RectF): RectF {
        out.set(shape)
        return out
    }

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radius = currentRadius.coerceIn(0f, min(shape.width(), shape.height()) / 2f)
                outline.setRoundRect(
                    shape.left.roundToInt(), shape.top.roundToInt(), shape.right.roundToInt(), shape.bottom.roundToInt(), radius
                )
            }
        }
    }
}
