package com.limelight.preferences

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import com.limelight.framegen.FramegenInterceptor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

data class VulkanDriverMetadata(
    val name: String,
    val driverVersion: String,
    val libraryName: String,
    val dirPath: String
)

object FramegenVulkanDriverManager {
    private const val TAG = "Framegen"
    private const val DRIVERS_ROOT_DIR = "vulkan_drivers"
    private const val TMP_DIR_NAME = "adrenotools_tmp"
    private const val MAX_ENTRY_BYTES = 128L * 1024L * 1024L
    private const val MAX_TOTAL_BYTES = 256L * 1024L * 1024L
    private const val MAX_ENTRIES = 256
    private const val ELF_MACHINE_AARCH64 = 183

    fun readMetadata(prefs: SharedPreferences): VulkanDriverMetadata? {
        val dir = prefs.getString(FramegenSettings.PREF_VULKAN_DRIVER_DIR, null)
            ?.takeUnless { it.isBlank() } ?: return null
        val libName = prefs.getString(FramegenSettings.PREF_VULKAN_DRIVER_LIB_NAME, null)
            ?.takeUnless { it.isBlank() } ?: return null
        val file = File(dir, libName)
        if (!file.isFile || file.length() <= 0L) {
            return null
        }
        val label = prefs.getString(FramegenSettings.PREF_VULKAN_DRIVER_LABEL, null)
            ?.takeUnless { it.isBlank() } ?: libName
        val version = prefs.getString(FramegenSettings.PREF_VULKAN_DRIVER_VERSION, null).orEmpty()
        return VulkanDriverMetadata(
            name = label,
            driverVersion = version,
            libraryName = libName,
            dirPath = dir
        )
    }

    fun syncToNative(context: Context, prefs: SharedPreferences) {
        val tmpDir = File(context.codeCacheDir, TMP_DIR_NAME).apply { mkdirs() }
        val nativeLibDir = context.applicationInfo.nativeLibraryDir.orEmpty()
        val meta = readMetadata(prefs)
        val modeCode = FramegenSettings.vulkanDriverModeCode(prefs)
        val scopeCode = FramegenSettings.vulkanDriverScopeCode(prefs)

        FramegenInterceptor.configureVulkanDriver(
            mode = modeCode,
            scope = scopeCode,
            nativeLibDir = ensureTrailingSlash(nativeLibDir),
            tmpLibDir = ensureTrailingSlash(tmpDir.absolutePath),
            customDriverDir = meta?.let { ensureTrailingSlash(it.dirPath) }.orEmpty(),
            customDriverName = meta?.libraryName.orEmpty(),
            customDriverLabel = meta?.name.orEmpty(),
            customDriverVersion = meta?.driverVersion.orEmpty()
        )
    }

    @Throws(IOException::class)
    fun importFromUri(context: Context, prefs: SharedPreferences, uri: Uri): VulkanDriverMetadata {
        val rootDir = File(context.filesDir, DRIVERS_ROOT_DIR).apply { mkdirs() }
        if (!rootDir.isDirectory) {
            throw IOException("Failed to create drivers directory: ${rootDir.absolutePath}")
        }
        val stagingDir = File(rootDir, "staging_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val extracted = context.contentResolver.openInputStream(uri)?.use { stream ->
                extractDriverZip(stream, stagingDir)
            } ?: throw IOException("Unable to open driver archive")

            val activeDir = File(rootDir, "driver_${System.currentTimeMillis()}")
            if (!stagingDir.renameTo(activeDir)) {
                stagingDir.copyRecursively(activeDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            val soFile = File(activeDir, extracted.libraryName)
            soFile.setReadable(true, true)
            soFile.setReadOnly()

            val finalMeta = extracted.copy(dirPath = activeDir.absolutePath)
            val previousDir = prefs.getString(FramegenSettings.PREF_VULKAN_DRIVER_DIR, null)

            prefs.edit {
                putString(FramegenSettings.PREF_VULKAN_DRIVER_DIR, finalMeta.dirPath)
                putString(FramegenSettings.PREF_VULKAN_DRIVER_LIB_NAME, finalMeta.libraryName)
                putString(FramegenSettings.PREF_VULKAN_DRIVER_LABEL, finalMeta.name)
                putString(FramegenSettings.PREF_VULKAN_DRIVER_VERSION, finalMeta.driverVersion)
            }

            // Do not delete an active driver dir if Turnip is already loaded in-process from it
            // (keep only if restart is required? Wait: mmap stays valid on Linux, cleanup old safe dirs).
            if (!previousDir.isNullOrBlank() && previousDir != activeDir.absolutePath) {
                val old = File(previousDir)
                if (old.canonicalPath.startsWith(rootDir.canonicalPath + File.separator)) {
                    runCatching { old.deleteRecursively() }
                }
            }

            syncToNative(context, prefs)
            Log.i(
                TAG,
                "Imported Turnip driver name=\"${finalMeta.name}\" ver=\"${finalMeta.driverVersion}\" " +
                    "lib=${finalMeta.libraryName} dir=${finalMeta.dirPath}"
            )
            return finalMeta
        } catch (t: Throwable) {
            runCatching { stagingDir.deleteRecursively() }
            if (t is IOException) throw t
            throw IOException(t.message ?: t.javaClass.simpleName, t)
        }
    }

    fun clearDriver(context: Context, prefs: SharedPreferences) {
        val rootDir = File(context.filesDir, DRIVERS_ROOT_DIR)
        val previousDir = prefs.getString(FramegenSettings.PREF_VULKAN_DRIVER_DIR, null)
        prefs.edit {
            putString(FramegenSettings.PREF_VULKAN_DRIVER_MODE, FramegenSettings.VULKAN_DRIVER_MODE_SYSTEM)
            remove(FramegenSettings.PREF_VULKAN_DRIVER_DIR)
            remove(FramegenSettings.PREF_VULKAN_DRIVER_LIB_NAME)
            remove(FramegenSettings.PREF_VULKAN_DRIVER_LABEL)
            remove(FramegenSettings.PREF_VULKAN_DRIVER_VERSION)
        }
        if (!previousDir.isNullOrBlank() && rootDir.isDirectory) {
            val old = File(previousDir)
            runCatching {
                if (old.canonicalPath.startsWith(rootDir.canonicalPath + File.separator)) {
                    old.deleteRecursively()
                }
            }
        }
        syncToNative(context, prefs)
        Log.i(TAG, "Cleared Turnip driver and reverted mode to system")
    }

    internal fun ensureTrailingSlash(path: String): String =
        if (path.isNotEmpty() && !path.endsWith('/')) "$path/" else path

    internal fun extractDriverZip(
        inputStream: InputStream,
        targetDir: File,
        maxEntryBytes: Long = MAX_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_TOTAL_BYTES
    ): VulkanDriverMetadata {
        targetDir.mkdirs()
        val canonicalTarget = targetDir.canonicalPath
        val extractedFiles = linkedMapOf<String, File>()
        var metaJsonText: String? = null
        var totalBytes = 0L
        var entryCount = 0

        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount++
                if (entryCount > MAX_ENTRIES) {
                    throw IOException("Driver archive contains too many entries (>$MAX_ENTRIES)")
                }
                val entryName = entry.name
                if (entryName.isBlank() || entryName.startsWith("/") || entryName.startsWith("\\") ||
                    entryName.contains('\u0000')
                ) {
                    throw IOException("Unsafe archive entry path: $entryName")
                }
                // Reject path traversal segments explicitly before canonicalizing.
                val normalizedSegments = entryName.replace('\\', '/').split('/')
                if (normalizedSegments.any { it == ".." }) {
                    throw IOException("Zip Slip rejected: $entryName")
                }

                val outFile = File(targetDir, entryName)
                val canonicalOut = outFile.canonicalPath
                if (canonicalOut != canonicalTarget &&
                    !canonicalOut.startsWith(canonicalTarget + File.separator)
                ) {
                    throw IOException("Zip Slip rejected: $entryName")
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    var entryBytes = 0L
                    val buf = ByteArray(16 * 1024)
                    outFile.outputStream().use { fos ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            entryBytes += n
                            totalBytes += n
                            if (entryBytes > maxEntryBytes) {
                                throw IOException("Archive entry exceeds size limit: $entryName")
                            }
                            if (totalBytes > maxTotalBytes) {
                                throw IOException("Driver archive exceeds total size limit")
                            }
                            fos.write(buf, 0, n)
                        }
                    }
                    extractedFiles[entryName.replace('\\', '/')] = outFile
                    val baseName = entryName.replace('\\', '/').substringAfterLast('/')
                    if (baseName.equals("meta.json", ignoreCase = true) &&
                        !entryName.contains('/')
                    ) {
                        metaJsonText = outFile.readText(Charsets.UTF_8)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val parsedMeta = metaJsonText?.let { parseMetaJson(it) }
        val libName = when {
            parsedMeta != null && parsedMeta.libraryName.isNotBlank() -> {
                validateLibraryName(parsedMeta.libraryName)
            }
            else -> {
                val rootSoFiles = extractedFiles.keys.filter {
                    !it.contains('/') && it.endsWith(".so", ignoreCase = true)
                }
                if (rootSoFiles.size == 1) {
                    validateLibraryName(rootSoFiles.first())
                } else {
                    throw IOException(
                        if (parsedMeta == null) {
                            "Missing meta.json (and could not unambiguously detect a single root .so)"
                        } else {
                            "meta.json is missing libraryName"
                        }
                    )
                }
            }
        }

        val targetSo = File(targetDir, libName)
        if (!targetSo.isFile || targetSo.length() <= 0L) {
            throw IOException("Driver library not found in archive: $libName")
        }
        validateAarch64Elf(targetSo)

        val displayName = parsedMeta?.name?.takeUnless { it.isBlank() }
            ?: libName.removeSuffix(".so")
        val driverVersion = parsedMeta?.driverVersion.orEmpty()

        return VulkanDriverMetadata(
            name = displayName,
            driverVersion = driverVersion,
            libraryName = libName,
            dirPath = targetDir.absolutePath
        )
    }

    internal fun validateLibraryName(raw: String): String {
        val name = raw.trim()
        if (name.isEmpty() || name.contains('/') || name.contains('\\') ||
            name.contains("..") || name.contains('\u0000') ||
            !name.endsWith(".so", ignoreCase = true)
        ) {
            throw IOException("Invalid driver libraryName: $raw")
        }
        return name
    }

    internal data class ParsedMetaJson(
        val name: String,
        val driverVersion: String,
        val libraryName: String
    )

    internal fun parseMetaJson(json: String): ParsedMetaJson {
        fun extractString(key: String): String {
            val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val match = pattern.find(json) ?: return ""
            return unescapeJsonString(match.groupValues[1])
        }
        return ParsedMetaJson(
            name = extractString("name"),
            driverVersion = extractString("driverVersion"),
            libraryName = extractString("libraryName")
        )
    }

    private fun unescapeJsonString(raw: String): String = buildString(raw.length) {
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                i++
                when (val next = raw[i]) {
                    '"' -> append('"')
                    '\\' -> append('\\')
                    '/' -> append('/')
                    'b' -> append('\b')
                    'f' -> append('\u000C')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    'u' -> {
                        if (i + 4 < raw.length) {
                            val code = raw.substring(i + 1, i + 5).toIntOrNull(16)
                            if (code != null) {
                                append(code.toChar())
                                i += 4
                            }
                        }
                    }
                    else -> append(next)
                }
            } else {
                append(c)
            }
            i++
        }
    }

    internal fun validateAarch64Elf(file: File) {
        val header = ByteArray(20)
        val read = file.inputStream().use { it.read(header) }
        if (read < 20) {
            throw IOException("Driver file is too small to be a valid ELF binary")
        }
        val isElf = header[0] == 0x7F.toByte() &&
            header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() &&
            header[3] == 'F'.code.toByte()
        if (!isElf) {
            throw IOException("Driver file is not a valid ELF shared library")
        }
        val elfClass = header[4].toInt() and 0xFF
        val elfData = header[5].toInt() and 0xFF
        if (elfClass != 2 || elfData != 1) {
            throw IOException("Driver ELF must be 64-bit little-endian (class=$elfClass data=$elfData)")
        }
        val machine = ByteBuffer.wrap(header, 18, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        if (machine != ELF_MACHINE_AARCH64) {
            throw IOException("Driver ELF architecture must be arm64-v8a (e_machine=$machine)")
        }
    }
}
