package com.limelight.binding.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerInputFocusTest {
    @Test fun returningToStreamRequiresANewPressOrAxisSample() {
        val focus = ControllerInputFocus(initiallyFocused = true)
        val downTime = 10L
        assertTrue(focus.accepts(downTime))
        focus.update(false, 20)
        assertFalse(focus.accepts(25))
        focus.update(true, 30)
        assertFalse(focus.accepts(downTime)) // repeat of the B press used to dismiss the wheel
        assertFalse(focus.accepts(25)) // queued motion from the other window
        assertTrue(focus.accepts(30))
        assertTrue(focus.accepts(31))
    }

    @Test fun repeatedFocusNotificationsKeepTheCurrentPressValid() {
        val focus = ControllerInputFocus(initiallyFocused = false)
        assertFalse(focus.accepts(5))
        focus.update(true, 10)
        focus.update(true, 20) // e.g. a mouse-only overlay changed visibility
        assertTrue(focus.accepts(15))
        focus.update(false, 30)
        focus.update(false, 40)
        focus.update(true, 50)
        assertFalse(focus.accepts(15))
        assertTrue(focus.accepts(51))
    }

    @Test fun missedGainRequiresForegroundWindowWithoutOverlay() {
        val focus = ControllerInputFocus(initiallyFocused = false)
        fun reconcile(fg: Boolean, window: Boolean, overlay: Boolean) {
            focus.recoverIfNeeded(fg, { window }, { overlay }) { focus.update(true, 100) }
        }
        reconcile(false, true, false)
        reconcile(true, false, false)
        reconcile(true, true, true)
        assertFalse(focus.focused)
        reconcile(true, true, false)
        assertFalse(focus.accepts(99))
        assertTrue(focus.accepts(101))
        focus.recoverIfNeeded(true, { error("unexpected window lookup") }, { false }) {
            error("already focused")
        }
    }
}
