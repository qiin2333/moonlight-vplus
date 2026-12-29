package com.limelight.nvstream

import org.junit.Assert.*
import org.junit.Test

class ImeAvoidanceSessionTest {
    private fun context(id: Long = 2) = RemoteTextContext(
        0xB3, 1, id, 3, 2, 1, 800, 1000,
        0, 0, 1920, 1080, 0, 0, 0, 0, 1920, 1080,
    )

    @Test fun consumesRecentTargetOnlyOnce() {
        val s = ImeAvoidanceSession()
        val c = context()
        s.offer(c, 100)
        s.updateVisibility(true, 200)
        assertEquals(c, s.target)
        s.updateVisibility(false, 300)
        s.updateVisibility(true, 400)
        assertNull(s.target)
    }

    @Test fun switchingKeyboardsDoesNotConsumeTheAnchorAgainOrResetUserPan() {
        val s = ImeAvoidanceSession()
        val field = context()
        s.offer(field, 100)
        s.updateVisibility(imeVisible = true, now = 150)
        // The user spent longer than the freshness window typing on the phone.
        s.updateVisibility(imeVisible = true, now = 30_000, virtualVisible = true)
        s.updateVisibility(imeVisible = false, now = 30_100, virtualVisible = true)
        assertEquals(field, s.target)
        s.takeControl()
        s.offer(context(9), 30_200)
        s.updateVisibility(imeVisible = true, now = 30_300)
        assertTrue(s.userControlled)
        assertEquals(field, s.target)
        s.updateVisibility(false, 30_400)
        assertFalse(s.userControlled)
        s.updateVisibility(imeVisible = false, now = 30_500, virtualVisible = true)
        assertNull(s.target)
    }

    @Test fun imeKeepsItsPositionButTheDockUsesTheLatestAcceptedField() {
        val s = ImeAvoidanceSession()
        val first = context()
        val second = context(3).copy(anchorY = 400)
        s.offer(first, 100)
        s.updateVisibility(true, 200)
        s.offer(second, 300)
        s.updateVisibility(true, 400)
        assertEquals(first, s.target)
        assertEquals(second, s.imeField)
        s.updateVisibility(imeVisible = true, now = 10_000, virtualVisible = true)
        assertEquals(second, s.target)
        s.updateVisibility(imeVisible = false, now = 10_100, virtualVisible = true)
        assertEquals(second, s.target)
    }

    @Test fun switchingToDockAfterManualPanDoesNotRetargetOrLeakToNextOpening() {
        val s = ImeAvoidanceSession()
        val first = context()
        s.offer(first, 100)
        s.updateVisibility(true, 200)
        s.takeControl()
        val second = context(3)
        s.offer(second, 300)
        assertEquals(second, s.imeField)
        s.updateVisibility(false, 400, virtualVisible = true)
        assertNull(s.imeField)
        assertEquals(first, s.target)
        assertTrue(s.userControlled)
        s.updateVisibility(false, 500)
        s.updateVisibility(true, 600)
        s.updateVisibility(false, 700, virtualVisible = true)
        assertNull(s.target)
    }

    @Test fun openDockAcceptsNewFieldsButDoesNotChaseRevisionsOfOneField() {
        val s = ImeAvoidanceSession()
        s.updateVisibility(imeVisible = false, now = 100, virtualVisible = true)
        assertNull(s.target)
        val field = context()
        s.offer(field, 200)
        s.offer(field.copy(revision = 2, anchorY = 50), 300)
        assertEquals(field, s.target)
        val next = context(3).copy(anchorX = 100)
        s.offer(next, 400)
        assertEquals(next, s.target)
        s.invalidateTarget()
        assertNull(s.target)
        assertTrue(s.visible)
        s.reset()
        assertFalse(s.visible)
    }

    @Test fun rejectsExpiredAndFutureReceiptTimes() {
        for (now in listOf(99L, 5101L)) {
            val s = ImeAvoidanceSession()
            s.offer(context(), 100)
            s.updateVisibility(true, now)
            assertNull(s.target)
        }
    }

    @Test fun freezesTargetAndManualControlUntilDismissal() {
        val s = ImeAvoidanceSession()
        val c = context()
        s.offer(c, 100)
        s.updateVisibility(true, 200)
        s.takeControl()
        s.offer(context(9), 300)
        s.updateVisibility(true, 400)
        assertTrue(s.userControlled)
        assertEquals(c, s.target)
        s.updateVisibility(false, 500)
        assertFalse(s.userControlled)
        s.updateVisibility(true, 600)
        assertNull(s.target)
    }

    @Test fun nextCycleCanUseNewContextAndResetDiscardsEverything() {
        val s = ImeAvoidanceSession()
        s.updateVisibility(true, 100)
        s.updateVisibility(false, 200)
        s.offer(context(), 300)
        s.updateVisibility(true, 400)
        assertNotNull(s.target)
        s.reset()
        assertNull(s.target)
        assertFalse(s.visible)
        assertFalse(s.userControlled)
    }

    @Test fun invalidationDoesNotTakeControlBackFromUser() {
        val s = ImeAvoidanceSession()
        s.offer(context(), 100)
        s.updateVisibility(true, 200)
        s.takeControl()
        s.invalidateTarget()
        assertNull(s.target)
        assertTrue(s.userControlled)
    }
}
