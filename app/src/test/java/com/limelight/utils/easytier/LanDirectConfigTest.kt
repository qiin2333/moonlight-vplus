package com.limelight.utils.easytier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tomlj.Toml

class LanDirectConfigTest {
    @Test
    fun customGameStreamBasePortKeepsAllForwardsInsideAuthenticatedOverlay() {
        val hostKey = "85".repeat(32)
        val discoveryPeers = listOf("udp://discovery.example:11010", "tcp://discovery.example:11010", "udp://backup.example:11010")
        val record = LanEnrollmentRecord(
            "test-host", "01".repeat(32), "02".repeat(32), "25".repeat(32), "26".repeat(32),
            "lan-test", hostKey, "100.79.12.1", "100.79.12.3",
            discoveryPeers, 51000, "test-store", "test-key"
        )
        val credentialPath = "/private/test-\"credential\\file.json"
        val toml = Toml.parse(LanDirectConfig.render(
            "vplus-lan-00000000-0000-4000-8000-000000000000", record,
            ByteArray(32) { 7 }, credentialPath
        ))
        assertFalse(toml.hasErrors())
        assertEquals(credentialPath, toml.getString("credential_file"))
        assertTrue(toml.getBoolean("flags.enable_ipv6") == true)
        assertEquals("100.79.12.3/24", toml.getString("ipv4"))
        assertEquals(listOf("udp://0.0.0.0:0", "tcp://0.0.0.0:0"), toml.getArray("listeners")?.toList())
        assertTrue(toml.getBoolean("flags.no_tun") == true)
        assertTrue(toml.getBoolean("flags.p2p_only") == true)
        assertTrue(toml.getBoolean("flags.disable_relay_data") == true)
        assertTrue(toml.getBoolean("experimental_strict_data.require_v1") == true)
        assertTrue(toml.getBoolean("experimental_strict_data.advertise_v1") == true)
        assertEquals(listOf("0:$hostKey"), toml.getArray("experimental_strict_data.expected_peer_keys")?.toList())
        assertNull(toml.get("network_identity.network_secret"))
        val discovery = requireNotNull(toml.getArray("peer"))
        val configuredPeers = (0 until discovery.size()).map { index ->
            val peer = requireNotNull(discovery.getTable(index))
            assertNull(peer.get("peer_public_key"))
            peer.getString("uri")
        }
        assertEquals(discoveryPeers, configuredPeers)
        val forwards = requireNotNull(toml.getArray("port_forward"))
        val forwardedPorts = (0 until forwards.size()).map { index ->
            val forward = requireNotNull(forwards.getTable(index))
            val bind = requireNotNull(forward.getString("bind_addr"))
            val port = bind.substringAfter(':').toInt()
            assertEquals("127.0.0.3:$port", bind)
            assertEquals("100.79.12.1:$port", forward.getString("dst_addr"))
            forward.getString("proto") to port
        }
        assertEquals(listOf("tcp" to 50995, "tcp" to 51000, "tcp" to 51021,
            "udp" to 51009, "udp" to 51010, "udp" to 51011, "udp" to 51012), forwardedPorts)
    }
}
