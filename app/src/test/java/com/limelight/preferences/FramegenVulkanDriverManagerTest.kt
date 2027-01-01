package com.limelight.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FramegenVulkanDriverManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun fakeElf(machine: Int): ByteArray {
        val bytes = ByteArray(64)
        bytes[0] = 0x7F.toByte()
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2 // ELFCLASS64
        bytes[5] = 1 // ELFDATA2LSB
        ByteBuffer.wrap(bytes, 18, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(machine.toShort())
        return bytes
    }

    private fun buildZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun parseMetaJsonExtractsFieldsAndEscapes() {
        val json = """
            {
              "schemaVersion": 1,
              "name": "Mesa Turnip \"Test\"",
              "description": "Custom Adreno driver",
              "driverVersion": "v25.1.0-r3",
              "libraryName": "vulkan.ad07xx.so"
            }
        """.trimIndent()
        val parsed = FramegenVulkanDriverManager.parseMetaJson(json)
        assertEquals("Mesa Turnip \"Test\"", parsed.name)
        assertEquals("v25.1.0-r3", parsed.driverVersion)
        assertEquals("vulkan.ad07xx.so", parsed.libraryName)
    }

    @Test
    fun extractValidTurnipArchiveSucceeds() {
        val meta = """
            {
              "name": "Turnip Test",
              "driverVersion": "25.1.0",
              "libraryName": "vulkan.adreno.so"
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val zip = buildZip(
            listOf(
                "meta.json" to meta,
                "vulkan.adreno.so" to fakeElf(183)
            )
        )
        val targetDir = tempFolder.newFolder("valid_driver")
        val extracted = FramegenVulkanDriverManager.extractDriverZip(ByteArrayInputStream(zip), targetDir)
        assertEquals("Turnip Test", extracted.name)
        assertEquals("25.1.0", extracted.driverVersion)
        assertEquals("vulkan.adreno.so", extracted.libraryName)
        assertTrue(File(targetDir, "vulkan.adreno.so").isFile)
    }

    @Test
    fun extractRejectsZipSlipEntry() {
        val zip = buildZip(
            listOf(
                "../evil.so" to fakeElf(183)
            )
        )
        val targetDir = tempFolder.newFolder("zip_slip")
        try {
            FramegenVulkanDriverManager.extractDriverZip(ByteArrayInputStream(zip), targetDir)
            fail("Expected IOException for Zip Slip entry")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("Zip Slip"))
        }
    }

    @Test
    fun extractRejectsTraversalInMetaLibraryName() {
        val meta = """
            {
              "name": "Bad Driver",
              "driverVersion": "1.0",
              "libraryName": "../outside.so"
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val zip = buildZip(
            listOf(
                "meta.json" to meta,
                "vulkan.adreno.so" to fakeElf(183)
            )
        )
        val targetDir = tempFolder.newFolder("bad_lib_name")
        try {
            FramegenVulkanDriverManager.extractDriverZip(ByteArrayInputStream(zip), targetDir)
            fail("Expected IOException for invalid libraryName")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("libraryName"))
        }
    }

    @Test
    fun extractRejectsNonAarch64Elf() {
        val meta = """
            {
              "name": "Wrong Arch",
              "driverVersion": "1.0",
              "libraryName": "vulkan.x86_64.so"
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val zip = buildZip(
            listOf(
                "meta.json" to meta,
                "vulkan.x86_64.so" to fakeElf(62) // EM_X86_64
            )
        )
        val targetDir = tempFolder.newFolder("wrong_arch")
        try {
            FramegenVulkanDriverManager.extractDriverZip(ByteArrayInputStream(zip), targetDir)
            fail("Expected IOException for non-arm64 ELF")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("arm64-v8a"))
        }
    }

    @Test
    fun extractRejectsMissingLibraryWhenMetaAbsentAndMultipleSos() {
        val zip = buildZip(
            listOf(
                "a.so" to fakeElf(183),
                "b.so" to fakeElf(183)
            )
        )
        val targetDir = tempFolder.newFolder("ambiguous")
        try {
            FramegenVulkanDriverManager.extractDriverZip(ByteArrayInputStream(zip), targetDir)
            fail("Expected IOException when meta.json missing and multiple .so present")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("meta.json"))
        }
    }

    @Test
    fun ensureTrailingSlashNormalizesPaths() {
        assertEquals("/data/user/0/app/files/drv/", FramegenVulkanDriverManager.ensureTrailingSlash("/data/user/0/app/files/drv"))
        assertEquals("/data/user/0/app/files/drv/", FramegenVulkanDriverManager.ensureTrailingSlash("/data/user/0/app/files/drv/"))
        assertEquals("", FramegenVulkanDriverManager.ensureTrailingSlash(""))
    }
}
