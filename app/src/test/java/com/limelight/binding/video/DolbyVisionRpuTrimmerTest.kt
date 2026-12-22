package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class DolbyVisionRpuTrimmerTest {
    @Test
    fun trimsTrailingZerosAfterFourByteStartCodeUnspec62() {
        val vcl = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x02, 0x01, 0xAA.toByte())
        val rpu = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x7C, 0x01, 0x19, 0x08, 0x80.toByte())
        val padding = ByteArray(12)
        val buf = ByteBuffer.wrap(vcl + rpu + padding)

        assertEquals(vcl.size + rpu.size, DolbyVisionRpuTrimmer.trimmedLength(buf, 0, buf.capacity()))
        assertEquals(0, buf.position())
        assertEquals(buf.capacity(), buf.limit())
    }

    @Test
    fun trimsTrailingZerosAfterThreeByteStartCodeUnspec62() {
        val vcl = byteArrayOf(0x00, 0x00, 0x01, 0x02, 0x01, 0x55)
        val rpu = byteArrayOf(0x00, 0x00, 0x01, 0x7D, 0x01, 0x19, 0x80.toByte())
        val padding = ByteArray(5)
        val buf = ByteBuffer.wrap(vcl + rpu + padding)

        assertEquals(vcl.size + rpu.size, DolbyVisionRpuTrimmer.trimmedLength(buf, 0, buf.capacity()))
    }

    @Test
    fun returnsOriginalLengthWhenNoTrailingZeros() {
        val rpu = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x7C, 0x01, 0x19, 0x80.toByte())
        val buf = ByteBuffer.wrap(rpu)

        assertEquals(rpu.size, DolbyVisionRpuTrimmer.trimmedLength(buf, 0, rpu.size))
    }

    @Test
    fun preservesTrailingZerosWhenLastNalIsNotUnspec62() {
        val vcl = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x02, 0x01, 0xFF.toByte())
        val padding = ByteArray(8)
        val buf = ByteBuffer.wrap(vcl + padding)

        assertEquals(buf.capacity(), DolbyVisionRpuTrimmer.trimmedLength(buf, 0, buf.capacity()))
    }

    @Test
    fun preservesTrailingZerosWhenUnspec62PrecedesVcl() {
        val rpu = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x7C, 0x01, 0x19, 0x80.toByte())
        val vcl = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x02, 0x01, 0x33)
        val padding = ByteArray(6)
        val buf = ByteBuffer.wrap(rpu + vcl + padding)

        assertEquals(buf.capacity(), DolbyVisionRpuTrimmer.trimmedLength(buf, 0, buf.capacity()))
    }

    @Test
    fun handlesNonZeroOffsetWithoutReadingOutsideSlice() {
        // Prefix contains a fake start code and trailing zero before offset.
        val prefix = byteArrayOf(0x00, 0x00, 0x01, 0x7C, 0x01, 0x00)
        val rpu = byteArrayOf(0x00, 0x00, 0x01, 0x7C, 0x01, 0x19, 0x80.toByte())
        val padding = ByteArray(4)
        val trailingGuard = byteArrayOf(0x00, 0x77)
        val buf = ByteBuffer.wrap(prefix + rpu + padding + trailingGuard)

        val sliceLen = rpu.size + padding.size
        assertEquals(rpu.size, DolbyVisionRpuTrimmer.trimmedLength(buf, prefix.size, sliceLen))
        // When slice ends with non-zero guard byte, nothing is trimmed.
        assertEquals(sliceLen + trailingGuard.size, DolbyVisionRpuTrimmer.trimmedLength(buf, prefix.size, sliceLen + trailingGuard.size))
    }

    @Test
    fun handlesEdgeCasesCodecConfigShortAllZeroAndHeaderOnly() {
        val rpuWithZeros = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x7C, 0x01, 0x19, 0x80.toByte(), 0x00, 0x00)
        assertEquals(
            rpuWithZeros.size,
            DolbyVisionRpuTrimmer.trimmedLength(ByteBuffer.wrap(rpuWithZeros), 0, rpuWithZeros.size, isCodecConfig = true),
        )

        val shortBuf = byteArrayOf(0x00, 0x00, 0x01, 0x7C, 0x00)
        assertEquals(shortBuf.size, DolbyVisionRpuTrimmer.trimmedLength(ByteBuffer.wrap(shortBuf), 0, shortBuf.size))

        val allZero = ByteArray(32)
        assertEquals(allZero.size, DolbyVisionRpuTrimmer.trimmedLength(ByteBuffer.wrap(allZero), 0, allZero.size))

        // Start code + 2-byte NAL header + trailing zeros (no payload byte after header).
        val headerOnly = byteArrayOf(0x00, 0x00, 0x01, 0x7C, 0x01, 0x00, 0x00)
        assertEquals(headerOnly.size, DolbyVisionRpuTrimmer.trimmedLength(ByteBuffer.wrap(headerOnly), 0, headerOnly.size))
    }
}
