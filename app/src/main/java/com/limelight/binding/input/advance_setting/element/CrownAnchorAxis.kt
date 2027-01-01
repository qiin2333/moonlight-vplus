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
        val edge = position.toFloat() / canvas
        if (edge < 1f / 3f || edge >= 2f / 3f) return (edge * reference).roundToInt()
        val center = 0.5f + (position - canvas / 2f) / scaled
        val pixel = (center * reference).roundToInt()
        // Different aspect ratios can leave a gap between the edge and center regions.
        val firstCenter = (reference + 2) / 3
        val firstRight = (2 * reference + 2) / 3
        if (pixel in firstCenter until firstRight) return pixel
        val boundary = if (pixel < firstCenter) firstCenter else firstRight
        return listOf(boundary - 1, boundary).minBy { abs(display(it.toFloat() / reference) - position) }
    }
}
