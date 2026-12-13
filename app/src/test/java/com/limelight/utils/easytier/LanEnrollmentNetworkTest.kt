package com.limelight.utils.easytier

import com.limelight.utils.easytier.LanEnrollmentNetwork.ipv4Number
import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanEnrollmentNetworkTest {
    @Test
    fun excludesNetworkBroadcastAndSelfAtActualPrefix() {
        val local = ipv4Number("192.168.10.65")
        assertFalse(LanEnrollmentNetwork.isOnLink(local, ipv4Number("192.168.10.64"), 26))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, ipv4Number("192.168.10.127"), 26))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, local, 26))
        assertTrue(LanEnrollmentNetwork.isOnLink(local, ipv4Number("192.168.10.126"), 26))
    }

    @Test
    fun zeroAnd255CanBeHostOctetsOnWiderSubnets() {
        val local = ipv4Number("192.168.10.2")
        assertTrue(LanEnrollmentNetwork.isOnLink(local, ipv4Number("192.168.10.255"), 23))
        assertTrue(LanEnrollmentNetwork.isOnLink(local, ipv4Number("192.168.11.0"), 23))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, ipv4Number("192.168.10.0"), 23))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, ipv4Number("192.168.11.255"), 23))
    }

    @Test
    fun aPrefixChangeCanMoveThePairedHostOffLink() {
        val local = ipv4Number("192.168.10.2")
        val host = ipv4Number("192.168.10.65")
        assertTrue(LanEnrollmentNetwork.isOnLink(local, host, 24))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, host, 26))
    }

    @Test
    fun overlayOverlapUsesTheWiderPrefixAndUnsignedOctets() {
        val address = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 10, 65)) as Inet4Address
        val local = ipv4Number(address)
        val overlay = ipv4Number("192.168.11.1")
        assertEquals(0xc0a80a41L, local)
        assertTrue(LanEnrollmentNetwork.overlaps(local, 23, overlay, 24))
        assertFalse(LanEnrollmentNetwork.overlaps(local, 24, overlay, 24))
        assertTrue(LanEnrollmentNetwork.overlaps(local, 0, overlay, 24))
    }
}
