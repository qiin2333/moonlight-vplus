package com.limelight.preferences

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InputStream

class LocalBackgroundSourceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun noSelectionKeepsLocalActiveAcrossReloads() {
        for (path in listOf(null, "", "  ")) {
            repeat(2) {
                assertNull(BackgroundSource.Local.resolvePath(path) { error("Unexpected reset to Auto") })
            }
        }
    }

    @Test
    fun onlyLosingASavedFileResetsTheSource() {
        val file = folder.newFile("背景 图 #50%.png").apply { writeText("contents") }
        var resets = 0
        fun resolve() = BackgroundSource.Local.resolvePath(file.path) { resets++ }

        assertEquals(file.path, resolve())
        assertEquals(0, resets)
        check(file.delete())
        assertNull(resolve())
        assertEquals(1, resets)
    }

    @Test
    fun emptyFilesAndDirectoriesAreNotBackgrounds() {
        for (file in listOf(folder.newFile(), folder.newFolder())) {
            var reset = false
            assertNull(BackgroundSource.Local.resolvePath(file.path) { reset = true })
            assertTrue(reset)
        }
    }

    @Test
    fun switchingSourceAfterStagingInUnicodeDirectoryKeepsOriginal() = runBlocking {
        val dir = folder.newFolder("壁纸 #🌙 100%")
        val destination = dir.resolve(LocalBackgroundImage.FILE_NAME).apply { writeText("old") }
        val source = dir.resolve("新 背景 #100%.png").apply { writeText("new") }
        assertFalse(LocalBackgroundImage.replace(destination, source::inputStream, {
            assertEquals(dir, it.parentFile)
            it.readText() == "new"
        }) { false })
        assertEquals("old", destination.readText())
        assertEquals(setOf(destination, source), dir.listFiles()!!.toSet())
    }

    @Test
    fun rejectedOrInterruptedImportPreservesPreviousFile() = runBlocking {
        val destination = folder.newFile("old.png").apply { writeText("old") }
        val interrupted = object : InputStream() {
            var first = true
            override fun read(): Int {
                if (!first) throw IOException("interrupted")
                first = false
                return 1
            }
        }
        for (stream in listOf(null, "".byteInputStream(), "invalid".byteInputStream(), interrupted)) {
            val result = runCatching {
                LocalBackgroundImage.replace(destination, { stream }, { it.readText() != "invalid" }) { true }
            }
            assertTrue(result.exceptionOrNull() is IOException)
            assertEquals("old", destination.readText())
            assertEquals(listOf(destination), folder.root.listFiles()!!.toList())
        }
    }

    @Test
    fun cancellationDuringValidationCleansUpStagedFile() = runBlocking {
        val destination = folder.root.resolve(LocalBackgroundImage.FILE_NAME)
        val job = launch {
            LocalBackgroundImage.replace(destination, { "new".byteInputStream() }, {
                cancel()
                true
            }) { error("Cancelled import reached commit") }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }
}
