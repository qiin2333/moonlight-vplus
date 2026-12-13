package com.limelight

import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.limelight.preferences.PreferenceConfiguration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class MultifingerKeyboardGestureTest {
    @Test
    fun disabledShortcutDoesNotOpenKeyboardInTouchscreenTrackpadMode() =
        withTouchMode(trackpad = true, enhanced = false, enabled = false) { game ->
            tap(game, 3)
            assertFalse(game.streamView.isTextInputEnabled())
        }

    @Test
    fun disabledShortcutDoesNotOpenKeyboardInCompatibilityTouchMode() =
        withTouchMode(trackpad = false, enhanced = false, enabled = false) { game ->
            tap(game, 3)
            assertFalse(game.streamView.isTextInputEnabled())
        }

    @Test
    fun disabledShortcutDoesNotOpenKeyboardInEnhancedTouchMode() =
        withTouchMode(trackpad = false, enhanced = true, enabled = false) { game ->
            tap(game, 3)
            assertFalse(game.streamView.isTextInputEnabled())
        }

    @Test
    fun enabledTrackpadShortcutStillUsesThreeFingersWithFourConfigured() =
        withTouchMode(trackpad = true, enhanced = false, enabled = true) { game ->
            tap(game, 3)
            assertTrue(game.streamView.isTextInputEnabled())
        }

    @Test
    fun enabledEnhancedTouchShortcutUsesTheConfiguredFingerCount() =
        withTouchMode(trackpad = false, enhanced = true, enabled = true) { game ->
            tap(game, 3)
            assertFalse(game.streamView.isTextInputEnabled())
            tap(game, 4)
            assertTrue(game.streamView.isTextInputEnabled())
        }

    @Test
    fun canceledEnhancedTouchGestureDoesNotActivateOnTheNextTap() =
        withTouchMode(trackpad = false, enhanced = true, enabled = true) { game ->
            tap(game, 4, cancel = true)
            tap(game, 1)
            assertFalse(game.streamView.isTextInputEnabled())
        }

    private fun withTouchMode(trackpad: Boolean, enhanced: Boolean, enabled: Boolean, test: (Game) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val enabledKey = PreferenceConfiguration.ENABLE_KEYBOARD_TOGGLE_IN_NATIVE_TOUCH
        val countKey = PreferenceConfiguration.NATIVE_TOUCH_FINGERS_TO_TOGGLE_KEYBOARD_PREF_STRING
        val previousEnabled = prefs.all[enabledKey] as? Boolean
        val previousCount = prefs.all[countKey] as? Int
        prefs.edit().putBoolean(enabledKey, enabled).putInt(countKey, 4).apply()
        try {
            KeyboardTestScenario.launch().use { scenario ->
                scenario.onActivity { game ->
                    game.prefConfig.screenDs5Touchpad = false
                    game.setTouchMode(trackpad)
                    game.setEnhancedTouch(enhanced)
                    game.setInputGrabState(true)
                    assertFalse(game.streamView.isTextInputEnabled())
                    test(game)
                }
            }
        } finally {
            prefs.edit().apply {
                if (previousEnabled == null) remove(enabledKey) else putBoolean(enabledKey, previousEnabled)
                if (previousCount == null) remove(countKey) else putInt(countKey, previousCount)
            }.apply()
        }
    }

    private fun tap(game: Game, fingers: Int, cancel: Boolean = false) {
        val start = SystemClock.uptimeMillis() - 100
        var time = start
        fun send(action: Int, count: Int, index: Int = 0) {
            val properties = Array(count) { i -> MotionEvent.PointerProperties().apply {
                id = i
                toolType = MotionEvent.TOOL_TYPE_FINGER
            } }
            val coordinates = Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = 60f + i * 24f
                y = 80f
                pressure = 1f
            } }
            val event = MotionEvent.obtain(
                start, time++, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                count, properties, coordinates, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try {
                val handled = game.onTouch(game.streamView, event)
                if (count == 1 || game.prefConfig.enableEnhancedTouch) assertTrue(handled)
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, 1)
        for (count in 2..fingers) send(MotionEvent.ACTION_POINTER_DOWN, count, count - 1)
        if (cancel) {
            send(MotionEvent.ACTION_CANCEL, fingers)
        } else {
            for (count in fingers downTo 2) send(MotionEvent.ACTION_POINTER_UP, count, count - 1)
            send(MotionEvent.ACTION_UP, 1)
        }
    }
}
