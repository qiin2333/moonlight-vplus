package com.limelight.utils.easytier

import com.limelight.nvstream.http.ComputerDetails.AddressTuple
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tomlj.Toml

class EasyTierLocalForwardTest {
    private val config = EasyTierTomlCodec.build(EasyTierConfigUiState(
            networkName = "easytier", networkSecret = "secret", ipv4 = "10.255.0.6",
            peers = "tcp://public.example:11010", noVpn = true))

    @Test
    fun noVpnConfigRunsWithoutTunAndPrefersUdp() {
        val toml = Toml.parse(config)
        assertFalse(toml.hasErrors())
        assertTrue(toml.getBoolean("flags.no_tun") == true)
        assertEquals("udp", toml.getString("flags.default_protocol"))
        assertTrue(EasyTierLocalForward.isNoTun(config))
        assertTrue(EasyTierTomlCodec.parseConfig(config).noVpn)
        assertFalse(EasyTierLocalForward.isNoTun(EasyTierTomlCodec.build(EasyTierConfigUiState(ipv4 = "10.255.0.6"))))
    }

    @Test
    fun forwardsSunshinePortsOfHostsInTheNetworkOnly() {
        val plan = EasyTierLocalForward.plan(config, setOf(
                AddressTuple("10.255.0.15", 47989),
                AddressTuple("10.255.0.15", 50000),
                AddressTuple("10.255.0.6", 47989), // this phone
                AddressTuple("192.168.1.20", 47989), // the host's LAN address
                AddressTuple("10.255.1.15", 47989), // another subnet
        ))
        assertEquals(mapOf("10.255.0.15" to "127.77.0.15"), plan.forwarded)
        assertTrue(plan.covers(AddressTuple("10.255.0.15", 50000)))
        assertFalse(plan.covers(AddressTuple("192.168.1.20", 47989)))

        val toml = Toml.parse(plan.config)
        assertFalse(toml.hasErrors())
        assertTrue(toml.getBoolean("flags.no_tun") == true)
        val forwards = requireNotNull(toml.getArray("port_forward"))
        val rows = (0 until forwards.size()).map { index ->
            val forward = requireNotNull(forwards.getTable(index))
            Triple(forward.getString("proto"), forward.getString("bind_addr"), forward.getString("dst_addr"))
        }
        assertEquals(14, rows.size)
        for (base in listOf(47989, 50000)) {
            for (port in listOf(base - 5, base, base + 21)) {
                assertTrue(Triple("tcp", "127.77.0.15:$port", "10.255.0.15:$port") in rows)
            }
            for (port in base + 9..base + 12) {
                assertTrue(Triple("udp", "127.77.0.15:$port", "10.255.0.15:$port") in rows)
            }
        }
    }

    @Test
    fun hostsSharingALoopbackAddressAreNotBothForwarded() {
        // The panel writes /24; a hand-edited config can use a wider subnet.
        val wide = config.replace("10.255.0.6/24", "10.1.0.6/8")
        val plan = EasyTierLocalForward.plan(wide, setOf(
                AddressTuple("10.1.0.15", 47989),
                AddressTuple("10.2.0.15", 47989),
        ))
        assertEquals(mapOf("10.1.0.15" to "127.77.0.15"), plan.forwarded)
        val forwards = requireNotNull(Toml.parse(plan.config).getArray("port_forward"))
        assertEquals(7, forwards.size())
    }

    @Test
    fun noHostsInTheNetworkKeepsTheConfig() {
        val plan = EasyTierLocalForward.plan(config, setOf(AddressTuple("192.168.1.20", 47989)))
        assertTrue(plan.forwarded.isEmpty())
        assertEquals(config.trimEnd(), plan.config.trimEnd())
    }

    @Test
    fun hostsAreNotTranslatedWhileTheNetworkIsOff() {
        EasyTierLocalForward.deactivate()
        val host = AddressTuple("10.255.0.15", 47989)
        assertEquals(host, EasyTierLocalForward.translate(host))
    }
}
