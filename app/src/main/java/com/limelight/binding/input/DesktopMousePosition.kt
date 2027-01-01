package com.limelight.binding.input

import kotlin.math.roundToInt

internal inline fun shouldCaptureDesktopMouse(
    manual: Boolean, multiWindow: Boolean, released: Boolean, rotated: Boolean, hasMouse: () -> Boolean
): Boolean = manual || (!multiWindow && !released && rotated && hasMouse())

/** One position for desktop mouse packets and the local cursor, including fractional movement. */
internal class DesktopMousePosition {
    private var x = 0.5
    private var y = 0.5

    fun remember(px: Float, py: Float, width: Int, height: Int) {
        if (width > 1) x = (px.toDouble() / (width - 1)).coerceIn(0.0, 1.0)
        if (height > 1) y = (py.toDouble() / (height - 1)).coerceIn(0.0, 1.0)
    }

    fun move(dx: Float, dy: Float, width: Int, height: Int) {
        if (width > 1) x = (x + dx.toDouble() / (width - 1)).coerceIn(0.0, 1.0)
        if (height > 1) y = (y + dy.toDouble() / (height - 1)).coerceIn(0.0, 1.0)
    }

    fun pixelX(width: Int) = (x * (width - 1).coerceAtLeast(0)).roundToInt()
    fun pixelY(height: Int) = (y * (height - 1).coerceAtLeast(0)).roundToInt()
}
