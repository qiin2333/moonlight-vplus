package com.limelight.nvstream.wol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WolMacTest {
    private val manual = "02:11:22:33:44:AB"
    private val reported = "00:11:22:33:44:55"

    @Test fun normalizeInput() {
        for (value in listOf(manual, " 02-11-22-33-44-ab ", "0211223344ab")) {
            assertEquals(manual, WolMac.normalize(value))
        }
    }

    @Test fun rejectMalformedAndNonHostAddresses() {
        for (value in listOf(null, "", "00:00:00:00:00:00", "FFFFFFFFFFFF", "01:22:33:44:55:66",
            "02:11-22:33:44:55", "02:11:22:33:4455", "0211223344", "0211223344GG")) {
            assertNull(value, WolMac.normalize(value))
        }
    }

    @Test fun overrideWorksWithoutDiscoveryAndResetUsesLatestReportedAddress() {
        assertEquals(manual, WolMac.resolve(manual, null))
        assertEquals(manual, WolMac.resolve(manual, reported))
        assertEquals(reported, WolMac.resolve(null, reported))
        assertNull(WolMac.resolve(null, "00:00:00:00:00:00"))
    }

    @Test fun savingTheReportedMacKeepsAutomaticUpdates() {
        val entered = requireNotNull(WolMac.normalize("00-11-22-33-44-55"))
        val override = WolMac.overrideFor(entered, reported)
        assertNull(override)
        assertEquals(manual, WolMac.resolve(override, manual))
        assertEquals(manual, WolMac.overrideFor(manual, reported))
        assertEquals(manual, WolMac.overrideFor(manual, null))
    }

    @Test fun packetContainsSyncBytesAndSixteenCopiesOfSelectedAddress() {
        val packet = WolMac.payload(requireNotNull(WolMac.resolve(manual, reported)))
        assertEquals(102, packet.size)
        assertArrayEquals(ByteArray(6) { -1 }, packet.copyOfRange(0, 6))
        val expected = byteArrayOf(2, 17, 34, 51, 68, 0xab.toByte())
        repeat(16) { i ->
            val start = 6 + i * 6
            assertArrayEquals(expected, packet.copyOfRange(start, start + 6))
        }
    }
}
