package com.limelight.binding.input.touchpad

import android.view.MotionEvent.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareTouchpadGestureTest {
    private val gesture = HardwareTouchpadGesture()
    private val forwarded = mutableListOf<Int>()
    private var scrolls = 0
    private var cancels = 0

    private fun event(action: Int, device: Int = 1, desktop: Boolean = true,
                      captured: Boolean = false, accepted: Boolean = true,
                      buttonDown: Boolean = false, cancelAccepted: Boolean = true) {
        gesture.dispatch(device, action, desktop, captured, buttonDown,
            sendContacts = {
                forwarded.add(action)
                accepted
            },
            sendScroll = { scrolls++ },
            sendCancel = {
                cancels++
                cancelAccepted
            })
    }

    @Test
    fun desktopForwardsThreeContactsWithoutCaptureAndSuppressesSameDeviceScroll() {
        val start = listOf(ACTION_DOWN, ACTION_POINTER_DOWN, ACTION_POINTER_DOWN, ACTION_MOVE)
        start.forEach { event(it) }
        assertTrue(gesture.ownsContacts(1))
        assertFalse(gesture.ownsContacts(2))
        event(ACTION_SCROLL)
        event(ACTION_SCROLL, device = 2)
        assertEquals(1, scrolls)

        val end = listOf(ACTION_POINTER_UP, ACTION_POINTER_UP, ACTION_UP)
        end.forEach { event(it) }
        assertEquals(start + end, forwarded)
        assertFalse(gesture.ownsContacts(1))
        event(ACTION_SCROLL)
        assertEquals(2, scrolls)
        assertEquals(0, cancels)
    }

    @Test
    fun rejectedRawContactsLeaveSystemScrollingAvailable() {
        event(ACTION_DOWN, accepted = false)
        event(ACTION_POINTER_DOWN)
        event(ACTION_MOVE)
        event(ACTION_SCROLL)
        event(ACTION_UP)
        assertEquals(listOf(ACTION_DOWN), forwarded)
        assertEquals(1, scrolls)
    }

    @Test
    fun captureForwardsMultiFingerContactsEvenWithoutAnAcceptedDown() {
        for (failedDown in listOf(false, true)) {
            forwarded.clear()
            if (failedDown) event(ACTION_DOWN, desktop = false, captured = true, accepted = false)
            val remaining = listOf(ACTION_POINTER_DOWN, ACTION_POINTER_DOWN, ACTION_MOVE,
                ACTION_POINTER_UP, ACTION_POINTER_UP, ACTION_UP)
            remaining.forEach { event(it, desktop = false, captured = true) }
            assertEquals((if (failedDown) listOf(ACTION_DOWN) else emptyList()) + remaining, forwarded)
            assertFalse(gesture.ownsContacts(1))
        }
        assertEquals(0, cancels)
    }

    @Test
    fun captureKeepsForwardingAfterFailedMoveAndCleansUpOnRelease() {
        event(ACTION_POINTER_DOWN, desktop = false, captured = true)
        event(ACTION_MOVE, desktop = false, captured = true, accepted = false)
        event(ACTION_MOVE, desktop = false, captured = true, device = 2)
        event(ACTION_POINTER_DOWN, desktop = false, captured = true)
        event(ACTION_MOVE, desktop = false, captured = true)
        assertEquals(listOf(ACTION_POINTER_DOWN, ACTION_MOVE, ACTION_POINTER_DOWN, ACTION_MOVE), forwarded)
        assertEquals(0, cancels)
        event(ACTION_MOVE, desktop = false)
        event(ACTION_CANCEL)
        assertEquals(1, cancels)
        assertFalse(gesture.ownsContacts(1))
    }

    @Test
    fun losingCaptureCancelsOnceAndDesktopWaitsForANewDown() {
        event(ACTION_DOWN, desktop = false, captured = true)
        event(ACTION_POINTER_DOWN, desktop = false, captured = true)
        event(ACTION_MOVE, desktop = false)
        event(ACTION_SCROLL, desktop = false)
        event(ACTION_POINTER_UP)
        event(ACTION_UP)
        assertEquals(listOf(ACTION_DOWN, ACTION_POINTER_DOWN), forwarded)
        assertEquals(1, cancels)
        assertEquals(0, scrolls)
        event(ACTION_DOWN)
        assertTrue(gesture.ownsContacts(1))
    }

    @Test
    fun explicitReleaseAndLateCancelOnlyEndTheOwnedGestureOnce() {
        event(ACTION_DOWN)
        event(ACTION_CANCEL, device = 2)
        assertTrue(gesture.ownsContacts(1))
        gesture.cancel {
            cancels++
            true
        }
        event(ACTION_CANCEL)
        event(ACTION_MOVE)
        assertEquals(1, cancels)
        assertEquals(listOf(ACTION_DOWN), forwarded)
        assertFalse(gesture.ownsContacts(1))
    }

    @Test
    fun failedPointerTransitionsCancelBeforeAnyRemainingMoves() {
        for (failedAction in listOf(ACTION_POINTER_DOWN, ACTION_POINTER_UP)) {
            forwarded.clear()
            cancels = 0
            event(ACTION_DOWN)
            event(ACTION_POINTER_DOWN)
            event(failedAction, accepted = false)
            event(ACTION_MOVE)
            event(ACTION_UP)
            assertEquals(listOf(ACTION_DOWN, ACTION_POINTER_DOWN, failedAction), forwarded)
            assertEquals(1, cancels)
        }
    }

    @Test
    fun standaloneButtonIsReleasedWhenCaptureEnds() {
        event(ACTION_BUTTON_PRESS, buttonDown = true)
        assertFalse(gesture.ownsContacts(1))
        event(ACTION_CANCEL, device = 2)
        assertEquals(0, cancels)
        event(ACTION_MOVE, desktop = false)
        event(ACTION_CANCEL)
        assertEquals(1, cancels)
    }

    @Test
    fun lastFingerUpPreservesHeldButtonUntilReleaseOrCancel() {
        event(ACTION_DOWN)
        event(ACTION_BUTTON_PRESS, buttonDown = true)
        event(ACTION_UP, buttonDown = true)
        assertFalse(gesture.ownsContacts(1))
        event(ACTION_CANCEL)
        assertEquals(1, cancels)
        event(ACTION_BUTTON_PRESS, buttonDown = true)
        event(ACTION_BUTTON_RELEASE)
        event(ACTION_CANCEL)
        assertEquals(1, cancels)
    }

    @Test
    fun failedReleaseRetriesCancelBeforeStartingAnotherGesture() {
        event(ACTION_BUTTON_PRESS, buttonDown = true)
        event(ACTION_BUTTON_RELEASE, accepted = false, cancelAccepted = false)
        event(ACTION_DOWN, cancelAccepted = false)
        event(ACTION_DOWN)
        assertEquals(listOf(ACTION_BUTTON_PRESS, ACTION_BUTTON_RELEASE, ACTION_DOWN), forwarded)
        assertEquals(3, cancels)
        assertTrue(gesture.ownsContacts(1))
    }
}
