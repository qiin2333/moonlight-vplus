package com.limelight.binding.input

import kotlin.math.abs

/** Keep the two inputs separate so a button-only report cannot replay a cleared gyro sample. */
internal class ControllerRightStick {
    // A phone or split controller can share a trigger. USB reports belong to one pad.
    enum class GyroScope { SLOT, DEVICE }

    var physicalX: Short = 0
    var physicalY: Short = 0
    private var gyroScope: GyroScope? = null
    private var gyroX: Short = 0
    private var gyroY: Short = 0

    val x: Short get() = combine(physicalX, gyroX)
    val y: Short get() = combine(physicalY, gyroY)
    fun clearSlotGyro(): Boolean = gyroScope == GyroScope.SLOT && clearGyro()

    fun setGyro(x: Short, y: Short, scope: GyroScope) {
        gyroScope = scope
        gyroX = x
        gyroY = y
    }

    fun shouldClearGyro(deviceHeld: Boolean, slotHeld: Boolean): Boolean = when (gyroScope) {
        GyroScope.DEVICE -> !deviceHeld
        GyroScope.SLOT -> !slotHeld
        null -> false
    }

    fun clearGyro(): Boolean {
        if (gyroScope == null) return false
        gyroScope = null
        gyroX = 0
        gyroY = 0
        return true
    }

    fun clear() {
        physicalX = 0
        physicalY = 0
        clearGyro()
    }

    private fun combine(physical: Short, gyro: Short): Short {
        // Zero is a valid sample. Keep the same deadzone through a direction change.
        if (gyroScope == null) return physical
        return (denoise(physical) + gyro).coerceIn(-0x7FFE, 0x7FFE).toShort()
    }

    companion object {
        // Ignore roughly 1.6% of full scale for mouse movement and gyro fusion.
        fun denoise(value: Short): Short = if (abs(value.toInt()) <= 512) 0 else value
    }
}
