package com.limelight.utils.easytier

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import org.bouncycastle.math.ec.rfc7748.X25519
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Experimental local key wrapping only; it does not enable enrollment or select a host. */
@Keep
internal object EnrollmentKeyStoreV1 {
    private const val PREFIX = "vplus-ez-enrollment-v1-"
    private const val FILE_SUFFIX = ".v1"
    private const val KEY_SIZE = 32
    private const val UNSUPPORTED_SDK = "Secure enrollment key storage requires Android 6 or later"
    private const val ID_BYTES = 32
    private const val IV_SIZE = 12
    private const val TAG_BITS = 128
    private const val FILE_SIZE = 8 + 1 + 32 + 32 + IV_SIZE + 32 + TAG_BITS / 8
    private val magic = "VPEZKEY1".toByteArray(StandardCharsets.US_ASCII)
    private val aadLabel = "VPLUS-ENROLL-KEY-STORE-V1\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val idPattern = Regex("[0-9a-f]{64}")
    private val lock = Any()

    /** An identifier is not a bearer credential; callers must retain the authenticated host hash separately. */
    @Keep
    class Handle internal constructor(val id: String, internal val device: Long, internal val inode: Long)

    internal fun requireSupportedSdk(sdk: Int) {
        check(sdk >= Build.VERSION_CODES.M) { UNSUPPORTED_SDK }
    }

    fun create(context: Context, directory: File, hostCertificateHash: ByteArray, clientPrivateKey: ByteArray): Handle {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) throw IllegalStateException(UNSUPPORTED_SDK)
        return Api23.create(context, directory, hostCertificateHash, clientPrivateKey)
    }

    /** Reopen a previously created record by its non-secret ID; authentication occurs in [read]. */
    fun reopen(context: Context, directory: File, id: String): Handle {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) throw IllegalStateException(UNSUPPORTED_SDK)
        return Api23.reopen(context, directory, id)
    }

    /** Caller owns the returned plaintext array and must clear it after use. */
    fun read(context: Context, directory: File, handle: Handle, hostCertificateHash: ByteArray, clientPublicKey: ByteArray): ByteArray {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) throw IllegalStateException(UNSUPPORTED_SDK)
        return Api23.read(context, directory, handle, hostCertificateHash, clientPublicKey)
    }

    /** Authenticate the record before removing its keystore alias and the same inode. */
    fun delete(context: Context, directory: File, handle: Handle, hostCertificateHash: ByteArray, clientPublicKey: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) throw IllegalStateException(UNSUPPORTED_SDK)
        return Api23.delete(context, directory, handle, hostCertificateHash, clientPublicKey)
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private object Api23 {
        fun create(context: Context, directory: File, hostHash: ByteArray, privateKey: ByteArray): Handle = synchronized(lock) {
            require(hostHash.size == 32 && privateKey.size == KEY_SIZE)
            val secret = privateKey.copyOf()
            val hostSnapshot = hostHash.copyOf()
            val publicKey = ByteArray(KEY_SIZE)
            try {
                requireHostHash(hostSnapshot)
                requireNonzeroScalar(secret)
                X25519.generatePublicKey(secret, 0, publicKey, 0)
                val dir = restrictedDirectory(context, directory, create = true)
                val store = keystore()
                val random = SecureRandom()
                repeat(16) {
                    val id = randomId(random)
                    require(idPattern.matches(id))
                    val file = recordFile(dir, id)
                    val fd = try {
                        Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, 384)
                    } catch (e: android.system.ErrnoException) {
                        if (e.errno == OsConstants.EEXIST) return@repeat
                        throw IOException("Unable to reserve enrollment record", e)
                    }
                    val stat = try { Os.fstat(fd) } catch (e: Throwable) {
                        runCatching { Os.close(fd) }
                        throw IOException("Unable to inspect reserved enrollment record", e)
                    }
                    val handle = Handle(id, stat.st_dev, stat.st_ino)
                    var generated = false
                    try {
                        val alias = PREFIX + id
                        if (store.containsAlias(alias)) {
                            runCatching { Os.close(fd) }
                            unlinkIfSame(file, handle)
                            return@repeat
                        }
                        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                        generator.init(KeyGenParameterSpec.Builder(alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                            .setKeySize(256)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setRandomizedEncryptionRequired(true)
                            .build())
                        val key = generator.generateKey()
                        generated = true
                        check(key.encoded == null) { "Keystore key must be non-exportable" }
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.ENCRYPT_MODE, key)
                        val iv = cipher.iv
                        check(iv.size == IV_SIZE)
                        val aad = aad(id, hostSnapshot, publicKey)
                        val encrypted: ByteArray
                        try {
                            cipher.updateAAD(aad)
                            encrypted = cipher.doFinal(secret)
                        } finally {
                            aad.fill(0)
                        }
                        check(encrypted.size == KEY_SIZE + TAG_BITS / 8)
                        try {
                            FileOutputStream(fd).use { out ->
                                out.write(magic)
                                out.write(1)
                                out.write(hostSnapshot)
                                out.write(publicKey)
                                out.write(iv)
                                out.write(encrypted)
                                out.fd.sync()
                            }
                        } finally {
                            encrypted.fill(0)
                        }
                        return@synchronized handle
                    } catch (e: Throwable) {
                        runCatching { Os.close(fd) }
                        var cleanupError: Throwable? = null
                        if (generated) {
                            try { store.deleteEntry(PREFIX + id) } catch (failure: Throwable) { cleanupError = failure }
                        }
                        try { unlinkIfSame(file, handle) } catch (failure: Throwable) {
                            if (cleanupError == null) cleanupError = failure else cleanupError.addSuppressed(failure)
                        }
                        if (cleanupError != null) {
                            e.addSuppressed(cleanupError)
                            throw IllegalStateException("Unable to clean up an incomplete enrollment key", e)
                        }
                        throw e
                    }
                }
                throw IOException("Unable to allocate enrollment identifier")
            } finally {
                secret.fill(0)
                hostSnapshot.fill(0)
                publicKey.fill(0)
            }
        }

        fun reopen(context: Context, directory: File, id: String): Handle = synchronized(lock) {
            val dir = restrictedDirectory(context, directory, create = false)
            require(idPattern.matches(id))
            val fd = Os.open(recordFile(dir, id).path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
            try {
                val stat = Os.fstat(fd)
                check(OsConstants.S_ISREG(stat.st_mode))
                Handle(id, stat.st_dev, stat.st_ino)
            } finally { Os.close(fd) }
        }

        fun read(context: Context, directory: File, handle: Handle, hostHash: ByteArray, clientPublic: ByteArray): ByteArray = synchronized(lock) {
            require(hostHash.size == 32 && clientPublic.size == KEY_SIZE && idPattern.matches(handle.id))
            val hostSnapshot = hostHash.copyOf()
            val publicSnapshot = clientPublic.copyOf()
            requireHostHash(hostSnapshot)
            val dir = restrictedDirectory(context, directory, create = false)
            val file = recordFile(dir, handle.id)
            val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
            val record = ByteArray(FILE_SIZE)
            var plain: ByteArray? = null
            try {
                val stat = Os.fstat(fd)
                requireSameFile(stat.st_dev, stat.st_ino, handle)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size == FILE_SIZE.toLong())
                FileInputStream(fd).use { input ->
                    var read = 0
                    while (read < record.size) {
                        val n = input.read(record, read, record.size - read)
                        if (n <= 0) throw IOException("Invalid enrollment record")
                        read += n
                    }
                    if (input.read() != -1) throw IOException("Invalid enrollment record")
                }
                check(record.copyOfRange(0, 8).contentEquals(magic) && record[8] == 1.toByte())
                val storedHost = record.copyOfRange(9, 41)
                val storedPublic = record.copyOfRange(41, 73)
                check(org.bouncycastle.util.Arrays.constantTimeAreEqual(hostSnapshot, storedHost))
                check(org.bouncycastle.util.Arrays.constantTimeAreEqual(publicSnapshot, storedPublic))
                val iv = record.copyOfRange(73, 85)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, existingKey(handle.id), GCMParameterSpec(TAG_BITS, iv))
                val aad = aad(handle.id, hostSnapshot, publicSnapshot)
                try {
                    cipher.updateAAD(aad)
                    plain = cipher.doFinal(record, 85, record.size - 85)
                } finally { aad.fill(0) }
                val result = requireNotNull(plain)
                check(result.size == KEY_SIZE)
                requireNonzeroScalar(result)
                val derived = ByteArray(KEY_SIZE)
                try {
                    X25519.generatePublicKey(result, 0, derived, 0)
                    check(org.bouncycastle.util.Arrays.constantTimeAreEqual(publicSnapshot, derived))
                } finally { derived.fill(0) }
                plain = null
                result
            } finally {
                runCatching { Os.close(fd) }
                record.fill(0)
                hostSnapshot.fill(0)
                publicSnapshot.fill(0)
                plain?.fill(0)
            }
        }

        fun delete(context: Context, directory: File, handle: Handle, hostHash: ByteArray, clientPublic: ByteArray): Boolean = synchronized(lock) {
            require(idPattern.matches(handle.id))
            val dir = restrictedDirectory(context, directory, create = false)
            val file = recordFile(dir, handle.id)
            val stat = try { Os.lstat(file.path) } catch (e: android.system.ErrnoException) {
                if (e.errno == OsConstants.ENOENT) return@synchronized false
                throw IOException("Unable to inspect enrollment record", e)
            }
            requireSameFile(stat.st_dev, stat.st_ino, handle)
            check(OsConstants.S_ISREG(stat.st_mode))
            val authenticatedPrivate = read(context, directory, handle, hostHash, clientPublic)
            authenticatedPrivate.fill(0)
            keystore().deleteEntry(PREFIX + handle.id)
            unlinkIfSame(file, handle)
            true
        }

        private fun existingKey(id: String): SecretKey {
            val key = keystore().getKey(PREFIX + id, null) as? SecretKey
                ?: throw IllegalStateException("Enrollment keystore key unavailable")
            check(key.algorithm == "AES" && key.encoded == null)
            return key
        }

        private fun keystore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        private fun restrictedDirectory(context: Context, directory: File, create: Boolean): File {
            val root = context.applicationContext.noBackupFilesDir.canonicalFile
            val dir = directory.canonicalFile
            require(dir.path.startsWith(root.path + File.separator))
            if (create && !dir.isDirectory && !dir.mkdirs()) throw IOException("Unable to create enrollment directory")
            check(dir.isDirectory)
            return dir
        }

        private fun recordFile(dir: File, id: String): File {
            require(idPattern.matches(id))
            return File(dir, id + FILE_SUFFIX)
        }

        private fun requireSameFile(device: Long, inode: Long, handle: Handle) {
            check(device == handle.device && inode == handle.inode) { "Enrollment record changed" }
        }

        private fun unlinkIfSame(file: File, handle: Handle) {
            val stat = Os.lstat(file.path)
            requireSameFile(stat.st_dev, stat.st_ino, handle)
            check(OsConstants.S_ISREG(stat.st_mode))
            Os.remove(file.path)
        }
    }

    private fun aad(id: String, hostHash: ByteArray, publicKey: ByteArray): ByteArray =
        aadLabel + magic + byteArrayOf(1) + id.toByteArray(StandardCharsets.US_ASCII) + hostHash + publicKey

    private fun randomId(random: SecureRandom): String {
        val bytes = ByteArray(ID_BYTES)
        random.nextBytes(bytes)
        val alphabet = "0123456789abcdef"
        return buildString(ID_BYTES * 2) {
            for (b in bytes) {
                val n = b.toInt() and 0xff
                append(alphabet[n ushr 4]).append(alphabet[n and 15])
            }
        }
    }

    private fun requireNonzeroScalar(key: ByteArray) {
        require(key.size == KEY_SIZE)
        var result = 0
        for (i in key.indices) {
            var b = key[i].toInt() and 0xff
            if (i == 0) b = b and 0xf8
            if (i == KEY_SIZE - 1) b = b and 0x3f
            result = result or b
        }
        require(result != 0)
    }

    private fun requireHostHash(hash: ByteArray) {
        require(hash.size == 32 && hash.any { it != 0.toByte() })
    }
}
