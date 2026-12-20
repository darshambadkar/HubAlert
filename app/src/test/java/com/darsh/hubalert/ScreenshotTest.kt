package com.darsh.hubalert

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.NestedScrollView
import com.google.android.material.color.MaterialColors
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the screens to PNG files so the UI can be checked without a phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Plain Application: skip wallpaper colors, which Robolectric only fakes.
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class ScreenshotTest {

    private val outDir = File(System.getProperty("user.dir"), "build/screenshots")

    private fun save(v: View, name: String, bg: Int? = null) {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        bg?.let { c.drawColor(it) }
        v.draw(c)
        outDir.mkdirs()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun mainScreens(suffix: String) {
        val a: Activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        save(a.window.decorView, "main$suffix")
        // Whole settings page, top to bottom.
        val scroll = a.findViewById<NestedScrollView>(R.id.scroll)
        val content = scroll.getChildAt(0) as ViewGroup
        save(content, "main_full$suffix", MaterialColors.getColor(content, android.R.attr.colorBackground))
    }

    @Test
    fun mainLight() = mainScreens("")

    @Test
    @Config(qualifiers = "+night")
    fun mainDark() = mainScreens("_dark")

    @Test
    fun overlay() {
        AlertController.current = Alert(
            id = 1, key = null, pkg = Prefs.DEFAULT_PACKAGE, appLabel = "Godrej Secure Hub",
            title = "Human detected", text = "Front door camera", photo = TestAlert.samplePhoto(),
            time = System.currentTimeMillis(), contentIntent = null, isTest = true,
        )
        val a = Robolectric.buildActivity(AlertActivity::class.java).setup().get()
        // Freeze the countdown at 22 s so the picture shows it mid-way.
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(8))
        save(a.window.decorView, "overlay")
    }
}
