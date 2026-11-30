package com.limelight.perfhud

/** Draws SDR UI chrome opaque enough to stay legible over HDR highlights. */
internal object PerfHudBackgroundPolicy {
    const val HDR_MIN_OPACITY = 0.65f

    fun resolve(requestedOpacity: Float, hdrActive: Boolean): Float {
        val requested = requestedOpacity.coerceIn(0f, 1f)
        return if (hdrActive) maxOf(requested, HDR_MIN_OPACITY) else requested
    }
}
