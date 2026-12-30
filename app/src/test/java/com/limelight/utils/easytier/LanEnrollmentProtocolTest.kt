package com.limelight.utils.easytier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.InputStream

class LanEnrollmentProtocolTest {
    @Test
    fun onlyExplicitRevocationOnGoneClearsRemoteAccess() {
        val revoked = """{"error":"enrollment_revoked"}"""
        assertEquals(true, LanEnrollmentProtocol.isRevokedRefresh(410, revoked))
        for (status in listOf(200, 401, 403, 404, 409, 500, 503)) {
            assertEquals(false, LanEnrollmentProtocol.isRevokedRefresh(status, revoked))
        }
        for (body in listOf("", "gone", "{}", """{"error":"enrollment_rejected"}""",
                """{"error":"enrollment_revoked","error":"temporary"}""", revoked + "x")) {
            assertEquals(false, LanEnrollmentProtocol.isRevokedRefresh(410, body))
        }
    }

    private val hostKey = "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a"
    private val clientPair = EasyTierDeviceKey.generate()
    private val clientKey = LanEnrollmentProof.encodeHex(clientPair.publicKey)
    private val clientPrivateKey = LanEnrollmentProof.encodeHex(clientPair.privateKey)
    private val challenge = "12".repeat(32)
    private val challengeJson = """{"version":1,"peer_list_version":1,"challenge":"$challenge","host_ephemeral_public_key":"$hostKey"}"""
    private val singlePeer = listOf("udp://discovery.example:11010")
    private val singlePeerText = "\"discovery_peers\":[\"udp://discovery.example:11010\"]"

    private fun configuration(peers: List<String> = singlePeer) =
        """{"version":1,"network_name":"remote-123","host_public_key":"$hostKey","client_public_key":"$clientKey","client_private_key":"$clientPrivateKey","host_virtual_ipv4":"100.100.10.1","client_virtual_ipv4":"100.100.10.2","discovery_peers":${peers.joinToString(",", "[", "]") { "\"$it\"" }},"http_port":47989}"""

    @Test
    fun invitationCarriesOnlyACompleteShortLivedConfiguration() {
        val uuid = "95163c23-f57d-45be-ad0d-23f313890f5a"
        val envelope = """{"host_uuid":"$uuid","expires_at":1300,"config":${configuration()}}"""
        fun link(text: String) = LanEnrollmentProtocol.INVITE_PREFIX +
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
        assertThrows(LanEnrollmentProtocol.ExpiredInvitation::class.java) {
            LanEnrollmentProtocol.invitation(link(envelope), 1300)
        }
        assertThrows(LanEnrollmentProtocol.InvitationClockSkew::class.java) {
            LanEnrollmentProtocol.invitation(link(envelope), 969)
        }
        assertEquals(uuid, LanEnrollmentProtocol.invitation(link(envelope), 970).uuid)
        val invite = LanEnrollmentProtocol.invitation(link(envelope), 1000)
        assertEquals(uuid, invite.uuid)
        assertEquals(1300L, invite.expiresAt)
        assertEquals(clientKey, invite.config.clientPublicKeyHex)
        val toml = org.tomlj.Toml.parse(LanDirectConfig.renderInvitation(
            "vplus-lan-00000000-0000-4000-8000-000000000000", invite.config, "/private/host.json"
        ))
        assertEquals(false, toml.hasErrors())
        val ports = requireNotNull(toml.getArray("port_forward"))
        assertEquals(2, ports.size())
        for ((index, port) in listOf(47984, 47989).withIndex()) {
            val forward = requireNotNull(ports.getTable(index))
            assertEquals("tcp", forward.getString("proto"))
            assertEquals("127.0.0.3:$port", forward.getString("bind_addr"))
            assertEquals("100.100.10.1:$port", forward.getString("dst_addr"))
        }
        assertEquals(true, toml.getBoolean("flags.no_tun"))
        assertEquals(true, toml.getBoolean("experimental_strict_data.require_v1"))
        assertEquals(listOf("0:$hostKey"), toml.getArray("experimental_strict_data.expected_peer_keys")?.toList())
        for (bad in listOf(
            envelope.replace(uuid, "not-a-host"),
            envelope.replaceFirst("1300", "1000"),
            envelope.replaceFirst("1300", "1400"),
            envelope.replaceFirst("1300", """1300,"expires_at":1299"""),
            envelope.replace(clientPrivateKey, ""),
            envelope.replace(clientPrivateKey, "00".repeat(32)),
            envelope.replaceFirst("{", """{"pin":"1234","network_secret":"secret","""),
            envelope.replace("100.100.10.1", "100.100.10.5"),
            envelope + "{}"
        )) {
            assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.invitation(link(bad), 1000) }
        }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.invitation("moonlight://pair?pin=1234", 1000) }
    }

    @Test
    fun acceptsCanonicalChallengeAndConfiguration() {
        assertEquals(challenge, LanEnrollmentProtocol.challenge(challengeJson).challenge)
        val parsed = LanEnrollmentProtocol.configuration(configuration())
        assertEquals(47989, parsed.httpPort)
        assertEquals("100.100.10.2", parsed.clientVirtualIpv4)
        assertEquals(hostKey, parsed.hostPublicKeyHex)
        assertEquals(clientKey, parsed.clientPublicKeyHex)
        assertEquals(clientPrivateKey, parsed.clientPrivateKeyHex)
        assertEquals(singlePeer, parsed.discoveryPeers)
    }

    @Test
    fun keepsTheHostOrderOfOneToThreeDiscoveryPeers() {
        val ordered = listOf("udp://discovery.example:11010", "tcp://discovery.example:11010", "udp://[2001:db8::1]:11011")
        assertEquals(ordered, LanEnrollmentProtocol.configuration(configuration(ordered)).discoveryPeers)
        // A host whose only bound node listens on TCP is still a valid list.
        assertEquals(listOf("tcp://discovery.example:11010"),
            LanEnrollmentProtocol.configuration(configuration(listOf("tcp://discovery.example:11010"))).discoveryPeers)
    }

    @Test
    fun refusesAChallengeFromAHostWithoutThePeerListVersion() {
        val earlier = """{"version":1,"challenge":"$challenge","host_ephemeral_public_key":"$hostKey"}"""
        for (text in listOf(earlier, challengeJson.replace("\"peer_list_version\":1", "\"peer_list_version\":2"),
            challengeJson.replace("\"peer_list_version\":1", "\"peer_list_version\":\"1\""),
            challengeJson.replace("\"version\":1", "\"version\":2"))) {
            assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProtocol.challenge(text) }
        }
    }

    @Test
    fun rejectsInvalidDuplicateOrOversizedDiscoveryPeerLists() {
        val other = "udp://other.example:11010"
        val invalid = listOf(
            emptyList(),
            List(LanEnrollmentProtocol.MAX_DISCOVERY_PEERS + 1) { "udp://node$it.example:11010" },
            listOf(other, other),
            // The same host in another case is the same peer.
            listOf(singlePeer[0], "udp://DISCOVERY.example:11010"),
            listOf("wss://other.example:11010"),
            listOf("tcp://other.example:11010/path"),
            listOf("udp://other.example:11010/path"),
            listOf("udp://other.example:11010?a=b"),
            listOf("udp://user@other.example:11010"),
            listOf("udp://other.example:65536"),
            listOf("udp://" + "a".repeat(512) + ":11010"),
            listOf(singlePeer[0], ""),
        )
        for (peers in invalid) assertThrows(IllegalArgumentException::class.java) {
            LanEnrollmentProtocol.configuration(configuration(peers))
        }
        // A list is the only accepted shape for the peers.
        assertThrows(IllegalArgumentException::class.java) {
            LanEnrollmentProtocol.configuration(configuration().replace(singlePeerText, "\"discovery_peers\":\"udp://discovery.example:11010\""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanEnrollmentProtocol.configuration(configuration().replace(singlePeerText, "\"discovery_peers\":[47989]"))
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
        val config = configuration()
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
            // The single-peer field of an earlier host is not accepted.
            config.replace(singlePeerText, "\"discovery_peer\":\"udp://discovery.example:11010\""),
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
