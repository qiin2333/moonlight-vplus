package com.limelight.binding.input.advance_setting.element

/** Direction transitions shared by fixed and floating digital sticks. */
internal class CrownStickDirections {
    private var active = 0

    fun reset() {
        active = 0
    }

    fun update(
        x: Float, y: Float, deadZonePercent: Int,
        left: ElementController.SendEventHandler?, right: ElementController.SendEventHandler?,
        down: ElementController.SendEventHandler?, up: ElementController.SendEventHandler?,
        vibrate: (() -> Unit)? = null
    ) {
        // Ignore trig roundoff on an axis when the dead zone is zero.
        val threshold = maxOf(deadZonePercent * 0.01, 1e-6)
        var next = 0
        if (x < -threshold) next = next or LEFT
        if (x > threshold) next = next or RIGHT
        if (y < -threshold) next = next or DOWN
        if (y > threshold) next = next or UP
        val changed = active xor next
        active = next

        fun dispatch(bit: Int, handler: ElementController.SendEventHandler?) {
            // EMS can synchronously reset the stick while handling the first direction.
            if (active != next || changed and bit == 0) return
            val pressed = next and bit != 0
            if (pressed) vibrate?.invoke()
            handler?.sendEvent(pressed)
        }
        dispatch(LEFT, left)
        dispatch(RIGHT, right)
        dispatch(DOWN, down)
        dispatch(UP, up)
    }

    private companion object {
        const val LEFT = 1
        const val RIGHT = 2
        const val DOWN = 4
        const val UP = 8
    }
}
