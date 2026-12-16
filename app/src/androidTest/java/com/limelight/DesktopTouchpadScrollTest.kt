package com.limelight

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.limelight.binding.PlatformBinding
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class DesktopTouchpadScrollTest {
    @Test
    fun classifiedMouseSwipeSendsBatchedScrollWithoutMovingHostCursor() {
        withDesktopPointer { game, recorder ->
            val config = ViewConfiguration.get(game.streamView.context)
            val start = SystemClock.uptimeMillis()
            fun coords(dx: Float, dy: Float) = MotionEvent.PointerCoords().apply {
                x = 32f
                y = 64f
                setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, dx)
                setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, dy)
            }
            val x = config.scaledHorizontalScrollFactor
            val y = config.scaledVerticalScrollFactor
            dispatchSwipe(game, MotionEvent.ACTION_DOWN, start, start, coords(0f, 0f))
            dispatchSwipe(game, MotionEvent.ACTION_MOVE, start, start + 1, coords(x, y), coords(x / 2, -y / 2))
            dispatchSwipe(game, MotionEvent.ACTION_UP, start, start + 3, coords(0f, 0f))
            assertWheelUnits(listOf(120, 60), recorder.horizontal)
            assertWheelUnits(listOf(-120, 60), recorder.vertical)
            assertEquals(0, recorder.positions)
        }
    }

    @Test
    fun classifiedMouseScrollSendsBothWheelAxesWithoutMovingHostCursor() {
        withDesktopPointer { game, recorder ->
            val now = SystemClock.uptimeMillis()
            val coords = MotionEvent.PointerCoords().apply {
                x = 32f
                y = 64f
                setAxisValue(MotionEvent.AXIS_HSCROLL, 0.5f)
                setAxisValue(MotionEvent.AXIS_VSCROLL, -1f)
            }
            dispatchSwipe(game, MotionEvent.ACTION_SCROLL, now, now, coords)
            assertEquals(listOf(60), recorder.horizontal)
            assertEquals(listOf(-120), recorder.vertical)
            assertEquals(0, recorder.positions)
        }
    }

    private fun assertWheelUnits(expected: List<Int>, actual: List<Int>) {
        assertEquals(expected.size, actual.size)
        // Display-density factors can produce 119.999... wheel units. The scaler
        // retains that fraction, so allow one integer unit while checking every
        // packet, its order, and the total instead of requiring exact rounding.
        expected.zip(actual).forEach { (wanted, emitted) ->
            assertTrue(emitted - wanted in -1..1)
        }
        assertTrue(actual.sum() - expected.sum() in -1..1)
    }

    private fun dispatchSwipe(
        game: Game, action: Int, start: Long, time: Long, sample: MotionEvent.PointerCoords,
        next: MotionEvent.PointerCoords? = null
    ) {
        val view = game.streamView
        val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val event = requireNotNull(MotionEvent.obtain(start, time, action, 1, arrayOf(props), arrayOf(sample),
            0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE, view.display.displayId,
            0, MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE))
        try {
            if (next != null) event.addBatch(time + 1, arrayOf(next), 0)
            val handled = if (action == MotionEvent.ACTION_SCROLL) game.onGenericMotion(view, event)
                else game.onTouch(view, event)
            assertTrue(handled)
        } finally {
            event.recycle()
        }
    }

    private fun withDesktopPointer(test: (Game, RecordingConnection) -> Unit) {
        KeyboardTestScenario.launch().use { scenario ->
            scenario.onActivity { game ->
                val original = game.conn
                val connectionField = Game::class.java.getDeclaredField("conn").apply { isAccessible = true }
                val recorder = RecordingConnection(game)
                connectionField.set(game, recorder)
                try {
                    game.prefConfig.absoluteMouseMode = true
                    game.enableNativeMousePointer(true)
                    game.setInputGrabState(true)
                    test(game, recorder)
                } finally {
                    connectionField.set(game, original)
                }
            }
        }
    }

    private class RecordingConnection(game: Game) : NvConnection(game,
        ComputerDetails.AddressTuple("127.0.0.1", 1), 1, "test", "test", StreamConfiguration.Builder().build(),
        PlatformBinding.getCryptoProvider(game), null, game.currentTargetDisplay, null, false, false, false,
        resumeIfRunning = false) {
        val horizontal = mutableListOf<Int>()
        val vertical = mutableListOf<Int>()
        var positions = 0

        override fun sendMouseHighResScroll(scrollAmount: Short) { vertical.add(scrollAmount.toInt()) }
        override fun sendMouseHighResHScroll(scrollAmount: Short) { horizontal.add(scrollAmount.toInt()) }
        override fun sendMousePosition(x: Short, y: Short, referenceWidth: Short, referenceHeight: Short) { positions++ }
    }
}
