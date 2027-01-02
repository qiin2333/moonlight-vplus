package com.limelight

import android.view.MotionEvent
import com.limelight.nvstream.input.MouseButtonPacket.BUTTON_X1
import com.limelight.nvstream.input.MouseButtonPacket.BUTTON_X2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerButtonTest {
    private val events = mutableListOf<Boolean>()
    private val button = PointerButton { events.add(it) }

    @Test fun delayedLeftTapReleaseDoesNotEndPhysicalDrag() {
        val tap = Any()
        button.updateTouch(tap, true)
        button.updatePointer(1, held = true)
        button.updateTouch(tap, false)
        assertEquals(listOf(true), events)
        button.updatePointer(1, held = false)
        assertEquals(listOf(true, false), events)
    }

    @Test fun unpluggingOnlyReleasesTheRemovedDeviceButtons() {
        val middleEvents = mutableListOf<Boolean>()
        val middle = PointerButton { middleEvents.add(it) }
        button.updatePointer(1, held = true)
        middle.updatePointer(1, held = true)
        button.updatePointer(2, held = true)
        middle.updatePointer(2, held = false)
        button.updatePointer(1, held = false, tip = false)
        middle.updatePointer(1, held = false, tip = false)
        assertFalse(button.isPointerHeld(1))
        assertTrue(button.isPointerHeld(2))
        assertEquals(listOf(true), events)
        assertEquals(listOf(true, false), middleEvents)
        button.updatePointer(2, held = false, tip = false)
        assertEquals(listOf(true, false), events)
    }

    @Test fun physicalReleaseAndPenLiftDoNotEndTouchDrag() {
        val drag = Any()
        button.updatePointer(1, held = true)
        button.updateTouch(drag, true)
        button.updatePointer(1, held = false, tip = true)
        button.updatePointer(1, held = false, tip = false)
        assertEquals(listOf(true), events)
        button.releasePointers()
        button.updateTouch(drag, false)
        assertEquals(listOf(true, false), events)
    }

    @Test fun touchscreenTapDoesNotInterruptTouchpadDrag() {
        button.updateTouchpad(true)
        button.tap()
        assertNull(button.beginTimedTap())
        assertEquals(listOf(true), events)
        button.updateTouchpad(false)
        button.tap()
        assertEquals(listOf(true, false, true, false), events)
    }

    @Test fun delayedTapReleaseDoesNotEndANewerTouchpadDrag() {
        val release = checkNotNull(button.beginTimedTap())
        button.updateTouchpad(true)
        release.run()
        assertEquals(listOf(true), events)
        button.updateTouchpad(false)
        assertEquals(listOf(true, false), events)
    }

    @Test fun staleReleaseAfterFocusLossDoesNotEndTheNextTap() {
        val stale = checkNotNull(button.beginTimedTap())
        button.releasePointers()
        val current = checkNotNull(button.beginTimedTap())
        stale.run()
        assertEquals(listOf(true, false, true), events)
        current.run()
        assertEquals(listOf(true, false, true, false), events)
    }

    @Test fun touchscreenTapsAreDiscardedWhileMouseOrEraserHoldsRight() {
        button.updatePointer(1, held = true)
        button.tap()
        button.updatePointer(2, held = false, tip = true)
        button.updatePointer(1, held = false)
        button.tap()
        button.updatePointer(2, held = false, tip = false)
        assertEquals(listOf(true, false), events)
    }

    @Test fun eraserLiftDoesNotEndTouchpadDragAndViceVersa() {
        button.updateTouchpad(true)
        button.updatePointer(1, held = false, tip = true)
        button.updatePointer(1, held = false, tip = false)
        assertEquals(listOf(true), events)
        button.updatePointer(1, held = false, tip = true)
        button.updateTouchpad(false)
        assertEquals(listOf(true), events)
        button.updatePointer(1, held = false, tip = false)
        assertEquals(listOf(true, false), events)
    }

    @Test fun mouseAndEraserReleaseIndependently() {
        button.updatePointer(2, held = true)
        button.updatePointer(1, held = false, tip = true)
        button.updatePointer(1, held = false, tip = false)
        assertEquals(listOf(true), events)
        button.updatePointer(2, held = false)
        assertEquals(listOf(true, false), events)
    }

    @Test fun deviceCancelOnlyDropsItsOwnButtonsAndFocusLossClearsTheRest() {
        button.updateTouchpad(true)
        button.updatePointer(1, held = true, tip = true)
        button.updatePointer(2, held = true)
        button.updateTouchpad(false)
        button.updatePointer(1, held = false, tip = false)
        assertEquals(listOf(true), events)
        button.releasePointers()
        button.releasePointers()
        button.updateTouchpad(true)
        button.updateTouchpad(false)
        assertEquals(listOf(true, false, true, false), events)
    }
}

class MouseNavigationButtonsTest {
    private val events = mutableListOf<Pair<Byte, Boolean>>()
    private val buttons = MouseNavigationButtons { button, down -> events.add(button to down) }
    private val back = MotionEvent.BUTTON_BACK
    private val forward = MotionEvent.BUTTON_FORWARD

    @Test
    fun heldSideButtonsReleaseIndependentlyAfterSwitchingToSystemPointer() {
        buttons.update(back or forward, allowNewPresses = true)
        buttons.update(back or forward)
        buttons.update(forward)
        buttons.update(forward)
        buttons.update(0)
        assertEquals(listOf(BUTTON_X1 to true, BUTTON_X2 to true, BUTTON_X1 to false, BUTTON_X2 to false), events)
    }

    @Test
    fun desktopPressIsNotForwardedWhenCaptureResumesWhileHeld() {
        buttons.update(back)
        buttons.update(back or forward, allowNewPresses = true)
        buttons.update(0, allowNewPresses = true)
        assertEquals(listOf(BUTTON_X2 to true, BUTTON_X2 to false), events)
    }

    @Test
    fun releasingGrabPairsEachDownOnceAndAllowsANewPressAfterRelease() {
        buttons.update(back, allowNewPresses = true)
        buttons.releaseAll()
        buttons.releaseAll()
        buttons.update(back, allowNewPresses = true)
        buttons.update(0)
        buttons.update(back, allowNewPresses = true)
        buttons.update(0)
        assertEquals(listOf(BUTTON_X1 to true, BUTTON_X1 to false, BUTTON_X1 to true, BUTTON_X1 to false), events)
    }
}
