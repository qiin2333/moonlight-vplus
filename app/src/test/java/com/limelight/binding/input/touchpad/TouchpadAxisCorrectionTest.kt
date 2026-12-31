package com.limelight.binding.input.touchpad

import com.limelight.binding.input.MouseAxisCorrection
import org.junit.Assert.assertEquals
import org.junit.Test

class TouchpadAxisCorrectionTest {
    @Test
    fun `disabled keeps the reported coordinates and size`() {
        assertPoint(0.25f, 0.75f, TouchpadAxisCorrection.apply(0.25f, 0.75f, enabled = false))
        assertEquals(71 to 118, TouchpadAxisCorrection.deviceSizeMm(71, 118, enabled = false))
    }

    @Test
    fun `enabled maps the four corners and the center`() {
        assertPoint(0f, 1f, TouchpadAxisCorrection.apply(0f, 0f, enabled = true))
        assertPoint(0f, 0f, TouchpadAxisCorrection.apply(1f, 0f, enabled = true))
        assertPoint(1f, 0f, TouchpadAxisCorrection.apply(1f, 1f, enabled = true))
        assertPoint(1f, 1f, TouchpadAxisCorrection.apply(0f, 1f, enabled = true))
        assertPoint(0.5f, 0.5f, TouchpadAxisCorrection.apply(0.5f, 0.5f, enabled = true))
    }

    @Test
    fun `a rightward swipe moves the host pointer right`() {
        val start = TouchpadAxisCorrection.apply(0.3f, 0.2f, enabled = true)
        val end = TouchpadAxisCorrection.apply(0.3f, 0.8f, enabled = true)
        assertEquals(0.6f, end.first - start.first, 0.0001f)
        assertEquals(0f, end.second - start.second, 0.0001f)
    }

    @Test
    fun `an upward swipe moves the host pointer up`() {
        val start = TouchpadAxisCorrection.apply(0.2f, 0.3f, enabled = true)
        val end = TouchpadAxisCorrection.apply(0.8f, 0.3f, enabled = true)
        assertEquals(0f, end.first - start.first, 0.0001f)
        assertEquals(-0.6f, end.second - start.second, 0.0001f)
    }

    @Test
    fun `enabled swaps a non-square device size`() {
        assertEquals(118 to 71, TouchpadAxisCorrection.deviceSizeMm(71, 118, enabled = true))
    }

    @Test
    fun `movement deltas match the 270 degree mouse correction`() {
        val (deltaX, deltaY) = MouseAxisCorrection.ROTATE_270.apply(0.3f, 0.4f)
        val start = TouchpadAxisCorrection.apply(0.2f, 0.3f, enabled = true)
        val end = TouchpadAxisCorrection.apply(0.2f + 0.3f, 0.3f + 0.4f, enabled = true)
        assertEquals(deltaX, end.first - start.first, 0.0001f)
        assertEquals(deltaY, end.second - start.second, 0.0001f)
    }

    @Test
    fun `relative movement turns only the tablet pad`() {
        val mouse = MouseAxisCorrection.OFF
        fun turn(role: TouchpadRole, enabled: Boolean) =
            TouchpadAxisCorrection.forRelativeMovement(role, enabled, mouse)
        assertEquals(MouseAxisCorrection.ROTATE_270, turn(TouchpadRole.TABLET, true))
        assertEquals(mouse, turn(TouchpadRole.TABLET, false))
        assertEquals(mouse, turn(TouchpadRole.NONE, true))
        assertEquals(mouse, turn(TouchpadRole.CONTROLLER, true))
    }

    private fun assertPoint(expectedX: Float, expectedY: Float, actual: Pair<Float, Float>) {
        assertEquals(expectedX.toDouble(), actual.first.toDouble(), 0.000001)
        assertEquals(expectedY.toDouble(), actual.second.toDouble(), 0.000001)
    }
}
