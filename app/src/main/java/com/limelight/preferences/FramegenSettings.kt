package com.limelight.preferences

import android.content.SharedPreferences
import java.io.File
import kotlin.math.roundToInt

object FramegenSettings {
    const val PREF_BACKEND = "list_framegen_backend"
    const val PREF_MULTIPLIER_MODE = "list_framegen_multiplier_mode"
    const val PREF_ZEROPACER_ENABLED = "checkbox_framegen_zeropacer_enabled"
    const val PREF_SDR_PRESENT_MODE = "list_framegen_sdr_present_mode"
    const val PREF_HDR_PRESENT_MODE = "list_framegen_hdr_present_mode"
    const val PREF_UPSCALE_MODE = "list_framegen_upscale_mode"
    const val PREF_GLOBAL_UPSCALE_ENABLED = "checkbox_framegen_global_upscale_enabled"
    const val PREF_ENABLED = "checkbox_framegen_enabled"
    const val PREF_ADAPTIVE_ENABLED = "checkbox_framegen_adaptive_enabled"
    const val PREF_QUALITY_PRESET = "list_framegen_quality_preset"
    const val PREF_INTERNAL_WIDTH = "seekbar_framegen_internal_width"
    const val PREF_SLOW_THRESHOLD_MS = "seekbar_framegen_slow_threshold_ms"
    const val PREF_PRESENT_REAL_FIRST = "checkbox_framegen_present_real_first"
    const val PREF_LOSSLESS_DLL_STAGED_PATH = "pref_framegen_lossless_dll_staged_path"
    const val PREF_VULKAN_DRIVER_MODE = "list_framegen_vulkan_driver_mode"
    const val PREF_VULKAN_DRIVER_SCOPE = "list_framegen_vulkan_driver_scope"
    const val PREF_VULKAN_DRIVER_IMPORT = "pref_framegen_import_turnip_driver"
    const val PREF_VULKAN_DRIVER_CLEAR = "pref_framegen_clear_turnip_driver"
    const val PREF_VULKAN_DRIVER_DIR = "pref_framegen_vulkan_driver_dir"
    const val PREF_VULKAN_DRIVER_LIB_NAME = "pref_framegen_vulkan_driver_lib_name"
    const val PREF_VULKAN_DRIVER_LABEL = "pref_framegen_vulkan_driver_label"
    const val PREF_VULKAN_DRIVER_VERSION = "pref_framegen_vulkan_driver_version"

    const val VULKAN_DRIVER_MODE_SYSTEM = "system"
    const val VULKAN_DRIVER_MODE_TURNIP = "turnip"
    const val VULKAN_DRIVER_CODE_SYSTEM = 0
    const val VULKAN_DRIVER_CODE_TURNIP = 1

    const val VULKAN_DRIVER_SCOPE_PYROWAVE_ONLY = "pyrowave_only"
    const val VULKAN_DRIVER_SCOPE_PYROWAVE_AND_MEDIACODEC = "pyrowave_and_mediacodec"
    const val VULKAN_SCOPE_CODE_PYROWAVE_ONLY = 0
    const val VULKAN_SCOPE_CODE_PYROWAVE_AND_MEDIACODEC = 1

    const val BACKEND_ZEROFG = "zerofg"
    const val BACKEND_LSFG = "lsfg"
    const val BACKEND_CODE_LSFG = 0
    const val BACKEND_CODE_ZEROFG = 1

    const val MULTIPLIER_2X = "2x"
    const val MULTIPLIER_3X = "3x"
    const val MULTIPLIER_4X = "4x"
    const val MULTIPLIER_ADAPTIVE = "adaptive"
    const val MULTIPLIER_1X = "1x"
    const val MULTIPLIER_CODE_2X = 0
    const val MULTIPLIER_CODE_3X = 1
    const val MULTIPLIER_CODE_4X = 2
    const val MULTIPLIER_CODE_ADAPTIVE = 3
    const val MULTIPLIER_CODE_1X = 4
    const val SWAPCHAIN_MODE_MAILBOX = "mailbox"
    const val SWAPCHAIN_MODE_FIFO = "fifo"
    const val SWAPCHAIN_MODE_CODE_MAILBOX = 0
    const val SWAPCHAIN_MODE_CODE_FIFO = 1
    const val UPSCALE_MODE_FSR1 = "fsr1"
    const val UPSCALE_MODE_BILINEAR = "bilinear"
    const val UPSCALE_MODE_SGSR1 = "sgsr1"
    const val UPSCALE_MODE_CODE_FSR1 = 0
    const val UPSCALE_MODE_CODE_BILINEAR = 1
    const val UPSCALE_MODE_CODE_SGSR1 = 2
    const val MAX_PRESENTATION_FPS = 144

    const val QUALITY_PERFORMANCE = "performance"
    const val QUALITY_BALANCED = "balanced"
    const val QUALITY_CLARITY = "clarity"
    const val QUALITY_CUSTOM = "custom"

    const val DEFAULT_INTERNAL_WIDTH = 864
    const val DEFAULT_SLOW_THRESHOLD_MS = 18
    const val DEFAULT_PRESENT_QUEUE_MAX = 2
    const val MAX_CAPTURE_PIXELS = 3840 * 2160

    private const val MIN_INTERNAL_WIDTH = 320
    private const val MAX_INTERNAL_WIDTH_LSFG = 1920
    private const val MAX_INTERNAL_WIDTH_ZEROFG = 3840
    private const val PERFORMANCE_SCALE = 0.25f
    private const val BALANCED_SCALE = 0.50f
    private const val CLARITY_SCALE = 0.75f
    private const val DEFAULT_CUSTOM_SCALE_PERCENT = 50
    private const val MIN_CUSTOM_SCALE_PERCENT = 20
    private const val MAX_CUSTOM_SCALE_PERCENT = 100

    fun selectedBackend(prefs: SharedPreferences): String =
        when (prefs.getString(PREF_BACKEND, BACKEND_ZEROFG)) {
            BACKEND_LSFG -> BACKEND_LSFG
            else -> BACKEND_ZEROFG
        }

    fun isZeroFgBackend(prefs: SharedPreferences): Boolean =
        selectedBackend(prefs) == BACKEND_ZEROFG

    fun backendCode(prefs: SharedPreferences): Int =
        if (isZeroFgBackend(prefs)) BACKEND_CODE_ZEROFG else BACKEND_CODE_LSFG

    fun multiplierMode(prefs: SharedPreferences): String =
        when (prefs.getString(PREF_MULTIPLIER_MODE, MULTIPLIER_2X)) {
            MULTIPLIER_3X -> MULTIPLIER_3X
            MULTIPLIER_4X -> MULTIPLIER_4X
            MULTIPLIER_ADAPTIVE -> MULTIPLIER_ADAPTIVE
            else -> MULTIPLIER_2X
        }

    fun multiplierModeCode(prefs: SharedPreferences): Int =
        multiplierModeCode(multiplierMode(prefs))

    fun multiplierModeCode(mode: String): Int =
        when (mode) {
            MULTIPLIER_1X -> MULTIPLIER_CODE_1X
            MULTIPLIER_3X -> MULTIPLIER_CODE_3X
            MULTIPLIER_4X -> MULTIPLIER_CODE_4X
            MULTIPLIER_ADAPTIVE -> MULTIPLIER_CODE_ADAPTIVE
            else -> MULTIPLIER_CODE_2X
        }

    fun maxMultiplierForMode(mode: String): Int =
        when (mode) {
            MULTIPLIER_3X -> 3
            MULTIPLIER_4X,
            MULTIPLIER_ADAPTIVE -> 4
            else -> 2
        }

    fun resolveQueueMax(
        configuredQueueMax: Int,
        multiplierMode: String,
        useZeroFg: Boolean
    ): Int {
        if (!useZeroFg) {
            return configuredQueueMax
        }
        return maxOf(configuredQueueMax, maxMultiplierForMode(multiplierMode) + 2).coerceAtMost(12)
    }

    fun isZeroPacerEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PREF_ZEROPACER_ENABLED, true)

    fun sdrPresentMode(prefs: SharedPreferences): String =
        when (prefs.getString(PREF_SDR_PRESENT_MODE, SWAPCHAIN_MODE_MAILBOX)) {
            SWAPCHAIN_MODE_FIFO -> SWAPCHAIN_MODE_FIFO
            else -> SWAPCHAIN_MODE_MAILBOX
        }

    fun hdrPresentMode(prefs: SharedPreferences): String =
        when (prefs.getString(PREF_HDR_PRESENT_MODE, SWAPCHAIN_MODE_MAILBOX)) {
            SWAPCHAIN_MODE_FIFO -> SWAPCHAIN_MODE_FIFO
            else -> SWAPCHAIN_MODE_MAILBOX
        }

    fun swapchainPresentModeCode(mode: String): Int =
        if (mode == SWAPCHAIN_MODE_FIFO) SWAPCHAIN_MODE_CODE_FIFO else SWAPCHAIN_MODE_CODE_MAILBOX

    fun sdrPresentModeCode(prefs: SharedPreferences): Int =
        swapchainPresentModeCode(sdrPresentMode(prefs))

    fun hdrPresentModeCode(prefs: SharedPreferences): Int =
        swapchainPresentModeCode(hdrPresentMode(prefs))

    fun upscaleMode(prefs: SharedPreferences): String =
        when (prefs.getString(PREF_UPSCALE_MODE, UPSCALE_MODE_FSR1)) {
            UPSCALE_MODE_SGSR1 -> UPSCALE_MODE_SGSR1
            UPSCALE_MODE_BILINEAR, "off" -> UPSCALE_MODE_BILINEAR
            else -> UPSCALE_MODE_FSR1
        }

    fun upscaleModeCode(mode: String): Int =
        when (mode) {
            UPSCALE_MODE_SGSR1 -> UPSCALE_MODE_CODE_SGSR1
            UPSCALE_MODE_BILINEAR, "off" -> UPSCALE_MODE_CODE_BILINEAR
            else -> UPSCALE_MODE_CODE_FSR1
        }

    fun upscaleModeCode(prefs: SharedPreferences): Int =
        upscaleModeCode(upscaleMode(prefs))

    fun isGlobalUpscaleEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PREF_GLOBAL_UPSCALE_ENABLED, false)

    fun isSpatialUpscalerSelected(prefs: SharedPreferences): Boolean =
        upscaleMode(prefs) != UPSCALE_MODE_BILINEAR

    fun vulkanDriverMode(prefs: SharedPreferences): String =
        when (prefs.getString(PREF_VULKAN_DRIVER_MODE, VULKAN_DRIVER_MODE_SYSTEM)) {
            VULKAN_DRIVER_MODE_TURNIP -> VULKAN_DRIVER_MODE_TURNIP
            else -> VULKAN_DRIVER_MODE_SYSTEM
        }

    fun vulkanDriverModeCode(prefs: SharedPreferences): Int =
        if (vulkanDriverMode(prefs) == VULKAN_DRIVER_MODE_TURNIP) {
            VULKAN_DRIVER_CODE_TURNIP
        } else {
            VULKAN_DRIVER_CODE_SYSTEM
        }

    fun vulkanDriverScope(prefs: SharedPreferences): String =
        when (prefs.getString(PREF_VULKAN_DRIVER_SCOPE, VULKAN_DRIVER_SCOPE_PYROWAVE_ONLY)) {
            VULKAN_DRIVER_SCOPE_PYROWAVE_AND_MEDIACODEC -> VULKAN_DRIVER_SCOPE_PYROWAVE_AND_MEDIACODEC
            else -> VULKAN_DRIVER_SCOPE_PYROWAVE_ONLY
        }

    fun vulkanDriverScopeCode(prefs: SharedPreferences): Int =
        if (vulkanDriverScope(prefs) == VULKAN_DRIVER_SCOPE_PYROWAVE_AND_MEDIACODEC) {
            VULKAN_SCOPE_CODE_PYROWAVE_AND_MEDIACODEC
        } else {
            VULKAN_SCOPE_CODE_PYROWAVE_ONLY
        }

    fun hasImportedTurnipDriver(prefs: SharedPreferences): Boolean {
        val dir = prefs.getString(PREF_VULKAN_DRIVER_DIR, null)?.takeUnless { it.isBlank() } ?: return false
        val name = prefs.getString(PREF_VULKAN_DRIVER_LIB_NAME, null)?.takeUnless { it.isBlank() } ?: return false
        val file = File(dir, name)
        return file.isFile && file.length() > 0L
    }

    fun isUserEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PREF_ENABLED, false)

    fun isAdaptiveEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PREF_ADAPTIVE_ENABLED, false)

    fun resolveLosslessDllPath(prefs: SharedPreferences): String? {
        val path = prefs.getString(PREF_LOSSLESS_DLL_STAGED_PATH, null)
            ?.takeUnless { it.isBlank() }
            ?: return null
        val file = File(path)

        return path.takeIf { file.isFile && file.length() > 0L }
    }

    fun isLosslessDllReady(prefs: SharedPreferences): Boolean =
        resolveLosslessDllPath(prefs) != null

    fun isReadyForUser(prefs: SharedPreferences): Boolean =
        DeveloperUnlockSettings.isUnlocked(prefs) &&
            (isZeroFgBackend(prefs) || isLosslessDllReady(prefs))

    fun isCaptureResolutionSupported(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toLong() * height.toLong() <= MAX_CAPTURE_PIXELS.toLong()

    fun defaultQualityPreset(useZeroFg: Boolean): String =
        if (useZeroFg) QUALITY_CLARITY else QUALITY_PERFORMANCE

    fun qualityPreset(prefs: SharedPreferences): String =
        prefs.getString(PREF_QUALITY_PRESET, null)
            ?.takeUnless { it.isBlank() }
            ?: defaultQualityPreset(isZeroFgBackend(prefs))

    internal fun resolveInternalWidthForPreset(
        preset: String?,
        useZeroFg: Boolean,
        streamWidth: Int,
        customScalePercent: Int = DEFAULT_CUSTOM_SCALE_PERCENT
    ): Int {
        val effectivePreset = preset?.takeUnless { it.isBlank() }
            ?: defaultQualityPreset(useZeroFg)
        val width = when (effectivePreset) {
            QUALITY_PERFORMANCE -> scaledInternalWidth(streamWidth, PERFORMANCE_SCALE)
            QUALITY_BALANCED -> scaledInternalWidth(streamWidth, BALANCED_SCALE)
            QUALITY_CLARITY -> scaledInternalWidth(streamWidth, CLARITY_SCALE)
            QUALITY_CUSTOM -> scaledInternalWidth(
                streamWidth,
                customScalePercent.coerceIn(MIN_CUSTOM_SCALE_PERCENT, MAX_CUSTOM_SCALE_PERCENT) / 100f
            )
            else -> scaledInternalWidth(streamWidth, if (useZeroFg) CLARITY_SCALE else PERFORMANCE_SCALE)
        }
        val maxWidth = if (useZeroFg) MAX_INTERNAL_WIDTH_ZEROFG else MAX_INTERNAL_WIDTH_LSFG
        return width.coerceIn(MIN_INTERNAL_WIDTH, maxWidth)
    }

    fun resolveInternalWidth(prefs: SharedPreferences, streamWidth: Int): Int {
        val useZeroFg = isZeroFgBackend(prefs)
        val preset = prefs.getString(PREF_QUALITY_PRESET, null)
        if (preset == QUALITY_CUSTOM) {
            val maxWidth = if (useZeroFg) MAX_INTERNAL_WIDTH_ZEROFG else MAX_INTERNAL_WIDTH_LSFG
            return scaledInternalWidth(streamWidth, resolveCustomScale(prefs, streamWidth))
                .coerceIn(MIN_INTERNAL_WIDTH, maxWidth)
        }
        return resolveInternalWidthForPreset(preset, useZeroFg, streamWidth)
    }

    fun migrateLegacyCustomScale(prefs: SharedPreferences, streamWidth: Int) {
        val stored = prefs.getInt(PREF_INTERNAL_WIDTH, DEFAULT_CUSTOM_SCALE_PERCENT)
        if (stored <= MAX_CUSTOM_SCALE_PERCENT || streamWidth <= 0) {
            return
        }

        val percent = (stored.toFloat() / streamWidth.toFloat() * 100f)
            .roundToInt()
            .coerceIn(MIN_CUSTOM_SCALE_PERCENT, MAX_CUSTOM_SCALE_PERCENT)
        prefs.edit().putInt(PREF_INTERNAL_WIDTH, percent).apply()
    }

    private fun scaledInternalWidth(streamWidth: Int, scale: Float): Int {
        if (streamWidth <= 0) {
            return DEFAULT_INTERNAL_WIDTH
        }
        if (scale >= 1.0f) {
            return streamWidth
        }
        return ((streamWidth * scale).toInt() / 16) * 16
    }

    private fun resolveCustomScale(prefs: SharedPreferences, streamWidth: Int): Float {
        val stored = prefs.getInt(PREF_INTERNAL_WIDTH, DEFAULT_CUSTOM_SCALE_PERCENT)
        if (stored > MAX_CUSTOM_SCALE_PERCENT && streamWidth > 0) {
            return (stored.toFloat() / streamWidth.toFloat())
                .coerceIn(
                    MIN_CUSTOM_SCALE_PERCENT / 100f,
                    MAX_CUSTOM_SCALE_PERCENT / 100f
                )
        }
        return stored.coerceIn(MIN_CUSTOM_SCALE_PERCENT, MAX_CUSTOM_SCALE_PERCENT) / 100f
    }
}
