package com.limelight.binding.input.capture

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.view.Window

/** Window-local capture. Returns false so callers can retain their legacy fallback. */
object NativeKeyboardCapture {
    private fun isSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1

    fun isAvailable(window: Window): Boolean =
        isSupported() &&
            window.context.checkSelfPermission(CAPTURE_KEYBOARD_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("NewApi")
    fun apply(window: Window, enabled: Boolean): Boolean {
        if (!isSupported() || (enabled && !isAvailable(window))) {
            return false
        }

        return try {
            val attributes = window.attributes
            if (attributes.hasKeyboardCapture() != enabled) {
                attributes.setKeyboardCaptureEnabled(enabled)
                window.attributes = attributes
            }
            attributes.hasKeyboardCapture() == enabled
        } catch (_: SecurityException) {
            false
        }
    }

    private const val CAPTURE_KEYBOARD_PERMISSION = "android.permission.CAPTURE_KEYBOARD"
}
