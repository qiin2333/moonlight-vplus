package com.limelight.binding.input

/** Android key repeats retain the original downTime across window changes. */
internal class ControllerInputFocus(initiallyFocused: Boolean) {
    var focused = initiallyFocused
        private set
    private var focusedSince = 0L

    fun update(hasFocus: Boolean, uptimeMillis: Long) {
        if (hasFocus && !focused) focusedSince = uptimeMillis
        focused = hasFocus
    }

    // Only reconcile a missed gain. The normal focus update sets the time boundary,
    // so a held menu button or queued joystick sample cannot leak into the stream.
    inline fun recoverIfNeeded(
        foreground: Boolean,
        windowFocused: () -> Boolean,
        overlayVisible: () -> Boolean,
        sync: () -> Unit
    ) {
        if (!focused && foreground && windowFocused() && !overlayVisible()) sync()
    }

    // Use the start of a press for keys, and the time of the latest sample for axes.
    fun accepts(inputUptimeMillis: Long): Boolean = focused && inputUptimeMillis >= focusedSince
}
