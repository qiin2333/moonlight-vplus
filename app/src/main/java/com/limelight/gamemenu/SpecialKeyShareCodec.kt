package com.limelight.gamemenu

import androidx.annotation.StringRes
import com.limelight.R
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Special key share pack codec.
 *
 * The share pack is deliberately lightweight: only names, short labels and
 * virtual key codes travel through it, so a pack can never carry commands,
 * scripts or Crown layout configuration. Packs are encoded either as plain
 * JSON (for text/file sharing) or wrapped in a checksummed URI (for QR
 * sharing):
 *
 *   mlvp://special-keys/v1?p=<base64url(json)>&c=<sha256-prefix>
 */
internal object SpecialKeyShareCodec {
    const val SHARE_TYPE = "mlvp.special-keys"
    const val SHARE_VERSION = 1
    const val URI_PREFIX = "mlvp://special-keys/v1"

    const val MAX_ITEMS = 64
    const val MAX_KEYS_PER_ITEM = 8
    const val MAX_NAME_LENGTH = 32
    const val MAX_SHORT_LABEL_LENGTH = 16
    const val MAX_QR_URI_LENGTH = 2300

    private const val CHECKSUM_LENGTH = 8
    private const val PAYLOAD_PARAM = "p="
    private const val CHECKSUM_PARAM = "c="
    private val KEY_CODE_PATTERN = Regex("^0[xX][0-9a-fA-F]{1,4}$")

    data class ShareItem(
        val name: String,
        val shortLabel: String?,
        val keys: List<String>
    )

    data class SharePack(
        val name: String,
        val items: List<ShareItem>
    )

    sealed class DecodeResult {
        data class Success(val pack: SharePack) : DecodeResult()
        data class Failure(@StringRes val errorMessageRes: Int) : DecodeResult()
    }

    fun encodeJson(pack: SharePack): String {
        val root = JSONObject()
        root.put("type", SHARE_TYPE)
        root.put("version", SHARE_VERSION)
        root.put("name", pack.name)
        val items = JSONArray()
        for (item in pack.items) {
            val entry = JSONObject()
            entry.put("name", item.name)
            item.shortLabel?.takeIf { it.isNotBlank() }?.let { entry.put("shortLabel", it) }
            entry.put("keys", JSONArray(item.keys))
            items.put(entry)
        }
        root.put("items", items)
        return root.toString()
    }

    /** Decodes raw pack JSON or a checksummed QR URI. */
    fun decode(text: String): DecodeResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return DecodeResult.Failure(R.string.special_key_import_invalid_empty)
        }
        if (trimmed.startsWith(URI_PREFIX, ignoreCase = true)) {
            return decodeQrUri(trimmed)
        }
        return parseJson(trimmed)
    }

    /** Returns null when the pack exceeds the safe QR capacity. */
    fun toQrUri(pack: SharePack): String? {
        val payload = Base64Url.encode(encodeJson(pack).toByteArray(Charsets.UTF_8))
        val uri = "$URI_PREFIX?$PAYLOAD_PARAM$payload&$CHECKSUM_PARAM${checksumOf(payload)}"
        return uri.takeIf { it.length <= MAX_QR_URI_LENGTH }
    }

    private fun decodeQrUri(uri: String): DecodeResult {
        val payload = queryParameter(uri, PAYLOAD_PARAM)
            ?: return DecodeResult.Failure(R.string.special_key_import_invalid_qr)
        val checksum = queryParameter(uri, CHECKSUM_PARAM).orEmpty()
        if (checksum.length != CHECKSUM_LENGTH ||
            !checksum.equals(checksumOf(payload), ignoreCase = true)
        ) {
            return DecodeResult.Failure(R.string.special_key_import_invalid_qr)
        }
        val json = runCatching {
            String(Base64Url.decode(payload), Charsets.UTF_8)
        }.getOrNull() ?: return DecodeResult.Failure(R.string.special_key_import_invalid_qr)
        return parseJson(json)
    }

    private fun parseJson(text: String): DecodeResult {
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return DecodeResult.Failure(R.string.special_key_import_invalid_json)
        if (root.optString("type") != SHARE_TYPE) {
            return DecodeResult.Failure(R.string.special_key_import_invalid_type)
        }
        if (root.optInt("version", -1) != SHARE_VERSION) {
            return DecodeResult.Failure(R.string.special_key_import_invalid_version)
        }
        val itemsArray = root.optJSONArray("items")
            ?: return DecodeResult.Failure(R.string.special_key_import_invalid_json)
        if (itemsArray.length() !in 1..MAX_ITEMS) {
            return DecodeResult.Failure(R.string.special_key_import_invalid_count)
        }
        // 严格校验字段类型：optString 会把非字符串值静默转成字符串，不能作为校验依据。
        val rootNameRaw = root.opt("name")
        if (rootNameRaw != null && rootNameRaw !is String) {
            return DecodeResult.Failure(R.string.special_key_import_invalid_json)
        }
        val packName = (rootNameRaw as? String)?.trim()?.take(MAX_NAME_LENGTH) ?: ""
        val items = mutableListOf<ShareItem>()
        for (index in 0 until itemsArray.length()) {
            val entry = itemsArray.optJSONObject(index)
                ?: return DecodeResult.Failure(R.string.special_key_import_invalid_json)
            val nameRaw = entry.opt("name")
            if (nameRaw !is String) {
                return DecodeResult.Failure(R.string.special_key_import_invalid_name)
            }
            val name = nameRaw.trim()
            if (name.isEmpty() || name.length > MAX_NAME_LENGTH) {
                return DecodeResult.Failure(R.string.special_key_import_invalid_name)
            }
            val shortLabelRaw = entry.opt("shortLabel")
            if (shortLabelRaw != null && shortLabelRaw !is String) {
                return DecodeResult.Failure(R.string.special_key_import_invalid_short_label)
            }
            val shortLabel = (shortLabelRaw as? String)?.trim()?.takeIf { it.isNotEmpty() }
            if (shortLabel != null && shortLabel.length > MAX_SHORT_LABEL_LENGTH) {
                return DecodeResult.Failure(R.string.special_key_import_invalid_short_label)
            }
            val codesArray = entry.optJSONArray("keys") ?: entry.optJSONArray("data")
                ?: return DecodeResult.Failure(R.string.special_key_import_invalid_json)
            if (codesArray.length() !in 1..MAX_KEYS_PER_ITEM) {
                return DecodeResult.Failure(R.string.special_key_import_invalid_keys)
            }
            val keys = mutableListOf<String>()
            for (codeIndex in 0 until codesArray.length()) {
                val code = codesArray.optString(codeIndex).trim()
                if (!isValidKeyCode(code)) {
                    return DecodeResult.Failure(R.string.special_key_import_invalid_keycode)
                }
                keys.add(code.take(2) + code.substring(2).uppercase())
            }
            items.add(ShareItem(name, shortLabel, keys))
        }
        // 不在解码阶段去重：重复项如何处理属于导入策略（合并/更新/副本/替换）的职责。
        return DecodeResult.Success(SharePack(packName, items))
    }

    private fun queryParameter(uri: String, prefix: String): String? {
        val query = uri.substringAfter('?', "")
        return query.split('&')
            .firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)
            ?.takeIf { it.isNotEmpty() }
    }

    private fun checksumOf(payload: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(CHECKSUM_LENGTH)
    }

    private fun isValidKeyCode(code: String): Boolean {
        if (!KEY_CODE_PATTERN.matches(code)) return false
        val value = code.substring(2).toInt(16)
        return value in 1..0xFE
    }

    /** RFC 4648 base64url without padding; avoids android.util.Base64 so the
     * codec stays testable in plain JVM unit tests and safe below API 26. */
    internal object Base64Url {
        private const val ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val LOOKUP = IntArray(128) { -1 }.also { table ->
            ALPHABET.forEachIndexed { index, char -> table[char.code] = index }
        }

        fun encode(bytes: ByteArray): String {
            val output = StringBuilder((bytes.size + 2) / 3 * 4)
            var index = 0
            while (index + 3 <= bytes.size) {
                encodeTriple(output, bytes[index], bytes[index + 1], bytes[index + 2])
                index += 3
            }
            val remaining = bytes.size - index
            if (remaining == 1) {
                encodeTriple(output, bytes[index], 0, 0, padEnd = 2)
            } else if (remaining == 2) {
                encodeTriple(output, bytes[index], bytes[index + 1], 0, padEnd = 1)
            }
            return output.toString()
        }

        private fun encodeTriple(
            output: StringBuilder,
            first: Byte,
            second: Byte,
            third: Byte,
            padEnd: Int = 0
        ) {
            val combined = (first.toInt() and 0xFF) shl 16 or
                ((second.toInt() and 0xFF) shl 8) or
                (third.toInt() and 0xFF)
            output.append(ALPHABET[(combined shr 18) and 0x3F])
            output.append(ALPHABET[(combined shr 12) and 0x3F])
            if (padEnd < 2) output.append(ALPHABET[(combined shr 6) and 0x3F])
            if (padEnd < 1) output.append(ALPHABET[combined and 0x3F])
        }

        fun decode(text: String): ByteArray {
            val trimmed = text.trimEnd('=')
            if (trimmed.isEmpty()) return ByteArray(0)
            val output = ByteArray(trimmed.length * 3 / 4 + 2)
            var outputIndex = 0
            var buffer = 0
            var bits = 0
            for (char in trimmed) {
                val charCode = char.code
                if (charCode >= 128) throw IllegalArgumentException("Invalid base64url character")
                val value = LOOKUP[charCode]
                if (value < 0) throw IllegalArgumentException("Invalid base64url character")
                buffer = (buffer shl 6) or value
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    output[outputIndex++] = ((buffer shr bits) and 0xFF).toByte()
                }
            }
            return output.copyOf(outputIndex)
        }
    }
}
