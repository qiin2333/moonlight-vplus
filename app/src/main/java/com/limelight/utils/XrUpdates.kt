package com.limelight.utils

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/** XR releases are prereleases. Never consult the stable channel or pick the first APK. */
internal object XrUpdates {
    private const val BASE = "https://github.com/qiin2333/moonlight-vplus/releases"
    private val tag = Regex("""xr-preview\.([1-9][0-9]{0,5})""")
    private val digest = Regex("[0-9a-f]{64}")

    private fun number(version: String) = tag.matchEntire(version)?.groupValues?.get(1)?.toInt()

    fun newer(current: String, candidate: String): Boolean {
        val installed = number(current) ?: return false
        return (number(candidate) ?: 0) > installed
    }

    fun fetch(phone: Boolean, load: (Int) -> String?): UpdateMetadata? {
        // Pages are ordered by release creation. Look past unrelated stable releases.
        for (page in 1..5) {
            val json = load(page) ?: return null
            val releases = runCatching { JsonParser.parseString(json).asJsonArray }.getOrNull() ?: return null
            val latest = releases.mapNotNull { entry ->
                runCatching { parse(entry.asJsonObject, phone) }.getOrNull()
            }.maxByOrNull { number(it.version)!! }
            if (latest != null || releases.size() < 20) return latest
        }
        return null
    }

    private fun parse(release: JsonObject, phone: Boolean): UpdateMetadata? {
        if (release["draft"].asBoolean || !release["prerelease"].asBoolean) return null
        val version = release["tag_name"].asString
        val n = number(version) ?: return null
        val target = if (phone) "Phone" else "Headset"
        val name = "Moonlight-VPlus-XR-$target-preview.$n.apk"
        val url = "$BASE/download/$version/$name"
        val apk = release["assets"].asJsonArray.map { it.asJsonObject }.singleOrNull {
            it["name"].asString == name
        } ?: return null
        if (apk["state"].asString != "uploaded" || apk["browser_download_url"].asString != url) return null
        val hash = apk["digest"].asString
        val size = apk["size"].asLong
        if (!hash.startsWith("sha256:") || !digest.matches(hash.substring(7)) || size <= 0) return null
        return UpdateMetadata("xr", version, release["body"]?.takeUnless { it.isJsonNull }?.asString,
            "$BASE/tag/$version", name, listOf(url), hash.substring(7), size)
    }

    @Suppress("DEPRECATION")
    fun acceptsApk(context: Context, uri: Uri): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return runCatching {
            val file = File.createTempFile("xr-update-", ".apk", context.cacheDir)
            try {
                checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                val pm = context.packageManager
                val flags = PackageManager.GET_SIGNING_CERTIFICATES
                val current = pm.getPackageInfo(context.packageName, flags)
                val next = checkNotNull(pm.getPackageArchiveInfo(file.path, flags))
                val signer = checkNotNull(current.signingInfo?.apkContentsSigners?.singleOrNull())
                next.packageName == current.packageName && next.longVersionCode > current.longVersionCode &&
                    newer(current.versionName.orEmpty(), next.versionName.orEmpty()) &&
                    signer == next.signingInfo?.apkContentsSigners?.singleOrNull()
            } finally {
                file.delete()
            }
        }.getOrDefault(false)
    }
}
