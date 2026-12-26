package com.limelight.binding.input.advance_setting.element

/** Direction transitions shared by fixed and floating digital sticks. */
internal class CrownStickDirections {
    private var active = 0
    private var generation = 0
    private val activeHandlers = LinkedHashMap<Int, ElementController.SendEventHandler>()

    fun reset() {
        generation++
        if (active == 0 && activeHandlers.isEmpty()) return
        val releases = ArrayList<ElementController.SendEventHandler>(activeHandlers.size)
        for (bit in BIT_ORDER) {
            activeHandlers[bit]?.let { releases.add(it) }
        }
        active = 0
        activeHandlers.clear()
        for (handler in releases) handler.sendEvent(false)
    }

    fun update(
        controller: ElementController,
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
        if (next == active) return

        generation++
        val token = generation
        val epoch = controller.contextEpoch
        val changed = active xor next
        for (bit in BIT_ORDER) {
            if (changed and bit == 0) continue
            // A reentrant reset or layer switch ends the remaining transitions.
            if (generation != token || controller.contextEpoch != epoch) return
            val handler = when (bit) {
                LEFT -> left
                RIGHT -> right
                DOWN -> down
                else -> up
            }
            if (next and bit != 0) {
                vibrate?.invoke()
                if (generation != token || controller.contextEpoch != epoch) return
                active = active or bit
                if (handler != null) activeHandlers[bit] = handler
                handler?.sendEvent(true)
            } else {
                active = active and bit.inv()
                activeHandlers.remove(bit)?.sendEvent(false)
            }
        }
    }

    private companion object {
        const val LEFT = 1
        const val RIGHT = 2
        const val DOWN = 4
        const val UP = 8
        val BIT_ORDER = intArrayOf(LEFT, RIGHT, DOWN, UP)
    }
}
