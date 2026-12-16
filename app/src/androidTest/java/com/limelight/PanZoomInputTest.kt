package com.limelight

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.limelight.binding.input.touch.TouchContext
import com.limelight.binding.input.touch.NativeTouchContext
import com.limelight.binding.input.touch.RelativeTouchContext
import com.limelight.binding.PlatformBinding
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.input.MouseButtonPacket
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.preferences.TouchpadInputPreferences
import com.limelight.ui.StreamView
import com.limelight.ui.CursorView
import com.limelight.ui.PanZoomControl
import com.limelight.utils.PanZoomHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class PanZoomInputTest {
    @get:Rule
    val rule = ActivityScenarioRule<HelpActivity>(
        Intent(ApplicationProvider.getApplicationContext(), HelpActivity::class.java)
            .setData(Uri.parse("about:blank")))

    @Test fun touchAndPointStillClickWithPanZoomEnabledAtFitAndZoomedSizes() = withInputOnTestThread { input ->
        for (native in listOf(false, true)) {
            for (zoomed in listOf(false, true)) {
                rule.scenario.onActivity {
                    input.selectMode(trackpad = false, native = native)
                    input.game.resetPanZoom()
                    input.game.setisTouchOverrideEnabled(true)
                    if (zoomed) input.pinch()
                    input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
                    input.connection.buttons.clear()
                    input.connection.touches.clear()
                    val beforeX = input.stream.x
                    val beforeY = input.stream.y
                    input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f, delay = 800)
                    input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
                    if (native) {
                        assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_UP),
                            input.connection.touches.map { it.first })
                    } else {
                        assertTrue("Point mode must send a left click while Pan and Zoom is enabled",
                            input.connection.buttons.contains(true to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_LEFT))
                    }
                    assertEquals(beforeX, input.stream.x, 0f)
                    assertEquals(beforeY, input.stream.y, 0f)
                }
                // Let the actual absolute-touch context release its delayed tap on the main loop.
                SystemClock.sleep(150)
                rule.scenario.onActivity {
                    if (!native) assertEquals(listOf(
                        true to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_LEFT,
                        false to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
                }
            }
        }
    }

    @Test fun videoAndBackgroundEventsHitTheSameRemotePointAtEveryZoom() = withInput { input ->
        input.selectMode(trackpad = false)
        for (zoom in listOf(1f, 2f, 10f)) {
            input.stream.scaleX = zoom
            input.stream.scaleY = zoom
            input.stream.x = -100f
            input.stream.y = -50f
            input.send(input.background, MotionEvent.ACTION_DOWN, 100f * zoom - 100f, 150f * zoom - 50f)
            input.send(input.background, MotionEvent.ACTION_UP, 100f * zoom - 100f, 150f * zoom - 50f)
            assertEquals(100 to 150, input.absolute.down.last())
            assertEquals(100 to 150, input.absolute.up.last())
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 150f)
            input.send(input.stream, MotionEvent.ACTION_UP, 100f, 150f)
            assertEquals(100 to 150, input.absolute.down.last())
            assertEquals(100 to 150, input.absolute.up.last())
        }
        assertTrue(input.relative.down.isEmpty())
    }

    @Test fun borderPressesStayIgnoredAndInsideDragsStillReleaseOutside() = withInput { input ->
        input.selectMode(trackpad = false)
        input.stream.scaleX = 0.5f
        input.stream.scaleY = 0.5f
        input.send(input.background, MotionEvent.ACTION_DOWN, 50f, 50f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_UP, 200f, 100f)
        assertTrue(input.absolute.down.isEmpty())
        assertTrue(input.absolute.up.isEmpty())

        input.send(input.background, MotionEvent.ACTION_DOWN, 150f, 100f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 500f, 300f)
        input.send(input.background, MotionEvent.ACTION_UP, 500f, 300f)
        assertEquals(listOf(100 to 100), input.absolute.down)
        assertEquals(listOf(400 to 200), input.absolute.up)
    }

    @Test fun disablingPanZoomIgnoresTheRemainingFingerThenRestoresTheSelectedMode() = withInput { input ->
        input.selectMode(trackpad = false)
        input.game.setisTouchOverrideEnabled(true)
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, delay = 800)
        val downsBeforeClosing = input.absolute.down.size
        val upsBeforeClosing = input.absolute.up.size
        input.game.setisTouchOverrideEnabled(false)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 200f, 100f, 2)
        input.send(input.background, MotionEvent.ACTION_MOVE, 250f, 100f)
        input.send(input.background, MotionEvent.ACTION_UP, 250f, 100f)
        assertEquals(downsBeforeClosing, input.absolute.down.size)
        assertEquals(upsBeforeClosing, input.absolute.up.size)
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
        input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
        assertEquals(100 to 50, input.absolute.down.last())
        assertEquals(listOf(100 to 50), input.absolute.up)
    }

    @Test fun pinchKeepsTheNextGestureInTheSelectedRemoteInputMode() = withInput { input ->
        for (trackpad in listOf(true, false)) {
            input.selectMode(trackpad)
            input.game.panZoomHandler.resetToFit()
            input.game.setisTouchOverrideEnabled(true)
            val selected = if (trackpad) input.relative else input.absolute
            val cancellations = selected.cancellations
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 0f, 100f, 2, secondX = 600f)
            input.send(input.background, MotionEvent.ACTION_MOVE, -200f, 100f, 2, secondX = 800f)
            input.send(input.background, MotionEvent.ACTION_MOVE, -500f, 100f, 2, secondX = 1100f)
            val downsBeforeRelease = selected.down.size
            val upsBeforeRelease = selected.up.size
            val movesBeforeRelease = selected.moves.size
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), -500f, 100f, 2, secondX = 1100f)
            input.send(input.background, MotionEvent.ACTION_MOVE, -400f, 100f)
            input.send(input.background, MotionEvent.ACTION_UP, -500f, 100f)
            assertTrue("Pinch must enlarge the video", input.stream.width * input.stream.scaleX > 800f)
            assertEquals(cancellations + 1, selected.cancellations)
            assertEquals(downsBeforeRelease, selected.down.size)
            assertEquals(upsBeforeRelease, selected.up.size)
            assertEquals(movesBeforeRelease, selected.moves.size)
            val beforeX = input.stream.x
            val beforeY = input.stream.y
            val beforeScale = input.stream.scaleX
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 150f)
            input.send(input.background, MotionEvent.ACTION_UP, 200f, 150f)
            assertTrue(selected.up.size > upsBeforeRelease)
            assertEquals(beforeX, input.stream.x, 0f)
            assertEquals(beforeY, input.stream.y, 0f)
            assertEquals(beforeScale, input.stream.scaleX, 0f)
            assertEquals(trackpad, input.game.prefConfig.touchscreenTrackpad)
            assertFalse(input.game.cursorVisible)
        }
    }

    @Test fun parallelTwoFingerScrollDoesNotZoomOrCancelOriginalInput() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        val cancellations = input.relative.cancellations
        val unit = 400f * input.stream.resources.displayMetrics.density
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 200f + unit)
        input.send(input.background, MotionEvent.ACTION_MOVE, 200f, 150f, 2, secondX = 200f + unit)
        input.send(input.background, MotionEvent.ACTION_MOVE, 200f, 200f, 2, secondX = 200f + unit)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 200f, 200f, 2, secondX = 200f + unit)
        input.send(input.background, MotionEvent.ACTION_UP, 200f, 200f)
        assertEquals(cancellations, input.relative.cancellations)
        assertEquals(listOf(200 to 150, 200 to 200), input.relative.moves)
        assertEquals(1f, input.stream.scaleX, 0f)
        assertEquals(100f, input.stream.x, 0f)
        assertEquals(50f, input.stream.y, 0f)
    }

    @Test fun nativeTouchSendsMappedDownMoveAndUpWithPanZoomEnabledOrDisabled() = withInput { input ->
        input.selectMode(trackpad = false, native = true)
        for (enabled in listOf(false, true)) {
            input.game.setisTouchOverrideEnabled(enabled)
            input.stream.scaleX = 2f
            input.stream.scaleY = 2f
            input.stream.x = -100f
            input.stream.y = -50f
            input.connection.touches.clear()
            input.send(input.background, MotionEvent.ACTION_DOWN, 100f, 50f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 140f, 70f)
            input.send(input.background, MotionEvent.ACTION_UP, 140f, 70f)
            assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_MOVE,
                MoonBridge.LI_TOUCH_EVENT_UP), input.connection.touches.map { it.first })
            assertEquals(0.25f, input.connection.touches.first().second, 0.001f)
            assertEquals(0.25f, input.connection.touches.first().third, 0.001f)
            assertEquals(0.3f, input.connection.touches.last().second, 0.001f)
            assertEquals(0.3f, input.connection.touches.last().third, 0.001f)
        }
        assertTrue(input.absolute.down.isEmpty())
        assertTrue(input.relative.down.isEmpty())
        assertEquals(-100f, input.stream.x, 0f)
    }

    @Test fun nativePinchStaysLocalAndDisablingPanZoomRestoresTouch() = withInput { input ->
        input.selectMode(trackpad = false, native = true)
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val types = input.connection.touches.map { it.first }
        assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL), types)
        input.game.setisTouchOverrideEnabled(false)
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
        input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_UP, input.connection.touches.last().first)
        assertFalse(input.game.getisTouchOverrideEnabled())
    }

    @Test fun pointerHoldPansAndIgnoresRemainingContactsUntilRelease() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        val beforeScale = input.stream.scaleX
        val selected = input.relative
        val cancellations = selected.cancellations
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f,
            delay = ViewConfiguration.getLongPressTimeout().toLong() + 50)
        assertEquals(beforeX + 40f, input.stream.x, 0.01f)
        assertEquals(beforeY - 20f, input.stream.y, 0.01f)
        assertEquals(beforeScale, input.stream.scaleX, 0f)
        assertEquals(cancellations + 1, selected.cancellations)
        val downs = selected.down.size
        val ups = selected.up.size
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 240f, 80f, 2, secondX = 440f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 60f)
        input.send(input.background, MotionEvent.ACTION_UP, 280f, 60f)
        assertEquals(beforeX + 40f, input.stream.x, 0.01f)
        assertEquals(beforeY - 20f, input.stream.y, 0.01f)
        assertEquals(downs, selected.down.size)
        assertEquals(ups, selected.up.size)
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
        input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
        assertEquals(ups + 1, selected.up.size)
        assertTrue(input.game.getisTouchOverrideEnabled())
    }

    @Test fun stationaryTwoFingerTapWhileZoomedKeepsOriginalInput() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.relative.moves.clear()
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        val beforeScale = input.stream.scaleX
        val cancellations = input.relative.cancellations
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f, delay = 800)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_UP, 200f, 100f)
        assertEquals(cancellations + 1, input.relative.cancellations)
        assertTrue(input.relative.moves.isEmpty())
        assertTrue(input.relative.up.isEmpty())
        assertEquals(listOf(true to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_RIGHT,
            false to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_RIGHT), input.connection.buttons)
        assertEquals(beforeX, input.stream.x, 0f)
        assertEquals(beforeY, input.stream.y, 0f)
        assertEquals(beforeScale, input.stream.scaleX, 0f)
    }

    @Test fun parallelMovementAfterPinchingDoesNotPanOrResumeRemoteInputUntilRelease() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 0f, 100f, 2, secondX = 600f)
        input.send(input.background, MotionEvent.ACTION_MOVE, -200f, 100f, 2, secondX = 800f)
        input.send(input.background, MotionEvent.ACTION_MOVE, -500f, 100f, 2, secondX = 1100f)
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        val beforeScale = input.stream.scaleX
        val moves = input.relative.moves.size
        val ups = input.relative.up.size
        input.send(input.background, MotionEvent.ACTION_MOVE, -460f, 80f, 2, secondX = 1140f)
        assertEquals(beforeX, input.stream.x, 0.01f)
        assertEquals(beforeY, input.stream.y, 0.01f)
        assertEquals(beforeScale, input.stream.scaleX, 0f)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), -460f, 80f, 2, secondX = 1140f)
        input.send(input.background, MotionEvent.ACTION_UP, -460f, 80f)
        assertEquals(moves, input.relative.moves.size)
        assertEquals(ups, input.relative.up.size)
    }

    @Test fun dedicatedHandleUsesFastDefaultWithoutSendingRemoteTouches() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val root = input.stream.parent as FrameLayout
        val control = (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<PanZoomControl>().single()
        assertEquals(View.VISIBLE, control.visibility)
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        val downs = input.relative.down.size
        val ups = input.relative.up.size
        val now = SystemClock.uptimeMillis()
        fun handle(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(now, now + 20, action, x, y, 0)
            try { assertTrue(control.onTouchEvent(event)) } finally { event.recycle() }
        }
        handle(MotionEvent.ACTION_DOWN, 10f, 10f)
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 100f)
        handle(MotionEvent.ACTION_MOVE, -30f, -10f)
        handle(MotionEvent.ACTION_UP, -30f, -10f)
        input.send(input.stream, MotionEvent.ACTION_UP, 100f, 100f)
        assertEquals(beforeX - 80f, input.stream.x, 0.01f)
        assertEquals(beforeY - 40f, input.stream.y, 0.01f)
        assertEquals(downs, input.relative.down.size)
        assertEquals(ups, input.relative.up.size)
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
        input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
        assertEquals(ups + 1, input.relative.up.size)
        input.game.setisTouchOverrideEnabled(false)
        assertEquals(View.GONE, control.visibility)
    }

    @Test fun handleSpeedFollowsPointerSensitivityOnTheNextDrag() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val root = input.stream.parent as FrameLayout
        val control = (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<PanZoomControl>().single()
        for (percent in listOf(150, 100)) {
            input.game.updateTouchpadSensitivity(percent)
            val beforeX = input.stream.x
            val beforeY = input.stream.y
            val now = SystemClock.uptimeMillis()
            for ((action, xy) in listOf(MotionEvent.ACTION_DOWN to (10f to 10f),
                MotionEvent.ACTION_MOVE to (-30f to -10f), MotionEvent.ACTION_UP to (-30f to -10f))) {
                val event = MotionEvent.obtain(now, now + 20, action, xy.first, xy.second, 0)
                try { assertTrue(control.onTouchEvent(event)) } finally { event.recycle() }
            }
            assertEquals(beforeX - 40f * percent / 100f, input.stream.x, 0.01f)
            assertEquals(beforeY - 20f * percent / 100f, input.stream.y, 0.01f)
        }
    }

    @Test fun touchpadUsesFastDefaultAndAppliesSavedSensitivityToTheNextGesture() = withInput { input ->
        input.stream.layout(0, 0, 1280, 720)
        input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
        val touch = input.game.relativeTouchContextMap[0] as RelativeTouchContext
        touch.initializeLocalCursorRenderer(CursorView(input.stream.context), 1280, 720)
        try {
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 100f)
            input.send(input.stream, MotionEvent.ACTION_MOVE, 180f, 140f)
            input.send(input.stream, MotionEvent.ACTION_UP, 180f, 140f)
            assertEquals(listOf(800 to 440), input.connection.mousePositions)

            input.game.updateTouchpadSensitivity(100)
            input.send(input.stream, MotionEvent.ACTION_DOWN, 300f, 300f)
            input.send(input.stream, MotionEvent.ACTION_MOVE, 380f, 340f)
            input.send(input.stream, MotionEvent.ACTION_UP, 380f, 340f)
            assertEquals(listOf(800 to 440, 880 to 480), input.connection.mousePositions)
            assertEquals(100, TouchpadInputPreferences.read(input.stream.context).sensitivity)
        } finally {
            touch.destroyLocalCursorRenderer()
        }
    }

    @Test fun smallTwoFingerDriftStillAllowsHoldingToPan() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        val cancellations = input.relative.cancellations
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 201f, 99f, 2, secondX = 401f)
        assertEquals(beforeX, input.stream.x, 0f)
        assertEquals(beforeY, input.stream.y, 0f)
        assertEquals(cancellations, input.relative.cancellations)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f,
            delay = ViewConfiguration.getLongPressTimeout().toLong() + 50)
        assertEquals(beforeX + 40f, input.stream.x, 0.01f)
        assertEquals(beforeY - 20f, input.stream.y, 0.01f)
        assertEquals(cancellations + 1, input.relative.cancellations)
        assertEquals(listOf(201 to 99), input.relative.moves)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 240f, 80f, 2, secondX = 440f)
        input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
    }

    @Test fun addingAndLiftingAThirdFingerDoesNotPanTheViewport() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f, detectorOnly = true)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f,
            2, secondX = 400f, detectorOnly = true)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f,
            2, secondX = 440f, detectorOnly = true, delay = ViewConfiguration.getLongPressTimeout().toLong() + 50)
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (2 shl 8), 240f, 80f,
            3, secondX = 440f, detectorOnly = true)
        input.send(input.background, MotionEvent.ACTION_MOVE, 260f, 60f,
            3, secondX = 460f, detectorOnly = true)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (2 shl 8), 260f, 60f,
            3, secondX = 460f, detectorOnly = true)
        input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 40f,
            2, secondX = 480f, detectorOnly = true)
        assertEquals(beforeX, input.stream.x, 0.01f)
        assertEquals(beforeY, input.stream.y, 0.01f)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 280f, 40f,
            2, secondX = 480f, detectorOnly = true)
        input.send(input.background, MotionEvent.ACTION_UP, 280f, 40f, detectorOnly = true)
    }

    @Test fun holdingTheHandleRepositionsItAndRemembersItsBoundedPosition() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val root = input.stream.parent as FrameLayout
        val control = (0 until root.childCount).map { root.getChildAt(it) }.filterIsInstance<PanZoomControl>().single()
        control.layout(600, 150, 720, 270)
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        val now = SystemClock.uptimeMillis()
        fun handle(action: Int, x: Float, y: Float, elapsed: Long) {
            val event = MotionEvent.obtain(now, now + elapsed, action, x, y, 0)
            try { assertTrue(control.onTouchEvent(event)) } finally { event.recycle() }
        }
        val held = ViewConfiguration.getLongPressTimeout().toLong() + 50
        handle(MotionEvent.ACTION_DOWN, 20f, 20f, 0)
        handle(MotionEvent.ACTION_MOVE, -80f, -30f, held)
        assertTrue(control.isActivated)
        assertEquals(500f, control.x, 0f)
        assertEquals(100f, control.y, 0f)
        assertEquals(beforeX, input.stream.x, 0f)
        assertEquals(beforeY, input.stream.y, 0f)
        handle(MotionEvent.ACTION_MOVE, -2000f, -2000f, held + 20)
        handle(MotionEvent.ACTION_UP, -2000f, -2000f, held + 40)
        assertEquals(0f, control.x, 0f)
        assertEquals(0f, control.y, 0f)
        assertFalse(control.isActivated)
        input.game.setisTouchOverrideEnabled(false)
        input.game.setisTouchOverrideEnabled(true)
        assertEquals(0f, control.x, 0f)
        assertEquals(0f, control.y, 0f)
        val restored = PanZoomControl(control.context, {}, { _, _ -> })
        root.addView(restored)
        restored.layout(600, 150, 720, 270)
        assertEquals(0f, restored.x, 0f)
        assertEquals(0f, restored.y, 0f)
        root.removeView(restored)
        // An ordinary drag still pans, rather than repositioning the icon again.
        handle(MotionEvent.ACTION_DOWN, 20f, 20f, held + 100)
        handle(MotionEvent.ACTION_MOVE, 60f, 40f, held + 120)
        handle(MotionEvent.ACTION_UP, 60f, 40f, held + 140)
        assertEquals(0f, control.x, 0f)
        assertEquals(0f, control.y, 0f)
        assertTrue(input.stream.x > beforeX)
        assertTrue(input.stream.y > beforeY)
    }

    @Test fun relativeTouchpadKeepsScreenPixelDeltasWithoutClamping() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.stream.scaleX = 0.5f
        input.stream.scaleY = 0.5f
        input.send(input.background, MotionEvent.ACTION_DOWN, 50f, 50f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 500f, 300f)
        input.send(input.background, MotionEvent.ACTION_UP, 500f, 300f)
        assertEquals(listOf(50 to 50), input.relative.down)
        assertEquals(listOf(500 to 300), input.relative.up)
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 100f)
        input.send(input.stream, MotionEvent.ACTION_UP, 1000f, 600f)
        assertEquals(50 to 50, input.relative.down.last())
        assertEquals(500 to 300, input.relative.up.last())
        assertTrue(input.absolute.down.isEmpty())
    }

    @Test fun switchingModesSelectsPointPanningOrPointerMovement() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        for (trackpad in listOf(false, true, false, true)) {
            input.selectMode(trackpad)
            input.game.resetPanZoom()
            input.pinch()
            val selected = if (trackpad) input.relative else input.absolute
            val other = if (trackpad) input.absolute else input.relative
            val previousDowns = selected.down.size
            val previousUps = selected.up.size
            val previousOtherDowns = other.down.size
            val beforeX = input.stream.x
            val beforeY = input.stream.y
            val beforeScale = input.stream.scaleX
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f)
            input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
            assertEquals(previousDowns + if (trackpad) 1 else 0, selected.down.size)
            assertEquals(previousUps + if (trackpad) 1 else 0, selected.up.size)
            assertEquals(beforeX + if (trackpad) 0f else 40f, input.stream.x, 0f)
            assertEquals(beforeY - if (trackpad) 0f else 20f, input.stream.y, 0f)
            assertEquals(previousOtherDowns, other.down.size)
            assertEquals(beforeScale, input.stream.scaleX, 0f)
        }
    }

    @Test fun closingIgnoresContactsDuringTouchInputOrPointPanning() = withInput { input ->
        for (native in listOf(false, true)) {
            input.selectMode(trackpad = false, native = native)
            input.game.resetPanZoom()
            input.game.setisTouchOverrideEnabled(true)
            input.pinch()
            val ups = input.absolute.up.size
            val beforeX = input.stream.x
            val beforeY = input.stream.y
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f)
            val pannedX = beforeX + if (native) 0f else 40f
            assertEquals(pannedX, input.stream.x, 0f)
            assertEquals(beforeY - if (native) 0f else 20f, input.stream.y, 0f)
            if (native) assertEquals(MoonBridge.LI_TOUCH_EVENT_MOVE, input.connection.touches.last().first)
            else assertTrue(input.absolute.moves.isEmpty())
            input.game.setisTouchOverrideEnabled(false)
            val downs = input.absolute.down.size
            val touches = input.connection.touches.size
            input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 60f)
            input.send(input.background, MotionEvent.ACTION_UP, 280f, 60f)
            assertEquals(pannedX, input.stream.x, 0f)
            assertEquals(downs, input.absolute.down.size)
            assertEquals(ups, input.absolute.up.size)
            assertEquals(touches, input.connection.touches.size)
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
            input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
            if (native) assertEquals(MoonBridge.LI_TOUCH_EVENT_UP, input.connection.touches.last().first)
            else assertEquals(ups + 1, input.absolute.up.size)
        }
    }

    @Test fun twoFingerSwipesKeepTouchAndPointRemoteBeforeTheHold() = withInput { input ->
        for (native in listOf(false, true)) {
            input.selectMode(trackpad = false, native = native)
            input.game.resetPanZoom()
            input.game.setisTouchOverrideEnabled(true)
            input.pinch()
            val beforeX = input.stream.x
            val beforeY = input.stream.y
            val downs = input.absolute.down.size
            val touches = input.connection.touches.size
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f)
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 240f, 80f, 2, secondX = 440f)
            input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
            assertEquals(beforeX, input.stream.x, 0f)
            assertEquals(beforeY, input.stream.y, 0f)
            if (native) {
                val types = input.connection.touches.drop(touches).map { it.first }
                assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL,
                    MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_DOWN), types.take(4))
                assertEquals(3, types.count { it == MoonBridge.LI_TOUCH_EVENT_DOWN })
                assertEquals(2, types.count { it == MoonBridge.LI_TOUCH_EVENT_UP })
                assertTrue(types.contains(MoonBridge.LI_TOUCH_EVENT_MOVE))
                assertEquals(1, types.count { it == MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL })
            } else assertEquals(downs + 1, input.absolute.down.size)
        }
    }

    @Test fun videoSurfaceDragsPanPointInParentPixelsButKeepTouchRemote() = withInput { input ->
        for (native in listOf(false, true)) {
            input.selectMode(trackpad = false, native = native)
            input.game.resetPanZoom()
            input.game.setisTouchOverrideEnabled(true)
            input.connection.touches.clear()
            val downs = input.absolute.down.size
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
            input.send(input.stream, MotionEvent.ACTION_MOVE, 140f, 30f)
            input.send(input.stream, MotionEvent.ACTION_UP, 140f, 30f)
            assertEquals(1f, input.stream.scaleX, 0f)
            if (native) assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_MOVE,
                MoonBridge.LI_TOUCH_EVENT_UP), input.connection.touches.map { it.first })
            else assertEquals(downs, input.absolute.down.size)
            input.pinch()
            input.connection.touches.clear()
            val zoomedDowns = input.absolute.down.size
            val beforeX = input.stream.x
            val beforeY = input.stream.y
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
            val scale = input.stream.scaleX
            input.send(input.stream, MotionEvent.ACTION_MOVE, 90f, 45f)
            // Coordinates on a transformed child change as it moves; UP is still ignored for a pan.
            input.send(input.stream, MotionEvent.ACTION_UP, 90f, 45f)
            assertEquals(beforeX - if (native) 0f else 10f * scale, input.stream.x, 0.01f)
            assertEquals(beforeY - if (native) 0f else 5f * scale, input.stream.y, 0.01f)
            if (native) assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_MOVE,
                MoonBridge.LI_TOUCH_EVENT_UP), input.connection.touches.map { it.first })
            else assertEquals(zoomedDowns, input.absolute.down.size)
        }
    }

    @Test fun switchingFromTouchToPointerIgnoresTheHeldFinger() = withInput { input ->
        input.selectMode(trackpad = false, native = true)
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f)
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        input.selectMode(trackpad = true)
        val touches = input.connection.touches.size
        val downs = input.relative.down.size
        val ups = input.relative.up.size
        input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 60f)
        input.send(input.background, MotionEvent.ACTION_UP, 280f, 60f)
        assertEquals(downs, input.relative.down.size)
        assertEquals(ups, input.relative.up.size)
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f)
        input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
        assertEquals(downs + 1, input.relative.down.size)
        assertEquals(ups + 1, input.relative.up.size)
        assertEquals(beforeX, input.stream.x, 0f)
        assertEquals(beforeY, input.stream.y, 0f)
        assertEquals(touches, input.connection.touches.size)
    }

    @Test fun scrollingCannotBecomePanningAfterPausingPastTheHoldTimeout() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        val cancels = input.relative.cancellations
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 60f, 2, secondX = 480f,
            delay = ViewConfiguration.getLongPressTimeout().toLong() + 100)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 280f, 60f, 2, secondX = 480f)
        input.send(input.background, MotionEvent.ACTION_UP, 280f, 60f)
        assertEquals(beforeX, input.stream.x, 0f)
        assertEquals(beforeY, input.stream.y, 0f)
        assertEquals(cancels, input.relative.cancellations)
        assertTrue(input.relative.moves.isNotEmpty())
    }

    @Test fun shortBackAndForthScrollCannotBecomePanningAfterAHold() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        // Small reversals can accumulate enough travel to start scrolling without
        // ever leaving the long-press slop around the original contact positions.
        repeat(60) { step ->
            val dx = if (step % 2 == 0) 1f else 0f
            input.send(input.background, MotionEvent.ACTION_MOVE, 200f + dx, 100f, 2, secondX = 400f + dx, delay = 5)
        }
        assertTrue(input.connection.horizontal.any { it != 0 })
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f,
            delay = ViewConfiguration.getLongPressTimeout().toLong() + 100)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 240f, 80f, 2, secondX = 440f)
        input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
        assertEquals(beforeX, input.stream.x, 0f)
        assertEquals(beforeY, input.stream.y, 0f)
    }

    @Test fun batchedScrollBeforeTheHoldDeadlineCannotBecomePanning() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        val cancels = input.relative.cancellations
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 260f, 100f, 2, secondX = 460f,
            batchShiftX = -60f, batchDelay = ViewConfiguration.getLongPressTimeout().toLong() + 100)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 240f, 80f, 2, secondX = 440f)
        input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
        assertEquals(beforeX, input.stream.x, 0f)
        assertEquals(beforeY, input.stream.y, 0f)
        assertEquals(cancels, input.relative.cancellations)
        assertTrue(input.relative.moves.contains(260 to 100))
        assertTrue(input.relative.moves.contains(200 to 100))
    }

    @Test fun resettingDuringRemoteTouchIgnoresTheTailAndKeepsPanZoomEnabled() = withInput { input ->
        input.selectMode(trackpad = false, native = true)
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f)
        input.game.resetPanZoom()
        val touches = input.connection.touches.size
        val resetX = input.stream.x
        val resetY = input.stream.y
        input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 60f)
        input.send(input.background, MotionEvent.ACTION_UP, 280f, 60f)
        assertEquals(resetX, input.stream.x, 0f)
        assertEquals(resetY, input.stream.y, 0f)
        assertEquals(1f, input.stream.scaleX, 0f)
        assertTrue(input.game.getisTouchOverrideEnabled())
        assertEquals(touches, input.connection.touches.size)
        input.pinch()
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f)
        input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
        assertEquals(beforeX, input.stream.x, 0f)
        assertEquals(beforeY, input.stream.y, 0f)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_UP, input.connection.touches.last().first)
    }

    @Test fun zoomedPointerSendsBothScrollAxesWithoutMovingTheViewportOrClicking() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.stream.layout(0, 0, 1280, 720)
        input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        for ((dx, dy) in listOf(100f to 0f, 0f to 100f, -100f to -100f)) {
            input.connection.vertical.clear()
            input.connection.horizontal.clear()
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f, delay = 800)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 200f + dx, 100f + dy, 2, secondX = 400f + dx)
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 200f + dx, 100f + dy, 2, secondX = 400f + dx)
            input.send(input.background, MotionEvent.ACTION_UP, 200f + dx, 100f + dy)
            assertEquals((-dx * 10).toInt(), input.connection.horizontal.sum())
            assertEquals((dy * 10).toInt(), input.connection.vertical.sum())
            assertEquals(beforeX, input.stream.x, 0f)
            assertEquals(beforeY, input.stream.y, 0f)
        }
        assertTrue(input.connection.buttons.isEmpty())
    }

    @Test fun zoomedPointerTapStillSendsExactlyOneRightClick() = withInput { input ->
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f, delay = 800)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_UP, 200f, 100f)
        assertEquals(listOf(true to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_RIGHT,
            false to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_RIGHT), input.connection.buttons)
    }

    @Test fun pointTwoFingerTapSendsExactlyOneRightClickAtFitAndZoomWithEitherSwitchState() =
        verifyTwoFingerRightClick(native = false)

    @Test fun touchTwoFingerTapSendsExactlyOneRightClickAtFitAndZoomWithEitherSwitchState() =
        verifyTwoFingerRightClick(native = true)

    @Test fun twoFingerTapRespectsMoveOnlyInEveryMode() = withInputOnTestThread { input ->
        for ((trackpad, native) in listOf(true to false, false to false, false to true)) {
            for (enabled in listOf(false, true)) {
                rule.scenario.onActivity {
                    input.selectMode(trackpad, native)
                    input.game.setisTouchOverrideEnabled(enabled)
                    if (!input.game.isMouseMoveOnlyEnabled) input.game.toggleMouseMoveOnly()
                    input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
                    input.connection.buttons.clear()
                    input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f, delay = 800)
                    input.send(input.stream, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 100f, 50f, 2, secondX = 200f)
                    input.send(input.stream, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 100f, 50f, 2, secondX = 200f)
                    input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
                }
                SystemClock.sleep(150)
                rule.scenario.onActivity { assertTrue(input.connection.buttons.isEmpty()) }
            }
        }
    }

    private fun verifyTwoFingerRightClick(native: Boolean) = withInputOnTestThread { input ->
        for (enabled in listOf(false, true)) {
            for (zoomed in listOf(false, true)) {
                for (firstLift in listOf(0, 1)) {
                    rule.scenario.onActivity {
                        input.selectMode(trackpad = false, native = native)
                        input.game.resetPanZoom()
                        input.game.setisTouchOverrideEnabled(true)
                        if (zoomed) input.pinch()
                        input.game.setisTouchOverrideEnabled(enabled)
                        input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
                        input.connection.buttons.clear()
                        input.connection.touches.clear()
                        val beforeX = input.stream.x
                        val beforeY = input.stream.y
                        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f, delay = 800)
                        input.send(input.stream, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 100f, 50f, 2, secondX = 200f)
                        input.send(input.stream, MotionEvent.ACTION_POINTER_UP or (firstLift shl 8), 100f, 50f, 2, secondX = 200f)
                        input.send(input.stream, MotionEvent.ACTION_UP, if (firstLift == 0) 200f else 100f, 50f)
                        assertEquals(beforeX, input.stream.x, 0f)
                        assertEquals(beforeY, input.stream.y, 0f)
                        assertEquals(listOf(true to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_RIGHT,
                            false to com.limelight.nvstream.input.MouseButtonPacket.BUTTON_RIGHT), input.connection.buttons)
                        if (native) assertEquals(if (enabled) listOf(MoonBridge.LI_TOUCH_EVENT_DOWN,
                            MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL) else listOf(MoonBridge.LI_TOUCH_EVENT_DOWN,
                            MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL),
                            input.connection.touches.map { it.first })
                        assertEquals(100 to 50, input.connection.mousePositions.last())
                    }
                    SystemClock.sleep(150)
                    rule.scenario.onActivity {
                        assertEquals("No delayed left-click may follow a two-finger right-click", 2, input.connection.buttons.size)
                    }
                }
            }
        }
    }

    @Test fun stationaryHoldClaimsBeforeTheNextMoveWhenTheMainLoopCanRun() = withInputOnTestThread { input ->
        var cancellations = 0
        var beforeX = 0f
        var beforeY = 0f
        rule.scenario.onActivity {
            input.game.setisTouchOverrideEnabled(true)
            input.pinch()
            cancellations = input.relative.cancellations
            beforeX = input.stream.x
            beforeY = input.stream.y
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        }
        // Sleep on the instrumentation thread so the real main-loop timer can run.
        val held = ViewConfiguration.getLongPressTimeout().toLong() + 100
        SystemClock.sleep(held)
        rule.scenario.onActivity {
            assertEquals(cancellations + 1, input.relative.cancellations)
            input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f, delay = held)
            assertEquals(beforeX + 40f, input.stream.x, 0.01f)
            assertEquals(beforeY - 20f, input.stream.y, 0.01f)
            assertTrue(input.relative.moves.isEmpty())
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 240f, 80f, 2, secondX = 440f)
            input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
        }
    }

    @Test fun switchingModesWhileTwoFingersAreHeldIgnoresTheirRelease() = withInputOnTestThread { input ->
        var cancellations = 0
        rule.scenario.onActivity {
            input.game.setisTouchOverrideEnabled(true)
            input.pinch()
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            input.selectMode(trackpad = false)
            cancellations = input.relative.cancellations
        }
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        rule.scenario.onActivity {
            assertEquals(cancellations, input.relative.cancellations)
            val ups = input.absolute.up.size
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            input.send(input.background, MotionEvent.ACTION_UP, 200f, 100f)
            assertEquals(ups, input.absolute.up.size)
            input.game.setisTouchOverrideEnabled(false)
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
            input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
            assertEquals(ups + 1, input.absolute.up.size)
        }
    }

    @Test fun pointHoldDragsHostAtFitAndZoomWithEitherSwitchStateAndEventView() = withInputOnTestThread { input ->
        for (enabled in listOf(false, true)) {
            for (zoomed in listOf(false, true)) {
                for (onVideo in listOf(false, true)) {
                    var beforeX = 0f
                    var beforeY = 0f
                    var scale = 1f
                    val view = if (onVideo) input.stream else input.background
                    fun x(value: Float) = if (onVideo) value else beforeX + value * scale
                    fun y(value: Float) = if (onVideo) value else beforeY + value * scale
                    fun assertPosition(x: Int, y: Int) {
                        val actual = input.connection.mousePositions.last()
                        // Inverting a non-integer zoom can lose one pixel when
                        // the host's integer coordinates truncate the result.
                        val tolerance = if (zoomed && !onVideo) 1f else 0f
                        val state = "enabled=$enabled, zoomed=$zoomed, onVideo=$onVideo"
                        assertEquals("$state x", x.toFloat(), actual.first.toFloat(), tolerance)
                        assertEquals("$state y", y.toFloat(), actual.second.toFloat(), tolerance)
                    }
                    rule.scenario.onActivity {
                        input.selectMode(trackpad = false)
                        input.game.resetPanZoom()
                        input.game.setisTouchOverrideEnabled(true)
                        if (zoomed) input.pinch()
                        input.game.setisTouchOverrideEnabled(enabled)
                        input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
                        input.connection.buttons.clear()
                        input.connection.mousePositions.clear()
                        beforeX = input.stream.x
                        beforeY = input.stream.y
                        scale = input.stream.scaleX
                        input.send(view, MotionEvent.ACTION_DOWN, x(100f), y(50f), delay = 800)
                        if (enabled) assertTrue(input.connection.buttons.isEmpty())
                    }
                    // Let the real hold timer run, and outlast the former right-click timer.
                    val held = maxOf(750L, ViewConfiguration.getLongPressTimeout().toLong() + 150)
                    SystemClock.sleep(held)
                    rule.scenario.onActivity {
                        assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
                        assertPosition(100, 50)
                        input.send(view, MotionEvent.ACTION_MOVE, x(140f), y(70f), delay = held)
                        assertPosition(140, 70)
                        // A drag that started inside still releases when the finger leaves the video.
                        input.send(view, MotionEvent.ACTION_MOVE, x(500f), y(300f))
                        assertEquals(400 to 200, input.connection.mousePositions.last())
                        input.send(view, MotionEvent.ACTION_UP, x(500f), y(300f))
                        assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT,
                            false to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
                        assertEquals(beforeX, input.stream.x, 0f)
                        assertEquals(beforeY, input.stream.y, 0f)
                        assertEquals(scale, input.stream.scaleX, 0f)
                    }
                }
            }
        }
    }

    @Test fun pointPanStartedBeforeTheHoldKeepsPanningAfterPausing() = withInputOnTestThread { input ->
        var beforeX = 0f
        rule.scenario.onActivity {
            input.selectMode(trackpad = false)
            input.game.setisTouchOverrideEnabled(true)
            input.pinch()
            input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
            beforeX = input.stream.x
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f, delay = 800)
            input.send(input.background, MotionEvent.ACTION_MOVE, 160f, 100f)
            assertEquals(beforeX - 40f, input.stream.x, 0.01f)
        }
        SystemClock.sleep(750)
        rule.scenario.onActivity {
            assertTrue(input.connection.buttons.isEmpty())
            input.send(input.background, MotionEvent.ACTION_MOVE, 120f, 100f, delay = 750)
            input.send(input.background, MotionEvent.ACTION_UP, 120f, 100f)
            assertEquals(beforeX - 80f, input.stream.x, 0.01f)
            assertTrue(input.connection.buttons.isEmpty())
            assertTrue(input.connection.mousePositions.isEmpty())
        }
    }

    @Test fun pointHoldWithALateFirstMoveDragsButEarlierBatchedMovementPans() = withInput { input ->
        for (movedEarly in listOf(false, true)) {
            input.selectMode(trackpad = false)
            input.game.resetPanZoom()
            input.game.setisTouchOverrideEnabled(true)
            input.pinch()
            input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
            input.connection.buttons.clear()
            input.connection.mousePositions.clear()
            val beforeX = input.stream.x
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 160f, 100f,
                delay = if (movedEarly) 20 else ViewConfiguration.getLongPressTimeout().toLong() + 50,
                batchShiftX = if (movedEarly) -40f else null,
                batchDelay = ViewConfiguration.getLongPressTimeout().toLong() + 100)
            input.send(input.background, MotionEvent.ACTION_UP, if (movedEarly) 120f else 160f, 100f)
            if (movedEarly) {
                assertEquals(beforeX - 80f, input.stream.x, 0.01f)
                assertTrue(input.connection.buttons.isEmpty())
                assertTrue(input.connection.mousePositions.isEmpty())
            } else {
                assertEquals(beforeX, input.stream.x, 0f)
                assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT,
                    false to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
                assertTrue(input.connection.mousePositions.size >= 2)
            }
        }
    }

    @Test fun pointPendingAndActiveHoldsAreCancelledWithoutLateClicksOrStuckButtons() = withInputOnTestThread { input ->
        for (active in listOf(false, true)) {
            for (change in listOf("disable", "reset", "mode", "cancel", "cancelled")) {
                if (change == "cancelled" && android.os.Build.VERSION.SDK_INT < 33) continue
                rule.scenario.onActivity {
                    input.selectMode(trackpad = false)
                    input.game.resetPanZoom()
                    input.game.setisTouchOverrideEnabled(true)
                    input.pinch()
                    input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
                    input.connection.buttons.clear()
                    input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
                    if (active) {
                        input.send(input.stream, MotionEvent.ACTION_MOVE, 100f, 50f,
                            delay = ViewConfiguration.getLongPressTimeout().toLong() + 50)
                        assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
                    }
                    when (change) {
                        "disable" -> input.game.setisTouchOverrideEnabled(false)
                        "reset" -> input.game.resetPanZoom()
                        "mode" -> input.selectMode(trackpad = true)
                        "cancel" -> input.send(input.stream, MotionEvent.ACTION_CANCEL, 100f, 50f)
                        "cancelled" -> input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f,
                            flags = MotionEvent.FLAG_CANCELED)
                    }
                    if (active) assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT,
                        false to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
                    else assertTrue(input.connection.buttons.isEmpty())
                    val beforeX = input.stream.x
                    val beforeY = input.stream.y
                    val buttons = input.connection.buttons.toList()
                    input.send(input.stream, MotionEvent.ACTION_MOVE, 140f, 70f)
                    input.send(input.stream, MotionEvent.ACTION_UP, 140f, 70f)
                    assertEquals(beforeX, input.stream.x, 0f)
                    assertEquals(beforeY, input.stream.y, 0f)
                    assertEquals(buttons, input.connection.buttons)
                }
                SystemClock.sleep(maxOf(750L, ViewConfiguration.getLongPressTimeout().toLong() + 150))
                rule.scenario.onActivity {
                    assertEquals(if (active) listOf(true to MouseButtonPacket.BUTTON_LEFT,
                        false to MouseButtonPacket.BUTTON_LEFT) else emptyList<Pair<Boolean, Byte>>(), input.connection.buttons)
                }
            }
        }
    }

    @Test fun pointHoldOnBlackBorderNeverStartsHostDragging() = withInputOnTestThread { input ->
        rule.scenario.onActivity {
            input.selectMode(trackpad = false)
            input.game.setisTouchOverrideEnabled(true)
            input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
            input.send(input.background, MotionEvent.ACTION_DOWN, 50f, 25f)
        }
        SystemClock.sleep(maxOf(750L, ViewConfiguration.getLongPressTimeout().toLong() + 150))
        rule.scenario.onActivity {
            input.send(input.background, MotionEvent.ACTION_MOVE, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_UP, 200f, 100f)
            assertTrue(input.connection.buttons.isEmpty())
            assertTrue(input.connection.mousePositions.isEmpty())
        }
    }

    @Test fun pointHeldDragReleasesBeforePinchingAndNeverTurnsIntoARightClick() = withInput { input ->
        input.selectMode(trackpad = false)
        input.game.setisTouchOverrideEnabled(true)
        input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
        input.send(input.stream, MotionEvent.ACTION_MOVE, 100f, 50f,
            delay = ViewConfiguration.getLongPressTimeout().toLong() + 50)
        assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
        input.send(input.stream, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 100f, 50f, 2, secondX = 200f)
        assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT,
            false to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
        for (span in listOf(600f, 1000f, 1600f)) {
            input.send(input.background, MotionEvent.ACTION_MOVE, 300f - span / 2, 100f, 2, secondX = 300f + span / 2)
        }
        assertTrue(input.stream.scaleX > 1f)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), -500f, 100f, 2, secondX = 1100f)
        val positions = input.connection.mousePositions.size
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 100f)
        input.send(input.background, MotionEvent.ACTION_UP, 240f, 100f)
        assertEquals(positions, input.connection.mousePositions.size)
        assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT,
            false to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
    }

    @Test fun pointHeldDragTargetsItsOwnPressEvenNearAPreviousTap() = withInputOnTestThread { input ->
        rule.scenario.onActivity {
            input.selectMode(trackpad = false)
            input.game.setisTouchOverrideEnabled(true)
            input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
            input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
        }
        SystemClock.sleep(150)
        rule.scenario.onActivity {
            input.connection.buttons.clear()
            input.connection.mousePositions.clear()
            input.send(input.stream, MotionEvent.ACTION_DOWN, 120f, 60f)
            input.send(input.stream, MotionEvent.ACTION_MOVE, 120f, 60f,
                delay = ViewConfiguration.getLongPressTimeout().toLong() + 50)
            assertEquals(listOf(120 to 60, 120 to 60), input.connection.mousePositions)
            input.send(input.stream, MotionEvent.ACTION_UP, 120f, 60f)
            assertEquals(listOf(true to MouseButtonPacket.BUTTON_LEFT,
                false to MouseButtonPacket.BUTTON_LEFT), input.connection.buttons)
        }
    }

    @Test fun pointTwoFingerScrollSendsBothAxesWithoutPanningOrClicking() = withInput { input ->
        input.selectMode(trackpad = false)
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
        val beforeX = input.stream.x
        val beforeY = input.stream.y
        for ((dx, dy) in listOf(100f to 0f, 0f to 100f, -100f to -100f)) {
            input.connection.horizontal.clear()
            input.connection.vertical.clear()
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f, delay = 800)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 200f + dx, 100f + dy, 2, secondX = 400f + dx)
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 200f + dx, 100f + dy, 2, secondX = 400f + dx)
            input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f)
            input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
            assertEquals(-dx * 3 / input.stream.scaleX, input.connection.horizontal.sum().toFloat(), 3f)
            assertEquals(dy * 3 / input.stream.scaleY, input.connection.vertical.sum().toFloat(), 3f)
            assertEquals(beforeX, input.stream.x, 0f)
            assertEquals(beforeY, input.stream.y, 0f)
        }
        assertTrue(input.connection.buttons.isEmpty())
        assertTrue(input.connection.mousePositions.isEmpty())
    }

    @Test fun horizontalSwipesFollowContentInBothModesWithPanZoomOnOrOff() = withInput { input ->
        for (trackpad in listOf(false, true)) {
            for (enabled in listOf(false, true)) {
                input.selectMode(trackpad)
                input.game.setisTouchOverrideEnabled(enabled)
                input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
                val beforeX = input.stream.x
                val beforeY = input.stream.y
                for (dx in listOf(-100f, 100f)) {
                    input.connection.horizontal.clear()
                    input.connection.vertical.clear()
                    input.connection.buttons.clear()
                    input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f, delay = 800)
                    input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),
                        200f, 100f, 2, secondX = 400f)
                    input.send(input.background, MotionEvent.ACTION_MOVE,
                        200f + dx, 100f, 2, secondX = 400f + dx)
                    input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8),
                        200f + dx, 100f, 2, secondX = 400f + dx)
                    input.send(input.background, MotionEvent.ACTION_UP, 200f + dx, 100f)
                    // Positive host horizontal wheel values scroll the viewport right.
                    // A left swipe must move the content left, exposing the right side.
                    assertTrue("trackpad=$trackpad, panZoom=$enabled, dx=$dx",
                        input.connection.horizontal.sum() * dx < 0)
                    assertEquals(0, input.connection.vertical.sum())
                    assertTrue(input.connection.buttons.isEmpty())
                    assertEquals(beforeX, input.stream.x, 0f)
                    assertEquals(beforeY, input.stream.y, 0f)
                }
            }
        }
    }

    @Test fun earlyNativeSwipeRestoresTheOriginalZoneAndCannotRightClick() = withInput { input ->
        val direction = NativeTouchContext.ENHANCED_TOUCH_ON_RIGHT
        val divider = NativeTouchContext.ENHANCED_TOUCH_ZONE_DIVIDER
        val velocity = NativeTouchContext.POINTER_VELOCITY_FACTOR
        try {
            NativeTouchContext.ENHANCED_TOUCH_ON_RIGHT = -1
            NativeTouchContext.ENHANCED_TOUCH_ZONE_DIVIDER = 250f / android.content.res.Resources.getSystem().displayMetrics.widthPixels
            NativeTouchContext.POINTER_VELOCITY_FACTOR = 0.5f
            input.selectMode(trackpad = false, native = true)
            input.game.setisTouchOverrideEnabled(true)
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
            input.send(input.stream, MotionEvent.ACTION_MOVE, 300f, 50f)
            input.send(input.stream, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 300f, 50f, 2, secondX = 350f)
            assertEquals(MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, input.connection.touches.last().first)
            NativeTouchContext.ENHANCED_TOUCH_ZONE_DIVIDER = 0.9f
            NativeTouchContext.POINTER_VELOCITY_FACTOR = 4f
            input.send(input.stream, MotionEvent.ACTION_MOVE, 340f, 50f, 2, secondX = 390f)
            val primary = input.game.touchInputHandler.nativeTouchPointerMap.getValue(0)
            assertEquals(100f, primary.getInitialX(), 0f)
            assertEquals(220f, primary.getSelectedX(), 0f)
            assertEquals(0.975f, input.connection.touches.last().second, 0.001f)
            input.send(input.stream, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 340f, 50f, 2, secondX = 390f)
            input.send(input.stream, MotionEvent.ACTION_UP, 340f, 50f)
            assertTrue(input.connection.buttons.isEmpty())
            assertTrue(input.game.touchInputHandler.nativeTouchPointerMap.isEmpty())
        } finally {
            NativeTouchContext.ENHANCED_TOUCH_ON_RIGHT = direction
            NativeTouchContext.ENHANCED_TOUCH_ZONE_DIVIDER = divider
            NativeTouchContext.POINTER_VELOCITY_FACTOR = velocity
        }
    }

    @Test fun touchHoldNeverLeavesNativeContactsWaitingOnTheHost() = withInputOnTestThread { input ->
        rule.scenario.onActivity {
            input.selectMode(trackpad = false, native = true)
            input.game.setisTouchOverrideEnabled(true)
            input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
            input.send(input.stream, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 100f, 50f, 2, secondX = 200f)
            assertEquals("Cancel the host's first contact as soon as a two-finger hold can start",
                listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL),
                input.connection.touches.map { it.first })
        }
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
        rule.scenario.onActivity {
            assertEquals(2, input.connection.touches.size)
            input.send(input.stream, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 100f, 50f, 2,
                secondX = 200f, delay = 800)
            input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
            assertEquals(2, input.connection.touches.size)
            assertTrue(input.connection.buttons.isEmpty())
        }
    }

    @Test fun touchHoldTimerCancelsRemoteContactsBeforeDraggingAndNeverRightClicks() = withInputOnTestThread { input ->
        var beforeX = 0f
        var beforeY = 0f
        rule.scenario.onActivity {
            input.selectMode(trackpad = false, native = true)
            input.game.setisTouchOverrideEnabled(true)
            input.pinch()
            input.connection.touches.clear()
            beforeX = input.stream.x
            beforeY = input.stream.y
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        }
        val held = ViewConfiguration.getLongPressTimeout().toLong() + 100
        SystemClock.sleep(held)
        rule.scenario.onActivity {
            assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL),
                input.connection.touches.map { it.first })
            input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f, delay = held)
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 240f, 80f, 2, secondX = 440f)
            input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 60f)
            input.send(input.background, MotionEvent.ACTION_UP, 280f, 60f)
            assertEquals(beforeX + 40f, input.stream.x, 0.01f)
            assertEquals(beforeY - 20f, input.stream.y, 0.01f)
            assertEquals(2, input.connection.touches.size)
            assertTrue(input.connection.buttons.isEmpty())
        }
    }

    @Test fun touchMovementBeforeHoldingStaysRemoteIncludingHistoricalAndCumulativeMovement() = withInput { input ->
        for (movement in listOf("swipe", "history", "cumulative")) {
            input.selectMode(trackpad = false, native = true)
            input.game.resetPanZoom()
            input.game.setisTouchOverrideEnabled(true)
            input.pinch()
            input.connection.touches.clear()
            val beforeX = input.stream.x
            val beforeY = input.stream.y
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            when (movement) {
                "swipe" -> input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f)
                "history" -> input.send(input.background, MotionEvent.ACTION_MOVE, 260f, 100f, 2, secondX = 460f,
                    batchShiftX = -60f, batchDelay = ViewConfiguration.getLongPressTimeout().toLong() + 100)
                else -> repeat(60) { step ->
                    val dx = if (step % 2 == 0) 1f else 0f
                    input.send(input.background, MotionEvent.ACTION_MOVE, 200f + dx, 100f, 2, secondX = 400f + dx, delay = 5)
                }
            }
            input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 60f, 2, secondX = 480f,
                delay = ViewConfiguration.getLongPressTimeout().toLong() + 100)
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 280f, 60f, 2, secondX = 480f)
            input.send(input.background, MotionEvent.ACTION_UP, 280f, 60f)
            assertEquals(movement, beforeX, input.stream.x, 0f)
            assertEquals(movement, beforeY, input.stream.y, 0f)
            val types = input.connection.touches.map { it.first }
            assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL,
                MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_DOWN), types.take(4))
            assertEquals(1, types.count { it == MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL })
            assertEquals(2, types.count { it == MoonBridge.LI_TOUCH_EVENT_UP })
            assertTrue(input.connection.buttons.isEmpty())
        }
    }

    @Test fun touchHoldIsCancelledByDisableResetAndModeSwitch() = withInputOnTestThread { input ->
        for (change in listOf("disable", "reset", "mode")) {
            var touches = 0
            rule.scenario.onActivity {
                input.selectMode(trackpad = false, native = true)
                input.game.resetPanZoom()
                input.game.setisTouchOverrideEnabled(true)
                input.pinch()
                input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
                input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
                when (change) {
                    "disable" -> input.game.setisTouchOverrideEnabled(false)
                    "reset" -> input.game.resetPanZoom()
                    else -> input.selectMode(trackpad = true)
                }
                touches = input.connection.touches.size
            }
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100)
            rule.scenario.onActivity {
                val beforeX = input.stream.x
                val beforeY = input.stream.y
                input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f, delay = 800)
                input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 240f, 80f, 2, secondX = 440f)
                input.send(input.background, MotionEvent.ACTION_UP, 240f, 80f)
                assertEquals(beforeX, input.stream.x, 0f)
                assertEquals(beforeY, input.stream.y, 0f)
                assertEquals(touches, input.connection.touches.size)
                assertTrue(input.connection.buttons.isEmpty())
            }
        }
    }

    @Test fun movingEitherFingerOrCancellingNeverBecomesARightClick() = withInput { input ->
        for ((trackpad, native) in listOf(true to false, false to false, false to true)) {
            for (gesture in listOf("second", "history", "cancelled", "cancel", "third")) {
                input.selectMode(trackpad, native)
                input.game.setisTouchOverrideEnabled(false)
                input.game.touchInputHandler.initTouchContexts(input.connection, input.stream, input.game.prefConfig)
                input.connection.buttons.clear()
                input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f, delay = 800)
                input.send(input.stream, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 100f, 50f, 2, secondX = 200f)
                when (gesture) {
                    "second" -> input.send(input.stream, MotionEvent.ACTION_MOVE, 100f, 50f, 2, secondX = 300f)
                    "history" -> input.send(input.stream, MotionEvent.ACTION_MOVE, 200f, 50f, 2, secondX = 300f, batchShiftX = -100f)
                    "cancel" -> input.send(input.stream, MotionEvent.ACTION_CANCEL, 100f, 50f, 2, secondX = 200f)
                    "third" -> {
                        input.send(input.stream, MotionEvent.ACTION_POINTER_DOWN or (2 shl 8), 100f, 50f, 3)
                        // Extra contacts still update the remaining mouse contexts' pointer counts.
                        input.send(input.stream, MotionEvent.ACTION_POINTER_UP or (2 shl 8), 100f, 50f, 3)
                    }
                }
                input.send(input.stream, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 100f, 50f, 2, secondX = 200f,
                    flags = if (gesture == "cancelled") MotionEvent.FLAG_CANCELED else 0)
                input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
                assertFalse("$trackpad/$native/$gesture must not right-click", input.connection.buttons.any {
                    it.second == com.limelight.nvstream.input.MouseButtonPacket.BUTTON_RIGHT })
            }
        }
    }

    @Test fun touchTwoFingerPanCanTransitionToPinchWithoutSendingHostMoves() = withInput { input ->
        input.selectMode(trackpad = false, native = true)
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        input.connection.touches.clear()
        val beforeX = input.stream.x
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f, 2, secondX = 440f,
            delay = ViewConfiguration.getLongPressTimeout().toLong() + 50)
        assertEquals(beforeX + 40f, input.stream.x, 0.01f)
        val scale = input.stream.scaleX
        input.send(input.background, MotionEvent.ACTION_MOVE, 140f, 80f, 2, secondX = 540f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 40f, 80f, 2, secondX = 640f)
        // Cross the device's minimum scaling span, then provide a scale update.
        input.send(input.background, MotionEvent.ACTION_MOVE, -160f, 80f, 2, secondX = 840f)
        assertTrue(input.stream.scaleX > scale)
        input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), -160f, 80f, 2, secondX = 840f)
        input.send(input.background, MotionEvent.ACTION_MOVE, -120f, 100f)
        input.send(input.background, MotionEvent.ACTION_UP, -120f, 100f)
        assertEquals(listOf(MoonBridge.LI_TOUCH_EVENT_DOWN, MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL),
            input.connection.touches.map { it.first })
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
        input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
        assertEquals(MoonBridge.LI_TOUCH_EVENT_UP, input.connection.touches.last().first)
    }

    @Test fun resettingDuringPointPanIgnoresTheTailAndNextTapStillClicks() = withInput { input ->
        input.selectMode(trackpad = false)
        input.game.setisTouchOverrideEnabled(true)
        input.pinch()
        val downs = input.absolute.down.size
        val ups = input.absolute.up.size
        input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
        input.send(input.background, MotionEvent.ACTION_MOVE, 240f, 80f)
        input.game.resetPanZoom()
        val resetX = input.stream.x
        val resetY = input.stream.y
        input.send(input.background, MotionEvent.ACTION_MOVE, 280f, 60f)
        input.send(input.background, MotionEvent.ACTION_UP, 280f, 60f)
        assertEquals(resetX, input.stream.x, 0f)
        assertEquals(resetY, input.stream.y, 0f)
        assertEquals(downs, input.absolute.down.size)
        input.send(input.stream, MotionEvent.ACTION_DOWN, 100f, 50f)
        input.send(input.stream, MotionEvent.ACTION_UP, 100f, 50f)
        assertEquals(downs + 1, input.absolute.down.size)
        assertEquals(ups + 1, input.absolute.up.size)
        assertEquals(100 to 50, input.absolute.down.last())
        assertEquals(100 to 50, input.absolute.up.last())
    }

    @Test fun pinchingClampsBetweenOneAndTenInEveryMode() = withInput { input ->
        for ((trackpad, native) in listOf(false to true, false to false, true to false)) {
            input.selectMode(trackpad, native)
            input.game.resetPanZoom()
            input.game.setisTouchOverrideEnabled(true)
            input.send(input.background, MotionEvent.ACTION_DOWN, 200f, 100f)
            input.send(input.background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            for (span in listOf(600f, 1600f, 4000f, 8000f)) {
                input.send(input.background, MotionEvent.ACTION_MOVE, 300f - span / 2, 100f, 2, secondX = 300f + span / 2)
            }
            assertEquals(10f, input.stream.scaleX, 0f)
            for (span in listOf(1600f, 800f, 600f, 200f, 10f)) {
                input.send(input.background, MotionEvent.ACTION_MOVE, 300f - span / 2, 100f, 2, secondX = 300f + span / 2)
            }
            assertEquals(1f, input.stream.scaleX, 0f)
            input.send(input.background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), 295f, 100f, 2, secondX = 305f)
            input.send(input.background, MotionEvent.ACTION_UP, 295f, 100f)
        }
    }

    private fun withInput(test: (Input) -> Unit) = withInputOnTestThread { input ->
        rule.scenario.onActivity { test(input) }
    }

    private fun withInputOnTestThread(test: (Input) -> Unit) {
        lateinit var input: Input
        lateinit var cleanup: () -> Unit
        rule.scenario.onActivity { activity ->
            val handlePreferences = activity.getSharedPreferences("pan_zoom_control_position", Context.MODE_PRIVATE)
            val savedHandlePosition = handlePreferences.all
            handlePreferences.edit().clear().apply()
            val inputPreferences = activity.getSharedPreferences(TouchpadInputPreferences.FILE_NAME, Context.MODE_PRIVATE)
            val savedInputValues = inputPreferences.all
            inputPreferences.edit().remove(TouchpadInputPreferences.SENSITIVITY).apply()
            val game = Game()
            ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
                .apply { isAccessible = true }.invoke(game, activity)
            game.prefConfig = PreferenceConfiguration().apply {
                enablePip = false
                screenDs5Touchpad = false
                touchscreenTrackpad = true
                enableEnhancedTouch = false
            }
            game.cursorVisible = false
            val root = FrameLayout(activity)
            val background = View(activity)
            val stream = StreamView(activity)
            val cursor = View(activity)
            root.addView(background)
            root.addView(stream)
            root.addView(cursor)
            root.layout(0, 0, 800, 400)
            background.layout(0, 0, 800, 400)
            stream.layout(100, 50, 500, 250)
            cursor.layout(100, 50, 500, 250)
            game.streamView = stream
            game.touchInputHandler = TouchInputHandler(game)
            game.panZoomHandler = PanZoomHandler(activity, game, stream, cursor)
            game.panZoomHandler.handleSurfaceChange()
            val connection = RecordingConnection(activity)
            Game::class.java.getDeclaredField("conn").apply { isAccessible = true }.set(game, connection)
            Game::class.java.getDeclaredField("grabbedInput").apply { isAccessible = true }.setBoolean(game, true)
            val absolute = RecordingTouch()
            val relative = RecordingTouch()
            game.touchInputHandler.absoluteTouchContextMap[0] = absolute
            game.touchInputHandler.relativeTouchContextMap[0] = relative
            game.touchInputHandler.absoluteTouchContextMap[1] = RecordingTouch(1)
            game.touchInputHandler.relativeTouchContextMap[1] = RecordingTouch(1)
            game.cursorServiceManager = CursorServiceManager(stream, null, game.prefConfig,
                game.touchInputHandler.relativeTouchContextMap, object : CursorServiceManager.UiCallback {
                    override fun runOnUi(runnable: Runnable) = runnable.run()
                    override fun isActivityAlive() = false
                    override fun onLocalCursorFallback() = Unit
                })
            game.touchInputHandler.setTouchMode(true)
            input = Input(game, background, stream, absolute, relative, connection)
            cleanup = {
                game.touchInputHandler.cancelTouchGestureForViewportChange()
                game.panZoomHandler.cancelTouchGesture()
                game.cursorServiceManager.destroy()
                handlePreferences.edit().clear().apply {
                    savedHandlePosition.forEach { (key, value) -> if (value is Float) putFloat(key, value) }
                }.apply()
                inputPreferences.edit().apply {
                    TouchpadInputPreferences.PORTABLE_KEYS.forEach { key ->
                        val saved = savedInputValues[key] as? Int
                        if (saved == null) remove(key) else putInt(key, saved)
                    }
                }.apply()
            }
        }
        try {
            test(input)
        } finally {
            rule.scenario.onActivity { cleanup() }
        }
    }

    private class Input(val game: Game, val background: View, val stream: StreamView,
                        val absolute: RecordingTouch, val relative: RecordingTouch,
                        val connection: RecordingConnection) {
        private val start = SystemClock.uptimeMillis()
        private var elapsed = 0L

        fun selectMode(trackpad: Boolean, native: Boolean = false) {
            game.setTouchMode(trackpad)
            game.setEnhancedTouch(native)
        }

        fun pinch() {
            send(background, MotionEvent.ACTION_DOWN, 200f, 100f)
            send(background, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 200f, 100f, 2, secondX = 400f)
            send(background, MotionEvent.ACTION_MOVE, 0f, 100f, 2, secondX = 600f)
            send(background, MotionEvent.ACTION_MOVE, -200f, 100f, 2, secondX = 800f)
            send(background, MotionEvent.ACTION_MOVE, -500f, 100f, 2, secondX = 1100f)
            send(background, MotionEvent.ACTION_POINTER_UP or (1 shl 8), -500f, 100f, 2, secondX = 1100f)
            send(background, MotionEvent.ACTION_UP, -500f, 100f)
            assertTrue(stream.width * stream.scaleX > 800f)
        }

        fun send(view: View, action: Int, x: Float, y: Float, count: Int = 1,
                 delay: Long = 20, secondX: Float = x + 100f, detectorOnly: Boolean = false,
                 batchShiftX: Float? = null, batchDelay: Long = 20, flags: Int = 0,
                 expectedHandled: Boolean = true) {
            val properties = Array(count) { i -> MotionEvent.PointerProperties().apply {
                id = i; toolType = MotionEvent.TOOL_TYPE_FINGER
            } }
            val coordinates = Array(count) { i -> MotionEvent.PointerCoords().apply {
                this.x = if (i == 0) x else secondX; this.y = y; pressure = 1f; size = 1f
            } }
            elapsed += delay
            val event = MotionEvent.obtain(start, start + elapsed, action, count, properties, coordinates,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
            try {
                if (batchShiftX != null) {
                    coordinates.forEach { it.x += batchShiftX }
                    elapsed += batchDelay
                    event.addBatch(start + elapsed, coordinates, 0)
                }
                if (detectorOnly) game.panZoomHandler.handleTouchEvent(view, event)
                else assertEquals("Handling action $action with $count contacts", expectedHandled,
                    game.touchInputHandler.handleMotionEvent(view, event))
            } finally {
                event.recycle()
            }
        }
    }

    private class RecordingConnection(activity: android.app.Activity) : NvConnection(activity,
        ComputerDetails.AddressTuple("127.0.0.1", 1), 1, "test", "test", StreamConfiguration.Builder().build(),
        PlatformBinding.getCryptoProvider(activity), null, activity.windowManager.defaultDisplay, null, false, false, false,
        resumeIfRunning = false) {
        val touches = mutableListOf<Triple<Byte, Float, Float>>()
        val mousePositions = mutableListOf<Pair<Int, Int>>()
        val horizontal = mutableListOf<Int>()
        val vertical = mutableListOf<Int>()
        val buttons = mutableListOf<Pair<Boolean, Byte>>()
        override fun sendMouseHighResScroll(scrollAmount: Short) { vertical.add(scrollAmount.toInt()) }
        override fun sendMouseHighResHScroll(scrollAmount: Short) { horizontal.add(scrollAmount.toInt()) }
        override fun sendMouseButtonDown(mouseButton: Byte) { buttons.add(true to mouseButton) }
        override fun sendMouseButtonUp(mouseButton: Byte) { buttons.add(false to mouseButton) }
        override fun sendMousePosition(x: Short, y: Short, referenceWidth: Short, referenceHeight: Short) {
            mousePositions.add(x.toInt() to y.toInt())
        }
        override fun sendTouchEvent(eventType: Byte, pointerId: Int, x: Float, y: Float,
            pressureOrDistance: Float, contactAreaMajor: Float, contactAreaMinor: Float, rotation: Short): Int {
            touches.add(Triple(eventType, x, y))
            return 0
        }
    }

    private class RecordingTouch(private val actionIndex: Int = 0) : TouchContext {
        val down = mutableListOf<Pair<Int, Int>>()
        val up = mutableListOf<Pair<Int, Int>>()
        val moves = mutableListOf<Pair<Int, Int>>()
        var cancellations = 0
        override fun getActionIndex() = actionIndex
        override fun setPointerCount(pointerCount: Int) {}
        override fun touchDownEvent(eventX: Int, eventY: Int, eventTime: Long, isNewFinger: Boolean): Boolean {
            down.add(eventX to eventY)
            return true
        }
        override fun touchMoveEvent(eventX: Int, eventY: Int, eventTime: Long): Boolean {
            moves.add(eventX to eventY)
            return true
        }
        override fun touchUpEvent(eventX: Int, eventY: Int, eventTime: Long) { up.add(eventX to eventY) }
        override fun cancelTouch() { cancellations++ }
        override fun isCancelled() = false
    }
}
