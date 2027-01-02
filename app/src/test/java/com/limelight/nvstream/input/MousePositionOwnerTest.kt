package com.limelight.nvstream.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MousePositionOwnerTest {
    private val cursor = MousePositionOwner()
    private var redraws = 0
    private val crown = Runnable { redraws++ }

    @Test fun firstClickHasNoLocalOwnerAndExternalAbsolutePositionRevokesOwnership() {
        assertFalse(cursor.owns(crown))
        cursor.sendOverlayMove(crown, 0.1f, 0f) {}
        cursor.sendOverlayMove(crown, 0.1f, 0f) {}
        assertTrue(cursor.owns(crown))
        assertEquals(0, redraws)
        cursor.sendAbsolute(100, 50, 1001, 501) {}
        assertFalse(cursor.owns(crown))
        cursor.sendAbsolute(900, 100, 1001, 501) {}
        assertEquals(1, redraws)
        cursor.sendOverlayMove(crown, 0.01f, -0.02f) {
            assertEquals(1820, it.pixelX(2001))
            assertEquals(180, it.pixelY(1001))
        }
        assertTrue(cursor.owns(crown))
        val point = FloatArray(2)
        assertTrue(cursor.readOverlayPosition(crown, 2001, 1001, point))
        assertEquals(1820f, point[0])
        assertEquals(180f, point[1])
    }

    @Test fun zeroDeltaPreservesAbsoluteAnchorAndRealRelativeMoveInvalidatesIt() {
        cursor.sendAbsolute(90, 80, 101, 101) {}
        cursor.sendRelative(0, 0) {}
        cursor.sendOverlayMove(crown, -0.01f, 0f) { assertEquals(89, it.pixelX(101)) }
        cursor.sendRelative(0, 3) {}
        assertFalse(cursor.readOverlayPosition(crown, 101, 101, FloatArray(2)))
        cursor.sendOverlayMove(crown, 0.01f, 0f) {
            assertEquals(51, it.pixelX(101))
            assertEquals(50, it.pixelY(101))
        }
    }

    @Test fun anchorClampsToTheLastPixelAndFineMotionAccumulatesAcrossFrames() {
        cursor.sendAbsolute(-2, 101, 101, 101) {}
        repeat(10) { cursor.sendOverlayMove(crown, 0.001f, -0.001f) {} }
        val point = FloatArray(2)
        assertTrue(cursor.readOverlayPosition(crown, 101, 101, point))
        assertEquals(1f, point[0])
        assertEquals(99f, point[1])
        cursor.sendAbsolute(1, 1, 1, 0) {}
        cursor.sendOverlayMove(crown, 0f, 0.01f) { assertEquals(51, it.pixelY(101)) }
    }

    @Test fun relativeMovementOnEitherAxisReleasesButZeroDeltaDoesNot() {
        cursor.sendOverlayMove(crown, 0.1f, 0f) {}
        cursor.sendRelative(0, 0) {}
        assertTrue(cursor.owns(crown))
        cursor.sendRelative(-1, 0) {}
        assertFalse(cursor.owns(crown))
        cursor.sendOverlayMove(crown, 0.1f, 0f) {}
        cursor.sendRelative(0, 1) {}
        assertFalse(cursor.owns(crown))
        assertEquals(2, redraws)
    }

    @Test fun oldViewCannotReleaseAnotherOverlayOrAnotherConnection() {
        val next = Runnable {}
        cursor.sendOverlayMove(crown, 0.1f, 0f) {}
        cursor.sendOverlayMove(next, 0.1f, 0f) {}
        cursor.release(crown)
        assertTrue(cursor.owns(next))
        assertFalse(MousePositionOwner().owns(next))
        cursor.release(next)
        assertFalse(cursor.owns(next))
        assertEquals(1, redraws)
    }

    @Test fun bothMovementPathsHoldTheSameLockThroughOwnershipChangeAndSend() {
        val overlay = Runnable { assertTrue(Thread.holdsLock(cursor)) }
        cursor.sendOverlayMove(overlay, 0.1f, 0f) {
            assertTrue(Thread.holdsLock(cursor))
            assertTrue(cursor.owns(overlay))
        }
        cursor.sendRelative(1, 0) {
            assertTrue(Thread.holdsLock(cursor))
            assertFalse(cursor.owns(overlay))
        }
        cursor.sendOverlayMove(overlay, 0.1f, 0f) {}
        cursor.sendAbsolute(10, 10, 100, 100) {
            assertTrue(Thread.holdsLock(cursor))
            assertFalse(cursor.owns(overlay))
        }
    }
}
