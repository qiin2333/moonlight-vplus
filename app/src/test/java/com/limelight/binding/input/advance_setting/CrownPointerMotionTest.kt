package com.limelight.binding.input.advance_setting

import com.limelight.nvstream.input.OverlayMousePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownPointerMotionTest {
    @Test fun swipeKeepsSubpixelMotionAndResizesWithVideo() {
        val pointer = OverlayMousePosition()
        assertEquals(960, pointer.pixelX(1920))
        assertEquals(540, pointer.pixelY(1080))
        repeat(100) { pointer.move(0.001f, -0.002f) }
        assertEquals(600, pointer.pixelX(1001))
        assertEquals(150, pointer.pixelY(501))
        assertEquals(300, pointer.pixelX(501))
        assertEquals(300, pointer.pixelY(1001))
    }

    @Test fun clampsToLastAddressablePixelWithoutEdgeOvershoot() {
        val pointer = OverlayMousePosition()
        pointer.move(-10f, 20f)
        assertEquals(0, pointer.pixelX(1920))
        assertEquals(1079, pointer.pixelY(1080))
        pointer.move(0.25f, -0.25f)
        pointer.move(Float.NaN, Float.POSITIVE_INFINITY)
        assertEquals(250, pointer.pixelX(1001))
        assertEquals(750, pointer.pixelY(1001))
    }

    @Test fun holdingMouseStickIsFrameRateIndependentAndUpMovesUp() {
        for (step in listOf(5L, 10L, 20L, 40L)) {
            val pointer = OverlayMousePosition()
            val stick = MouseStickMotion()
            stick.setDisplacement(0f, -1f)
            repeat((200 / step).toInt()) {
                stick.advance(step, 100)
                pointer.move(stick.dx / 2, stick.dy)
            }
            assertEquals(300, pointer.pixelY(1001))
            stick.setDisplacement(1f, 0f)
            repeat((200 / step).toInt()) {
                stick.advance(step, 100)
                pointer.move(stick.dx / 2, stick.dy)
            }
            assertEquals(1200, pointer.pixelX(2001))
        }
    }

    @Test fun diagonalSpeedIsBoundedAndStallsDoNotJumpAcrossVideo() {
        val stick = MouseStickMotion()
        stick.setDisplacement(-3f, 3f)
        stick.advance(900, 100)
        assertEquals(-0.035355f, stick.dx, 0.00001f)
        assertEquals(0.035355f, stick.dy, 0.00001f)
    }

    @Test fun centeringAndCancellationStopEvenWithResidualInput() {
        val stick = MouseStickMotion()
        stick.setDisplacement(0.8f, 0f)
        assertTrue(stick.speed > 0f)
        stick.setDisplacement(0.08f, -0.05f)
        stick.advance(30, 100)
        assertEquals(0f, stick.dx)
        stick.setDisplacement(0f, 1f)
        stick.stop()
        stick.advance(30, 100)
        assertEquals(0f, stick.dy)
    }

    @Test fun fineMovementAccumulatesInHostCursorModeAndRespectsSpeed() {
        val stick = MouseStickMotion()
        stick.setDisplacement(0.34f, 0f)
        assertEquals(0.0625f, stick.speed, 0.0001f)
        stick.advance(10, 100)
        assertEquals(0, stick.relativeX())
        assertEquals(0, stick.relativeX())
        assertEquals(1, stick.relativeX())
        stick.advance(10, 200)
        assertEquals(0.00125f, stick.dx, 0.00001f)
        assertEquals(0, stick.relativeY())
    }
}
