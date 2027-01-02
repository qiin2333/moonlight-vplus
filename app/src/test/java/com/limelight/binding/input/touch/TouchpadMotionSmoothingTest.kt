package com.limelight.binding.input.touch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadMotionSmoothingTest {
    private val smoothing = TouchpadMotionSmoothing()

    @Test
    fun onlyConfirmedSingleFingerMovementCanBeSmoothed() {
        fun applies(
            percent: Int = 50, pointers: Int = 1, maxPointers: Int = 1,
            moving: Boolean = true, dragging: Boolean = false,
            doubleDrag: Boolean = false, doubleTap: Boolean = false
        ) = TouchpadMotionSmoothing.appliesTo(
            percent, pointers, maxPointers, moving, dragging, doubleDrag, doubleTap
        )
        assertTrue(applies())
        assertFalse(applies(percent = 0))
        assertFalse(applies(pointers = 2, maxPointers = 2))
        assertFalse(applies(maxPointers = 2))
        assertFalse(applies(moving = false))
        assertFalse(applies(dragging = true))
        assertFalse(applies(doubleDrag = true))
        assertFalse(applies(doubleTap = true))
    }

    @Test
    fun stationaryAndSmallAlternatingJitterIsSuppressed() {
        smoothing.reset(100, 100, 20.0, 50)
        listOf(100 to 100, 101 to 99, 99 to 100, 102 to 101, 100 to 100).forEach {
            assertNull(smoothing.move(it.first, it.second, 1.0, 1.0))
        }
    }

    @Test
    fun slowIntentionalMotionAccumulatesInsteadOfDisappearing() {
        smoothing.reset(0, 0, 20.0, 50)
        val motions = (1..100).mapNotNull { smoothing.move(it, 0, 1.0, 1.0) }
        assertTrue(motions.size > 0)
        assertTrue(motions.all { it.dx > 0 && it.dy == 0 })
        assertTrue(motions.sumOf { it.dx } in 45..100)
    }

    @Test
    fun fastMotionPreservesDirectionAndSeparateAxisSensitivity() {
        smoothing.reset(0, 0, 20.0, 50)
        val motion = smoothing.move(100, -100, 2.0, 0.5)!!
        assertTrue(motion.dx in 190..200)
        assertTrue(motion.dy in -50..-45)
    }

    @Test
    fun higherStrengthSuppressesLargerJitter() {
        smoothing.reset(0, 0, 20.0, 25)
        assertTrue(smoothing.move(4, 0, 2.0, 1.0) != null)
        smoothing.reset(0, 0, 20.0, 100)
        assertNull(smoothing.move(4, 0, 2.0, 1.0))
    }

    @Test
    fun resetDoesNotCarryMovementOrFractionAcrossGestures() {
        smoothing.reset(0, 0, 20.0, 50)
        smoothing.move(4, 0, 0.1, 0.1)
        smoothing.reset(1000, -1000, 20.0, 50)
        assertNull(smoothing.move(1001, -999, 2.0, 2.0))
        assertTrue(smoothing.move(1010, -1000, 1.0, 1.0)!!.dx > 0)
    }

    @Test
    fun lowSensitivityRetainsFractionalCounts() {
        smoothing.reset(0, 0, 20.0, 50)
        val motions = (1..200).mapNotNull { smoothing.move(it, 0, 0.1, 0.1) }
        assertTrue(motions.sumOf { it.dx } in 8..20)
    }

    @Test
    fun extremeMovementCannotWrapA16BitMousePacket() {
        smoothing.reset(0, 0, 20.0, 50)
        val motion = smoothing.move(100000, -100000, 10.0, 10.0)!!
        assertEquals(Short.MAX_VALUE.toInt(), motion.dx)
        assertEquals(Short.MIN_VALUE.toInt(), motion.dy)
    }
}
