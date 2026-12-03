package com.limelight.utils.easytier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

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
            config.dropLast(1) + ",\"extra\":true}",
            config + "{}"
        )
        for (text in invalid) assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.configuration(text) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.challenge(challengeJson.replace(challenge, "00".repeat(32))) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.configuration(" ".repeat(5000)) }
    }
}
