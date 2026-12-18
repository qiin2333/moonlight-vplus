package com.limelight.binding.input.touch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseCameraDragGestureTest {
    private val gesture = MouseCameraDragGesture()

    @Test
    fun tapAndMovementInsideSlopDoNotStartDrag() {
        gesture.start(100, 100, 10.0)
        assertNull(gesture.move(106, 108, 1.0))
        assertFalse(gesture.finish())
    }

    @Test
    fun thresholdCanScaleWithDisplayDensity() {
        gesture.start(0, 0, 10.0)
        assertTrue(gesture.move(12, 0, 1.0)!!.started)
        gesture.start(0, 0, 20.0)
        assertNull(gesture.move(12, 0, 1.0))
    }

    @Test
    fun dragProducesRelativeDeltasAndUsesCurrentSensitivity() {
        gesture.start(100, 100, 0.0)
        assertEquals(motion(true, 12, -6), gesture.move(106, 97, 2.0))
        assertEquals(motion(false, -1, 1), gesture.move(102, 99, 0.5))
        assertNull(gesture.move(102, 99, 0.5))
    }

    @Test
    fun dragStartsWithoutJumpingAndIgnoresSmallReversals() {
        gesture.start(0, 0, 12.0)
        assertEquals(motion(true, 1, 0), gesture.move(13, 0, 1.0))
        assertNull(gesture.move(13, 0, 1.0))
        assertNull(gesture.move(12, 0, 1.0))
        assertNull(gesture.move(11, 0, 1.0))
        assertNull(gesture.move(14, 0, 1.0))
        assertEquals(motion(false, -1, 0), gesture.move(9, 0, 1.0))
    }

    @Test
    fun fractionalMotionAccumulatesAcrossEvents() {
        gesture.start(0, 0, 0.0)
        assertEquals(motion(true, 0, 0), gesture.move(1, -1, 0.25))
        val rest = (2..16).mapNotNull { gesture.move(it, -it, 0.25) }
        assertEquals(1, rest.sumOf { it.dx.toInt() })
        assertEquals(-1, rest.sumOf { it.dy.toInt() })
    }

    @Test
    fun smallSidewaysMovementsAtEndOfDragDoNotMoveCamera() {
        gesture.start(0, 0, 16.0)
        assertEquals(motion(true, 4, 0), gesture.move(20, 0, 1.0))
        for (y in listOf(1, -1, 1, 0)) {
            assertNull(gesture.move(20, y, 1.0))
        }
        val slowTurn = (21..24).mapNotNull { gesture.move(it, 0, 1.0) }
        assertEquals(2, slowTurn.sumOf { it.dx.toInt() })
        assertEquals(0, slowTurn.sumOf { it.dy.toInt() })
        assertEquals(motion(false, 20, 0), gesture.move(44, 0, 1.0))
    }

    @Test
    fun finishReleasesOnlyOnceAndNextGestureStartsFresh() {
        gesture.start(0, 0, 3.0)
        gesture.move(4, 0, 1.0)
        assertTrue(gesture.finish())
        assertFalse(gesture.finish())
        gesture.start(100, 100, 3.0)
        assertNull(gesture.move(101, 101, 1.0))
        assertEquals(motion(true, 1, 0), gesture.move(104, 100, 1.0))
    }

    private fun motion(started: Boolean, dx: Int, dy: Int) =
        MouseCameraDragGesture.Motion(started, dx.toShort(), dy.toShort())
}
