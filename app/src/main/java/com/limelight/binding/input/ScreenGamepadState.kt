package com.limelight.binding.input

import kotlin.math.abs

internal data class ScreenGamepadState(
    val buttons: Int = 0,
    val leftStickX: Short = 0,
    val leftStickY: Short = 0,
    val rightStickX: Short = 0,
    val rightStickY: Short = 0,
    val leftTrigger: Byte = 0,
    val rightTrigger: Byte = 0
) {
    fun merge(other: ScreenGamepadState) = when {
        this == NEUTRAL -> other
        other == NEUTRAL -> this
        else -> ScreenGamepadState(
            buttons or other.buttons,
            strongerAxis(leftStickX, other.leftStickX),
            strongerAxis(leftStickY, other.leftStickY),
            strongerAxis(rightStickX, other.rightStickX),
            strongerAxis(rightStickY, other.rightStickY),
            strongerTrigger(leftTrigger, other.leftTrigger),
            strongerTrigger(rightTrigger, other.rightTrigger)
        )
    }

    private companion object {
        val NEUTRAL = ScreenGamepadState()

        fun strongerAxis(first: Short, second: Short): Short =
            if (abs(first.toInt()) >= abs(second.toInt())) first else second

        fun strongerTrigger(first: Byte, second: Byte): Byte =
            if ((first.toInt() and 0xFF) >= (second.toInt() and 0xFF)) first else second
    }
}
