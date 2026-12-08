package com.limelight

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppViewInitialFocusPolicyTest {
    @Test
    fun resolvesRunningAppBeforeFirstApp() {
        assertEquals(
            2,
            resolveInitialAppFocusPosition(
                visibleAppIds = listOf(10, 20, 30, 40),
                runningAppId = 30
            )
        )
    }

    @Test
    fun fallsBackToFirstAppWhenNoAppIsRunning() {
        assertEquals(
            0,
            resolveInitialAppFocusPosition(
                visibleAppIds = listOf(10, 20, 30),
                runningAppId = 0
            )
        )
    }

    @Test
    fun fallsBackToFirstAppWhenRunningAppIsHiddenFromVisibleList() {
        assertEquals(
            0,
            resolveInitialAppFocusPosition(
                visibleAppIds = listOf(10, 20, 30),
                runningAppId = 99
            )
        )
    }

    @Test
    fun returnsNoPositionWhenAppListIsEmpty() {
        assertEquals(
            -1,
            resolveInitialAppFocusPosition(
                visibleAppIds = emptyList(),
                runningAppId = 30
            )
        )
    }

    @Test
    fun attemptsInitialFocusWhilePendingAndListIsNonEmpty() {
        assertTrue(
            shouldAttemptInitialAppFocus(
                pendingInitialFocus = true,
                hasUserMovedFocus = false,
                runningAppId = 0,
                initialFocusedAppId = 0,
                visibleAppIds = listOf(10, 20)
            )
        )
        assertFalse(
            shouldAttemptInitialAppFocus(
                pendingInitialFocus = true,
                hasUserMovedFocus = false,
                runningAppId = 10,
                initialFocusedAppId = 0,
                visibleAppIds = emptyList()
            )
        )
    }

    @Test
    fun correctsInitialFocusOnceWhenRunningAppArrivesAfterCacheFocus() {
        assertTrue(
            shouldAttemptInitialAppFocus(
                pendingInitialFocus = false,
                hasUserMovedFocus = false,
                runningAppId = 30,
                initialFocusedAppId = 10,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
        assertFalse(
            shouldAttemptInitialAppFocus(
                pendingInitialFocus = false,
                hasUserMovedFocus = false,
                runningAppId = 30,
                initialFocusedAppId = 30,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
        assertFalse(
            shouldAttemptInitialAppFocus(
                pendingInitialFocus = false,
                hasUserMovedFocus = false,
                runningAppId = 99,
                initialFocusedAppId = 10,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
    }

    @Test
    fun neverStealsFocusAfterUserInteracts() {
        assertFalse(
            shouldAttemptInitialAppFocus(
                pendingInitialFocus = true,
                hasUserMovedFocus = true,
                runningAppId = 30,
                initialFocusedAppId = 0,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
        assertFalse(
            shouldAttemptInitialAppFocus(
                pendingInitialFocus = false,
                hasUserMovedFocus = true,
                runningAppId = 30,
                initialFocusedAppId = 10,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
    }

    @Test
    fun recognizesDirectionalNavigationKeysAsUserFocusInput() {
        assertTrue(isAppViewFocusNavigationKey(KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(isAppViewFocusNavigationKey(KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(isAppViewFocusNavigationKey(KeyEvent.KEYCODE_DPAD_LEFT))
        assertTrue(isAppViewFocusNavigationKey(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(isAppViewFocusNavigationKey(KeyEvent.KEYCODE_TAB))
        assertFalse(isAppViewFocusNavigationKey(KeyEvent.KEYCODE_BUTTON_A))
        assertFalse(isAppViewFocusNavigationKey(KeyEvent.KEYCODE_BACK))
    }
}
