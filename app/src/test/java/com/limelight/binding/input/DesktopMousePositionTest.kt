package com.limelight.binding.input

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopMousePositionTest {
    @Test fun retainsFractionalMotionAndRescalesTheLastDesktopPosition() {
        val pos = DesktopMousePosition()
        pos.remember(25f, 75f, 101, 101)
        repeat(4) { pos.move(0.25f, -0.25f, 101, 101) }
        assertEquals(52, pos.pixelX(201))
        assertEquals(148, pos.pixelY(201))
    }

    @Test fun reversesImmediatelyAfterHittingBothEdges() {
        val pos = DesktopMousePosition()
        pos.move(500f, -500f, 101, 101)
        pos.move(-1f, 1f, 101, 101)
        assertEquals(99, pos.pixelX(101))
        assertEquals(1, pos.pixelY(101))
    }
}
