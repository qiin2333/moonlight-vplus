package com.limelight.utils.easytier

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Reads the wrapped private key from an existing v1 enrollment. */
internal object EnrollmentKeyStoreV1 {
    private const val PREFIX = "vplus-ez-enrollment-v1-"
    private const val KEY_SIZE = 32
    private const val TAG_BITS = 128
    private const val FILE_SIZE = 8 + 1 + 32 + 32 + 12 + 32 + TAG_BITS / 8
    private val magic = "VPEZKEY1".toByteArray(Charsets.US_ASCII)
    private val aadLabel = "VPLUS-ENROLL-KEY-STORE-V1\u0000".toByteArray(Charsets.US_ASCII)
    private val idPattern = Regex("[0-9a-f]{64}")

    fun remove(directory: File, id: String, store: KeyStore) {
        require(idPattern.matches(id))
        val file = File(directory, "$id.v1")
        val alias = PREFIX + id
        if (store.containsAlias(alias)) store.deleteEntry(alias)
        check(!store.containsAlias(alias))
        check(file.delete() || !file.exists())
    }

    internal fun requireSupportedSdk(sdk: Int) {
        check(sdk >= Build.VERSION_CODES.M) { "Secure enrollment key storage requires Android 6 or later" }
    }

    /** Caller owns the returned plaintext array and must clear it after use. */
    fun read(context: Context, directory: File, id: String, hostHash: ByteArray, clientPublic: ByteArray): ByteArray {
        requireSupportedSdk(Build.VERSION.SDK_INT)
        require(idPattern.matches(id))
        require(hostHash.size == 32 && hostHash.any { it != 0.toByte() } && clientPublic.size == KEY_SIZE)

        val root = context.applicationContext.noBackupFilesDir.canonicalFile
        val dir = directory.canonicalFile
        require(dir.path.startsWith(root.path + File.separator) && dir.isDirectory)
        val file = File(dir, "$id.v1")
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        val record = ByteArray(FILE_SIZE)
        var plain: ByteArray? = null
        try {
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size == FILE_SIZE.toLong())
            FileInputStream(fd).use { input ->
                var offset = 0
                while (offset < record.size) {
                    val size = input.read(record, offset, record.size - offset)
                    if (size <= 0) throw IOException("Invalid enrollment record")
                    offset += size
                }
                if (input.read() != -1) throw IOException("Invalid enrollment record")
            }
            check(record.copyOfRange(0, 8).contentEquals(magic) && record[8] == 1.toByte())
            check(MessageDigest.isEqual(hostHash, record.copyOfRange(9, 41)))
            check(MessageDigest.isEqual(clientPublic, record.copyOfRange(41, 73)))

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, existingKey(id), GCMParameterSpec(TAG_BITS, record.copyOfRange(73, 85)))
            val aad = aadLabel + magic + byteArrayOf(1) + id.toByteArray(Charsets.US_ASCII) + hostHash + clientPublic
            try {
                cipher.updateAAD(aad)
                plain = cipher.doFinal(record, 85, record.size - 85)
            } finally {
                aad.fill(0)
            }
            val key = requireNotNull(plain)
            requireNonzeroScalar(key)
            check(EasyTierDeviceKey.matches(key, clientPublic))
            plain = null
            return key
        } finally {
            runCatching { Os.close(fd) }
            record.fill(0)
            plain?.fill(0)
        }
    }

    private fun existingKey(id: String): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(PREFIX + id, null) as? SecretKey)
            ?.also { check(it.algorithm == "AES" && it.encoded == null) }
            ?: throw IllegalStateException("Enrollment keystore key unavailable")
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
}
