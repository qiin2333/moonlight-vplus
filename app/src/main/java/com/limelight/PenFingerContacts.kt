package com.limelight

import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent

/** Translate a pointer-index action to the remaining finger stream. Pen-only
 * transitions have no corresponding finger transition. */
internal fun fingerAction(action: Int, fingerIndex: Int, count: Int, cancelled: Boolean): Int? {
    if (count == 0) return null
    return when (action) {
        MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL -> action
        MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> when {
            fingerIndex < 0 -> null
            count > 1 -> action or (fingerIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            action == MotionEvent.ACTION_POINTER_DOWN -> MotionEvent.ACTION_DOWN
            cancelled -> MotionEvent.ACTION_CANCEL
            else -> MotionEvent.ACTION_UP
        }
        else -> null
    }
}

/** Build a finger-only touchscreen event, retaining pointer IDs and batched coordinates.
 * The public Android SDK does not expose MotionEvent.split(). Caller recycles the result. */
internal fun MotionEvent.fingerContacts(): MotionEvent? {
    if (pointerCount < 2) return null
    val fingers = (0 until pointerCount).filter { getToolType(it) == MotionEvent.TOOL_TYPE_FINGER }
    val cancelled = Build.VERSION.SDK_INT >= 33 && flags and MotionEvent.FLAG_CANCELED != 0
    val next = fingerAction(actionMasked, fingers.indexOf(actionIndex), fingers.size, cancelled) ?: return null
    val properties = Array(fingers.size) { i ->
        MotionEvent.PointerProperties().also { getPointerProperties(fingers[i], it) }
    }
    val coords = Array(fingers.size) { MotionEvent.PointerCoords() }
    val history = if (next == MotionEvent.ACTION_MOVE) historySize else 0
    fun sample(index: Int): Long {
        for (i in fingers.indices) {
            if (index == history) getPointerCoords(fingers[i], coords[i])
            else getHistoricalPointerCoords(fingers[i], index, coords[i])
        }
        return if (index == history) eventTime else getHistoricalEventTime(index)
    }

    val firstTime = sample(0)
    val result = MotionEvent.obtain(
        downTime, firstTime, next, fingers.size, properties, coords, metaState, 0,
        xPrecision, yPrecision, deviceId, edgeFlags, InputDevice.SOURCE_TOUCHSCREEN, flags
    )
    for (i in 1..history) result.addBatch(sample(i), coords, metaState)
    return result
}
