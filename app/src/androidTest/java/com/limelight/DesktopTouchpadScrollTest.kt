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
                    val view = game.streamView
                    val config = ViewConfiguration.get(view.context)
                    val start = SystemClock.uptimeMillis()
                    val props = MotionEvent.PointerProperties().apply {
                        id = 0
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    }
                    fun coords(dx: Float, dy: Float) = MotionEvent.PointerCoords().apply {
                        x = 32f
                        y = 64f
                        setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, dx)
                        setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, dy)
                    }
                    fun dispatch(action: Int, time: Long, sample: MotionEvent.PointerCoords,
                                 next: MotionEvent.PointerCoords? = null) {
                        val event = requireNotNull(MotionEvent.obtain(start, time, action, 1, arrayOf(props), arrayOf(sample),
                            0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE, view.display.displayId,
                            0, MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE))
                        try {
                            if (next != null) event.addBatch(time + 1, arrayOf(next), 0)
                            assertTrue(game.onTouch(view, event))
                        } finally {
                            event.recycle()
                        }
                    }
                    val x = config.scaledHorizontalScrollFactor
                    val y = config.scaledVerticalScrollFactor
                    dispatch(MotionEvent.ACTION_DOWN, start, coords(0f, 0f))
                    dispatch(MotionEvent.ACTION_MOVE, start + 1, coords(x, y), coords(x / 2, -y / 2))
                    dispatch(MotionEvent.ACTION_UP, start + 3, coords(0f, 0f))
                    assertEquals(listOf(120, 60), recorder.horizontal)
                    assertEquals(listOf(-120, 60), recorder.vertical)
                    assertEquals(0, recorder.positions)
                } finally {
                    connectionField.set(game, original)
                }
            }
        }
    }

    private class RecordingConnection(game: Game) : NvConnection(game,
        ComputerDetails.AddressTuple("127.0.0.1", 1), 1, "test", "test", StreamConfiguration.Builder().build(),
        PlatformBinding.getCryptoProvider(game), null, game.currentTargetDisplay, null, false, false, false) {
        val horizontal = mutableListOf<Int>()
        val vertical = mutableListOf<Int>()
        var positions = 0

        override fun sendMouseHighResScroll(scrollAmount: Short) { vertical.add(scrollAmount.toInt()) }
        override fun sendMouseHighResHScroll(scrollAmount: Short) { horizontal.add(scrollAmount.toInt()) }
        override fun sendMousePosition(x: Short, y: Short, referenceWidth: Short, referenceHeight: Short) { positions++ }
    }
}
