package com.darsh.hubalert

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SleepModeTest {
    private val prefs = Prefs(ApplicationProvider.getApplicationContext())

    private fun at(h: Int, m: Int) = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m)
    }

    @Test
    fun offByDefault() {
        assertEquals(false, prefs.isSleepingNow(at(2, 0)))
    }

    @Test
    fun windowAcrossMidnight() {
        prefs.sleepEnabled = true
        prefs.sleepStart = 23 * 60
        prefs.sleepEnd = 7 * 60
        assertEquals(false, prefs.isSleepingNow(at(22, 59)))
        assertEquals(true, prefs.isSleepingNow(at(23, 0)))
        assertEquals(true, prefs.isSleepingNow(at(0, 30)))
        assertEquals(true, prefs.isSleepingNow(at(6, 59)))
        assertEquals(false, prefs.isSleepingNow(at(7, 0)))
        assertEquals(false, prefs.isSleepingNow(at(13, 0)))
    }

    @Test
    fun windowSameDay() {
        prefs.sleepEnabled = true
        prefs.sleepStart = 13 * 60
        prefs.sleepEnd = 15 * 60 + 30
        assertEquals(false, prefs.isSleepingNow(at(12, 59)))
        assertEquals(true, prefs.isSleepingNow(at(14, 0)))
        assertEquals(false, prefs.isSleepingNow(at(15, 30)))
    }

    @Test
    fun turnedOffMeansNeverSleeping() {
        prefs.sleepEnabled = false
        prefs.sleepStart = 0
        prefs.sleepEnd = 23 * 60 + 59
        assertEquals(false, prefs.isSleepingNow(at(12, 0)))
    }
}
