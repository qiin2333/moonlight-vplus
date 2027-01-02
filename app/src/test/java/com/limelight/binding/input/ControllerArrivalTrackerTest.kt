package com.limelight.binding.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerArrivalTrackerTest {
    @Test fun withdrawnReplacementIsRetriedUntilAccepted() {
        val tracker = ControllerArrivalTracker(true)
        assertFalse(tracker.recordRefresh(-1, slotPresent = false))
        assertFalse(tracker.isReported)
        assertTrue(tracker.needsReport)
        assertTrue(tracker.refreshPending)
        val migrated = ControllerArrivalTracker()
        migrated.copyFrom(tracker)
        assertTrue(migrated.refreshPending)
        assertFalse(migrated.recordRefresh(-1, slotPresent = false))
        assertTrue(migrated.recordRefresh(0, slotPresent = true))
        assertTrue(migrated.isReported)
        assertFalse(migrated.needsReport)
        assertFalse(migrated.refreshPending)
    }

    @Test fun failedWithdrawalKeepsOldSlotButRequiresAnotherReport() {
        val tracker = ControllerArrivalTracker(true)
        assertFalse(tracker.recordRefresh(-1, slotPresent = true))
        assertTrue(tracker.isReported)
        assertTrue(tracker.needsReport)
        tracker.reset()
        assertFalse(tracker.isReported)
        assertFalse(tracker.refreshPending)
        assertTrue(tracker.needsReport)
    }

    @Test fun withdrawnSlotMustReportANewArrival() {
        val tracker = ControllerArrivalTracker(true)
        tracker.reset()
        assertFalse(tracker.isReported)
        assertFalse(tracker.recordAttempt(-2))
        assertTrue(tracker.recordAttempt(0))
    }

    @Test
    fun failedAttemptRemainsPendingUntilRetrySucceeds() {
        val tracker = ControllerArrivalTracker()

        assertFalse(tracker.recordAttempt(-2))
        assertFalse(tracker.isReported)

        assertTrue(tracker.recordAttempt(0))
        assertTrue(tracker.isReported)
    }

    @Test
    fun successfulArrivalRemainsReported() {
        val tracker = ControllerArrivalTracker()

        assertTrue(tracker.recordAttempt(0))
        assertTrue(tracker.recordAttempt(-1))
    }
}
