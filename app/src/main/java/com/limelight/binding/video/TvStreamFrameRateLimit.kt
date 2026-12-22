package com.limelight.binding.video

import android.os.Build

internal object TvStreamFrameRateLimit {
    fun maxFps(
        width: Int,
        height: Int,
        manufacturer: String? = Build.MANUFACTURER,
        device: String? = Build.DEVICE,
        hostResolutionScale: Int = 100
    ): Int? {
        if (!manufacturer.equals("Hisense", ignoreCase = true) ||
            !device.equals("MT9655", ignoreCase = true)
        ) return null

        // The VIDAA AV1 decoder reports a 120 FPS ceiling and fails resource
        // allocation at 4K90 and 4K120 on the review firmware.
        // The host can render at a larger size than the selected stream resolution.
        val scale = hostResolutionScale.coerceAtLeast(100).toLong()
        val longEdge = maxOf(width, height) * scale / 100
        val shortEdge = minOf(width, height) * scale / 100
        return if (longEdge >= 3840 && shortEdge >= 2160) 60 else 120
    }
}
