package com.limelight

import com.limelight.nvstream.jni.MoonBridge

internal object SpatialRecovery {
    fun transient(code: Int) = when (code) {
        MoonBridge.ML_ERROR_NO_VIDEO_TRAFFIC, MoonBridge.ML_ERROR_NO_VIDEO_FRAME,
        MoonBridge.ML_ERROR_UNEXPECTED_EARLY_TERMINATION, -1 -> true
        else -> false
    }

    fun allowed(background: Boolean, last: Long, now: Long) =
        background || last < 0 || now - last >= 60_000
}
