package com.limelight.binding.input.advance_setting.element

import kotlin.math.abs
import kotlin.math.roundToInt

/** The middle third follows the short-side scale. The two edges follow the full axis. */
internal class CrownAnchorAxis(private val reference: Int, private val canvas: Int, scale: Float) {
    private val scaled = reference * scale

    fun display(anchor: Float): Int = when ((anchor * 3f).toInt().coerceIn(0, 2)) {
        0 -> (anchor * canvas).roundToInt()
        2 -> (canvas - (1f - anchor) * canvas).roundToInt()
        else -> (canvas / 2f + (anchor - 0.5f) * scaled).roundToInt()
    }

    fun referencePosition(position: Int): Int {
        if (reference == canvas && scaled == canvas.toFloat()) return position
        val firstCenter = (reference + 2) / 3
        val firstRight = (2 * reference + 2) / 3
        val edge = position.toFloat() / canvas * reference
        val center = (0.5f + (position - canvas / 2f) / scaled) * reference
        // Rounding across a third changes the projection. Compare the actual restored pixels.
        var best = 0
        var error = Int.MAX_VALUE
        fun consider(candidate: Float, low: Int, high: Int) {
            if (low > high) return
            val pixel = candidate.roundToInt().coerceIn(low, high)
            val distance = abs(display(pixel.toFloat() / reference) - position)
            if (distance < error) {
                best = pixel
                error = distance
            }
        }
        consider(edge, 0, firstCenter - 1)
        consider(edge, firstRight, reference)
        consider(center, firstCenter, firstRight - 1)
        return best
    }
}
