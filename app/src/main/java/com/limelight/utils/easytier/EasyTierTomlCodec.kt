package com.limelight.utils.easytier

import org.bouncycastle.util.encoders.Base64

internal data class EasyTierConfigUiState(
        val networkName: String = "",
        val networkSecret: String = "",
        val ipv4: String = "",
        val listeners: String = "",
        val peers: String = "",
        val peerPublicKeys: Map<PeerAddress, String> = emptyMap(),
        val pinsToConfirm: Set<String> = emptySet(),
        val useSmoltcp: Boolean = false,
        val latencyFirst: Boolean = false,
        val disableP2p: Boolean = false,
        val privateMode: Boolean = false,
        val disableIpv6: Boolean = false,
        val enableKcpProxy: Boolean = false,
        val disableKcpInput: Boolean = false,
        val enableQuicProxy: Boolean = false,
        val disableQuicInput: Boolean = false,
        val proxyForwardBySystem: Boolean = false,
        val disableEncryption: Boolean = false,
        val secureMode: EasyTierSecureModeConfig = EasyTierSecureModeConfig(),
        val disableUdpHolePunching: Boolean = false,
        val disableSymHolePunching: Boolean = false,
        val autoStart: Boolean = false,
        val quickTile: Boolean = false
) {
    fun withStoredIdentity(stored: EasyTierSecureModeConfig): EasyTierConfigUiState {
        if (stored.localPrivateKey.isBlank() || stored.localPrivateKey == secureMode.localPrivateKey) return this
        return copy(secureMode = stored.copy(enabled = secureMode.enabled))
    }

    fun withPeers(text: String): EasyTierConfigUiState {
        val before = peers.peerAddresses().groupingBy { it.uri }.eachCount()
        val after = text.peerAddresses().groupingBy { it.uri }.eachCount()
        val ambiguous = peerPublicKeys.keys.map { it.uri }.filterTo(mutableSetOf()) { uri ->
            before[uri] != after[uri] && maxOf(before[uri] ?: 0, after[uri] ?: 0) > 1
        }
        return copy(peers = text, peerPublicKeys = peerPublicKeys.filterKeys { it.uri !in ambiguous },
                pinsToConfirm = pinsToConfirm + ambiguous)
    }

    fun withoutRemovedPeers(): EasyTierConfigUiState {
        val addresses = peers.peerAddresses().toSet()
        return copy(peerPublicKeys = peerPublicKeys.filterKeys { it in addresses },
                pinsToConfirm = pinsToConfirm.intersect(addresses.map { it.uri }.toSet()))
    }
}

internal data class PeerAddress(val uri: String, val occurrence: Int = 0)

internal fun String.peerAddresses(): List<PeerAddress> =
        peerAddresses(lines().map { it.trim() }.filter { it.isNotEmpty() })

private fun peerAddresses(uris: List<String>): List<PeerAddress> {
    val occurrences = mutableMapOf<String, Int>()
    return uris.map { uri ->
        val index = occurrences[uri] ?: 0
        occurrences[uri] = index + 1
        PeerAddress(uri, index)
    }
}

internal data class EasyTierSecureModeConfig(
        val enabled: Boolean = false,
        val localPrivateKey: String = "",
        val localPublicKey: String = ""
) {
    override fun toString(): String =
            "EasyTierSecureModeConfig(enabled=$enabled, localPrivateKey=<redacted>, localPublicKey=$localPublicKey)"

    fun hasInvalidPrivateKey(): Boolean {
        if (localPrivateKey.isBlank()) return false
        val decoded = try {
            Base64.decode(localPrivateKey)
        } catch (_: Exception) {
            return true
        }
        val invalid = decoded.size != EasyTierDeviceKey.KEY_BYTES
        decoded.fill(0)
        return invalid
    }

    fun withEnabled(enabled: Boolean): EasyTierSecureModeConfig {
        if (!enabled) return copy(enabled = false)

        if (localPrivateKey.isNotBlank()) {
            val privateKey = Base64.decode(localPrivateKey)
            try {
                return copy(
                        enabled = true,
                        localPrivateKey = Base64.toBase64String(privateKey),
                        localPublicKey = Base64.toBase64String(EasyTierDeviceKey.derivePublicKey(privateKey))
                )
            } finally {
                privateKey.fill(0)
            }
        }

        return EasyTierDeviceKey.generate().use { keyPair ->
            copy(
                    enabled = true,
                    localPrivateKey = Base64.toBase64String(keyPair.privateKey),
                    localPublicKey = Base64.toBase64String(keyPair.publicKey)
            )
        }
    }
}

internal object EasyTierTomlCodec {
    private const val DEFAULT_IPV4 = "10.0.0.1"

    fun parseConfig(toml: String): EasyTierConfigUiState {
        val tables = parseTables(statements(toml))
        val root = tables.first().values
        val network = tables.firstOrNull { it.kind == Kind.NETWORK }?.values.orEmpty()
        val flags = tables.firstOrNull { it.kind == Kind.FLAGS }?.values.orEmpty()
        val peers = tables.peerTables()
        val peerKeys = peers.mapNotNull { (address, table) ->
            table.values["peer_public_key"]?.takeIf { it.isNotBlank() }?.let { address to it }
        }.toMap()

        return EasyTierConfigUiState(
                networkName = network["network_name"].orEmpty(),
                networkSecret = network["network_secret"].orEmpty(),
                ipv4 = root["ipv4"].orEmpty().substringBefore('/'),
                listeners = root["listeners"]?.let { list ->
                    splitTomlItems(list, ']').joinToString("\n") { tomlUnquoted(it) }
                }.orEmpty(),
                peers = peers.joinToString("\n") { it.first.uri },
                peerPublicKeys = peerKeys,
                useSmoltcp = flags["use_smoltcp"].toBoolean(),
                latencyFirst = flags["latency_first"].toBoolean(),
                disableP2p = flags["disable_p2p"].toBoolean(),
                privateMode = flags["private_mode"].toBoolean(),
                disableIpv6 = flags["enable_ipv6"]?.toBoolean() == false,
                enableKcpProxy = flags["enable_kcp_proxy"].toBoolean(),
                disableKcpInput = flags["disable_kcp_input"].toBoolean(),
                enableQuicProxy = flags["enable_quic_proxy"].toBoolean(),
                disableQuicInput = flags["disable_quic_input"].toBoolean(),
                proxyForwardBySystem = flags["proxy_forward_by_system"].toBoolean(),
                disableEncryption = flags["enable_encryption"]?.toBoolean() == false,
                secureMode = tables.secureMode(),
                disableUdpHolePunching = flags["disable_udp_hole_punching"].toBoolean(),
                disableSymHolePunching = flags["disable_sym_hole_punching"].toBoolean()
        )
    }

    fun build(config: EasyTierConfigUiState): String {
        val sb = StringBuilder()
        appendTomlString(sb, "hostname", "moonlight-V+")
        appendTomlString(sb, "instance_name", "Default")
        sb.append("dhcp = false\n")
        appendTomlString(sb, "ipv4", "${config.ipv4.ifBlank { DEFAULT_IPV4 }}/24", writeEmpty = true)

        appendTomlStringArray(sb, "listeners", nonBlankLines(config.listeners))

        appendTomlString(sb, "rpc_portal", "0.0.0.0:0")
        sb.append("\n[network_identity]\n")

        appendTomlString(sb, "network_name", config.networkName)
        appendTomlString(sb, "network_secret", config.networkSecret, writeEmpty = true)

        appendPeers(sb, config)

        sb.append("\n[flags]\n")
        appendFlagIfNotDefault(sb, "use_smoltcp", config.useSmoltcp, false)
        appendFlagIfNotDefault(sb, "latency_first", config.latencyFirst, false)
        appendFlagIfNotDefault(sb, "disable_p2p", config.disableP2p, false)
        appendFlagIfNotDefault(sb, "private_mode", config.privateMode, false)
        appendFlagIfNotDefault(sb, "enable_ipv6", !config.disableIpv6, true)
        appendFlagIfNotDefault(sb, "enable_kcp_proxy", config.enableKcpProxy, false)
        appendFlagIfNotDefault(sb, "disable_kcp_input", config.disableKcpInput, false)
        appendFlagIfNotDefault(sb, "enable_quic_proxy", config.enableQuicProxy, false)
        appendFlagIfNotDefault(sb, "disable_quic_input", config.disableQuicInput, false)
        appendFlagIfNotDefault(sb, "proxy_forward_by_system", config.proxyForwardBySystem, false)
        appendFlagIfNotDefault(sb, "enable_encryption", !config.disableEncryption, true)
        appendFlagIfNotDefault(sb, "disable_udp_hole_punching", config.disableUdpHolePunching, false)
        appendFlagIfNotDefault(sb, "disable_sym_hole_punching", config.disableSymHolePunching, false)

        appendSecureMode(sb, config.secureMode)
        return sb.toString()
    }

    fun securityBackup(config: EasyTierConfigUiState): String = buildString {
        if (config.peerPublicKeys.isNotEmpty()) appendPeers(this, config)
        appendSecureMode(this, config.secureMode)
    }

    // Older panels rebuild the network TOML without the security section or peer pins.
    fun restoreSecurity(toml: String, backup: String, fallbackPrivateKey: String = ""): String {
        val tables = parseTables(statements(toml))
        val section = tables.firstOrNull { it.kind == Kind.SECURITY }
        val current = tables.secureMode()
        val saved = parseTables(statements(backup))
        val savedMode = saved.secureMode()
        val source = if (section == null) savedMode else current
        val privateKey = source.localPrivateKey.ifBlank { savedMode.localPrivateKey.ifBlank { fallbackPrivateKey } }
        val identity = source.copy(localPrivateKey = privateKey)
        val mode = when {
            identity.hasInvalidPrivateKey() -> identity
            source.enabled -> identity.withEnabled(true)
            privateKey.isNotBlank() && source.localPrivateKey.isBlank() -> identity.withEnabled(true).withEnabled(false)
            else -> source
        }
        if (section != null && mode == current) return toml
        if (section == null && backup.isEmpty() && privateKey.isEmpty()) return toml

        val lines = toml.lines().toMutableList()
        if (section != null) return replaceIdentity(lines, section, mode)

        val savedPeers = saved.peerTables().toMap()
        val peers = tables.peerTables()
        val previousCounts = savedPeers.keys.groupingBy { it.uri }.eachCount()
        val currentCounts = peers.groupingBy { it.first.uri }.eachCount()
        for ((address, table) in peers.asReversed()) {
            if (previousCounts[address.uri] != currentCounts[address.uri]) continue
            val key = savedPeers[address]?.values?.get("peer_public_key") ?: continue
            if ("peer_public_key" !in table.values) {
                lines.add(table.headerLine + 1, "peer_public_key = " + tomlQuoted(key))
            }
        }
        return addSecurity(lines.joinToString("\n"), mode, tables.first())
    }

    fun rotateIdentity(toml: String): String {
        val tables = parseTables(statements(toml))
        val section = tables.firstOrNull { it.kind == Kind.SECURITY }
        val replacement = EasyTierSecureModeConfig().withEnabled(true)
        if (section == null) {
            return addSecurity(toml, replacement.withEnabled(false), tables.first())
        }
        return replaceIdentity(toml.lines().toMutableList(), section, replacement)
    }

    private fun replaceIdentity(lines: MutableList<String>, section: Table, mode: EasyTierSecureModeConfig): String {
        if (section.inlineFields != null) {
            val fields = section.inlineFields
                    .filter { it.assignment()?.first?.singleOrNull() !in identityKeys }
                    .toMutableList()
            fields.add("local_private_key = " + tomlQuoted(mode.localPrivateKey))
            if (mode.localPublicKey.isNotEmpty()) fields.add("local_public_key = " + tomlQuoted(mode.localPublicKey))
            for (index in section.keyLines.asReversed()) lines.removeAt(index)
            lines[section.headerLine] = fields.joinToString(", ", "secure_mode = { ", " }")
            return lines.joinToString("\n")
        }
        val start = section.headerLine + 1
        val prefix = if (section.headerLine < 0) "secure_mode." else ""
        for (index in section.keyLines.asReversed()) lines.removeAt(index)
        if (mode.localPublicKey.isNotEmpty()) lines.add(start, prefix + "local_public_key = " + tomlQuoted(mode.localPublicKey))
        lines.add(start, prefix + "local_private_key = " + tomlQuoted(mode.localPrivateKey))
        return lines.joinToString("\n")
    }

    fun recoverConfig(toml: String, backup: String, fallbackPrivateKey: String): Pair<String, EasyTierConfigUiState> {
        val restored = restoreSecurity(toml, backup, fallbackPrivateKey)
        val config = parseConfig(restored)
        if (backup.isEmpty() || parseTables(statements(toml)).any { it.kind == Kind.SECURITY }) return restored to config
        val pending = parseConfig(backup).withPeers(config.peers).withoutRemovedPeers().pinsToConfirm
        return restored to config.copy(pinsToConfirm = pending)
    }

    fun canStartFromStorage(toml: String, backup: String, expected: EasyTierConfigUiState): Boolean {
        val (restored, config) = recoverConfig(toml, backup, "")
        return restored == toml && config.pinsToConfirm.isEmpty() && config == expected
    }

    private fun addSecurity(toml: String, mode: EasyTierSecureModeConfig, root: Table): String {
        // A dotted key already defines its parent table. A later [secure_mode] would redefine it.
        val fields = buildString { appendSecureMode(this, mode, root.hasDottedSecurityChildren) }
        return if (root.hasDottedSecurityChildren) fields + toml else toml + fields
    }

    private fun appendSecureMode(sb: StringBuilder, mode: EasyTierSecureModeConfig, dotted: Boolean = false) {
        if (!mode.enabled && mode.localPrivateKey.isEmpty() && mode.localPublicKey.isEmpty()) return
        val prefix = if (dotted) "secure_mode." else ""
        if (!dotted) sb.append("\n[secure_mode]\n")
        sb.append(prefix).append("enabled = ").append(mode.enabled).append("\n")
        appendTomlString(sb, prefix + "local_private_key", mode.localPrivateKey)
        appendTomlString(sb, prefix + "local_public_key", mode.localPublicKey)
    }

    private val identityKeys = setOf("local_private_key", "local_public_key")
    private val securityFields = identityKeys + "enabled"

    private enum class Kind { ROOT, NETWORK, FLAGS, SECURITY, PEER, OTHER }

    private fun tableKind(path: List<String>, array: Boolean = false): Kind {
        val name = path.singleOrNull() ?: return Kind.OTHER
        if (array) return if (name == "peer") Kind.PEER else Kind.OTHER
        return when (name) {
            "network_identity" -> Kind.NETWORK
            "flags" -> Kind.FLAGS
            "secure_mode" -> Kind.SECURITY
            else -> Kind.OTHER
        }
    }

    private class Table(val kind: Kind, val headerLine: Int, val inlineFields: List<String>? = null) {
        val values = mutableMapOf<String, String>()
        val keyLines = mutableListOf<Int>()
        var hasDottedSecurityChildren = false
    }

    private fun List<Table>.secureMode(): EasyTierSecureModeConfig {
        val values = firstOrNull { it.kind == Kind.SECURITY }?.values.orEmpty()
        return EasyTierSecureModeConfig(
                enabled = values["enabled"].toBoolean(),
                localPrivateKey = values["local_private_key"].orEmpty(),
                localPublicKey = values["local_public_key"].orEmpty()
        )
    }

    private fun List<Table>.peerTables(): List<Pair<PeerAddress, Table>> {
        val peers = filter { it.kind == Kind.PEER && !it.values["uri"].isNullOrBlank() }
        val addresses = peers.map { it.values.getValue("uri").trim() }
        require(addresses.none { '\r' in it || '\n' in it })
        return peerAddresses(addresses).zip(peers)
    }

    // Only the first line of a TOML statement may introduce a table or a key.
    private fun statements(toml: String): List<IndexedValue<String>> {
        val result = mutableListOf<IndexedValue<String>>()
        var multiline: String? = null
        var depth = 0
        val lines = toml.lines()
        var start = 0
        for ((index, line) in lines.withIndex()) {
            var quote: Char? = null
            var i = 0
            while (i < line.length) {
                val char = line[i]
                val delimiter = multiline
                when {
                    char == '\\' && (quote == '"' || delimiter == "\"\"\"") -> i++
                    delimiter != null -> if (line.startsWith(delimiter, i)) {
                        multiline = null
                        i += 2
                        while (line.getOrNull(i + 1) == char) i++
                    }
                    quote != null -> if (char == quote) quote = null
                    char == '#' -> break
                    char == '"' || char == '\'' -> {
                        if (line.getOrNull(i + 1) == char && line.getOrNull(i + 2) == char) {
                            multiline = line.substring(i, i + 3)
                            i += 2
                        } else quote = char
                    }
                    char == '[' || char == '{' -> depth++
                    (char == ']' || char == '}') && depth > 0 -> depth--
                }
                i++
            }
            if (multiline == null && depth == 0) {
                val statement = if (start == index) line else lines.subList(start, index + 1).joinToString("\n")
                result.add(IndexedValue(start, statement.trim()))
                start = index + 1
            }
        }
        require(start == lines.size) { "Incomplete TOML value" }
        return result
    }

    private fun String.unquotedIndexOf(separator: Char): Int {
        var index = 0
        while (index < length) {
            when (this[index]) {
                '"', '\'' -> index = stringEnd(this, index)
                separator -> return index
                '#' -> return -1
                else -> index++
            }
        }
        return -1
    }

    private fun String.keyPath(): List<String> {
        val parts = mutableListOf<String>()
        var remaining = this
        while (true) {
            val dot = remaining.unquotedIndexOf('.')
            if (dot < 0) {
                parts.add(tomlUnquoted(remaining))
                return parts
            }
            parts.add(tomlUnquoted(remaining.take(dot)))
            remaining = remaining.drop(dot + 1)
        }
    }

    private fun String.assignment(): Pair<List<String>, String>? {
        val separator = unquotedIndexOf('=')
        if (separator < 0) return null
        return substring(0, separator).keyPath() to substring(separator + 1).trim()
    }

    private fun parseTables(statements: List<IndexedValue<String>>): List<Table> {
        var current = Table(Kind.ROOT, -1)
        val tables = mutableListOf(current)
        for ((index, line) in statements) {
            if (line.startsWith("[")) {
                val comment = line.unquotedIndexOf('#')
                val header = if (comment < 0) line else line.take(comment).trimEnd()
                val array = header.startsWith("[[") && header.endsWith("]]")
                val name = if (array) header.removeSurrounding("[[", "]]") else header.removeSurrounding("[", "]")
                current = Table(tableKind(name.keyPath(), array), index)
                tables.add(current)
                continue
            }
            if (current.kind == Kind.OTHER) continue
            val (path, value) = line.assignment() ?: continue
            val lastLine = index + line.count { it == '\n' }
            val table = when {
                current.kind != Kind.ROOT -> {
                    if (path.size != 1) continue
                    current
                }
                path.size == 1 -> {
                    val kind = tableKind(path)
                    if (kind != Kind.OTHER && value.startsWith('{')) {
                        val fields = splitTomlItems(value, '}')
                        val inline = Table(kind, index, fields)
                        inline.keyLines.addAll((index + 1)..lastLine)
                        for (field in fields) {
                            val (fieldPath, fieldValue) = requireNotNull(field.assignment())
                            val name = fieldPath.singleOrNull() ?: continue
                            inline.values[name] = tomlUnquoted(fieldValue)
                        }
                        tables.add(inline)
                        continue
                    }
                    current
                }
                else -> {
                    val kind = tableKind(path.take(1))
                    if (kind == Kind.SECURITY && (path.size != 2 || path.last() !in securityFields)) {
                        current.hasDottedSecurityChildren = true
                        continue
                    }
                    if (path.size != 2 || kind == Kind.OTHER) continue
                    tables.firstOrNull { it.kind == kind } ?: Table(kind, -1).also { tables.add(it) }
                }
            }
            val key = path.last()
            table.values[key] = if (table.kind == Kind.ROOT && key == "listeners") value else tomlUnquoted(value)
            if (table.kind == Kind.SECURITY && key in identityKeys) table.keyLines.addAll(index..lastLine)
        }
        return tables
    }

    private fun appendFlagIfNotDefault(sb: StringBuilder, key: String, value: Boolean, defaultValue: Boolean) {
        if (value != defaultValue) {
            sb.append(key).append(" = ").append(value).append("\n")
        }
    }

    private fun appendTomlString(
            sb: StringBuilder,
            key: String,
            value: String,
            writeEmpty: Boolean = false
    ) {
        if (writeEmpty || value.isNotEmpty()) {
            sb.append(key).append(" = ").append(tomlQuoted(value)).append("\n")
        }
    }

    private fun appendTomlStringArray(sb: StringBuilder, key: String, values: List<String>) {
        if (values.isNotEmpty()) {
            sb.append(key)
                    .append(" = [")
                    .append(values.joinToString(", ") { tomlQuoted(it) })
                    .append("]\n")
        }
    }

    private fun appendPeers(sb: StringBuilder, config: EasyTierConfigUiState) {
        for (address in config.peers.peerAddresses()) {
            sb.append("\n[[peer]]\n")
            appendTomlString(sb, "uri", address.uri)
            appendTomlString(sb, "peer_public_key", config.peerPublicKeys[address].orEmpty())
        }
    }

    private fun nonBlankLines(value: String): List<String> {
        return value.split("\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
    }

    fun tomlQuoted(value: String): String {
        val escaped = StringBuilder()
        for (char in value) {
            when (char) {
                '\\' -> escaped.append("\\\\")
                '"' -> escaped.append("\\\"")
                '\b' -> escaped.append("\\b")
                '\t' -> escaped.append("\\t")
                '\n' -> escaped.append("\\n")
                '\u000C' -> escaped.append("\\f")
                '\r' -> escaped.append("\\r")
                else -> {
                    if (char.code < 0x20) {
                        escaped.append("\\u").append(char.code.toString(16).padStart(4, '0'))
                    } else {
                        escaped.append(char)
                    }
                }
            }
        }
        return "\"$escaped\""
    }

    private fun tomlUnquoted(value: String): String {
        val trimmed = value.trim()
        val quote = trimmed.firstOrNull()
        if (quote != '"' && quote != '\'') return trimmed.substringBefore('#').trimEnd()
        val end = stringEnd(trimmed, 0)
        val width = if (end >= 6 && trimmed[1] == quote && trimmed[2] == quote) 3 else 1
        val text = trimmed.substring(width, end - width).removePrefix("\n")
        return if (quote == '\'') text else unescapeTomlString(text)
    }

    private fun stringEnd(value: String, start: Int): Int {
        val quote = value[start]
        val triple = value.getOrNull(start + 1) == quote && value.getOrNull(start + 2) == quote
        val width = if (triple) 3 else 1
        val delimiter = value.substring(start, start + width)
        var index = start + delimiter.length
        while (index < value.length) {
            if (value.startsWith(delimiter, index)) {
                index += delimiter.length
                if (triple) while (value.getOrNull(index) == quote) index++
                return index
            }
            index += if (quote == '"' && value[index] == '\\') 2 else 1
        }
        error("Incomplete TOML string")
    }

    private fun splitTomlItems(value: String, closing: Char): List<String> {
        require(value.startsWith(if (closing == ']') '[' else '{'))
        val items = mutableListOf<String>()
        val item = StringBuilder()
        var index = 1
        var depth = 0
        while (index < value.length) {
            when (val char = value[index]) {
                '"', '\'' -> {
                    val end = stringEnd(value, index)
                    item.append(value, index, end)
                    index = end
                }
                '#' -> while (index < value.length && value[index] != '\n') index++
                else -> {
                    if (depth == 0 && (char == ',' || char == closing)) {
                        if (item.isNotBlank()) items.add(item.toString().trim())
                        if (char == closing) return items
                        item.setLength(0)
                    } else {
                        if (char == '[' || char == '{') depth++
                        if (char == ']' || char == '}') depth--
                        item.append(char)
                    }
                    index++
                }
            }
        }
        error("Incomplete TOML collection")
    }

    private fun unescapeTomlString(value: String): String {
        val unescaped = StringBuilder()
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char != '\\' || index == value.lastIndex) {
                unescaped.append(char)
                index++
                continue
            }

            val escaped = value[index + 1]
            if (escaped == '\n' || escaped == ' ' || escaped == '\t') {
                var next = index + 1
                while (value.getOrNull(next) == ' ' || value.getOrNull(next) == '\t') next++
                if (value.getOrNull(next) == '\n') {
                    while (next < value.length && value[next].isWhitespace()) next++
                    index = next
                    continue
                }
            }
            when (escaped) {
                'b' -> unescaped.append('\b')
                't' -> unescaped.append('\t')
                'n' -> unescaped.append('\n')
                'f' -> unescaped.append('\u000C')
                'r' -> unescaped.append('\r')
                '"' -> unescaped.append('"')
                '\\' -> unescaped.append('\\')
                'u', 'U' -> {
                    val end = index + if (escaped == 'u') 6 else 10
                    require(end <= value.length) { "Incomplete TOML Unicode escape" }
                    val digits = value.substring(index + 2, end)
                    val code = digits.toIntOrNull(16)
                    require(code != null && code in 0..0x10FFFF && code !in 0xD800..0xDFFF &&
                            digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                        "Invalid TOML Unicode scalar"
                    }
                    unescaped.appendCodePoint(code)
                    index = end
                    continue
                }
                else -> unescaped.append(escaped)
            }
            index += 2
        }
        return unescaped.toString()
    }
}
