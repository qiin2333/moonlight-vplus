package com.limelight.preferences

internal enum class MouseCaptureMode(val value: String) {
    AUTO("auto"), ALWAYS("always"), NEVER("never");

    inline fun shouldCapture(multiWindow: Boolean, rotated: Boolean, hasMouse: () -> Boolean): Boolean =
        when (this) {
            AUTO -> !multiWindow && rotated && hasMouse()
            ALWAYS -> true
            NEVER -> false
        }

    companion object {
        fun resolve(value: String?, legacyEnabled: Boolean): MouseCaptureMode =
            if (value == null && legacyEnabled) ALWAYS else entries.firstOrNull { it.value == value } ?: AUTO
    }
}
