package com.limelight.utils

import android.app.Activity
import android.graphics.Bitmap
import android.util.Base64
import android.view.SurfaceView
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal object CrownAiFrameCapture {
    private const val JPEG_LIMIT = 256 * 1024

    /** Copies the displayed video surface, including an external one, without local input overlays. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun capture(activity: Activity, activeStreamView: SurfaceView?): Bitmap? =
        suspendCancellableCoroutine { result ->
            activity.runOnUiThread {
                if (result.isActive) {
                    ResolutionTransitionOverlay.captureFrame(activity, activeStreamView, useSurfaceSize = true) { bitmap ->
                        result.resume(bitmap) { bitmap?.recycle() }
                    }
                }
            }
        }

    /** The preview retains ownership of the input. Only temporary scaled bitmaps are recycled here. */
    suspend fun encode(bitmap: Bitmap): String? = withContext(Dispatchers.Default) {
        if (bitmap.isRecycled) return@withContext null
        var image = bitmap
        val output = ByteArrayOutputStream()
        try {
            while (true) {
                ensureActive()
                output.reset()
                if (!image.compress(Bitmap.CompressFormat.JPEG, 78, output)) return@withContext null
                if (output.size() <= JPEG_LIMIT) break
                val width = (image.width * 0.75).roundToInt().coerceAtLeast(1)
                val height = (image.height * 0.75).roundToInt().coerceAtLeast(1)
                val scaled = image.scale(width, height)
                if (image !== bitmap) image.recycle()
                image = scaled
            }
            ensureActive()
            "data:image/jpeg;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            if (image !== bitmap) image.recycle()
        }
    }
}
