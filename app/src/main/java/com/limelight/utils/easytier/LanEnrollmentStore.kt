package com.limelight.utils.easytier

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Public, authenticated per-host connection information. No private key is exposed here. */
internal data class LanEnrollmentRecord internal constructor(
    val hostUuid: String,
    val hostCertificateSha256: String,
    val clientCertificateSha256: String,
    val clientPublicKeyHex: String,
    val networkName: String,
    val hostPublicKeyHex: String,
    val hostVirtualIpv4: String,
    val clientVirtualIpv4: String,
    val discoveryPeer: String,
    val httpPort: Int,
    internal val storageId: String,
    internal val keyRecordId: String
)

/** A key which has been wrapped and durably recorded before any request is made. */
internal data class LanEnrollmentIdentity internal constructor(
    val hostUuid: String,
    val hostCertificateSha256: String,
    val clientCertificateSha256: String,
    val clientPublicKeyHex: String,
    internal val storageId: String,
    internal val keyRecordId: String
)

/** The previously authenticated state used for a compare-before-commit refresh. */
internal data class ExistingLanEnrollment internal constructor(
    val identity: LanEnrollmentIdentity,
    val activeRecord: LanEnrollmentRecord?
)

/**
 * Authenticated no-backup state for a host already authenticated by GameStream.
 * The caller must establish that provenance; this store never establishes pairing.
 */
internal object LanEnrollmentStore {
    private val lock = Any()
    private const val DIRECTORY = "lan-enrollment-v1"
    private const val ALIAS_PREFIX = "vplus-lan-enrollment-"
    private const val MAX_RECORD = 8192
    private val magic = "VPLANS01".toByteArray(Charsets.US_ASCII)

    fun read(context: Context, hostUuid: String, trustedServerCert: X509Certificate, clientCert: X509Certificate): LanEnrollmentRecord? = synchronized(lock) {
        requireSupported()
        val key = binding(hostUuid, trustedServerCert, clientCert)
        val stored = readStored(context, key) ?: return@synchronized null
        record(stored)
    }

    /** A pending record proves this device started enrollment after a local pairing. */
    internal fun pending(context: Context, hostUuid: String, trustedServerCert: X509Certificate, clientCert: X509Certificate): LanEnrollmentIdentity? = synchronized(lock) {
        requireSupported()
        val stored = readStored(context, binding(hostUuid, trustedServerCert, clientCert)) ?: return@synchronized null
        when (stored.getString("state")) {
            "pending" -> identity(stored).also { withIdentityPrivateKey(context, it) { } }
            "active" -> null
            else -> throw IllegalArgumentException("Invalid enrollment state")
        }
    }

    /** Returns only an already persisted pending or active identity; never creates one. */
    internal fun existing(context: Context, hostUuid: String, trustedServerCert: X509Certificate, clientCert: X509Certificate): ExistingLanEnrollment? = synchronized(lock) {
        requireSupported()
        val stored = readStored(context, binding(hostUuid, trustedServerCert, clientCert)) ?: return@synchronized null
        val prior = ExistingLanEnrollment(identity(stored), record(stored))
        withIdentityPrivateKey(context, prior.identity) { }
        prior
    }

    /** Called only after the selected GameStream host has genuinely paired on the LAN. */
    fun prepare(context: Context, hostUuid: String, trustedServerCert: X509Certificate, clientCert: X509Certificate): LanEnrollmentIdentity = synchronized(lock) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            throw IllegalStateException("Secure enrollment requires Android 6 or later")
        }
        val binding = binding(hostUuid, trustedServerCert, clientCert)
        val existing = readStored(context, binding)
        if (existing != null) {
            val identity = identity(existing)
            withIdentityPrivateKey(context, identity) { }
            return@synchronized identity
        }
        val store = keyStore()
        val alias = ALIAS_PREFIX + binding.storageId
        check(!store.containsAlias(alias)) { "Enrollment state is incomplete" }
        val pair = EasyTierDeviceKey.generate()
        var handle: EnrollmentKeyStoreV1.Handle? = null
        var saved = false
        try {
            val dir = directory(context)
            val keyDir = File(dir, "keys")
            handle = EnrollmentKeyStoreV1.create(context, keyDir, LanEnrollmentProof.decodeHex(binding.hostCertificateSha256), pair.privateKey)
            val json = JSONObject()
                .put("version", 1).put("state", "pending")
                .put("host_uuid", binding.hostUuid)
                .put("host_certificate_sha256", binding.hostCertificateSha256)
                .put("client_certificate_sha256", binding.clientCertificateSha256)
                .put("client_public_key", LanEnrollmentProof.encodeHex(pair.publicKey))
                .put("key_record_id", handle.id)
            Api23.createKey(alias)
            writeStored(context, binding, json)
            saved = true
            // A successful write is not enough: authenticate the exact file and
            // unwrap the stored key before it is used to register with Sunshine.
            val identity = identity(requireNotNull(readStored(context, binding)))
            withIdentityPrivateKey(context, identity) { }
            identity
        } finally {
            if (!saved && handle != null) {
                runCatching { EnrollmentKeyStoreV1.delete(context, File(directory(context), "keys"), handle,
                    LanEnrollmentProof.decodeHex(binding.hostCertificateSha256), pair.publicKey) }
                runCatching { store.deleteEntry(alias) }
            }
            pair.clear()
        }
    }

    fun activate(context: Context, identity: LanEnrollmentIdentity, configuration: LanEnrollmentProtocol.Configuration,
                 expected: ExistingLanEnrollment? = null): LanEnrollmentRecord = synchronized(lock) {
        requireSupported()
        val binding = binding(identity)
        val stored = requireNotNull(readStored(context, binding)) { "Enrollment identity unavailable" }
        require(identity(stored) == identity) { "Enrollment identity changed" }
        if (expected != null) {
            require(expected.identity == identity && record(stored) == expected.activeRecord) { "Enrollment changed during refresh" }
        }
        // Reparse the exact public configuration before it becomes trusted state.
        val config = LanEnrollmentProtocol.configuration(configurationJson(configuration).toString())
        stored.put("state", "active").put("configuration", configurationJson(config))
        writeStored(context, binding, stored)
        val result = requireNotNull(record(requireNotNull(readStored(context, binding))))
        require(result.clientPublicKeyHex == identity.clientPublicKeyHex) { "Enrollment identity changed" }
        result
    }

    fun <T> withPrivateKey(context: Context, record: LanEnrollmentRecord, action: (ByteArray) -> T): T = synchronized(lock) {
        requireSupported()
        val binding = binding(record)
        val current = requireNotNull(this.record(requireNotNull(readStored(context, binding)))) { "Enrollment unavailable" }
        require(current == record) { "Enrollment changed" }
        withIdentityPrivateKey(context, identityFromRecord(current), action)
    }

    internal fun <T> withIdentityPrivateKey(context: Context, identity: LanEnrollmentIdentity, action: (ByteArray) -> T): T = synchronized(lock) {
        requireSupported()
        val binding = binding(identity)
        val stored = requireNotNull(readStored(context, binding)) { "Enrollment identity unavailable" }
        require(identity(stored) == identity) { "Enrollment identity changed" }
        val keyDir = File(directory(context), "keys")
        val handle = EnrollmentKeyStoreV1.reopen(context, keyDir, identity.keyRecordId)
        val privateKey = EnrollmentKeyStoreV1.read(context, keyDir, handle,
            LanEnrollmentProof.decodeHex(identity.hostCertificateSha256), LanEnrollmentProof.decodeHex(identity.clientPublicKeyHex))
        try { action(privateKey) } finally { privateKey.fill(0) }
    }

    private data class Binding(val hostUuid: String, val hostCertificateSha256: String, val clientCertificateSha256: String, val storageId: String)

    private fun binding(hostUuid: String, host: X509Certificate, client: X509Certificate): Binding =
        binding(hostUuid, fingerprint(host), fingerprint(client))

    private fun binding(identity: LanEnrollmentIdentity): Binding =
        binding(identity.hostUuid, identity.hostCertificateSha256, identity.clientCertificateSha256).also { require(it.storageId == identity.storageId) }

    private fun binding(record: LanEnrollmentRecord): Binding =
        binding(record.hostUuid, record.hostCertificateSha256, record.clientCertificateSha256).also { require(it.storageId == record.storageId) }

    private fun binding(hostUuid: String, hostHash: String, clientHash: String): Binding {
        require(hostUuid.length in 1..128 && hostUuid.all { it.code in 0x21..0x7e }) { "Invalid host identity" }
        LanEnrollmentProof.decodeHex(hostHash)
        LanEnrollmentProof.decodeHex(clientHash)
        val material = "VPLUS-LAN-ENROLLMENT-V1\u0000$hostUuid\u0000$hostHash\u0000$clientHash".toByteArray(Charsets.UTF_8)
        return Binding(hostUuid, hostHash, clientHash, LanEnrollmentProof.encodeHex(MessageDigest.getInstance("SHA-256").digest(material)))
    }

    private fun fingerprint(cert: X509Certificate): String = LanEnrollmentProof.encodeHex(MessageDigest.getInstance("SHA-256").digest(cert.encoded))

    private fun identity(json: JSONObject): LanEnrollmentIdentity {
        require(json.getInt("version") == 1)
        val hostUuid = json.getString("host_uuid")
        val hostHash = json.getString("host_certificate_sha256")
        val clientHash = json.getString("client_certificate_sha256")
        val publicKey = json.getString("client_public_key")
        val keyId = json.getString("key_record_id")
        require(LanEnrollmentProof.isUsablePublicKey(LanEnrollmentProof.decodeHex(publicKey)))
        require(keyId.matches(Regex("[0-9a-f]{64}")))
        val binding = binding(hostUuid, hostHash, clientHash)
        return LanEnrollmentIdentity(hostUuid, hostHash, clientHash, publicKey, binding.storageId, keyId)
    }

    private fun identityFromRecord(record: LanEnrollmentRecord) = LanEnrollmentIdentity(record.hostUuid, record.hostCertificateSha256,
        record.clientCertificateSha256, record.clientPublicKeyHex, record.storageId, record.keyRecordId)

    private fun record(json: JSONObject): LanEnrollmentRecord? {
        when (json.getString("state")) {
            "pending" -> return null
            "active" -> Unit
            else -> throw IllegalArgumentException("Invalid enrollment state")
        }
        val id = identity(json)
        val config = LanEnrollmentProtocol.configuration(json.getJSONObject("configuration").toString())
        return LanEnrollmentRecord(id.hostUuid, id.hostCertificateSha256, id.clientCertificateSha256, id.clientPublicKeyHex,
            config.networkName, config.hostPublicKeyHex, config.hostVirtualIpv4, config.clientVirtualIpv4,
            config.discoveryPeer, config.httpPort, id.storageId, id.keyRecordId)
    }

    private fun configurationJson(config: LanEnrollmentProtocol.Configuration) = JSONObject()
        .put("version", 1).put("network_name", config.networkName).put("host_public_key", config.hostPublicKeyHex)
        .put("host_virtual_ipv4", config.hostVirtualIpv4).put("client_virtual_ipv4", config.clientVirtualIpv4)
        .put("discovery_peer", config.discoveryPeer).put("http_port", config.httpPort)

    private fun readStored(context: Context, binding: Binding): JSONObject? {
        val file = AtomicFile(File(directory(context), binding.storageId + ".bin"))
        val alias = ALIAS_PREFIX + binding.storageId
        val exists = file.baseFile.exists()
        val hasKey = keyStore().containsAlias(alias)
        if (!exists && !hasKey) return null
        check(hasKey) { "Enrollment key unavailable" }
        val bytes = file.openRead().use { input ->
            val buffer = ByteArray(MAX_RECORD + 1)
            var length = 0
            while (length < buffer.size) {
                val n = input.read(buffer, length, buffer.size - length)
                if (n < 0) break
                length += n
            }
            require(length in 37..MAX_RECORD) { "Invalid enrollment record" }
            buffer.copyOf(length)
        }
        require(bytes.copyOfRange(0, magic.size).contentEquals(magic)) { "Invalid enrollment record" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, existingKey(alias), GCMParameterSpec(128, bytes.copyOfRange(8, 20)))
        cipher.updateAAD(binding.storageId.toByteArray(Charsets.US_ASCII))
        val plaintext = cipher.doFinal(bytes, 20, bytes.size - 20)
        return try {
            val json = JSONObject(String(plaintext, Charsets.UTF_8))
            val actual = identity(json)
            require(binding(actual) == binding) { "Enrollment identity mismatch" }
            json
        } finally { plaintext.fill(0); bytes.fill(0) }
    }

    private fun writeStored(context: Context, binding: Binding, json: JSONObject) {
        val plaintext = json.toString().toByteArray(Charsets.UTF_8)
        require(plaintext.size <= MAX_RECORD - 36) { "Enrollment record too large" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, existingKey(ALIAS_PREFIX + binding.storageId))
        require(cipher.iv.size == 12)
        cipher.updateAAD(binding.storageId.toByteArray(Charsets.US_ASCII))
        val encrypted = try { cipher.doFinal(plaintext) } finally { plaintext.fill(0) }
        val file = AtomicFile(File(directory(context), binding.storageId + ".bin"))
        val output = file.startWrite()
        try {
            output.write(magic); output.write(cipher.iv); output.write(encrypted); output.fd.sync()
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw IOException("Unable to persist enrollment", e)
        } finally { encrypted.fill(0) }
    }

    private fun directory(context: Context): File {
        val root = context.applicationContext.noBackupFilesDir.canonicalFile
        val dir = File(root, DIRECTORY).canonicalFile
        require(dir.path.startsWith(root.path + File.separator))
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Unable to create enrollment directory")
        return dir
    }

    private fun requireSupported() { check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) { "Secure enrollment requires Android 6 or later" } }
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun existingKey(alias: String): SecretKey = (keyStore().getKey(alias, null) as? SecretKey)
        ?.also { check(it.algorithm == "AES" && it.encoded == null) } ?: throw IllegalStateException("Enrollment key unavailable")

    @RequiresApi(Build.VERSION_CODES.M)
    private object Api23 {
        fun createKey(alias: String) {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
            check(generator.generateKey().encoded == null)
        }
    }
}
