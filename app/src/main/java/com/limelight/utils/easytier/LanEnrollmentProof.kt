package com.limelight.utils.easytier

import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.util.Arrays
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Proof of possession of the private EasyTier device key over a paired TLS session. */
internal object LanEnrollmentProof {
    private val label = "SUNSHINE-VPLUS-LAN-ENROLL-V1\u0000".toByteArray(StandardCharsets.US_ASCII)
    private const val SIZE = 32
    private val lowerHex = Regex("[0-9a-f]{64}")

    fun decodeHex(value: String): ByteArray {
        require(lowerHex.matches(value)) { "Invalid enrollment field" }
        return ByteArray(SIZE) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    fun encodeHex(value: ByteArray): String {
        require(value.size == SIZE) { "Invalid enrollment field" }
        val digits = "0123456789abcdef"
        return buildString(SIZE * 2) {
            for (byte in value) {
                val n = byte.toInt() and 0xff
                append(digits[n ushr 4])
                append(digits[n and 15])
            }
        }
    }

    fun isUsablePublicKey(value: ByteArray): Boolean {
        if (value.size != SIZE) return false
        val testPrivate = ByteArray(SIZE) { (it + 1).toByte() }
        val shared = ByteArray(SIZE)
        return try {
            X25519.calculateAgreement(testPrivate, 0, value, 0, shared, 0)
        } finally {
            testPrivate.fill(0)
            shared.fill(0)
        }
    }

    /** Returns a proof only; the caller retains and is responsible for its own key arrays. */
    fun create(challengeHex: String, hostPublicHex: String, privateKey: ByteArray, publicKey: ByteArray): String {
        require(privateKey.size == SIZE && publicKey.size == SIZE) { "Invalid device key" }
        val privateCopy = privateKey.copyOf()
        val publicCopy = publicKey.copyOf()
        val challenge = decodeHex(challengeHex)
        val hostPublic = decodeHex(hostPublicHex)
        val derived = ByteArray(SIZE)
        val shared = ByteArray(SIZE)
        var digest: ByteArray? = null
        try {
            // Reject inputs that clamp to the degenerate fixed scalar.
            var entropy = 0
            for (index in privateCopy.indices) {
                var value = privateCopy[index].toInt() and 0xff
                if (index == 0) value = value and 0xf8
                if (index == SIZE - 1) value = value and 0x3f
                entropy = entropy or value
            }
            require(entropy != 0 && challenge.any { it != 0.toByte() }) { "Invalid enrollment field" }
            X25519.generatePublicKey(privateCopy, 0, derived, 0)
            require(Arrays.constantTimeAreEqual(derived, publicCopy)) { "Device key mismatch" }
            require(X25519.calculateAgreement(privateCopy, 0, hostPublic, 0, shared, 0)) { "Invalid host key" }
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(shared, "HmacSHA256"))
            mac.update(label)
            mac.update(challenge)
            mac.update(hostPublic)
            mac.update(publicCopy)
            digest = mac.doFinal()
            return encodeHex(digest)
        } finally {
            privateCopy.fill(0)
            publicCopy.fill(0)
            challenge.fill(0)
            hostPublic.fill(0)
            derived.fill(0)
            shared.fill(0)
            digest?.fill(0)
        }
    }
}
