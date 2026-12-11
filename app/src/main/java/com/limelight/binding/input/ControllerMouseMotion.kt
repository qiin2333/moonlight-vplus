package com.limelight.binding.input

internal class ControllerMouseMotion {
    companion object {
        const val REPORT_INTERVAL_MS = 17L
        private const val ANALOG_SCROLL_INTERVAL_MS = 50L
        private const val MAX_ELAPSED_MS = 50L
        private const val STICK_AXIS_MAX = 32766.0
        private const val FULL_STICK_SCROLL_DELTA = 64
        private const val MAX_POINTER_SPEED = 1280.0
        private const val PRECISION_MULTIPLIER = 0.25
        private const val TRIGGER_PRESS = 128
        private const val TRIGGER_RELEASE = 96
        private const val DPAD_INITIAL_DELAY_MS = 350L
        private const val DPAD_REPEAT_INTERVAL_MS = 85L
    }

    private var lastTick = 0L
    private var nextAnalogScroll = 0L
    private var remainderX = 0.0
    private var remainderY = 0.0
    private var drag = false
    private var precision = false
    private val dpadRepeatAt = LongArray(ControllerDpadState.DIRECTION_FLAGS.size)

    fun updateDragTrigger(right: Byte): Boolean {
        drag = isTriggerHeld(right, drag)
        return drag
    }

    fun updatePrecisionTrigger(left: Byte) {
        precision = isTriggerHeld(left, precision)
    }

    private fun isTriggerHeld(value: Byte, held: Boolean): Boolean =
        (value.toInt() and 0xff) >= if (held) TRIGGER_RELEASE else TRIGGER_PRESS

    fun move(now: Long, x: Short, y: Short, otherX: Short, otherY: Short, speedPercent: Int,
             send: (Short, Short) -> Unit) {
        val elapsed = if (lastTick == 0L) REPORT_INTERVAL_MS else (now - lastTick).coerceIn(0L, MAX_ELAPSED_MS)
        lastTick = now
        val firstScale = stickScale(x, y)
        val secondScale = stickScale(otherX, otherY)
        val speed = MAX_POINTER_SPEED * elapsed / 1000.0 * speedPercent / 100.0 *
            (if (precision) PRECISION_MULTIPLIER else 1.0)
        val totalX = (x * firstScale + otherX * secondScale) * speed + remainderX
        val totalY = -(y * firstScale + otherY * secondScale) * speed + remainderY
        val dx = totalX.toInt()
        val dy = totalY.toInt()
        remainderX = totalX - dx
        remainderY = totalY - dy
        if (dx != 0 || dy != 0) send(dx.toShort(), dy.toShort())
    }

    fun scrollWithStick(now: Long, x: Short, y: Short, send: (Short, Short) -> Unit) {
        if (now < nextAnalogScroll) return
        val scheduled = nextAnalogScroll + ANALOG_SCROLL_INTERVAL_MS
        nextAnalogScroll = if (nextAnalogScroll != 0L && scheduled > now) scheduled
            else now + ANALOG_SCROLL_INTERVAL_MS
        val scale = stickScale(x, y) * FULL_STICK_SCROLL_DELTA
        val horizontal = (x * scale).toInt().toShort()
        val vertical = (y * scale).toInt().toShort()
        if (horizontal != 0.toShort() || vertical != 0.toShort()) send(horizontal, vertical)
    }

    // The caller already applied the radial deadzone. Scale the normalized axes by their
    // squared radius to preserve the cubic curve without allocating a vector on every tick.
    private fun stickScale(x: Short, y: Short): Double {
        val nx = x / STICK_AXIS_MAX
        val ny = y / STICK_AXIS_MAX
        return (nx * nx + ny * ny) / STICK_AXIS_MAX
    }

    fun updateDpad(now: Long, buttons: Int): Int {
        var pressed = 0
        ControllerDpadState.DIRECTION_FLAGS.forEachIndexed { i, flag ->
            if ((buttons and flag) == 0) {
                dpadRepeatAt[i] = 0
            } else if (dpadRepeatAt[i] == 0L) {
                dpadRepeatAt[i] = now + DPAD_INITIAL_DELAY_MS
                pressed = pressed or flag
            }
        }
        return pressed
    }

    fun repeatDpad(now: Long): Int {
        var pressed = 0
        ControllerDpadState.DIRECTION_FLAGS.forEachIndexed { i, flag ->
            if (dpadRepeatAt[i] != 0L && now >= dpadRepeatAt[i]) {
                dpadRepeatAt[i] = now + DPAD_REPEAT_INTERVAL_MS
                pressed = pressed or flag
            }
        }
        return pressed
    }

    fun reset() {
        lastTick = 0L
        nextAnalogScroll = 0L
        remainderX = 0.0
        remainderY = 0.0
        drag = false
        precision = false
        dpadRepeatAt.fill(0)
    }
}
