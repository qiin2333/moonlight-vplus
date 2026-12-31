package com.limelight.preferences

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalBackgroundImageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun replacesOnlyWithDecodableImageInUnicodeDirectory() = runBlocking {
        val dir = folder.newFolder("壁纸 #🌙 100%")
        val destination = dir.resolve(LocalBackgroundImage.FILE_NAME).apply { writeText("original") }
        val source = dir.resolve("新 背景 #100%.png")
        source.writeText("not an image")
        val rejected = runCatching {
            LocalBackgroundImage.replace(destination, source::inputStream) { true }
        }
        assertTrue(rejected.exceptionOrNull() is IOException)
        assertEquals("original", destination.readText())

        val bitmap = Bitmap.createBitmap(1024, 32, Bitmap.Config.ARGB_8888)
        try {
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        assertTrue(LocalBackgroundImage.replace(destination, source::inputStream) { true })
        assertArrayEquals(source.readBytes(), destination.readBytes())
        assertEquals(setOf(destination, source), dir.listFiles()!!.toSet())
    }
}
