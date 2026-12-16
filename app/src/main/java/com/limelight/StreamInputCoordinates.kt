package com.limelight

/** Invert the displayed video transform once, unless Android already delivered local coordinates. */
internal fun normalizeStreamPosition(
    x: Float, y: Float, offsetX: Float, offsetY: Float,
    scaleX: Float, scaleY: Float, width: Int, height: Int,
    coordinatesInStream: Boolean = false,
    clampToBounds: Boolean = true
): FloatArray {
    if (width <= 0 || height <= 0 || scaleX <= 0f || scaleY <= 0f) return floatArrayOf(0f, 0f)
    val localX = if (coordinatesInStream) x else (x - offsetX) / scaleX
    val localY = if (coordinatesInStream) y else (y - offsetY) / scaleY
    val normalizedX = localX / width
    val normalizedY = localY / height
    return if (clampToBounds) {
        floatArrayOf(normalizedX.coerceIn(0f, 1f), normalizedY.coerceIn(0f, 1f))
    } else {
        floatArrayOf(normalizedX, normalizedY)
    }
}

/** Suppress a press that starts outside the video, while always releasing forwarded buttons. */
internal class AbsolutePointerButtons {
    private var observed = 0
    private var forwarded = 0

    fun update(buttonState: Int, allowNewPresses: Boolean): Int {
        val pressed = buttonState and observed.inv()
        observed = buttonState
        forwarded = (forwarded and buttonState) or (if (allowNewPresses) pressed else 0)
        return forwarded
    }
}
