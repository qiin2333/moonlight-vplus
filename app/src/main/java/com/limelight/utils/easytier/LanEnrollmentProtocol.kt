package com.limelight.utils.easytier

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal object LanEnrollmentProtocol {
    internal const val MAX_RESPONSE_BYTES = 4096
    internal const val MAX_BACKUP_PEERS = 2

    data class Challenge(val challenge: String, val hostEphemeralPublicKey: String)
    data class Configuration(
        val networkName: String,
        val hostPublicKeyHex: String,
        val hostVirtualIpv4: String,
        val clientVirtualIpv4: String,
        val discoveryPeer: String,
        val httpPort: Int,
        val discoveryBackupPeers: List<String> = emptyList()
    )

    fun readResponse(stream: InputStream, contentLength: Long): String {
        require(contentLength <= MAX_RESPONSE_BYTES) { "Enrollment response too large" }
        val buffer = ByteArray(MAX_RESPONSE_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val read = stream.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
        require(size <= MAX_RESPONSE_BYTES) { "Enrollment response too large" }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buffer, 0, size)).toString()
        } catch (error: CharacterCodingException) {
            throw IllegalArgumentException("Invalid enrollment response encoding", error)
        }
    }

    fun challenge(json: String): Challenge {
        val fields = objectFields(json, setOf("version", "challenge", "host_ephemeral_public_key"))
        require(fields["version"] == "1") { "Unsupported enrollment version" }
        val challenge = fields.getValue("challenge")
        val key = fields.getValue("host_ephemeral_public_key")
        require(LanEnrollmentProof.decodeHex(challenge).any { it != 0.toByte() }) { "Invalid challenge" }
        require(LanEnrollmentProof.isUsablePublicKey(LanEnrollmentProof.decodeHex(key))) { "Invalid host key" }
        return Challenge(challenge, key)
    }

    fun configuration(json: String, backupPeers: List<String> = emptyList()): Configuration {
        val fields = objectFields(json, setOf("version", "network_name", "host_public_key", "host_virtual_ipv4",
            "client_virtual_ipv4", "discovery_peer", "http_port"))
        require(fields["version"] == "1") { "Unsupported enrollment version" }
        val name = fields.getValue("network_name")
        require(name.length in 1..128 && name.all { it.code in 0x21..0x7e }) { "Invalid network name" }
        val hostKey = fields.getValue("host_public_key")
        require(LanEnrollmentProof.isUsablePublicKey(LanEnrollmentProof.decodeHex(hostKey))) { "Invalid host key" }
        val host = fields.getValue("host_virtual_ipv4")
        val client = fields.getValue("client_virtual_ipv4")
        val hostIp = ipv4(host)
        val clientIp = ipv4(client)
        require(hostIp.take(3) == clientIp.take(3) && hostIp != clientIp) { "Invalid virtual subnet" }
        for (ip in listOf(hostIp, clientIp)) {
            require(ip[0] in 1..223 && ip[0] != 127 && ip[3] in 1..254) { "Invalid virtual address" }
        }
        val peer = fields.getValue("discovery_peer")
        require(backupPeers.size <= MAX_BACKUP_PEERS) { "Too many backup discovery peers" }
        val peers = listOf(discoveryUri(peer, allowTcp = false)) +
            backupPeers.map { discoveryUri(it, allowTcp = true) }
        require(peers.toSet().size == peers.size) { "Duplicate discovery peer" }
        val portText = fields.getValue("http_port")
        require(portText.matches(Regex("[1-9][0-9]{0,4}"))) { "Invalid host port" }
        val port = portText.toInt()
        // Sunshine uses base HTTP - 5 through RTSP + 21.
        require(port in 6..65514) { "Invalid host port" }
        return Configuration(name, hostKey, host, client, peer, port, backupPeers.toList())
    }

    private fun discoveryUri(peer: String, allowTcp: Boolean): URI {
        require(peer.length in 1..512 && peer.all { it.code in 0x21..0x7e }) { "Invalid discovery peer" }
        val uri = try { URI(peer) } catch (_: Exception) { throw IllegalArgumentException("Invalid discovery peer") }
        val supportedScheme = uri.scheme == "udp" || (allowTcp && uri.scheme == "tcp")
        require(supportedScheme && !uri.host.isNullOrBlank() && uri.port in 1..65535 &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.rawPath == null || uri.rawPath.isEmpty())) { "Invalid discovery peer" }
        return uri
    }

    internal fun ipv4(value: String): List<Int> {
        val parts = value.split('.')
        require(parts.size == 4) { "Invalid IPv4 address" }
        return parts.map { part ->
            require(part.matches(Regex("0|[1-9][0-9]{0,2}"))) { "Invalid IPv4 address" }
            part.toInt().also { require(it in 0..255) { "Invalid IPv4 address" } }
        }
    }

    private fun objectFields(json: String, required: Set<String>): Map<String, String> {
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_RESPONSE_BYTES) { "Enrollment response too large" }
        val values = linkedMapOf<String, String>()
        try {
            JsonReader(StringReader(json)).use { reader ->
                reader.strictness = Strictness.STRICT
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(key in required && !values.containsKey(key)) { "Invalid enrollment response" }
                    val expected = if (key == "version" || key == "http_port") JsonToken.NUMBER else JsonToken.STRING
                    require(reader.peek() == expected) { "Invalid enrollment response" }
                    values[key] = reader.nextString()
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT && values.keys == required) { "Invalid enrollment response" }
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid enrollment response", e)
        }
        return values
    }
}
