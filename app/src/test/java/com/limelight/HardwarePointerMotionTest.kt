package com.limelight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwarePointerMotionTest {
    @Test
    fun `slow motion keeps a gain near one`() {
        val gain = HardwarePointerMotion.gain(distanceCounts = 1f, elapsedMs = 8, speedPercent = 100)
        assertTrue(gain in 1f..1.2f)
    }

    @Test
    fun `fast motion is capped at four times`() {
        assertEquals(4f, HardwarePointerMotion.gain(80f, 8, 100), 0.0001f)
        assertEquals(4f, HardwarePointerMotion.gain(800f, 8, 100), 0.0001f)
    }

    @Test
    fun `pointer speed scales the accelerated gain`() {
        val base = HardwarePointerMotion.gain(10f, 8, 100)
        assertEquals(base * 2f, HardwarePointerMotion.gain(10f, 8, 200), 0.0001f)
        assertEquals(4f * 3f, HardwarePointerMotion.gain(800f, 8, 1000), 0.0001f)
    }

    @Test
    fun `a pause starts a new movement at the nominal interval`() {
        assertEquals(
            HardwarePointerMotion.gain(10f, 8, 100),
            HardwarePointerMotion.gain(10f, 5_000, 100),
            0.0001f
        )
    }
}
