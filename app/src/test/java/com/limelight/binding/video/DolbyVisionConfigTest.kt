package com.limelight.binding.video

import com.limelight.gamemenu.BitrateCardController
import com.limelight.nvstream.http.AdaptiveBitrateService
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DolbyVisionConfigTest {
    @Test
    fun tabletStreamsSignalProfileAndLevelWithZeroPadding() {
        assertArrayEquals(
            byteArrayOf(1, 0, 0x10, 0x4D, 0x10).copyOf(24),
            DolbyVisionConfig.build(3408, 2272, 60, 80_000, hlg = false),
        )
        assertArrayEquals(
            byteArrayOf(1, 0, 0x10, 0x55, 0x40).copyOf(24),
            DolbyVisionConfig.build(3408, 2272, 120, 80_000, hlg = true),
        )
    }

    private fun level(width: Int, height: Int, fps: Int, kbps: Int = 20_000): Int {
        val record = requireNotNull(DolbyVisionConfig.build(width, height, fps, kbps, hlg = false))
        return (record[3].toInt() and 0xff) shr 3
    }

    @Test
    fun selectsLowestLevelWithinPixelRateWidthAndBitrateLimits() {
        assertEquals(1, level(1280, 720, 24))
        assertEquals(5, level(1920, 1080, 60))
        assertEquals(7, level(3840, 2160, 30))
        assertEquals(9, level(3840, 2160, 60, 130_000))
        assertEquals(10, level(3840, 2160, 60, 130_001))
        assertEquals(10, level(3840, 2160, 61))
        assertEquals(11, level(4096, 1080, 60))
        assertEquals(13, level(7680, 4320, 120))
    }

    @Test
    fun reservesHeadroomForManualChangesAndAbrWithoutRestartingTheDecoder() {
        val manualMax = BitrateCardController.progressToBitrateKbps(BitrateCardController.MAX_PROGRESS)
        val ceiling = AdaptiveBitrateService.sessionCeilingKbps(20_000, manualMax)
        assertEquals(240_000, ceiling)
        assertEquals(10, level(1920, 1080, 60, ceiling))

        val higherBaseline = AdaptiveBitrateService.sessionCeilingKbps(300_000, manualMax)
        assertEquals(360_000, higherBaseline)
        assertEquals(12, level(1920, 1080, 60, higherBaseline))
        assertEquals(800_000, AdaptiveBitrateService.sessionCeilingKbps(800_000, manualMax))
    }

    @Test
    fun omitsRecordWhenNoLevelFits() {
        assertNull(DolbyVisionConfig.build(1920, 1080, 0, 20_000, false))
        assertNull(DolbyVisionConfig.build(7680, 4320, 121, 20_000, false))
        assertNull(DolbyVisionConfig.build(7681, 1080, 30, 20_000, false))
        assertNull(DolbyVisionConfig.build(3840, 2160, 60, 800_001, false))
    }
}
