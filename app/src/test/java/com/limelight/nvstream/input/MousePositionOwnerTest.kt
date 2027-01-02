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
        cursor.sendPosition(crown) {}
        cursor.sendPosition(crown) {}
        assertTrue(cursor.owns(crown))
        assertEquals(0, redraws)
        cursor.sendPosition(null) {}
        assertFalse(cursor.owns(crown))
        cursor.sendPosition(null) {}
        assertEquals(1, redraws)
        cursor.sendPosition(crown) {}
        assertTrue(cursor.owns(crown))
    }

    @Test fun relativeMovementOnEitherAxisReleasesButZeroDeltaDoesNot() {
        cursor.sendPosition(crown) {}
        cursor.sendRelative(0, 0) {}
        assertTrue(cursor.owns(crown))
        cursor.sendRelative(-1, 0) {}
        assertFalse(cursor.owns(crown))
        cursor.sendPosition(crown) {}
        cursor.sendRelative(0, 1) {}
        assertFalse(cursor.owns(crown))
        assertEquals(2, redraws)
    }

    @Test fun oldViewCannotReleaseAnotherOverlayOrAnotherConnection() {
        val next = Runnable {}
        cursor.sendPosition(crown) {}
        cursor.sendPosition(next) {}
        cursor.release(crown)
        assertTrue(cursor.owns(next))
        assertFalse(MousePositionOwner().owns(next))
        cursor.release(next)
        assertFalse(cursor.owns(next))
        assertEquals(1, redraws)
    }

    @Test fun bothMovementPathsHoldTheSameLockThroughOwnershipChangeAndSend() {
        val overlay = Runnable { assertTrue(Thread.holdsLock(cursor)) }
        cursor.sendPosition(overlay) {
            assertTrue(Thread.holdsLock(cursor))
            assertTrue(cursor.owns(overlay))
        }
        cursor.sendRelative(1, 0) {
            assertTrue(Thread.holdsLock(cursor))
            assertFalse(cursor.owns(overlay))
        }
        cursor.sendPosition(overlay) {}
        cursor.sendPosition(null) {
            assertTrue(Thread.holdsLock(cursor))
            assertFalse(cursor.owns(overlay))
        }
    }
}
