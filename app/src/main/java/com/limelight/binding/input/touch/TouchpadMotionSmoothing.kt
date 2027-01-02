package com.limelight.binding.input.touch

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Spatial dead zone for single-finger pointer movement. The anchor stays at most
 * the configured radius behind the finger, so slow intentional motion accumulates.
 * No timer, delayed event or mouse button state is involved.
 */
internal class TouchpadMotionSmoothing {
    data class Motion(val dx: Int, val dy: Int)

    companion object {
        fun appliesTo(
            percent: Int,
            pointerCount: Int,
            maxPointerCount: Int,
            confirmedMove: Boolean,
            confirmedDrag: Boolean,
            doubleClickDrag: Boolean,
            potentialDoubleClick: Boolean
        ): Boolean = percent > 0 && pointerCount == 1 && maxPointerCount == 1 &&
            confirmedMove && !confirmedDrag && !doubleClickDrag && !potentialDoubleClick
    }

    private var anchorX = 0.0
    private var anchorY = 0.0
    private var remainderX = 0.0
    private var remainderY = 0.0
    private var radius = 0.0
    private var fineMotionRange = 1.0

    fun reset(x: Int, y: Int, touchSlop: Double, percent: Int) {
        anchorX = x.toDouble()
        anchorY = y.toDouble()
        remainderX = 0.0
        remainderY = 0.0
        val strength = percent.coerceIn(0, 100) / 50.0
        radius = touchSlop * 0.15 * strength
        fineMotionRange = (touchSlop * 0.25 * strength).coerceAtLeast(1.0)
    }

    fun move(x: Int, y: Int, xFactor: Double, yFactor: Double): Motion? {
        val offsetX = x - anchorX
        val offsetY = y - anchorY
        val distance = hypot(offsetX, offsetY)
        if (distance <= radius) return null

        val excess = distance - radius
        val fraction = excess / distance
        anchorX += offsetX * fraction
        anchorY += offsetY * fraction

        // Reduce small excursions just outside the dead zone; gain returns to unity for fast motion.
        val gain = 0.5 + 0.5 * (excess / fineMotionRange).coerceAtMost(1.0)
        val scaledX = offsetX * fraction * gain * xFactor + remainderX
        val scaledY = offsetY * fraction * gain * yFactor + remainderY
        val dx = scaledX.roundToInt()
        val dy = scaledY.roundToInt()
        remainderX = scaledX - dx
        remainderY = scaledY - dy
        if (dx == 0 && dy == 0) return null
        return Motion(dx.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()),
            dy.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()))
    }
}
