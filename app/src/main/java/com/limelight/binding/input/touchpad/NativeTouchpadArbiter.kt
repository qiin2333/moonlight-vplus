package com.limelight.binding.input.touchpad

/**
 * Pure-JVM start arbitration between the screen-native and hardware touchpad sources.
 * It owns no contacts; each source keeps its existing owner state authoritative.
 */
internal class NativeTouchpadArbiter(
    private val screenSequenceActive: () -> Boolean,
    private val cleanupScreenPending: () -> Boolean
) {
    /**
     * An active screen sequence rejects a new hardware gesture. Otherwise the screen
     * transport gets one chance to finish any pending cleanup before hardware starts.
     */
    fun allowHardwareStart(): Boolean =
        !screenSequenceActive() && cleanupScreenPending()
}
