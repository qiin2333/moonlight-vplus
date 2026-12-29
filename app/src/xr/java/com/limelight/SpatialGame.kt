package com.limelight

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.widget.Toast
import androidx.annotation.Keep
import com.limelight.binding.video.PerformanceInfo
import com.limelight.nvstream.input.MouseButtonPacket
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.xr.DepthEngine
import com.limelight.xr.stream.SideStream
import com.limelight.xr.ui.PhonePreview
import com.limelight.xr.ui.SpatialLayers
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** One render thread owns all decoder consumers for this foreground session. */
class SpatialGame : Game() {
    override val spatialOutput get() = true
    private val closing = AtomicBoolean()
    private val decoderStopped = CountDownLatch(1)
    @Volatile private var resumed = false
    private var phone: PhonePreview? = null
    private var recoveryPending = false
    private var released = false
    private var restarting = false
    private var prepared = false
    private var started = false
    @Volatile private var offeredToDecoder = false

    private var streamWidth = 1920
    private var streamHeight = 1080

    override fun configureSpatialStream() {
        // The spatial renderer has a single fixed SDR swapchain. Do not persist these session overrides.
        prefConfig.apply {
            isNativeResolution = false
            isCustomResolution = false
            reverseResolution = false
            rotableScreen = false
            // Keep wide V+ desktops in one decoder. Bound pixel cost and retain the aspect ratio.
            if (height >= 540 && width > 2L * height && width <= 6L * height) {
                val scale = minOf(1.0, 3840.0 / width, 1080.0 / height)
                streamWidth = (width * scale).toInt() and -2
                streamHeight = (height * scale).toInt() and -2
            }
            width = streamWidth
            height = streamHeight
            resolutionScale = 100
            fps = 60
            controlOnly = false
            framePacing = PreferenceConfiguration.FRAME_PACING_MIN_LATENCY
            useExternalDisplay = false
            enableHdr = false
            enable10BitEncoding = false
            hdrMode = 0
            enablePip = false
            onscreenController = false
            enableCrownFeatures = false
            if (videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE) {
                videoFormat = PreferenceConfiguration.FormatOption.AUTO
            }
        }
    }

    override fun prepareSpatialOutput() {
        prepared = true
        if (BuildConfig.XR_PREVIEW) {
            phone = PhonePreview(this, ::startRenderer) {
                if (!resumed) requestRecovery(background = true)
                closing.set(true)
                if (!recoveryPending && !isFinishing) finish()
            }.also { it.attach() }
        }
    }

    private fun startRenderer() {
        val windowSurface = phone?.output
        if (BuildConfig.XR_PREVIEW && windowSurface == null) return
        if (resumed && prepared && !started && !isFinishing && !closing.get()) {
            started = true
            thread(name = "VPlus-Spatial") { render(windowSurface) }
        }
    }

    @Keep private fun previewInput(): FloatArray = checkNotNull(phone).poll()

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean =
        if (phone != null) window.superDispatchTouchEvent(event) else super.dispatchTouchEvent(event)

    @Deprecated("Handled by the spatial menu")
    override fun onBackPressed() {
        if (phone != null) phone?.toggleMenu() else super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (recoveryPending) {
            resumeWhenReleased()
            return
        }
        phone?.resume(true)
        startRenderer()
    }

    private val layers by lazy {
        SpatialLayers(resources.configuration.locales[0].language == "zh", BuildConfig.XR_PREVIEW)
    }
    private var held: Byte = 0
    @Volatile private var side: SideStream? = null
    private var sideHeld = false

    @Keep private fun sideFrame(texture: Int, fps: Int): FloatArray? {
        if (texture == 0) {
            side?.close()
            side = null
            return null
        }
        return try {
            (side ?: SideStream(this, texture).also { side = it }).latch(fps)
        } catch (e: Exception) {
            Log.w("VPlusXR", "Auxiliary surface unavailable", e)
            floatArrayOf(-1f)
        }
    }
    private var depthEngine: DepthEngine? = null

    @Keep
    private fun depthExchange(data: ByteBuffer?, stamp: Long): Long {
        if (stamp > 0 && depthEngine == null) depthEngine = DepthEngine(assets)
        return depthEngine?.exchange(data, stamp) ?: 0L
    }

    @Keep
    private fun drawSpatialLayer(description: IntArray): Bitmap {
        if (description[0] == 5) {
            val perf = streamSample?.takeIf { SystemClock.elapsedRealtime() - it.first < 2500 }?.second
            fun scaled(n: Float?, factor: Int = 1) =
                if (n != null && n.isFinite() && n >= 0f) (n * factor).roundToInt() else -1
            description[12] = if (description[1] > 0 && latches > 0) (waitNs / latches / 1000).toInt() else -1
            description[13] = merged.getAndSet(0).takeIf { description[1] > 0 } ?: -1
            description[14] = perf?.rttInfo?.takeIf { it >= 0 }?.let { (it shr 32).toInt() } ?: -1
            description[15] = scaled(perf?.receivedFps)
            description[16] = scaled(perf?.decodeTimeMs, 1000)
            description[17] = scaled(perf?.lostFrameRate, 100)
            description[18] = perf?.initialWidth ?: streamWidth
            description[19] = perf?.initialHeight ?: streamHeight
            waitNs = 0
            latches = 0
            if (description[1] > 0) {
                val sideFps = if (description[23] > 0) description[22] else -1
                Log.i("VPlusXR", "perf " + description.sliceArray(1..19).joinToString(",") +
                    ",$sideFps,${description[23]}")
            }
        }
        return layers.draw(description)
    }

    @Volatile private var streamSample: Pair<Long, PerformanceInfo>? = null
    override fun onPerfUpdateV(performanceInfo: PerformanceInfo) {
        streamSample = SystemClock.elapsedRealtime() to performanceInfo
        super.onPerfUpdateV(performanceInfo)
    }

    private val pendingNs = AtomicLong()
    private val merged = AtomicInteger()
    private val transform = FloatArray(16)
    private var video: SurfaceTexture? = null
    @Volatile private var receivedFrame = false
    private var waitNs = 0L
    private var latches = 0

    // Called on the GL thread after xrWaitFrame. The callback thread only publishes a timestamp.
    @Keep
    private fun latchVideo(): FloatArray? {
        val source = video ?: return null
        val stamp = pendingNs.getAndSet(0)
        if (stamp == 0L) return null
        waitNs += (System.nanoTime() - stamp).coerceAtLeast(0)
        latches++
        source.updateTexImage()
        source.getTransformMatrix(transform)
        receivedFrame = true
        return transform
    }

    @Keep
    @Synchronized
    private fun headMotion(dx: Int, dy: Int) {
        if (connected && resumed && !closing.get()) conn?.sendMouseMove(dx.toShort(), dy.toShort())
    }

    // Called on the XR thread. Serialize the final release with lifecycle teardown.
    @Keep
    @Synchronized
    private fun spatialMouse(x: Int, y: Int, button: Int) {
        val connection = conn ?: return
        if (!connected) {
            held = 0
            return
        }
        val next: Byte = when {
            closing.get() || !resumed -> 0
            button == 1 -> MouseButtonPacket.BUTTON_LEFT
            button == 2 -> MouseButtonPacket.BUTTON_RIGHT
            else -> 0
        }
        // Independent screen coordinates are tagged above the primary's pixel range.
        val auxiliary = x >= 65536
        if (sideHeld && !auxiliary) {
            side?.pointer(-1, -1, 0)
            sideHeld = false
        }
        if (auxiliary && resumed && !closing.get()) {
            if (held.toInt() != 0) connection.sendMouseButtonUp(held)
            held = 0
            side?.pointer(x - 65536, y, next)
            sideHeld = next.toInt() != 0
            return
        }
        if (x >= 0 && y >= 0 && resumed && !closing.get()) {
            connection.sendMousePosition(x.toShort(), y.toShort(), streamWidth.toShort(), streamHeight.toShort())
        }
        if (held == next) return
        if (held.toInt() != 0) connection.sendMouseButtonUp(held)
        if (next.toInt() != 0) connection.sendMouseButtonDown(next)
        held = next
    }

    override fun onPause() {
        resumed = false
        phone?.resume(false)
        spatialMouse(-1, -1, 0)
        super.onPause()
    }

    // Main thread only. A replacement Activity must not compete with the previous
    // OpenXR session or decoder for the same native resources.
    private fun requestRecovery(background: Boolean): Boolean {
        if (recoveryPending) return true
        if (closing.get() || !receivedFrame || isFinishing || isDestroyed) return false
        val now = SystemClock.elapsedRealtime()
        val last = intent.getLongExtra("xr.lastRecovery", -1)
        if (!SpatialRecovery.allowed(background, last, now)) return false
        spatialMouse(-1, -1, 0)
        if (!prepareSpatialResume()) return false
        recoveryPending = true
        if (!background) intent.putExtra("xr.lastRecovery", now)
        closing.set(true)
        return true
    }

    private fun resumeWhenReleased() {
        if (!resumed || !released || !recoveryPending || restarting || isFinishing || isDestroyed) return
        restarting = true
        Toast.makeText(this, R.string.xr_reconnecting, Toast.LENGTH_SHORT).show()
        recreate()
    }

    override fun recoverSpatialStream(errorCode: Int): Boolean {
        if (!SpatialRecovery.transient(errorCode)) return false
        return requestRecovery(background = false)
    }

    override fun onStop() {
        requestRecovery(background = true)
        closing.set(true)
        spatialMouse(-1, -1, 0)
        if (!recoveryPending && !isFinishing) finish()
        super.onStop()
    }

    override fun onSpatialDecoderStopped() {
        closing.set(true)
        decoderStopped.countDown()
    }

    private fun render(windowSurface: Surface?) {
        var handle = 0L
        val frames = HandlerThread("VPlus-FrameReady")
        var surface: Surface? = null
        val prefs = getSharedPreferences("xr_layout", MODE_PRIVATE)
        val source = listOf(intent.getStringExtra(Game.EXTRA_PC_UUID), intent.getIntExtra(Game.EXTRA_APP_ID, -1),
            intent.getBooleanExtra(Game.EXTRA_PC_USEVDD, false), intent.getStringExtra(Game.EXTRA_DISPLAY_NAME),
            prefConfig.screenCombinationMode, streamWidth, streamHeight).joinToString("|")
        val keys = arrayOf("width", "distance", "glow", "stars", "mouse", "strength", "panels|$source",
            "headGain", "preferHands")
        val options = intArrayOf(100, 20, 35, 2, 1, 35, 1, 8, 0)
        for (i in keys.indices) options[i] = prefs.getInt(keys[i], options[i])
        try {
            System.loadLibrary("vplus_xr")
            val width = streamWidth
            val height = streamHeight
            handle = createScreen(width, height, options, windowSurface)
            check(handle != 0L)
            frames.start()
            val source = SurfaceTexture(textureName(handle))
            video = source
            source.setDefaultBufferSize(width, height)
            source.setOnFrameAvailableListener({
                if (pendingNs.getAndSet(System.nanoTime()) != 0L) merged.incrementAndGet()
            }, Handler(frames.looper))
            val output = Surface(source)
            surface = output
            val deadline = android.os.SystemClock.elapsedRealtime() + 15000
            var firstFrameDeadline = Long.MAX_VALUE
            while (!closing.get()) {
                if (resumed) phone?.awaitFrame()
                val state = submit(handle, resumed)
                if (state == -2) error("OpenXR runtime lost")
                if (state < 0) break
                if (!offeredToDecoder && state == 1) {
                    offeredToDecoder = true
                    firstFrameDeadline = android.os.SystemClock.elapsedRealtime() + 45000
                    runOnUiThread {
                        // The Activity may already have stopped while this offer was queued.
                        // A rejected surface has no codec owner to signal teardown.
                        if (closing.get() || !attachSpatialOutput(output)) onSpatialDecoderStopped()
                    }
                }
                if (!offeredToDecoder && android.os.SystemClock.elapsedRealtime() > deadline) {
                    error("OpenXR session did not become visible")
                }
                if (!receivedFrame && android.os.SystemClock.elapsedRealtime() > firstFrameDeadline) {
                    error("No decoded frame within 45 seconds")
                }
                if (state == 0) Thread.sleep(10)
            }
        } catch (e: Exception) {
            if (!closing.get()) fail(e)
        } catch (e: LinkageError) {
            if (!closing.get()) fail(e)
        } finally {
            spatialMouse(-1, -1, 0)
            runOnUiThread {
                closing.set(true)
                if (!recoveryPending && !isFinishing && !isDestroyed) finish()
            }
            // Game.stopConnection() runs asynchronously. Keep the consumer alive through codec stop.
            sideFrame(0, 0)
            if (offeredToDecoder) decoderStopped.await()
            video?.setOnFrameAvailableListener(null)
            frames.quitSafely()
            surface?.release()
            video?.release()
            video = null
            if (handle != 0L) {
                destroyScreen(handle, options)
                depthEngine?.close()
                depthEngine = null
                prefs.edit().apply {
                    for (i in keys.indices) putInt(keys[i], options[i])
                }.apply()
            }
            runOnUiThread {
                released = true
                resumeWhenReleased()
            }
        }
    }

    private fun fail(error: Throwable) {
        Log.e("VPlusXR", "Spatial output failed", error)
        runOnUiThread {
            if (isFinishing || isDestroyed || requestRecovery(background = false)) return@runOnUiThread
            val message = when {
                error is LinkageError -> R.string.xr_output_failed
                !BuildConfig.XR_PREVIEW && !offeredToDecoder -> R.string.xr_runtime_failed
                !receivedFrame -> R.string.xr_video_failed
                else -> R.string.xr_output_failed
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private external fun createScreen(width: Int, height: Int, options: IntArray, output: Surface?): Long
    private external fun textureName(handle: Long): Int
    private external fun submit(handle: Long, resumed: Boolean): Int
    private external fun destroyScreen(handle: Long, options: IntArray)
}
