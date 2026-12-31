package com.darsh.hubalert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pop-up's bounce: it must start at the hole, overshoot a little, and end exactly open. */
class SpringTest {
    private val spring = Spring(damping = 0.58, peakMs = 260.0, durationMs = 720.0)

    @Test
    fun startsAtZeroAndEndsAtOne() {
        assertEquals(0f, spring.getInterpolation(0f), 1e-6f)
        assertEquals(1f, spring.getInterpolation(1f), 0f)
        assertEquals(1f, spring.getInterpolation(0.99f), 0.01f)
    }

    @Test
    fun overshootsAboutATenthAtThePeakThenSettles() {
        val peak = (0..720).map { spring.getInterpolation(it / 720f) }.withIndex().maxBy { it.value }
        assertTrue("peak ${peak.value}", peak.value in 1.08f..1.13f)
        assertTrue("peak at ${peak.index} ms", peak.index in 250..270)
        // Then a much smaller dip below 1, and calm by the end.
        val after = (peak.index..720).map { spring.getInterpolation(it / 720f) }
        assertTrue(after.min() > 0.97f)
        assertTrue((650..720).all { kotlin.math.abs(spring.getInterpolation(it / 720f) - 1f) < 0.01f })
    }

    @Test
    fun risesSmoothlyBeforeThePeak() {
        val rise = (0..260).map { spring.getInterpolation(it / 720f) }
        assertTrue(rise.zipWithNext().all { (a, b) -> b >= a })
    }
}
