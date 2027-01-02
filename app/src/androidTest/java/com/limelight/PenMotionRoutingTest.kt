package com.limelight

import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PenMotionRoutingTest {
    private fun mixed(action: Int, state: Int = 0): MotionEvent {
        val tools = listOf(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_FINGER)
        val properties = Array(2) { index ->
            MotionEvent.PointerProperties().apply {
                id = 3 + index
                toolType = tools[index]
            }
        }
        val coords = Array(2) { index -> MotionEvent.PointerCoords().apply { x = 10f + index } }
        return MotionEvent.obtain(10L, 11L, action, 2, properties, coords, 0, state,
            1f, 1f, 7, 0, InputDevice.SOURCE_STYLUS, 0)
    }

    @Test fun lastFingerLiftIsNotLostBehindThePen() {
        val event = mixed(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
        try {
            val fingers = requireNotNull(event.fingerContacts())
            try {
                assertEquals(MotionEvent.ACTION_UP, fingers.action)
                assertEquals(1, fingers.pointerCount)
                assertEquals(4, fingers.getPointerId(0))
                assertEquals(MotionEvent.TOOL_TYPE_FINGER, fingers.getToolType(0))
                assertEquals(InputDevice.SOURCE_TOUCHSCREEN, fingers.source)
            } finally { fingers.recycle() }
        } finally { event.recycle() }
    }

    @Test fun fingerMoveRetainsHistoryWithoutPenButtons() {
        val event = mixed(MotionEvent.ACTION_MOVE, MotionEvent.BUTTON_SECONDARY)
        try {
            event.addBatch(12L, Array(2) { i -> MotionEvent.PointerCoords().apply { x = 20f + i } }, 0)
            val fingers = requireNotNull(event.fingerContacts())
            try {
                assertEquals(0, fingers.buttonState)
                assertEquals(1, fingers.historySize)
                assertEquals(11f, fingers.getHistoricalX(0, 0), 0f)
                assertEquals(21f, fingers.x, 0f)
            } finally { fingers.recycle() }
        } finally { event.recycle() }
    }

    @Test @SdkSuppress(minSdkVersion = 23)
    fun aliasOnlySamplesRespectCancelledAndNativeSides() {
        val buttons = PenButtons { _, _, _, _ -> }
        val route = PenEvents(buttons)
        val aliases = intArrayOf(MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_TERTIARY)
        val event = mixed(MotionEvent.ACTION_MOVE, aliases[0] or aliases[1])
        try {
            for (side in 0..1) {
                buttons.bindings = List(2) { if (it == side) PenBinding(PenType.KEY, "k62") else PenBinding() }
                buttons.key(7, side, true)
                route.cancel()
                assertEquals(aliases[1 - side], route.motion(event, true))
                buttons.key(7, side, false)
            }
        } finally { event.recycle() }
    }
}
