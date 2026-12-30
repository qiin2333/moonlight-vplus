package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveDisableHandoffTest {

    @Test
    fun normalCompletion_callerGetsResultWithoutLateCallback() {
        val handoff = LiveDisableHandoff()
        assertTrue(handoff.tryStartRunnable())
        assertFalse(handoff.finishRunnable(true))
        assertTrue(handoff.didSucceed())
    }

    @Test
    fun cancelBeforeStart_preventsRunnableExecution() {
        val handoff = LiveDisableHandoff()
        assertTrue(handoff.tryCancelPending())
        assertFalse(handoff.tryStartRunnable())
    }

    @Test
    fun runningTimeout_delegatesLateSuccessToRunnable() {
        val handoff = LiveDisableHandoff()
        assertTrue(handoff.tryStartRunnable())
        assertFalse(handoff.tryCancelPending())
        assertNull(handoff.delegateOrTakeResult())
        assertTrue(handoff.finishRunnable(true))
        assertTrue(handoff.didSucceed())
    }

    @Test
    fun runningTimeout_delegatesLateFailureToRunnable() {
        val handoff = LiveDisableHandoff()
        assertTrue(handoff.tryStartRunnable())
        assertNull(handoff.delegateOrTakeResult())
        assertTrue(handoff.finishRunnable(false))
        assertFalse(handoff.didSucceed())
    }

    @Test
    fun runnableWinsRace_callerReturnsRealResultWithoutLateCallback() {
        val handoffSuccess = LiveDisableHandoff()
        assertTrue(handoffSuccess.tryStartRunnable())
        assertFalse(handoffSuccess.finishRunnable(true))
        assertEquals(true, handoffSuccess.delegateOrTakeResult())

        val handoffFailure = LiveDisableHandoff()
        assertTrue(handoffFailure.tryStartRunnable())
        assertFalse(handoffFailure.finishRunnable(false))
        assertEquals(false, handoffFailure.delegateOrTakeResult())
    }
}
