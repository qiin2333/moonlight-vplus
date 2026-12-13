package com.limelight.binding.input

import kotlin.math.abs

/** Keep the two inputs separate so a button-only report cannot replay a cleared gyro sample. */
internal class ControllerRightStick {
    var physicalX: Short = 0
    var physicalY: Short = 0
    private var gyroX: Short = 0
    private var gyroY: Short = 0

    val x: Short get() = combine(physicalX, gyroX)
    val y: Short get() = combine(physicalY, gyroY)

    fun setGyro(x: Short, y: Short) {
        gyroX = x
        gyroY = y
    }

    fun clearGyro(): Boolean {
        val changed = gyroX.toInt() != 0 || gyroY.toInt() != 0
        setGyro(0, 0)
        return changed
    }

    fun clear() {
        physicalX = 0
        physicalY = 0
        clearGyro()
    }

    private fun combine(physical: Short, gyro: Short): Short {
        if (gyro.toInt() == 0) return physical
        return (denoise(physical) + gyro).coerceIn(-0x7FFE, 0x7FFE).toShort()
    }

    companion object {
        // Ignore roughly 1.6% of full scale for mouse movement and gyro fusion.
        fun denoise(value: Short): Short = if (abs(value.toInt()) <= 512) 0 else value
    }
}
