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
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Date
import kotlin.math.min
import kotlin.math.roundToInt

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
        // Material 3 motion: "emphasized decelerate" to come in, "emphasized accelerate" to go.
        val ENTER: TimeInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        val EXIT: TimeInterpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
        val RESIZE: TimeInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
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

    /** The camera hole, in window coordinates. The card grows out of it and shrinks back into it. */
    private val hole = RectF()
    private var holeFromCutout = false

    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (aboveBanners) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        },
        // Not focusable and not touch-modal: typing, Back and touches outside go to the app you are using.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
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

    private val keys = LinkedHashSet<String>()
    private var added = false
    /** Window height while it covers the whole width (needed while the card grows out of the hole). */
    private var fullHeight = 0
    /** True while the window is cut down to the card, so touches around it reach what's underneath. */
    private var compact = false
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
        // Start as a black dot exactly over the camera hole.
        morph.from.set(hole)
        morph.fromRadius = hole.width() / 2f
        applyProgress(0f, fromHole = true)
        wm.addView(root, lp)
        added = true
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
                logLayout()
                morphTo(1f, 450, ENTER, fromHole = true) { compactWindow() }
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
        layout(a)
        wm.updateViewLayout(root, lp)
        if (drawn) {
            // Glide from the old size to the new one (e.g. the photo arrived and has another shape).
            morph.from.set(old)
            morph.fromRadius = morph.toRadius
            card.alpha = 1f
            applyProgress(0f, fromHole = false)
            morphTo(1f, 300, RESIZE, fromHole = false) {
                morph.from.set(hole)
                morph.fromRadius = hole.width() / 2f
                compactWindow()
            }
        } else {
            // Not on screen yet: it will still grow out of the camera hole, to the new size.
            morph.from.set(hole)
            morph.fromRadius = hole.width() / 2f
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
        // Shrink back into the camera hole.
        expandWindow()
        morph.from.set(hole)
        morph.fromRadius = hole.width() / 2f
        morphTo(0f, 260, EXIT, fromHole = true) { removeNow() }
    }

    fun removeNow() {
        closing = true
        anim?.cancel()
        AlertController.main.removeCallbacks(tick)
        AlertController.main.removeCallbacks(timeout)
        unregister()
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
    private fun findHole(s: Screen) {
        var r: RectF? = null
        val c = s.cutout
        if (c != null) {
            if (Build.VERSION.SDK_INT >= 31) {
                c.cutoutPath?.let { path ->
                    val b = RectF()
                    path.computeBounds(b, true)
                    if (!b.isEmpty) r = b
                }
            }
            if (r == null) c.boundingRects.filter { !it.isEmpty }.minByOrNull { it.top }?.let { r = RectF(it) }
        }
        holeFromCutout = r != null
        val bar = if (s.insets.top > 0) s.insets.top.toFloat() else 24 * dp
        val box = r ?: RectF(s.insets.left + bar * 0.75f, bar * 0.25f, s.insets.left + bar * 1.25f, bar * 0.75f)
        val d = min(box.width(), box.height())
        hole.set(box.centerX() - d / 2, box.centerY() - d / 2, box.centerX() + d / 2, box.centerY() + d / 2)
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
        compact = true
        expandWindow(apply = false)
    }

    /** The whole top of the screen: needed while the card grows out of the hole or shrinks back. */
    private fun expandWindow(apply: Boolean = true) {
        if (!compact) return
        compact = false
        lp.x = 0
        lp.y = 0
        lp.width = WindowManager.LayoutParams.MATCH_PARENT
        lp.height = fullHeight
        morph.translationX = 0f
        morph.translationY = 0f
        if (apply && added) wm.updateViewLayout(root, lp)
    }

    /**
     * Just the card and its shadow, once it has finished growing. The rest of the window would
     * otherwise swallow touches meant for the app below, or for the status bar.
     */
    private fun compactWindow() {
        if (closing || !added || compact) return
        compact = true
        val pad = (16 * dp).roundToInt()
        val r = morph.to
        val x = (r.left.roundToInt() - pad).coerceAtLeast(0)
        val y = (r.top.roundToInt() - pad).coerceAtLeast(0)
        lp.x = x
        lp.y = y
        lp.width = r.right.roundToInt() + pad - x
        lp.height = r.bottom.roundToInt() + pad - y
        // Keep the card where it is on screen.
        morph.translationX = -x.toFloat()
        morph.translationY = -y.toFloat()
        wm.updateViewLayout(root, lp)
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
            "Pop-up layout: hole=${r(hole)} holeFromCutout=$holeFromCutout card=${r(morph.to)} " +
                "photo=${box(photoFrame)} dismiss=${box(dismiss)} open=${box(openApp)} banner=${alert.bannerDp}dp " +
                "onTop=$aboveBanners"
        )
    }

    // ------------------------------------------------------------------ animation

    private fun applyProgress(p: Float, fromHole: Boolean) {
        morph.progress = p
        if (fromHole) {
            // Black like the hole at first, then the card's own color; the content fades in late.
            morph.setBackgroundColor(ColorUtils.blendARGB(Color.BLACK, surface, (p / 0.5f).coerceIn(0f, 1f)))
            card.alpha = ((p - 0.4f) / 0.6f).coerceIn(0f, 1f)
        } else {
            morph.setBackgroundColor(surface)
        }
    }

    private fun morphTo(target: Float, ms: Long, interp: TimeInterpolator, fromHole: Boolean, end: (() -> Unit)? = null) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(morph.progress, target).apply {
            duration = ms
            interpolator = interp
            addUpdateListener { applyProgress(it.animatedValue as Float, fromHole) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) end?.invoke()
                }
            })
            start()
        }
    }
}

/**
 * Holds the card. Its visible shape (and shadow) is a rounded rectangle that moves from [from]
 * (the camera hole, a circle) to [to] (the card) as [progress] goes from 0 to 1.
 */
class MorphLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    val from = RectF()
    val to = RectF()
    var fromRadius = 0f
    var toRadius = 0f

    var progress = 1f
        set(v) {
            field = v
            invalidateOutline()
        }

    fun currentRect(out: RectF): RectF {
        val p = progress
        out.set(
            from.left + (to.left - from.left) * p,
            from.top + (to.top - from.top) * p,
            from.right + (to.right - from.right) * p,
            from.bottom + (to.bottom - from.bottom) * p,
        )
        return out
    }

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            private val r = RectF()
            override fun getOutline(view: View, outline: Outline) {
                currentRect(r)
                val radius = (fromRadius + (toRadius - fromRadius) * progress)
                    .coerceIn(0f, min(r.width(), r.height()) / 2f)
                outline.setRoundRect(
                    r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt(), radius
                )
            }
        }
    }
}
