package com.limelight.binding.input.touch

import kotlin.math.hypot
import kotlin.math.roundToInt

/** Tracks a single finger, filtering touch jitter before converting to mouse counts. */
internal class MouseCameraDragGesture {
    data class Motion(val started: Boolean, val dx: Short, val dy: Short)

    private var anchorX = 0.0
    private var anchorY = 0.0
    private var remainderX = 0.0
    private var remainderY = 0.0
    private var threshold = 0.0
    var isDragging = false
        private set

    fun start(x: Int, y: Int, movementThresholdPx: Double) {
        anchorX = x.toDouble()
        anchorY = y.toDouble()
        remainderX = 0.0
        remainderY = 0.0
        threshold = movementThresholdPx
        isDragging = false
    }

    fun move(x: Int, y: Int, sensitivity: Double): Motion? {
        val started = !isDragging
        val offsetX = x - anchorX
        val offsetY = y - anchorY
        val distance = hypot(offsetX, offsetY)
        val dragDeadZone = threshold * DRAG_DEAD_ZONE_RATIO
        val deadZone = if (started) threshold else dragDeadZone
        if (distance <= deadZone) {
            return null
        }
        isDragging = true
        // Keep the anchor within the dead zone so slow motion accumulates across events.
        val excess = distance - deadZone
        val anchorFraction = (distance - dragDeadZone) / distance
        anchorX += offsetX * anchorFraction
        anchorY += offsetY * anchorFraction

        // Soften the tiny movements that still cross the edge of the dead zone.
        val fineMotionRange = (threshold * FINE_MOTION_RANGE_RATIO).coerceAtLeast(1.0)
        val fineMotionGain = MIN_FINE_MOTION_GAIN +
            (1.0 - MIN_FINE_MOTION_GAIN) * (excess / fineMotionRange).coerceAtMost(1.0)
        val movementFraction = excess / distance * fineMotionGain

        // Give the lower half of the speed range finer control while keeping full speed at 100%.
        val gain = sensitivity * sensitivity.coerceAtMost(1.0)
        val scaledX = offsetX * movementFraction * gain + remainderX
        val scaledY = offsetY * movementFraction * gain + remainderY
        val dx = scaledX.roundToInt()
        val dy = scaledY.roundToInt()
        remainderX = scaledX - dx
        remainderY = scaledY - dy
        if (!started && dx == 0 && dy == 0) {
            return null
        }
        return Motion(started, dx.coerceIn(mouseCountRange).toShort(), dy.coerceIn(mouseCountRange).toShort())
    }

    fun finish(): Boolean {
        val wasDragging = isDragging
        isDragging = false
        return wasDragging
    }

    private companion object {
        const val DRAG_DEAD_ZONE_RATIO = 0.15
        const val FINE_MOTION_RANGE_RATIO = 0.25
        const val MIN_FINE_MOTION_GAIN = 0.5
        val mouseCountRange = Short.MIN_VALUE.toInt()..Short.MAX_VALUE.toInt()
    }
}
