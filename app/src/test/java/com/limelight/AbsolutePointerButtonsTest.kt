package com.limelight

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class AbsolutePointerButtonsTest {
    @Test fun aPressOnTheBlackBorderStaysSuppressedUntilRelease() {
        val buttons = AbsolutePointerButtons()
        assertEquals(0, buttons.update(MotionEvent.BUTTON_PRIMARY, allowNewPresses = false))
        assertEquals(0, buttons.update(MotionEvent.BUTTON_PRIMARY, allowNewPresses = true))
        assertEquals(0, buttons.update(0, allowNewPresses = true))
        assertEquals(MotionEvent.BUTTON_PRIMARY, buttons.update(MotionEvent.BUTTON_PRIMARY, allowNewPresses = true))
        assertEquals(MotionEvent.BUTTON_PRIMARY, buttons.update(MotionEvent.BUTTON_PRIMARY, allowNewPresses = false))
        assertEquals(0, buttons.update(0, allowNewPresses = false))
    }

    @Test fun eachButtonKeepsItsOwnPressOriginDuringADrag() {
        val buttons = AbsolutePointerButtons()
        val left = MotionEvent.BUTTON_PRIMARY
        val right = MotionEvent.BUTTON_SECONDARY
        assertEquals(left, buttons.update(left, allowNewPresses = true))
        assertEquals(left, buttons.update(left or right, allowNewPresses = false))
        assertEquals(left, buttons.update(left or right, allowNewPresses = true))
        assertEquals(0, buttons.update(right, allowNewPresses = false))
        assertEquals(0, buttons.update(0, allowNewPresses = false))
        assertEquals(right, buttons.update(right, allowNewPresses = true))
    }
}
