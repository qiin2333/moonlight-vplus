package com.limelight.framegen

import android.os.Build
import android.util.Log

data class FramegenStats(
    val realFrames: Long,
    val interpolatedFrames: Long,
    val bypassFrames: Long,
    val realOnlyFrames: Long,
    val presenterDrops: Long,
    val fallbackFrames: Long,
    val queueDepth: Int,
    val outputFrameRate: Int,
    val inputFps: Float,
    val mode: Int,
    val lastLsfgWaitMs: Int,
    val lastBlitMs: Int
) {
    val presentedFrames: Long
        get() = realFrames + interpolatedFrames + bypassFrames + fallbackFrames

    val isGenerating: Boolean
        get() = interpolatedFrames > 0

    companion object {
        const val MODE_NORMAL = 0
        const val MODE_HIGH_INPUT_BYPASS = 1
        const val MODE_SLOW_COOLDOWN = 2
        const val MODE_CADENCE_RECOVER = 3
    }
}

/**
 * Java entry point for the Android frame generation pipeline.
 *
 * The decoder can be redirected into an ImageReader, whose HardwareBuffer frames are
 * handed to native code for YUV conversion, LSFG frame generation, and presentation
 * back to the original SurfaceView. All public configuration methods are defensive:
 * unsupported devices or native failures fall back to the normal decoder path.
 */
class FramegenInterceptor {
    /** Verify that the framegen native library is present and callable. */
    fun selfTest(): String {
        if (!isAvailable()) {
            return "unavailable (sdk=${Build.VERSION.SDK_INT}, abi=${Build.SUPPORTED_ABIS.joinToString()})"
        }
        return try {
            nativeSelfTest()
        } catch (t: UnsatisfiedLinkError) {
            Log.e(TAG, "native lib not loaded", t)
            "missing-native"
        }
    }

    /** Validate that the user-provided Lossless.dll can be parsed and translated. */
    fun probeLosslessDll(dllPath: String): String {
        if (!isAvailable()) {
            return "unavailable (sdk=${Build.VERSION.SDK_INT}, abi=${Build.SUPPORTED_ABIS.joinToString()})"
        }
        return try {
            nativeProbeLosslessDll(dllPath)
        } catch (t: UnsatisfiedLinkError) {
            Log.e(TAG, "native probe missing", t)
            "missing-native"
        } catch (t: Throwable) {
            Log.e(TAG, "native probe failed", t)
            "probe-exception: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    // Native entry points mirrored by framegen/src/main/cpp/jni_bridge.cpp.
    private external fun nativeSelfTest(): String
    private external fun nativeProbeLosslessDll(dllPath: String): String

    companion object {
        private const val TAG = "Framegen"

        @Volatile
        private var libLoaded: Boolean = false

        init {
            try {
                System.loadLibrary("moonlight-framegen")
                libLoaded = true
            } catch (t: UnsatisfiedLinkError) {
                Log.w(TAG, "libmoonlight-framegen.so is not loaded; framegen unavailable: ${t.message}")
                libLoaded = false
            }
        }

        @JvmStatic
        fun isAvailable(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
            if (Build.SUPPORTED_64_BIT_ABIS.none { it == "arm64-v8a" }) return false
            return libLoaded
        }

        @JvmStatic
        fun configureBackend(backend: Int) {
            if (!isAvailable()) return
            try {
                nativeSetBackend(if (backend == BACKEND_ZEROFG) BACKEND_ZEROFG else BACKEND_LSFG)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen backend", t)
            }
        }

        const val BACKEND_LSFG = 0
        const val BACKEND_ZEROFG = 1
        const val VULKAN_DRIVER_SYSTEM = 0
        const val VULKAN_DRIVER_TURNIP = 1
        const val VULKAN_SCOPE_PYROWAVE_ONLY = 0
        const val VULKAN_SCOPE_PYROWAVE_AND_MEDIACODEC = 1
        const val FRAME_RESULT_FALLBACK_DIRECT = -100L
        const val MULTIPLIER_2X = 0
        const val MULTIPLIER_3X = 1
        const val MULTIPLIER_4X = 2
        const val MULTIPLIER_ADAPTIVE = 3
        const val MULTIPLIER_1X = 4
        const val UPSCALE_MODE_FSR1 = 0
        const val UPSCALE_MODE_BILINEAR = 1
        const val UPSCALE_MODE_SGSR1 = 2

        @JvmStatic
        fun configureVulkanDriver(
            mode: Int,
            scope: Int,
            nativeLibDir: String,
            tmpLibDir: String,
            customDriverDir: String,
            customDriverName: String,
            customDriverLabel: String,
            customDriverVersion: String
        ) {
            if (!isAvailable()) return
            try {
                nativeSetVulkanDriverConfig(
                    if (mode == VULKAN_DRIVER_TURNIP) VULKAN_DRIVER_TURNIP else VULKAN_DRIVER_SYSTEM,
                    if (scope == VULKAN_SCOPE_PYROWAVE_AND_MEDIACODEC) {
                        VULKAN_SCOPE_PYROWAVE_AND_MEDIACODEC
                    } else {
                        VULKAN_SCOPE_PYROWAVE_ONLY
                    },
                    nativeLibDir,
                    tmpLibDir,
                    customDriverDir,
                    customDriverName,
                    customDriverLabel,
                    customDriverVersion
                )
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure custom Vulkan driver", t)
            }
        }

        @JvmStatic
        fun getVulkanDriverConfigEpoch(): Long {
            if (!isAvailable()) return 0L
            return try {
                nativeGetVulkanDriverConfigEpoch()
            } catch (t: Throwable) {
                Log.w(TAG, "failed to read Vulkan driver config epoch", t)
                0L
            }
        }

        @JvmStatic
        fun isTurnipRestartRequired(): Boolean {
            if (!isAvailable()) return false
            return try {
                nativeIsTurnipRestartRequired()
            } catch (t: Throwable) {
                Log.w(TAG, "failed to query Turnip restart flag", t)
                false
            }
        }

        @JvmStatic
        fun configureMultiplierMode(mode: Int) {
            if (!isAvailable()) return
            try {
                nativeSetMultiplierMode(mode.coerceIn(MULTIPLIER_2X, MULTIPLIER_ADAPTIVE))
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen multiplier mode", t)
            }
        }

        @JvmStatic
        fun configureZeroPacer(enabled: Boolean) {
            if (!isAvailable()) return
            try {
                nativeSetZeroPacerEnabled(enabled)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen ZeroPacer", t)
            }
        }

        @JvmStatic
        fun configureSwapchainPresentModes(sdrMode: Int, hdrMode: Int) {
            if (!isAvailable()) return
            try {
                nativeSetSwapchainPresentModes(
                    if (sdrMode == 1) 1 else 0,
                    if (hdrMode == 1) 1 else 0
                )
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen swapchain present modes", t)
            }
        }

        @JvmStatic
        fun configureUpscaleMode(mode: Int) {
            if (!isAvailable()) return
            try {
                val clamped = when (mode) {
                    UPSCALE_MODE_BILINEAR -> UPSCALE_MODE_BILINEAR
                    UPSCALE_MODE_SGSR1 -> UPSCALE_MODE_SGSR1
                    else -> UPSCALE_MODE_FSR1
                }
                nativeSetUpscaleMode(clamped)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen upscale mode", t)
            }
        }

        @JvmStatic
        fun configurePureUpscaleOnly(enabled: Boolean) {
            if (!isAvailable()) return
            try {
                nativeSetPureUpscaleOnly(enabled)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen pure upscale mode", t)
            }
        }

        @JvmStatic
        fun configureGlobalUpscaleEnabled(enabled: Boolean) {
            if (!isAvailable()) return
            try {
                nativeSetGlobalUpscaleEnabled(enabled)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure global upscale enabled", t)
            }
        }

        @JvmStatic
        fun configureLosslessDllPath(dllPath: String?) {
            if (!isAvailable() || dllPath.isNullOrBlank()) return
            try {
                nativeSetLosslessDllPath(dllPath)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure Lossless.dll path", t)
            }
        }

        @JvmStatic
        fun configureHdrMode(mode: Int, fullRange: Boolean) {
            if (!isAvailable()) return
            try {
                nativeSetHdrMode(mode.coerceIn(0, 2), fullRange)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen HDR mode", t)
            }
        }

        @JvmStatic
        fun configureHdrMetadata(metadata: ByteArray?) {
            if (!isAvailable()) return
            try {
                nativeSetHdrMetadata(metadata)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen HDR metadata", t)
            }
        }

        @JvmStatic
        fun configureOutputFrameRate(fps: Int) {
            if (!isAvailable()) return
            try {
                nativeSetOutputFrameRate(fps.coerceAtLeast(0))
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen output FPS", t)
            }
        }

        @JvmStatic
        fun configureTuning(
            internalWidth: Int,
            presentMode: Int,
            slowLsfgThresholdMs: Int,
            presentQueueMax: Int,
            allowHighInputBypass: Boolean = false
        ) {
            if (!isAvailable()) return
            try {
                nativeSetTuningConfig(
                    internalWidth.coerceIn(0, 3840),
                    if (presentMode == 1) 1 else 0,
                    slowLsfgThresholdMs.coerceIn(0, 100),
                    presentQueueMax.coerceIn(1, 12),
                    allowHighInputBypass
                )
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen tuning", t)
            }
        }

        @JvmStatic
        fun configureOutputSurface(surface: android.view.Surface?) {
            if (!isAvailable()) return
            try {
                nativeSetOutputSurface(surface)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to configure framegen output surface", t)
            }
        }

        @JvmStatic
        fun prewarmContext(width: Int, height: Int): Boolean {
            if (!isAvailable()) return false
            return try {
                nativePrewarmContext(width, height)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to prewarm framegen context", t)
                false
            }
        }

        /** Vulkan/Surface PyroWave decoder entry points. HDR mode 1 is static HDR10/PQ. */
        @JvmStatic
        fun isPyrowaveAvailableFor(width: Int, height: Int, hdrMode: Int): Boolean {
            if (!isAvailable()) return false
            return try {
                nativePyrowaveIsAvailableFor(width, height, hdrMode)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to probe PyroWave Vulkan decoder", t)
                false
            }
        }

        @JvmStatic
        fun createPyrowaveDecoder(width: Int, height: Int, hdrMode: Int, fullRange: Boolean,
                                  dynamicHdrFormat: Int = 0): Long {
            if (!isAvailable()) return 0L
            return try {
                nativePyrowaveCreate(width, height, hdrMode, fullRange, dynamicHdrFormat)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to create PyroWave Vulkan decoder", t)
                0L
            }
        }

        @JvmStatic
        fun setPyrowaveDecoderSurface(handle: Long, surface: android.view.Surface?): Boolean {
            if (!isAvailable() || handle == 0L) return false
            try {
                return nativePyrowaveSetSurface(handle, surface)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to bind PyroWave Vulkan decoder Surface", t)
                return false
            }
        }

        /** Apply Sunshine SS_HDR_METADATA to the Vulkan presentation swapchain. */
        @JvmStatic
        fun setPyrowaveDecoderHdrMetadata(handle: Long, enabled: Boolean, metadata: ByteArray?): Boolean {
            if (!isAvailable() || handle == 0L) return false
            return try {
                nativePyrowaveSetHdrMetadata(handle, enabled, metadata)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to update PyroWave HDR metadata", t)
                false
            }
        }

        @JvmStatic
        fun setPyrowaveDecoderDynamicHdr(handle: Long, format: Int, targetPeakNits: Float): Boolean {
            if (!isAvailable() || handle == 0L) return false
            return try {
                nativePyrowaveSetDynamicHdr(handle, format, targetPeakNits)
            } catch (error: LinkageError) {
                Log.e(TAG, "PyroWave dynamic HDR configuration failed", error)
                false
            }
        }

        @JvmStatic
        fun setPyrowaveDecoderFramegenEnabled(handle: Long, enabled: Boolean): Boolean {
            if (!isAvailable() || handle == 0L) return false
            return try {
                nativePyrowaveSetFramegenEnabled(handle, enabled)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to toggle PyroWave ZeroFG", t)
                false
            }
        }

        @JvmStatic
        fun submitPyrowaveDecoder(handle: Long, data: ByteArray, length: Int, metadata: ByteArray? = null): Int {
            if (!isAvailable() || handle == 0L) return -1
            return try {
                nativePyrowaveSubmit(handle, data, length, metadata)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to submit PyroWave Vulkan frame", t)
                -1
            }
        }

        @JvmStatic
        fun getPyrowaveDecoderTimings(handle: Long): Long {
            if (!isAvailable() || handle == 0L) return 0L
            return try {
                nativePyrowaveGetLastTimings(handle)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to read PyroWave Vulkan timings", t)
                0L
            }
        }

        @JvmStatic
        fun destroyPyrowaveDecoder(handle: Long) {
            if (!isAvailable() || handle == 0L) return
            try {
                nativePyrowaveDestroy(handle)
            } catch (t: Throwable) {
                Log.w(TAG, "failed to destroy PyroWave Vulkan decoder", t)
            }
        }

        /**
         * Hand a decoded HardwareBuffer frame to native code. The native side does not
         * retain this Java-owned buffer beyond the call; FramegenCapture closes the Image.
         */
        @JvmStatic
        external fun nativeOnFrameAvailable(
            hwBuffer: android.hardware.HardwareBuffer,
            width: Int,
            height: Int,
            format: Int,
            timestampNs: Long,
            observedInputFps: Float,
            sourceIntervalNs: Long
        ): Long

        @JvmStatic
        external fun nativeResetFrameCounter()

        @JvmStatic
        fun getStats(): FramegenStats? {
            if (!isAvailable()) return null
            return try {
                nativeGetStats().toFramegenStats()
            } catch (t: Throwable) {
                Log.w(TAG, "failed to read framegen stats", t)
                null
            }
        }

        @JvmStatic
        private external fun nativePrewarmContext(width: Int, height: Int): Boolean

        @JvmStatic
        private external fun nativeGetStats(): LongArray

        @JvmStatic
        private external fun nativeSetVulkanDriverConfig(
            mode: Int,
            scope: Int,
            nativeLibDir: String,
            tmpLibDir: String,
            customDriverDir: String,
            customDriverName: String,
            customDriverLabel: String,
            customDriverVersion: String
        )

        @JvmStatic
        private external fun nativeGetVulkanDriverConfigEpoch(): Long

        @JvmStatic
        private external fun nativeIsTurnipRestartRequired(): Boolean

        @JvmStatic
        private external fun nativeSetBackend(backend: Int)

        @JvmStatic
        private external fun nativeSetMultiplierMode(mode: Int)

        @JvmStatic
        private external fun nativeSetZeroPacerEnabled(enabled: Boolean)

        @JvmStatic
        private external fun nativeSetSwapchainPresentModes(sdrMode: Int, hdrMode: Int)

        @JvmStatic
        private external fun nativeSetUpscaleMode(mode: Int)

        @JvmStatic
        private external fun nativeSetPureUpscaleOnly(enabled: Boolean)

        @JvmStatic
        private external fun nativeSetGlobalUpscaleEnabled(enabled: Boolean)

        @JvmStatic
        private external fun nativeSetLosslessDllPath(dllPath: String)

        @JvmStatic
        private external fun nativeSetHdrMode(mode: Int, fullRange: Boolean)

        @JvmStatic
        private external fun nativeSetHdrMetadata(metadata: ByteArray?)

        @JvmStatic
        private external fun nativeSetOutputFrameRate(fps: Int)

        @JvmStatic
        private external fun nativeSetTuningConfig(
            internalWidth: Int,
            presentMode: Int,
            slowLsfgThresholdMs: Int,
            presentQueueMax: Int,
            allowHighInputBypass: Boolean
        )

        @JvmStatic
        private external fun nativeSetOutputSurface(surface: android.view.Surface?)

        @JvmStatic
        private external fun nativePyrowaveIsAvailableFor(width: Int, height: Int, hdrMode: Int): Boolean

        @JvmStatic
        private external fun nativePyrowaveCreate(width: Int, height: Int, hdrMode: Int,
                                                  fullRange: Boolean, dynamicHdrFormat: Int): Long

        @JvmStatic
        private external fun nativePyrowaveSetSurface(handle: Long, surface: android.view.Surface?): Boolean

        @JvmStatic
        private external fun nativePyrowaveSetHdrMetadata(handle: Long, enabled: Boolean, metadata: ByteArray?): Boolean

        @JvmStatic
        private external fun nativePyrowaveSetDynamicHdr(handle: Long, format: Int, targetPeakNits: Float): Boolean

        @JvmStatic
        private external fun nativePyrowaveSetFramegenEnabled(handle: Long, enabled: Boolean): Boolean

        @JvmStatic
        private external fun nativePyrowaveSubmit(handle: Long, data: ByteArray, length: Int, metadata: ByteArray?): Int

        @JvmStatic
        private external fun nativePyrowaveGetLastTimings(handle: Long): Long

        @JvmStatic
        private external fun nativePyrowaveDestroy(handle: Long)

        private fun LongArray.toFramegenStats(): FramegenStats? {
            if (size < 12) return null
            return FramegenStats(
                realFrames = this[0],
                interpolatedFrames = this[1],
                bypassFrames = this[2],
                realOnlyFrames = this[3],
                presenterDrops = this[4],
                fallbackFrames = this[5],
                queueDepth = this[6].toInt(),
                outputFrameRate = this[7].toInt(),
                inputFps = this[8].toFloat() / 10f,
                mode = this[9].toInt(),
                lastLsfgWaitMs = this[10].toInt(),
                lastBlitMs = this[11].toInt()
            )
        }
    }
}
