package com.limelight.binding.input.touch

import kotlin.math.hypot
import kotlin.math.roundToInt

/** Tracks a single finger and preserves fractional motion between input events. */
internal class MouseCameraDragGesture {
    data class Motion(val started: Boolean, val dx: Short, val dy: Short)

    private var startX = 0
    private var startY = 0
    private var lastX = 0
    private var lastY = 0
    private var remainderX = 0.0
    private var remainderY = 0.0
    private var threshold = 0.0
    var isDragging = false
        private set

    fun start(x: Int, y: Int, movementThresholdPx: Double) {
        startX = x
        startY = y
        lastX = x
        lastY = y
        remainderX = 0.0
        remainderY = 0.0
        threshold = movementThresholdPx
        isDragging = false
    }

    fun move(x: Int, y: Int, sensitivity: Double): Motion? {
        val started = !isDragging
        if (started && hypot((x - startX).toDouble(), (y - startY).toDouble()) <= threshold) {
            return null
        }
        isDragging = true
        val scaledX = (x - lastX) * sensitivity + remainderX
        val scaledY = (y - lastY) * sensitivity + remainderY
        lastX = x
        lastY = y
        val dx = scaledX.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        val dy = scaledY.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        remainderX = scaledX - scaledX.roundToInt()
        remainderY = scaledY - scaledY.roundToInt()
        return Motion(started, dx.toShort(), dy.toShort())
    }

    fun finish(): Boolean {
        val wasDragging = isDragging
        isDragging = false
        return wasDragging
    }
}
