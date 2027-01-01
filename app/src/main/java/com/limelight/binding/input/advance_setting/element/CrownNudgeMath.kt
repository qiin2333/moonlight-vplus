package com.limelight.binding.input.advance_setting.element

object CrownNudgeMath {
    val SCALES: FloatArray = floatArrayOf(1.0f, 0.5f)

    fun clampedTarget(current: Int, delta: Int, min: Int, max: Int): Int {
        if (min > max) return current
        return (current + delta).coerceIn(min, max)
    }

    fun consumeDelta(accumulated: Float, rawDelta: Float, scale: Float): Pair<Int, Float> {
        val total = accumulated + rawDelta * scale
        val step = total.toInt()
        val remainder = total - step
        return step to remainder
    }
}
