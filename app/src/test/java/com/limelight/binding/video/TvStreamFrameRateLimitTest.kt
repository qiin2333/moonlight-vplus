package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvStreamFrameRateLimitTest {
    @Test
    fun vidaaMt9655Limits4kTo60AndLowerResolutionsTo120() {
        assertEquals(60, TvStreamFrameRateLimit.maxFps(3840, 2160, "Hisense", "MT9655"))
        assertEquals(60, TvStreamFrameRateLimit.maxFps(2160, 3840, "Hisense", "MT9655"))
        assertEquals(120, TvStreamFrameRateLimit.maxFps(1920, 1080, "Hisense", "MT9655"))
    }

    @Test
    fun accountsForBothClientAndHostRenderResolution() {
        assertEquals(60, TvStreamFrameRateLimit.maxFps(1920, 1080, "Hisense", "MT9655", 200))
        assertEquals(60, TvStreamFrameRateLimit.maxFps(3840, 2160, "Hisense", "MT9655", 50))
    }

    @Test
    fun otherDevicesDoNotInheritTheWorkaround() {
        assertNull(TvStreamFrameRateLimit.maxFps(3840, 2160, "Hisense", "another-device"))
        assertNull(TvStreamFrameRateLimit.maxFps(3840, 2160, "another-brand", "MT9655"))
    }
}
