package com.limelight.preferences

import android.graphics.BitmapFactory
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

internal object LocalBackgroundImage {
    const val FILE_NAME = "custom_background_image.png"

    private fun isDecodable(file: File): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return false

        // Check pixels as well as the header without allocating a full-size wallpaper.
        options.inJustDecodeBounds = false
        val longest = maxOf(options.outWidth, options.outHeight)
        options.inSampleSize = 1
        while (longest / options.inSampleSize > 512) options.inSampleSize *= 2
        val preview = BitmapFactory.decodeFile(file.path, options) ?: return false
        preview.recycle()
        return true
    }

    suspend fun replace(
        destination: File,
        open: () -> InputStream?,
        validate: (File) -> Boolean = ::isDecodable,
        stillSelected: () -> Boolean,
    ): Boolean {
        var pending: File? = null
        try {
            val staged = withContext(Dispatchers.IO) {
                val file = File.createTempFile("background-", ".tmp", destination.parentFile)
                pending = file
                val stream = open() ?: throw IOException("Cannot open image")
                stream.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
                ensureActive()
                if (file.length() == 0L || !validate(file)) throw IOException("Invalid image")
                file
            }
            // Back on the caller's thread, serialize the same-directory rename with settings changes.
            if (!stillSelected()) return false
            Os.rename(staged.path, destination.path)
            pending = null
            return true
        } finally {
            pending?.delete()
        }
    }
}
