package com.limelight.utils

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppActionSheetConfirmTest {
    private val confirm = AppActionSheet.ConfirmKeyHandler()
    private var clicks = 0

    private fun send(
        action: Int, key: Int = KeyEvent.KEYCODE_DPAD_CENTER, device: Int = 1,
        time: Long = 10L, repeat: Int = 0, canceled: Boolean = false
    ) = confirm.handle(action, key, device, time, repeat, canceled) { clicks++ }

    @Test fun openingRepeatAndReleaseAreConsumedAndOnlyAFreshPressConfirms() {
        val keys = listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A)
        for ((index, key) in keys.withIndex()) {
            assertTrue(send(KeyEvent.ACTION_UP, key))
            assertTrue(send(KeyEvent.ACTION_DOWN, key, repeat = 1))
            assertTrue(send(KeyEvent.ACTION_DOWN, key, repeat = 2))
            assertTrue(send(KeyEvent.ACTION_UP, key))
            assertFalse(confirm.isPressed)
            assertEquals(index, clicks)

            assertTrue(send(KeyEvent.ACTION_DOWN, key, time = 20))
            assertTrue(send(KeyEvent.ACTION_DOWN, key, time = 20, repeat = 1))
            assertTrue(confirm.isPressed)
            assertEquals(index, clicks)
            assertTrue(send(KeyEvent.ACTION_UP, key, time = 20))
            assertTrue(send(KeyEvent.ACTION_UP, key, time = 20))
            assertFalse(confirm.isPressed)
            assertEquals(index + 1, clicks)
        }
    }

    @Test fun otherKeysDevicesAndEarlierPressesCannotCompleteTheCurrentPress() {
        send(KeyEvent.ACTION_DOWN)
        send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
        send(KeyEvent.ACTION_UP, device = 2)
        send(KeyEvent.ACTION_UP, time = 9)
        assertEquals(0, clicks)
        assertTrue(confirm.isPressed)
        send(KeyEvent.ACTION_UP)
        assertEquals(1, clicks)
    }

    @Test fun cancelAndFocusLossDisarmAndNavigationPassesThrough() {
        send(KeyEvent.ACTION_DOWN)
        send(KeyEvent.ACTION_UP, canceled = true)
        assertFalse(confirm.isPressed)
        send(KeyEvent.ACTION_DOWN)
        confirm.clear()
        send(KeyEvent.ACTION_UP)
        assertEquals(0, clicks)
        assertFalse(send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        assertFalse(send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
    }
}
