package com.limelight.binding.video

import java.nio.ByteBuffer

internal object DolbyVisionRpuTrimmer {
    private const val HEVC_NAL_UNSPEC62 = 62
    private const val HEVC_FORBIDDEN_ZERO_BIT_MASK = 0x80
    private const val HEVC_NAL_TYPE_MASK = 0x7E
    private const val HEVC_TEMPORAL_ID_PLUS1_MASK = 0x07
    private const val RPU_STOP_BYTE: Byte = 0x80.toByte()

    /**
     * Strips trailing 0x00 FEC padding appended after a final HEVC UNSPEC62 (Dolby Vision RPU)
     * Annex-B NALU without mutating the buffer contents or position/limit markers.
     *
     * Callers must pass explicit [offset] and [length] bounds inside `[0, buffer.limit()]`.
     * Returns [length] unchanged when the slice is codec config, out of bounds, malformed,
     * all zeros, already free of trailing zeros, does not end with 0x80 before padding,
     * or does not end with a valid UNSPEC62 HEVC NAL unit header.
     */
    fun trimmedLength(
        buffer: ByteBuffer,
        offset: Int,
        length: Int,
        isCodecConfig: Boolean = false,
    ): Int {
        if (isCodecConfig || offset < 0 || length < 6 || offset.toLong() + length.toLong() > buffer.limit().toLong()) {
            return length
        }

        val sliceEnd = offset + length
        var end = sliceEnd
        while (end > offset && buffer.get(end - 1) == 0.toByte()) {
            end--
        }
        // Fast path: no trailing zero padding, or all-zero / too-short buffer.
        if (end == sliceEnd || end == offset || end - offset < 6) {
            return length
        }
        if (buffer.get(end - 1) != RPU_STOP_BYTE) {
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

        val header0 = buffer.get(nalStart).toInt() and 0xFF
        val header1 = buffer.get(nalStart + 1).toInt() and 0xFF
        val forbiddenZeroBitSet = (header0 and HEVC_FORBIDDEN_ZERO_BIT_MASK) != 0
        val nalType = (header0 and HEVC_NAL_TYPE_MASK) ushr 1
        val temporalIdPlus1 = header1 and HEVC_TEMPORAL_ID_PLUS1_MASK
        if (forbiddenZeroBitSet || nalType != HEVC_NAL_UNSPEC62 || temporalIdPlus1 == 0) {
            return length
        }
        return end - offset
    }
}
