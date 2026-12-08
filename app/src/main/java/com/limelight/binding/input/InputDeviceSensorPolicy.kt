package com.limelight.binding.input

internal object InputDeviceSensorPolicy {
    private const val FIRST_SUPPORTED_SDK = 31

    fun isSupported(sdkInt: Int): Boolean = sdkInt >= FIRST_SUPPORTED_SDK

    /** The preference defaults on wherever the framework reports sensor support. */
    fun defaultEnabled(sdkInt: Int): Boolean = isSupported(sdkInt)

    fun shouldUse(sdkInt: Int, enabled: Boolean): Boolean =
        enabled && isSupported(sdkInt)
}
