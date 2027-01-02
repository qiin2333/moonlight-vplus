package com.limelight.binding.input.advance_setting.element

import com.limelight.binding.input.advance_setting.element.MouseStickGesture.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseStickGestureTest {
    private val gesture = MouseStickGesture(useHandle = true)

    @Test fun centerVariantUsesOnlyCenterForRelocation() {
        val center = MouseStickGesture(useHandle = false)
        assertFalse(center.begin(38f, -38f, 50f, 6f))
        assertTrue(center.begin(32f, -32f, 50f, 6f))
        assertEquals(Mode.STEER, center.mode)
        assertFalse(center.longPress())
        assertTrue(center.begin(0f, 0f, 50f, 6f))
        assertTrue(center.isTap(0f, 0f, 50f, 100))
        assertTrue(center.canArm)
        assertTrue(center.longPress())
        center.move(3f, 1f)
        assertEquals(Mode.ARMED, center.mode)
        assertFalse(center.isTap(0f, 0f, 50f, 100))
        center.move(10f, -10f)
        assertEquals(Mode.RELOCATE, center.mode)
        assertFalse(center.showMoveHint)
    }

    @Test fun centerVariantDoesNotRelocateAfterStartingToSteer() {
        val center = MouseStickGesture(useHandle = false)
        center.begin(0f, 0f, 50f, 6f)
        center.move(15f, 10f)
        center.move(0f, 0f)
        assertFalse(center.canArm)
        assertFalse(center.longPress())
        assertEquals(Mode.STEER, center.mode)
        assertFalse(center.isTap(0f, 0f, 50f, 120))
    }

    @Test fun centerTapAcceptsJitterButNotLargeReleaseOrLongHold() {
        assertTrue(gesture.begin(5f, 5f, 50f, 6f))
        gesture.move(7f, 4f)
        assertEquals(Mode.CENTER, gesture.mode)
        assertTrue(gesture.isTap(6f, 4f, 50f, 100L))
        assertFalse(gesture.isTap(-5f, 4f, 50f, 100L))
        assertFalse(gesture.isTap(5f, 5f, 50f, 300L))
        assertFalse(gesture.longPress())
        assertEquals(Mode.CENTER, gesture.mode)
        assertFalse(gesture.showMoveHint)
    }

    @Test fun steeringCannotBecomeADragOrClickEvenAfterReturningToCenter() {
        gesture.begin(-8f, 0f, 50f, 5f)
        gesture.move(-16f, 0f)
        gesture.move(0f, 0f)
        assertFalse(gesture.longPress())
        assertEquals(Mode.STEER, gesture.mode)
        assertFalse(gesture.isTap(0f, 0f, 50f, 160L))
    }

    @Test fun holdingRimSteersImmediatelyAndCornersPassThrough() {
        assertFalse(gesture.begin(45f, 45f, 50f, 8f))
        assertTrue(gesture.begin(32f, -10f, 50f, 8f))
        assertEquals(Mode.STEER, gesture.mode)
        assertFalse(gesture.longPress())
    }

    @Test fun steeringAcrossTheHandleNeverGrabsIt() {
        gesture.begin(0f, 0f, 50f, 5f)
        gesture.move(38f, -38f)
        assertEquals(Mode.STEER, gesture.mode)
        assertFalse(gesture.longPress())
        assertFalse(gesture.showMoveHint)
    }

    @Test fun draggingBeforeTheHoldOnlyGivesAHint() {
        assertTrue(gesture.begin(38f, -38f, 50f, 6f))
        assertTrue(gesture.showMoveHint)
        assertFalse(gesture.isTap(38f, -38f, 50f, 90L))
        gesture.move(15f, -15f)
        assertFalse(gesture.longPress())
        gesture.move(38f, -38f)
        assertEquals(Mode.MISSED_HOLD, gesture.mode)
        assertTrue(gesture.showMoveHint)
    }

    @Test fun holdingHandleWithJitterDoesNotMoveStick() {
        assertTrue(gesture.begin(38f, -38f, 50f, 6f))
        gesture.move(37f, -36f)
        assertTrue(gesture.longPress())
        gesture.move(41f, -39f)
        assertTrue(gesture.readyToMove)
        assertEquals(Mode.ARMED, gesture.mode)
        assertFalse(gesture.isTap(41f, -39f, 50f, 150L))
        gesture.reset()
        assertFalse(gesture.readyToMove)
    }

    @Test fun relocationOwnsContactUntilReleaseOrCancel() {
        assertTrue(gesture.begin(46f, -46f, 60f, 8f))
        assertTrue(gesture.longPress())
        gesture.move(600f, 200f)
        gesture.move(0f, 0f)
        assertEquals(Mode.RELOCATE, gesture.mode)
        assertFalse(gesture.showMoveHint)
        assertFalse(gesture.isTap(0f, 0f, 60f, 200L))
        gesture.reset()
        assertFalse(gesture.longPress())
        assertEquals(Mode.IDLE, gesture.mode)
        assertTrue(gesture.begin(0f, 0f, 60f, 8f))
        assertTrue(gesture.isTap(0f, 0f, 60f, 100L))
    }

    @Test fun dragKeepsGrabOffsetAndClampsBothEdges() {
        assertEquals(125f, MouseStickGesture.position(100f, 25f, 80, 500))
        assertEquals(420f, MouseStickGesture.position(100f, 900f, 80, 500))
        assertEquals(0f, MouseStickGesture.position(100f, -120f, 80, 500))
        assertEquals(-10f, MouseStickGesture.position(10f, -100f, 80, 60))
    }
}
