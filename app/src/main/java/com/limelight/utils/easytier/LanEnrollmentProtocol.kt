package com.limelight.utils.easytier

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.bouncycastle.util.encoders.Base64
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal object LanEnrollmentProtocol {
    internal const val MAX_RESPONSE_BYTES = 4096
    internal const val MAX_DISCOVERY_PEERS = 3
    private val numberKeys = setOf("version", "peer_list_version", "http_port")

    data class Challenge(val challenge: String, val hostEphemeralPublicKey: String)

    /** `discoveryPeers` keeps the host's order: the first entry is primary, the rest are backups. */
    data class Configuration(
        val networkName: String,
        val hostPublicKeyHex: String,
        val clientPublicKeyHex: String,
        val clientPrivateKeyHex: String,
        val hostVirtualIpv4: String,
        val clientVirtualIpv4: String,
        val discoveryPeers: List<String>,
        val httpPort: Int,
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
        val (fields, _) = parseObject(json) {
            objectFields(it, setOf("version", "peer_list_version", "challenge", "host_ephemeral_public_key"))
        }
        // A host without the list version is refused before this device sends any proof.
        require(fields["version"] == "1" && fields["peer_list_version"] == "1") { "Unsupported enrollment version" }
        val challenge = fields.getValue("challenge")
        val key = fields.getValue("host_ephemeral_public_key")
        require(LanEnrollmentProof.decodeHex(challenge).any { it != 0.toByte() }) { "Invalid challenge" }
        require(LanEnrollmentProof.isUsablePublicKey(LanEnrollmentProof.decodeHex(key))) { "Invalid host key" }
        return Challenge(challenge, key)
    }

    fun isRevokedRefresh(status: Int, body: String): Boolean {
        if (status != 410) return false
        return try {
            parseObject(body) { reader ->
                reader.beginObject()
                val revoked = reader.nextName() == "error" && reader.nextString() == "enrollment_revoked"
                reader.endObject()
                revoked
            }
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    class ExpiredInvitation : IllegalArgumentException("Invitation expired")
    class InvitationClockSkew : IllegalArgumentException("Invitation expiry too far in the future")

    const val MAX_INVITE_LENGTH = 5600
    const val INVITE_PREFIX = "moonlight://remote-connect#"

    class Invitation(val uuid: String, val expiresAt: Long, val config: Configuration)

    fun invitation(link: String, nowSeconds: Long): Invitation {
        require(link.startsWith(INVITE_PREFIX) && link.length <= MAX_INVITE_LENGTH)
        val encoded = link.substring(INVITE_PREFIX.length)
        require(encoded.matches(Regex("[a-zA-Z0-9_-]+")))
        val standard = encoded.replace('-', '+').replace('_', '/')
        val bytes = Base64.decode(standard.padEnd((standard.length + 3) / 4 * 4, '='))
        val json = try {
            readResponse(bytes.inputStream(), bytes.size.toLong())
        } finally {
            bytes.fill(0)
        }
        return parseObject(json) { reader ->
            var uuid: String? = null
            var expires: Long? = null
            var config: Configuration? = null
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "host_uuid" -> {
                        require(uuid == null && reader.peek() == JsonToken.STRING)
                        uuid = reader.nextString()
                        require(uuid.matches(Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")))
                    }
                    "expires_at" -> {
                        require(expires == null && reader.peek() == JsonToken.NUMBER)
                        expires = reader.nextString().toLong()
                        if (expires <= nowSeconds) throw ExpiredInvitation()
                        if (expires > nowSeconds + 330) throw InvitationClockSkew()
                    }
                    "config" -> {
                        require(config == null)
                        config = configuration(reader)
                        require(config.clientPrivateKeyHex.isNotEmpty() && config.hostVirtualIpv4.endsWith(".1"))
                    }
                    else -> throw IllegalArgumentException("Unknown invitation field")
                }
            }
            reader.endObject()
            Invitation(requireNotNull(uuid), requireNotNull(expires), requireNotNull(config))
        }
    }

    fun configuration(json: String): Configuration = parseObject(json, ::configuration)

    private fun configuration(reader: JsonReader): Configuration {
        val (fields, peers) = objectFields(reader, setOf("version", "network_name", "host_public_key", "client_public_key",
            "client_private_key", "host_virtual_ipv4", "client_virtual_ipv4", "discovery_peers", "http_port"),
            listKey = "discovery_peers")
        require(fields["version"] == "1") { "Unsupported enrollment version" }
        val name = fields.getValue("network_name")
        require(name.length in 1..128 && name.all { it.code in 0x21..0x7e }) { "Invalid network name" }
        val hostKey = fields.getValue("host_public_key")
        require(LanEnrollmentProof.isUsablePublicKey(LanEnrollmentProof.decodeHex(hostKey))) { "Invalid host key" }
        val clientKey = fields.getValue("client_public_key")
        require(LanEnrollmentProof.isUsablePublicKey(LanEnrollmentProof.decodeHex(clientKey))) { "Invalid client key" }
        val clientPrivateKey = fields.getValue("client_private_key")
        if (clientPrivateKey.isNotEmpty()) {
            val privateBytes = LanEnrollmentProof.decodeHex(clientPrivateKey)
            try {
                require(EasyTierDeviceKey.matches(privateBytes, LanEnrollmentProof.decodeHex(clientKey))) { "Invalid client private key" }
            } finally {
                privateBytes.fill(0)
            }
        }
        val host = fields.getValue("host_virtual_ipv4")
        val client = fields.getValue("client_virtual_ipv4")
        val hostIp = ipv4(host)
        val clientIp = ipv4(client)
        require(hostIp.take(3) == clientIp.take(3) && hostIp != clientIp) { "Invalid virtual subnet" }
        for (ip in listOf(hostIp, clientIp)) {
            require(ip[0] in 1..223 && ip[0] != 127 && ip[3] in 1..254) { "Invalid virtual address" }
        }
        require(peers.size in 1..MAX_DISCOVERY_PEERS) { "Invalid discovery peer count" }
        val uris = peers.map { discoveryUri(it) }
        require(uris.toSet().size == uris.size) { "Duplicate discovery peer" }
        val portText = fields.getValue("http_port")
        require(portText.matches(Regex("[1-9][0-9]{0,4}"))) { "Invalid host port" }
        val port = portText.toInt()
        // Sunshine uses base HTTP - 5 through RTSP + 21.
        require(port in 6..65514) { "Invalid host port" }
        return Configuration(name, hostKey, clientKey, clientPrivateKey, host, client, peers, port)
    }

    private fun discoveryUri(peer: String): URI {
        require(peer.length in 1..512 && peer.all { it.code in 0x21..0x7e }) { "Invalid discovery peer" }
        val uri = try { URI(peer) } catch (_: Exception) { throw IllegalArgumentException("Invalid discovery peer") }
        val supportedScheme = uri.scheme == "udp" || uri.scheme == "tcp"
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

    /** The scalar fields of one strict object and, for `listKey`, the strings of its array. */
    private fun objectFields(reader: JsonReader, required: Set<String>, listKey: String? = null): Pair<Map<String, String>, List<String>> {
        val values = linkedMapOf<String, String>()
        val list = mutableListOf<String>()
        var listRead = false
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(key in required && key !in values && (key != listKey || !listRead)) { "Invalid enrollment response" }
            if (key == listKey) {
                listRead = true
                reader.beginArray()
                while (reader.hasNext()) {
                    require(reader.peek() == JsonToken.STRING) { "Invalid enrollment response" }
                    list += reader.nextString()
                }
                reader.endArray()
            } else {
                val expected = if (key in numberKeys) JsonToken.NUMBER else JsonToken.STRING
                require(reader.peek() == expected) { "Invalid enrollment response" }
                values[key] = reader.nextString()
            }
        }
        reader.endObject()
        val present = values.keys + if (listRead) setOfNotNull(listKey) else emptySet()
        require(present == required) { "Invalid enrollment response" }
        return values to list
    }

    private fun <T> parseObject(json: String, read: (JsonReader) -> T): T {
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_RESPONSE_BYTES) { "Enrollment response too large" }
        try {
            JsonReader(StringReader(json)).use { reader ->
                reader.strictness = Strictness.STRICT
                val result = read(reader)
                require(reader.peek() == JsonToken.END_DOCUMENT)
                return result
            }
        } catch (expired: ExpiredInvitation) {
            throw expired
        } catch (skew: InvitationClockSkew) {
            throw skew
        } catch (_: Exception) {
            // Parser diagnostics may contain a fragment of a private key.
            throw IllegalArgumentException("Invalid enrollment response")
        }
    }
}
