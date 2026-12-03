package com.limelight.utils.easytier

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanEnrollmentNetworkTest {
    @Test
    fun excludesNetworkBroadcastAndSelfAtActualPrefix() {
        val local = address("192.168.10.65")
        assertFalse(LanEnrollmentNetwork.isOnLink(local, address("192.168.10.64"), 26))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, address("192.168.10.127"), 26))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, local, 26))
        assertTrue(LanEnrollmentNetwork.isOnLink(local, address("192.168.10.126"), 26))
    }

    @Test
    fun zeroAnd255CanBeHostOctetsOnWiderSubnets() {
        val local = address("192.168.10.2")
        assertTrue(LanEnrollmentNetwork.isOnLink(local, address("192.168.10.255"), 23))
        assertTrue(LanEnrollmentNetwork.isOnLink(local, address("192.168.11.0"), 23))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, address("192.168.10.0"), 23))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, address("192.168.11.255"), 23))
    }

    @Test
    fun aPrefixChangeCanMoveThePairedHostOffLink() {
        val local = address("192.168.10.2")
        val host = address("192.168.10.65")
        assertTrue(LanEnrollmentNetwork.isOnLink(local, host, 24))
        assertFalse(LanEnrollmentNetwork.isOnLink(local, host, 26))
    }

    private fun address(value: String): Long =
        LanEnrollmentProtocol.ipv4(value).fold(0L) { result, part -> (result shl 8) or part.toLong() }
}
