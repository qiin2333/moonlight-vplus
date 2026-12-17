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
                initialComputerStateLoaded = true,
                freshHostStatusLoaded = true,
                pendingInitialFocus = true,
                hasUserMovedFocus = false,
                visibleAppIds = listOf(10, 20)
            )
        )
        assertFalse(
            shouldAttemptInitialAppFocus(
                initialComputerStateLoaded = true,
                freshHostStatusLoaded = true,
                pendingInitialFocus = true,
                hasUserMovedFocus = false,
                visibleAppIds = emptyList()
            )
        )
    }

    @Test
    fun waitsUntilTheInitialHostStateHasLoaded() {
        assertFalse(
            shouldAttemptInitialAppFocus(
                initialComputerStateLoaded = false,
                freshHostStatusLoaded = true,
                pendingInitialFocus = true,
                hasUserMovedFocus = false,
                visibleAppIds = listOf(10, 20)
            )
        )
    }

    @Test
    fun doesNotRepeatAutomaticFocusAfterTheInitialFocusWasApplied() {
        assertFalse(
            shouldAttemptInitialAppFocus(
                initialComputerStateLoaded = true,
                freshHostStatusLoaded = true,
                pendingInitialFocus = false,
                hasUserMovedFocus = false,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
    }

    @Test
    fun neverStealsFocusAfterUserInteracts() {
        assertFalse(
            shouldAttemptInitialAppFocus(
                initialComputerStateLoaded = true,
                freshHostStatusLoaded = true,
                pendingInitialFocus = true,
                hasUserMovedFocus = true,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
        assertFalse(
            shouldAttemptInitialAppFocus(
                initialComputerStateLoaded = true,
                freshHostStatusLoaded = true,
                pendingInitialFocus = false,
                hasUserMovedFocus = true,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
    }

    @Test
    fun cachedHostStateCannotConsumeInitialFocusBeforeFreshStatus() {
        assertFalse(
            shouldAttemptInitialAppFocus(
                initialComputerStateLoaded = true,
                freshHostStatusLoaded = false,
                pendingInitialFocus = true,
                hasUserMovedFocus = false,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
    }

    @Test
    fun freshHostStatusAllowsFocusUnlessUserAlreadyInteracted() {
        assertTrue(
            shouldAttemptInitialAppFocus(
                initialComputerStateLoaded = true,
                freshHostStatusLoaded = true,
                pendingInitialFocus = true,
                hasUserMovedFocus = false,
                visibleAppIds = listOf(10, 20, 30)
            )
        )
        assertFalse(
            shouldAttemptInitialAppFocus(
                initialComputerStateLoaded = true,
                freshHostStatusLoaded = true,
                pendingInitialFocus = true,
                hasUserMovedFocus = true,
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
