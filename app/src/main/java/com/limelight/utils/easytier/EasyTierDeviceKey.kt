package com.limelight.utils.easytier

import org.bouncycastle.math.ec.rfc7748.X25519
import java.security.SecureRandom

/** The device's own EasyTier identity: an X25519 key pair. Making one needs no platform service. */
internal object EasyTierDeviceKey {
    private const val KEY_BYTES = 32

    class KeyPair(internal val privateKey: ByteArray, internal val publicKey: ByteArray) : AutoCloseable {
        override fun close() = clear()

        fun clear() {
            privateKey.fill(0)
            publicKey.fill(0)
        }
    }

    fun generate(random: SecureRandom = SecureRandom()): KeyPair {
        val privateKey = ByteArray(KEY_BYTES)
        val publicKey = ByteArray(KEY_BYTES)
        try {
            X25519.generatePrivateKey(random, privateKey)
            X25519.generatePublicKey(privateKey, 0, publicKey, 0)
        } catch (e: LinkageError) {
            privateKey.fill(0)
            throw IllegalStateException("X25519 implementation unavailable", e)
        }
        return KeyPair(privateKey, publicKey)
    }
}
