package com.limelight.framegen

import android.content.SharedPreferences
import com.limelight.LimeLog
import com.limelight.nvstream.HdrModePolicy
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.DeveloperUnlockSettings
import com.limelight.preferences.FramegenSettings

data class FramegenRuntimeConfig(
    val backend: String,
    val backendCode: Int,
    val multiplierMode: String,
    val multiplierModeCode: Int,
    val zeroPacerEnabled: Boolean,
    val sdrPresentModeCode: Int,
    val hdrPresentModeCode: Int,
    val upscaleModeCode: Int,
    val losslessDllPath: String,
    val inputFps: Int,
    val presentationFps: Int,
    val inputHdrEnabled: Boolean,
    val inputHdrMode: Int,
    val inputHdrFullRange: Boolean,
    val adaptiveEnabled: Boolean,
    val allowAdaptiveWithoutDoubling: Boolean,
    val internalWidth: Int,
    val presentMode: Int,
    val slowFrameThresholdMs: Int,
    val presentQueueMax: Int,
    val pureUpscaleOnly: Boolean = false
)

object FramegenRuntimePlanner {
    internal const val MAX_DOUBLING_INPUT_FPS = 60
    internal const val MIN_UPSCALE_DELTA_PX = 16

    fun computeContentDisplaySize(
        streamWidth: Int,
        streamHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        stretchVideo: Boolean
    ): Pair<Int, Int> {
        if (streamWidth <= 0 || streamHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) {
            return 0 to 0
        }
        if (stretchVideo) {
            return screenWidth to screenHeight
        }
        val scale = minOf(
            screenWidth.toDouble() / streamWidth.toDouble(),
            screenHeight.toDouble() / streamHeight.toDouble()
        )
        val contentW = (streamWidth * scale).toInt().coerceIn(1, screenWidth)
        val contentH = (streamHeight * scale).toInt().coerceIn(1, screenHeight)
        return contentW to contentH
    }

    fun needsSpatialUpscale(
        streamWidth: Int,
        streamHeight: Int,
        contentWidth: Int,
        contentHeight: Int
    ): Boolean {
        if (streamWidth <= 0 || streamHeight <= 0 || contentWidth <= 0 || contentHeight <= 0) {
            return false
        }
        return (contentWidth - streamWidth >= MIN_UPSCALE_DELTA_PX) ||
            (contentHeight - streamHeight >= MIN_UPSCALE_DELTA_PX)
    }

    fun shouldUsePureUpscale(
        prefs: SharedPreferences,
        width: Int,
        height: Int,
        contentWidth: Int,
        contentHeight: Int,
        isReady: Boolean = FramegenInterceptor.isAvailable() && DeveloperUnlockSettings.isUnlocked(prefs)
    ): Boolean {
        if (!isReady) {
            return false
        }
        return FramegenSettings.isGlobalUpscaleEnabled(prefs) &&
            FramegenSettings.isSpatialUpscalerSelected(prefs) &&
            FramegenSettings.isCaptureResolutionSupported(width, height) &&
            needsSpatialUpscale(width, height, contentWidth, contentHeight)
    }

    fun shouldUse(
        prefs: SharedPreferences,
        width: Int,
        height: Int,
        inputFps: Int,
        inputHdrEnabled: Boolean = false,
        contentWidth: Int = 0,
        contentHeight: Int = 0
    ): Boolean {
        if (shouldUseForEvaluation(
                prefs = prefs,
                width = width,
                height = height,
                inputFps = inputFps,
                inputHdrEnabled = inputHdrEnabled,
                isReady = ready(prefs)
            )
        ) {
            return true
        }
        return shouldUsePureUpscale(prefs, width, height, contentWidth, contentHeight)
    }

    internal fun shouldUseForEvaluation(
        prefs: SharedPreferences,
        width: Int,
        height: Int,
        inputFps: Int,
        inputHdrEnabled: Boolean = false,
        isReady: Boolean
    ): Boolean {
        if (!isReady) {
            return false
        }

        return (regularRequested(prefs, inputFps) || FramegenSettings.isAdaptiveEnabled(prefs)) &&
            FramegenSettings.isCaptureResolutionSupported(width, height)
    }

    fun presentationFps(
        prefs: SharedPreferences,
        inputFps: Int,
        maxDisplayFps: Int = FramegenSettings.MAX_PRESENTATION_FPS
    ): Int {
        if (!regularEnabled(prefs, inputFps)) {
            return inputFps
        }
        return computePresentationFps(
            inputFps = inputFps,
            useZeroFg = FramegenSettings.isZeroFgBackend(prefs),
            multiplierMode = FramegenSettings.multiplierMode(prefs),
            maxDisplayFps = maxDisplayFps
        )
    }

    internal fun computePresentationFps(
        inputFps: Int,
        useZeroFg: Boolean,
        multiplierMode: String,
        maxDisplayFps: Int = FramegenSettings.MAX_PRESENTATION_FPS
    ): Int {
        if (inputFps <= 0) {
            return inputFps
        }
        if (!useZeroFg) {
            return inputFps * 2
        }
        if (inputFps >= FramegenSettings.MAX_PRESENTATION_FPS) {
            return inputFps
        }
        val cap = maxDisplayFps.coerceIn(inputFps, FramegenSettings.MAX_PRESENTATION_FPS)
        val raw = when (multiplierMode) {
            FramegenSettings.MULTIPLIER_3X -> inputFps * 3
            FramegenSettings.MULTIPLIER_4X -> inputFps * 4
            FramegenSettings.MULTIPLIER_ADAPTIVE -> minOf(maxOf(inputFps * 2, cap), inputFps * 4)
            else -> inputFps * 2
        }
        return raw.coerceIn(inputFps, cap)
    }

    fun configForStream(
        prefs: SharedPreferences,
        width: Int,
        height: Int,
        inputFps: Int,
        inputHdrEnabled: Boolean,
        inputHdrMode: Int,
        inputHdrFullRange: Boolean,
        maxDisplayFps: Int = FramegenSettings.MAX_PRESENTATION_FPS,
        contentWidth: Int = 0,
        contentHeight: Int = 0
    ): FramegenRuntimeConfig? = buildConfigForStream(
        prefs = prefs,
        width = width,
        height = height,
        inputFps = inputFps,
        inputHdrEnabled = inputHdrEnabled,
        inputHdrMode = inputHdrMode,
        inputHdrFullRange = inputHdrFullRange,
        maxDisplayFps = maxDisplayFps,
        isReady = ready(prefs),
        contentWidth = contentWidth,
        contentHeight = contentHeight,
        isPureUpscaleReady = FramegenInterceptor.isAvailable() && DeveloperUnlockSettings.isUnlocked(prefs)
    )

    internal fun buildConfigForStream(
        prefs: SharedPreferences,
        width: Int,
        height: Int,
        inputFps: Int,
        inputHdrEnabled: Boolean,
        inputHdrMode: Int,
        inputHdrFullRange: Boolean,
        maxDisplayFps: Int = FramegenSettings.MAX_PRESENTATION_FPS,
        isReady: Boolean = ready(prefs),
        contentWidth: Int = 0,
        contentHeight: Int = 0,
        isPureUpscaleReady: Boolean = isReady
    ): FramegenRuntimeConfig? {
        val regularEnabled = isReady && regularRequested(prefs, inputFps)
        val adaptiveEnabled = isReady && FramegenSettings.isAdaptiveEnabled(prefs)
        val pureUpscaleRequested = !regularEnabled && !adaptiveEnabled &&
            shouldUsePureUpscale(
                prefs = prefs,
                width = width,
                height = height,
                contentWidth = contentWidth,
                contentHeight = contentHeight,
                isReady = isPureUpscaleReady
            )
        if (!regularEnabled && !adaptiveEnabled && !pureUpscaleRequested) {
            return null
        }

        if (!FramegenSettings.isCaptureResolutionSupported(width, height)) {
            LimeLog.warning(
                "Framegen disabled for ${width}x${height}: " +
                    "exceeds ${FramegenSettings.MAX_CAPTURE_PIXELS} pixels"
            )
            return null
        }

        val sdrPresentModeCode = FramegenSettings.sdrPresentModeCode(prefs)
        val hdrPresentModeCode = FramegenSettings.hdrPresentModeCode(prefs)
        val upscaleModeCode = FramegenSettings.upscaleModeCode(prefs)

        if (pureUpscaleRequested) {
            return FramegenRuntimeConfig(
                backend = FramegenSettings.BACKEND_ZEROFG,
                backendCode = FramegenSettings.BACKEND_CODE_ZEROFG,
                multiplierMode = FramegenSettings.MULTIPLIER_1X,
                multiplierModeCode = FramegenSettings.MULTIPLIER_CODE_1X,
                zeroPacerEnabled = false,
                sdrPresentModeCode = sdrPresentModeCode,
                hdrPresentModeCode = hdrPresentModeCode,
                upscaleModeCode = upscaleModeCode,
                losslessDllPath = "",
                inputFps = inputFps,
                presentationFps = inputFps,
                inputHdrEnabled = inputHdrEnabled,
                inputHdrMode = if (inputHdrEnabled) {
                    HdrModePolicy.toProtocolMode(inputHdrMode)
                } else {
                    MoonBridge.HDR_MODE_SDR
                },
                inputHdrFullRange = inputHdrEnabled && inputHdrFullRange,
                adaptiveEnabled = false,
                allowAdaptiveWithoutDoubling = false,
                internalWidth = width,
                presentMode = 0,
                slowFrameThresholdMs = FramegenSettings.DEFAULT_SLOW_THRESHOLD_MS,
                presentQueueMax = FramegenSettings.DEFAULT_PRESENT_QUEUE_MAX,
                pureUpscaleOnly = true
            )
        }

        val useZeroFg = FramegenSettings.isZeroFgBackend(prefs)

        val dllPath = if (useZeroFg) {
            ""
        } else {
            FramegenSettings.resolveLosslessDllPath(prefs) ?: return null
        }

        val multiplierMode = FramegenSettings.multiplierMode(prefs)
        val multiplierModeCode = FramegenSettings.multiplierModeCode(multiplierMode)
        val zeroPacerEnabled = FramegenSettings.isZeroPacerEnabled(prefs)

        return FramegenRuntimeConfig(
            backend = FramegenSettings.selectedBackend(prefs),
            backendCode = FramegenSettings.backendCode(prefs),
            multiplierMode = multiplierMode,
            multiplierModeCode = multiplierModeCode,
            zeroPacerEnabled = zeroPacerEnabled,
            sdrPresentModeCode = sdrPresentModeCode,
            hdrPresentModeCode = hdrPresentModeCode,
            upscaleModeCode = upscaleModeCode,
            losslessDllPath = dllPath,
            inputFps = inputFps,
            presentationFps = if (regularEnabled) {
                computePresentationFps(
                    inputFps = inputFps,
                    useZeroFg = useZeroFg,
                    multiplierMode = FramegenSettings.multiplierMode(prefs),
                    maxDisplayFps = maxDisplayFps
                )
            } else {
                inputFps
            },
            inputHdrEnabled = inputHdrEnabled,
            // Framegen carries static transfer characteristics only. HDR10+ therefore uses
            // the same PQ mode as HDR10 while dynamic metadata remains on the direct path.
            inputHdrMode = if (inputHdrEnabled) {
                HdrModePolicy.toProtocolMode(inputHdrMode)
            } else {
                MoonBridge.HDR_MODE_SDR
            },
            inputHdrFullRange = inputHdrEnabled && inputHdrFullRange,
            adaptiveEnabled = adaptiveEnabled,
            allowAdaptiveWithoutDoubling = adaptiveEnabled && !regularEnabled,
            internalWidth = FramegenSettings.resolveInternalWidth(prefs, width),
            presentMode = if (prefs.getBoolean(FramegenSettings.PREF_PRESENT_REAL_FIRST, false)) 1 else 0,
            slowFrameThresholdMs = prefs.getInt(
                FramegenSettings.PREF_SLOW_THRESHOLD_MS,
                FramegenSettings.DEFAULT_SLOW_THRESHOLD_MS
            ),
            presentQueueMax = FramegenSettings.resolveQueueMax(
                FramegenSettings.DEFAULT_PRESENT_QUEUE_MAX,
                multiplierMode,
                useZeroFg
            ),
            pureUpscaleOnly = false
        )
    }

    const val MODE_OFF = "off"

    val MENU_MODES = listOf(
        MODE_OFF,
        FramegenSettings.MULTIPLIER_2X,
        FramegenSettings.MULTIPLIER_3X,
        FramegenSettings.MULTIPLIER_4X,
        FramegenSettings.MULTIPLIER_ADAPTIVE
    )

    val LSFG_MENU_MODES = listOf(
        MODE_OFF,
        FramegenSettings.MULTIPLIER_2X
    )

    fun menuModesForBackend(useZeroFg: Boolean): List<String> =
        if (useZeroFg) MENU_MODES else LSFG_MENU_MODES

    internal fun activeMenuMode(
        captureActive: Boolean,
        multiplierMode: String,
        useZeroFg: Boolean = true
    ): String =
        if (!captureActive) {
            MODE_OFF
        } else if (!useZeroFg) {
            FramegenSettings.MULTIPLIER_2X
        } else {
            when (multiplierMode) {
                FramegenSettings.MULTIPLIER_3X -> FramegenSettings.MULTIPLIER_3X
                FramegenSettings.MULTIPLIER_4X -> FramegenSettings.MULTIPLIER_4X
                FramegenSettings.MULTIPLIER_ADAPTIVE -> FramegenSettings.MULTIPLIER_ADAPTIVE
                else -> FramegenSettings.MULTIPLIER_2X
            }
        }

    internal fun menuModeIndex(activeMode: String, modes: List<String> = MENU_MODES): Int =
        modes.indexOf(activeMode).takeIf { it >= 0 } ?: 0

    private fun ready(prefs: SharedPreferences): Boolean =
        FramegenInterceptor.isAvailable() && FramegenSettings.isReadyForUser(prefs)

    private fun regularEnabled(prefs: SharedPreferences, inputFps: Int): Boolean =
        ready(prefs) && regularRequested(prefs, inputFps)

    private fun regularRequested(prefs: SharedPreferences, inputFps: Int): Boolean =
        FramegenSettings.isUserEnabled(prefs) && inputFps in 1..MAX_DOUBLING_INPUT_FPS
}

object PyrowaveFramegenPolicy {
    fun isNativeVividMode(hdrMode: Int): Boolean =
        hdrMode == MoonBridge.HDR_MODE_VIVID_PQ || hdrMode == MoonBridge.HDR_MODE_VIVID_HLG

    fun isHdrModeSupportedWithZeroFg(hdrMode: Int): Boolean = when (hdrMode) {
        MoonBridge.HDR_MODE_SDR,
        MoonBridge.HDR_MODE_HDR10,
        MoonBridge.HDR_MODE_HLG,
        MoonBridge.HDR_MODE_HDR10_PLUS,
        MoonBridge.HDR_MODE_DOLBY_VISION,
        MoonBridge.HDR_MODE_DOLBY_VISION_84 -> true
        MoonBridge.HDR_MODE_VIVID_PQ,
        MoonBridge.HDR_MODE_VIVID_HLG -> false
        else -> false
    }

    fun isAllowed(
        useZeroFgBackend: Boolean,
        isExternalDisplay: Boolean,
        isNativeVivid: Boolean,
        inputFps: Int,
        width: Int,
        height: Int
    ): Boolean = useZeroFgBackend &&
        !isExternalDisplay &&
        !isNativeVivid &&
        inputFps < FramegenSettings.MAX_PRESENTATION_FPS &&
        FramegenSettings.isCaptureResolutionSupported(width, height)

    fun shouldRequestFramegen(
        framegenRequestedByPreference: Boolean,
        pyrowaveSelected: Boolean,
        isExternalDisplay: Boolean,
        useZeroFgBackend: Boolean,
        hdrMode: Int,
        inputFps: Int,
        width: Int,
        height: Int
    ): Boolean {
        if (!framegenRequestedByPreference || isExternalDisplay) {
            return false
        }
        if (!pyrowaveSelected) {
            return true
        }
        return isAllowed(
            useZeroFgBackend = useZeroFgBackend,
            isExternalDisplay = false,
            isNativeVivid = isNativeVividMode(hdrMode),
            inputFps = inputFps,
            width = width,
            height = height
        ) && isHdrModeSupportedWithZeroFg(hdrMode)
    }

    fun shouldEnablePyrowaveHdr(
        willStreamHdr: Boolean,
        pyrowaveSelected: Boolean,
        pyrowaveRequestedHdrMode: Int,
        framegenRequested: Boolean,
        preferredColorSpaceIsRec709: Boolean,
        useZeroFgBackend: Boolean
    ): Boolean {
        if (!willStreamHdr || !pyrowaveSelected || pyrowaveRequestedHdrMode == 0 || !preferredColorSpaceIsRec709) {
            return false
        }
        return !framegenRequested || useZeroFgBackend
    }

    fun resolveUnavailableReason(
        pyrowaveSelected: Boolean,
        useZeroFgBackend: Boolean,
        isExternalDisplay: Boolean,
        isNativeVivid: Boolean,
        inputFps: Int,
        width: Int,
        height: Int
    ): String? {
        if (isExternalDisplay) return "external_display"
        if (!FramegenSettings.isCaptureResolutionSupported(width, height)) return "resolution"
        if (inputFps >= FramegenSettings.MAX_PRESENTATION_FPS) return "fps_cap"
        if (pyrowaveSelected) {
            if (!useZeroFgBackend || isNativeVivid) return "pyrowave"
        }
        return null
    }
}
