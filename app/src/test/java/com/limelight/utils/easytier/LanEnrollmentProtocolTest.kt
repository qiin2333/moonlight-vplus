package com.limelight.utils.easytier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.InputStream

class LanEnrollmentProtocolTest {
    private val hostKey = "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a"
    private val challenge = "12".repeat(32)
    private val challengeJson = """{"version":1,"challenge":"$challenge","host_ephemeral_public_key":"$hostKey"}"""
    private val config = """{"version":1,"network_name":"remote-123","host_public_key":"$hostKey","host_virtual_ipv4":"100.100.10.1","client_virtual_ipv4":"100.100.10.2","discovery_peer":"udp://discovery.example:11010","http_port":47989}"""

    @Test
    fun acceptsCanonicalChallengeAndConfiguration() {
        assertEquals(challenge, LanEnrollmentProtocol.challenge(challengeJson).challenge)
        val parsed = LanEnrollmentProtocol.configuration(config)
        assertEquals(47989, parsed.httpPort)
        assertEquals("100.100.10.2", parsed.clientVirtualIpv4)
        assertEquals(hostKey, parsed.hostPublicKeyHex)
        assertEquals(emptyList<String>(), parsed.discoveryBackupPeers)
    }

    @Test
    fun acceptsTwoOrderedBackupDiscoveryPeersWithoutChangingPrimary() {
        val backups = listOf("tcp://discovery.example:11010", "udp://[2001:db8::1]:11011")
        val parsed = LanEnrollmentProtocol.configuration(config, backups)
        assertEquals("udp://discovery.example:11010", parsed.discoveryPeer)
        assertEquals(backups, parsed.discoveryBackupPeers)
    }

    @Test
    fun rejectsInvalidOrDuplicateBackupDiscoveryPeers() {
        val backup = "udp://other.example:11010"
        val invalid = listOf(
            listOf(backup, "udp://second.example:11010", "udp://third.example:11010"),
            listOf(backup, backup),
            listOf("udp://DISCOVERY.example:11010"),
            listOf("wss://other.example:11010"),
            listOf("tcp://other.example:11010/path"),
            listOf("udp://other.example:11010/path"),
            listOf("udp://other.example:11010?a=b"),
            listOf("udp://user@other.example:11010"),
            listOf("udp://other.example:65536"),
            listOf("udp://" + "a".repeat(512) + ":11010")
        )
        for (peers in invalid) assertThrows(IllegalArgumentException::class.java) {
            LanEnrollmentProtocol.configuration(config, peers)
        }
    }

    @Test
    fun distinguishesMalformedPayloadsFromReadFailures() {
        val valid = challengeJson.toByteArray()
        assertEquals(challengeJson, LanEnrollmentProtocol.readResponse(valid.inputStream(), valid.size.toLong()))
        val oversized = ByteArray(LanEnrollmentProtocol.MAX_RESPONSE_BYTES + 1)
        assertThrows(IllegalArgumentException::class.java) {
            LanEnrollmentProtocol.readResponse(oversized.inputStream(), oversized.size.toLong())
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanEnrollmentProtocol.readResponse(oversized.inputStream(), -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanEnrollmentProtocol.readResponse(byteArrayOf(0xc3.toByte(), 0x28).inputStream(), -1)
        }
        val disconnected = object : InputStream() {
            override fun read(): Int = throw IOException("Connection lost")
        }
        assertThrows(IOException::class.java) {
            LanEnrollmentProtocol.readResponse(disconnected, -1)
        }
    }

    @Test
    fun rejectsAmbiguousOrOutOfRangeResponse() {
        val invalid = listOf(
            config.replace("\"version\":1", "\"version\":2"),
            config.replace("\"version\":1", "\"version\":1,\"version\":1"),
            config.replace("\"version\":1", "\"version\":\"1\""),
            config.replace("\"http_port\":47989", "\"http_port\":65515"),
            config.replace("\"http_port\":47989", "\"http_port\":5"),
            config.replace("100.100.10.2", "100.100.11.2"),
            config.replace("100.100.10.2", "100.100.10.1"),
            config.replace("100.100.10.2", "100.100.10.255"),
            config.replace("100.100.10.2", "100.100.010.2"),
            config.replace("udp://discovery.example:11010", "udp://discovery.example:11010/path"),
            config.replace("udp://discovery.example:11010", "tcp://discovery.example:11010"),
            config.replace(hostKey, "00".repeat(32)),
            config.replace(hostKey, hostKey.uppercase()),
            config.dropLast(1) + ",\"discovery_peers\":[]}",
            config.dropLast(1) + ",\"extra\":true}",
            config + "{}"
        )
        for (text in invalid) assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.configuration(text) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.challenge(challengeJson.replace(challenge, "00".repeat(32))) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.configuration(" ".repeat(5000)) }
    }
}
