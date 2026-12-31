package com.limelight.utils.easytier

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.M)
class LanEnrollmentStoreRecoveryDeviceTest {
    @Test
    fun removalIsScopedToTheGrantThatWasRefreshed() = withFixture { fixture ->
        val identity = fixture.prepare()
        val stale = ExistingLanEnrollment(identity, null)
        val active = LanEnrollmentStore.activate(fixture.context, identity, fixture.config(), stale)
        fun remove(expected: ExistingLanEnrollment) = LanEnrollmentStore.remove(
            fixture.context, fixture.hostUuid, fixture.cert, fixture.cert, expected)
        assertFalse(remove(stale))
        assertEquals(active, LanEnrollmentStore.read(fixture.context, fixture.hostUuid, fixture.cert, fixture.cert))
        assertTrue(remove(ExistingLanEnrollment(identity, active)))
        assertFalse(fixture.store.containsAlias(fixture.alias))
        assertFalse(fixture.file.baseFile.exists())
        assertNull(LanEnrollmentStore.read(fixture.context, fixture.hostUuid, fixture.cert, fixture.cert))
        assertTrue(fixture.prepare().clientPublicKeyHex != identity.clientPublicKeyHex)
        assertTrue(LanEnrollmentStore.removeHost(fixture.context, fixture.hostUuid))
        assertFalse(fixture.store.containsAlias(fixture.alias))
    }

    @Test
    fun forgetOnlyRemovesTheConfirmedActiveGrant() = withFixture { first ->
        withFixture { second ->
            fun forget(expected: ExistingLanEnrollment) = LanEnrollmentClient.forget(
                first.context, first.hostUuid, first.cert, first.cert, expected)
            val id = first.prepare()
            assertFalse(forget(ExistingLanEnrollment(id, null)))
            val active = LanEnrollmentStore.activate(first.context, id, first.config())
            val other = LanEnrollmentStore.activate(second.context, second.prepare(), second.config())
            val confirmed = ExistingLanEnrollment(id, active)
            assertTrue(forget(confirmed))
            assertFalse(first.store.containsAlias(first.alias))
            assertNull(LanEnrollmentStore.read(first.context, first.hostUuid, first.cert, first.cert))
            assertEquals(other, LanEnrollmentStore.read(second.context, second.hostUuid, second.cert, second.cert))
            val replacement = LanEnrollmentStore.activate(first.context, first.prepare(), first.config())
            assertFalse(forget(confirmed))
            assertEquals(replacement, LanEnrollmentStore.read(first.context, first.hostUuid, first.cert, first.cert))
        }
    }

    @Test
    fun deletionByUuidRemovesOnlyTheSelectedHostsRecordsEvenWithoutItsCertificate() = withFixture { first ->
        withFixture { second ->
            val identity = first.prepare()
            LanEnrollmentStore.activate(first.context, identity, first.config())
            val other = second.prepare()
            assertTrue(LanEnrollmentStore.removeHost(first.context, first.hostUuid))
            assertFalse(first.file.baseFile.exists())
            assertFalse(first.store.containsAlias(first.alias))
            assertEquals(other, second.prepare())
        }
    }

    @Test
    fun deletionDuringChallengeCannotLeaveAPendingKey() = withFixture { fixture ->
        fixture.prepare()
        assertTrue(LanEnrollmentStore.removeHost(fixture.context, fixture.hostUuid))
        val result = runCatching {
            LanEnrollmentStore.prepare(fixture.context, fixture.hostUuid, fixture.cert, fixture.cert) {
                error("Pairing removed during challenge")
            }
        }
        assertTrue(result.isFailure)
        assertFalse(fixture.store.containsAlias(fixture.alias))
        assertFalse(fixture.file.baseFile.exists())
    }

    @Test
    fun deletingKnownBindingCleansInterruptedCreationWithoutTouchingAnotherHost() = withFixture { first ->
        withFixture { other ->
            first.file.startWrite().use { it.write(1) }
            assertTrue(first.removeKnown())
            assertFalse(first.store.containsAlias(first.alias))
            assertFalse(File(first.file.baseFile.path + ".new").exists())
            assertTrue(other.store.containsAlias(other.alias))
            assertTrue(other.removeKnown())
            assertFalse(other.store.containsAlias(other.alias))
        }
    }

    @Test
    fun retryForgetReportsCompletionOnlyAfterPendingDeletionFinishes() = withFixture { fixture ->
        fun prepareForget() = LanEnrollmentClient.prepareForget(
            fixture.context, fixture.hostUuid, fixture.cert, fixture.cert)
        val identity = fixture.prepare()
        LanEnrollmentStore.activate(fixture.context, identity, fixture.config())
        val confirmed = requireNotNull(prepareForget())
        val unfinished = File(fixture.file.baseFile.path + ".new")
        val blocker = File(unfinished, "blocked")
        try {
            assertTrue(unfinished.mkdir())
            assertTrue(blocker.createNewFile())
            assertTrue(runCatching {
                LanEnrollmentClient.forget(fixture.context, fixture.hostUuid, fixture.cert, fixture.cert, confirmed)
            }.isFailure)
            assertTrue(runCatching { prepareForget() }.isFailure)
        } finally {
            blocker.delete()
            unfinished.delete()
        }
        assertNull(prepareForget())
        assertFalse(fixture.store.containsAlias(fixture.alias))
        assertFalse(fixture.file.baseFile.exists())
        assertTrue(runCatching { prepareForget() }.isFailure)
    }

    @Test
    fun failedParentCleanupKeepsHostAndRetryDoesNotNeedTheRemovedKey() = withFixture { fixture ->
        val original = fixture.prepare()
        val file = fixture.file.baseFile
        val encrypted = file.readBytes()
        val unfinished = File(file.path + ".new")
        val blocker = File(unfinished, "blocked")
        var deleted = false
        try {
            assertTrue(unfinished.mkdir())
            assertTrue(blocker.createNewFile())
            assertFalse(fixture.removeKnown { deleted = true; true })
            assertFalse(deleted)
            assertFalse(fixture.store.containsAlias(fixture.alias))
        } finally {
            blocker.delete()
            unfinished.delete()
        }
        // Simulate a remaining encrypted parent after its wrapping key was deleted.
        file.writeBytes(encrypted)
        assertNull(LanEnrollmentStore.existing(fixture.context, fixture.hostUuid, fixture.cert, fixture.cert))
        assertFalse(file.exists())
        val replacement = fixture.prepare()
        assertTrue(original.clientPublicKeyHex != replacement.clientPublicKeyHex)
        assertEquals(replacement, fixture.prepare())
        assertTrue(fixture.removeKnown { deleted = true; true })
        assertTrue(deleted)
    }

    @Test
    fun persistedUnpairIsFinishedBeforeReenrollmentWithoutThePreviousCertificate() = withFixture { fixture ->
        val original = fixture.prepare()
        fixture.unpairMarker.writeText(fixture.storageId)
        val replacement = fixture.prepare()
        assertFalse(fixture.unpairMarker.exists())
        assertTrue(original.clientPublicKeyHex != replacement.clientPublicKeyHex)
        assertTrue(LanEnrollmentStore.retryUnpair(fixture.context, fixture.hostUuid))
        assertEquals(replacement, fixture.prepare())
    }

    @Test
    fun interruptedFirstCommitCanReuseExistingAlias() = withFixture { fixture ->
        val (iv, encrypted) = seal(fixture.key, byteArrayOf(82))
        fixture.file.startWrite().use { it.write(byteArrayOf(1, 2, 3)) }
        assertFalse(fixture.file.baseFile.exists())

        val pending = fixture.prepare()
        assertNull(pending.legacyKeyRecordId)
        assertEquals(pending, fixture.prepare())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, fixture.key, GCMParameterSpec(128, iv))
        assertArrayEquals(byteArrayOf(82), cipher.doFinal(encrypted))

        val configuration = fixture.config(listOf("tcp://discovery.example.invalid:11010"))
        val enrolled = LanEnrollmentStore.activate(fixture.context, pending, configuration, expected = null)
        assertEquals(configuration.discoveryPeers, enrolled.discoveryPeers)
        fixture.file.startWrite().use { it.write(byteArrayOf(4, 5, 6)) }
        assertEquals(enrolled, LanEnrollmentStore.read(fixture.context, fixture.hostUuid, fixture.cert, fixture.cert))
        assertEquals(pending, fixture.prepare())
        LanEnrollmentStore.withPrivateKey(fixture.context, enrolled) { key ->
            assertTrue(EasyTierDeviceKey.matches(key, LanEnrollmentProof.decodeHex(configuration.clientPublicKeyHex)))
        }

        val saved = fixture.file.baseFile.readBytes()
        fixture.store.deleteEntry(fixture.alias)
        assertTrue(runCatching { fixture.prepare() }.isFailure)
        assertFalse(fixture.store.containsAlias(fixture.alias))
        assertArrayEquals(saved, fixture.file.baseFile.readBytes())
        // A UUID scan alone cannot establish ownership of an unreadable record.
        LanEnrollmentStore.removeHost(fixture.context, fixture.hostUuid)
        assertTrue(fixture.file.baseFile.exists())
        assertTrue(fixture.removeKnown())
        assertFalse(fixture.file.baseFile.exists())
        assertTrue(fixture.removeKnown())
        assertTrue(fixture.prepare().clientPublicKeyHex != pending.clientPublicKeyHex)
    }

    @Test
    fun failedReadOfKnownParentKeepsTheHostForRetry() = withFixture { fixture ->
        val identity = fixture.prepare()
        val file = fixture.file.baseFile
        val saved = file.readBytes()
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        try {
            assertFalse(fixture.removeKnown { throw AssertionError("Host removed after I/O failure") })
            assertTrue(fixture.store.containsAlias(fixture.alias))
        } finally {
            file.delete()
            file.writeBytes(saved)
        }
        assertEquals(identity, fixture.prepare())
        assertTrue(fixture.removeKnown())
    }

    @Test
    fun damagedKnownRecordDoesNotPreventExplicitDeletion() = withFixture { fixture ->
        fixture.prepare()
        val file = fixture.file.baseFile
        val damaged = file.readBytes()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        file.writeBytes(damaged)
        assertTrue(runCatching { fixture.prepare() }.isFailure)
        assertTrue(fixture.removeKnown())
        assertFalse(file.exists())
        assertFalse(fixture.store.containsAlias(fixture.alias))
    }

    @Test
    fun legacyRecordKeepsItsKeyWhenRecoveredFromAtomicBackup() = withFixture { fixture ->
        EasyTierDeviceKey.generate().use { pair ->
            val id = fixture.storageId
            val alias = "vplus-ez-enrollment-v1-$id"
            val keyFile = File(fixture.keyDir, "$id.v1")
            try {
                val magic = "VPEZKEY1".toByteArray(Charsets.US_ASCII) + byteArrayOf(1)
                val hostHash = LanEnrollmentProof.decodeHex(fixture.certHash)
                val aad = "VPLUS-ENROLL-KEY-STORE-V1\u0000".toByteArray(Charsets.US_ASCII) + magic +
                    id.toByteArray(Charsets.US_ASCII) + hostHash + pair.publicKey
                val (keyIv, sealedKey) = seal(createKey(alias), pair.privateKey, aad)
                check(fixture.keyDir.isDirectory || fixture.keyDir.mkdirs())
                keyFile.writeBytes(magic + hostHash + pair.publicKey + keyIv + sealedKey)
                val json = JSONObject().put("version", 1).put("state", "pending")
                    .put("host_uuid", fixture.hostUuid)
                    .put("host_certificate_sha256", fixture.certHash)
                    .put("client_certificate_sha256", fixture.certHash)
                    .put("client_public_key", LanEnrollmentProof.encodeHex(pair.publicKey))
                    .put("key_record_id", id)
                val (iv, encrypted) = seal(fixture.key, json.toString().toByteArray(Charsets.UTF_8),
                    fixture.storageId.toByteArray(Charsets.US_ASCII))
                File(fixture.file.baseFile.path + ".bak").writeBytes("VPLANS01".toByteArray(Charsets.US_ASCII) + iv + encrypted)

                val identity = fixture.prepare()
                assertEquals(id, identity.legacyKeyRecordId)
                val legacyConfiguration = fixture.config().copy(
                    clientPublicKeyHex = LanEnrollmentProof.encodeHex(pair.publicKey),
                    clientPrivateKeyHex = "",
                )
                val record = LanEnrollmentStore.activate(fixture.context, identity, legacyConfiguration, expected = null)
                assertEquals(listOf("udp://discovery.example.invalid:11010"), record.discoveryPeers)
                LanEnrollmentStore.withPrivateKey(fixture.context, record) { key ->
                    assertArrayEquals(pair.privateKey, key)
                }
                // A broken child must not hide its ID. A failed delete must leave the parent for retry.
                assertTrue(keyFile.delete())
                assertTrue(keyFile.mkdir())
                val blocker = File(keyFile, "blocked")
                try {
                    assertTrue(blocker.createNewFile())
                    assertFalse(LanEnrollmentStore.removeHost(fixture.context, fixture.hostUuid) {
                        throw AssertionError("Must retain the host while its legacy key needs cleanup")
                    })
                    LanEnrollmentStore.pairingLost(fixture.context, fixture.hostUuid, fixture.cert) { fixture.cert }
                    assertFalse(LanEnrollmentStore.retryUnpair(fixture.context, fixture.hostUuid))
                    assertTrue(fixture.unpairMarker.isFile)
                    assertTrue(runCatching { fixture.prepare() }.isFailure)
                    assertTrue(fixture.file.baseFile.exists())
                    assertTrue(fixture.store.containsAlias(fixture.alias))
                } finally {
                    blocker.delete()
                    keyFile.delete()
                }
                keyFile.writeBytes(byteArrayOf(0))
                assertTrue(LanEnrollmentStore.retryUnpair(fixture.context, fixture.hostUuid))
                assertFalse(fixture.unpairMarker.exists())
                assertFalse(fixture.file.baseFile.exists())
                assertFalse(fixture.store.containsAlias(fixture.alias))
                assertFalse(fixture.store.containsAlias(alias))
                assertFalse(keyFile.exists())
                val replacement = fixture.prepare()
                assertTrue(LanEnrollmentStore.retryUnpair(fixture.context, fixture.hostUuid))
                assertEquals(replacement, fixture.prepare())
            } finally {
                keyFile.delete()
                if (fixture.store.containsAlias(alias)) fixture.store.deleteEntry(alias)
            }
        }
    }

    private fun withFixture(action: (Fixture) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val cert = instrumentation.context.assets.open("enrollment/test-only-server-cert.pem").use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        val fixture = Fixture(instrumentation.targetContext, cert)
        try {
            createKey(fixture.alias)
            action(fixture)
        } finally {
            val baseFile = fixture.file.baseFile
            fixture.unpairMarker.delete()
            baseFile.delete()
            File(baseFile.path + ".new").delete()
            File(baseFile.path + ".bak").delete()
            baseFile.parentFile?.listFiles()?.filter {
                it.name.startsWith(fixture.storageId + ".") && it.name.endsWith(".delete")
            }?.forEach { it.delete() }
            if (fixture.store.containsAlias(fixture.alias)) fixture.store.deleteEntry(fixture.alias)
        }
    }

    private fun createKey(alias: String): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    private fun seal(key: SecretKey, plain: ByteArray, aad: ByteArray? = null): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        aad?.let(cipher::updateAAD)
        return cipher.iv to cipher.doFinal(plain)
    }

    private class Fixture(val context: Context, val cert: X509Certificate) {
        val hostUuid = UUID.randomUUID().toString()
        val certHash = digest(cert.encoded)
        val storageId = digest("VPLUS-LAN-ENROLLMENT-V1\u0000$hostUuid\u0000$certHash\u0000$certHash".toByteArray(Charsets.UTF_8))
        val alias = "vplus-lan-enrollment-$storageId"
        private val directory = File(context.noBackupFilesDir, "lan-enrollment-v1").also { check(it.isDirectory || it.mkdirs()) }
        val keyDir = File(directory, "keys")
        val file = AtomicFile(File(directory, "$storageId.bin"))
        val unpairMarker = File(directory, digest(hostUuid.toByteArray(Charsets.UTF_8)) + ".unpair")
        val store: KeyStore get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key: SecretKey get() = store.getKey(alias, null) as SecretKey

        fun prepare() = LanEnrollmentStore.prepare(context, hostUuid, cert, cert) { }

        fun removeKnown(deleteHost: () -> Boolean = { true }) =
            LanEnrollmentStore.removeHost(context, hostUuid, cert, cert, deleteHost)

        fun config(discoveryPeers: List<String> = listOf("udp://discovery.example.invalid:11010")) =
            EasyTierDeviceKey.generate().use { host ->
                EasyTierDeviceKey.generate().use { client ->
                    val body = JSONObject()
                        .put("version", 1)
                        .put("network_name", "review-test")
                        .put("host_public_key", LanEnrollmentProof.encodeHex(host.publicKey))
                        .put("client_public_key", LanEnrollmentProof.encodeHex(client.publicKey))
                        .put("client_private_key", LanEnrollmentProof.encodeHex(client.privateKey))
                        .put("host_virtual_ipv4", "100.110.0.1")
                        .put("client_virtual_ipv4", "100.110.0.2")
                        .put("discovery_peers", JSONArray(discoveryPeers))
                        .put("http_port", 47989)
                    LanEnrollmentProtocol.configuration(body.toString())
                }
            }

        private fun digest(bytes: ByteArray) = LanEnrollmentProof.encodeHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
