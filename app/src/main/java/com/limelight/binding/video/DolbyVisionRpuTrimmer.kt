package com.limelight.binding.video

import java.nio.ByteBuffer

internal object DolbyVisionRpuTrimmer {
    private const val HEVC_NAL_UNSPEC62 = 62

    /**
     * Strips trailing 0x00 FEC padding appended after a final HEVC UNSPEC62 (Dolby Vision RPU)
     * Annex-B NALU without mutating the buffer contents or position/limit markers.
     *
     * Returns [length] unchanged when the slice is codec config, malformed, all zeros, already
     * free of trailing zeros, or does not end with an UNSPEC62 NALU.
     */
    fun trimmedLength(
        buffer: ByteBuffer,
        offset: Int = 0,
        length: Int = buffer.remaining(),
        isCodecConfig: Boolean = false,
    ): Int {
        if (isCodecConfig || offset < 0 || length < 6 || offset.toLong() + length.toLong() > buffer.capacity().toLong()) {
            return length
        }

        val limit = offset + length
        var end = limit
        while (end > offset && buffer.get(end - 1) == 0.toByte()) {
            end--
        }
        // Fast path: no trailing zero padding, or all-zero / too-short buffer.
        if (end == limit || end == offset || end - offset < 6) {
            return length
        }

        // Locate the last Annex-B start code (00 00 01 or 00 00 00 01) inside [offset, end).
        var nalStart = -1
        var i = end - 3
        while (i >= offset) {
            if (buffer.get(i) == 0.toByte() &&
                buffer.get(i + 1) == 0.toByte() &&
                buffer.get(i + 2) == 1.toByte()
            ) {
                nalStart = i + 3
                break
            }
            i--
        }
        if (nalStart < 0 || end < nalStart + 3) {
            return length
        }

        val nalType = (buffer.get(nalStart).toInt() and 0x7E) ushr 1
        if (nalType != HEVC_NAL_UNSPEC62) {
            return length
        }
        return end - offset
    }
}
