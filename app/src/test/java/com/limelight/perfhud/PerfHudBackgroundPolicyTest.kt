package com.limelight.perfhud

import org.junit.Assert.assertEquals
import org.junit.Test

class PerfHudBackgroundPolicyTest {
    @Test
    fun hdrUsesNinetyPercentMinimumWhileSdrKeepsUserOpacity() {
        assertEquals(0.25f, PerfHudBackgroundPolicy.resolve(0.25f, hdrActive = false), 0f)
        assertEquals(0.75f, PerfHudBackgroundPolicy.resolve(0.75f, hdrActive = false), 0f)
        assertEquals(PerfHudBackgroundPolicy.HDR_MIN_OPACITY, PerfHudBackgroundPolicy.resolve(0.25f, hdrActive = true), 0f)
        assertEquals(0.95f, PerfHudBackgroundPolicy.resolve(0.95f, hdrActive = true), 0f)
    }

    @Test
    fun opacityIsClampedBeforeHdrFloorIsApplied() {
        assertEquals(0f, PerfHudBackgroundPolicy.resolve(-1f, hdrActive = false), 0f)
        assertEquals(1f, PerfHudBackgroundPolicy.resolve(2f, hdrActive = false), 0f)
        assertEquals(PerfHudBackgroundPolicy.HDR_MIN_OPACITY, PerfHudBackgroundPolicy.resolve(-1f, hdrActive = true), 0f)
        assertEquals(1f, PerfHudBackgroundPolicy.resolve(2f, hdrActive = true), 0f)
    }
}
