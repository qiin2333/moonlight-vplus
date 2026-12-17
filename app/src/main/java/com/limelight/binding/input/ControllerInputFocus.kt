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

    // Use the start of a press for keys, and the time of the latest sample for axes.
    fun accepts(inputUptimeMillis: Long): Boolean = focused && inputUptimeMillis >= focusedSince
}
