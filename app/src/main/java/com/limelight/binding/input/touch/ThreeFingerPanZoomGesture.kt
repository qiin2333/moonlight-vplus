package com.limelight.binding.input.touch

import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import com.limelight.containsStylusTool

/** Owns a touchscreen gesture from the third contact until its terminal event. */
internal class ThreeFingerPanZoomGesture(
    private val movementThreshold: Float,
    private val cancelHostTouches: () -> Unit,
    private val panZoom: (MotionEvent) -> Unit,
    private val toggleKeyboard: () -> Unit
) {
    private enum class State { IDLE, PAN_ZOOM, DRAINING }

    private var state = State.IDLE
    private var deviceId = 0
    private var downTime = 0L
    private var startTime = 0L
    private var keyboardTap = false
    private var tapFingersReached = false
    private var keyboardTapFingers = 3..3
    private var trackedCount = 0
    private var pointerIds = IntArray(0)
    private var startX = FloatArray(0)
    private var startY = FloatArray(0)

    /** Handles an owned sequence before other routes. A pen event uses host pen routing. */
    fun handleOwnedEvent(event: MotionEvent): Boolean {
        if (state == State.IDLE || event.deviceId != deviceId) return false
        val finished = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                    cancel()
                    state = State.IDLE
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_MOVE -> false
            else -> return false
        }
        if (event.downTime != downTime) return false

        if (state == State.PAN_ZOOM && containsStylusTool(event.pointerCount, event::getToolType)) {
            cancel()
        }
        if (state == State.DRAINING) {
            // Forward pen events through the regular host-pen route. Drain only the remaining
            // finger events from the gesture that was canceled locally.
            if (containsStylusTool(event.pointerCount, event::getToolType)) {
                return false
            }
            if (finished) state = State.IDLE
            return true
        }

        if (keyboardTap) trackTap(event)
        val shouldToggle = finished && event.actionMasked == MotionEvent.ACTION_UP && keyboardTap &&
            tapFingersReached && event.eventTime - startTime in 0 until KEYBOARD_TAP_TIMEOUT_MS
        if (finished) {
            state = State.IDLE
            keyboardTap = false
        }
        panZoom(event)
        if (shouldToggle) toggleKeyboard()
        return true
    }

    /** [keyboardTapFingers] is the allowed contact count, or null when the shortcut is off. */
    fun tryStart(
        event: MotionEvent,
        keyboardTapFingers: IntRange?,
        ds5RouteCanceled: Boolean = false
    ): Boolean {
        if (state != State.IDLE || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) ||
            event.actionMasked != MotionEvent.ACTION_POINTER_DOWN || event.pointerCount != 3 ||
            ds5RouteCanceled ||
            containsStylusTool(event.pointerCount, event::getToolType)
        ) {
            return false
        }

        state = State.PAN_ZOOM
        deviceId = event.deviceId
        downTime = event.downTime
        startTime = event.eventTime
        keyboardTap = keyboardTapFingers != null
        tapFingersReached = keyboardTapFingers?.contains(3) == true
        this.keyboardTapFingers = keyboardTapFingers ?: 3..3
        val capacity = this.keyboardTapFingers.last().coerceIn(3, MAX_TRACKED_CONTACTS)
        pointerIds = IntArray(capacity) { -1 }
        startX = FloatArray(capacity)
        startY = FloatArray(capacity)
        trackedCount = 0
        repeat(3) { index -> track(event, index) }
        cancelHostTouches()
        beginPanZoom(event)
        panZoom(event)
        return true
    }

    private fun trackTap(event: MotionEvent) {
        if (event.pointerCount > keyboardTapFingers.last ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                event.flags and MotionEvent.FLAG_CANCELED != 0)
        ) {
            keyboardTap = false
            return
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            // One more contact can complete the configured count. A contact that replaces a
            // lifted one, or exceeds what can be tracked, belongs to another gesture.
            if (event.pointerCount == trackedCount + 1 && trackedCount < pointerIds.size) {
                track(event, event.actionIndex)
            } else {
                keyboardTap = false
                return
            }
        }
        if (!tapFingersReached && keyboardTapFingers.contains(event.pointerCount)) {
            tapFingersReached = true
            startTime = event.eventTime
        }
        checkMovement(event)
    }

    fun isDrainingSequence(event: MotionEvent): Boolean =
        state == State.DRAINING && event.deviceId == deviceId && event.downTime == downTime

    private fun track(event: MotionEvent, index: Int) {
        pointerIds[trackedCount] = event.getPointerId(index)
        startX[trackedCount] = event.getX(index)
        startY[trackedCount] = event.getY(index)
        trackedCount++
    }

    fun cancel() {
        if (state != State.PAN_ZOOM) return
        // The detectors end immediately. The remaining contacts still belong to this gesture.
        state = State.DRAINING
        keyboardTap = false
        val time = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(time, time, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        cancel.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            panZoom(cancel)
        } finally {
            cancel.recycle()
        }
    }

    private fun beginPanZoom(event: MotionEvent) {
        // The detectors did not see the first two contacts. Seed their DOWN sequence locally.
        val indices = (0 until event.pointerCount).filter { it != event.actionIndex }
        val properties = Array(indices.size) { index ->
            MotionEvent.PointerProperties().also { event.getPointerProperties(indices[index], it) }
        }
        val coords = Array(indices.size) { index ->
            MotionEvent.PointerCoords().also { event.getPointerCoords(indices[index], it) }
        }
        for (count in 1..indices.size) {
            val action = if (count == 1) MotionEvent.ACTION_DOWN else {
                MotionEvent.ACTION_POINTER_DOWN or ((count - 1) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            }
            val initial = MotionEvent.obtain(
                event.downTime, event.eventTime, action, count, properties, coords,
                event.metaState, event.buttonState, event.xPrecision, event.yPrecision,
                event.deviceId, event.edgeFlags, event.source, event.flags
            )
            try {
                panZoom(initial)
            } finally {
                initial.recycle()
            }
        }
    }

    private fun checkMovement(event: MotionEvent) {
        for (index in 0 until event.pointerCount) {
            val original = pointerIds.indexOf(event.getPointerId(index))
            if (original < 0 || original >= trackedCount) {
                keyboardTap = false
                return
            }
            // Include batched samples and lift coordinates, not only ACTION_MOVE endpoints.
            for (sample in 0..event.historySize) {
                val x = if (sample == event.historySize) event.getX(index) else event.getHistoricalX(index, sample)
                val y = if (sample == event.historySize) event.getY(index) else event.getHistoricalY(index, sample)
                val dx = x - startX[original]
                val dy = y - startY[original]
                if (dx * dx + dy * dy > movementThreshold * movementThreshold) {
                    keyboardTap = false
                    return
                }
            }
        }
    }

    companion object {
        private const val KEYBOARD_TAP_TIMEOUT_MS = 300L
        private const val MAX_TRACKED_CONTACTS = 16
    }
}
