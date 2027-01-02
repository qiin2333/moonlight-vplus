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
        cursor.movedBy(crown)
        cursor.movedBy(crown)
        assertTrue(cursor.owns(crown))
        assertEquals(0, redraws)
        cursor.movedBy()
        assertFalse(cursor.owns(crown))
        cursor.movedBy()
        assertEquals(1, redraws)
        cursor.movedBy(crown)
        assertTrue(cursor.owns(crown))
    }

    @Test fun relativeMovementOnEitherAxisReleasesButZeroDeltaDoesNot() {
        cursor.movedBy(crown)
        cursor.relativeMove(0, 0)
        assertTrue(cursor.owns(crown))
        cursor.relativeMove(-1, 0)
        assertFalse(cursor.owns(crown))
        cursor.movedBy(crown)
        cursor.relativeMove(0, 1)
        assertFalse(cursor.owns(crown))
        assertEquals(2, redraws)
    }

    @Test fun oldViewCannotReleaseAnotherOverlayOrAnotherConnection() {
        val next = Runnable {}
        cursor.movedBy(crown)
        cursor.movedBy(next)
        cursor.release(crown)
        assertTrue(cursor.owns(next))
        assertFalse(MousePositionOwner().owns(next))
        cursor.release(next)
        assertFalse(cursor.owns(next))
        assertEquals(1, redraws)
    }
}
