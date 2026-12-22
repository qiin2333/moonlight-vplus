package com.limelight.binding.video

import com.limelight.nvstream.http.AdaptiveBitrateService

internal object DolbyVisionConfig {
    private data class Level(
        val id: Int,
        val maxWidth: Int,
        val maxPixelsPerSecond: Long,
        val highTierKbps: Int,
    )

    // Dolby Vision Streams Within the MPEG-DASH Format v2.0, Table 1.
    // Use the high-tier ceiling because the stream does not signal a tier.
    private val levels = listOf(
        Level(1, 1280, 22_118_400, 50_000),
        Level(2, 1280, 27_648_000, 50_000),
        Level(3, 1920, 49_766_400, 70_000),
        Level(4, 2560, 62_208_000, 70_000),
        Level(5, 3840, 124_416_000, 70_000),
        Level(6, 3840, 199_065_600, 130_000),
        Level(7, 3840, 248_832_000, 130_000),
        Level(8, 3840, 398_131_200, 130_000),
        Level(9, 3840, 497_664_000, 130_000),
        Level(10, 3840, 995_328_000, 240_000),
        Level(11, 7680, 995_328_000, 240_000),
        Level(12, 7680, 1_990_656_000, 480_000),
        Level(13, 7680, 3_981_312_000, 800_000),
    )

    /** Return null to try the existing signaling modes without dvcC if no level fits. */
    fun build(
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
        hlg: Boolean,
        abrMode: String? = null,
    ): ByteArray? {
        if (width <= 0 || height <= 0 || fps <= 0) return null
        val maxBitrateKbps = abrMode?.let { AdaptiveBitrateService.bitrateRange(bitrateKbps, it).last }
            ?: bitrateKbps
        val pixelsPerFrame = width.toLong() * height
        val level = levels.firstOrNull {
            width <= it.maxWidth && pixelsPerFrame <= it.maxPixelsPerSecond / fps &&
                maxBitrateKbps <= it.highTierKbps
        } ?: return null

        // DOVIDecoderConfigurationRecord v1.0, with zero-filled reserved bytes.
        val profileAndFlags = (8 shl 9) or (level.id shl 3) or 0b101 // RPU + BL, no EL
        return ByteArray(24).apply {
            this[0] = 1
            this[2] = (profileAndFlags shr 8).toByte()
            this[3] = profileAndFlags.toByte()
            this[4] = if (hlg) 0x40 else 0x10 // Profile 8.4 (HLG) or 8.1 (HDR10)
        }
    }
}
