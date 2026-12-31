package com.limelight.utils.easytier

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.annotation.RequiresApi
import androidx.core.util.AtomicFile
import com.limelight.LimeLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Public, authenticated per-host connection information. No private key is exposed here. */
internal data class LanEnrollmentRecord internal constructor(
    val hostUuid: String,
    val hostCertificateSha256: String,
    val clientCertificateSha256: String,
    val enrollmentPublicKeyHex: String,
    val easytierPublicKeyHex: String,
    val networkName: String,
    val hostPublicKeyHex: String,
    val hostVirtualIpv4: String,
    val clientVirtualIpv4: String,
    /** The bound discovery peers in the host's order. */
    val discoveryPeers: List<String>,
    val httpPort: Int,
    internal val storageId: String,
    internal val legacyKeyRecordId: String?,
)

/** A key wrapped and durably recorded before it is submitted for approval. */
internal data class LanEnrollmentIdentity internal constructor(
    val hostUuid: String,
    val hostCertificateSha256: String,
    val clientCertificateSha256: String,
    val clientPublicKeyHex: String,
    internal val storageId: String,
    internal val legacyKeyRecordId: String?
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
    private val _activeRevisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val activeRevisions = _activeRevisions.asStateFlow()
    private const val DIRECTORY = "lan-enrollment-v1"
    private const val ALIAS_PREFIX = "vplus-lan-enrollment-"
    private const val DISCOVERY_PEERS = "discovery_peers"
    private const val MAX_RECORD = 8192
    private val legacyMagic = "VPLANS01".toByteArray(Charsets.US_ASCII)
    private val magic = "VPLANS02".toByteArray(Charsets.US_ASCII)

    fun read(context: Context, hostUuid: String, trustedServerCert: X509Certificate, clientCert: X509Certificate): LanEnrollmentRecord? = synchronized(lock) {
        requireSupported()
        val key = binding(hostUuid, trustedServerCert, clientCert)
        val stored = readStored(context, key) ?: return@synchronized null
        record(stored)
    }

    /** A refresh response may only revoke the exact record sent with that request. */
    fun remove(context: Context, hostUuid: String, hostCert: X509Certificate, clientCert: X509Certificate,
               expected: ExistingLanEnrollment): Boolean = synchronized(lock) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return@synchronized false
        val key = binding(hostUuid, hostCert, clientCert)
        val current = withParent(context, hostUuid, key.storageId) { json, id, _ -> ExistingLanEnrollment(id, record(json)) }
        if (current != expected) return@synchronized false
        deleteRecord(directory(context), current.identity)
        true
    }

    // The old certificate may be gone on the next poll. Keep only its binding ID, never a key.
    private val pendingUnpairs = mutableMapOf<String, String>()

    private fun unpairMarker(context: Context, hostUuid: String) =
        File(File(context.applicationContext.noBackupFilesDir, DIRECTORY), hostHash(hostUuid) + ".unpair")

    fun pairingLost(context: Context, hostUuid: String, hostCert: X509Certificate?,
                    clientCert: () -> X509Certificate): Unit = synchronized(lock) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return@synchronized
        pendingUnpairs.getOrPut(hostUuid) { "" }
        try {
            if (hostCert != null) pendingUnpairs[hostUuid] = binding(hostUuid, hostCert, clientCert()).storageId
        } catch (_: Exception) {
            LimeLog.warning("Could not identify the previous pairing certificate")
        }
        if (!retryUnpair(context, hostUuid)) LimeLog.warning("Remote credential cleanup pending")
    }

    fun retryUnpair(context: Context, hostUuid: String): Boolean = synchronized(lock) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return@synchronized true
        try {
            val marker = unpairMarker(context, hostUuid)
            if (hostUuid !in pendingUnpairs && !marker.exists()) return@synchronized true
            val known = pendingUnpairs[hostUuid]?.takeIf { it.isNotEmpty() }
                ?: marker.takeIf { it.isFile }?.readText()?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            if (!marker.exists()) {
                directory(context)
                marker.writeText(known.orEmpty())
            }
            if (!clearBindings(context, hostUuid, known)) return@synchronized false
            if (marker.exists() && !marker.delete()) return@synchronized false
            pendingUnpairs.remove(hostUuid)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Explicit host deletion also covers old bindings whose pairing certificate was cleared. */
    fun removeHost(context: Context, hostUuid: String, hostCert: X509Certificate? = null,
                   clientCert: X509Certificate? = null, deleteHost: () -> Boolean = { true }): Boolean = synchronized(lock) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return@synchronized deleteHost()
        if (!retryUnpair(context, hostUuid)) return@synchronized false
        val known = if (hostCert != null && clientCert != null) binding(hostUuid, hostCert, clientCert).storageId else null
        // Exclude prepare() until the database row is gone. On failure keep the host for retry.
        clearBindings(context, hostUuid, known) && deleteHost()
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun clearBindings(context: Context, hostUuid: String, known: String?): Boolean {
        val dir = directory(context)
        val names = dir.list() ?: return false
        val suffix = deletionSuffix(hostUuid)
        val parent = Regex("([0-9a-f]{64})(?:[.]bin(?:[.]bak)?|" + Regex.escape(suffix) + ")")
        val ids = names.mapNotNullTo(mutableSetOf()) { parent.matchEntire(it)?.groupValues?.get(1) }
        // A crash before the first commit can leave only an alias or a .new file.
        if (known != null) ids.add(known)
        var complete = true
        for (storageId in ids) {
            var matches = storageId == known || storageId + suffix in names
            try {
                // Authenticate the parent without opening the possibly damaged v1 key file.
                val id = try {
                    withParent(context, hostUuid, storageId) { _, identity, _ -> identity }
                } catch (e: Exception) {
                    // Only the exact certificate binding can be removed without an authenticated
                    // parent. Never guess a legacy child ID, or discard a record on transient errors.
                    if (storageId != known || !permanentReadFailure(e)) throw e
                    deleteParent(dir, hostUuid, storageId)
                    continue
                }
                if (id != null && id.hostUuid == hostUuid) {
                    matches = true
                    deleteRecord(dir, id)
                } else if (id == null && storageId == known &&
                    (File(dir, "$storageId.bin.new").exists() || keyStore().containsAlias(ALIAS_PREFIX + storageId))) {
                    deleteParent(dir, hostUuid, storageId)
                }
            } catch (_: Exception) {
                // An unreadable record of unknown ownership must not block deleting other hosts.
                if (matches) complete = false else LimeLog.warning("Could not identify a saved remote credential")
            }
        }
        return complete
    }

    private class MissingEnrollmentKey : IllegalStateException("Enrollment key missing")

    @RequiresApi(Build.VERSION_CODES.M)
    private fun permanentReadFailure(error: Exception): Boolean =
        error is MissingEnrollmentKey || error is KeyPermanentlyInvalidatedException || error is AEADBadTagException

    private fun deleteRecord(dir: File, id: LanEnrollmentIdentity) {
        // The parent holds the only authenticated v1 key ID. Keep it readable until cleanup succeeds.
        id.legacyKeyRecordId?.let { EnrollmentKeyStoreV1.remove(File(dir, "keys"), it, keyStore()) }
        deleteParent(dir, id.hostUuid, id.storageId)
    }

    private fun hostHash(hostUuid: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(hostUuid.toByteArray(Charsets.UTF_8))
        return LanEnrollmentProof.encodeHex(hash)
    }

    private fun deletionSuffix(hostUuid: String) = "." + hostHash(hostUuid) + ".delete"

    fun retryRemoval(context: Context, hostUuid: String, hostCert: X509Certificate,
                     clientCert: X509Certificate): Boolean = synchronized(lock) {
        requireSupported()
        finishPendingDeletion(directory(context), hostUuid, binding(hostUuid, hostCert, clientCert).storageId)
    }

    private fun finishPendingDeletion(dir: File, hostUuid: String, storageId: String): Boolean {
        if (!File(dir, storageId + deletionSuffix(hostUuid)).isFile) return false
        deleteParent(dir, hostUuid, storageId)
        return true
    }

    private fun deleteParent(dir: File, hostUuid: String, storageId: String) {
        // This empty marker survives a failed unlink. No key or plaintext host ID is stored.
        val marker = File(dir, storageId + deletionSuffix(hostUuid))
        check(marker.createNewFile() || marker.isFile)
        val store = keyStore()
        val alias = ALIAS_PREFIX + storageId
        if (store.containsAlias(alias)) store.deleteEntry(alias)
        check(!store.containsAlias(alias))
        val file = AtomicFile(File(dir, "$storageId.bin"))
        file.delete()
        check(!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists() && !File(file.baseFile.path + ".new").exists())
        check(marker.delete())
        val revisions = _activeRevisions.value
        _activeRevisions.value = revisions + (hostUuid to ((revisions[hostUuid] ?: 0L) + 1))
    }

    /** A pending record holds the local identity for an incomplete enrollment. */
    internal fun pending(context: Context, hostUuid: String, trustedServerCert: X509Certificate, clientCert: X509Certificate): LanEnrollmentIdentity? = synchronized(lock) {
        requireSupported()
        val stored = readStored(context, binding(hostUuid, trustedServerCert, clientCert)) ?: return@synchronized null
        when (stored.getString("state")) {
            "pending" -> identity(stored)
            "active" -> null
            else -> throw IllegalArgumentException("Invalid enrollment state")
        }
    }

    /** Returns only an already persisted pending or active identity; never creates one. */
    internal fun existing(context: Context, hostUuid: String, trustedServerCert: X509Certificate, clientCert: X509Certificate): ExistingLanEnrollment? = synchronized(lock) {
        requireSupported()
        val stored = readStored(context, binding(hostUuid, trustedServerCert, clientCert)) ?: return@synchronized null
        ExistingLanEnrollment(identity(stored), record(stored))
    }

    /** Called after the pinned GameStream host accepts the LAN enrollment challenge. */
    fun prepare(context: Context, hostUuid: String, trustedServerCert: X509Certificate, clientCert: X509Certificate,
                checkPairing: () -> Unit): LanEnrollmentIdentity = synchronized(lock) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            throw IllegalStateException("Secure enrollment requires Android 6 or later")
        }
        // removeHost holds this same lock through deletion of the database row.
        checkPairing()
        val binding = binding(hostUuid, trustedServerCert, clientCert)
        val existing = readStored(context, binding)
        if (existing != null) return@synchronized identity(existing)
        val alias = ALIAS_PREFIX + binding.storageId
        // An alias without a committed record can be left by interrupted creation.
        // Never replace it or recreate the identity when a record already exists.
        if (!keyStore().containsAlias(alias)) Api23.createKey(alias)
        EasyTierDeviceKey.generate().use { pair ->
            val pending = JSONObject()
                .put("version", 2).put("state", "pending")
                .put("host_uuid", binding.hostUuid)
                .put("host_certificate_sha256", binding.hostCertificateSha256)
                .put("client_certificate_sha256", binding.clientCertificateSha256)
                .put("client_public_key", LanEnrollmentProof.encodeHex(pair.publicKey))
            writeStored(context, binding, pending, pair.privateKey)

            // Authenticate the committed record before Sunshine can grant this key.
            val identity = identity(requireNotNull(readStored(context, binding)))
            require(identity.clientPublicKeyHex == pending.getString("client_public_key")) { "Enrollment identity changed" }
            identity
        }
    }

    fun activate(context: Context, identity: LanEnrollmentIdentity, configuration: LanEnrollmentProtocol.Configuration,
                 expected: ExistingLanEnrollment? = null): LanEnrollmentRecord = synchronized(lock) {
        requireSupported()
        val binding = binding(identity)
        requireNotNull(withStored(context, binding) { stored, privateKey ->
            require(identity(stored) == identity) { "Enrollment identity changed" }
            val previous = record(stored)
            if (expected != null) {
                require(expected.identity == identity && previous == expected.activeRecord) { "Enrollment changed during refresh" }
            }
            // Reparse the exact public configuration before it becomes trusted state.
            val config = LanEnrollmentProtocol.configuration(configurationJson(configuration).toString())
            stored.put("state", "active").put("configuration", configurationJson(config))
            stored.remove(DISCOVERY_PEERS)
            val expectedRecord = requireNotNull(record(stored))
            if (previous == expectedRecord) return@withStored previous
            writeStored(context, binding, stored, privateKey)
            val result = requireNotNull(record(requireNotNull(readStored(context, binding))))
            require(result.enrollmentPublicKeyHex == identity.clientPublicKeyHex) { "Enrollment identity changed" }
            require(result == expectedRecord) { "Enrollment configuration was not committed" }
            if (result != previous) {
                val revisions = _activeRevisions.value
                _activeRevisions.value = revisions + (identity.hostUuid to ((revisions[identity.hostUuid] ?: 0L) + 1))
            }
            result
        }) { "Enrollment identity unavailable" }
    }

    fun <T> withPrivateKey(context: Context, record: LanEnrollmentRecord, action: (ByteArray) -> T): T = synchronized(lock) {
        requireSupported()
        withStored(context, binding(record)) { stored, privateKey ->
            require(this.record(stored) == record) { "Enrollment changed" }
            val configured = storedConfiguration(stored).clientPrivateKeyHex
            val runtimeKey = if (configured.isEmpty()) {
                privateKey
            } else {
                LanEnrollmentProof.decodeHex(configured)
            }
            try {
                return@synchronized action(runtimeKey)
            } finally {
                if (runtimeKey !== privateKey) runtimeKey.fill(0)
            }
        }
        throw IllegalStateException("Enrollment unavailable")
    }

    internal fun <T> withIdentityPrivateKey(context: Context, identity: LanEnrollmentIdentity, action: (ByteArray) -> T): T = synchronized(lock) {
        requireSupported()
        withStored(context, binding(identity)) { stored, privateKey ->
            require(identity(stored) == identity) { "Enrollment identity changed" }
            return@synchronized action(privateKey)
        }
        throw IllegalStateException("Enrollment identity unavailable")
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
        val keyId = when (json.getInt("version")) {
            1 -> json.getString("key_record_id").also { require(it.matches(Regex("[0-9a-f]{64}"))) }
            2 -> null
            else -> throw IllegalArgumentException("Invalid enrollment record version")
        }
        val hostUuid = json.getString("host_uuid")
        val hostHash = json.getString("host_certificate_sha256")
        val clientHash = json.getString("client_certificate_sha256")
        val publicKey = json.getString("client_public_key")
        require(LanEnrollmentProof.isUsablePublicKey(LanEnrollmentProof.decodeHex(publicKey)))
        val binding = binding(hostUuid, hostHash, clientHash)
        return LanEnrollmentIdentity(hostUuid, hostHash, clientHash, publicKey, binding.storageId, keyId)
    }

    private fun record(json: JSONObject): LanEnrollmentRecord? {
        when (json.getString("state")) {
            "pending" -> return null
            "active" -> Unit
            else -> throw IllegalArgumentException("Invalid enrollment state")
        }
        val id = identity(json)
        val config = storedConfiguration(json)
        return LanEnrollmentRecord(id.hostUuid, id.hostCertificateSha256, id.clientCertificateSha256, id.clientPublicKeyHex,
            config.clientPublicKeyHex,
            config.networkName, config.hostPublicKeyHex, config.hostVirtualIpv4, config.clientVirtualIpv4,
            config.discoveryPeers, config.httpPort, id.storageId, id.legacyKeyRecordId)
    }

    /** The saved configuration in the list format. An earlier version kept the first peer in the configuration and the whole list beside it. */
    internal fun storedConfiguration(record: JSONObject): LanEnrollmentProtocol.Configuration {
        val configuration = record.getJSONObject("configuration")
        if (!configuration.has("client_public_key")) {
            configuration.put("client_public_key", identity(record).clientPublicKeyHex)
                .put("client_private_key", "")
        }
        if (configuration.has("discovery_peer")) {
            require(!configuration.has("discovery_peers")) { "Invalid stored discovery peers" }
            val primary = configuration.getString("discovery_peer")
            val peers = if (record.has(DISCOVERY_PEERS)) {
                val saved = record.getJSONArray(DISCOVERY_PEERS)
                require(saved.length() in 2..LanEnrollmentProtocol.MAX_DISCOVERY_PEERS) { "Invalid stored discovery peers" }
                val endpoints = List(saved.length()) { index ->
                    requireNotNull(saved.get(index) as? String) { "Invalid stored discovery peer" }
                }
                // A list that does not start with the configured peer was never used.
                endpoints.takeIf { it.first() == primary } ?: listOf(primary)
            } else listOf(primary)
            configuration.remove("discovery_peer")
            configuration.put("discovery_peers", JSONArray(peers))
        }
        return LanEnrollmentProtocol.configuration(configuration.toString())
    }

    private fun configurationJson(config: LanEnrollmentProtocol.Configuration) = JSONObject()
        .put("version", 1).put("network_name", config.networkName).put("host_public_key", config.hostPublicKeyHex)
        .put("client_public_key", config.clientPublicKeyHex).put("client_private_key", config.clientPrivateKeyHex)
        .put("host_virtual_ipv4", config.hostVirtualIpv4).put("client_virtual_ipv4", config.clientVirtualIpv4)
        .put("discovery_peers", JSONArray(config.discoveryPeers)).put("http_port", config.httpPort)

    private fun readStored(context: Context, binding: Binding): JSONObject? =
        withStored(context, binding) { json, _ -> json }

    private inline fun <T> withStored(context: Context, binding: Binding, action: (JSONObject, ByteArray) -> T): T? {
        // Finish the previous unpair before a new invitation can read or replace this host's keys.
        check(retryUnpair(context, binding.hostUuid)) { "Remote credential cleanup pending" }
        return withParent(context, binding.hostUuid, binding.storageId) { json, actual, plain ->
            require(binding(actual) == binding) { "Enrollment identity mismatch" }
            val publicKey = LanEnrollmentProof.decodeHex(actual.clientPublicKeyHex)
            val keyRecordId = actual.legacyKeyRecordId
            val privateKey = if (keyRecordId == null) {
                plain.copyOfRange(0, EasyTierDeviceKey.KEY_BYTES)
            } else {
                val keyDir = File(directory(context), "keys")
                EnrollmentKeyStoreV1.read(context, keyDir, keyRecordId, LanEnrollmentProof.decodeHex(actual.hostCertificateSha256), publicKey)
            }
            try {
                check(keyRecordId != null || EasyTierDeviceKey.matches(privateKey, publicKey)) {
                    "Enrollment key does not match its public identity"
                }
                action(json, privateKey)
            } finally { privateKey.fill(0) }
        }
    }

    private inline fun <T> withParent(context: Context, hostUuid: String, storageId: String,
                                     action: (JSONObject, LanEnrollmentIdentity, ByteArray) -> T): T? {
        val dir = directory(context)
        if (finishPendingDeletion(dir, hostUuid, storageId)) return null
        val file = AtomicFile(File(dir, "$storageId.bin"))
        val input = try {
            file.openRead()
        } catch (e: FileNotFoundException) {
            // AtomicFile restores a legacy .bak before opening. An uncommitted .new
            // alone has never been returned to the caller for use on the wire.
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw e
            return null
        }

        val buffer = ByteArray(MAX_RECORD + 1)
        try {
            val size = input.use { stream ->
                var length = 0
                while (length < buffer.size) {
                    val n = stream.read(buffer, length, buffer.size - length)
                    if (n < 0) break
                    length += n
                }
                length
            }
            require(size in 37..MAX_RECORD) { "Invalid enrollment record" }
            val header = buffer.copyOfRange(0, magic.size)
            val legacy = header.contentEquals(legacyMagic)
            require(legacy || header.contentEquals(magic)) { "Invalid enrollment record" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, existingKey(ALIAS_PREFIX + storageId), GCMParameterSpec(128, buffer.copyOfRange(8, 20)))
            cipher.updateAAD(storageId.toByteArray(Charsets.US_ASCII))
            if (!legacy) cipher.updateAAD(magic)
            val plain = cipher.doFinal(buffer, 20, size - 20)
            try {
                val keyLength = if (legacy) 0 else EasyTierDeviceKey.KEY_BYTES
                require(plain.size > keyLength) { "Invalid enrollment record" }
                val json = JSONObject(String(plain, keyLength, plain.size - keyLength, Charsets.UTF_8))
                val actual = identity(json)
                require(actual.storageId == storageId && (actual.legacyKeyRecordId != null) == legacy) { "Enrollment identity mismatch" }
                return action(json, actual, plain)
            } finally { plain.fill(0) }
        } finally { buffer.fill(0) }
    }

    private fun writeStored(context: Context, binding: Binding, json: JSONObject, privateKey: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val legacy = json.getInt("version") == 1
        val metadata = json.toString().toByteArray(Charsets.UTF_8)
        val plaintext = if (legacy) metadata else privateKey + metadata
        val encrypted = try {
            require(plaintext.size <= MAX_RECORD - 36) { "Enrollment record too large" }
            cipher.init(Cipher.ENCRYPT_MODE, existingKey(ALIAS_PREFIX + binding.storageId))
            require(cipher.iv.size == 12)
            cipher.updateAAD(binding.storageId.toByteArray(Charsets.US_ASCII))
            if (!legacy) cipher.updateAAD(magic)
            cipher.doFinal(plaintext)
        } finally { plaintext.fill(0) }
        try {
            val file = AtomicFile(File(directory(context), binding.storageId + ".bin"))
            val output = file.startWrite()
            try {
                output.write(if (legacy) legacyMagic else magic)
                output.write(cipher.iv)
                output.write(encrypted)
                output.fd.sync()
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw IOException("Unable to persist enrollment", e)
            }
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
    private fun existingKey(alias: String): SecretKey {
        val store = keyStore()
        val key = store.getKey(alias, null)
        if (key == null && !store.containsAlias(alias)) throw MissingEnrollmentKey()
        check(key is SecretKey && key.algorithm == "AES" && key.encoded == null) { "Enrollment key unavailable" }
        return key
    }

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
