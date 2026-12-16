package com.limelight.nvstream.wol

internal object WolMac {
    private val format = Regex("""[0-9a-fA-F]{2}([:-]?)[0-9a-fA-F]{2}(?:\1[0-9a-fA-F]{2}){4}""")

    fun normalize(input: String?): String? {
        val value = input?.trim() ?: return null
        if (!format.matches(value)) return null
        val hex = value.replace("-", "").replace(":", "").uppercase()
        // Only individual addresses can identify a target network adapter.
        if (hex == "000000000000" || hex.take(2).toInt(16) and 1 != 0) return null
        return hex.chunked(2).joinToString(":")
    }

    // Saving the prefilled server value must keep following future server updates.
    fun overrideFor(normalized: String, reported: String?): String? =
        normalized.takeUnless { it == reported }

    fun resolve(manual: String?, reported: String?): String? =
        normalize(manual) ?: normalize(reported)

    fun payload(address: String): ByteArray {
        val mac = address.split(':').map { it.toInt(16).toByte() }
        return ByteArray(6 + 16 * 6) { i ->
            if (i < 6) 0xff.toByte() else mac[i % 6]
        }
    }
}
