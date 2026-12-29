package com.limelight.utils

import org.junit.Assert.*
import org.junit.Test

class XrUpdatesTest {
    private fun asset(device: String, n: Int): String {
        val name = "Moonlight-VPlus-XR-$device-preview.$n.apk"
        val base = "https://github.com/qiin2333/moonlight-vplus/releases/download"
        return """{"name":"$name","size":123,"digest":"sha256:${"a".repeat(64)}","state":"uploaded",
            "browser_download_url":"$base/xr-preview.$n/$name"}"""
    }

    private fun release(n: Int) = """{"tag_name":"xr-preview.$n","draft":false,"prerelease":true,
        "assets":[${asset("Headset", n)},${asset("Phone", n)}]}"""

    @Test fun independentChannelsSelectExactAsset() {
        val feed = """[{"tag_name":"v99.0"},${release(10)},${release(2)}]"""
        for ((phone, device) in listOf(true to "Phone", false to "Headset")) {
            val result = checkNotNull(XrUpdates.fetch(phone) { feed })
            assertEquals("xr-preview.10", result.version)
            assertEquals("Moonlight-VPlus-XR-$device-preview.10.apk", result.apkName)
            assertTrue(result.downloadUrls.single().endsWith("/${result.apkName}"))
            assertEquals(123L, result.expectedSize)
            assertEquals("a".repeat(64), result.expectedSha256)
        }
    }

    @Test fun rejectsInvalidOrAmbiguousAssets() {
        val row = release(2)
        for (bad in listOf(row.replace("Phone", "Headset"), row.replace("Headset", "Phone"),
            row.replace("sha256:", "bad:"), row.replace("github.com", "invalid.example"),
            row.replace("false", "true"), row.replace("true", "false"), row.replace("123", "0"),
            row.replace("uploaded", "pending"), row.replace("xr-preview.", "v"))) {
            assertNull(XrUpdates.fetch(true) { "[$bad]" })
        }
        assertNull(XrUpdates.fetch(true) { "not json" })
    }

    @Test fun skipsOrdinaryReleasePages() {
        val page = List(20) { "{}" }.joinToString(",", "[", "]")
        assertEquals("xr-preview.3", XrUpdates.fetch(false) { if (it == 1) page else "[${release(3)}]" }?.version)
    }

    @Test fun versionOrderIsNumericAndStrict() {
        assertTrue(XrUpdates.newer("xr-preview.2", "xr-preview.10"))
        for (candidate in listOf("xr-preview.2","xr-preview.1","v20","xr-preview.03","xr-preview.4-beta"))
            assertFalse(XrUpdates.newer("xr-preview.2", candidate))
    }
}
