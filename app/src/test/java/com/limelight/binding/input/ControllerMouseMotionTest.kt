package com.limelight.binding.input

import com.limelight.nvstream.input.ControllerPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerMouseMotionTest {
    @Test
    fun smallDeflectionsAccumulateAtDefaultSpeed() {
        val motion = ControllerMouseMotion()
        var total = 0
        repeat(60) { tick ->
            motion.move(100L + tick * 17, 4915, 0, 0, 0, 100) { dx, _ -> total += dx }
        }
        assertEquals(4, total)
    }

    @Test
    fun sameElapsedTimeProducesSameFullTiltMovementAndPrecisionIsOneQuarter() {
        fun movement(interval: Long, precision: Boolean): Int {
            val motion = ControllerMouseMotion()
            if (precision) motion.updatePrecisionTrigger(0xff.toByte())
            var total = 0
            for (now in 100L..1100 step interval) {
                motion.move(now, 32766, 0, 0, 0, 100) { dx, _ -> total += dx }
            }
            return total
        }

        assertEquals(movement(20, false), movement(50, false))
        assertEquals(325, movement(20, true))
    }

    @Test
    fun dragUsesUnsignedTriggerValuesWithHysteresisAndClearsOnReset() {
        val motion = ControllerMouseMotion()
        assertFalse(motion.updateDragTrigger(127))
        assertTrue(motion.updateDragTrigger(128.toByte()))
        assertTrue(motion.updateDragTrigger(105))
        assertFalse(motion.updateDragTrigger(95))
        assertTrue(motion.updateDragTrigger(255.toByte()))
        motion.reset()
        assertFalse(motion.updateDragTrigger(105))
    }

    @Test
    fun analogScrollKeepsItsCadenceWithoutCatchingUpAfterAStall() {
        val motion = ControllerMouseMotion()
        val scroll = mutableListOf<Short>()

        for (now in listOf(100L, 117L, 151L, 400L, 417L, 450L)) {
            motion.scrollWithStick(now, 0, -32766) { _, vertical -> scroll.add(vertical) }
        }

        assertEquals(List(4) { (-64).toShort() }, scroll)
    }

    @Test
    fun dpadRepeatsEachHeldDirectionAndStopsOnReleaseOrReset() {
        val motion = ControllerMouseMotion()
        val up = ControllerPacket.UP_FLAG
        val right = ControllerPacket.RIGHT_FLAG
        assertEquals(up, motion.updateDpad(100, up))
        assertEquals(0, motion.updateDpad(150, up))
        assertEquals(right, motion.updateDpad(200, up or right))
        assertEquals(0, motion.repeatDpad(449))
        assertEquals(up, motion.repeatDpad(450))
        assertEquals(0, motion.updateDpad(500, right))
        assertEquals(0, motion.repeatDpad(535))
        assertEquals(right, motion.repeatDpad(550))
        motion.reset()
        assertEquals(0, motion.repeatDpad(1000))
        assertEquals(right, motion.updateDpad(1000, right))
    }
}
