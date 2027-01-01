package com.limelight

import android.os.SystemClock
import android.view.KeyEvent
import androidx.preference.PreferenceManager
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.binding.PlatformBinding
import com.limelight.binding.input.MouseAxisCorrection
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.preferences.MouseCaptureMode
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class AbsoluteMouseLockTest {
    @Test fun capturedMovementStaysAbsoluteAndUnlockReleasesDrag() {
        val lockPrefs = PreferenceManager.getDefaultSharedPreferences(
            InstrumentationRegistry.getInstrumentation().targetContext
        )
        val key = PreferenceConfiguration.MOUSE_CAPTURE_MODE_PREF_STRING
        val modeBefore = lockPrefs.getString(key, null)
        val legacyKey = PreferenceConfiguration.ABSOLUTE_MOUSE_LOCK_PREF_STRING
        val legacy = lockPrefs.all[legacyKey] as? Boolean
        try {
            verifyCapturedMovement()
        } finally {
            lockPrefs.edit().putString(key, modeBefore).apply {
                if (legacy != null) putBoolean(legacyKey, legacy) else remove(legacyKey)
            }.commit()
        }
    }

    private fun verifyCapturedMovement() {
        KeyboardTestScenario.launch().use { scenario ->
            lateinit var recorder: RecordingConnection
            val focusDeadline = SystemClock.uptimeMillis() + 4000
            var focused = false
            do {
                scenario.onActivity { focused = it.streamView.hasWindowFocus() }
                if (!focused) SystemClock.sleep(20)
            } while (!focused && SystemClock.uptimeMillis() < focusDeadline)
            assertTrue("Stream window did not receive focus", focused)
            scenario.onActivity { game ->
                assumeTrue("Absolute mouse lock is unsupported on this device", game.supportsAbsoluteMouseLock)
                val session = Game::class.java.getDeclaredField("streamSession").apply {
                    isAccessible = true
                }.get(game) as StreamSessionCoordinator
                assertTrue(session.markConnectionAttempted())
                assertTrue(session.markConnectionEstablished())
                recorder = RecordingConnection(game)
                Game::class.java.getDeclaredField("conn").apply { isAccessible = true }.set(game, recorder)
                game.prefConfig.absoluteMouseMode = true
                game.prefConfig.mouseAxisCorrection = MouseAxisCorrection.OFF
                game.enableNativeMousePointer(true)
                game.setInputGrabState(true)
                game.setMouseCaptureMode(MouseCaptureMode.NEVER)
                toggleLockWithKeyboard(game)
                assertTrue(game.absoluteMouseLockEnabled)
                assertEquals("never", PreferenceManager.getDefaultSharedPreferences(game)
                    .getString(PreferenceConfiguration.MOUSE_CAPTURE_MODE_PREF_STRING, null))
                // Headless emulators have no physical mouse. Request capture on the real
                // window, then wait for Android's asynchronous capture notification.
                game.streamView.requestFocus()
                game.streamView.requestPointerCapture()
            }
            val deadline = SystemClock.uptimeMillis() + 3000
            var captured = false
            do {
                scenario.onActivity { captured = it.absoluteMouseLocked && it.streamView.hasPointerCapture() }
                if (!captured) SystemClock.sleep(20)
            } while (!captured && SystemClock.uptimeMillis() < deadline)
            assertTrue("Android did not grant pointer capture", captured)
            scenario.onActivity { game ->
                val view = game.streamView
                fun move(dx: Float, button: Int) {
                    val now = SystemClock.uptimeMillis()
                    val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
                    val coords = MotionEvent.PointerCoords().apply { x = dx; y = 0f }
                    val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, 1, arrayOf(props),
                        arrayOf(coords), 0, button, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE_RELATIVE, 0)
                    try { assertTrue(view.dispatchCapturedPointerEvent(event)) } finally { event.recycle() }
                }
                fun moveBatched(firstDx: Float, latestDx: Float, button: Int) {
                    val now = SystemClock.uptimeMillis()
                    val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
                    val coords = MotionEvent.PointerCoords().apply { x = firstDx; y = 0f }
                    val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, 1, arrayOf(props),
                        arrayOf(coords), 0, button, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE_RELATIVE, 0)
                    val latest = MotionEvent.PointerCoords().apply { x = latestDx; y = 0f }
                    event.addBatch(now + 1, arrayOf(latest), 0)
                    try { assertTrue(view.dispatchCapturedPointerEvent(event)) } finally { event.recycle() }
                }
                game.prefConfig.desktopMouseSpeedPercent = 100
                move(view.width * 2f, MotionEvent.BUTTON_PRIMARY)
                assertEquals(view.width - 1, recorder.lastX)
                assertEquals(1, recorder.downs)
                move(-3f, MotionEvent.BUTTON_PRIMARY)
                assertEquals(view.width - 4, recorder.lastX)
                // A batched +5 then -3 must clamp at the edge between samples: width-1, then width-4.
                moveBatched(5f, -3f, MotionEvent.BUTTON_PRIMARY)
                assertEquals(view.width - 4, recorder.lastX)
                game.prefConfig.desktopMouseSpeedPercent = 200
                move(-3f, MotionEvent.BUTTON_PRIMARY)
                assertEquals(view.width - 10, recorder.lastX)
                game.prefConfig.desktopMouseSpeedPercent = 50
                repeat(2) { move(-1f, MotionEvent.BUTTON_PRIMARY) }
                assertEquals(view.width - 11, recorder.lastX)
                game.setInputGrabState(false)
                assertFalse(game.absoluteMouseLocked)
                assertEquals(1, recorder.ups)
                assertTrue(game.absoluteMouseLockEnabled)
                toggleLockWithKeyboard(game)
                assertFalse(game.absoluteMouseLockEnabled)
                assertEquals("never", PreferenceManager.getDefaultSharedPreferences(game)
                    .getString(PreferenceConfiguration.MOUSE_CAPTURE_MODE_PREF_STRING, null))
            }
        }
    }

    private fun toggleLockWithKeyboard(game: Game) {
        val keys = listOf(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_L)
        keys.forEach { game.keyboardInputHandler.handleKeyDown(KeyEvent(KeyEvent.ACTION_DOWN, it)) }
        keys.asReversed().forEach { game.keyboardInputHandler.handleKeyUp(KeyEvent(KeyEvent.ACTION_UP, it)) }
    }

    private class RecordingConnection(game: Game) : NvConnection(game,
        ComputerDetails.AddressTuple("127.0.0.1", 1), 1, "test", "test", StreamConfiguration.Builder().build(),
        PlatformBinding.getCryptoProvider(game), null, game.currentTargetDisplay, null, false, false, false,
        resumeIfRunning = false) {
        var lastX = -1
        var downs = 0
        var ups = 0
        override fun sendMousePosition(x: Short, y: Short, referenceWidth: Short, referenceHeight: Short) { lastX = x.toInt() }
        override fun sendMouseButtonDown(mouseButton: Byte) { downs++ }
        override fun sendMouseButtonUp(mouseButton: Byte) { ups++ }
    }
}
