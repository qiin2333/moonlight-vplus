package com.limelight.binding.input.touchpad

import android.view.MotionEvent.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareTouchpadGestureTest {
    private val right = mutableListOf<Boolean>()
    private val left = mutableListOf<Boolean>()
    private val gesture = HardwareTouchpadGesture { right.add(it) }
    private val forwarded = mutableListOf<Int>()
    private var scrolls = 0
    private var cancels = 0

    private fun event(action: Int, device: Int = 1, desktop: Boolean = true,
                      captured: Boolean = false, accepted: Boolean = true,
                      buttonDown: Boolean = false, cancelAccepted: Boolean = true,
                      secondary: Boolean = false, corner: Boolean = false, fingers: Int = 1) {
        val buttons = (if (buttonDown) BUTTON_PRIMARY else 0) or (if (secondary) BUTTON_SECONDARY else 0)
        gesture.dispatch(device, action, desktop, captured, buttons, fingers, isRightCorner = { corner },
            sendContacts = { primary ->
                left.add(primary)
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
    fun threeFingerSwipeKeepsAllTransitionsAndBlocksMouseUntilLastLift() {
        event(ACTION_DOWN)
        event(ACTION_POINTER_DOWN, fingers = 2)
        event(ACTION_POINTER_DOWN, fingers = 3)
        event(ACTION_MOVE, fingers = 3)
        assertTrue(gesture.ownsMultiFingerGesture(1))
        assertFalse(gesture.ownsMultiFingerGesture(2))
        event(ACTION_POINTER_UP, fingers = 3)
        event(ACTION_POINTER_UP, fingers = 2)
        event(ACTION_MOVE)
        event(ACTION_SCROLL)
        assertTrue(gesture.ownsMultiFingerGesture(1))
        event(ACTION_UP)
        assertFalse(gesture.ownsMultiFingerGesture(1))
        assertEquals(listOf(ACTION_DOWN, ACTION_POINTER_DOWN, ACTION_POINTER_DOWN, ACTION_MOVE,
            ACTION_POINTER_UP, ACTION_POINTER_UP, ACTION_MOVE, ACTION_UP), forwarded)
        assertEquals(0, scrolls)
        assertEquals(0, cancels)
        assertTrue(right.isEmpty())
        event(ACTION_DOWN)
        assertFalse(gesture.ownsMultiFingerGesture(1))
    }

    @Test
    fun secondaryButtonSupportsDragAndEndsWithoutTap() {
        event(ACTION_DOWN)
        event(ACTION_BUTTON_PRESS, secondary = true)
        event(ACTION_MOVE, secondary = true)
        event(ACTION_BUTTON_RELEASE)
        event(ACTION_MOVE)
        event(ACTION_UP)
        assertEquals(listOf(true, false), right)
        assertEquals(listOf(ACTION_DOWN, ACTION_MOVE, ACTION_MOVE), forwarded)
        assertTrue(left.none { it })
        assertEquals(1, cancels)
        assertFalse(gesture.ownsDevice(1))
    }

    @Test
    fun cornerPressKeepsItsAssignmentWhileMovingAndCanBePressedAgain() {
        event(ACTION_DOWN, corner = true)
        repeat(2) {
            event(ACTION_BUTTON_PRESS, buttonDown = true, corner = true)
            event(ACTION_MOVE, buttonDown = true)
            assertEquals(0, gesture.mouseButtons(1, BUTTON_PRIMARY))
            assertEquals(BUTTON_PRIMARY, gesture.mouseButtons(2, BUTTON_PRIMARY))
            event(ACTION_BUTTON_RELEASE)
        }
        event(ACTION_UP)
        assertEquals(listOf(true, false, true, false), right)
        assertTrue(left.none { it })
        assertEquals(1, cancels)
    }

    @Test
    fun movingIntoCornerWhilePressedOrTappingThereDoesNotChangeButtons() {
        event(ACTION_DOWN, corner = true)
        event(ACTION_UP, corner = true)
        event(ACTION_DOWN)
        event(ACTION_BUTTON_PRESS, buttonDown = true)
        event(ACTION_MOVE, buttonDown = true, corner = true)
        event(ACTION_BUTTON_RELEASE, corner = true)
        event(ACTION_UP)
        assertTrue(right.isEmpty())
        assertEquals(listOf(false, false, false, true, true, false, false), left)
        assertEquals(0, cancels)
    }

    @Test
    fun multiFingerPressAndItsTailStayNativeEvenInCorner() {
        event(ACTION_DOWN)
        event(ACTION_POINTER_DOWN, fingers = 2)
        event(ACTION_BUTTON_PRESS, fingers = 2, buttonDown = true, corner = true)
        event(ACTION_BUTTON_RELEASE, fingers = 2)
        event(ACTION_POINTER_UP, fingers = 2)
        event(ACTION_BUTTON_PRESS, buttonDown = true, corner = true)
        event(ACTION_BUTTON_RELEASE)
        event(ACTION_UP)
        assertEquals(2, left.count { it })
        assertTrue(right.isEmpty())
        assertEquals(0, cancels)
    }

    @Test
    fun heldSecondarySurvivesLastLiftUntilReleaseOrLossOfCapture() {
        event(ACTION_DOWN, secondary = true)
        event(ACTION_MOVE, secondary = true)
        event(ACTION_UP, secondary = true)
        assertEquals(listOf(true), right)
        assertFalse(gesture.ownsContacts(1))
        event(ACTION_BUTTON_RELEASE)
        assertEquals(listOf(true, false), right)
        event(ACTION_BUTTON_PRESS, secondary = true)
        event(ACTION_CANCEL, device = 2)
        assertTrue(gesture.rightDown)
        event(ACTION_MOVE, desktop = false)
        event(ACTION_CANCEL)
        assertEquals(listOf(true, false, true, false), right)
        assertFalse(gesture.ownsDevice(1))
    }

    @Test
    fun cornerZoneUsesUnscaledPhysicalSizeOrConservativeFallback() {
        assertTrue(NonRootTouchpadHandler.usesRightClickCorner(0x09C6, 0x0511))
        assertFalse(NonRootTouchpadHandler.usesRightClickCorner(0x09C6, 0))
        assertFalse(NonRootTouchpadHandler.usesRightClickCorner(0, 0x0511))
        assertTrue(NonRootTouchpadHandler.inClickCorner(0.85f, 0.75f, 120, 70))
        assertFalse(NonRootTouchpadHandler.inClickCorner(0.8f, 0.95f, 120, 70))
        assertFalse(NonRootTouchpadHandler.inClickCorner(0.95f, 0.6f, 120, 70))
        assertTrue(NonRootTouchpadHandler.inClickCorner(0.9f, 0.9f, 0, 0))
        assertFalse(NonRootTouchpadHandler.inClickCorner(0.9f, 0.75f, 0, 0))
    }

    @Test
    fun secondaryStillReleasesWhenHostRejectsRawContact() {
        event(ACTION_DOWN, secondary = true, accepted = false)
        event(ACTION_UP, accepted = false)
        assertEquals(listOf(true, false), right)
        assertFalse(gesture.ownsDevice(1))
        assertEquals(0, cancels)
    }

    @Test
    fun cancelWhilePressedReleasesOnceAndDoesNotAffectNextTap() {
        event(ACTION_DOWN)
        event(ACTION_BUTTON_PRESS, buttonDown = true, corner = true)
        gesture.cancel { cancels++; true }
        event(ACTION_CANCEL)
        event(ACTION_DOWN)
        event(ACTION_UP)
        assertEquals(listOf(true, false), right)
        assertEquals(listOf(ACTION_DOWN, ACTION_DOWN, ACTION_UP), forwarded)
        assertEquals(1, cancels)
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
        assertTrue(gesture.ownsDevice(1))
        assertFalse(gesture.ownsDevice(2))
        event(ACTION_CANCEL, device = 2)
        assertEquals(0, cancels)
        event(ACTION_MOVE, desktop = false)
        event(ACTION_CANCEL)
        assertEquals(1, cancels)
        assertFalse(gesture.ownsDevice(1))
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
    fun lastFingerUpPreservesCornerPressUntilReleaseOrCancel() {
        for (end in listOf(ACTION_BUTTON_RELEASE, ACTION_CANCEL)) {
            right.clear()
            event(ACTION_DOWN)
            event(ACTION_BUTTON_PRESS, buttonDown = true, corner = true)
            event(ACTION_UP, buttonDown = true)
            assertEquals(listOf(true), right)
            assertFalse(gesture.ownsContacts(1))
            assertTrue(gesture.ownsDevice(1))
            assertEquals(0, gesture.mouseButtons(1, BUTTON_PRIMARY))
            event(end)
            assertEquals(listOf(true, false), right)
            assertFalse(gesture.ownsDevice(1))
        }
        assertEquals(2, cancels)
        assertTrue(left.none { it })
    }

    @Test
    fun cornerDragCanResumeOutsideCornerWhileButtonRemainsHeld() {
        event(ACTION_DOWN)
        event(ACTION_BUTTON_PRESS, buttonDown = true, corner = true)
        event(ACTION_UP, buttonDown = true)
        event(ACTION_DOWN, buttonDown = true)
        event(ACTION_MOVE, buttonDown = true)
        event(ACTION_BUTTON_RELEASE)
        event(ACTION_UP)
        assertEquals(listOf(true, false), right)
        assertTrue(left.none { it })
        assertEquals(2, cancels)
    }

    @Test
    fun liftingAfterSecondaryClickKeepsNativeLeftHeld() {
        event(ACTION_DOWN)
        event(ACTION_BUTTON_PRESS, buttonDown = true)
        event(ACTION_BUTTON_PRESS, buttonDown = true, secondary = true)
        event(ACTION_BUTTON_RELEASE, buttonDown = true)
        event(ACTION_UP, buttonDown = true)
        assertTrue(gesture.ownsDevice(1))
        assertTrue(left.last())
        assertEquals(ACTION_UP, forwarded.last())
        event(ACTION_BUTTON_RELEASE)
        assertFalse(gesture.ownsDevice(1))
        assertFalse(left.last())
        assertEquals(0, cancels)
    }

    @Test
    fun rejectedSingleButtonPacketDoesNotBlockTheNextGesture() {
        event(ACTION_BUTTON_PRESS, buttonDown = true, accepted = false, cancelAccepted = false)
        assertFalse(gesture.ownsDevice(1))
        event(ACTION_DOWN, device = 2)
        assertTrue(gesture.ownsContacts(2))
        assertEquals(0, cancels)
    }

    @Test
    fun partialHistoricalMoveWithLeftHeldStillForwardsReleaseWhileRightIsHeld() {
        event(ACTION_DOWN, desktop = false, captured = true)
        event(ACTION_BUTTON_PRESS, desktop = false, captured = true, buttonDown = true, accepted = false)
        event(ACTION_MOVE, desktop = false, captured = true, buttonDown = true, secondary = true, accepted = false)
        event(ACTION_BUTTON_RELEASE, desktop = false, captured = true, secondary = true)
        assertEquals(listOf(false, true, true, false), left)
        assertEquals(ACTION_BUTTON_RELEASE, forwarded.last())
        assertTrue(gesture.rightDown)
        event(ACTION_BUTTON_RELEASE, desktop = false, captured = true)
        event(ACTION_UP, desktop = false, captured = true)
        assertEquals(listOf(true, false), right)
        assertFalse(gesture.ownsDevice(1))
    }

    @Test
    fun rejectedNativeReleaseWithSecondaryHeldRetriesCancellation() {
        event(ACTION_BUTTON_PRESS, buttonDown = true)
        event(ACTION_BUTTON_PRESS, buttonDown = true, secondary = true)
        event(ACTION_BUTTON_RELEASE, secondary = true, accepted = false, cancelAccepted = false)
        assertEquals(listOf(true, false), right)
        assertEquals(1, cancels)
        assertTrue(gesture.ownsDevice(1))
        event(ACTION_DOWN)
        assertEquals(2, cancels)
        assertTrue(gesture.ownsContacts(1))
        assertEquals(listOf(true, true, false, false), left)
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
