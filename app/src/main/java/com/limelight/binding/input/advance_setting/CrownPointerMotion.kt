package com.limelight.binding.input.advance_setting

import kotlin.math.hypot

/** Touch displacement and velocity in screen coordinates, independent of gamepad axes. */
internal class MouseStickMotion {
    var x = 0f
        private set
    var y = 0f
        private set
    var speed = 0f
        private set
    private var radius = 0f
    var dx = 0f
        private set
    var dy = 0f
        private set
    private var remainderX = 0f
    private var remainderY = 0f

    fun setDisplacement(horizontal: Float, vertical: Float) {
        val length = hypot(horizontal, vertical)
        if (!length.isFinite() || length <= 0.12f) {
            stop()
            return
        }
        radius = length.coerceAtMost(1f)
        x = horizontal / length * radius
        y = vertical / length * radius
        val amount = (radius - 0.12f) / 0.88f
        speed = amount * amount
    }

    fun advance(elapsedMs: Long, sensitivity: Int) {
        // One video height per second at full travel and 100% sensitivity.
        val amount = speed * elapsedMs.coerceIn(0L, 50L) / 1000f * sensitivity.coerceIn(0, 500) / 100f
        dx = if (radius == 0f) 0f else x / radius * amount
        dy = if (radius == 0f) 0f else y / radius * amount
    }

    // Keep fractional movements when the user prefers the host's relative cursor.
    fun relativeX(): Int {
        remainderX += dx * 720f
        return remainderX.toInt().also { remainderX -= it }
    }

    fun relativeY(): Int {
        remainderY += dy * 720f
        return remainderY.toInt().also { remainderY -= it }
    }

    fun stop() {
        x = 0f
        y = 0f
        radius = 0f
        speed = 0f
        dx = 0f
        dy = 0f
        remainderX = 0f
        remainderY = 0f
    }
}
