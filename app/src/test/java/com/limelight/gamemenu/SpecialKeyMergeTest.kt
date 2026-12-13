package com.limelight.gamemenu

import org.junit.Assert.assertEquals
import org.junit.Test

class SpecialKeyMergeTest {

    private fun hexList(vararg codes: Int): List<String> =
        codes.map { String.format("0x%02X", it) }

    @Test
    fun mergeKeepsUnknownCodesInPlace() {
        // 0x11 为通用 Ctrl，无法反查 Android 键码，编辑时必须保留。
        val original = shortArrayOf(0x11, 0x41)
        val merged = mergeUnmappedKeyCodes(original, hexList(0xA2, 0x42))

        assertEquals(
            listOf("0x11", "0xA2", "0x42"),
            merged.map { SpecialKeyLabeler.windowsHex(it) }
        )
    }

    @Test
    fun mergeKeepsTrailingUnknownCodes() {
        val original = shortArrayOf(0x41, 0x11)
        val merged = mergeUnmappedKeyCodes(original, hexList(0x42))

        assertEquals(
            listOf("0x42", "0x11"),
            merged.map { SpecialKeyLabeler.windowsHex(it) }
        )
    }

    @Test
    fun mergeAppendsWhenNothingMappable() {
        val original = shortArrayOf(0x11)
        val merged = mergeUnmappedKeyCodes(original, hexList(0x41))

        assertEquals(
            listOf("0x11", "0x41"),
            merged.map { SpecialKeyLabeler.windowsHex(it) }
        )
    }

    @Test
    fun mergeReplacesEntireMappableChunk() {
        val original = shortArrayOf(0xA2, 0x41, 0x56)
        val merged = mergeUnmappedKeyCodes(original, hexList(0x42))

        assertEquals(
            listOf("0x42"),
            merged.map { SpecialKeyLabeler.windowsHex(it) }
        )
    }
}
