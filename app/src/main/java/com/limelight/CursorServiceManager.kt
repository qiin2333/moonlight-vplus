package com.limelight

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.Gravity
import android.view.PointerIcon
import android.widget.FrameLayout
import com.limelight.binding.input.touch.LocalCursorRenderer
import com.limelight.binding.input.touch.RelativeTouchContext
import com.limelight.binding.input.touch.TouchContext
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.ui.CursorView
import com.limelight.ui.StreamView
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Owns cursor mode negotiation and presentation for an active stream.
 *
 * Cursor transport and packet reassembly live in moonlight-common-c. This class
 * deliberately only handles Android policy, decoding, caching, and rendering.
 */
class CursorServiceManager(
    private val streamView: StreamView,
    private val cursorOverlay: CursorView?,
    private val prefConfig: PreferenceConfiguration,
    private val relativeTouchContextMap: Array<TouchContext?>,
    private val uiCallback: UiCallback
) {

    interface UiCallback {
        fun runOnUi(runnable: Runnable)
        fun isActivityAlive(): Boolean
        fun onLocalCursorFallback()
    }

    private data class CursorShape(
        val bitmap: Bitmap,
        val hotspotX: Int,
        val hotspotY: Int
    )

    private data class RenderKey(
        val shapeId: Int,
        val viewWidth: Int,
        val viewHeight: Int,
        val streamWidth: Int,
        val streamHeight: Int
    )

    private val decodeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CursorShapeDecoder").apply { isDaemon = true }
    }
    private val sessionGeneration = AtomicInteger()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cursorCache = object : LruCache<Int, CursorShape>(SOURCE_CURSOR_CACHE_KB) {
        override fun sizeOf(key: Int, value: CursorShape): Int = bitmapSizeKb(value.bitmap)
    }
    private val renderedCursorCache = object : LruCache<RenderKey, CursorShape>(RENDERED_CURSOR_CACHE_KB) {
        override fun sizeOf(key: RenderKey, value: CursorShape): Int = bitmapSizeKb(value.bitmap)
    }

    @Volatile
    private var connected = false
    @Volatile
    private var localModeActive = false
    @Volatile
    private var destroyed = false
    @Volatile
    private var touchCursorVisible = false

    private var hostCursorVisible = false
    private var cursorStateKnown = false
    private var currentShapeId: Int? = null
    private var streamWidth = prefConfig.width.coerceAtLeast(1)
    private var streamHeight = prefConfig.height.coerceAtLeast(1)
    private var loggedUnsupportedHost = false
    private var cursorUpdateTimeout: Runnable? = null
    private var externalDisplayActive = false
    /** Single overlay renderer shared by touchscreen contexts and hardware pointer input. */
    private var localCursorRenderer: LocalCursorRenderer? = null
    private var lastHardwarePointerMoveTime = 0L
    /** Raw touchpad frames were sent; the host then moves the cursor itself. */
    private var rawTouchpadInputSeen = false

    fun setExternalDisplayActive(active: Boolean) {
        if (externalDisplayActive == active) return
        externalDisplayActive = active
        refreshCursorMode()
    }

    fun initializeLocalCursorRenderers(width: Int, height: Int) {
        if (cursorOverlay == null) return

        val renderer = localCursorRenderer?.also { it.setViewDimensions(width, height) }
            ?: LocalCursorRenderer(cursorOverlay, width, height).also { localCursorRenderer = it }
        val enabled = shouldRenderOverlay()
        for (context in relativeTouchContextMap) {
            if (context is RelativeTouchContext) {
                context.attachLocalCursorRenderer(renderer)
                context.setEnableLocalCursorRendering(enabled)
            }
        }
    }

    fun destroyLocalCursorRenderers() {
        for (context in relativeTouchContextMap) {
            if (context is RelativeTouchContext) {
                context.detachLocalCursorRenderer()
            }
        }
        localCursorRenderer?.let {
            it.hide()
            it.destroy()
        }
        localCursorRenderer = null
    }

    /**
     * Moves the touchpad overlay cursor for relative hardware mouse/touchpad input.
     *
     * While the overlay is shown the host stops drawing its cursor into the video,
     * so hardware pointer motion must move the same overlay the touchscreen moves
     * and send the absolute position, exactly like touchscreen trackpad motion.
     * Returns false when the overlay is not in use so callers keep their own path.
     * It is also false while the host hides its cursor (games that capture the
     * mouse), so those games keep receiving relative motion.
     *
     * Deltas are relative mouse counts. They are mapped so one count is one host
     * pixel, as when the host receives relative motion, then scaled by the hardware
     * touchpad pointer speed, the in-stream touchpad sensitivity and a pointer
     * acceleration curve, because the host's own acceleration no longer applies to
     * absolute positions.
     */
    fun moveLocalCursorBy(
        conn: NvConnection?,
        deltaX: Float,
        deltaY: Float,
        sensitivityPercent: Int = 100
    ): Boolean {
        val renderer = localCursorRenderer ?: return false
        if (!shouldRenderOverlay() || !hostCursorVisible) return false

        val width = streamView.width
        val height = streamView.height
        if (width <= 0 || height <= 0) return false
        if (deltaX == 0f && deltaY == 0f) return true

        val now = SystemClock.uptimeMillis()
        val gain = HardwarePointerMotion.gain(
            distanceCounts = hypot(deltaX, deltaY),
            elapsedMs = now - lastHardwarePointerMoveTime,
            speedPercent = prefConfig.hardwareTouchpadPointerSpeedPercent
        )
        lastHardwarePointerMoveTime = now
        // The in-stream touchpad sensitivity also applies: the touchscreen and the
        // hardware touchpad move the same local cursor.
        val scale = gain * sensitivityPercent.coerceIn(1, 1000) / 100f

        renderer.updateCursorPosition(
            deltaX * scale * width / streamWidth,
            deltaY * scale * height / streamHeight
        )
        val position = renderer.getCursorAbsolutePosition()
        conn?.sendMousePosition(
            position[0].toInt().toShort(),
            position[1].toInt().toShort(),
            width.toShort(),
            height.toShort()
        )
        return true
    }

    /**
     * Called when the optimized hardware touchpad path forwards raw touchpad frames.
     * The host turns them into cursor motion, so the overlay cannot follow and the
     * host cursor goes back into the video. Many tablets never take this path because
     * Android delivers their touchpad as relative mouse motion under pointer capture,
     * so the preference alone is not used for this decision.
     */
    fun onRawTouchpadInput() {
        if (rawTouchpadInputSeen) return
        rawTouchpadInputSeen = true
        refreshCursorMode()
    }

    fun refreshCursorMode() {
        if (!prefConfig.usesSystemMousePointer) {
            touchCursorVisible = false
        }
        reconcileCursorMode()
        updateRelativeCursorRenderers()
        if (localModeActive) {
            postApplyCurrentCursor()
        }
    }

    fun onConnectionStarted() {
        connected = true
        loggedUnsupportedHost = false
        sessionGeneration.incrementAndGet()
        clearCursorState()
        reconcileCursorMode()
    }

    fun onStreamResolutionChanged(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        streamWidth = width
        streamHeight = height
        renderedCursorCache.evictAll()
        postApplyCurrentCursor()
    }

    fun onCursorUpdate(
        flags: Int,
        shapeId: Int,
        width: Int,
        height: Int,
        hotspotX: Int,
        hotspotY: Int,
        bgraPixels: ByteArray?
    ) {
        if (!connected || !localModeActive || destroyed) return

        val generation = sessionGeneration.get()
        val visible = flags and MoonBridge.LI_CURSOR_UPDATE_FLAG_VISIBLE != 0
        val hasShape = flags and MoonBridge.LI_CURSOR_UPDATE_FLAG_SHAPE != 0

        try {
            decodeExecutor.execute {
                if (destroyed || generation != sessionGeneration.get()) return@execute

                val decodedShape = if (hasShape) {
                    decodeShape(width, height, hotspotX, hotspotY, bgraPixels)
                } else {
                    null
                }

                uiCallback.runOnUi {
                    if (!uiCallback.isActivityAlive() || destroyed ||
                        generation != sessionGeneration.get() || !localModeActive) {
                        return@runOnUi
                    }

                    if (decodedShape != null) {
                        cursorCache.put(shapeId, decodedShape)
                        renderedCursorCache.evictAll()
                    } else if (hasShape) {
                        LimeLog.warning("Cursor: rejected malformed shape id=$shapeId ${width}x$height")
                        return@runOnUi
                    }

                    cancelCursorUpdateTimeout()
                    currentShapeId = shapeId
                    hostCursorVisible = visible
                    cursorStateKnown = true
                    applyCurrentCursorOnUiThread()
                }
            }
        } catch (_: RejectedExecutionException) {
            LimeLog.info("Cursor: ignored update after decoder shutdown")
        }
    }

    fun syncCursorWithStream() {
        if (cursorOverlay == null) return

        val width = streamView.width
        val height = streamView.height
        if (width == 0 || height == 0) return

        val params = cursorOverlay.layoutParams
        if (params is FrameLayout.LayoutParams) {
            params.gravity = Gravity.TOP or Gravity.LEFT
        }

        if (params.width != width || params.height != height) {
            params.width = width
            params.height = height
            cursorOverlay.layoutParams = params
            renderedCursorCache.evictAll()
        }

        cursorOverlay.pivotX = streamView.pivotX
        cursorOverlay.pivotY = streamView.pivotY
        cursorOverlay.scaleX = streamView.scaleX
        cursorOverlay.scaleY = streamView.scaleY
        cursorOverlay.x = streamView.x
        cursorOverlay.y = streamView.y

        initializeLocalCursorRenderers(width, height)
        postApplyCurrentCursor()
    }

    /** Shows the host cursor for touch because Android only draws PointerIcon for real pointers. */
    fun showTouchCursorAt(x: Float, y: Float) {
        if (!localModeActive || !prefConfig.usesSystemMousePointer || cursorOverlay == null) return

        touchCursorVisible = true
        cursorOverlay?.show()
        cursorOverlay?.updateCursorPosition(x, y)
        postApplyCurrentCursor()
    }

    fun hideTouchCursor() {
        if (!touchCursorVisible) return

        touchCursorVisible = false
        cursorOverlay?.hide()
    }

    /** Kept for existing lifecycle call sites while the old socket service is removed. */
    fun stopService() {
        val wasLocal = localModeActive
        if (connected && wasLocal) {
            MoonBridge.setCursorMode(MoonBridge.LI_CURSOR_MODE_VIDEO)
        }

        connected = false
        localModeActive = false
        touchCursorVisible = false
        sessionGeneration.incrementAndGet()
        cancelCursorUpdateTimeout()
        clearCursorState()
        updateRelativeCursorRenderers()
        restoreDefaultCursor()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        stopService()
        decodeExecutor.shutdownNow()
        destroyLocalCursorRenderers()
    }

    fun isServiceRunning(): Boolean = localModeActive

    private fun shouldUseLocalMode(): Boolean {
        return CursorModePolicy.shouldUseLocalMode(
            nativePointerSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N,
            nativePointerEnabled = prefConfig.usesSystemMousePointer,
            touchpadEnabled = prefConfig.touchscreenTrackpad,
            localCursorEnabled = prefConfig.enableLocalCursorRendering,
            hasCursorOverlay = cursorOverlay != null,
            externalDisplayActive = externalDisplayActive,
            rawHardwareTouchpad = rawTouchpadInputSeen
        )
    }

    private fun shouldRenderOverlay(): Boolean {
        return CursorModePolicy.shouldRenderTouchpadOverlay(
            localModeActive = localModeActive,
            nativePointerSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N,
            touchpadEnabled = prefConfig.touchscreenTrackpad,
            localCursorEnabled = prefConfig.enableLocalCursorRendering,
            nativePointerEnabled = prefConfig.usesSystemMousePointer
        )
    }

    private fun reconcileCursorMode() {
        if (!connected || destroyed) return

        val shouldUseLocal = shouldUseLocalMode()
        if (shouldUseLocal == localModeActive) return

        if (!shouldUseLocal) {
            cancelCursorUpdateTimeout()
            if (localModeActive) {
                MoonBridge.setCursorMode(MoonBridge.LI_CURSOR_MODE_VIDEO)
            }
            localModeActive = false
            touchCursorVisible = false
            hostCursorVisible = false
            updateRelativeCursorRenderers()
            restoreDefaultCursor()
            return
        }

        val featureFlags = MoonBridge.getHostFeatureFlags()
        if (featureFlags and MoonBridge.LI_FF_CURSOR_SHAPE == 0) {
            logUnsupportedHostOnce("feature flag unavailable")
            localModeActive = false
            updateRelativeCursorRenderers()
            restoreDefaultCursor()
            return
        }

        val result = MoonBridge.setCursorMode(MoonBridge.LI_CURSOR_MODE_LOCAL)
        if (result == MoonBridge.LI_CURSOR_MODE_OK) {
            localModeActive = true
            hostCursorVisible = false
            cursorStateKnown = false
            currentShapeId = null
            showPlaceholderSystemCursor()
            updateRelativeCursorRenderers()
            scheduleCursorUpdateTimeout()
            LimeLog.info("Cursor: local rendering mode enabled")
        } else {
            localModeActive = false
            logUnsupportedHostOnce("mode negotiation failed: $result")
            updateRelativeCursorRenderers()
            restoreDefaultCursor()
        }
    }

    private fun logUnsupportedHostOnce(reason: String) {
        if (loggedUnsupportedHost) return
        loggedUnsupportedHost = true
        LimeLog.warning("Cursor: using host-composited cursor ($reason)")
        uiCallback.runOnUi {
            if (uiCallback.isActivityAlive()) {
                uiCallback.onLocalCursorFallback()
            }
        }
    }

    private fun scheduleCursorUpdateTimeout() {
        cancelCursorUpdateTimeout()
        val generation = sessionGeneration.get()
        cursorUpdateTimeout = Runnable {
            if (!connected || !localModeActive || generation != sessionGeneration.get()) return@Runnable
            LimeLog.warning("Cursor: no update received after enabling local mode")
            MoonBridge.setCursorMode(MoonBridge.LI_CURSOR_MODE_VIDEO)
            localModeActive = false
            hostCursorVisible = false
            updateRelativeCursorRenderers()
            restoreDefaultCursor()
            logUnsupportedHostOnce("cursor update timeout")
        }.also { mainHandler.postDelayed(it, CURSOR_UPDATE_TIMEOUT_MS) }
    }

    private fun cancelCursorUpdateTimeout() {
        cursorUpdateTimeout?.let(mainHandler::removeCallbacks)
        cursorUpdateTimeout = null
    }

    private fun updateRelativeCursorRenderers() {
        val enabled = shouldRenderOverlay()
        for (context in relativeTouchContextMap) {
            if (context is RelativeTouchContext) {
                context.setEnableLocalCursorRendering(enabled)
            }
        }
    }

    private fun decodeShape(
        width: Int,
        height: Int,
        hotspotX: Int,
        hotspotY: Int,
        pixels: ByteArray?
    ): CursorShape? {
        if (width !in 1..MAX_CURSOR_DIMENSION || height !in 1..MAX_CURSOR_DIMENSION ||
            hotspotX !in 0 until width || hotspotY !in 0 until height ||
            pixels == null || pixels.size != width * height * 4) {
            return null
        }

        val colors = CursorPixelConverter.bgraToArgb(pixels)
        val bitmap = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
        return CursorShape(bitmap, hotspotX, hotspotY)
    }

    private fun postApplyCurrentCursor() {
        uiCallback.runOnUi {
            if (uiCallback.isActivityAlive() && !destroyed) {
                applyCurrentCursorOnUiThread()
            }
        }
    }

    private fun applyCurrentCursorOnUiThread() {
        if (!localModeActive) {
            restoreDefaultCursor()
            return
        }
        val sourceShape = currentShapeId?.let(cursorCache::get)
        if (CursorModePolicy.shouldShowPlaceholderSystemCursor(
                cursorStateKnown = cursorStateKnown,
                hostCursorVisible = hostCursorVisible,
                hasCursorShape = sourceShape != null,
                usesSystemMousePointer = prefConfig.usesSystemMousePointer
            )) {
            showPlaceholderSystemCursor()
            return
        }
        if (!hostCursorVisible) {
            hideLocalPresentation()
            return
        }

        val shapeId = currentShapeId ?: return
        val source = sourceShape ?: return
        val shape = scaleShapeForView(shapeId, source)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && prefConfig.usesSystemMousePointer) {
            try {
                streamView.pointerIcon = PointerIcon.create(
                    shape.bitmap,
                    shape.hotspotX.toFloat(),
                    shape.hotspotY.toFloat()
                )
            } catch (e: Exception) {
                LimeLog.warning("Cursor: failed to apply native pointer: ${e.message}")
            }
            cursorOverlay?.setCursorBitmap(shape.bitmap, shape.hotspotX, shape.hotspotY)
            cursorOverlay?.setHostCursorVisible(touchCursorVisible)
        } else if (shouldRenderOverlay()) {
            cursorOverlay?.setCursorBitmap(shape.bitmap, shape.hotspotX, shape.hotspotY)
            cursorOverlay?.setHostCursorVisible(true)
        }
    }

    private fun scaleShapeForView(shapeId: Int, source: CursorShape): CursorShape {
        val viewWidth = streamView.width.coerceAtLeast(1)
        val viewHeight = streamView.height.coerceAtLeast(1)
        val key = RenderKey(shapeId, viewWidth, viewHeight, streamWidth, streamHeight)
        renderedCursorCache.get(key)?.let { return it }

        val scaleX = viewWidth.toFloat() / streamWidth.toFloat()
        val scaleY = viewHeight.toFloat() / streamHeight.toFloat()
        val targetWidth = (source.bitmap.width * scaleX).roundToInt().coerceAtLeast(1)
        val targetHeight = (source.bitmap.height * scaleY).roundToInt().coerceAtLeast(1)
        if (targetWidth == source.bitmap.width && targetHeight == source.bitmap.height) {
            return source
        }
        val scaled = Bitmap.createScaledBitmap(source.bitmap, targetWidth, targetHeight, true)
        val result = CursorShape(
            scaled,
            (source.hotspotX * scaleX).roundToInt().coerceIn(0, targetWidth - 1),
            (source.hotspotY * scaleY).roundToInt().coerceIn(0, targetHeight - 1)
        )
        renderedCursorCache.put(key, result)
        return result
    }

    private fun bitmapSizeKb(bitmap: Bitmap): Int {
        return ((bitmap.allocationByteCount.toLong() + 1023L) / 1024L)
            .coerceIn(1L, Int.MAX_VALUE.toLong())
            .toInt()
    }

    private fun hideLocalPresentation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && prefConfig.usesSystemMousePointer) {
            try {
                streamView.pointerIcon = PointerIcon.getSystemIcon(
                    streamView.context,
                    PointerIcon.TYPE_NULL
                )
            } catch (_: Exception) {
            }
        }
        cursorOverlay?.setHostCursorVisible(false)
    }

    private fun showPlaceholderSystemCursor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && prefConfig.usesSystemMousePointer) {
            try {
                streamView.pointerIcon = PointerIcon.getSystemIcon(
                    streamView.context,
                    PointerIcon.TYPE_ARROW
                )
            } catch (_: Exception) {
            }
        }
        if (touchCursorVisible) {
            cursorOverlay?.resetToDefault()
            cursorOverlay?.setHostCursorVisible(true)
        } else {
            cursorOverlay?.setHostCursorVisible(false)
        }
    }

    private fun restoreDefaultCursor() {
        uiCallback.runOnUi {
            if (!uiCallback.isActivityAlive()) return@runOnUi
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && prefConfig.usesSystemMousePointer) {
                try {
                    streamView.pointerIcon = PointerIcon.getSystemIcon(
                        streamView.context,
                        PointerIcon.TYPE_ARROW
                    )
                } catch (_: Exception) {
                }
            }
            cursorOverlay?.setHostCursorVisible(false)
            cursorOverlay?.resetToDefault()
        }
    }

    private fun clearCursorState() {
        hostCursorVisible = false
        cursorStateKnown = false
        currentShapeId = null
        cursorCache.evictAll()
        renderedCursorCache.evictAll()
    }

    companion object {
        private const val MAX_CURSOR_DIMENSION = 256
        private const val CURSOR_UPDATE_TIMEOUT_MS = 1500L
        private const val SOURCE_CURSOR_CACHE_KB = 8 * 1024
        private const val RENDERED_CURSOR_CACHE_KB = 8 * 1024
    }
}

internal object CursorModePolicy {
    fun shouldShowPlaceholderSystemCursor(
        cursorStateKnown: Boolean,
        hostCursorVisible: Boolean,
        hasCursorShape: Boolean,
        usesSystemMousePointer: Boolean
    ): Boolean {
        return usesSystemMousePointer &&
                (!cursorStateKnown || (hostCursorVisible && !hasCursorShape))
    }

    fun shouldUseLocalMode(
        nativePointerSupported: Boolean,
        nativePointerEnabled: Boolean,
        touchpadEnabled: Boolean,
        localCursorEnabled: Boolean,
        hasCursorOverlay: Boolean,
        externalDisplayActive: Boolean = false,
        rawHardwareTouchpad: Boolean = false
    ): Boolean {
        // Android may keep the system pointer on the tablet's input display. A
        // PointerIcon on the Presentation cannot move it to the video display.
        // Keep the host cursor in the video for external output, including when
        // the saved touchpad preference requests a local overlay on the tablet.
        if (externalDisplayActive) return false

        val nativePointer = nativePointerSupported && nativePointerEnabled
        // Raw hardware touchpad frames are turned into cursor motion by the host,
        // so the client cannot mirror that motion in the overlay. Keep the host
        // cursor in the video so the keyboard touchpad stays visible.
        val touchpadOverlay = touchpadEnabled && localCursorEnabled && hasCursorOverlay &&
                !rawHardwareTouchpad
        return nativePointer || touchpadOverlay
    }

    fun shouldRenderTouchpadOverlay(
        localModeActive: Boolean,
        nativePointerSupported: Boolean,
        touchpadEnabled: Boolean,
        localCursorEnabled: Boolean,
        nativePointerEnabled: Boolean
    ): Boolean {
        return localModeActive && touchpadEnabled && localCursorEnabled &&
                !(nativePointerSupported && nativePointerEnabled)
    }
}

/**
 * Pointer acceleration for hardware mice and touchpads that move the local cursor.
 * Slow motion keeps a gain near 1 for precise pointing; fast motion travels farther,
 * similar to the host's own pointer acceleration.
 */
internal object HardwarePointerMotion {
    /** A longer gap starts a new movement, measured with the nominal frame interval. */
    private const val MAX_INTERVAL_MS = 100L
    private const val NOMINAL_INTERVAL_MS = 8f
    /** Counts per millisecond at which the acceleration reaches its maximum. */
    private const val FULL_SPEED = 3f
    /** Extra gain at full speed on top of the base gain of 1. */
    private const val MAX_EXTRA_GAIN = 3f

    fun gain(distanceCounts: Float, elapsedMs: Long, speedPercent: Int): Float {
        val interval = if (elapsedMs in 1..MAX_INTERVAL_MS) elapsedMs.toFloat() else NOMINAL_INTERVAL_MS
        val speed = (distanceCounts / interval).coerceIn(0f, FULL_SPEED)
        val acceleration = 1f + MAX_EXTRA_GAIN * speed / FULL_SPEED
        val percent = speedPercent.coerceIn(
            PreferenceConfiguration.MIN_HARDWARE_TOUCHPAD_POINTER_SPEED,
            PreferenceConfiguration.MAX_HARDWARE_TOUCHPAD_POINTER_SPEED
        )
        return acceleration * percent / 100f
    }
}

internal object CursorPixelConverter {
    fun bgraToArgb(pixels: ByteArray): IntArray {
        require(pixels.size % 4 == 0) { "BGRA payload length must be divisible by 4" }
        return IntArray(pixels.size / 4) { index ->
            val offset = index * 4
            val b = pixels[offset].toInt() and 0xFF
            val g = pixels[offset + 1].toInt() and 0xFF
            val r = pixels[offset + 2].toInt() and 0xFF
            val a = pixels[offset + 3].toInt() and 0xFF
            (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
