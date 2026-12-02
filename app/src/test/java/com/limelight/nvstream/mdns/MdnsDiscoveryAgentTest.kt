package com.limelight.nvstream.mdns

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MdnsDiscoveryAgentTest {
    @Test fun unsupportedScopedAddressDoesNotHideUsableAddressesInTheSameAnnouncement() {
        val hosts = mutableListOf<MdnsComputer>()
        val listener = object : MdnsDiscoveryListener {
            override fun notifyComputerAdded(computer: MdnsComputer) { hosts.add(computer) }
            override fun notifyDiscoveryFailure(e: Exception) { throw e }
        }
        val agent = object : MdnsDiscoveryAgent(listener) {
            override fun startDiscovery(discoveryIntervalMs: Int) {}
            override fun stopDiscovery() {}
            fun report(v4: Array<Inet4Address>, vararg v6: Inet6Address) =
                reportNewComputer("host", 47989, v4, arrayOf(*v6))
        }
        val scoped = Inet6Address.getByAddress(null, InetAddress.getByName("fe80::1").address, 7)
        agent.report(emptyArray(), scoped)
        assertTrue(hosts.isEmpty())

        val ula = InetAddress.getByName("fd00::12") as Inet6Address
        agent.report(emptyArray(), scoped, ula)
        assertEquals(ula, hosts.single().getLocalAddress())

        val v4 = InetAddress.getByName("192.168.1.12") as Inet4Address
        agent.report(arrayOf(v4), scoped)
        assertEquals(v4, hosts.last().getLocalAddress())
    }
}
