package com.limelight.binding.input.advance_setting.element

import kotlin.math.hypot

/** A contact can steer the pointer or reposition the base, never both. */
internal class MouseStickGesture(val useHandle: Boolean) {
    enum class Mode { IDLE, CENTER, STEER, HANDLE, MISSED_HOLD, ARMED, RELOCATE }

    var mode = Mode.IDLE
        private set
    val canArm get() = if (useHandle) mode == Mode.HANDLE else mode == Mode.CENTER
    val readyToMove get() = mode == Mode.ARMED || mode == Mode.RELOCATE
    val showMoveHint get() = mode == Mode.HANDLE || mode == Mode.MISSED_HOLD || mode == Mode.ARMED
    private var downX = 0f
    private var downY = 0f
    private var slop = 0f

    fun begin(x: Float, y: Float, radius: Float, touchSlop: Float): Boolean {
        reset()
        if (radius <= 0f) return false
        val distance = hypot(x, y)
        val handle = radius * HANDLE_OFFSET
        mode = when {
            // Only the initial contact can claim the handle. Protect the inner steering area.
            useHandle && distance >= radius * 0.84f && hypot(x - handle, y + handle) <= radius * 0.34f -> Mode.HANDLE
            distance > radius -> return false
            distance < radius * 0.35f -> Mode.CENTER
            else -> Mode.STEER
        }
        downX = x
        downY = y
        slop = touchSlop.coerceAtMost(radius * 0.25f)
        return true
    }

    fun move(x: Float, y: Float) {
        if (hypot(x - downX, y - downY) <= slop) return
        mode = when (mode) {
            Mode.CENTER -> Mode.STEER
            Mode.HANDLE -> Mode.MISSED_HOLD
            Mode.ARMED -> Mode.RELOCATE
            else -> mode
        }
    }

    fun longPress(): Boolean {
        if (!canArm) return false
        mode = Mode.ARMED
        return true
    }

    fun isTap(x: Float, y: Float, radius: Float, durationMs: Long): Boolean =
        mode == Mode.CENTER && durationMs in 0..250 &&
            hypot(x, y) < radius * 0.35f && hypot(x - downX, y - downY) <= slop

    fun reset() {
        mode = Mode.IDLE
    }

    companion object {
        const val HANDLE_OFFSET = 0.76f

        // A translated Android view receives events in its new local coordinates.
        // Clamp the entire control, including when the window is smaller than the stick.
        fun position(start: Float, delta: Float, size: Int, available: Int): Float {
            val limit = available - size
            return if (limit < 0) limit * 0.5f else (start + delta).coerceIn(0f, limit.toFloat())
        }
    }
}
