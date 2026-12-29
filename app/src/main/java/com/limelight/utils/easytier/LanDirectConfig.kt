package com.limelight.utils.easytier

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import org.bouncycastle.util.encoders.Base64
import org.json.JSONArray
import org.json.JSONObject

/** A numeric match alone must preserve an explicitly configured manual route. */
internal fun ComputerDetails.isTemporaryDirectEndpoint(endpoint: RouteEndpoint): Boolean =
    endpoint.host == LanDirectConfig.LOOPBACK &&
        RouteEndpoint.fromLegacy(manualAddress) != endpoint &&
        savedRoutes.none { it.endpoint == endpoint && RouteSource.MANUAL in it.sources }

/** Build the only application forwards a locally enrolled Sunshine host needs. */
internal object LanDirectConfig {
    const val LOOPBACK = "127.0.0.3"
    const val HTTPS_OFFSET = -5
    private val instancePattern = Regex("vplus-lan-[a-f0-9-]{36}")

    fun trustedHostsFile(hostPublicKey: String, nowUnixSeconds: Long): String {
        val hostKey = Base64.decode(hostPublicKey)
        require(hostKey.size == 32 && LanEnrollmentProof.isUsablePublicKey(hostKey))
        val entry = JSONObject().put("pubkey", hostPublicKey).put("groups", JSONArray())
            .put("allow_relay", false).put("allowed_proxy_cidrs", JSONArray())
            .put("reusable", false).put("expiry_unix", 4102444800L).put("created_at_unix", nowUnixSeconds)
        return JSONObject().put(LanEnrollmentProof.encodeHex(hostKey), entry).toString(2)
    }

    fun render(
        instance: String,
        enrollment: LanEnrollmentRecord,
        privateKey: ByteArray,
        trustedHostsFile: String,
    ): String = render(instance, LanEnrollmentProtocol.Configuration(
        enrollment.networkName, enrollment.hostPublicKeyHex, enrollment.easytierPublicKeyHex, "",
        enrollment.hostVirtualIpv4, enrollment.clientVirtualIpv4, enrollment.discoveryPeers, enrollment.httpPort
    ), privateKey, trustedHostsFile, pairingOnly = false)

    fun renderInvitation(instance: String, config: LanEnrollmentProtocol.Configuration, file: String): String {
        val key = LanEnrollmentProof.decodeHex(config.clientPrivateKeyHex)
        return try {
            render(instance, config, key, file, pairingOnly = true)
        } finally {
            key.fill(0)
        }
    }

    private fun render(
        instance: String,
        enrollment: LanEnrollmentProtocol.Configuration,
        privateKey: ByteArray,
        trustedHostsFile: String,
        pairingOnly: Boolean,
    ): String {
        require(instancePattern.matches(instance))
        require(privateKey.size == 32 && privateKey.any { it != 0.toByte() })
        require(trustedHostsFile.isNotBlank())
        val host = LanEnrollmentProof.decodeHex(enrollment.hostPublicKeyHex)
        val client = LanEnrollmentProof.decodeHex(enrollment.clientPublicKeyHex)
        require(host.any { it != 0.toByte() } && client.any { it != 0.toByte() })
        val base = enrollment.httpPort
        require(base in 6..65514)
        return buildString {
            fun field(key: String, value: String) {
                require(value.none { it.code < 0x20 || it.code == 0x7f })
                appendLine("$key = ${EasyTierTomlCodec.tomlQuoted(value)}")
            }
            field("instance_name", instance)
            field("hostname", "VPlus")
            field("ipv4", "${enrollment.clientVirtualIpv4}/24")
            field("credential_file", trustedHostsFile)
            appendLine("dhcp = false")
            appendLine("listeners = [\"udp://0.0.0.0:0\", \"tcp://0.0.0.0:0\"]")
            appendLine("[network_identity]")
            field("network_name", enrollment.networkName)
            appendLine("[secure_mode]")
            appendLine("enabled = true")
            field("local_private_key", Base64.toBase64String(privateKey))
            field("local_public_key", Base64.toBase64String(client))
            // This is a discovery peer. The host key is checked by the
            // secured data connection, not by the peer's discovery address.
            for (peer in enrollment.discoveryPeers) {
                appendLine("[[peer]]")
                field("uri", peer)
            }
            val ports = if (pairingOnly) listOf("tcp" to listOf(HTTPS_OFFSET, 0))
                else listOf("tcp" to listOf(HTTPS_OFFSET, 0, 21), "udp" to listOf(9, 10, 11, 12))
            for ((protocol, offsets) in ports) {
                for (offset in offsets) {
                    val port = base + offset
                    appendLine("[[port_forward]]")
                    field("proto", protocol)
                    field("bind_addr", "$LOOPBACK:$port")
                    field("dst_addr", "${enrollment.hostVirtualIpv4}:$port")
                }
            }
            appendLine("[flags]")
            appendLine("no_tun = true")
            appendLine("p2p_only = true")
            appendLine("enable_encryption = true")
            appendLine("disable_relay_data = true")
            appendLine("bind_device = false")
            appendLine("disable_upnp = true")
            appendLine("latency_first = false")
            // Allow IPv6 peer transports alongside IPv4. The enrolled overlay stays IPv4.
            appendLine("enable_ipv6 = true")
            appendLine("enable_exit_node = false")
            appendLine("proxy_forward_by_system = false")
            appendLine("enable_kcp_proxy = false")
            appendLine("disable_kcp_input = true")
            appendLine("enable_quic_proxy = false")
            appendLine("disable_quic_input = true")
            appendLine("[experimental_strict_data]")
            appendLine("advertise_v1 = true")
            appendLine("require_v1 = true")
            appendLine("expected_peer_keys = [\"0:${enrollment.hostPublicKeyHex}\"]")
        }
    }
}
