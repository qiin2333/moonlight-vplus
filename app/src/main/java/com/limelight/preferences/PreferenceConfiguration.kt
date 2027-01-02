@file:Suppress("DEPRECATION")
package com.limelight.preferences

import androidx.core.content.edit

import com.limelight.nvstream.HostGamepadSelection
import com.limelight.perfhud.PerfHudDensity

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.view.Display
import android.view.KeyEvent
import androidx.preference.PreferenceManager
import com.limelight.binding.audio.MicrophoneButtonPreferences
import com.limelight.binding.input.MouseAxisCorrection
import com.limelight.binding.input.InputDeviceSensorPolicy
import com.limelight.binding.input.haptics.GameRumbleMode
import com.limelight.binding.input.haptics.Ds5SimulationMode
import com.limelight.binding.input.touchpad.TouchpadZoneGeometry
import com.limelight.binding.video.DecoderInputBufferMode
import com.limelight.nvstream.jni.MoonBridge
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

private fun SharedPreferences.getBooleanOrNull(key: String): Boolean? =
    if (contains(key)) getBoolean(key, false) else null

internal enum class ExternalMouseMode {
    OTHER_PRESET, SYSTEM_POINTER, RELATIVE_CAPTURE;

    companion object {
        fun resolve(externalMouseSelected: Boolean, desktopModeSupported: Boolean, desktopModeEnabled: Boolean) = when {
            !externalMouseSelected -> OTHER_PRESET
            // Preserve the native pointer on devices which don't expose the switch.
            desktopModeEnabled || !desktopModeSupported -> SYSTEM_POINTER
            else -> RELATIVE_CAPTURE
        }
    }
}

class PreferenceConfiguration internal constructor(val supportsDesktopMouseMode: Boolean) {
    constructor() : this(false)

    internal fun refreshControllerMotionPreferencesFrom(latest: PreferenceConfiguration) {
        gamepadMotionSensors = latest.gamepadMotionSensors
        gamepadMotionSensorsFallbackToDevice = latest.gamepadMotionSensorsFallbackToDevice
    }

    internal fun refreshHardwareTouchpadPreferencesFrom(latest: PreferenceConfiguration) {
        optimizeHardwareTouchpad = latest.optimizeHardwareTouchpad
        hardwareTouchpadAxisCorrection = latest.hardwareTouchpadAxisCorrection
        hardwareTouchpadPointerSpeedPercent = latest.hardwareTouchpadPointerSpeedPercent
    }

    enum class FormatOption {
        AUTO,
        FORCE_PYROWAVE,
        FORCE_AV1,
        FORCE_HEVC,
        FORCE_H264;

        val supportsSdr10: Boolean
            get() = this == AUTO || this == FORCE_HEVC || this == FORCE_AV1
    }

    enum class AnalogStickForScrolling {
        NONE,
        RIGHT,
        LEFT
    }

    enum class PerfOverlayOrientation {
        HORIZONTAL,
        VERTICAL
    }

    enum class PerfOverlayPosition {
        // 水平方向选项
        TOP,
        BOTTOM,
        // 垂直方向选项（四个角）
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT
    }

    // 位置枚举
    enum class ScreenPosition {
        TOP_LEFT,
        TOP_CENTER,
        TOP_RIGHT,
        CENTER_LEFT,
        CENTER,
        CENTER_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_CENTER,
        BOTTOM_RIGHT
    }

    // ---- Instance fields ----

    var enableDoubleClickDrag = false
    var doubleTapTimeThreshold = 0
    var enableLocalCursorRendering = false
    var optimizeHardwareTouchpad = false
    /** Re-maps tablet touchpad axes when the hardware reports a quarter-turn rotated pad. */
    var hardwareTouchpadAxisCorrection = false
    /** Percent. 100 keeps the physical touchpad size reported to the host. */
    var hardwareTouchpadPointerSpeedPercent = DEFAULT_HARDWARE_TOUCHPAD_POINTER_SPEED
    //自定义按键映射
    var enableCustomKeyMap = false
    // 小米焦点触控笔 Pro 侧滑手势映射
    var enableXiaomiStylusGestureMap = false
    var xiaomiStylusSlideUpVk = DEFAULT_XIAOMI_STYLUS_SLIDE_UP_VK
    var xiaomiStylusSlideDownVk = DEFAULT_XIAOMI_STYLUS_SLIDE_DOWN_VK
    var enableShizukuAccessibility = false
    //修复鼠标中键识别
    var fixMouseMiddle = false
    //修复本地鼠标滚轮识别
    var fixMouseWheel = false

    var width = 0
    var height = 0
    /** True when the user selected the Native resolution entry rather than a fixed preset. */
    var isNativeResolution = false
    /** True when the selected resolution is a user-defined custom mode. */
    var isCustomResolution = false
    /** Display-mode behavior used by Native and custom resolutions. */
    val usesNativeDisplayMode: Boolean
        get() = isNativeResolution || isCustomResolution ||
            PreferenceConfiguration.isNativeResolution(width, height)
    var fps = 0
    var resolutionScale = 100
        set(value) {
            field = ResolutionValidator.normalizeScale(value)
        }
    var bitrate = 0
    var enableMeteredBitrate = false
    var meteredBitrate = 0
    /** Runtime-only key used by an active stream when it persists display changes. */
    var bitratePreferenceKey: String = BITRATE_PREF_STRING
    var fecPercentage = -2
    var enableAdaptiveBitrate = false
    var abrMode: String = "balanced"  // quality | balanced | lowLatency
    var longPressflatRegionPixels = 0 //Assigned to NativeTouchContext.INTIAL_ZONE_PIXELS
    var syncTouchEventWithDisplay = false // if true, view.requestUnbufferedDispatch(event) will be disabled
    var enableEnhancedTouch = false //Assigned to NativeTouchContext.ENABLE_ENHANCED_TOUCH
    var enhancedTouchOnWhichSide = false //Assigned to NativeTouchContext.ENHANCED_TOUCH_ON_RIGHT
    var enhanceTouchZoneDivider = 0 //Assigned to NativeTouchContext.ENHANCED_TOUCH_ZONE_DIVIDER
    var pointerVelocityFactor = 0f //Assigned to NativeTouchContext.POINTER_VELOCITY_FACTOR
    var nativeTouchFingersToToggleKeyboard = 0 // Number of fingers to tap to toggle local on-screen keyboard in native touch mode.
    var enableThreeFingerPanZoom = false // 三指平移/缩放（游戏菜单开关持久化，默认关）

    var videoFormat: FormatOption = FormatOption.AUTO
    internal var decoderInputBufferMode: DecoderInputBufferMode = DecoderInputBufferMode.AUTO
    var deadzonePercentage = 0
    @JvmField var oscOpacity = 0
    var stretchVideo = false
    var enableSops = false
    var playHostAudio = false
    var disableWarnings = false
    var language: String = ""
    var smallIconMode = false
    var multiController = false
    var combineJoyCons = true
    var usbDriver = false
    var allowExperimentalHaptics = false
    var hostGamepadSelection = HostGamepadSelection.AUTOMATIC
    var ds5SimulationMode = Ds5SimulationMode.LEGACY
    var nativeDeviceHaptics = false
    var dualSenseWirelessBridge = false
    var dualSenseDirectBluetooth = false
    @JvmField var flipFaceButtons = false
    var onscreenController = false
    var onscreenKeyboard = false
    var enableCrownFeatures = false
    @JvmField var oscLayout = "xbox"
    @JvmField var onlyL3R3 = false
    @JvmField var showGuideButton = false
    @JvmField var halfHeightOscPortrait = false
    var enable10BitEncoding = false
    var enableHdr = false
    var enableHdrHighBrightness = false
    var hdrBrightnessOverride = false
    var hdrPeakBrightnessNits = 1000
    var hdrMode = 0 // 0=HDR disabled, 1=HDR10/PQ, 2=HLG, 3=HDR10+ (local selection)
    var enablePip = false
    var enablePerfOverlay = false
    var enableJitterMonitor = false
    var perfOverlayLocked = false
    var perfOverlayBgOpacity = 0
    var gameMenuOpacity = DEFAULT_GAME_MENU_OPACITY
    var perfOverlayOrientation: PerfOverlayOrientation = PerfOverlayOrientation.HORIZONTAL
    var perfOverlayPosition: PerfOverlayPosition = PerfOverlayPosition.TOP
    var perfOverlayClockFormat = "system_minutes"
    var perfOverlayStyle: PerfHudDensity = PerfHudDensity.DEFAULT
    var enableSimplifyPerfOverlay = false
    var enableLatencyToast = false
    var enableStun = false
    var screenCombinationMode = -1
    var lockScreenAfterDisconnect = false
    var swapQuitAndDisconnect = false
    var bindAllUsb = false
    var analogStickForScrolling: AnalogStickForScrolling = AnalogStickForScrolling.NONE
    var controllerMouseSpeedPercent = 100
    var controllerMouseDpadArrows = false
    var mouseNavButtons = false
    // Retained for older scene configurations and backups; frame-rate selection is unrestricted.
    var unlockFps = false
    var gameRumbleMode = GameRumbleMode.CONTROLLER
    var deviceRumbleStrength = 0
    var enableAudioVibration = false
    var audioVibrationStrength = 0
    var audioVibrationMode: String = ""
    var audioVibrationScene = 0

    /** Sync local clipboard text changes with the host (Sunshine clipboard sync). */
    var enableClipboardSyncText = false

    /** Sync local clipboard images (PNG) with the host. */
    var enableClipboardSyncImage = false
    var touchscreenTrackpad = false
    /** Use the device touchscreen as the touchpad of a virtual DualSense controller. */
    var screenDs5Touchpad = false
    /** Legacy tap-to-click; standard mode uses double-tap, holding the second contact to hold. */
    var screenDs5SingleTapToClick = false
    /**
     * Touchable rect of the screen DS5 pad, as "left,top,right,bottom" normalized to
     * the stream content: touches inside it reach the pad and the rest of the screen
     * stays regular multi-touch.
     */
    var screenDs5TouchpadZoneRect = TouchpadZoneGeometry.DEFAULT_ZONE_RECT
    /** Ask the host to auto-invoke its touch keyboard when a text field gains focus (Sunshine extension). */
    var touchKeyboardAutoInvoke = false
    /** Auto-open the local IME on API 30+ when the host reports a trusted editable activation. */
    var remoteImeAutoShow = true
    var audioConfiguration: MoonBridge.AudioConfiguration = MoonBridge.AUDIO_CONFIGURATION_STEREO
    /** Negotiated audio codec preference — see [MoonBridge.AUDIO_CODEC_OPUS] etc. */
    var audioCodec: Int = MoonBridge.AUDIO_CODEC_OPUS
    /** Bitrate hint for AC3/E-AC3 in bps; 0 lets the server pick. */
    var audioCodecBitrate: Int = 0
    /** AC3 passthrough AudioTrack buffer size in bytes — trade jitter resilience for latency. */
    var audioPassthroughBufferBytes: Int = 16 * 1024
    var useAc3Iec61937: Boolean = false
    var framePacing = 0
    var absoluteMouseMode = false
    internal var mouseCaptureMode = MouseCaptureMode.AUTO
    var desktopMouseSpeedPercent = 100
    internal val externalMouseMode: ExternalMouseMode
        get() = ExternalMouseMode.resolve(enableNativeMousePointer, supportsDesktopMouseMode, absoluteMouseMode)
    internal val usesSystemMousePointer: Boolean
        get() = externalMouseMode == ExternalMouseMode.SYSTEM_POINTER
    var mouseAxisCorrection = MouseAxisCorrection.OFF
    var enableNativeMousePointer = false
    var enableAudioFx = false
    var enableSpatializer = false
    /** When false, SmartAudioRenderer skips PCM/AC3 passthrough and always uses the software renderer. */
    var enableAudioPassthrough = false
    var forceMtkMaxOperatingRate = false
    /** HEVC 解码器低延迟模式：AUTO 按 Amlogic 类规则跳过，OFF 全局跳过，ON 恢复旧行为。 */
    var hevcLowLatencyMode = HEVC_LOW_LATENCY_AUTO
    var reduceRefreshRate = false
    var fullRange = false
    var gamepadMotionSensors = false
    var gamepadTouchpadAsMouse = false
    var gamepadMotionSensorsFallbackToDevice = false
    var reverseResolution = false
    var rotableScreen = false
    // Persistent: enable mapping gyroscope motion to right analog stick
    var gyroToRightStick = false
    // Persistent: enable mapping gyroscope motion to relative mouse movement
    var gyroToMouse = false
    // Persistent: sensitivity multiplier (higher -> faster)
    var gyroSensitivityMultiplier = 0f
    // Persistent: activation keycode to hold (Android keycode); 0 means LT analog, 1 means RT analog, otherwise Android key
    var gyroActivationKeyCode = 0
    // Persistent: invert X-axis direction for gyro input
    var gyroInvertXAxis = false
    // Persistent: invert Y-axis direction for gyro input
    var gyroInvertYAxis = false
    // Card visibility
    var showBitrateCard = false
    var showDisplaySettingsCard = true
    var showAudioHapticsCard = false
    var showGyroCard = false
    var showQuickKeyCard = false
    // Waveform routes are capability-driven, but the status/test card can still be hidden.
    var showWaveformHapticsCard = true

    // 麦克风设置
    var enableMic = false
    var micBitrate = 0
    var micIconColor: String = ""
    var micMenuActionMode: String = MIC_MENU_ACTION_SHOW_BUTTON
    var micInitialState: String = MicrophoneInitialState.OFF.preferenceValue

    // 麦克风音量增益及其平衡设置
    var micVolumeProcessingEnabled = false // 音量增益及其平衡总开关
    var micGainEnabled = false // 音量增益（固定增益）
    var micGainDb = 0 // 固定增益 dB -20~+20，0dB为原始音量
    var micBalanceEnabled = false // 音量平衡（自动增益）
    var micBalanceTargetPercent = 50 // 平衡目标音量百分比 1-100
    var micVoiceEnhancementEnabled = true // 人声增强独立开关（默认开启）

    // ESC菜单设置
    var enableEscMenu = false
    var escMenuKey = 0

    // Start键菜单设置
    var enableStartKeyMenu = false

    // 控制流only模式设置
    var controlOnly = false

    // 输出缓冲区队列大小
    var outputBufferQueueLimit = 0

    var screenPosition: ScreenPosition = ScreenPosition.CENTER
    var screenOffsetX = 0
    var screenOffsetY = 0

    var useExternalDisplay = false

    // 悬浮球设置
    var enableFloatBall = false
    var floatBallAutoHideDelay = 0

    // 悬浮球交互监听器设置
    var floatBallSingleClickAction: String = ""
    var floatBallDoubleClickAction: String = ""
    var floatBallTripleClickAction: String = ""
    var floatBallLongClickAction: String = ""
    var floatBallSwipeUpAction: String = ""
    var floatBallSwipeDownAction: String = ""
    var floatBallSwipeLeftAction: String = ""
    var floatBallSwipeRightAction: String = ""

    // ---- Instance methods ----

    fun writePreferences(context: Context): Boolean {
        return writePreferences(context, false)
    }

    /**
     * 写入设置到SharedPreferences
     * @param context 上下文
     * @param synchronous 是否同步写入（true使用commit，false使用apply）
     * @return 是否成功
     */
    fun writePreferences(context: Context, synchronous: Boolean): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context) ?: return false

        return try {
            // 转换枚举为字符串
            val positionString = when (screenPosition) {
                ScreenPosition.TOP_LEFT -> "top_left"
                ScreenPosition.TOP_CENTER -> "top_center"
                ScreenPosition.TOP_RIGHT -> "top_right"
                ScreenPosition.CENTER_LEFT -> "center_left"
                ScreenPosition.CENTER_RIGHT -> "center_right"
                ScreenPosition.BOTTOM_LEFT -> "bottom_left"
                ScreenPosition.BOTTOM_CENTER -> "bottom_center"
                ScreenPosition.BOTTOM_RIGHT -> "bottom_right"
                ScreenPosition.CENTER -> "center"
            }

            val resolutionPreference = if (isNativeResolution) {
                RES_NATIVE
            } else {
                "${width}x${height}"
            }
            val persistedMeteredBitrate = if (meteredBitrate > 0) {
                meteredBitrate
            } else {
                getDefaultMeteredBitrate(bitrate)
            }

            val editor = prefs.edit()
                .putString(RESOLUTION_PREF_STRING, resolutionPreference)
                .putString(FPS_PREF_STRING, fps.toString())
                .putInt(bitratePreferenceKey, bitrate)
                .putBoolean(ENABLE_METERED_BITRATE_PREF_STRING, enableMeteredBitrate)
                .putInt(METERED_BITRATE_PREF_STRING, persistedMeteredBitrate)
                .putString(VIDEO_FORMAT_PREF_STRING, getVideoFormatPreferenceString(videoFormat))
                .putString(DECODER_INPUT_BUFFER_MODE_PREF_STRING, decoderInputBufferMode.preferenceValue)
                .putBoolean(ENABLE_10BIT_PREF_STRING, enable10BitEncoding)
                .putBoolean(ENABLE_HDR_PREF_STRING, enableHdr)
                .putBoolean(ENABLE_HDR_HIGH_BRIGHTNESS_PREF_STRING, enableHdrHighBrightness)
                .putBoolean(HDR_BRIGHTNESS_OVERRIDE_PREF_STRING, hdrBrightnessOverride)
                .putInt(HDR_PEAK_BRIGHTNESS_NITS_PREF_STRING, hdrPeakBrightnessNits)
                .putBoolean(ENABLE_PERF_OVERLAY_STRING, enablePerfOverlay)
                .putBoolean(ENABLE_JITTER_MONITOR_STRING, enableJitterMonitor)
                .putBoolean(PERF_OVERLAY_LOCKED_STRING, perfOverlayLocked)
                .putInt(PERF_OVERLAY_BG_OPACITY_STRING, perfOverlayBgOpacity)
                .putString(PERF_OVERLAY_CLOCK_FORMAT_STRING, perfOverlayClockFormat)
                .putString(PERF_OVERLAY_STYLE_STRING, perfOverlayStyle.prefValue)
                .putInt(GAME_MENU_OPACITY_PREF_STRING, gameMenuOpacity)
                .putBoolean(REVERSE_RESOLUTION_PREF_STRING, reverseResolution)
                .putBoolean(ROTABLE_SCREEN_PREF_STRING, rotableScreen)
                .putBoolean(SHOW_BITRATE_CARD_PREF_STRING, showBitrateCard)
                .putBoolean(SHOW_DISPLAY_SETTINGS_CARD_PREF_STRING, showDisplaySettingsCard)
                .putBoolean(SHOW_AUDIO_HAPTICS_CARD_PREF_STRING, showAudioHapticsCard)
                .putBoolean(SHOW_GYRO_CARD_PREF_STRING, showGyroCard)
                .putBoolean(SHOW_WAVEFORM_HAPTICS_CARD_PREF_STRING, showWaveformHapticsCard)
                .putBoolean(AUDIO_VIBRATION_ENABLE_PREF_STRING, enableAudioVibration)
                .putInt(AUDIO_VIBRATION_STRENGTH_PREF_STRING, audioVibrationStrength)
                .putString(AUDIO_VIBRATION_MODE_PREF_STRING, audioVibrationMode)
                .putInt(CONTROLLER_MOUSE_SPEED_PREF_STRING, controllerMouseSpeedPercent)
                .putString(CONTROLLER_MOUSE_DPAD_PREF_STRING,
                    if (controllerMouseDpadArrows) "arrows" else "scroll")
                .putString(AUDIO_VIBRATION_SCENE_PREF_STRING, audioVibrationScene.toString())
                .putString(SCREEN_POSITION_PREF_STRING, positionString)
                .putInt(SCREEN_OFFSET_X_PREF_STRING, screenOffsetX)
                .putInt(SCREEN_OFFSET_Y_PREF_STRING, screenOffsetY)
                .putBoolean(USE_EXTERNAL_DISPLAY_PREF_STRING, useExternalDisplay)
                .putBoolean(ENABLE_MIC_PREF_STRING, enableMic)
                .putInt(MIC_BITRATE_PREF_STRING, micBitrate)
                .putString(MIC_ICON_COLOR_PREF_STRING, micIconColor)
                .putString(MIC_MENU_ACTION_MODE_PREF_STRING, micMenuActionMode)
                .putString(MIC_INITIAL_STATE_PREF_STRING, micInitialState)
                .putString(
                    MIC_VOLUME_PROCESSING_MODE_PREF_STRING,
                    MicVolumeProcessingPolicy.modeFor(
                        micVolumeProcessingEnabled,
                        micGainEnabled,
                        micBalanceEnabled,
                    ),
                )
                .putBoolean(MIC_VOLUME_PROCESSING_PREF_STRING, micVolumeProcessingEnabled)
                .putBoolean(MIC_GAIN_ENABLED_PREF_STRING, micGainEnabled)
                .putInt(MIC_GAIN_DB_PREF_STRING, micGainDb)
                .putBoolean(MIC_BALANCE_ENABLED_PREF_STRING, micBalanceEnabled && !micGainEnabled)
                .putInt(MIC_BALANCE_TARGET_PERCENT_PREF_STRING, micBalanceTargetPercent)
                .putBoolean(MIC_VOICE_ENHANCEMENT_PREF_STRING, micVoiceEnhancementEnabled)
                .putBoolean(ENABLE_ESC_MENU_PREF_STRING, enableEscMenu)
                .putString(ESC_MENU_KEY_PREF_STRING, escMenuKey.toString())
                .putBoolean(ENABLE_START_KEY_MENU_PREF_STRING, enableStartKeyMenu)
                .putBoolean(CONTROL_ONLY_PREF_STRING, controlOnly)
                .putBoolean(ENABLE_ENHANCED_TOUCH_PREF_STRING, enableEnhancedTouch)
                .putInt(LONG_PRESS_FLAT_REGION_PIXELS_PREF_STRING, longPressflatRegionPixels)
                .putBoolean(ENHANCED_TOUCH_ON_RIGHT_PREF_STRING, enhancedTouchOnWhichSide)
                .putInt(ENHANCED_TOUCH_ZONE_DIVIDER_PREF_STRING, enhanceTouchZoneDivider)
                .putInt(
                    POINTER_VELOCITY_FACTOR_PREF_STRING,
                    pointerVelocityFactor.roundToInt()
                )
                .putBoolean(TOUCHSCREEN_TRACKPAD_PREF_STRING, touchscreenTrackpad)
                .putBoolean(TOUCH_KEYBOARD_AUTO_INVOKE_PREF_STRING, touchKeyboardAutoInvoke)
                .putBoolean(REMOTE_IME_AUTO_SHOW_PREF_STRING, remoteImeAutoShow)
                .putBoolean(ENABLE_NATIVE_MOUSE_POINTER_PREF_STRING, enableNativeMousePointer)
                .putString(MOUSE_AXIS_CORRECTION_PREF_STRING, mouseAxisCorrection.preferenceValue)
                .putBoolean(SCREEN_DS5_TOUCHPAD_PREF_STRING, screenDs5Touchpad)
                .putBoolean(SCREEN_DS5_SINGLE_TAP_TO_CLICK_PREF_STRING, screenDs5SingleTapToClick)
                .putString(SCREEN_DS5_TOUCHPAD_ZONE_RECT_PREF_STRING, screenDs5TouchpadZoneRect)
                .putBoolean(FORCE_MTK_MAX_OPERATING_RATE_PREF_STRING, forceMtkMaxOperatingRate)
                .putString(
                    HEVC_LOW_LATENCY_MODE_PREF_STRING,
                    when (hevcLowLatencyMode) {
                        HEVC_LOW_LATENCY_ON -> "on"
                        HEVC_LOW_LATENCY_OFF -> "off"
                        else -> DEFAULT_HEVC_LOW_LATENCY_MODE
                    }
                )
                .putBoolean(ENABLE_DOUBLE_CLICK_DRAG_PREF_STRING, enableDoubleClickDrag)
                .putBoolean(ENABLE_LOCAL_CURSOR_RENDERING_PREF_STRING, enableLocalCursorRendering)
                // Touchpad preferences are edited and synchronized independently. Generic saves
                // must not rewrite them from a possibly stale stream snapshot.
                .putFloat(GYRO_SENSITIVITY_MULTIPLIER_PREF_STRING, gyroSensitivityMultiplier)
                .putBoolean(GYRO_INVERT_X_AXIS_PREF_STRING, gyroInvertXAxis)
                .putBoolean(GYRO_INVERT_Y_AXIS_PREF_STRING, gyroInvertYAxis)
                .putInt(GYRO_ACTIVATION_KEY_CODE_PREF_STRING, gyroActivationKeyCode)
                .putBoolean(GYRO_TO_RIGHT_STICK_PREF_STRING, gyroToRightStick)
                .putBoolean(GYRO_TO_MOUSE_PREF_STRING, gyroToMouse)

            if (synchronous) {
                editor.commit()
            } else {
                editor.apply()
                true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /** Save an explicit visibility change; unrelated saves must leave the orientation default unset. */
    fun setQuickKeyCardVisibility(context: Context, visible: Boolean) {
        if (showQuickKeyCard == visible) return
        showQuickKeyCard = visible
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean(SHOW_QuickKeyCard, visible)
            .apply()
    }

    /**
     * Persist the display settings owned by the in-game bitrate card.
     * These keys match the settings page, and unrelated preferences stay untouched.
     */
    fun writeDisplayPreferences(
        context: Context,
        synchronous: Boolean = false,
        bitratePreferenceKey: String? = null
    ): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context) ?: return false
        return try {
            val editor = prefs.edit()
            DisplayPreferenceValues.of(
                nativeResolution = isNativeResolution,
                width = width,
                height = height,
                reverseResolution = reverseResolution,
                fps = fps,
                bitrate = bitrate,
                bitratePreferenceKey = bitratePreferenceKey ?: this.bitratePreferenceKey,
                adaptiveBitrate = enableAdaptiveBitrate,
                abrMode = abrMode,
                screenCombinationMode = screenCombinationMode
            ).forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                }
            }
            if (synchronous) editor.commit() else {
                editor.apply()
                true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /** Persist only the split direct-touch fields owned by sensitivity presets. */
    fun writeTouchPointerPreferences(context: Context, synchronous: Boolean = false): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context) ?: return false
        return try {
            val editor = prefs.edit()
                .putInt(LONG_PRESS_FLAT_REGION_PIXELS_PREF_STRING, longPressflatRegionPixels)
                .putBoolean(ENHANCED_TOUCH_ON_RIGHT_PREF_STRING, enhancedTouchOnWhichSide)
                .putInt(ENHANCED_TOUCH_ZONE_DIVIDER_PREF_STRING, enhanceTouchZoneDivider)
                .putInt(POINTER_VELOCITY_FACTOR_PREF_STRING, pointerVelocityFactor.roundToInt())
            if (synchronous) editor.commit() else {
                editor.apply()
                true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Persist only the quality/display settings that PcView scene presets own.
     * This keeps scene switching from rewriting unrelated input, audio, or UI prefs.
     */
    fun writeScenePreferences(
        context: Context,
        bitratePreferenceKey: String = BITRATE_PREF_STRING,
    ): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context) ?: return false

        return try {
            prefs.edit()
                .putString(
                    RESOLUTION_PREF_STRING,
                    if (isNativeResolution) RES_NATIVE else "${width}x${height}"
                )
                .putString(FPS_PREF_STRING, fps.toString())
                .putInt(bitratePreferenceKey, bitrate)
                .putBoolean(ADAPTIVE_BITRATE_PREF_STRING, enableAdaptiveBitrate)
                .putString(ABR_MODE_PREF_STRING, abrMode)
                .putString(VIDEO_FORMAT_PREF_STRING, getVideoFormatPreferenceString(videoFormat))
                .putString(FRAME_PACING_PREF_STRING, getFramePacingPreferenceString(framePacing))
                .putBoolean(STRETCH_PREF_STRING, stretchVideo)
                .putBoolean(SOPS_PREF_STRING, enableSops)
                .putBoolean(UNLOCK_FPS_STRING, unlockFps)
                .putBoolean(REDUCE_REFRESH_RATE_PREF_STRING, reduceRefreshRate)
                .putBoolean(FULL_RANGE_PREF_STRING, fullRange)
                .putBoolean(ENABLE_10BIT_PREF_STRING, enable10BitEncoding)
                .putBoolean(ENABLE_HDR_PREF_STRING, enableHdr)
                .putBoolean(ENABLE_HDR_HIGH_BRIGHTNESS_PREF_STRING, enableHdrHighBrightness)
                .putBoolean(HDR_BRIGHTNESS_OVERRIDE_PREF_STRING, hdrBrightnessOverride)
                .putInt(HDR_PEAK_BRIGHTNESS_NITS_PREF_STRING, hdrPeakBrightnessNits)
                .putString(HDR_MODE_PREF_STRING, hdrMode.toString())
                .putBoolean(ENABLE_PERF_OVERLAY_STRING, enablePerfOverlay)
                .putBoolean(ENABLE_JITTER_MONITOR_STRING, enableJitterMonitor)
                .putBoolean(PERF_OVERLAY_LOCKED_STRING, perfOverlayLocked)
                .putInt(PERF_OVERLAY_BG_OPACITY_STRING, perfOverlayBgOpacity)
                .putInt(GAME_MENU_OPACITY_PREF_STRING, gameMenuOpacity)
                .putString(PERF_OVERLAY_ORIENTATION_STRING, getPerfOverlayOrientationPreferenceString(perfOverlayOrientation))
                .putString(PERF_OVERLAY_POSITION_STRING, getPerfOverlayPositionPreferenceString(perfOverlayPosition))
                .putString(PERF_OVERLAY_CLOCK_FORMAT_STRING, perfOverlayClockFormat)
                .putString(PERF_OVERLAY_STYLE_STRING, perfOverlayStyle.prefValue)
                .apply()
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun copy(): PreferenceConfiguration {
        val copy = PreferenceConfiguration(supportsDesktopMouseMode)
        copy.width = this.width
        copy.height = this.height
        copy.isNativeResolution = this.isNativeResolution
        copy.isCustomResolution = this.isCustomResolution
        copy.fps = this.fps
        copy.resolutionScale = this.resolutionScale
        copy.bitrate = this.bitrate
        copy.enableMeteredBitrate = this.enableMeteredBitrate
        copy.meteredBitrate = this.meteredBitrate
        copy.bitratePreferenceKey = this.bitratePreferenceKey
        copy.fecPercentage = this.fecPercentage
        copy.enableAdaptiveBitrate = this.enableAdaptiveBitrate
        copy.abrMode = this.abrMode
        copy.videoFormat = this.videoFormat
        copy.decoderInputBufferMode = this.decoderInputBufferMode
        copy.framePacing = this.framePacing
        copy.stretchVideo = this.stretchVideo
        copy.enableSops = this.enableSops
        copy.unlockFps = this.unlockFps
        copy.reduceRefreshRate = this.reduceRefreshRate
        copy.fullRange = this.fullRange
        copy.enable10BitEncoding = this.enable10BitEncoding
        copy.enableHdr = this.enableHdr
        copy.enableHdrHighBrightness = this.enableHdrHighBrightness
        copy.hdrBrightnessOverride = this.hdrBrightnessOverride
        copy.hdrPeakBrightnessNits = this.hdrPeakBrightnessNits
        copy.hdrMode = this.hdrMode
        copy.enablePerfOverlay = this.enablePerfOverlay
        copy.enableJitterMonitor = this.enableJitterMonitor
        copy.perfOverlayLocked = this.perfOverlayLocked
        copy.perfOverlayBgOpacity = this.perfOverlayBgOpacity
        copy.gameMenuOpacity = this.gameMenuOpacity
        copy.perfOverlayOrientation = this.perfOverlayOrientation
        copy.perfOverlayPosition = this.perfOverlayPosition
        copy.perfOverlayClockFormat = this.perfOverlayClockFormat
        copy.perfOverlayStyle = this.perfOverlayStyle
        copy.reverseResolution = this.reverseResolution
        copy.rotableScreen = this.rotableScreen
        copy.screenPosition = this.screenPosition
        copy.screenOffsetX = this.screenOffsetX
        copy.screenOffsetY = this.screenOffsetY
        copy.useExternalDisplay = this.useExternalDisplay
        copy.enableMic = this.enableMic
        copy.controlOnly = this.controlOnly
        copy.outputBufferQueueLimit = this.outputBufferQueueLimit
        copy.micBitrate = this.micBitrate
        copy.micIconColor = this.micIconColor
        copy.micMenuActionMode = this.micMenuActionMode
        copy.micInitialState = this.micInitialState
        copy.micVolumeProcessingEnabled = this.micVolumeProcessingEnabled
        copy.micGainEnabled = this.micGainEnabled
        copy.micGainDb = this.micGainDb
        copy.micBalanceEnabled = this.micBalanceEnabled
        copy.micBalanceTargetPercent = this.micBalanceTargetPercent
        copy.micVoiceEnhancementEnabled = this.micVoiceEnhancementEnabled
        copy.enableEscMenu = this.enableEscMenu
        copy.escMenuKey = this.escMenuKey
        copy.enableStartKeyMenu = this.enableStartKeyMenu
        copy.enableNativeMousePointer = this.enableNativeMousePointer
        copy.absoluteMouseMode = absoluteMouseMode
        copy.mouseCaptureMode = mouseCaptureMode
        copy.desktopMouseSpeedPercent = desktopMouseSpeedPercent
        copy.mouseAxisCorrection = this.mouseAxisCorrection
        copy.forceMtkMaxOperatingRate = this.forceMtkMaxOperatingRate
        copy.hevcLowLatencyMode = this.hevcLowLatencyMode
        copy.enableXiaomiStylusGestureMap = this.enableXiaomiStylusGestureMap
        copy.xiaomiStylusSlideUpVk = this.xiaomiStylusSlideUpVk
        copy.xiaomiStylusSlideDownVk = this.xiaomiStylusSlideDownVk
        copy.enableDoubleClickDrag = this.enableDoubleClickDrag
        copy.enableLocalCursorRendering = this.enableLocalCursorRendering
        copy.optimizeHardwareTouchpad = this.optimizeHardwareTouchpad
        copy.hardwareTouchpadAxisCorrection = this.hardwareTouchpadAxisCorrection
        copy.hardwareTouchpadPointerSpeedPercent = this.hardwareTouchpadPointerSpeedPercent
        copy.gyroToRightStick = this.gyroToRightStick
        copy.gyroToMouse = this.gyroToMouse
        copy.gyroSensitivityMultiplier = this.gyroSensitivityMultiplier
        copy.gyroActivationKeyCode = this.gyroActivationKeyCode
        copy.gyroInvertXAxis = this.gyroInvertXAxis
        copy.gyroInvertYAxis = this.gyroInvertYAxis
        copy.enableAudioVibration = this.enableAudioVibration
        copy.controllerMouseSpeedPercent = this.controllerMouseSpeedPercent
        copy.controllerMouseDpadArrows = this.controllerMouseDpadArrows
        copy.audioVibrationStrength = this.audioVibrationStrength
        copy.audioVibrationMode = this.audioVibrationMode
        copy.audioVibrationScene = this.audioVibrationScene
        copy.showBitrateCard = this.showBitrateCard
        copy.showDisplaySettingsCard = this.showDisplaySettingsCard
        copy.showAudioHapticsCard = this.showAudioHapticsCard
        copy.showGyroCard = this.showGyroCard
        copy.showQuickKeyCard = this.showQuickKeyCard
        copy.showWaveformHapticsCard = this.showWaveformHapticsCard
        return copy
    }

    // ---- Companion (static members) ----

    companion object {
        // ---- Private pref key constants ----
        // ---- Xiaomi Focus Pen Pro stylus gesture mapping ----
        const val XIAOMI_STYLUS_GESTURE_MAP_PREF_STRING = "checkbox_xiaomi_stylus_gesture_map"
        const val XIAOMI_STYLUS_SLIDE_UP_VK_PREF_STRING = "stylus_slide_up_vk"
        const val XIAOMI_STYLUS_SLIDE_DOWN_VK_PREF_STRING = "stylus_slide_down_vk"
        const val DEFAULT_XIAOMI_STYLUS_GESTURE_MAP = false
        const val DEFAULT_XIAOMI_STYLUS_SLIDE_UP_VK = 0x21 // VK_PRIOR / Page Up
        const val DEFAULT_XIAOMI_STYLUS_SLIDE_DOWN_VK = 0x22 // VK_NEXT / Page Down
        private const val MIN_STYLUS_VK = 0x01
        private const val MAX_STYLUS_VK = 0xFE

        private const val ENABLE_DOUBLE_CLICK_DRAG_PREF_STRING = "pref_enable_double_click_drag"
        private const val DOUBLE_TAP_TIME_THRESHOLD_PREF_STRING = "seekbar_double_tap_time_threshold"
        private const val ENABLE_LOCAL_CURSOR_RENDERING_PREF_STRING = "pref_enable_local_cursor_rendering"
        private const val OPTIMIZE_HARDWARE_TOUCHPAD_PREF_STRING = "checkbox_optimize_hardware_touchpad"
        internal const val HARDWARE_TOUCHPAD_AXIS_CORRECTION_PREF_STRING = "checkbox_hardware_touchpad_axis_correction"
        private const val HARDWARE_TOUCHPAD_POINTER_SPEED_PREF_STRING = "seekbar_hardware_touchpad_pointer_speed"

        private const val LEGACY_RES_FPS_PREF_STRING = "list_resolution_fps"
        private const val LEGACY_ENABLE_51_SURROUND_PREF_STRING = "checkbox_51_surround"

        private const val BITRATE_PREF_OLD_STRING = "seekbar_bitrate"
        const val ADAPTIVE_BITRATE_PREF_STRING = "checkbox_adaptive_bitrate"
        const val ABR_MODE_PREF_STRING = "list_abr_mode"
        const val ENABLE_METERED_BITRATE_PREF_STRING = "checkbox_enable_metered_bitrate"
        const val METERED_BITRATE_PREF_STRING = "seekbar_metered_bitrate_kbps"
        private const val STRETCH_PREF_STRING = "checkbox_stretch_video"
        private const val SOPS_PREF_STRING = "checkbox_enable_sops"
        private const val DISABLE_TOASTS_PREF_STRING = "checkbox_disable_warnings"
        private const val HOST_AUDIO_PREF_STRING = "checkbox_host_audio"
        private const val DEADZONE_PREF_STRING = "seekbar_deadzone"
        private const val OSC_OPACITY_PREF_STRING = "seekbar_osc_opacity"
        internal const val LANGUAGE_PREF_STRING = "list_languages"
        private const val SMALL_ICONS_PREF_STRING = "checkbox_small_icon_mode"
        private const val MULTI_CONTROLLER_PREF_STRING = "checkbox_multi_controller"
        private const val USB_DRIVER_PREF_SRING = "checkbox_usb_driver"
        private const val DUALSENSE_WIRELESS_BRIDGE_PREF_STRING =
            "checkbox_dualsense_wireless_bridge"
        const val DUALSENSE_DIRECT_BLUETOOTH_PREF_STRING =
            "checkbox_dualsense_direct_bluetooth"
        internal const val VIDEO_FORMAT_PREF_STRING = "video_format"
        private const val DECODER_INPUT_BUFFER_MODE_PREF_STRING = "decoder_input_buffer_mode"
        private const val ONSCREEN_KEYBOARD_PREF_STRING = "checkbox_show_onscreen_keyboard"
        private const val ONLY_L3_R3_PREF_STRING = "checkbox_only_show_L3R3"
        private const val SHOW_GUIDE_BUTTON_PREF_STRING = "checkbox_show_guide_button"
        private const val HALF_HEIGHT_OSC_PORTRAIT_PREF_STRING = "checkbox_half_height_osc_portrait"
        private const val LEGACY_DISABLE_FRAME_DROP_PREF_STRING = "checkbox_disable_frame_drop"
        internal const val ENABLE_10BIT_PREF_STRING = "checkbox_enable_10bit"
        internal const val ENABLE_HDR_PREF_STRING = "checkbox_enable_hdr"
        private const val ENABLE_HDR_HIGH_BRIGHTNESS_PREF_STRING = "checkbox_enable_hdr_high_brightness"
        private const val HDR_BRIGHTNESS_OVERRIDE_PREF_STRING = "checkbox_hdr_brightness_override"
        private const val HDR_PEAK_BRIGHTNESS_NITS_PREF_STRING = "seekbar_hdr_peak_brightness_nits"
        private const val HDR_MODE_PREF_STRING = "list_hdr_mode" // 0=SDR, 1=HDR10, 2=HLG, 3=HDR10+
        private const val ENABLE_PIP_PREF_STRING = "checkbox_enable_pip"
        private const val ENABLE_PERF_OVERLAY_STRING = "checkbox_enable_perf_overlay"
        private const val ENABLE_JITTER_MONITOR_STRING = "checkbox_enable_jitter_monitor"
        private const val PERF_OVERLAY_LOCKED_STRING = "perf_overlay_locked"
        private const val PERF_OVERLAY_BG_OPACITY_STRING = "seekbar_perf_overlay_bg_opacity"
        private const val PERF_OVERLAY_CLOCK_FORMAT_STRING = "list_perf_overlay_clock_format"
        const val GAME_MENU_OPACITY_PREF_STRING = "seekbar_game_menu_opacity"
        private const val PERF_OVERLAY_ORIENTATION_STRING = "list_perf_overlay_orientation"
        private const val PERF_OVERLAY_POSITION_STRING = "list_perf_overlay_position"
        const val PERF_OVERLAY_STYLE_STRING = "list_perf_overlay_style"
        private const val BIND_ALL_USB_STRING = "checkbox_usb_bind_all"
        private const val ANALOG_SCROLLING_PREF_STRING = "analog_scrolling"
        const val CONTROLLER_MOUSE_SPEED_PREF_STRING = "controller_mouse_speed_percent"
        const val CONTROLLER_MOUSE_DPAD_PREF_STRING = "controller_mouse_dpad_behavior"
        private const val MOUSE_NAV_BUTTONS_STRING = "checkbox_mouse_nav_buttons"
        private const val LEGACY_VIBRATE_FALLBACK_PREF_STRING = "checkbox_vibrate_fallback"
        const val GAME_RUMBLE_MODE_PREF_STRING = "list_game_rumble_mode"
        private const val DEVICE_RUMBLE_STRENGTH_PREF_STRING = "seekbar_vibrate_fallback_strength"
        private const val AUDIO_VIBRATION_ENABLE_PREF_STRING = "checkbox_audio_vibration"
        private const val CLIPBOARD_SYNC_TEXT_PREF_STRING = "checkbox_clipboard_sync_text"
        private const val CLIPBOARD_SYNC_IMAGE_PREF_STRING = "checkbox_clipboard_sync_image"
        private const val AUDIO_VIBRATION_STRENGTH_PREF_STRING = "seekbar_audio_vibration_strength"
        private const val AUDIO_VIBRATION_MODE_PREF_STRING = "list_audio_vibration_mode"
        private const val AUDIO_VIBRATION_SCENE_PREF_STRING = "list_audio_vibration_scene"
        private const val FLIP_FACE_BUTTONS_PREF_STRING = "checkbox_flip_face_buttons"
        private const val LATENCY_TOAST_PREF_STRING = "checkbox_enable_post_stream_toast"
        internal const val ENABLE_STUN_PREF_STRING = "checkbox_enable_stun"
        private const val LOCK_SCREEN_AFTER_DISCONNECT_PREF_STRING = "checkbox_lock_screen_after_disconnect"
        private const val SWAP_QUIT_AND_DISCONNECT_PERF_STRING = "checkbox_swap_quit_and_disconnect"
        const val SCREEN_COMBINATION_MODE_PREF_STRING = "list_screen_combination_mode"
        const val FRAME_PACING_PREF_STRING = "frame_pacing"
        internal const val ABSOLUTE_MOUSE_LOCK_PREF_STRING = "checkbox_absolute_mouse_lock"
        internal const val MOUSE_CAPTURE_MODE_PREF_STRING = "list_mouse_capture_mode"
        internal const val DESKTOP_MOUSE_SPEED_PREF_STRING = "seekbar_desktop_mouse_speed"
        internal val DESKTOP_MOUSE_SPEED_RANGE = 50..300
        internal const val ABSOLUTE_MOUSE_MODE_PREF_STRING = "checkbox_absolute_mouse_mode"
        internal fun readAbsoluteMouseMode(prefs: SharedPreferences): Boolean =
            prefs.getBoolean(ABSOLUTE_MOUSE_MODE_PREF_STRING, DEFAULT_ABSOLUTE_MOUSE_MODE)
        internal fun supportsDesktopMouseMode(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.hasSystemFeature("com.nvidia.feature.shield")
        private const val MOUSE_AXIS_CORRECTION_PREF_STRING = "list_mouse_axis_correction"
        // Card visibility preferences
        private const val SHOW_BITRATE_CARD_PREF_STRING = "checkbox_show_bitrate_card"
        internal const val SHOW_DISPLAY_SETTINGS_CARD_PREF_STRING = "checkbox_show_display_settings_card"
        private const val SHOW_AUDIO_HAPTICS_CARD_PREF_STRING = "checkbox_show_audio_haptics_card"
        private const val SHOW_GYRO_CARD_PREF_STRING = "checkbox_show_gyro_card"
        @Suppress("ConstPropertyName")
        private const val SHOW_QuickKeyCard = "checkbox_show_QuickKeyCard"
        internal const val SHOW_WAVEFORM_HAPTICS_CARD_PREF_STRING = "checkbox_show_waveform_haptics_card"

        private const val ENHANCED_TOUCH_ON_RIGHT_PREF_STRING = "checkbox_enhanced_touch_on_which_side"
        private const val ENHANCED_TOUCH_ZONE_DIVIDER_PREF_STRING = "enhanced_touch_zone_divider"
        private const val POINTER_VELOCITY_FACTOR_PREF_STRING = "pointer_velocity_factor"

        private const val ENABLE_AUDIO_FX_PREF_STRING = "checkbox_enable_audiofx"
        private const val ENABLE_SPATIALIZER_PREF_STRING = "checkbox_enable_spatializer"
        private const val ENABLE_AUDIO_PASSTHROUGH_PREF_STRING = "checkbox_enable_audio_passthrough"
        private const val AC3_IEC61937_PREF_STRING = "checkbox_ac3_iec61937"
        private const val DEFAULT_ENABLE_AUDIO_PASSTHROUGH = false
        private const val FORCE_MTK_MAX_OPERATING_RATE_PREF_STRING = "checkbox_force_mtk_max_operating_rate"
        private const val DEFAULT_FORCE_MTK_MAX_OPERATING_RATE = false
        const val HEVC_LOW_LATENCY_AUTO = 0
        const val HEVC_LOW_LATENCY_ON = 1
        const val HEVC_LOW_LATENCY_OFF = 2
        private const val HEVC_LOW_LATENCY_MODE_PREF_STRING = "list_hevc_low_latency_mode"
        private const val DEFAULT_HEVC_LOW_LATENCY_MODE = "auto"
        private const val REDUCE_REFRESH_RATE_PREF_STRING = "checkbox_reduce_refresh_rate"
        internal const val FULL_RANGE_PREF_STRING = "checkbox_full_range"
        private const val GAMEPAD_TOUCHPAD_AS_MOUSE_PREF_STRING = "checkbox_gamepad_touchpad_as_mouse"
        private const val GAMEPAD_MOTION_SENSORS_PREF_STRING = "checkbox_gamepad_motion_sensors"
        private const val GAMEPAD_MOTION_SENSORS_ANDROID12_MIGRATION_PREF_STRING =
            "gamepad_motion_sensors_android12_opt_in_migrated"
        internal const val GAMEPAD_MOTION_SENSORS_ANDROID12_CONFIRMED_PREF_STRING =
            "gamepad_motion_sensors_android12_opt_in_confirmed"
        private const val GAMEPAD_MOTION_FALLBACK_PREF_STRING = "checkbox_gamepad_motion_fallback"

        // 陀螺仪偏好设置
        private const val GYRO_SENSITIVITY_MULTIPLIER_PREF_STRING = "gyro_sensitivity_multiplier"
        private const val GYRO_INVERT_X_AXIS_PREF_STRING = "gyro_invert_x_axis"
        private const val GYRO_INVERT_Y_AXIS_PREF_STRING = "gyro_invert_y_axis"
        private const val GYRO_ACTIVATION_KEY_CODE_PREF_STRING = "gyro_activation_key_code"
        private const val GYRO_TO_RIGHT_STICK_PREF_STRING = "gyro_to_right_stick"
        private const val GYRO_TO_MOUSE_PREF_STRING = "gyro_to_mouse"

        // 麦克风设置
        private const val ENABLE_MIC_PREF_STRING = "checkbox_enable_mic"
        private const val MIC_BITRATE_PREF_STRING = "seekbar_mic_bitrate_kbps"
        private const val MIC_ICON_COLOR_PREF_STRING = "list_mic_icon_color"
        const val MIC_MENU_ACTION_MODE_PREF_STRING = "list_mic_menu_action_mode"
        const val MIC_INITIAL_STATE_PREF_STRING = "list_mic_initial_state"

        // 麦克风音量增益及其平衡设置
        const val MIC_VOLUME_PROCESSING_MODE_PREF_STRING = "list_mic_volume_processing_mode"
        internal const val MIC_VOLUME_PROCESSING_PREF_STRING = "checkbox_mic_volume_processing"
        internal const val MIC_GAIN_ENABLED_PREF_STRING = "checkbox_mic_gain"
        private const val MIC_GAIN_DB_PREF_STRING = "seekbar_mic_gain_db"
        internal const val MIC_BALANCE_ENABLED_PREF_STRING = "checkbox_mic_balance"
        private const val MIC_BALANCE_TARGET_PERCENT_PREF_STRING = "seekbar_mic_balance_target"
        private const val MIC_VOICE_ENHANCEMENT_PREF_STRING = "checkbox_mic_voice_enhancement"

        private const val ENABLE_ESC_MENU_PREF_STRING = "checkbox_enable_esc_menu"
        private const val ESC_MENU_KEY_PREF_STRING = "list_esc_menu_key"
        private const val ENABLE_START_KEY_MENU_PREF_STRING = "checkbox_enable_start_key_menu"

        // 悬浮球设置
        private const val ENABLE_FLOAT_BALL_PREF_STRING = "checkbox_enable_float_ball"
        private const val FLOAT_BALL_AUTO_HIDE_DELAY_PREF_STRING = "seekbar_float_ball_auto_hide_delay"

        // 悬浮球交互监听器设置
        private const val FLOAT_BALL_SINGLE_CLICK_ACTION_PREF_STRING = "list_float_ball_single_click_action"
        private const val FLOAT_BALL_DOUBLE_CLICK_ACTION_PREF_STRING = "list_float_ball_double_click_action"
        private const val FLOAT_BALL_TRIPLE_CLICK_ACTION_PREF_STRING = "list_float_ball_triple_click_action"
        private const val FLOAT_BALL_LONG_CLICK_ACTION_PREF_STRING = "list_float_ball_long_click_action"
        private const val FLOAT_BALL_SWIPE_UP_ACTION_PREF_STRING = "list_float_ball_swipe_up_action"
        private const val FLOAT_BALL_SWIPE_DOWN_ACTION_PREF_STRING = "list_float_ball_swipe_down_action"
        private const val FLOAT_BALL_SWIPE_LEFT_ACTION_PREF_STRING = "list_float_ball_swipe_left_action"
        private const val FLOAT_BALL_SWIPE_RIGHT_ACTION_PREF_STRING = "list_float_ball_swipe_right_action"

        // 控制流only模式设置
        private const val CONTROL_ONLY_PREF_STRING = "checkbox_control_only"

        // 输出缓冲区队列大小设置
        private const val OUTPUT_BUFFER_QUEUE_LIMIT_PREF_STRING = "seekbar_output_buffer_queue_limit"

        //wg
        private const val ONSCREEN_CONTROLLER_PREF_STRING = "checkbox_show_onscreen_controls"

        private const val REVERSE_RESOLUTION_PREF_STRING = "checkbox_reverse_resolution"
        private const val USE_EXTERNAL_DISPLAY_PREF_STRING = "use_external_display"
        private const val ROTABLE_SCREEN_PREF_STRING = "checkbox_rotable_screen"

        // 画面位置常量
        private const val SCREEN_POSITION_PREF_STRING = "list_screen_position"
        private const val SCREEN_OFFSET_X_PREF_STRING = "seekbar_screen_offset_x"
        private const val SCREEN_OFFSET_Y_PREF_STRING = "seekbar_screen_offset_y"

        // ---- Public pref key constants ----
        const val RESOLUTION_PREF_STRING = "list_resolution"
        const val TOUCHSCREEN_TRACKPAD_PREF_STRING = "checkbox_touchscreen_trackpad"
        const val TOUCH_KEYBOARD_AUTO_INVOKE_PREF_STRING = "checkbox_touch_keyboard_auto_invoke"
        const val REMOTE_IME_AUTO_SHOW_PREF_STRING = "checkbox_remote_ime_auto_show"
        const val SCREEN_DS5_TOUCHPAD_PREF_STRING = "checkbox_screen_ds5_touchpad"
        const val SCREEN_DS5_SINGLE_TAP_TO_CLICK_PREF_STRING = "checkbox_screen_ds5_single_tap_to_click"
        const val SCREEN_DS5_TOUCHPAD_ZONE_RECT_PREF_STRING = "string_screen_ds5_touchpad_zone_rect"
        const val ENABLE_NATIVE_MOUSE_POINTER_PREF_STRING = "checkbox_enable_native_mouse_pointer"
        const val NATIVE_MOUSE_MODE_PRESET_PREF_STRING = "list_native_mouse_mode_preset"
        const val ENABLE_ENHANCED_TOUCH_PREF_STRING = "checkbox_enable_enhanced_touch"

        // ---- Package-private pref key constants (promoted to public for Kotlin interop) ----
        const val FPS_PREF_STRING = "list_fps"
        const val BITRATE_PREF_STRING = "seekbar_bitrate_kbps"
        const val AUTO_ADJUST_BITRATE_PREF_STRING = "auto_adjust_bitrate"
        private const val MIN_BITRATE_KBPS = 500
        private const val MAX_BITRATE_KBPS = 800000
        val DISPLAY_PREFERENCE_KEYS = setOf(
            RESOLUTION_PREF_STRING,
            FPS_PREF_STRING,
            BITRATE_PREF_STRING,
            ADAPTIVE_BITRATE_PREF_STRING,
            ABR_MODE_PREF_STRING,
            SCREEN_COMBINATION_MODE_PREF_STRING
        )
        const val HOST_SCALE_PREF_STRING = "seekbar_resolutions_scale"
        const val LONG_PRESS_FLAT_REGION_PIXELS_PREF_STRING = "seekbar_flat_region_pixels"
        const val SYNC_TOUCH_EVENT_WITH_DISPLAY_PREF_STRING = "checkbox_sync_touch_event_with_display"
        const val ENABLE_KEYBOARD_TOGGLE_IN_NATIVE_TOUCH = "checkbox_enable_keyboard_toggle_in_native_touch"
        const val NATIVE_TOUCH_FINGERS_TO_TOGGLE_KEYBOARD_PREF_STRING = "seekbar_keyboard_toggle_fingers_native_touch"
        const val THREE_FINGER_PAN_ZOOM_PREF_STRING = "checkbox_three_finger_pan_zoom"
        const val AUDIO_CONFIG_PREF_STRING = "list_audio_config"
        /** Audio codec preference: "auto" | "opus" | "ac3" | "eac3" */
        const val AUDIO_CODEC_PREF_STRING = "list_audio_codec"
        const val DEFAULT_AUDIO_CODEC = "auto"
        /** "low" (8KB ~96ms) | "normal" (16KB ~160ms) | "high" (32KB ~320ms) */
        const val AUDIO_PASSTHROUGH_BUFFER_PREF_STRING = "list_audio_passthrough_buffer"
        const val DEFAULT_AUDIO_PASSTHROUGH_BUFFER = "normal"
        const val UNLOCK_FPS_STRING = "checkbox_unlock_fps"
        // Retired UI switch, retained only for migrating older installs and backups.
        const val SHOW_LOW_RESOLUTION_PRESETS_PREF_STRING = "checkbox_show_low_resolution_presets"
        const val CROWN_CONFIG_MANAGEMENT_STRING = "crown_config_management"

        // ---- Default values (package-private promoted to public) ----
        const val DEFAULT_RESOLUTION = "1920x1080"
        const val DEFAULT_FPS = "60"

        // ---- Default values (private) ----
        private const val DEFAULT_STRETCH = false
        private const val DEFAULT_SOPS = true
        private const val DEFAULT_DISABLE_TOASTS = false
        private const val DEFAULT_HOST_AUDIO = false
        private const val DEFAULT_DEADZONE = 7
        private const val DEFAULT_OPACITY = 90
        const val DEFAULT_LANGUAGE = "default"
        private const val DEFAULT_MULTI_CONTROLLER = true
        private const val DEFAULT_USB_DRIVER = true
        private const val DEFAULT_DUALSENSE_WIRELESS_BRIDGE = false
        private const val DEFAULT_DUALSENSE_DIRECT_BLUETOOTH = false

        private fun isPcmOutputSupported(channelMask: Int): Boolean {
            return try {
                AudioTrack.getMinBufferSize(48000, channelMask, AudioFormat.ENCODING_PCM_16BIT) > 0
            } catch (_: Throwable) {
                false
            }
        }

        private fun isAudioConfigurationSupported(audioConfiguration: MoonBridge.AudioConfiguration): Boolean {
            val androidChannelMask = when (audioConfiguration.channelCount) {
                2 -> AudioFormat.CHANNEL_OUT_STEREO
                6 -> AudioFormat.CHANNEL_OUT_5POINT1
                8 -> 0x000018fc // AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
                12 -> 0x0003d8fc // 7.1.4 surround
                else -> return false
            }
            return isPcmOutputSupported(androidChannelMask)
        }

        private fun coerceSupportedAudioConfiguration(audioConfiguration: MoonBridge.AudioConfiguration): MoonBridge.AudioConfiguration {
            // Many Android TV firmwares expose 7.1 / 7.1.4 in UI-friendly settings,
            // but their AudioTrack sink may only accept 7.1, 5.1, or stereo PCM.
            // If we keep an unsupported channel count, Opus output fails with
            // renderer error -2. Degrade one step at a time to preserve the best
            // channel layout the device can actually open.
            val candidates = when (audioConfiguration.channelCount) {
                12 -> arrayOf(
                    MoonBridge.AUDIO_CONFIGURATION_714_SURROUND,
                    MoonBridge.AUDIO_CONFIGURATION_71_SURROUND,
                    MoonBridge.AUDIO_CONFIGURATION_51_SURROUND,
                    MoonBridge.AUDIO_CONFIGURATION_STEREO
                )
                8 -> arrayOf(
                    MoonBridge.AUDIO_CONFIGURATION_71_SURROUND,
                    MoonBridge.AUDIO_CONFIGURATION_51_SURROUND,
                    MoonBridge.AUDIO_CONFIGURATION_STEREO
                )
                6 -> arrayOf(
                    MoonBridge.AUDIO_CONFIGURATION_51_SURROUND,
                    MoonBridge.AUDIO_CONFIGURATION_STEREO
                )
                else -> arrayOf(MoonBridge.AUDIO_CONFIGURATION_STEREO)
            }

            return candidates.firstOrNull { isAudioConfigurationSupported(it) }
                ?: MoonBridge.AUDIO_CONFIGURATION_STEREO
        }

        private const val ONSCREEN_CONTROLLER_DEFAULT = false
        private const val ONSCREEN_KEYBOARD_DEFAULT = false
        private const val ONLY_L3_R3_DEFAULT = false
        private const val SHOW_GUIDE_BUTTON_DEFAULT = true
        private const val HALF_HEIGHT_OSC_PORTRAIT_DEFAULT = true
        private const val DEFAULT_ENABLE_HDR = false
        private const val DEFAULT_ENABLE_HDR_HIGH_BRIGHTNESS = false
        private const val DEFAULT_HDR_BRIGHTNESS_OVERRIDE = false
        private const val DEFAULT_HDR_PEAK_BRIGHTNESS_NITS = 1000
        private const val DEFAULT_HDR_MODE = 1 // 默认 HDR10/PQ 模式 (0=SDR, 1=HDR10, 2=HLG, 3=HDR10+)
        private const val DEFAULT_ENABLE_PIP = false
        private const val DEFAULT_ENABLE_PERF_OVERLAY = false
        private const val DEFAULT_ENABLE_JITTER_MONITOR = false
        private const val DEFAULT_PERF_OVERLAY_LOCKED = false
        private const val DEFAULT_PERF_OVERLAY_BG_OPACITY = 40
        const val DEFAULT_GAME_MENU_OPACITY = 90
        const val MIN_GAME_MENU_OPACITY = 40
        const val MAX_GAME_MENU_OPACITY = 100
        private const val DEFAULT_PERF_OVERLAY_ORIENTATION = "horizontal"
        private const val DEFAULT_PERF_OVERLAY_POSITION = "top"
        private const val DEFAULT_PERF_OVERLAY_CLOCK_FORMAT = "system_minutes"
        private const val DEFAULT_BIND_ALL_USB = false
        private const val DEFAULT_ANALOG_STICK_FOR_SCROLLING = "right"
        private const val DEFAULT_MOUSE_NAV_BUTTONS = false
        private const val DEFAULT_UNLOCK_FPS = false
        private const val DEFAULT_DEVICE_RUMBLE_STRENGTH = 100
        private const val DEFAULT_AUDIO_VIBRATION = false
        private const val DEFAULT_CLIPBOARD_SYNC_TEXT = false
        private const val DEFAULT_CLIPBOARD_SYNC_IMAGE = false
        const val DEFAULT_AUDIO_VIBRATION_STRENGTH = 80
        const val DEFAULT_AUDIO_VIBRATION_MODE = "auto"
        const val DEFAULT_AUDIO_VIBRATION_SCENE = 0 // Game/Movie
        private const val DEFAULT_FLIP_FACE_BUTTONS = false
        private const val DEFAULT_AUDIO_CONFIG = "2" // Stereo
        private const val DEFAULT_LATENCY_TOAST = false
        private const val DEFAULT_ENABLE_STUN = false
        private const val DEFAULT_SCREEN_COMBINATION_MODE = "-1"
        const val DEFAULT_FRAME_PACING = "precise-sync"
        private const val DEFAULT_ABSOLUTE_MOUSE_MODE = false
        private val DEFAULT_MOUSE_AXIS_CORRECTION = MouseAxisCorrection.OFF
        private const val DEFAULT_ENABLE_AUDIO_FX = false
        private const val DEFAULT_ENABLE_SPATIALIZER = false
        private const val DEFAULT_REDUCE_REFRESH_RATE = false
        private const val DEFAULT_FULL_RANGE = false
        private const val DEFAULT_GAMEPAD_TOUCHPAD_AS_MOUSE = false
        private const val DEFAULT_GAMEPAD_MOTION_FALLBACK = false

        // 陀螺仪偏好默认值
        private const val DEFAULT_GYRO_SENSITIVITY_MULTIPLIER = 1.0f
        private const val DEFAULT_GYRO_INVERT_X_AXIS = false
        private const val DEFAULT_GYRO_INVERT_Y_AXIS = false
        private val DEFAULT_GYRO_ACTIVATION_KEY_CODE = KeyEvent.KEYCODE_BUTTON_L2

        // 麦克风设置默认值
        private const val DEFAULT_ENABLE_MIC = false
        private const val DEFAULT_MIC_BITRATE = 96 // 默认128 kbps
        private const val DEFAULT_MIC_ICON_COLOR = "solid_white" // 默认白
        const val MIC_MENU_ACTION_SHOW_BUTTON = "show_button"
        const val MIC_MENU_ACTION_TOGGLE_MIC = "toggle_microphone"
        private const val DEFAULT_MIC_MENU_ACTION_MODE = MIC_MENU_ACTION_SHOW_BUTTON
        private val DEFAULT_MIC_INITIAL_STATE = MicrophoneInitialState.OFF.preferenceValue

        // 麦克风音量增益及其平衡默认值
        private const val DEFAULT_MIC_GAIN_DB = 0
        private const val DEFAULT_MIC_BALANCE_TARGET_PERCENT = 50
        private const val DEFAULT_MIC_VOICE_ENHANCEMENT = true
        private const val DEFAULT_ENABLE_ESC_MENU = true // 默认启用ESC菜单
        private val DEFAULT_ESC_MENU_KEY = KeyEvent.KEYCODE_ESCAPE
        private const val DEFAULT_ENABLE_START_KEY_MENU = true // 默认启用长按start键菜单

        // 悬浮球设置默认值
        private const val DEFAULT_ENABLE_FLOAT_BALL = true // 默认启用悬浮球
        private const val DEFAULT_FLOAT_BALL_AUTO_HIDE_DELAY = 2000 // 默认2000ms

        // 悬浮球交互监听器默认值
        private const val DEFAULT_FLOAT_BALL_SINGLE_CLICK_ACTION = "open_keyboard" // 单击打开键盘
        private const val DEFAULT_FLOAT_BALL_DOUBLE_CLICK_ACTION = "open_menu" // 双击打开菜单
        private const val DEFAULT_FLOAT_BALL_TRIPLE_CLICK_ACTION = "none" // 三击默认无操作
        private const val DEFAULT_FLOAT_BALL_LONG_CLICK_ACTION = "none" // 长按默认无操作
        private const val DEFAULT_FLOAT_BALL_SWIPE_UP_ACTION = "none" // 向上滑动无操作
        private const val DEFAULT_FLOAT_BALL_SWIPE_DOWN_ACTION = "none" // 向下滑动无操作
        private const val DEFAULT_FLOAT_BALL_SWIPE_LEFT_ACTION = "none" // 向左滑动无操作
        private const val DEFAULT_FLOAT_BALL_SWIPE_RIGHT_ACTION = "none" // 向右滑动无操作

        // 控制流only模式默认值
        private const val DEFAULT_CONTROL_ONLY = false

        // 输出缓冲区队列大小默认值
        private const val DEFAULT_OUTPUT_BUFFER_QUEUE_LIMIT = 0 // Automatic; stored 1..5 are fixed limits.

        private const val DEFAULT_ENABLE_DOUBLE_CLICK_DRAG = false
        private const val DEFAULT_DOUBLE_TAP_TIME_THRESHOLD = 125 // 默认125ms
        private const val DEFAULT_ENABLE_LOCAL_CURSOR_RENDERING = false
        private const val DEFAULT_OPTIMIZE_HARDWARE_TOUCHPAD = false
        private const val DEFAULT_HARDWARE_TOUCHPAD_AXIS_CORRECTION = false
        const val DEFAULT_HARDWARE_TOUCHPAD_POINTER_SPEED = 100
        const val MIN_HARDWARE_TOUCHPAD_POINTER_SPEED = 50
        const val MAX_HARDWARE_TOUCHPAD_POINTER_SPEED = 300

        private const val DEFAULT_REVERSE_RESOLUTION = false
        private const val DEFAULT_ROTABLE_SCREEN = false

        // 默认值
        private const val DEFAULT_SCREEN_POSITION = "center" // 居中
        private const val DEFAULT_SCREEN_OFFSET_X = 0
        private const val DEFAULT_SCREEN_OFFSET_Y = 0

        // ---- Public static final constants ----
        const val FRAME_PACING_MIN_LATENCY = 0
        const val FRAME_PACING_BALANCED = 1
        const val FRAME_PACING_CAP_FPS = 2
        const val FRAME_PACING_MAX_SMOOTHNESS = 3
        const val FRAME_PACING_EXPERIMENTAL_LOW_LATENCY = 4
        const val FRAME_PACING_PRECISE_SYNC = 5

        const val RES_360P = "640x360"
        const val RES_480P = "854x480"
        const val RES_720P = "1280x720"
        const val RES_1080P = "1920x1080"
        const val RES_1440P = "2560x1440"
        const val RES_4K = "3840x2160"
        const val RES_NATIVE = "Native"

        private const val VIDEO_FORMAT_AUTO = "auto"
        private const val VIDEO_FORMAT_PYROWAVE = "pyrowave"
        private const val VIDEO_FORMAT_AV1 = "forceav1"
        private const val VIDEO_FORMAT_HEVC = "forceh265"
        private const val VIDEO_FORMAT_H264 = "neverh265"

        val RESOLUTIONS = arrayOf(
            "640x360", "854x480", "1280x720", "1920x1080", "2560x1440", "3840x2160", "Native"
        )

        // ---- Public static methods ----

        /**
         * Legacy dimension-only fallback for callers that do not have the selected preference.
         * Streaming code should use [usesNativeDisplayMode] instead.
         */
        fun isNativeResolution(width: Int, height: Int): Boolean {
            val resolutionSet = RESOLUTIONS.toHashSet()
            return !resolutionSet.contains("${width}x${height}")
        }

        // If we have a screen that has semi-square dimensions, we may want to change our behavior
        // to allow any orientation and vertical+horizontal resolutions.
        fun isSquarishScreen(width: Int, height: Int): Boolean {
            val longDim = max(width, height).toFloat()
            val shortDim = min(width, height).toFloat()

            // We just put the arbitrary cutoff for a square-ish screen at 1.3
            return longDim / shortDim < 1.3f
        }

        @Suppress("DEPRECATION")
        fun isSquarishScreen(display: Display): Boolean {
            val width: Int
            val height: Int

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                width = display.mode.physicalWidth
                height = display.mode.physicalHeight
            } else {
                width = display.width
                height = display.height
            }

            return isSquarishScreen(width, height)
        }

        private const val DISPLAY_SELECTION_MIGRATION_KEY = "display_selection_migration_version"
        private const val DISPLAY_SELECTION_MIGRATION_VERSION = 2

        /** 旧备份可能重新带回历史表示；只在发现旧值或迁移版本落后时写入。 */
        internal fun migrateDisplaySelections(prefs: SharedPreferences) {
            val migrationVersion = prefs.getInt(DISPLAY_SELECTION_MIGRATION_KEY, 0)
            val resolution = prefs.getString(RESOLUTION_PREF_STRING, null)
            val canonicalResolution = when {
                resolution == null -> null
                resolution.equals("360p", true) -> RES_360P
                resolution.equals("480p", true) -> RES_480P
                resolution.equals("720p", true) -> RES_720P
                resolution.equals("1080p", true) -> RES_1080P
                resolution.equals("1440p", true) -> RES_1440P
                resolution.equals("4K", true) -> RES_4K
                else -> null
            }
            val frameRate = prefs.all[FPS_PREF_STRING]
            if (migrationVersion >= DISPLAY_SELECTION_MIGRATION_VERSION &&
                canonicalResolution == null && frameRate !is Int) return

            val editor = prefs.edit()
            canonicalResolution?.let { editor.putString(RESOLUTION_PREF_STRING, it) }
            if (frameRate is Int) editor.putString(FPS_PREF_STRING, frameRate.toString())
            if (migrationVersion < DISPLAY_SELECTION_MIGRATION_VERSION) {
                editor.putInt(DISPLAY_SELECTION_MIGRATION_KEY, DISPLAY_SELECTION_MIGRATION_VERSION)
            }
            editor.apply()
        }

        private fun getWidthFromResolutionString(resString: String): Int {
            return try {
                resString.split("x")[0].toInt()
            } catch (e: Exception) {
                // 如果解析失败，返回默认宽度
                DEFAULT_RESOLUTION.split("x")[0].toInt()
            }
        }

        private fun getHeightFromResolutionString(resString: String): Int {
            return try {
                resString.split("x")[1].toInt()
            } catch (e: Exception) {
                // 如果解析失败，返回默认高度
                DEFAULT_RESOLUTION.split("x")[1].toInt()
            }
        }

        fun getDefaultBitrate(resString: String, fpsString: String): Int {
            val width = getWidthFromResolutionString(resString)
            val height = getHeightFromResolutionString(resString)
            val fps = fpsString.toInt()

            // This logic is shamelessly stolen from Moonlight Qt:
            // https://github.com/moonlight-stream/moonlight-qt/blob/master/app/settings/streamingpreferences.cpp

            // Don't scale bitrate linearly beyond 60 FPS. It's definitely not a linear
            // bitrate increase for frame rate once we get to values that high.
            val frameRateFactor = (if (fps <= 60) fps.toDouble() else sqrt(fps / 60.0) * 60.0) / 30.0

            // TODO: Collect some empirical data to see if these defaults make sense.
            // We're just using the values that the Shield used, as we have for years.
            val pixelVals = intArrayOf(
                640 * 360,
                854 * 480,
                1280 * 720,
                1920 * 1080,
                2560 * 1440,
                3840 * 2160,
                -1,
            )
            val factorVals = intArrayOf(
                1,
                2,
                5,
                10,
                20,
                40,
                -1
            )

            // Calculate the resolution factor by linear interpolation of the resolution table
            val resolutionFactor: Float
            val pixels = width * height
            var i = 0
            while (true) {
                if (pixels == pixelVals[i]) {
                    // We can bail immediately for exact matches
                    resolutionFactor = factorVals[i].toFloat()
                    break
                } else if (pixels < pixelVals[i]) {
                    if (i == 0) {
                        // Never go below the lowest resolution entry
                        resolutionFactor = factorVals[i].toFloat()
                    } else {
                        // Interpolate between the entry greater than the chosen resolution (i) and the entry less than the chosen resolution (i-1)
                        resolutionFactor = (pixels - pixelVals[i - 1]).toFloat() / (pixelVals[i] - pixelVals[i - 1]) * (factorVals[i] - factorVals[i - 1]) + factorVals[i - 1]
                    }
                    break
                } else if (pixelVals[i] == -1) {
                    // Never go above the highest resolution entry
                    resolutionFactor = factorVals[i - 1].toFloat()
                    break
                }
                i++
            }

            return (resolutionFactor * frameRateFactor).roundToInt() * 1000
        }

        fun getDefaultSmallMode(context: Context): Boolean {
            val manager = context.packageManager
            if (manager != null) {
                // TVs shouldn't use small mode by default
                if (manager.hasSystemFeature(PackageManager.FEATURE_TELEVISION)) {
                    return false
                }

                // API 21 uses LEANBACK instead of TELEVISION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                    if (manager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
                        return false
                    }
                }
            }

            // Use small mode on anything smaller than a 7" tablet
            return context.resources.configuration.smallestScreenWidthDp < 500
        }

        fun getDefaultBitrate(context: Context): Int {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            return getDefaultBitrate(
                prefs.getString(RESOLUTION_PREF_STRING, DEFAULT_RESOLUTION) ?: DEFAULT_RESOLUTION,
                prefs.getString(FPS_PREF_STRING, DEFAULT_FPS) ?: DEFAULT_FPS
            )
        }

        fun getDefaultMeteredBitrate(normalBitrate: Int): Int {
            return (normalBitrate / 2).coerceIn(MIN_BITRATE_KBPS, MAX_BITRATE_KBPS)
        }

        internal fun getVideoFormatValue(prefs: SharedPreferences?): FormatOption {
            return when (prefs?.getString(VIDEO_FORMAT_PREF_STRING, VIDEO_FORMAT_AUTO)) {
                VIDEO_FORMAT_PYROWAVE -> FormatOption.FORCE_PYROWAVE
                VIDEO_FORMAT_AV1 -> FormatOption.FORCE_AV1
                VIDEO_FORMAT_HEVC -> FormatOption.FORCE_HEVC
                VIDEO_FORMAT_H264 -> FormatOption.FORCE_H264
                else -> FormatOption.AUTO
            }
        }

        private fun getVideoFormatPreferenceString(format: FormatOption): String {
            return when (format) {
                FormatOption.AUTO -> VIDEO_FORMAT_AUTO
                FormatOption.FORCE_PYROWAVE -> VIDEO_FORMAT_PYROWAVE
                FormatOption.FORCE_AV1 -> VIDEO_FORMAT_AV1
                FormatOption.FORCE_HEVC -> VIDEO_FORMAT_HEVC
                FormatOption.FORCE_H264 -> VIDEO_FORMAT_H264
            }
        }

        private fun getFramePacingValue(context: Context): Int {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)

            // Migrate legacy never drop frames option to the new location
            if (prefs.contains(LEGACY_DISABLE_FRAME_DROP_PREF_STRING)) {
                val legacyNeverDropFrames = prefs.getBoolean(LEGACY_DISABLE_FRAME_DROP_PREF_STRING, false)
                prefs.edit()
                    .remove(LEGACY_DISABLE_FRAME_DROP_PREF_STRING)
                    .putString(FRAME_PACING_PREF_STRING, if (legacyNeverDropFrames) "balanced" else "latency")
                    .apply()
            }

            return when (prefs.getString(FRAME_PACING_PREF_STRING, DEFAULT_FRAME_PACING)) {
                "latency" -> FRAME_PACING_MIN_LATENCY
                "balanced" -> FRAME_PACING_BALANCED
                "cap-fps" -> FRAME_PACING_CAP_FPS
                "smoothness" -> FRAME_PACING_MAX_SMOOTHNESS
                "experimental-low-latency" -> FRAME_PACING_EXPERIMENTAL_LOW_LATENCY
                "precise-sync" -> FRAME_PACING_PRECISE_SYNC
                else -> FRAME_PACING_MIN_LATENCY // Should never get here
            }
        }

        private fun getFramePacingPreferenceString(framePacing: Int): String {
            return when (framePacing) {
                FRAME_PACING_BALANCED -> "balanced"
                FRAME_PACING_CAP_FPS -> "cap-fps"
                FRAME_PACING_MAX_SMOOTHNESS -> "smoothness"
                FRAME_PACING_EXPERIMENTAL_LOW_LATENCY -> "experimental-low-latency"
                FRAME_PACING_PRECISE_SYNC -> "precise-sync"
                else -> "latency"
            }
        }

        private fun getPerfOverlayOrientationPreferenceString(orientation: PerfOverlayOrientation): String {
            return when (orientation) {
                PerfOverlayOrientation.VERTICAL -> "vertical"
                else -> "horizontal"
            }
        }

        private fun getPerfOverlayPositionPreferenceString(position: PerfOverlayPosition): String {
            return when (position) {
                PerfOverlayPosition.BOTTOM -> "bottom"
                PerfOverlayPosition.TOP_LEFT -> "top_left"
                PerfOverlayPosition.TOP_RIGHT -> "top_right"
                PerfOverlayPosition.BOTTOM_LEFT -> "bottom_left"
                PerfOverlayPosition.BOTTOM_RIGHT -> "bottom_right"
                else -> "top"
            }
        }

        private fun getAnalogStickForScrollingValue(context: Context): AnalogStickForScrolling {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)

            return when (prefs.getString(ANALOG_SCROLLING_PREF_STRING, DEFAULT_ANALOG_STICK_FOR_SCROLLING)) {
                "right" -> AnalogStickForScrolling.RIGHT
                "left" -> AnalogStickForScrolling.LEFT
                else -> AnalogStickForScrolling.NONE
            }
        }

        /** Shared device defaults for opening the settings screen and restoring its preferences. */
        internal fun initializeDeviceDefaults(context: Context) {
            // Run before XML inflation can persist generic defaults over device-specific ones.
            readPreferences(context)
            val preferences = PreferenceManager.getDefaultSharedPreferences(context)
            LegacySettingsModeStore(preferences).ensureTouchDefaults(
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
            )
            MicrophoneButtonPreferences(context).migrateLegacyVisibilityIfNeeded()
            if (!preferences.contains(AUTO_ADJUST_BITRATE_PREF_STRING)) {
                val recommended = getDefaultBitrate(context)
                preferences.edit().putBoolean(
                    AUTO_ADJUST_BITRATE_PREF_STRING,
                    preferences.getInt(BITRATE_PREF_STRING, recommended) == recommended
                ).apply()
            }
        }

        /** Settings owned by this reader that have no persistent row in preferences.xml. */
        internal val nonXmlResetPreferenceKeys = setOf(
            XIAOMI_STYLUS_SLIDE_UP_VK_PREF_STRING,
            XIAOMI_STYLUS_SLIDE_DOWN_VK_PREF_STRING,
            ABSOLUTE_MOUSE_LOCK_PREF_STRING,
            GAMEPAD_MOTION_SENSORS_ANDROID12_MIGRATION_PREF_STRING,
            GAMEPAD_MOTION_SENSORS_ANDROID12_CONFIRMED_PREF_STRING,
            SCREEN_DS5_TOUCHPAD_ZONE_RECT_PREF_STRING,
            LEGACY_RES_FPS_PREF_STRING,
            LEGACY_ENABLE_51_SURROUND_PREF_STRING,
            BITRATE_PREF_OLD_STRING,
            LEGACY_DISABLE_FRAME_DROP_PREF_STRING,
            LEGACY_VIBRATE_FALLBACK_PREF_STRING,
            ENABLE_LOCAL_CURSOR_RENDERING_PREF_STRING,
            ENABLE_JITTER_MONITOR_STRING,
            PERF_OVERLAY_LOCKED_STRING,
            GAME_MENU_OPACITY_PREF_STRING,
            ANALOG_SCROLLING_PREF_STRING,
            CONTROLLER_MOUSE_SPEED_PREF_STRING,
            CONTROLLER_MOUSE_DPAD_PREF_STRING,
            SHOW_BITRATE_CARD_PREF_STRING,
            SHOW_DISPLAY_SETTINGS_CARD_PREF_STRING,
            SHOW_AUDIO_HAPTICS_CARD_PREF_STRING,
            SHOW_GYRO_CARD_PREF_STRING,
            SHOW_QuickKeyCard,
            SHOW_WAVEFORM_HAPTICS_CARD_PREF_STRING,
            GYRO_SENSITIVITY_MULTIPLIER_PREF_STRING,
            GYRO_INVERT_X_AXIS_PREF_STRING,
            GYRO_INVERT_Y_AXIS_PREF_STRING,
            GYRO_ACTIVATION_KEY_CODE_PREF_STRING,
            GYRO_TO_RIGHT_STICK_PREF_STRING,
            GYRO_TO_MOUSE_PREF_STRING,
            FLOAT_BALL_SWIPE_UP_ACTION_PREF_STRING,
            FLOAT_BALL_SWIPE_DOWN_ACTION_PREF_STRING,
            FLOAT_BALL_SWIPE_LEFT_ACTION_PREF_STRING,
            FLOAT_BALL_SWIPE_RIGHT_ACTION_PREF_STRING,
            AUTO_ADJUST_BITRATE_PREF_STRING,
            ENABLE_METERED_BITRATE_PREF_STRING,
            METERED_BITRATE_PREF_STRING,
            UNLOCK_FPS_STRING,
            SHOW_LOW_RESOLUTION_PRESETS_PREF_STRING,
            THREE_FINGER_PAN_ZOOM_PREF_STRING
        )

        fun resetStreamingSettings(context: Context) {
            // We consider resolution, FPS, bitrate, HDR, and video format as "streaming settings" here
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            prefs.edit()
                .remove(BITRATE_PREF_STRING)
                .remove(BITRATE_PREF_OLD_STRING)
                .remove(ENABLE_METERED_BITRATE_PREF_STRING)
                .remove(METERED_BITRATE_PREF_STRING)
                .remove(HOST_SCALE_PREF_STRING)
                .remove(LEGACY_RES_FPS_PREF_STRING)
                .remove(RESOLUTION_PREF_STRING)
                .remove(FPS_PREF_STRING)
                .remove(VIDEO_FORMAT_PREF_STRING)
                .remove(DECODER_INPUT_BUFFER_MODE_PREF_STRING)
                .remove(ENABLE_10BIT_PREF_STRING)
                .remove(ENABLE_HDR_PREF_STRING)
                .remove(ENABLE_HDR_HIGH_BRIGHTNESS_PREF_STRING)
                .remove(HDR_BRIGHTNESS_OVERRIDE_PREF_STRING)
                .remove(HDR_PEAK_BRIGHTNESS_NITS_PREF_STRING)
                .remove(UNLOCK_FPS_STRING)
                .remove(FULL_RANGE_PREF_STRING)
                .apply()
        }

        fun completeLanguagePreferenceMigration(context: Context) {
            // Put our language option back to default which tells us that we've already migrated it
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            prefs.edit().putString(LANGUAGE_PREF_STRING, DEFAULT_LANGUAGE).apply()
        }

        fun isShieldAtvFirmwareWithBrokenHdr(): Boolean {
            // This particular Shield TV firmware crashes when using HDR
            // https://www.nvidia.com/en-us/geforce/forums/notifications/comment/155192/
            return Build.MANUFACTURER.equals("NVIDIA", ignoreCase = true) &&
                    Build.FINGERPRINT.contains("PPR1.180610.011/4079208_2235.1395")
        }

        @Suppress("DEPRECATION")
        @JvmStatic
        fun readPreferences(context: Context): PreferenceConfiguration {
            return readPreferences(context, null)
        }

        @JvmStatic
        fun isExternalDisplayEnabled(context: Context): Boolean {
            return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(USE_EXTERNAL_DISPLAY_PREF_STRING, false)
        }

        /**
         * Reads preferences using [nativeDisplay] when Native resolution is selected.
         *
         * The one-argument overload remains the default for settings and background callers.
         * Streaming code should pass the display selected for the current session.
         */
        @Suppress("DEPRECATION")
        @JvmStatic
        fun readPreferences(context: Context, nativeDisplay: Display?): PreferenceConfiguration {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val config = PreferenceConfiguration(supportsDesktopMouseMode(context))

            // Migrate legacy preferences to the new locations
            if (prefs.contains(LEGACY_ENABLE_51_SURROUND_PREF_STRING)) {
                if (prefs.getBoolean(LEGACY_ENABLE_51_SURROUND_PREF_STRING, false)) {
                    prefs.edit()
                        .remove(LEGACY_ENABLE_51_SURROUND_PREF_STRING)
                        .putString(AUDIO_CONFIG_PREF_STRING, "51")
                        .apply()
                }
            }

            // The old Boolean meant "fall back to the phone when needed". Smart mode is the
            // closest safe upgrade for enabled users because it never silences a capable gamepad.
            if (!prefs.contains(GAME_RUMBLE_MODE_PREF_STRING)) {
                val migratedMode = GameRumbleMode.fromLegacyFallback(
                    prefs.getBoolean(LEGACY_VIBRATE_FALLBACK_PREF_STRING, false)
                )
                prefs.edit()
                    .remove(LEGACY_VIBRATE_FALLBACK_PREF_STRING)
                    .putString(GAME_RUMBLE_MODE_PREF_STRING, migratedMode.preferenceValue)
                    .apply()
            } else if (prefs.contains(LEGACY_VIBRATE_FALLBACK_PREF_STRING)) {
                prefs.edit().remove(LEGACY_VIBRATE_FALLBACK_PREF_STRING).apply()
            }

            migrateDisplaySelections(prefs)
            val resStr = prefs.getString(RESOLUTION_PREF_STRING, DEFAULT_RESOLUTION) ?: DEFAULT_RESOLUTION
            config.isNativeResolution = resStr == RES_NATIVE
            config.isCustomResolution =
                resStr != RES_NATIVE && !RESOLUTIONS.contains(resStr)

            if (resStr == RES_NATIVE) {
                // Match the menu's landscape Native base; reverseResolution is applied below.
                val size = DisplayChoiceLists.nativeSize(context, nativeDisplay)
                config.width = size?.first ?: getWidthFromResolutionString(DEFAULT_RESOLUTION)
                config.height = size?.second ?: getHeightFromResolutionString(DEFAULT_RESOLUTION)
            } else {
                // 原有解析逻辑
                config.width = getWidthFromResolutionString(resStr)
                config.height = getHeightFromResolutionString(resStr)
            }

            // 处理新旧数据类型兼容
            val fpsValue = prefs.all[FPS_PREF_STRING]
            when (fpsValue) {
                is String -> config.fps = fpsValue.toInt()
                is Int -> {
                    // 迁移旧整型值为字符串
                    config.fps = fpsValue
                    prefs.edit().putString(FPS_PREF_STRING, config.fps.toString()).apply()
                }
                else -> {
                    // 默认值处理
                    config.fps = (prefs.getString(FPS_PREF_STRING, DEFAULT_FPS) ?: DEFAULT_FPS).toInt()
                }
            }

            if (!prefs.contains(SMALL_ICONS_PREF_STRING)) {
                // We need to write small icon mode's default to disk for the settings page to display
                // the current state of the option properly
                prefs.edit().putBoolean(SMALL_ICONS_PREF_STRING, getDefaultSmallMode(context)).apply()
            }

            if (InputDeviceSensorPolicy.isSupported(Build.VERSION.SDK_INT) &&
                !InputDeviceSensorPolicy.isStable(Build.VERSION.SDK_INT)
            ) {
                val migrationComplete = prefs.getBoolean(
                    GAMEPAD_MOTION_SENSORS_ANDROID12_MIGRATION_PREF_STRING,
                    false
                )
                val confirmedInApp = prefs.getBoolean(
                    GAMEPAD_MOTION_SENSORS_ANDROID12_CONFIRMED_PREF_STRING,
                    false
                )
                if (!migrationComplete ||
                    (prefs.getBoolean(GAMEPAD_MOTION_SENSORS_PREF_STRING, false) && !confirmedInApp)
                ) {
                    // Android 12/12L has a framework hotplug crash in InputDeviceSensorManager.
                    // Keep the opt-in visible, but default it off until the user confirms it in-app.
                    // The confirmation marker is device-local, so a restored portable preference
                    // cannot enable the risky path by itself.
                    // https://cs.android.com/android/_/android/platform/frameworks/base/+/8970010a5e9f3dc5c069f56b4147552accfcbbeb
                    prefs.edit()
                        .putBoolean(GAMEPAD_MOTION_SENSORS_PREF_STRING, false)
                        .putBoolean(GAMEPAD_MOTION_SENSORS_ANDROID12_MIGRATION_PREF_STRING, true)
                        .apply()
                }
            }

            // This must happen after the preferences migration to ensure the preferences are populated
            config.bitrate = prefs.getInt(BITRATE_PREF_STRING, prefs.getInt(BITRATE_PREF_OLD_STRING, 0) * 1000)
            if (config.bitrate == 0) {
                config.bitrate = getDefaultBitrate(context)
            }
            config.enableMeteredBitrate = prefs.getBoolean(ENABLE_METERED_BITRATE_PREF_STRING, false)
            config.meteredBitrate = prefs.getInt(
                METERED_BITRATE_PREF_STRING,
                getDefaultMeteredBitrate(config.bitrate)
            ).coerceIn(MIN_BITRATE_KBPS, MAX_BITRATE_KBPS)

            config.fecPercentage = when (prefs.getString("list_fec_mode", "host")) {
                "automatic" -> -1
                "fixed" -> prefs.getInt("seekbar_fec_percentage", 20).coerceIn(0, 100)
                else -> -2
            }
            config.enableAdaptiveBitrate = prefs.getBoolean(ADAPTIVE_BITRATE_PREF_STRING, false)
            config.abrMode = prefs.getString(ABR_MODE_PREF_STRING, "balanced") ?: "balanced"

            config.resolutionScale = prefs.getInt(HOST_SCALE_PREF_STRING, 100)
            config.longPressflatRegionPixels = prefs.getInt(LONG_PRESS_FLAT_REGION_PIXELS_PREF_STRING, 0) // define a flat region to suppress coordinates jitter.
            config.syncTouchEventWithDisplay = prefs.getBoolean(SYNC_TOUCH_EVENT_WITH_DISPLAY_PREF_STRING, false) // set true to disable "requestUnbufferedDispatch"
            if (prefs.getBoolean(ENABLE_KEYBOARD_TOGGLE_IN_NATIVE_TOUCH, true)) {
                config.nativeTouchFingersToToggleKeyboard = prefs.getInt(NATIVE_TOUCH_FINGERS_TO_TOGGLE_KEYBOARD_PREF_STRING, 3) // least fingers of tap to toggle local keyboard
            } else {
                config.nativeTouchFingersToToggleKeyboard = -1 // completely disable keyboard toggle in multi-point touch
            }

            // 三指平移/缩放（游戏菜单"三指平移/缩放"开关，持久化）
            config.enableThreeFingerPanZoom = prefs.getBoolean(THREE_FINGER_PAN_ZOOM_PREF_STRING, false)

            // Enhance touch settings
            config.enhancedTouchOnWhichSide = prefs.getBoolean(ENHANCED_TOUCH_ON_RIGHT_PREF_STRING, true) // by default, enhanced touch zone is on the right side.
            config.enhanceTouchZoneDivider = prefs.getInt(ENHANCED_TOUCH_ZONE_DIVIDER_PREF_STRING, 50) // decides where to divide native touch zone & enhance touch zone
            config.pointerVelocityFactor = prefs.getInt(POINTER_VELOCITY_FACTOR_PREF_STRING, 100).toFloat() // set pointer velocity faster or slower

            val enableAudioPassthrough = prefs.getBoolean(ENABLE_AUDIO_PASSTHROUGH_PREF_STRING, DEFAULT_ENABLE_AUDIO_PASSTHROUGH)
            config.enableAudioPassthrough = enableAudioPassthrough
            config.useAc3Iec61937 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                prefs.getBoolean(AC3_IEC61937_PREF_STRING, false)

            val audioConfig = prefs.getString(AUDIO_CONFIG_PREF_STRING, DEFAULT_AUDIO_CONFIG) ?: DEFAULT_AUDIO_CONFIG
            config.audioConfiguration = when (audioConfig) {
                "714" -> MoonBridge.AUDIO_CONFIGURATION_714_SURROUND
                "71" -> MoonBridge.AUDIO_CONFIGURATION_71_SURROUND
                "51" -> MoonBridge.AUDIO_CONFIGURATION_51_SURROUND
                else -> MoonBridge.AUDIO_CONFIGURATION_STEREO
            }
            config.audioConfiguration = coerceSupportedAudioConfiguration(config.audioConfiguration)

            // Audio codec preference.
            //
            // Auto policy:
            //   * 2ch  -> PCM_S16: lowest latency and universally supported by Android's mixer.
            //             Several Android TV firmwares (notably Sony BRAVIA) accept AC3/E-AC3
            //             AudioTrack creation for stereo but silently render no sound.
            //   * 5.1  -> AC3: widest AVR / TV passthrough compatibility.
            //   * 7.1+ -> clamp to 5.1 first: AC3/E-AC3 passthrough is capped at 5.1 in
            //             our pipeline and the PCM renderer currently supports up to 5.1.
            val audioCodec = prefs.getString(AUDIO_CODEC_PREF_STRING, DEFAULT_AUDIO_CODEC) ?: DEFAULT_AUDIO_CODEC
            val requestedCodec = when (audioCodec) {
                "ac3" -> MoonBridge.AUDIO_CODEC_AC3
                "eac3" -> MoonBridge.AUDIO_CODEC_EAC3
                "pcm" -> MoonBridge.AUDIO_CODEC_PCM_S16
                "opus" -> MoonBridge.AUDIO_CODEC_OPUS
                else -> if (config.audioConfiguration.channelCount == 2) MoonBridge.AUDIO_CODEC_PCM_S16
                        else MoonBridge.AUDIO_CODEC_AC3
            }
            // Raw Dolby needs AudioTrack.Builder and blocking byte[] writes (API 23).
            // Resolve before the passthrough channel cap and native negotiation, without changing prefs.
            config.audioCodec = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M &&
                (requestedCodec == MoonBridge.AUDIO_CODEC_AC3 || requestedCodec == MoonBridge.AUDIO_CODEC_EAC3)) {
                MoonBridge.AUDIO_CODEC_OPUS
            } else {
                requestedCodec
            }
            if (enableAudioPassthrough && config.audioCodec != MoonBridge.AUDIO_CODEC_OPUS && config.audioConfiguration.channelCount > 6) {
                config.audioConfiguration = MoonBridge.AUDIO_CONFIGURATION_51_SURROUND
            }
            val audioPassthroughBuffer = prefs.getString(AUDIO_PASSTHROUGH_BUFFER_PREF_STRING, DEFAULT_AUDIO_PASSTHROUGH_BUFFER) ?: DEFAULT_AUDIO_PASSTHROUGH_BUFFER
            config.audioPassthroughBufferBytes = when (audioPassthroughBuffer) {
                "low" -> 8 * 1024
                "high" -> 32 * 1024
                else -> 16 * 1024
            }

            config.videoFormat = getVideoFormatValue(prefs)
            config.decoderInputBufferMode = DecoderInputBufferMode.fromPreferenceValue(
                prefs.getString(DECODER_INPUT_BUFFER_MODE_PREF_STRING, DecoderInputBufferMode.AUTO.preferenceValue)
            )
            config.framePacing = getFramePacingValue(context)

            config.analogStickForScrolling = getAnalogStickForScrollingValue(context)
            config.controllerMouseSpeedPercent = prefs.getInt(CONTROLLER_MOUSE_SPEED_PREF_STRING, 100).coerceIn(50, 200)
            config.controllerMouseDpadArrows = prefs.getString(CONTROLLER_MOUSE_DPAD_PREF_STRING, "scroll") == "arrows"

            config.deadzonePercentage = prefs.getInt(DEADZONE_PREF_STRING, DEFAULT_DEADZONE)

            config.oscOpacity = prefs.getInt(OSC_OPACITY_PREF_STRING, DEFAULT_OPACITY)

            config.language = prefs.getString(LANGUAGE_PREF_STRING, DEFAULT_LANGUAGE) ?: DEFAULT_LANGUAGE

            // Checkbox preferences
            config.disableWarnings = prefs.getBoolean(DISABLE_TOASTS_PREF_STRING, DEFAULT_DISABLE_TOASTS)
            config.enableDoubleClickDrag = prefs.getBoolean(ENABLE_DOUBLE_CLICK_DRAG_PREF_STRING, DEFAULT_ENABLE_DOUBLE_CLICK_DRAG)
            config.doubleTapTimeThreshold = prefs.getInt(DOUBLE_TAP_TIME_THRESHOLD_PREF_STRING, DEFAULT_DOUBLE_TAP_TIME_THRESHOLD)
            config.enableLocalCursorRendering = prefs.getBoolean(ENABLE_LOCAL_CURSOR_RENDERING_PREF_STRING, DEFAULT_ENABLE_LOCAL_CURSOR_RENDERING)
            config.optimizeHardwareTouchpad = prefs.getBoolean(OPTIMIZE_HARDWARE_TOUCHPAD_PREF_STRING, DEFAULT_OPTIMIZE_HARDWARE_TOUCHPAD)
            config.hardwareTouchpadAxisCorrection = prefs.getBoolean(
                HARDWARE_TOUCHPAD_AXIS_CORRECTION_PREF_STRING,
                DEFAULT_HARDWARE_TOUCHPAD_AXIS_CORRECTION
            )
            config.hardwareTouchpadPointerSpeedPercent = prefs.getInt(
                HARDWARE_TOUCHPAD_POINTER_SPEED_PREF_STRING,
                DEFAULT_HARDWARE_TOUCHPAD_POINTER_SPEED
            ).coerceIn(MIN_HARDWARE_TOUCHPAD_POINTER_SPEED, MAX_HARDWARE_TOUCHPAD_POINTER_SPEED)
            config.enableCustomKeyMap = prefs.getBoolean("checkbox_special_key_map", false)
            config.enableXiaomiStylusGestureMap = prefs.getBoolean(
                XIAOMI_STYLUS_GESTURE_MAP_PREF_STRING,
                DEFAULT_XIAOMI_STYLUS_GESTURE_MAP
            )
            config.xiaomiStylusSlideUpVk = prefs.getInt(
                XIAOMI_STYLUS_SLIDE_UP_VK_PREF_STRING,
                DEFAULT_XIAOMI_STYLUS_SLIDE_UP_VK
            ).coerceIn(MIN_STYLUS_VK, MAX_STYLUS_VK)
            config.xiaomiStylusSlideDownVk = prefs.getInt(
                XIAOMI_STYLUS_SLIDE_DOWN_VK_PREF_STRING,
                DEFAULT_XIAOMI_STYLUS_SLIDE_DOWN_VK
            ).coerceIn(MIN_STYLUS_VK, MAX_STYLUS_VK)
            config.enableShizukuAccessibility = prefs.getBoolean("checkbox_shizuku_keyboard_accessibility", false)
            config.fixMouseMiddle = prefs.getBoolean("checkbox_mouse_middle", false)
            config.fixMouseWheel = prefs.getBoolean("checkbox_mouse_wheel", false)
            config.enableSops = prefs.getBoolean(SOPS_PREF_STRING, DEFAULT_SOPS)
            config.stretchVideo = prefs.getBoolean(STRETCH_PREF_STRING, DEFAULT_STRETCH)
            config.playHostAudio = prefs.getBoolean(HOST_AUDIO_PREF_STRING, DEFAULT_HOST_AUDIO)
            config.smallIconMode = prefs.getBoolean(SMALL_ICONS_PREF_STRING, getDefaultSmallMode(context))
            config.multiController = prefs.getBoolean(MULTI_CONTROLLER_PREF_STRING, DEFAULT_MULTI_CONTROLLER)
            config.combineJoyCons = prefs.getBoolean("checkbox_combine_joycons", true)
            config.usbDriver = prefs.getBoolean(USB_DRIVER_PREF_SRING, DEFAULT_USB_DRIVER)
            config.allowExperimentalHaptics = prefs.getBoolean("checkbox_experimental_haptic_protocols", false)
            config.ds5SimulationMode = Ds5SimulationMode.fromPreference(
                prefs.getString("list_ds5_simulation_mode", "legacy"))
            config.nativeDeviceHaptics = prefs.getBoolean("checkbox_native_device_haptics", false)
            config.hostGamepadSelection = HostGamepadSelection.fromPreference(
                prefs.getString("list_host_gamepad_selection", "automatic"))
            config.dualSenseWirelessBridge = prefs.getBoolean(
                DUALSENSE_WIRELESS_BRIDGE_PREF_STRING,
                DEFAULT_DUALSENSE_WIRELESS_BRIDGE
            )
            config.dualSenseDirectBluetooth = prefs.getBoolean(
                DUALSENSE_DIRECT_BLUETOOTH_PREF_STRING,
                DEFAULT_DUALSENSE_DIRECT_BLUETOOTH
            )
            config.onscreenController = prefs.getBoolean(ONSCREEN_CONTROLLER_PREF_STRING, ONSCREEN_CONTROLLER_DEFAULT)
            config.enableCrownFeatures = prefs.getBoolean(ONSCREEN_KEYBOARD_PREF_STRING, ONSCREEN_KEYBOARD_DEFAULT)
            config.onscreenKeyboard = config.enableCrownFeatures
            config.oscLayout = prefs.getString("list_osc_layout", "xbox") ?: "xbox"
            config.onlyL3R3 = prefs.getBoolean(ONLY_L3_R3_PREF_STRING, ONLY_L3_R3_DEFAULT)
            config.showGuideButton = prefs.getBoolean(SHOW_GUIDE_BUTTON_PREF_STRING, SHOW_GUIDE_BUTTON_DEFAULT)
            config.halfHeightOscPortrait = prefs.getBoolean(HALF_HEIGHT_OSC_PORTRAIT_PREF_STRING, HALF_HEIGHT_OSC_PORTRAIT_DEFAULT)
            config.enable10BitEncoding = prefs.getBoolean(ENABLE_10BIT_PREF_STRING, false)
            config.enableHdr = prefs.getBoolean(ENABLE_HDR_PREF_STRING, DEFAULT_ENABLE_HDR) && !isShieldAtvFirmwareWithBrokenHdr()
            config.enableHdrHighBrightness = prefs.getBoolean(ENABLE_HDR_HIGH_BRIGHTNESS_PREF_STRING, DEFAULT_ENABLE_HDR_HIGH_BRIGHTNESS)
            config.hdrBrightnessOverride = prefs.getBoolean(HDR_BRIGHTNESS_OVERRIDE_PREF_STRING, DEFAULT_HDR_BRIGHTNESS_OVERRIDE)
            config.hdrPeakBrightnessNits = prefs.getInt(HDR_PEAK_BRIGHTNESS_NITS_PREF_STRING, DEFAULT_HDR_PEAK_BRIGHTNESS_NITS).coerceIn(300, 4000)
            // HDR mode is stored as a String from ListPreference, default to HDR10 (1)
            config.hdrMode = try {
                (prefs.getString(HDR_MODE_PREF_STRING, DEFAULT_HDR_MODE.toString()) ?: DEFAULT_HDR_MODE.toString()).toInt()
            } catch (e: NumberFormatException) {
                DEFAULT_HDR_MODE
            }
            config.enablePip = prefs.getBoolean(ENABLE_PIP_PREF_STRING, DEFAULT_ENABLE_PIP)
            config.enablePerfOverlay = prefs.getBoolean(ENABLE_PERF_OVERLAY_STRING, DEFAULT_ENABLE_PERF_OVERLAY)
            config.enableJitterMonitor = prefs.getBoolean(ENABLE_JITTER_MONITOR_STRING, DEFAULT_ENABLE_JITTER_MONITOR)
            config.perfOverlayLocked = prefs.getBoolean(PERF_OVERLAY_LOCKED_STRING, DEFAULT_PERF_OVERLAY_LOCKED)
            config.perfOverlayBgOpacity = prefs.getInt(PERF_OVERLAY_BG_OPACITY_STRING, DEFAULT_PERF_OVERLAY_BG_OPACITY).coerceIn(0, 100)
            config.gameMenuOpacity = prefs.getInt(
                GAME_MENU_OPACITY_PREF_STRING,
                DEFAULT_GAME_MENU_OPACITY
            ).coerceIn(MIN_GAME_MENU_OPACITY, MAX_GAME_MENU_OPACITY)

            // 读取性能覆盖层方向和位置设置
            val perfOverlayOrientationStr = prefs.getString(PERF_OVERLAY_ORIENTATION_STRING, DEFAULT_PERF_OVERLAY_ORIENTATION)
            config.perfOverlayOrientation = if ("vertical" == perfOverlayOrientationStr) {
                PerfOverlayOrientation.VERTICAL
            } else {
                PerfOverlayOrientation.HORIZONTAL
            }

            val perfOverlayPositionStr = prefs.getString(PERF_OVERLAY_POSITION_STRING, DEFAULT_PERF_OVERLAY_POSITION)
            config.perfOverlayPosition = when (perfOverlayPositionStr) {
                "bottom" -> PerfOverlayPosition.BOTTOM
                "top_left" -> PerfOverlayPosition.TOP_LEFT
                "top_right" -> PerfOverlayPosition.TOP_RIGHT
                "bottom_left" -> PerfOverlayPosition.BOTTOM_LEFT
                "bottom_right" -> PerfOverlayPosition.BOTTOM_RIGHT
                else -> PerfOverlayPosition.TOP
            }
            val perfOverlayClockFormat = prefs.getString(
                PERF_OVERLAY_CLOCK_FORMAT_STRING,
                DEFAULT_PERF_OVERLAY_CLOCK_FORMAT
            ) ?: DEFAULT_PERF_OVERLAY_CLOCK_FORMAT
            config.perfOverlayClockFormat = when (perfOverlayClockFormat) {
                "system_seconds", "24_minutes", "24_seconds", "12_minutes", "12_seconds" ->
                    perfOverlayClockFormat
                else -> DEFAULT_PERF_OVERLAY_CLOCK_FORMAT
            }
            config.perfOverlayStyle = PerfHudDensity.fromPreference(
                prefs.getString(PERF_OVERLAY_STYLE_STRING, PerfHudDensity.DEFAULT.prefValue)
            )

            config.bindAllUsb = prefs.getBoolean(BIND_ALL_USB_STRING, DEFAULT_BIND_ALL_USB)
            config.mouseNavButtons = prefs.getBoolean(MOUSE_NAV_BUTTONS_STRING, DEFAULT_MOUSE_NAV_BUTTONS)
            config.unlockFps = prefs.getBoolean(UNLOCK_FPS_STRING, DEFAULT_UNLOCK_FPS)
            config.gameRumbleMode = GameRumbleMode.fromPreferenceValue(
                prefs.getString(GAME_RUMBLE_MODE_PREF_STRING, GameRumbleMode.CONTROLLER.preferenceValue)
            )
            config.deviceRumbleStrength = prefs.getInt(
                DEVICE_RUMBLE_STRENGTH_PREF_STRING,
                DEFAULT_DEVICE_RUMBLE_STRENGTH
            )
            config.enableAudioVibration = prefs.getBoolean(AUDIO_VIBRATION_ENABLE_PREF_STRING, DEFAULT_AUDIO_VIBRATION)
            config.audioVibrationStrength = prefs.getInt(AUDIO_VIBRATION_STRENGTH_PREF_STRING, DEFAULT_AUDIO_VIBRATION_STRENGTH)
            config.enableClipboardSyncText = prefs.getBoolean(CLIPBOARD_SYNC_TEXT_PREF_STRING, DEFAULT_CLIPBOARD_SYNC_TEXT)
            config.enableClipboardSyncImage = prefs.getBoolean(CLIPBOARD_SYNC_IMAGE_PREF_STRING, DEFAULT_CLIPBOARD_SYNC_IMAGE)
            config.audioVibrationMode = prefs.getString(AUDIO_VIBRATION_MODE_PREF_STRING, DEFAULT_AUDIO_VIBRATION_MODE) ?: DEFAULT_AUDIO_VIBRATION_MODE
            config.audioVibrationScene = (prefs.getString(AUDIO_VIBRATION_SCENE_PREF_STRING, DEFAULT_AUDIO_VIBRATION_SCENE.toString()) ?: DEFAULT_AUDIO_VIBRATION_SCENE.toString()).toInt()
            config.flipFaceButtons = prefs.getBoolean(FLIP_FACE_BUTTONS_PREF_STRING, DEFAULT_FLIP_FACE_BUTTONS)
            val hasTouchscreen = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
            val touchModeState = TouchModePreferencePolicy.resolve(
                hasTouchscreen = hasTouchscreen,
                enhancedTouch = prefs.getBooleanOrNull(ENABLE_ENHANCED_TOUCH_PREF_STRING),
                touchscreenTrackpad = prefs.getBooleanOrNull(TOUCHSCREEN_TRACKPAD_PREF_STRING),
                nativeMousePointer = prefs.getBooleanOrNull(ENABLE_NATIVE_MOUSE_POINTER_PREF_STRING),
                screenDs5Touchpad = prefs.getBooleanOrNull(SCREEN_DS5_TOUCHPAD_PREF_STRING)
            )
            config.enableEnhancedTouch = touchModeState.enhancedTouch
            config.touchscreenTrackpad = touchModeState.touchscreenTrackpad
            config.enableNativeMousePointer = touchModeState.nativeMousePointer
            config.screenDs5Touchpad = touchModeState.screenDs5Touchpad
            config.screenDs5SingleTapToClick = prefs.getBoolean(SCREEN_DS5_SINGLE_TAP_TO_CLICK_PREF_STRING, false)
            config.screenDs5TouchpadZoneRect = prefs.getString(
                SCREEN_DS5_TOUCHPAD_ZONE_RECT_PREF_STRING,
                TouchpadZoneGeometry.DEFAULT_ZONE_RECT
            ) ?: TouchpadZoneGeometry.DEFAULT_ZONE_RECT
            config.touchKeyboardAutoInvoke = prefs.getBoolean(TOUCH_KEYBOARD_AUTO_INVOKE_PREF_STRING, false)
            config.remoteImeAutoShow = prefs.getBoolean(REMOTE_IME_AUTO_SHOW_PREF_STRING, true)
            config.enableLatencyToast = prefs.getBoolean(LATENCY_TOAST_PREF_STRING, DEFAULT_LATENCY_TOAST)
            config.enableStun = prefs.getBoolean(ENABLE_STUN_PREF_STRING, DEFAULT_ENABLE_STUN)

            val screenModeString = prefs.getString(SCREEN_COMBINATION_MODE_PREF_STRING, DEFAULT_SCREEN_COMBINATION_MODE) ?: DEFAULT_SCREEN_COMBINATION_MODE
            config.screenCombinationMode = try {
                screenModeString.toInt()
            } catch (e: NumberFormatException) {
                -1
            }

            config.lockScreenAfterDisconnect = prefs.getBoolean(LOCK_SCREEN_AFTER_DISCONNECT_PREF_STRING, DEFAULT_LATENCY_TOAST)
            config.swapQuitAndDisconnect = prefs.getBoolean(SWAP_QUIT_AND_DISCONNECT_PERF_STRING, DEFAULT_LATENCY_TOAST)
            config.absoluteMouseMode = readAbsoluteMouseMode(prefs)
            config.mouseCaptureMode = MouseCaptureMode.resolve(
                prefs.getString(MOUSE_CAPTURE_MODE_PREF_STRING, null),
                prefs.getBoolean(ABSOLUTE_MOUSE_LOCK_PREF_STRING, false)
            )
            if (prefs.contains(ABSOLUTE_MOUSE_LOCK_PREF_STRING)) {
                prefs.edit {
                    putString(MOUSE_CAPTURE_MODE_PREF_STRING, config.mouseCaptureMode.value)
                    remove(ABSOLUTE_MOUSE_LOCK_PREF_STRING)
                }
            }
            config.desktopMouseSpeedPercent = prefs.getInt(DESKTOP_MOUSE_SPEED_PREF_STRING, 100)
                .coerceIn(DESKTOP_MOUSE_SPEED_RANGE)
            config.mouseAxisCorrection = MouseAxisCorrection.fromPreferenceValue(
                prefs.getString(
                    MOUSE_AXIS_CORRECTION_PREF_STRING,
                    DEFAULT_MOUSE_AXIS_CORRECTION.preferenceValue
                ) ?: DEFAULT_MOUSE_AXIS_CORRECTION.preferenceValue
            )

            config.enableAudioFx = prefs.getBoolean(ENABLE_AUDIO_FX_PREF_STRING, DEFAULT_ENABLE_AUDIO_FX)
            config.enableSpatializer = prefs.getBoolean(ENABLE_SPATIALIZER_PREF_STRING, DEFAULT_ENABLE_SPATIALIZER)
            config.enableAudioPassthrough = enableAudioPassthrough
            config.forceMtkMaxOperatingRate = prefs.getBoolean(
                FORCE_MTK_MAX_OPERATING_RATE_PREF_STRING,
                DEFAULT_FORCE_MTK_MAX_OPERATING_RATE
            )
            config.hevcLowLatencyMode = when (
                prefs.getString(HEVC_LOW_LATENCY_MODE_PREF_STRING, DEFAULT_HEVC_LOW_LATENCY_MODE)
            ) {
                "on" -> HEVC_LOW_LATENCY_ON
                "off" -> HEVC_LOW_LATENCY_OFF
                else -> HEVC_LOW_LATENCY_AUTO
            }
            config.reduceRefreshRate = prefs.getBoolean(REDUCE_REFRESH_RATE_PREF_STRING, DEFAULT_REDUCE_REFRESH_RATE)
            config.fullRange = prefs.getBoolean(FULL_RANGE_PREF_STRING, DEFAULT_FULL_RANGE)
            config.gamepadTouchpadAsMouse = prefs.getBoolean(GAMEPAD_TOUCHPAD_AS_MOUSE_PREF_STRING, DEFAULT_GAMEPAD_TOUCHPAD_AS_MOUSE)
            config.gamepadMotionSensors = prefs.getBoolean(
                GAMEPAD_MOTION_SENSORS_PREF_STRING,
                InputDeviceSensorPolicy.defaultEnabled(Build.VERSION.SDK_INT)
            )
            config.gamepadMotionSensorsFallbackToDevice = prefs.getBoolean(GAMEPAD_MOTION_FALLBACK_PREF_STRING, DEFAULT_GAMEPAD_MOTION_FALLBACK)
            config.enableSimplifyPerfOverlay = false

            // 加载陀螺仪偏好设置
            config.gyroSensitivityMultiplier = prefs.getFloat(GYRO_SENSITIVITY_MULTIPLIER_PREF_STRING, DEFAULT_GYRO_SENSITIVITY_MULTIPLIER)
            config.gyroInvertXAxis = prefs.getBoolean(GYRO_INVERT_X_AXIS_PREF_STRING, DEFAULT_GYRO_INVERT_X_AXIS)
            config.gyroInvertYAxis = prefs.getBoolean(GYRO_INVERT_Y_AXIS_PREF_STRING, DEFAULT_GYRO_INVERT_Y_AXIS)
            config.gyroActivationKeyCode = prefs.getInt(GYRO_ACTIVATION_KEY_CODE_PREF_STRING, DEFAULT_GYRO_ACTIVATION_KEY_CODE)
            // Mouse mode wins if both flags somehow ended up persisted together
            config.gyroToMouse = prefs.getBoolean(GYRO_TO_MOUSE_PREF_STRING, false)
            config.gyroToRightStick = !config.gyroToMouse &&
                prefs.getBoolean(GYRO_TO_RIGHT_STICK_PREF_STRING, false)

            // Cards visibility (defaults to true)
            config.showBitrateCard = prefs.getBoolean(SHOW_BITRATE_CARD_PREF_STRING, true)
            config.showDisplaySettingsCard = prefs.getBoolean(SHOW_DISPLAY_SETTINGS_CARD_PREF_STRING, true)
            config.showAudioHapticsCard = prefs.getBoolean(
                SHOW_AUDIO_HAPTICS_CARD_PREF_STRING,
                config.enableAudioVibration
            )
            config.showGyroCard = prefs.getBoolean(SHOW_GYRO_CARD_PREF_STRING, true)
            // Preserve the historical capability-driven behavior for existing installs.
            config.showWaveformHapticsCard = prefs.getBoolean(
                SHOW_WAVEFORM_HAPTICS_CARD_PREF_STRING,
                true
            )

            // 读取麦克风设置
            config.enableMic = prefs.getBoolean(ENABLE_MIC_PREF_STRING, DEFAULT_ENABLE_MIC)
            config.micBitrate = prefs.getInt(MIC_BITRATE_PREF_STRING, DEFAULT_MIC_BITRATE)
            config.micIconColor = prefs.getString(MIC_ICON_COLOR_PREF_STRING, DEFAULT_MIC_ICON_COLOR) ?: DEFAULT_MIC_ICON_COLOR
            config.micMenuActionMode = prefs.getString(MIC_MENU_ACTION_MODE_PREF_STRING, DEFAULT_MIC_MENU_ACTION_MODE) ?: DEFAULT_MIC_MENU_ACTION_MODE
            config.micInitialState = MicrophoneInitialState.fromPreferenceValue(
                prefs.getString(MIC_INITIAL_STATE_PREF_STRING, DEFAULT_MIC_INITIAL_STATE)
            ).preferenceValue

            // Legacy flags remain authoritative so importing an old backup can override a
            // previously stored mode value. The settings UI keeps both representations synced.
            val micProcessingMode = MicVolumeProcessingPolicy.resolveMode(
                storedMode = prefs.getString(MIC_VOLUME_PROCESSING_MODE_PREF_STRING, null),
                processing = prefs.getBooleanOrNull(MIC_VOLUME_PROCESSING_PREF_STRING),
                gain = prefs.getBooleanOrNull(MIC_GAIN_ENABLED_PREF_STRING),
                balance = prefs.getBooleanOrNull(MIC_BALANCE_ENABLED_PREF_STRING),
            )
            val micProcessingFlags = MicVolumeProcessingPolicy.flagsFor(micProcessingMode)
            config.micVolumeProcessingEnabled = micProcessingFlags.processing
            config.micGainEnabled = micProcessingFlags.gain
            config.micGainDb = prefs.getInt(MIC_GAIN_DB_PREF_STRING, DEFAULT_MIC_GAIN_DB).coerceIn(-20, 20)
            config.micBalanceEnabled = micProcessingFlags.balance
            config.micBalanceTargetPercent = prefs.getInt(MIC_BALANCE_TARGET_PERCENT_PREF_STRING, DEFAULT_MIC_BALANCE_TARGET_PERCENT).coerceIn(1, 100)
            config.micVoiceEnhancementEnabled = prefs.getBoolean(MIC_VOICE_ENHANCEMENT_PREF_STRING, DEFAULT_MIC_VOICE_ENHANCEMENT)

            // 读取ESC菜单设置
            config.enableEscMenu = prefs.getBoolean(ENABLE_ESC_MENU_PREF_STRING, DEFAULT_ENABLE_ESC_MENU)

            val escMenuKeyStr = prefs.getString(ESC_MENU_KEY_PREF_STRING, DEFAULT_ESC_MENU_KEY.toString()) ?: DEFAULT_ESC_MENU_KEY.toString()

            // 读取Start键菜单设置
            config.enableStartKeyMenu = prefs.getBoolean(ENABLE_START_KEY_MENU_PREF_STRING, DEFAULT_ENABLE_START_KEY_MENU)
            config.escMenuKey = try {
                escMenuKeyStr.toInt()
            } catch (e: NumberFormatException) {
                DEFAULT_ESC_MENU_KEY
            }

            // 读取控制流only模式设置
            config.controlOnly = prefs.getBoolean(CONTROL_ONLY_PREF_STRING, DEFAULT_CONTROL_ONLY)

            // 读取输出缓冲区队列大小设置
            config.outputBufferQueueLimit = prefs.getInt(OUTPUT_BUFFER_QUEUE_LIMIT_PREF_STRING, DEFAULT_OUTPUT_BUFFER_QUEUE_LIMIT).coerceIn(0, 5)

            config.reverseResolution = prefs.getBoolean(REVERSE_RESOLUTION_PREF_STRING, DEFAULT_REVERSE_RESOLUTION)
            config.rotableScreen = prefs.getBoolean(ROTABLE_SCREEN_PREF_STRING, DEFAULT_ROTABLE_SCREEN)

            // 如果启用了分辨率反转，则交换宽度和高度
            if (config.reverseResolution) {
                val temp = config.width
                config.width = config.height
                config.height = temp
            }

            // Default to visible for the final portrait dimensions; preserve an explicit choice.
            val defaultQuickKeyCard = config.width <= config.height
            config.showQuickKeyCard = prefs.getBoolean(SHOW_QuickKeyCard, defaultQuickKeyCard)

            // 读取画面位置设置
            val posString = prefs.getString(SCREEN_POSITION_PREF_STRING, DEFAULT_SCREEN_POSITION) ?: DEFAULT_SCREEN_POSITION
            config.screenPosition = when (posString) {
                "top_left" -> ScreenPosition.TOP_LEFT
                "top_center" -> ScreenPosition.TOP_CENTER
                "top_right" -> ScreenPosition.TOP_RIGHT
                "center_left" -> ScreenPosition.CENTER_LEFT
                "center_right" -> ScreenPosition.CENTER_RIGHT
                "bottom_left" -> ScreenPosition.BOTTOM_LEFT
                "bottom_center" -> ScreenPosition.BOTTOM_CENTER
                "bottom_right" -> ScreenPosition.BOTTOM_RIGHT
                else -> ScreenPosition.CENTER
            }

            // 读取偏移百分比
            config.screenOffsetX = prefs.getInt(SCREEN_OFFSET_X_PREF_STRING, DEFAULT_SCREEN_OFFSET_X)
            config.screenOffsetY = prefs.getInt(SCREEN_OFFSET_Y_PREF_STRING, DEFAULT_SCREEN_OFFSET_Y)

            config.useExternalDisplay = prefs.getBoolean(USE_EXTERNAL_DISPLAY_PREF_STRING, false)

            // 读取悬浮球设置
            config.enableFloatBall = prefs.getBoolean(ENABLE_FLOAT_BALL_PREF_STRING, DEFAULT_ENABLE_FLOAT_BALL)
            config.floatBallAutoHideDelay = prefs.getInt(FLOAT_BALL_AUTO_HIDE_DELAY_PREF_STRING, DEFAULT_FLOAT_BALL_AUTO_HIDE_DELAY)

            // 读取悬浮球交互监听器设置
            config.floatBallSingleClickAction = prefs.getString(FLOAT_BALL_SINGLE_CLICK_ACTION_PREF_STRING, DEFAULT_FLOAT_BALL_SINGLE_CLICK_ACTION) ?: DEFAULT_FLOAT_BALL_SINGLE_CLICK_ACTION
            config.floatBallDoubleClickAction = prefs.getString(FLOAT_BALL_DOUBLE_CLICK_ACTION_PREF_STRING, DEFAULT_FLOAT_BALL_DOUBLE_CLICK_ACTION) ?: DEFAULT_FLOAT_BALL_DOUBLE_CLICK_ACTION
            config.floatBallTripleClickAction = prefs.getString(FLOAT_BALL_TRIPLE_CLICK_ACTION_PREF_STRING, DEFAULT_FLOAT_BALL_TRIPLE_CLICK_ACTION) ?: DEFAULT_FLOAT_BALL_TRIPLE_CLICK_ACTION
            config.floatBallLongClickAction = prefs.getString(FLOAT_BALL_LONG_CLICK_ACTION_PREF_STRING, DEFAULT_FLOAT_BALL_LONG_CLICK_ACTION) ?: DEFAULT_FLOAT_BALL_LONG_CLICK_ACTION
            config.floatBallSwipeUpAction = prefs.getString(FLOAT_BALL_SWIPE_UP_ACTION_PREF_STRING, DEFAULT_FLOAT_BALL_SWIPE_UP_ACTION) ?: DEFAULT_FLOAT_BALL_SWIPE_UP_ACTION
            config.floatBallSwipeDownAction = prefs.getString(FLOAT_BALL_SWIPE_DOWN_ACTION_PREF_STRING, DEFAULT_FLOAT_BALL_SWIPE_DOWN_ACTION) ?: DEFAULT_FLOAT_BALL_SWIPE_DOWN_ACTION
            config.floatBallSwipeLeftAction = prefs.getString(FLOAT_BALL_SWIPE_LEFT_ACTION_PREF_STRING, DEFAULT_FLOAT_BALL_SWIPE_LEFT_ACTION) ?: DEFAULT_FLOAT_BALL_SWIPE_LEFT_ACTION
            config.floatBallSwipeRightAction = prefs.getString(FLOAT_BALL_SWIPE_RIGHT_ACTION_PREF_STRING, DEFAULT_FLOAT_BALL_SWIPE_RIGHT_ACTION) ?: DEFAULT_FLOAT_BALL_SWIPE_RIGHT_ACTION

            return config
        }
    }
}
