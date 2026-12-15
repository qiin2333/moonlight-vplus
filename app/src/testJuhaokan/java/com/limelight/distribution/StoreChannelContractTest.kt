package com.limelight.distribution

import com.limelight.preferences.BackgroundSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Source contract for the store channel's overlay files; the merged manifest of the built APK
 * is asserted separately in CI (scripts/ci/check-store-apk.sh).
 */
class StoreChannelContractTest {
    private val moduleDir = listOf(File("app"), File(".")).first { File(it, "src/juhaokan").isDirectory }

    @Test
    fun manifestOverlayDropsInAppUpdateAndBootReceiversAndInstallsTheConsentGuard() {
        val manifest = parse(File(moduleDir, "src/juhaokan/AndroidManifest.xml"))
        assertEquals(
            "同意之前其余页面要换成空壳",
            StoreComponentFactory::class.java.name,
            manifest.children("application").single().android("appComponentFactory")
        )
        val removed = manifest.allElements().filter { it.android("node", TOOLS_NS) == "remove" }
            .map { it.android("name") }
            .toSet()

        assertEquals(
            setOf(
                "android.permission.REQUEST_INSTALL_PACKAGES",
                "android.permission.INSTALL_PACKAGES",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                ".utils.UpdateDownloadReceiver",
                ".utils.ConfigurationSyncReceiver"
            ),
            removed
        )

        val legalPages = manifest.children("application").single().children("activity")
        assertEquals(
            listOf(".legal.ConsentActivity" to "false", ".legal.LegalDocumentActivity" to "false"),
            legalPages.map { it.android("name") to it.android("exported") }
        )
    }

    @Test
    fun hiddenSettingsEntriesAllExistInTheSharedSettingsTree() {
        val keys = settingsKeys(File(moduleDir, "src/main/res/xml/preferences.xml"))

        assertTrue("Unknown keys: ${StoreSettingsPolicy.hiddenEntryKeys - keys}", StoreSettingsPolicy.hiddenEntryKeys.all { it in keys })
    }

    @Test
    fun backgroundSourcePickerOnlyOffersSourcesThatStayOfflineOrUseTheUsersOwnUrl() {
        val arrays = parse(File(moduleDir, "src/juhaokan/res/values/arrays.xml"))
        val values = arrays.stringArray("background_source_values")
        val names = arrays.stringArray("background_source_names")

        assertEquals("Every value needs a label", names.size, values.size)
        values.forEach { value ->
            val source = BackgroundSource.fromPrefValue(value)
            assertFalse("$value resolves to a remote image API", source === BackgroundSource.Pipw || source === BackgroundSource.Picsum)
        }
        assertEquals(BackgroundSource.Auto, BackgroundSource.fromPrefValue(values.first()))
    }

    private fun settingsKeys(file: File): Set<String> =
        parse(file).allElements().map { it.android("key") }.filter { it.isNotEmpty() }.toSet()

    private fun parse(file: File): Element = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
    }.newDocumentBuilder().parse(file).documentElement

    private fun Element.stringArray(name: String): List<String> =
        // 值资源里的 name 不带 android: 命名空间
        allElements().single { it.tagName == "string-array" && it.getAttribute("name") == name }
            .children("item").map { it.textContent.trim() }

    private fun Element.allElements(): List<Element> = children().flatMap { sequenceOf(it) + it.allElements() }

    private fun Element.children(tag: String? = null): List<Element> = (0 until childNodes.length)
        .mapNotNull { childNodes.item(it) as? Element }
        .filter { tag == null || it.tagName == tag }

    private fun Element.android(name: String, namespace: String = ANDROID_NS): String =
        getAttributeNS(namespace, name)

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val TOOLS_NS = "http://schemas.android.com/tools"
    }
}
