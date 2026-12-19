package com.limelight.binding.input

/**
 * Pure Kotlin gate and held-key state for [XiaomiStylusGestureHandler], kept free of Android
 * framework types so the rules can be unit-tested on the JVM.
 */
internal object StylusGestureGate {
    /** All inputs must allow gameplay key handling before a new stylus gesture may start. */
    fun allowsGesture(
        prefInitialized: Boolean,
        streamInForeground: Boolean,
        grabbedInput: Boolean,
        hasLocalInputOverlay: Boolean
    ): Boolean = prefInitialized && streamInForeground && grabbedInput && !hasLocalInputOverlay
}

internal class StylusGestureHeldState {
    private var heldKeyCode = 0
    private var heldDeviceId = 0
    var isActive: Boolean = false
        private set

    fun recordDown(keyCode: Int, deviceId: Int) {
        heldKeyCode = keyCode
        heldDeviceId = deviceId
        isActive = true
    }

    fun clear() {
        heldKeyCode = 0
        heldDeviceId = 0
        isActive = false
    }

    /**
     * True when an UP/CANCEL for [keyCode] belongs to the currently held gesture key even if
     * device classification can no longer accept it (for example the helper service
     * disconnected between DOWN and UP). Matching the DOWN deviceId avoids swallowing the same
     * BUTTON_9/10 key released by a different physical gamepad.
     */
    fun shouldForceRelease(keyCode: Int, deviceId: Int): Boolean =
        isActive && keyCode == heldKeyCode && deviceId == heldDeviceId
}
