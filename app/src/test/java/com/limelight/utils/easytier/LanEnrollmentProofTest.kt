package com.limelight.utils.easytier

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LanEnrollmentProofTest {
    private val vector = JSONObject(requireNotNull(javaClass.classLoader?.getResourceAsStream("enrollment/enrollment-v1.json"))
        .bufferedReader(Charsets.UTF_8).use { it.readText() })
    private fun bytes(name: String) = LanEnrollmentProof.decodeHex(vector.getString(name))

    @Test
    fun matchesIndependentHmacVectorAndBindsChallengeAndKeys() {
        val privateKey = bytes("client_x25519_private")
        val publicKey = bytes("client_x25519_public")
        val challenge = vector.getString("challenge")
        val host = vector.getString("host_x25519_public")
        val proof = LanEnrollmentProof.create(challenge, host, privateKey, publicKey)
        assertEquals("5b61f813288e29a4e097b71534bf18843c283a9194607bd41cf863dd06b8e823", proof)
        val changed = bytes("challenge").also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertNotEquals(proof, LanEnrollmentProof.create(LanEnrollmentProof.encodeHex(changed), host, privateKey, publicKey))
    }

    @Test
    fun rejectsMalformedFieldsWrongDeviceKeyAndLowOrderHostKey() {
        val privateKey = bytes("client_x25519_private")
        val publicKey = bytes("client_x25519_public")
        val challenge = vector.getString("challenge")
        val host = vector.getString("host_x25519_public")
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProof.create(challenge.uppercase(), host, privateKey, publicKey) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProof.create(challenge.drop(1), host, privateKey, publicKey) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProof.create(challenge, "00".repeat(32), privateKey, publicKey) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProof.create(challenge, host, privateKey, ByteArray(32)) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProof.create(challenge, host, ByteArray(32), publicKey) }
        assertThrows(IllegalArgumentException::class.java) { LanEnrollmentProof.create("00".repeat(32), host, privateKey, publicKey) }
    }
}
