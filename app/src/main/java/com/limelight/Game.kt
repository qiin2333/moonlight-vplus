@file:Suppress("DEPRECATION")
package com.limelight

import com.limelight.ui.ThemedComponentActivity

import com.limelight.binding.input.haptics.WaveformHapticsDevices
import com.limelight.nvstream.Ds5HapticsState

import com.limelight.binding.PlatformBinding
import com.limelight.binding.audio.AndroidAudioRenderer
import com.limelight.binding.audio.AudioDiagnostics
import com.limelight.binding.audio.AudioHapticsRuntimePolicy
import com.limelight.binding.audio.AudioHapticsSettings
import com.limelight.binding.audio.AudioVibrationService
import com.limelight.binding.audio.MicrophoneButtonPositionController
import com.limelight.binding.audio.MicrophoneManager
import com.limelight.binding.input.ControllerHandler
import com.limelight.binding.input.GameInputDevice
import com.limelight.binding.input.KeyboardTranslator
import com.limelight.binding.input.GyroAssistantMode
import com.limelight.binding.input.StartWheelAction
import com.limelight.binding.input.StartWheelSnapshot
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.CrownConfigChoice
import com.limelight.binding.input.advance_setting.CrownConfigPickerDialog
import com.limelight.binding.input.advance_setting.KeyboardUIController
import com.limelight.binding.input.advance_setting.ai.CrownAiLayout
import com.limelight.binding.input.advance_setting.ai.CrownAiProfileMemory
import com.limelight.binding.input.capture.AndroidNativePointerCaptureProvider
import com.limelight.binding.input.capture.InputCaptureManager
import com.limelight.binding.input.capture.InputCaptureProvider
import com.limelight.binding.input.touch.AbsoluteTouchContext
import com.limelight.binding.input.touchpad.ScreenDs5Touchpad
import com.limelight.binding.input.touchpad.TouchpadPointerSpeed
import com.limelight.binding.input.touchpad.TouchpadRole
import com.limelight.binding.input.touch.NativeTouchContext
import com.limelight.binding.input.touch.RelativeTouchContext
import com.limelight.binding.input.touch.TouchContext
import com.limelight.binding.input.driver.UsbDriverService
import com.limelight.binding.input.evdev.EvdevListener
import com.limelight.binding.input.virtual_controller.VirtualController
import com.limelight.binding.video.DolbyVisionCapabilityProbe
import com.limelight.binding.video.MediaCodecDecoderRenderer
import com.limelight.framegen.FramegenCapture
import com.limelight.framegen.FramegenAdaptiveController
import com.limelight.framegen.FramegenInterceptor
import com.limelight.framegen.FramegenPerformanceEnricher
import com.limelight.framegen.FramegenRuntimeConfig
import com.limelight.framegen.FramegenRuntimePlanner
import com.limelight.framegen.PyrowaveFramegenPolicy
import com.limelight.gamemenu.GameMenu
import com.limelight.gamemenu.BitrateCardController
import com.limelight.binding.video.MediaCodecHelper
import com.limelight.binding.video.PerfOverlayListener
import com.limelight.binding.video.PerformanceInfo
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.Ds5HapticsPcmFrame
import com.limelight.nvstream.HdrModePolicy
import com.limelight.nvstream.ColorRangePolicy
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.AdaptiveBitrateService
import com.limelight.nvstream.NvConnectionListener
import com.limelight.nvstream.RemoteTextContext
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.input.ClipboardSyncManager
import com.limelight.nvstream.input.MouseButtonPacket
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.perfhud.PerfHudDensity
import com.limelight.preferences.DisplayChoiceLists
import com.limelight.preferences.FramegenSettings
import com.limelight.preferences.FramegenVulkanDriverManager
import com.limelight.preferences.GlPreferences
import com.limelight.preferences.BitrateProfile
import com.limelight.preferences.BitrateProfileResolver
import com.limelight.preferences.LegacySettingsModeStore
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.services.StreamNotificationService
import com.limelight.ui.CursorView
import com.limelight.ui.ControllerMouseHud
import com.limelight.ui.GameGestures
import com.limelight.ui.GameMenuAxisSourceLifecycle
import com.limelight.ui.StreamView
import com.limelight.ui.StartHoldWheelOverlay
import com.limelight.ui.START_WHEEL_DISCONNECT_COUNTDOWN_MS
import com.limelight.ui.StartWheelFeatureState
import com.limelight.ui.StartWheelUiState
import com.limelight.utils.AppActionSheet
import com.limelight.utils.Dialog
import com.limelight.utils.NetHelper
import com.limelight.utils.PanZoomHandler
import com.limelight.utils.RemoteImeController
import com.limelight.utils.FullscreenProgressOverlay
import com.limelight.utils.StreamReconnectBackdrop
import com.limelight.utils.ResolutionTransitionOverlay
import com.limelight.utils.HdrCapabilityHelper
import com.limelight.utils.UiHelper
import com.limelight.utils.AnalyticsManager
import com.limelight.utils.AppCacheManager
import com.limelight.utils.AppSettingsManager
import com.limelight.utils.easytier.LanDirectActivityRoute
import com.limelight.utils.easytier.LanDirectRuntime
import com.limelight.unlock.HostUnlockController
import com.limelight.services.KeyboardAccessibilityEnabler
import com.limelight.services.KeyboardAccessibilityService

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.hardware.input.InputManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.preference.PreferenceManager
import android.util.Rational
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import android.view.View.OnGenericMotionListener
import android.view.View.OnSystemUiVisibilityChangeListener
import android.view.View.OnTouchListener
import android.view.Window
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.app.ActivityCompat
import androidx.annotation.RequiresApi
import androidx.lifecycle.ViewModelProvider

import java.io.ByteArrayInputStream
import java.lang.reflect.InvocationTargetException
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy

class Game : ThemedComponentActivity(), SurfaceHolder.Callback,
    OnGenericMotionListener, OnTouchListener, NvConnectionListener, EvdevListener,
    OnSystemUiVisibilityChangeListener, GameGestures, GameMenuAxisSourceLifecycle,
    StreamView.InputCallbacks,
    PerfOverlayListener, UsbDriverService.UsbDriverStateListener, View.OnKeyListener,
    KeyboardAccessibilityService.KeyEventCallback {

    // 这个标志位用于区分事件是来自无障碍服务还是来自UI（如StreamView）
    var isEventFromAccessibilityService = false

    lateinit var controllerHandler: ControllerHandler
    lateinit var touchInputHandler: TouchInputHandler
    var virtualController: VirtualController? = null
    lateinit var panZoomHandler: PanZoomHandler
    private lateinit var remoteImeController: RemoteImeController
    @Volatile private var destroying = false
    private var audioVibrationService: AudioVibrationService? = null
    private var appliedAudioHapticsSettings: AudioHapticsSettings? = null

    interface PerformanceInfoDisplay {
        fun display(performanceAttrs: Map<String, String>)
    }

    var controllerManager: ControllerManager? = null
    private val crownSessionController = CrownSessionController(this) { controllerManager }
    private var restoredCrownAiSelection = false
    private var carriedCrownConfig: LongArray? = null
    private var crownAiPreviousConfig: Pair<Long, Long>? = null
    private var standaloneKeyboardUI: KeyboardUIController? = null
    private val performanceInfoDisplays = ArrayList<PerformanceInfoDisplay>()

    var microphoneManager: MicrophoneManager? = null
    var micButton: ImageButton? = null
    private var micButtonPositionController: MicrophoneButtonPositionController? = null
    lateinit var prefConfig: PreferenceConfiguration
    lateinit var orientationManager: OrientationManager
    private lateinit var tombstonePrefs: SharedPreferences

    private val streamSession = StreamSessionCoordinator()
    private val directRoute by lazy { ViewModelProvider(this)[LanDirectActivityRoute::class.java] }
    private var directStreamUse: LanDirectRuntime.Use? = null
    var conn: NvConnection? = null
        private set
    var progressOverlay: FullscreenProgressOverlay? = null

    // 智能码率
    var adaptiveBitrateService: AdaptiveBitrateService? = null
    var activeBitrateProfile: BitrateProfile = BitrateProfile.NORMAL
        private set
    private var normalBitrateForActiveSession = 0
    @Volatile private var latestPerfInfo: PerformanceInfo? = null

    // Sunshine clipboard sync — null until pref toggles enable it.
    private var clipboardSyncManager: ClipboardSyncManager? = null

    var displayedFailureDialog = false
    val connected: Boolean
        get() = streamSession.isConnected
    private var usbForwarding: UsbForwardingController? = null
    private var usbForwardingCreationPending = false
    private val usbForwardingReadyActions = mutableListOf<(UsbForwardingController) -> Unit>()
    private var usbForeground = false
    private var usbAutoShareSession = UsbAutoShareSession()


    fun showUsbForwarding(onShown: ((android.app.Dialog) -> Unit)? = null) {
        withUsbForwarding { controller ->
            controller.startForeground()
            controller.show()?.let { onShown?.invoke(it) }
        }
    }

    private fun withUsbForwarding(action: (UsbForwardingController) -> Unit) {
        if (!connected || !usbForeground || isFinishing || isDestroyed) return
        if (usbForwarding == null) {
            val previousCleanup = UsbForwardingController.previousCleanup()
            if (!previousCleanup.isDone || previousCleanup.isFailed) {
                usbForwardingReadyActions.add(action)
                if (!usbForwardingCreationPending) {
                    usbForwardingCreationPending = true
                    previousCleanup.whenComplete { error ->
                        runOnUiThread {
                            usbForwardingCreationPending = false
                            val actions = usbForwardingReadyActions.toList()
                            usbForwardingReadyActions.clear()
                            if (!isDestroyed && connected && usbForeground) {
                                if (error == null) withUsbForwarding { controller -> actions.forEach { it(controller) } }
                                else Toast.makeText(this, R.string.usb_forward_failed, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                return
            }
            val cert = parseServerCert()
            val hostId = computerUuid
            if (cert == null || hostId.isNullOrBlank()) {
                Toast.makeText(this, R.string.usb_forward_unconfigured, Toast.LENGTH_LONG).show()
                return
            }
            val streamConnection = conn ?: return
            usbForwarding = UsbForwardingController(this, intent.getStringExtra(EXTRA_HOST) ?: "",
                cert, PlatformBinding.getCryptoProvider(this), hostId, usbAutoShareSession) {
                if (conn === streamConnection) streamConnection.createNvHttp() else null
            }
        }
        usbForwarding?.let(action)
    }
    private var activeGameMenu: GameMenu? = null
    private var streamInForeground = false
    private var bitrateCardControllerCache: Pair<NvConnection, BitrateCardController>? = null
    private var crownConfigHasFocus = false
    private var crownInputDialog: android.app.AlertDialog? = null
    private var crownConfigPicker: CrownConfigPickerDialog? = null
    private var controllerShortcutHintView: View? = null
    private var startHoldWheelView: ComposeView? = null
    private lateinit var controllerMouseHud: ControllerMouseHud
    private val startHoldWheelState = mutableStateOf(StartWheelUiState())
    // The controller that opened the wheel; its mouse mode is what the wheel reports.
    private var startHoldWheelDevice: GameInputDevice? = null
    /** The features the wheel marks, read once when it opens; they only change through its items. */
    private var startHoldWheelFeatures = StartWheelFeatureState()
    private val startWheelStreamActions by lazy { StreamActionExecutor(game = this, connProvider = { conn }) }
    // Gyro mode to bring back when the wheel switches the assistant on again this session.
    private var startWheelLastGyroMode: GyroAssistantMode? = null
    // A chosen disconnect waits out a short window in which B still calls it off.
    private var startWheelDisconnectPending = false
    private val startWheelDisconnectHandler = Handler(Looper.getMainLooper())
    private val startWheelDisconnectTimeout = Runnable { endStartWheelDisconnect(disconnect = true) }
    private val pipInteractiveOverlayState = PipInteractiveOverlayState()
    /** Preserve virtual-controller visibility across OEM-specific stop/PiP callback ordering. */
    private var virtualControllerVisibleBeforeStop: Boolean? = null
    private var pendingPipExitSnapshot: PipInteractiveOverlaySnapshot? = null
    private var pipOverlayRestoreGeneration = 0L
    private var autoEnterPip = false
    private var surfaceCreated = false
    var analyticsManager: AnalyticsManager? = null
    var streamStartTime: Long = 0
    var accumulatedStreamTime: Long = 0
    var lastActiveTime: Long = 0
    var isStreamingActive = false
    private var suppressPipRefCount = 0
    var pcName: String? = null
    var appName: String? = null
    lateinit var app: NvApp
    private var desiredRefreshRate = 0f
    private var selectedDisplayMode: DisplayModeManager.DisplayModeSelection? = null
    var appSettingsManager: AppSettingsManager? = null
    var computerUuid: String? = null

    lateinit var inputCaptureProvider: InputCaptureProvider
    var grabbedInput = true
    var cursorVisible = false
    internal val absoluteMouseLockEnabled: Boolean
        get() = ::prefConfig.isInitialized && prefConfig.absoluteMouseLockEnabled
    private var lockCaptureRequested = false
    internal var absoluteMouseLocked = false
        private set
    private var streamAcceptsPointer = false
    private val pointerCaptureDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = reconcileAbsoluteMouseLock()

        override fun onInputDeviceRemoved(deviceId: Int) {
            if (::touchInputHandler.isInitialized) touchInputHandler.onPointerDeviceRemoved(deviceId)
            reconcileAbsoluteMouseLock()
        }

        override fun onInputDeviceChanged(deviceId: Int) = reconcileAbsoluteMouseLock()
    }

    internal val supportsAbsoluteMouseLock: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && prefConfig.supportsDesktopMouseMode &&
                inputCaptureProvider is AndroidNativePointerCaptureProvider &&
                !externalCaptureProviderReady && externalStreamView == null

    internal fun setAbsoluteMouseLock(enabled: Boolean) {
        if (!supportsAbsoluteMouseLock || !prefConfig.usesSystemMousePointer) return
        prefConfig.absoluteMouseLockEnabled = enabled
        defaultPreferences().edit()
            .putBoolean(PreferenceConfiguration.ABSOLUTE_MOUSE_LOCK_PREF_STRING, enabled)
            .apply()
        reconcileAbsoluteMouseLock()
    }

    private fun wantsPointerLock() =
        absoluteMouseLockEnabled || (streamDisplayRotated() && hasMouseInputDevice())

    private fun needsRawTouchpadCapture(): Boolean {
        val roles = sequence {
            for (id in InputDevice.getDeviceIds()) {
                val device = InputDevice.getDevice(id) ?: continue
                yield(TouchpadRole.of(device))
            }
        }
        return TouchpadRole.needsRawCapture(
            prefConfig.optimizeHardwareTouchpad, prefConfig.gamepadTouchpadAsMouse, roles
        )
    }

    private fun streamDisplayRotated(): Boolean =
        currentTargetDisplay.rotation != Surface.ROTATION_0

    private fun hasMouseInputDevice(): Boolean =
        InputDevice.getDeviceIds().any { id ->
            InputDevice.getDevice(id)?.let { device ->
                (device.supportsSource(InputDevice.SOURCE_MOUSE) ||
                    device.supportsSource(InputDevice.SOURCE_MOUSE_RELATIVE)) &&
                    !device.supportsSource(InputDevice.SOURCE_TOUCHPAD)
            } == true
        }

    private fun wantsLockCapture() = connected && wantsPointerLock() && supportsAbsoluteMouseLock &&
            prefConfig.usesSystemMousePointer && grabbedInput && !destroying &&
            streamAcceptsPointer && streamView.hasWindowFocus() &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isInPictureInPictureMode

    private val lockCaptureTimeout = Runnable {
        if (lockCaptureRequested && !absoluteMouseLocked) {
            val reportFailure = wantsLockCapture() && absoluteMouseLockEnabled
            suspendAbsoluteMouseLock()
            if (reportFailure) {
                Toast.makeText(this, R.string.absolute_mouse_lock_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun reconcileAbsoluteMouseLock() {
        if (!wantsPointerLock() && !lockCaptureRequested) return
        if (!wantsLockCapture()) {
            suspendAbsoluteMouseLock()
        } else if (!lockCaptureRequested) {
            lockCaptureRequested = true
            streamView.requestFocus()
            inputCaptureProvider.enableCapture()
            streamView.postDelayed(lockCaptureTimeout, ABSOLUTE_MOUSE_CAPTURE_TIMEOUT_MS)
        }
    }

    private fun suspendAbsoluteMouseLock() {
        if (!lockCaptureRequested) return
        lockCaptureRequested = false
        streamView.removeCallbacks(lockCaptureTimeout)
        if (absoluteMouseLocked) touchInputHandler.releaseDesktopMouseButtons()
        absoluteMouseLocked = false
        inputCaptureProvider.disableCapture()
        cursorServiceManager.setDesktopMouseCaptured(false)
    }

    private fun onDesktopCaptureChanged(captured: Boolean) {
        if (!captured && ::touchInputHandler.isInitialized &&
            ::inputCaptureProvider.isInitialized && !inputCaptureProvider.isCapturingActive()) {
            touchInputHandler.releasePointerInput()
        }
        if (!lockCaptureRequested) return
        if (captured && wantsLockCapture()) {
            streamView.removeCallbacks(lockCaptureTimeout)
            absoluteMouseLocked = true
            cursorServiceManager.setDesktopMouseCaptured(true)
            cursorServiceManager.setLockedCursorVisible(cursorVisible)
            touchInputHandler.showLockedMousePosition()
        } else {
            if (absoluteMouseLocked) touchInputHandler.releaseDesktopMouseButtons()
            absoluteMouseLocked = false
            cursorServiceManager.setDesktopMouseCaptured(false)
            streamView.removeCallbacks(lockCaptureTimeout)
            streamView.postDelayed(lockCaptureTimeout, ABSOLUTE_MOUSE_CAPTURE_TIMEOUT_MS)
        }
    }
    lateinit var streamView: StreamView
    val screenDs5Touchpad = ScreenDs5Touchpad(this)

    /** Host support for controller touch, learned from the first touch packet of a stream. */
    enum class ScreenDs5HostSupport { UNKNOWN, SUPPORTED, UNSUPPORTED }

    @Volatile
    var screenDs5TouchpadHostSupport = ScreenDs5HostSupport.UNKNOWN
        private set

    fun setScreenDs5TouchpadHostSupport(supported: Boolean) {
        screenDs5TouchpadHostSupport =
            if (supported) ScreenDs5HostSupport.SUPPORTED else ScreenDs5HostSupport.UNSUPPORTED
        screenDs5Touchpad.onHostSupportKnown(supported)
    }

    private var externalStreamView: StreamView? = null
    private var externalCaptureProviderReady = false
    lateinit var notificationOverlayManager: NotificationOverlayManager
    private var performanceOverlayManager: PerformanceOverlayManager? = null
    private var jitterMonitorManager: JitterMonitorManager? = null
    lateinit var cursorServiceManager: CursorServiceManager
    lateinit var floatBallHandler: FloatBallHandler
    private var hostUnlockController: HostUnlockController? = null
    private lateinit var connectionCallbackHandler: ConnectionCallbackHandler
    private lateinit var streamConnectionListener: StreamConnectionListenerAdapter
    lateinit var keyboardInputHandler: KeyboardInputHandler

    private var decoderRenderer: MediaCodecDecoderRenderer? = null
    private lateinit var framegenView: StreamView
    @Volatile
    private var framegenSurfaceCreated = false
    private var pendingFramegenSurfaceAction: Pair<Int, (Surface) -> Unit>? = null
    private var framegenCapture: FramegenCapture? = null
    @Volatile
    private var framegenLiveDisabledInSession = false
    @Volatile
    private var framegenPureUpscaleActive = false
    @Volatile
    private var pyrowaveFramegenActive = false
    @Volatile
    private var receivedFirstVideoFrame = false
    private val framegenSurfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            framegenSurfaceCreated = true
            if (framegenCapture != null) {
                updateFramegenViewFrameRateCategory(true)
            }
            val pending = pendingFramegenSurfaceAction
            pendingFramegenSurfaceAction = null
            if (pending != null && framegenSurfaceGeneration.get() == pending.first) {
                val surface = holder.surface
                if (surface != null && surface.isValid) {
                    pending.second(surface)
                }
            }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (framegenCapture != null) {
                val surface = holder.surface
                if (surface != null && surface.isValid) {
                    configureFramegenOutputSurface(surface)
                }
            }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            framegenSurfaceCreated = false
            pendingFramegenSurfaceAction = null
            enqueueFramegenSurfaceTask {
                FramegenInterceptor.configureOutputSurface(null)
            }
        }
    }
    private val framegenAdaptiveController = FramegenAdaptiveController()
    private val framegenSurfaceExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "FramegenSurface").apply { isDaemon = true }
    }
    private val framegenSurfaceGeneration = AtomicInteger(0)
    private var framegenInputHdrEnabled = false
    private var dolbyVisionRequestedForSession = false
    /** Final HDR decision after display and decoder capability negotiation. */
    private var negotiatedHdrEnabled = false
    private var requestSdr10 = false
    private var framegenEnabledToastShown = false
    private var pyrowaveFallbackDialogShown = false
    private var reportedCrash = false

    private var highPerfWifiLock: WifiManager.WifiLock? = null
    private var lowLatencyWifiLock: WifiManager.WifiLock? = null

    var currentHostAddress: String? = null
    private var isExtremeResumeEnabled = false
    @Volatile private var isChangingResolution = false
    private var displaySettingsCommitted = false
    private val resolutionSwitchController = ResolutionSwitchController(this, ::changeResolution) { width, height ->
        cursorServiceManager.onStreamResolutionChanged(width, height)
        orientationManager.onServerResolutionChanged(width > height)
        updateStreamViewSize(width, height)
    }
    internal val isApplyingDisplaySettings: Boolean
        get() = isChangingResolution || resolutionSwitchController.isApplying
    private var audioRenderer: com.limelight.binding.audio.SmartAudioRenderer? = null

    enum class BackKeyMenuMode {
        GAME_MENU, CROWN_MODE, NO_MENU, NO_MENU_LOCKED
    }

    fun setcurrentBackKeyMenu(currentBackKeyMenu: BackKeyMenuMode) {
        crownSessionController.setBackKeyMenuMode(currentBackKeyMenu)
    }

    fun getCurrentBackKeyMenuMode(): BackKeyMenuMode = crownSessionController.backKeyMenuMode

    fun toggleVirtualControllerVisibility() {
        crownSessionController.toggleElementsVisibility()
    }

    fun toggleBackKeyMenuType() {
        crownSessionController.toggleBackKeyMenuType()
    }

    var isTouchOverrideEnabled = false

    fun getisTouchOverrideEnabled(): Boolean = isTouchOverrideEnabled

    fun setisTouchOverrideEnabled(isTouchOverrideEnabled: Boolean) {
        this.isTouchOverrideEnabled = isTouchOverrideEnabled
    }

    // 仅鼠标移动模式：禁用所有屏幕触摸产生的鼠标点击事件，只保留鼠标移动
    var isMouseMoveOnlyEnabled = false
        private set

    fun toggleMouseMoveOnly() {
        isMouseMoveOnlyEnabled = !isMouseMoveOnlyEnabled
    }

    var usbDriverServiceManager: UsbDriverServiceManager? = null
    var externalDisplayManager: ExternalDisplayManager? = null
    private lateinit var targetDisplayResolver: TargetDisplayResolver

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (LanDirectRuntime.hasLaunchClaim(intent)) {
            directRoute.claim(intent, intent.getStringExtra(EXTRA_PC_UUID),
                intent.getStringExtra(EXTRA_HOST), intent.getIntExtra(EXTRA_PORT, 0))
        }
        usbAutoShareSession = UsbAutoShareSession(savedInstanceState?.getStringArrayList("usb_auto_suppressed").orEmpty())

        isChangingResolution = false
        displaySettingsCommitted = savedInstanceState?.getBoolean(STATE_DISPLAY_SETTINGS_COMMITTED, false) == true
        carriedCrownConfig = savedInstanceState?.getLongArray(STATE_CROWN_SESSION_CONFIG)
            ?.takeIf { it.size == 3 }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        UiHelper.setLocale(this)

        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
        window.decorView.setOnSystemUiVisibilityChangeListener(this)

        volumeControlStream = AudioManager.STREAM_MUSIC
        setContentView(R.layout.activity_game)
        window.decorView.findViewById<View>(android.R.id.content).isFocusable = true

        targetDisplayResolver = TargetDisplayResolver(this)
        val initialTargetDisplay = targetDisplayResolver.resolve(
            PreferenceConfiguration.isExternalDisplayEnabled(this)
        )
        prefConfig = PreferenceConfiguration.readPreferences(this, initialTargetDisplay)
        // Sync Turnip/Vulkan driver configuration before any PyroWave/Framegen probe runs.
        val initialPrefs = defaultPreferences()
        FramegenVulkanDriverManager.syncToNative(this, initialPrefs)
        syncGlobalUpscaleSettingsToNative(initialPrefs)
        val committedDisplaySettings = if (displaySettingsCommitted) DisplayReconnectSettings.capture(prefConfig) else null
        orientationManager = OrientationManager(
            this,
            prefConfig.width,
            prefConfig.height,
            prefConfig.rotableScreen,
            prefConfig.onscreenController || prefConfig.enableCrownFeatures
        ) { currentTargetDisplay }
        tombstonePrefs = getSharedPreferences("DecoderTombstone", 0)

        val globalPrefs = PreferenceManager.getDefaultSharedPreferences(this)
        isExtremeResumeEnabled = globalPrefs.getBoolean("checkbox_extreme_resume", false) &&
                isResumeStreamEnabled

        if (isResumeStreamEnabled) {
            checkNotificationPermission()
        }

        appSettingsManager = AppSettingsManager(this)
        computerUuid = intent.getStringExtra(EXTRA_PC_UUID)
        applyLastSettingsToCurrentSession()

        val customScreenMode = intent.getIntExtra(EXTRA_SCREEN_COMBINATION_MODE, -1)
        if (customScreenMode != -1) {
            prefConfig.screenCombinationMode = customScreenMode
        }
        // Launch overrides are still useful for other per-app settings. Display
        // choices saved during this session must win when its Activity reconnects.
        committedDisplaySettings?.applyTo(prefConfig)
        NativeTouchContext.INTIAL_ZONE_PIXELS = prefConfig.longPressflatRegionPixels.toFloat()
        NativeTouchContext.ENABLE_ENHANCED_TOUCH = prefConfig.enableEnhancedTouch
        NativeTouchContext.ENHANCED_TOUCH_ON_RIGHT = if (prefConfig.enhancedTouchOnWhichSide) -1 else 1
        NativeTouchContext.ENHANCED_TOUCH_ZONE_DIVIDER = prefConfig.enhanceTouchZoneDivider * 0.01f
        NativeTouchContext.POINTER_VELOCITY_FACTOR = prefConfig.pointerVelocityFactor * 0.01f

        orientationManager.setPreferredOrientation()

        if (prefConfig.stretchVideo || DisplayModeManager.shouldIgnoreInsetsForResolution(
                currentTargetDisplay,
                prefConfig.width,
                prefConfig.height,
                prefConfig.usesNativeDisplayMode
            )
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        streamView = findViewById(R.id.surfaceView)
        framegenView = findViewById(R.id.framegenView)
        framegenView.setZOrderMediaOverlay(true)
        framegenView.holder.addCallback(framegenSurfaceCallback)
        streamView.viewTreeObserver.addOnGlobalFocusChangeListener { _, _ ->
            val focused = controllerManager?.pageConfigController?.hasNavigationFocus() == true
            if (focused != crownConfigHasFocus) {
                crownConfigHasFocus = focused
                updateKeyboardInterception()
            }
        }
        streamView.setOnGenericMotionListener(this)
        streamView.setOnKeyListener(this)
        streamView.setInputCallbacks(this)
        controllerMouseHud = ControllerMouseHud(this, streamView.parent as FrameLayout)
        installStartHoldWheelOverlay(streamView.parent as FrameLayout)

        screenDs5Touchpad.attachIfEnabled(streamView.parent as FrameLayout)
        val cursorOverlayView = findViewById<CursorView>(R.id.cursorOverlay)
        panZoomHandler = PanZoomHandler(
            this,
            streamView,
            cursorOverlayView,
            mirrorStreamView = framegenView,
            onScaleEnd = ::updatePipAutoEnter
        )
        remoteImeController = RemoteImeController(
            this, streamView, panZoomHandler,
            autoShowEnabled = prefConfig.remoteImeAutoShow,
            getVirtualKeyboard = ::getOrCreateKeyboardUIController,
        )

        val backgroundTouchView = findViewById<View>(R.id.backgroundTouchView)
        backgroundTouchView.setOnTouchListener(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            requestUnbufferedDispatch(streamView)
            requestUnbufferedDispatch(backgroundTouchView)
        }

        notificationOverlayManager = NotificationOverlayManager(
            findViewById(R.id.notificationOverlay),
            findViewById(R.id.notificationContent),
            findViewById(R.id.notificationText)
        )
        controllerShortcutHintView = findViewById(R.id.controllerShortcutHint)

        micButton = findViewById(R.id.micButton)
        micButtonPositionController = micButton?.let {
            MicrophoneButtonPositionController.attach(this, it)
        }

        performanceOverlayManager = PerformanceOverlayManager(
            this,
            prefConfig,
            onJitterMonitorChanged = { enabled -> jitterMonitorManager?.setEnabled(enabled) },
            onOpenSettings = { showPerformanceOverlayMenu() }
        )
        performanceOverlayManager?.initialize()

        jitterMonitorManager = JitterMonitorManager(this, prefConfig)
        jitterMonitorManager?.initialize()

        inputCaptureProvider = InputCaptureManager.getInputCaptureProvider(
            this, this, useAbsoluteTouchpadInput = ::needsRawTouchpadCapture
        )
        streamView.captureChanged = ::onDesktopCaptureChanged

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            streamView.setOnCapturedPointerListener { _, event ->
                usbForwarding?.consumes(event.device) == true ||
                    touchInputHandler.handleMotionEvent(getMotionEventTargetView(), event)
            }
            findViewById<View>(R.id.backgroundTouchView).setOnCapturedPointerListener { _, event ->
                usbForwarding?.consumes(event.device) == true ||
                    touchInputHandler.handleMotionEvent(getMotionEventTargetView(), event)
            }
        }

        val meteredNetwork = NetHelper.isStreamNetworkMetered(this)
        if (meteredNetwork) {
            displayTransientMessage(resources.getString(R.string.conn_metered))
        }

        val wifiMgr = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        try {
            highPerfWifiLock = wifiMgr.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Moonlight High Perf Lock")
            highPerfWifiLock?.setReferenceCounted(false)
            highPerfWifiLock?.acquire()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                lowLatencyWifiLock = wifiMgr.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "Moonlight Low Latency Lock")
                lowLatencyWifiLock?.setReferenceCounted(false)
                lowLatencyWifiLock?.acquire()
            }
        } catch (e: SecurityException) {
            e.printStackTrace()
        }

        appName = intent.getStringExtra(EXTRA_APP_NAME)
        pcName = intent.getStringExtra(EXTRA_PC_NAME)
        analyticsManager = AnalyticsManager.getInstance(this)

        val appId = intent.getIntExtra(EXTRA_APP_ID, StreamConfiguration.INVALID_APP_ID)
        val appSupportsHdr = intent.getBooleanExtra(EXTRA_APP_HDR, false)
        val cmdList = intent.getStringExtra(EXTRA_APP_CMD)

        app = NvApp(appName ?: "app", appId, appSupportsHdr)
        if (cmdList != null) {
            app.setCmdList(cmdList)
        }

        if (appId != StreamConfiguration.INVALID_APP_ID && appName != null && appName != "app") {
            val cacheManager = AppCacheManager(this)
            cacheManager.saveAppInfo(intent.getStringExtra(EXTRA_PC_UUID), app)
        }

        showProgressOverlay()

        if (appId == StreamConfiguration.INVALID_APP_ID) {
            finish()
            return
        }

        val glPrefs = GlPreferences.readPreferences(this)
        MediaCodecHelper.initialize(this, glPrefs.glRenderer)

        createConnectionAndHandler(meteredNetwork)
        keyboardInputHandler = KeyboardInputHandler(this)
        keyboardInputHandler.keyboardTranslator = KeyboardTranslator()

        audioVibrationService = AudioVibrationService(this)
        audioVibrationService?.controllerHandler = controllerHandler
        bindAudioHapticsTouchArbitration()
        audioVibrationService?.detachSystemAudioHaptics = {
            audioRenderer?.detachSystemAudioHaptics() == true
        }
        audioVibrationService?.attachSystemAudioHaptics = {
            audioRenderer?.attachSystemAudioHaptics() == true
        }
        audioVibrationService?.setSettings(
            prefConfig.enableAudioVibration,
            prefConfig.audioVibrationStrength,
            prefConfig.audioVibrationMode,
            prefConfig.audioVibrationScene
        )
        appliedAudioHapticsSettings = AudioHapticsSettings(
            enabled = prefConfig.enableAudioVibration,
            strength = prefConfig.audioVibrationStrength,
            mode = prefConfig.audioVibrationMode,
            scene = prefConfig.audioVibrationScene
        )
        MoonBridge.setAudioHapticsSessionHandle(
            audioVibrationService?.nativeSessionHandle ?: 0L
        )
        MoonBridge.setAudioHapticsSceneMode(prefConfig.audioVibrationScene)
        updateAudioHapticsRuntimeEnabled(true)

        val inputManager = getSystemService(INPUT_SERVICE) as InputManager
        inputManager.registerInputDeviceListener(keyboardInputHandler.keyboardTranslator, null)
        inputManager.registerInputDeviceListener(pointerCaptureDeviceListener, null)

        touchInputHandler = TouchInputHandler(this)
        touchInputHandler.initTouchContexts(conn!!, streamView, prefConfig)

        cursorServiceManager = CursorServiceManager(
            streamView, cursorOverlayView, prefConfig, touchInputHandler.relativeTouchContextMap,
            object : CursorServiceManager.UiCallback {
                override fun runOnUi(runnable: Runnable) {
                    runOnUiThread(runnable)
                }
                override fun isActivityAlive(): Boolean {
                    return !isFinishing && !isDestroyed
                }
                override fun onLocalCursorFallback() {
                    Toast.makeText(
                        this@Game,
                        R.string.toast_local_cursor_fallback,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )

        streamView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                cursorServiceManager.syncCursorWithStream()
                if (absoluteMouseLocked) touchInputHandler.showLockedMousePosition()
            }
        }
        streamView.post { cursorServiceManager.syncCursorWithStream() }

        if (prefConfig.onscreenController) {
            virtualController = VirtualController(
                controllerHandler,
                streamView.parent as FrameLayout,
                this
            )
            refreshVirtualControllerLayout()
        }

        if (prefConfig.enableCrownFeatures) {
            initializeControllerManager()
        }

        if (prefConfig.usbDriver || prefConfig.dualSenseWirelessBridge || packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_USB_HOST)) {
            bindUsbDriverService()
        }

        if (decoderRenderer?.isAvcSupported() != true) {
            if (progressOverlay != null) {
                progressOverlay?.dismiss()
                progressOverlay = null
            }
            Dialog.displayDialog(
                this, resources.getString(R.string.conn_error_title),
                this.getString(R.string.error_h264_unsupported), true
            )
            return
        }

        streamView.holder.addCallback(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        DisplayPositionManager(
            this,
            prefConfig,
            streamView,
            mirrorView = if (::framegenView.isInitialized) framegenView else null
        ).setupDisplayPosition()

        floatBallHandler = FloatBallHandler(this, prefConfig)
        floatBallHandler.initialize()

        connectionCallbackHandler = ConnectionCallbackHandler(this)
        bindExternalDisplay()
    }

    private fun getOrCreateKeyboardUIController(): KeyboardUIController? {
        if (controllerManager != null) {
            val kUI = controllerManager?.keyboardUIController
            if (kUI != null) return kUI
        }
        if (standaloneKeyboardUI == null) {
            val keyboardContainer = findViewById<FrameLayout>(R.id.virtual_full_keyboard_container)
            if (keyboardContainer != null) {
                standaloneKeyboardUI = KeyboardUIController(keyboardContainer, createKeyboardEventListener(), this)
            }
        }
        return standaloneKeyboardUI
    }

    fun toggleVirtualKeyboard() {
        remoteImeController.toggleVirtualKeyboard()
    }

    internal fun virtualKeyboardMenuAction() = remoteImeController.virtualKeyboardMenuAction()

    // region ---- Extracted helpers to reduce duplication ----

    /** Resolve the display currently used for rendering (external or built-in). */
    val currentTargetDisplay: Display
        get() = targetDisplayResolver.currentDisplay()

    /** Resolve the StreamView coordinate space for motion callbacks that don't pass a view. */
    private fun getMotionEventTargetView(): StreamView = activeStreamView ?: streamView

    /** Re-point all absolute/relative touch contexts at [view]. */
    private fun retargetTouchContexts(view: StreamView?) {
        for (i in 0 until TouchInputHandler.TOUCH_CONTEXT_LENGTH) {
            val absCtx = touchInputHandler.absoluteTouchContextMap[i]
            if (absCtx is AbsoluteTouchContext) absCtx.setTargetView(view!!)
            val relCtx = touchInputHandler.relativeTouchContextMap[i]
            if (relCtx is RelativeTouchContext) relCtx.setTargetView(view!!)
        }
    }

    /** Wire listeners on an arbitrary StreamView (main or external). */
    private fun setupStreamViewListeners(view: StreamView) {
        view.captureChanged = ::onDesktopCaptureChanged
        view.setOnGenericMotionListener(this)
        view.setOnKeyListener(this)
        view.setInputCallbacks(this)
        view.rootView.findViewById<View>(R.id.backgroundTouchView)?.setOnTouchListener(this)
        view.holder.addCallback(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            view.setOnCapturedPointerListener { _, event ->
                usbForwarding?.consumes(event.device) == true ||
                    touchInputHandler.handleMotionEvent(getMotionEventTargetView(), event)
            }
        }
        requestUnbufferedDispatch(view)
        view.isFocusableInTouchMode = true
        view.requestFocus()
    }

    private fun requestUnbufferedDispatch(view: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val sourceFlags = InputDevice.SOURCE_CLASS_BUTTON or
                InputDevice.SOURCE_CLASS_JOYSTICK or
                InputDevice.SOURCE_CLASS_POINTER or
                InputDevice.SOURCE_CLASS_POSITION or
                InputDevice.SOURCE_CLASS_TRACKBALL
        view.requestUnbufferedDispatch(sourceFlags)
    }

    private fun prepareExternalCaptureHost() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val captureHost = findViewById<View>(R.id.backgroundTouchView)
        captureHost.isFocusable = true
        captureHost.isFocusableInTouchMode = true
        captureHost.defaultFocusHighlightEnabled = false
        captureHost.requestFocus()
    }

    private fun releaseExternalCaptureHost() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val captureHost = findViewById<View>(R.id.backgroundTouchView)
        captureHost.clearFocus()
        captureHost.isFocusable = false
        captureHost.isFocusableInTouchMode = false
        streamView.requestFocus()
    }

    /** Create the ExternalDisplayManager callback (shared by onCreate & prepareConnection). */
    private fun createExternalDisplayCallback(): ExternalDisplayManager.ExternalDisplayCallback {
        return object : ExternalDisplayManager.ExternalDisplayCallback {
            override fun onExternalDisplayConnected(display: Display) {
                if (externalCaptureProviderReady && externalStreamView != null) {
                    LimeLog.info("External display already active, preserving input capture target")
                    cursorServiceManager.setExternalDisplayActive(true)
                    setInputGrabState(grabbedInput)
                    return
                }

                LimeLog.info("External display connected, reinitializing input capture provider")
                suspendAbsoluteMouseLock()
                prepareExternalCaptureHost()
                inputCaptureProvider.disableCapture()
                inputCaptureProvider.destroy()
                inputCaptureProvider = InputCaptureManager.getInputCaptureProviderForExternalDisplay(
                    this@Game,
                    this@Game,
                    findViewById(R.id.backgroundTouchView),
                    externalStreamView,
                    useAbsoluteTouchpadInput = ::needsRawTouchpadCapture
                )
                externalCaptureProviderReady = true
                cursorServiceManager.setExternalDisplayActive(true)
            }

            override fun onExternalDisplayDisconnected() {
                externalStreamView = null
                updateControllerWindowFocus()
                externalCaptureProviderReady = false
                LimeLog.info("External display disconnected, cleared externalStreamView")
                retargetTouchContexts(this@Game.streamView)
                inputCaptureProvider.disableCapture()
                inputCaptureProvider.destroy()
                inputCaptureProvider = InputCaptureManager.getInputCaptureProvider(
                    this@Game, this@Game,
                    useAbsoluteTouchpadInput = ::needsRawTouchpadCapture
                )
                releaseExternalCaptureHost()
                setInputGrabState(grabbedInput)
                cursorServiceManager.setExternalDisplayActive(false)
            }

            override fun onTargetDisplayChanged() {
                reconcileAbsoluteMouseLock()
            }

            override fun onStreamViewReady(streamView: StreamView) {
                externalStreamView = streamView
                updateControllerWindowFocus()
                retargetTouchContexts(streamView)
                setupStreamViewListeners(streamView)
                inputCaptureProvider.disableCapture()
                inputCaptureProvider.destroy()
                inputCaptureProvider = InputCaptureManager.getInputCaptureProviderForExternalDisplay(
                    this@Game,
                    this@Game,
                    findViewById(R.id.backgroundTouchView),
                    streamView,
                    useAbsoluteTouchpadInput = ::needsRawTouchpadCapture
                )
                externalCaptureProviderReady = true
                setInputGrabState(grabbedInput)
                if (streamView.hasWindowFocus()) {
                    inputCaptureProvider.onWindowFocusChanged(true)
                }
                LimeLog.info("External display StreamView ready: ${streamView.width}x${streamView.height}")
            }

            override fun onExternalDisplayWindowFocusChanged(hasFocus: Boolean) {
                if (externalStreamView != null) {
                    if (!hasFocus && !hasWindowFocus() && ::touchInputHandler.isInitialized) {
                        touchInputHandler.releasePointerInput()
                    }
                    updateControllerWindowFocus()
                    inputCaptureProvider.onWindowFocusChanged(hasFocus)
                }
            }
        }
    }

    /** Parse the server certificate from DER bytes in the launch intent. */
    private fun parseServerCert(): X509Certificate? {
        val derCertData = intent.getByteArrayExtra(EXTRA_SERVER_CERT) ?: return null
        return try {
            CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(derCertData)) as X509Certificate
        } catch (e: CertificateException) {
            e.printStackTrace()
            null
        }
    }

    /** Show the fullscreen connecting progress overlay. */
    private fun showProgressOverlay() {
        progressOverlay = FullscreenProgressOverlay(this, app)
        val computer = ComputerDetails()
        computer.name = pcName
        computer.uuid = intent.getStringExtra(EXTRA_PC_UUID)
        progressOverlay?.computer = computer
        val reconnectBackdrop = StreamReconnectBackdrop.consume()
        reconnectBackdrop?.let { progressOverlay?.setAppPoster(it) }
        progressOverlay?.show(
            resources.getString(R.string.conn_establishing_title),
            resources.getString(R.string.conn_establishing_msg)
        )
    }

    /** Shared keyboard-event listener used by KeyboardUIController instances. */
    private fun createKeyboardEventListener(): KeyboardUIController.OnKeyboardEventListener {
        return object : KeyboardUIController.OnKeyboardEventListener {
            override fun sendKeyEvent(down: Boolean, keyCode: Short) {
                if (controllerManager?.elementController != null) {
                    controllerManager?.elementController?.sendKeyEvent(down, keyCode)
                } else {
                    keyboardEvent(down, keyCode)
                }
            }
            override fun rumbleSingleVibrator(lowFreq: Short, highFreq: Short, duration: Int) {
                controllerManager?.elementController?.rumbleSingleVibrator(lowFreq, highFreq, duration)
            }

            override fun onKeyboardVisibilityChanged(visible: Boolean) {
                controllerManager?.setVirtualElementsSuppressedByKeyboard(visible)
            }
        }
    }

    /** Refresh the on-screen controller layout after (re)creating the stream. */
    private fun refreshVirtualControllerLayout() {
        val vc = virtualController ?: return
        vc.refreshLayout()
        vc.show()
    }

    /** Whether the resume-stream preference is enabled. */
    private val isResumeStreamEnabled: Boolean
        get() = PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean("checkbox_resume_stream", false)

    private fun isExternalDisplayActive(): Boolean =
        ::targetDisplayResolver.isInitialized && targetDisplayResolver.isExternalDisplaySelected()

    private fun computeTargetContentSize(
        streamWidth: Int = prefConfig.width,
        streamHeight: Int = prefConfig.height
    ): Pair<Int, Int> {
        val screenSize = Point()
        currentTargetDisplay.getRealSize(screenSize)
        return FramegenRuntimePlanner.computeContentDisplaySize(
            streamWidth = streamWidth,
            streamHeight = streamHeight,
            screenWidth = screenSize.x,
            screenHeight = screenSize.y,
            stretchVideo = prefConfig.stretchVideo
        )
    }

    private fun isMediaCodecDolbyVisionActive(): Boolean =
        prefConfig.enableHdr && (
            HdrModePolicy.isDolbyVisionMode(prefConfig.hdrMode) ||
                decoderRenderer?.isDolbyVisionActive() == true
            )

    private fun shouldUseFramegen(prefs: SharedPreferences = defaultPreferences()): Boolean {
        if (framegenLiveDisabledInSession || isExternalDisplayActive()) {
            return false
        }
        val pyrowaveSelected = prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE
        if (pyrowaveSelected) {
            val allowed = PyrowaveFramegenPolicy.isAllowed(
                useZeroFgBackend = FramegenSettings.isZeroFgBackend(prefs),
                isExternalDisplay = false,
                isNativeVivid = PyrowaveFramegenPolicy.isNativeVividMode(prefConfig.hdrMode) ||
                    decoderRenderer?.isPyrowaveNativeVividActive() == true,
                inputFps = prefConfig.fps,
                width = prefConfig.width,
                height = prefConfig.height
            ) && PyrowaveFramegenPolicy.isHdrModeSupportedWithZeroFg(prefConfig.hdrMode)
            if (!allowed) {
                return false
            }
            return FramegenRuntimePlanner.shouldUse(
                prefs,
                prefConfig.width,
                prefConfig.height,
                prefConfig.fps,
                inputHdrEnabled = framegenInputHdrEnabled
            )
        }
        if (FramegenRuntimePlanner.shouldUse(
                prefs,
                prefConfig.width,
                prefConfig.height,
                prefConfig.fps,
                inputHdrEnabled = framegenInputHdrEnabled
            )
        ) {
            return true
        }
        if (isMediaCodecDolbyVisionActive()) {
            return false
        }
        val (contentW, contentH) = computeTargetContentSize()
        return FramegenRuntimePlanner.shouldUsePureUpscale(
            prefs,
            prefConfig.width,
            prefConfig.height,
            contentW,
            contentH
        )
    }

    private fun maxDisplayRefreshRateFps(): Int {
        val maxHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager?.defaultDisplay
            }
            activeDisplay?.supportedModes
                ?.maxOfOrNull { it.refreshRate }
                ?.toInt()
                ?: desiredRefreshRate.toInt()
        } else {
            desiredRefreshRate.toInt()
        }
        return maxHz.coerceIn(60, FramegenSettings.MAX_PRESENTATION_FPS)
    }

    private fun framegenPresentationFps(prefs: SharedPreferences = defaultPreferences()): Int =
        FramegenRuntimePlanner.presentationFps(prefs, prefConfig.fps, maxDisplayRefreshRateFps())

    private fun defaultPreferences(): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(this)

    /** Selects one profile for each newly created connection and keeps it stable until reconnect. */
    private fun resolveActiveBitrateProfile(meteredNetwork: Boolean) {
        if (normalBitrateForActiveSession == 0) {
            // With dual bitrate on, both profiles are global and every save path already
            // persisted under its own key. Per-app launch overrides and committed session
            // values therefore must not be replayed into the normal profile here.
            normalBitrateForActiveSession = if (prefConfig.enableMeteredBitrate) {
                defaultPreferences().getInt(
                    PreferenceConfiguration.BITRATE_PREF_STRING,
                    prefConfig.bitrate
                ).takeIf { it > 0 } ?: prefConfig.bitrate
            } else {
                prefConfig.bitrate
            }
        }

        activeBitrateProfile = BitrateProfileResolver.resolve(
            prefConfig.enableMeteredBitrate,
            meteredNetwork
        )
        when (activeBitrateProfile) {
            BitrateProfile.NORMAL -> {
                prefConfig.bitrate = normalBitrateForActiveSession
                prefConfig.bitratePreferenceKey = PreferenceConfiguration.BITRATE_PREF_STRING
            }
            BitrateProfile.METERED -> {
                prefConfig.bitrate = prefConfig.meteredBitrate
                prefConfig.bitratePreferenceKey = PreferenceConfiguration.METERED_BITRATE_PREF_STRING
            }
        }
        LimeLog.info(
            "Active bitrate profile: $activeBitrateProfile, bitrate=${prefConfig.bitrate}"
        )
    }

    fun activeBitratePreferenceKey(): String {
        return when (activeBitrateProfile) {
            BitrateProfile.NORMAL -> PreferenceConfiguration.BITRATE_PREF_STRING
            BitrateProfile.METERED -> PreferenceConfiguration.METERED_BITRATE_PREF_STRING
        }
    }

    fun saveBitrateForActiveProfile(bitrateKbps: Int) {
        val bitrate = bitrateKbps.coerceIn(500, 800_000)
        updateActiveBitrateInMemory(bitrate)
        defaultPreferences().edit { putInt(activeBitratePreferenceKey(), bitrate) }
    }

    internal fun updateActiveBitrateInMemory(bitrateKbps: Int) {
        val bitrate = bitrateKbps.coerceIn(500, 800_000)
        prefConfig.bitrate = bitrate
        when (activeBitrateProfile) {
            BitrateProfile.NORMAL -> normalBitrateForActiveSession = bitrate
            BitrateProfile.METERED -> prefConfig.meteredBitrate = bitrate
        }
        prefConfig.bitratePreferenceKey = activeBitratePreferenceKey()
    }

    /**
     * Parse intent extras, build stream config, create NvConnection + ControllerHandler.
     * Shared by [onCreate] (first launch) and [prepareConnection] (resume reconnect).
     * Output preparation may fall back before Native/HDR/refresh-rate decisions are made.
     * Call [bindExternalDisplay] only after the connection and touch contexts are ready.
     */
    private fun createConnectionAndHandler(meteredNetwork: Boolean) {
        resolveActiveBitrateProfile(meteredNetwork)
        controllerMouseHud.resetForNewStream()
        usbForwarding?.close()
        usbForwarding = null
        framegenEnabledToastShown = false
        pyrowaveFallbackDialogShown = false
        if (::controllerHandler.isInitialized) {
            audioVibrationService?.controllerHandler = null
            controllerHandler.destroy()
        }
        val host = intent.getStringExtra(EXTRA_HOST) ?: ""
        val port = intent.getIntExtra(EXTRA_PORT, NvHTTP.DEFAULT_HTTP_PORT)
        val httpsPort = intent.getIntExtra(EXTRA_HTTPS_PORT, 0)
        val uniqueId = intent.getStringExtra(EXTRA_UNIQUEID) ?: ""
        val pairName = intent.getStringExtra(EXTRA_PAIR_NAME) ?: ""
        val pcUseVdd = if (intent.hasExtra(EXTRA_PC_USEVDD)) {
            intent.getBooleanExtra(EXTRA_PC_USEVDD, false)
        } else {
            null
        }
        val displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME)
        val forceResumeCurrentSession = intent.getBooleanExtra(EXTRA_FORCE_RESUME_CURRENT_SESSION, false)
        val forceLaunchCurrentSession = intent.getBooleanExtra(EXTRA_FORCE_LAUNCH_CURRENT_APP, false)
        val hostRestartFailed = intent.getBooleanExtra(EXTRA_HOST_RESTART_FAILED, false)
        val serverCert = parseServerCert()

        // These flags describe only the first connection after a host restart.
        if (forceLaunchCurrentSession) intent.removeExtra(EXTRA_FORCE_LAUNCH_CURRENT_APP)
        if (hostRestartFailed) intent.removeExtra(EXTRA_HOST_RESTART_FAILED)

        prepareExternalDisplay()
        if (prefConfig.isNativeResolution) {
            DisplayChoiceLists.nativeSize(this, currentTargetDisplay)?.let { (width, height) ->
                prefConfig.width = if (prefConfig.reverseResolution) height else width
                prefConfig.height = if (prefConfig.reverseResolution) width else height
            }
        }
        val streamConfigResult = buildStreamConfiguration(
            host, port, httpsPort, uniqueId, pairName, pcUseVdd, serverCert, displayName, meteredNetwork
        )
        val config = streamConfigResult.config

        // Keep connection callbacks localized on API 22-32 where setLocale() updates
        // the Activity resources without changing the process application context.
        val connectionContext = applicationContext.createConfigurationContext(Configuration(resources.configuration))
        conn = NvConnection(
            connectionContext,
            ComputerDetails.AddressTuple(host, port),
            httpsPort, uniqueId, pairName, config, PlatformBinding.getCryptoProvider(this), serverCert,
            currentTargetDisplay, displayName,
            forceResumeCurrentSession = forceResumeCurrentSession,
            forceLaunchCurrentSession = forceLaunchCurrentSession,
            hostRestartFailed = hostRestartFailed,
            resumeIfRunning = intent.getBooleanExtra(EXTRA_RESUME_IF_RUNNING, false),
            sdr8RetryAppId = intent.getIntExtra(EXTRA_SDR8_RETRY_APP_ID, StreamConfiguration.INVALID_APP_ID),
            sdr8RetryInstance = intent.getLongExtra(EXTRA_SDR8_RETRY_INSTANCE, 0L)
        )
        val connection = conn!!
        if (::streamConnectionListener.isInitialized) {
            MoonBridge.detachConnectionListener(streamConnectionListener)
        }
        // Bind lifecycle callbacks to their originating connection before they reach
        // the UI queue. A previous startup or network probe can outlive a reconnect.
        streamConnectionListener = StreamConnectionListenerAdapter(
            connection = connection,
            delegate = this,
            postToUi = { action -> runOnUiThread(action) },
            isCurrent = ::isCurrentStream,
        )
        orientationManager.connection = connection
        controllerHandler = ControllerHandler(
            this,
            conn!!,
            this,
            prefConfig,
            onTogglePerformanceOverlay = ::togglePerformanceOverlay,
            onExitStream = ::exitStreamFromDriverShortcut,
            onStartWheelAction = ::runStartWheelAction,
            onControllerMouseMode = ::showControllerMouseModeFeedback
        )
        updateControllerWindowFocus()
        virtualController?.rebindControllerHandler(controllerHandler)
        if (crownInputDialog?.isShowing == true) controllerHandler.onExternalGameMenuOpened()
        // Re-arm the persisted gyro assistant; a physical gamepad that shows up later
        // re-runs this path once it claims controller 0.
        controllerHandler.onSensorsReenabled()
    }

    /**
     * Create the output window and settle any fallback before building the connection.
     * Leave callbacks detached: Presentation.onCreate() can run synchronously in initialize().
     */
    private fun prepareExternalDisplay() {
        externalDisplayManager?.cleanup()
        externalStreamView = null
        externalCaptureProviderReady = false
        val manager = ExternalDisplayManager(this, prefConfig, targetDisplayResolver)
        externalDisplayManager = manager
        // Input and Surface callbacks need the new connection and touch contexts first.
        manager.initialize()
        externalStreamView = manager.getStreamView()
    }

    /** Bind the settled output after connection, touch contexts and callback handlers exist. */
    private fun bindExternalDisplay() {
        val manager = externalDisplayManager ?: return
        val callback = createExternalDisplayCallback()
        manager.callback = callback
        if (manager.isUsingExternalDisplay()) {
            callback.onExternalDisplayConnected(manager.getTargetDisplay())
            externalStreamView?.let(callback::onStreamViewReady)
        } else {
            callback.onExternalDisplayDisconnected()
        }
    }

    /** Bind or re-bind the USB driver service with the current controllerHandler. */
    private fun bindUsbDriverService() {
        usbDriverServiceManager?.stopAndUnbind()
        usbDriverServiceManager = UsbDriverServiceManager(this, this)
        usbDriverServiceManager?.controllerHandler = controllerHandler
        usbDriverServiceManager?.bind()
    }

    private fun exitStreamFromDriverShortcut() {
        UsbDriverExitCoordinator.exit(
            isFinishing = isFinishing,
            releaseUsb = { usbDriverServiceManager?.stopAndUnbind() },
            finishActivity = ::finish
        )
    }

    // endregion

    @SuppressLint("InlinedApi")
    private fun buildStreamConfiguration(
        host: String?, port: Int, httpsPort: Int,
        uniqueId: String?, pairName: String?,
        pcUseVdd: Boolean?, serverCert: X509Certificate?,
        displayName: String?, meteredNetwork: Boolean
    ): StreamConfigResult {
        val glPrefs = GlPreferences.readPreferences(this)
        val forcePyrowave =
            prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE
        // PyroWave consumes HDR10+/Dolby Vision frame metadata in its Vulkan
        // presentation shader. Vivid is offered only when the native Vulkan
        // extension is available; no dynamic format is reduced to its static
        // base layer.
        val pyrowaveSelected = forcePyrowave
        val useZeroFgBackend = FramegenSettings.isZeroFgBackend(defaultPreferences())
        val framegenRequestedByPreference = FramegenRuntimePlanner.shouldUse(
            defaultPreferences(),
            prefConfig.width,
            prefConfig.height,
            prefConfig.fps,
        )
        if (pyrowaveSelected && framegenRequestedByPreference) {
            val allowed = PyrowaveFramegenPolicy.shouldRequestFramegen(
                framegenRequestedByPreference = true,
                pyrowaveSelected = true,
                isExternalDisplay = isExternalDisplayActive(),
                useZeroFgBackend = useZeroFgBackend,
                hdrMode = prefConfig.hdrMode,
                inputFps = prefConfig.fps,
                width = prefConfig.width,
                height = prefConfig.height
            )
            if (allowed) {
                LimeLog.info("PyroWave selected: enabling in-device ZeroFG frame generation")
            } else {
                LimeLog.info("PyroWave selected: frame generation is disabled for this stream")
            }
        }
        val displayHdrMode = if (pyrowaveSelected) HdrModePolicy.toProtocolMode(prefConfig.hdrMode) else prefConfig.hdrMode
        val retryingSdr8 = intent.hasExtra(EXTRA_SDR8_RETRY_APP_ID)
        val allowHdr = prefConfig.enableHdr && !retryingSdr8
        val acceptableHdrTypes = if (allowHdr &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            when (displayHdrMode) {
                MoonBridge.HDR_MODE_HLG ->
                    intArrayOf(Display.HdrCapabilities.HDR_TYPE_HLG)
                MoonBridge.HDR_MODE_HDR10_PLUS ->
                    intArrayOf(Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS)
                MoonBridge.HDR_MODE_DOLBY_VISION ->
                    intArrayOf(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
                MoonBridge.HDR_MODE_DOLBY_VISION_84 ->
                    intArrayOf(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
                MoonBridge.HDR_MODE_HDR10 -> intArrayOf(
                    // A mode advertising HDR10+ can also present the static HDR10 base layer.
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS,
                    Display.HdrCapabilities.HDR_TYPE_HDR10,
                )
                else -> IntArray(0)
            }
        } else {
            IntArray(0)
        }
        val displayModeSelection = selectDisplayModeForRendering(acceptableHdrTypes)
        val hdrTypeSupport = HdrCapabilityHelper.getHdrTypeSupport(
            currentTargetDisplay,
            displayModeSelection.selectedModeId,
        )

        var willStreamHdr = false
        if (allowHdr) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                willStreamHdr = when (displayHdrMode) {
                    MoonBridge.HDR_MODE_HLG -> hdrTypeSupport.hasHlg
                    MoonBridge.HDR_MODE_HDR10_PLUS -> hdrTypeSupport.hasHdr10Plus
                    MoonBridge.HDR_MODE_DOLBY_VISION -> hdrTypeSupport.hasDolbyVision
                    MoonBridge.HDR_MODE_DOLBY_VISION_84 -> hdrTypeSupport.hasDolbyVision
                    MoonBridge.HDR_MODE_HDR10 -> hdrTypeSupport.hasHdr10 || hdrTypeSupport.hasHdr10Plus
                    else -> false
                }
                if (!willStreamHdr) {
                    val requiredType = when (displayHdrMode) {
                        MoonBridge.HDR_MODE_HLG -> "HLG"
                        MoonBridge.HDR_MODE_HDR10_PLUS -> "HDR10+"
                        MoonBridge.HDR_MODE_DOLBY_VISION -> "Dolby Vision"
                        MoonBridge.HDR_MODE_DOLBY_VISION_84 -> "Dolby Vision (HLG)"
                        MoonBridge.HDR_MODE_HDR10 -> "HDR10"
                        else -> "HDR"
                    }
                    Toast.makeText(this, this.getString(R.string.error_display_hdr_format, requiredType), Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(this, this.getString(R.string.error_hdr_android_version), Toast.LENGTH_LONG).show()
            }
        }

        // HDR10+ metadata cannot survive the ImageReader/frame-generation path yet. Keep that
        // path on static HDR10 until frame generation explicitly supports dynamic metadata.
        val framegenRequested = PyrowaveFramegenPolicy.shouldRequestFramegen(
            framegenRequestedByPreference = framegenRequestedByPreference,
            pyrowaveSelected = pyrowaveSelected,
            isExternalDisplay = isExternalDisplayActive(),
            useZeroFgBackend = useZeroFgBackend,
            hdrMode = prefConfig.hdrMode,
            inputFps = prefConfig.fps,
            width = prefConfig.width,
            height = prefConfig.height
        )
        val hdr10PlusRequested = !pyrowaveSelected && HdrModePolicy.shouldRequestHdr10Plus(
            hdrEnabled = willStreamHdr,
            hdrMode = prefConfig.hdrMode,
            displaySupportsHdr10Plus = hdrTypeSupport.hasHdr10Plus,
            framegenRequested = framegenRequested,
        )
        if (willStreamHdr &&
            prefConfig.hdrMode == MoonBridge.HDR_MODE_HDR10_PLUS &&
            hdrTypeSupport.hasHdr10Plus &&
            framegenRequested
        ) {
            LimeLog.info("HDR10+ disabled while frame generation is enabled; using static HDR10")
        }

        // Dolby Vision needs the device's native decode path on top of the
        // display capability: video/dolby-vision + DvheSt at this resolution.
        val dolbyVisionProbe = DolbyVisionCapabilityProbe(
            prefConfig.width,
            prefConfig.height,
            prefConfig.fps,
        ).probe()
        val dolbyVisionRequested = !pyrowaveSelected && HdrModePolicy.shouldRequestDolbyVision(
            hdrEnabled = willStreamHdr,
            hdrMode = prefConfig.hdrMode,
            displaySupportsDolbyVision = hdrTypeSupport.hasDolbyVision,
            decoderSupportsDolbyVision = dolbyVisionProbe.decoderAvailable,
            framegenRequested = framegenRequested,
        )
        if (willStreamHdr && !pyrowaveSelected &&
            HdrModePolicy.isDolbyVisionMode(prefConfig.hdrMode) &&
            !dolbyVisionRequested
        ) {
            LimeLog.info(
                "Dolby Vision unavailable (display=${hdrTypeSupport.hasDolbyVision}, " +
                    "decoder=${dolbyVisionProbe.decoderAvailable}, " +
                    "framegen=$framegenRequested); falling back to static HDR10"
            )
        }

        if (decoderRenderer == null) {
            // The failure callback can run after this renderer has been
            // discarded during a reconnect. Keep its identity so a stale
            // PyroWave worker cannot terminate the next connection.
            var rendererForFailure: MediaCodecDecoderRenderer? = null
            val newRenderer = MediaCodecDecoderRenderer(
                this, prefConfig,
                {
                    if (decoderRenderer === rendererForFailure) {
                        onActiveRendererFailure()
                    } else {
                        // A discarded renderer's callback must not count toward the
                        // active renderer's crash accounting or report state.
                        LimeLog.info("Ignoring stale renderer crash callback")
                    }
                },
                tombstonePrefs.getInt("CrashCount", 0),
                meteredNetwork,
                willStreamHdr,
                hdr10PlusRequested,
                glPrefs.glRenderer,
                this,
                { reason ->
                    if (decoderRenderer !== rendererForFailure) {
                        LimeLog.info("Ignoring stale PyroWave failure: $reason")
                    } else {
                        LimeLog.severe("PyroWave decoder session failed: $reason")
                        onActiveRendererFailure()
                    }
                }
            )
            rendererForFailure = newRenderer
            decoderRenderer = newRenderer
            receivedFirstVideoFrame = false
            // 首帧解码到达时立刻隐藏 loading overlay，无缝切到真实画面
            decoderRenderer?.firstFrameCallback = {
                receivedFirstVideoFrame = true
                val outputSize = newRenderer.decodedOutputSize()
                runOnUiThread {
                    if (decoderRenderer !== newRenderer || destroying || isFinishing) return@runOnUiThread
                    if (!isApplyingDisplaySettings && prefConfig.resolutionScale == 100 && outputSize != null) {
                        // A fallback reconnect may encode 720p from an unchanged 4K desktop.
                        // Keep stream choices tied to decoded output, not that desktop notice.
                        prefConfig.width = outputSize.first
                        prefConfig.height = outputSize.second
                        conn?.applyResolutionLocally(outputSize.first, outputSize.second)
                        updateStreamViewSize(outputSize.first, outputSize.second)
                    }
                    // OnFrameRenderedListener 触发时 SurfaceFlinger 还要等几个 vsync 才把帧真正合成上屏，
                    // 此时立即 GONE overlay 仍会暴露空缝；延迟 ~3 帧让 SurfaceView 上的视频稳定再隐藏。
                    streamView.postDelayed({
                        progressOverlay?.dismiss()
                        progressOverlay = null
                    }, 48)
                }
            }
        }

        val hevcHdrSupported = when {
            // DV 8.4 rides an HLG base layer: only Main10 decode support is
            // required, exactly like the plain HLG selection.
            prefConfig.hdrMode == MoonBridge.HDR_MODE_HLG ||
                prefConfig.hdrMode == MoonBridge.HDR_MODE_DOLBY_VISION_84 ->
                decoderRenderer?.isHevcMain10Supported() == true
            hdr10PlusRequested ->
                decoderRenderer?.isHevcHdr10PlusEligible() == true
            else -> decoderRenderer?.isHevcMain10Hdr10Supported() == true
        }
        val av1HdrSupported = when {
            prefConfig.hdrMode == MoonBridge.HDR_MODE_HLG ||
                prefConfig.hdrMode == MoonBridge.HDR_MODE_DOLBY_VISION_84 ->
                decoderRenderer?.isAv1Main10Supported() == true
            hdr10PlusRequested ->
                decoderRenderer?.isAv1Hdr10PlusEligible() == true
            else -> decoderRenderer?.isAv1Main10Hdr10Supported() == true
        }
        // PyroWave dynamic selections require the Vulkan presentation path.
        // The negotiated dynamic metadata format is carried separately from
        // the PQ/HLG base transfer and validated again after ANNOUNCE.
        val pyrowaveRequestedHdrMode = HdrModePolicy.toProtocolMode(prefConfig.hdrMode)
        val pyrowaveHdrRequestedByUser =
            willStreamHdr && prefConfig.hdrMode != MoonBridge.HDR_MODE_SDR
        // This is only the cheap policy gate. Full Vulkan/Surface capability
        // validation is intentionally deferred until the connection worker.
        val pyrowaveHdrCapable = PyrowaveFramegenPolicy.shouldEnablePyrowaveHdr(
            willStreamHdr = willStreamHdr,
            pyrowaveSelected = pyrowaveSelected,
            pyrowaveRequestedHdrMode = pyrowaveRequestedHdrMode,
            framegenRequested = framegenRequested,
            preferredColorSpaceIsRec709 = decoderRenderer?.getPreferredColorSpace() == MoonBridge.COLORSPACE_REC_709,
            useZeroFgBackend = useZeroFgBackend
        )
        val selectedCodecSupportsHdr = when (prefConfig.videoFormat) {
            PreferenceConfiguration.FormatOption.FORCE_HEVC -> hevcHdrSupported
            PreferenceConfiguration.FormatOption.FORCE_AV1 -> av1HdrSupported
            PreferenceConfiguration.FormatOption.FORCE_H264 -> false
            PreferenceConfiguration.FormatOption.FORCE_PYROWAVE -> pyrowaveHdrCapable
            PreferenceConfiguration.FormatOption.AUTO -> hevcHdrSupported || av1HdrSupported
        }
        if (willStreamHdr && !selectedCodecSupportsHdr && !pyrowaveHdrCapable && !pyrowaveSelected) {
            willStreamHdr = false
            val requiredProfile = when (prefConfig.hdrMode) {
                MoonBridge.HDR_MODE_HLG, MoonBridge.HDR_MODE_DOLBY_VISION_84 -> "Main10/HLG"
                MoonBridge.HDR_MODE_HDR10_PLUS -> if (hdr10PlusRequested) "HDR10+" else "HDR10"
                else -> "HDR10"
            }
            Toast.makeText(this, this.getString(R.string.error_decoder_profile, requiredProfile), Toast.LENGTH_LONG).show()
        }
        if (willStreamHdr && pyrowaveSelected && !pyrowaveHdrCapable) {
            LimeLog.warning("PyroWave was explicitly selected but the requested HDR contract is unavailable")
        }

        // The renderer is constructed before this final decoder gate so that common-c can
        // query capabilities later. Clear a speculative HDR10+ request before that happens
        // when display/decoder negotiation ultimately falls back to SDR.
        decoderRenderer?.setStreamHdrRequested(willStreamHdr)
        decoderRenderer?.setHdr10PlusRequested(willStreamHdr && hdr10PlusRequested)
        if (pyrowaveSelected) {
            val reportedPeak = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                currentTargetDisplay.hdrCapabilities.desiredMaxLuminance
            } else 0f
            decoderRenderer?.setPyrowaveTargetPeak(
                if (prefConfig.hdrBrightnessOverride) prefConfig.hdrPeakBrightnessNits.toFloat()
                else if (reportedPeak.isFinite() && reportedPeak in 1f..10000f) reportedPeak
                else 500f,
            )
        }

        if (prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_HEVC && decoderRenderer?.isHevcSupported() != true) {
            Toast.makeText(this, this.getString(R.string.error_no_hevc_decoder), Toast.LENGTH_LONG).show()
        }
        if (prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_AV1 && decoderRenderer?.isAv1Supported() != true) {
            Toast.makeText(this, this.getString(R.string.error_no_av1_decoder), Toast.LENGTH_LONG).show()
        }

        requestSdr10 = prefConfig.enable10BitEncoding && !willStreamHdr && prefConfig.videoFormat.supportsSdr10 &&
            !retryingSdr8
        var supportedVideoFormats = MoonBridge.VIDEO_FORMAT_H264
        // PyroWave is opt-in. Auto mode must keep the legacy codec negotiation
        // unchanged; only the explicit codec selection below adds this format.
        // The device-specific Vulkan/Surface probe is deferred to NvConnection's
        // worker after the Surface exists; a failed preflight removes this
        // candidate before ANNOUNCE, leaving legacy codec negotiation unchanged.
        val pyrowaveRenderer = decoderRenderer
        val pyrowaveHdrMode = if (willStreamHdr) pyrowaveRequestedHdrMode else 0
        val pyrowaveHdr = willStreamHdr &&
            pyrowaveHdrMode != 0 &&
            (!framegenRequested || useZeroFgBackend)
        if (pyrowaveSelected &&
            pyrowaveRenderer != null &&
            (!willStreamHdr || pyrowaveHdr) &&
            (!pyrowaveHdrRequestedByUser || pyrowaveHdr) &&
            pyrowaveRenderer.getPreferredColorSpace() == MoonBridge.COLORSPACE_REC_709
        ) {
            supportedVideoFormats = supportedVideoFormats or MoonBridge.VIDEO_FORMAT_PYROWAVE
        }
        if (decoderRenderer?.isHevcSupported() == true) {
            supportedVideoFormats = supportedVideoFormats or MoonBridge.VIDEO_FORMAT_H265
            if ((willStreamHdr && hevcHdrSupported) || (requestSdr10 && decoderRenderer?.isHevcMain10Supported() == true)) {
                supportedVideoFormats = supportedVideoFormats or MoonBridge.VIDEO_FORMAT_H265_MAIN10
            }
        }
        if (decoderRenderer?.isAv1Supported() == true) {
            supportedVideoFormats = supportedVideoFormats or MoonBridge.VIDEO_FORMAT_AV1_MAIN8
            if ((willStreamHdr && av1HdrSupported) || (requestSdr10 && decoderRenderer?.isAv1Main10Supported() == true)) {
                supportedVideoFormats = supportedVideoFormats or MoonBridge.VIDEO_FORMAT_AV1_MAIN10
            }
        }

        // Request PyroWave explicitly. common-c retains its H.264 compatibility
        // fallback when initial capability negotiation cannot select PyroWave;
        // the connected session reports the actual codec through a dialog.
        if (pyrowaveSelected) {
            supportedVideoFormats = MoonBridge.VIDEO_FORMAT_PYROWAVE
        }

        if (dolbyVisionRequested && decoderRenderer?.isHevcSupported() == true) {
            // Dolby Vision 8.1 rides an HEVC Main10 base layer only. Offering
            // AV1/H.264 alongside lets the host pick a codec the RPU cannot
            // follow, which would downgrade DV to plain HDR10 at negotiation.
            supportedVideoFormats = MoonBridge.VIDEO_FORMAT_H265 or MoonBridge.VIDEO_FORMAT_H265_MAIN10
            if (prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_AV1 ||
                prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_H264
            ) {
                Toast.makeText(this, this.getString(R.string.error_dolby_requires_hevc), Toast.LENGTH_LONG).show()
            }
            LimeLog.info("Dolby Vision requested: restricting codec mask to HEVC")
        }

        var gamepadMask = ControllerHandler.getAttachedControllerMask(this).toInt()
        if (!prefConfig.multiController) {
            gamepadMask = 1
        }
        if (prefConfig.onscreenController) {
            gamepadMask = gamepadMask or 1
        }

        val displayRefreshRate = applyDisplayModeForRendering(displayModeSelection)
        LimeLog.info("Display refresh rate: $displayRefreshRate Hz")

        performanceOverlayManager?.setActualDisplayRefreshRate(displayRefreshRate)

        val clientRefreshRateX100 = (displayRefreshRate * 100).roundToInt()

        val roundedRefreshRate = displayRefreshRate.roundToInt()
        var chosenFrameRate = prefConfig.fps
        if (prefConfig.framePacing == PreferenceConfiguration.FRAME_PACING_CAP_FPS) {
            if (prefConfig.fps >= roundedRefreshRate) {
                if (prefConfig.fps > roundedRefreshRate + 3) {
                    prefConfig.framePacing = PreferenceConfiguration.FRAME_PACING_BALANCED
                    LimeLog.info("Using drop mode for FPS > Hz")
                } else if (roundedRefreshRate <= 49) {
                    prefConfig.framePacing = PreferenceConfiguration.FRAME_PACING_BALANCED
                    LimeLog.info("Bogus refresh rate: $roundedRefreshRate")
                } else {
                    chosenFrameRate = roundedRefreshRate - 1
                    LimeLog.info("Adjusting FPS target for screen to $chosenFrameRate")
                }
            }
        }

        negotiatedHdrEnabled = willStreamHdr && prefConfig.hdrMode != MoonBridge.HDR_MODE_SDR
        framegenInputHdrEnabled = negotiatedHdrEnabled
        dolbyVisionRequestedForSession = willStreamHdr && dolbyVisionRequested

        val waveformController = WaveformHapticsDevices.hasEligibleController(
            this, prefConfig.allowExperimentalHaptics, prefConfig.dualSenseDirectBluetooth)
        val requestAuthoredPcm = prefConfig.hostGamepadSelection.requestsAuthoredPcm(waveformController,
            prefConfig.gameRumbleMode != com.limelight.binding.input.haptics.GameRumbleMode.DEVICE)
        LimeLog.info("Authored haptics session: candidate=$waveformController " +
            "host=${prefConfig.hostGamepadSelection} experimental=${prefConfig.allowExperimentalHaptics} " +
            "systemBluetooth=${prefConfig.dualSenseDirectBluetooth} requested=$requestAuthoredPcm")
        val hostGamepad = prefConfig.hostGamepadSelection.resolve(prefConfig.screenDs5Touchpad, waveformController)
        val hapticsSession = prefConfig.ds5SimulationMode.sessionOptions(requestAuthoredPcm,
            prefConfig.controlOnly, prefConfig.hostGamepadSelection)
        val config = StreamConfiguration.Builder()
            .setResolution(prefConfig.width, prefConfig.height)
            .setLaunchRefreshRate(prefConfig.fps)
            .setRefreshRate(chosenFrameRate)
            .setApp(app)
            .setBitrate(prefConfig.bitrate)
            .setFecPercentage(prefConfig.fecPercentage)
            .setResolutionScale(prefConfig.resolutionScale)
            .setEnableSops(prefConfig.enableSops)
            .enableLocalAudioPlayback(prefConfig.playHostAudio)
            .setMaxPacketSize(1392)
            .setRemoteConfiguration(StreamConfiguration.STREAM_CFG_AUTO)
            .setSupportedVideoFormats(supportedVideoFormats)
            .setRequestSdr10(requestSdr10)
            .setAttachedGamepadMask(gamepadMask)
            .setClientRefreshRateX100(clientRefreshRateX100)
            .setAudioConfiguration(prefConfig.audioConfiguration)
            // When the user has disabled audio passthrough, force-negotiate Opus
            // so the host sends a decoded stream that AndroidAudioRenderer can play
            // — bypasses both PcmPassthroughRenderer and Ac3PassthroughRenderer.
            .setAudioCodec(if (prefConfig.enableAudioPassthrough) prefConfig.audioCodec else MoonBridge.AUDIO_CODEC_OPUS)
            .setAudioBitrate(prefConfig.audioCodecBitrate)
            .setAuthoredPcmHaptics(hapticsSession.nativePcm)
            .setAuthoredIrHaptics(hapticsSession.authoredIr)
            .setHostGamepad(hostGamepad)
            .setColorSpace(decoderRenderer?.getPreferredColorSpace() ?: 0)
            .setColorRange(
                decoderRenderer?.getPreferredColorRange()
                    ?: ColorRangePolicy.fromPreference(prefConfig.fullRange)
            )
            .setHdrMode(
                if (willStreamHdr) {
                    prefConfig.hdrMode
                } else {
                    MoonBridge.HDR_MODE_SDR
                }
            )
            .setHdrBrightnessOverride(
                willStreamHdr && prefConfig.hdrBrightnessOverride,
                prefConfig.hdrPeakBrightnessNits
            )
            .apply {
                // Sunshine dynamic HDR negotiation, opt-in only when a dynamic
                // format is actually selected: a Dolby Vision request reports
                // just the DV bit so the host's fallback chain lands on plain
                // HDR10, and an HDR10+ request reports the HDR10+ bit. Every
                // other selection keeps the legacy no-attribute behavior.
                // The host negotiates 8.4 only for an 8.4-only report riding an
                // HLG request, so the HLG-profile selection reports only that bit.
                // willStreamHdr is re-checked because decoder validation above
                // can clear it after these request flags were computed.
                if (willStreamHdr && pyrowaveSelected) {
                    setDynamicHdrNegotiation(
                        com.limelight.nvstream.PyrowaveDynamicHdrPolicy.capsForSelection(prefConfig.hdrMode),
                        dolbyVisionDirectSurface = false,
                        preference = com.limelight.nvstream.PyrowaveDynamicHdrPolicy.preferenceForSelection(prefConfig.hdrMode),
                    )
                } else if (willStreamHdr && dolbyVisionRequested && HdrModePolicy.isDolbyVisionHlgMode(prefConfig.hdrMode)) {
                    setDynamicHdrNegotiation(
                        MoonBridge.DYNAMIC_HDR_CAPS_DOLBY_VISION_84,
                        dolbyVisionDirectSurface = true,
                        preference = MoonBridge.DYNAMIC_HDR_PREFERENCE_DOLBY_VISION,
                    )
                } else if (willStreamHdr && dolbyVisionRequested) {
                    setDynamicHdrNegotiation(
                        MoonBridge.DYNAMIC_HDR_CAPS_DOLBY_VISION_81,
                        dolbyVisionDirectSurface = true,
                        preference = MoonBridge.DYNAMIC_HDR_PREFERENCE_DOLBY_VISION,
                    )
                } else if (willStreamHdr && hdr10PlusRequested) {
                    setDynamicHdrNegotiation(
                        MoonBridge.DYNAMIC_HDR_CAPS_HDR10_PLUS,
                        dolbyVisionDirectSurface = false,
                        preference = MoonBridge.DYNAMIC_HDR_PREFERENCE_HDR10_PLUS,
                    )
                }
            }
            .setPersistGamepadsAfterDisconnect(!prefConfig.multiController)
            .setUseVdd(pcUseVdd)
            .setTouchKeyboard(prefConfig.touchKeyboardAutoInvoke)
            .setEnableMic(prefConfig.enableMic)
            .setControlOnly(prefConfig.controlOnly)
            .setCustomScreenMode(prefConfig.screenCombinationMode)
            .build()

        LimeLog.info(
            "Stream config: hdr=$willStreamHdr hdrMode=${prefConfig.hdrMode} " +
                "protocolHdrMode=${config.hdrMode} " +
                "colorspace=${ColorRangePolicy.colorSpaceName(config.colorSpace)} " +
                "range=${if (ColorRangePolicy.isFullRange(config.colorRange)) "full" else "limited"} " +
                "requestedBitDepth=${if (config.requestSdr10 || config.hdrMode != MoonBridge.HDR_MODE_SDR) 10 else 8} " +
                "videoFormats=0x${config.supportedVideoFormats.toString(16)}"
        )

        return StreamConfigResult(config, displayRefreshRate, clientRefreshRateX100)
    }

    private class StreamConfigResult(
        val config: StreamConfiguration,
        val displayRefreshRate: Float,
        val clientRefreshRateX100: Int
    )

    /**
     * Shared terminal path for the active renderer's fatal failure callbacks
     * (codec crash and PyroWave session failure): count the crash, mark it
     * reported, and end the stream through the standard failure dialog instead
     * of crashing the process. Callers must verify the failing renderer is
     * still the active one so a discarded renderer cannot pollute the new
     * connection's accounting.
     */
    private fun onActiveRendererFailure() {
        tombstonePrefs.edit(commit = true) {
            putInt(
                "CrashCount",
                tombstonePrefs.getInt("CrashCount", 0) + 1
            )
        }
        reportedCrash = true
        connectionTerminated(MoonBridge.ML_ERROR_FRAME_CONVERSION)
    }

    internal fun refreshInputPreferencesForReconnect() {
        val latest = PreferenceConfiguration.readPreferences(this, currentTargetDisplay)
        refreshDesktopMouseMode(
            latest.absoluteMouseMode, latest.absoluteMouseLockEnabled,
            connectionRetained = false,
            externalMouseSelected = latest.enableNativeMousePointer
        )
        prefConfig.refreshControllerMotionPreferencesFrom(latest)
        prefConfig.refreshHardwareTouchpadPreferencesFrom(latest)
        prefConfig.nativeTouchFingersToToggleKeyboard = latest.nativeTouchFingersToToggleKeyboard
    }

    private fun refreshDesktopMouseMode(
        enabled: Boolean, lockEnabled: Boolean,
        connectionRetained: Boolean,
        externalMouseSelected: Boolean = prefConfig.enableNativeMousePointer
    ) {
        prefConfig.absoluteMouseLockEnabled = lockEnabled
        val previousMode = prefConfig.externalMouseMode
        prefConfig.enableNativeMousePointer = externalMouseSelected
        prefConfig.absoluteMouseMode = enabled
        if (prefConfig.externalMouseMode == previousMode) {
            if (connectionRetained) reconcileAbsoluteMouseLock()
            return
        }

        cursorVisible = prefConfig.usesSystemMousePointer
        if (connectionRetained) {
            setInputGrabState(grabbedInput)
            cursorServiceManager.refreshCursorMode()
        }
    }

    private fun prepareConnection() {
        audioVibrationService?.stop()
        cursorServiceManager.destroyLocalCursorRenderers()
        runOnUiThread {
            val cursorOverlay = findViewById<CursorView>(R.id.cursorOverlay)
            cursorOverlay?.resetToDefault()
            cursorOverlay?.hide()
            notificationOverlayManager.reset()
        }

        orientationManager.reset()

        if (decoderRenderer != null) {
            try {
                decoderRenderer?.prepareForStop()
            } catch (_: Exception) {}
            decoderRenderer = null
        }

        // A background resume may reuse this Activity after input settings changed.
        refreshInputPreferencesForReconnect()

        createConnectionAndHandler(NetHelper.isStreamNetworkMetered(this))
        performanceOverlayManager?.recordStreamStart()

        audioVibrationService?.controllerHandler = controllerHandler
        bindAudioHapticsTouchArbitration()

        if (prefConfig.usbDriver || prefConfig.dualSenseWirelessBridge || packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_USB_HOST)) {
            bindUsbDriverService()
        } else {
            usbDriverServiceManager?.refreshListener()
        }

        touchInputHandler.initTouchContexts(conn!!, streamView, prefConfig)

        if (virtualController != null && prefConfig.onscreenController) {
            refreshVirtualControllerLayout()
        }

        if (controllerManager != null) {
            if (prefConfig.enableCrownFeatures) {
                controllerManager?.refreshLayout()
            } else {
                controllerManager = null
            }
        }

        if (microphoneManager != null) {
            microphoneManager?.stopMicrophoneStream()
        }
        microphoneManager = MicrophoneManager(this, conn!!, prefConfig.enableMic)
        microphoneManager?.setStateListener(object : MicrophoneManager.MicrophoneStateListener {
            override fun onMicrophoneStateChanged(isActive: Boolean) {
                LimeLog.info("麦克风状态改变: ${if (isActive) "激活" else "暂停"}")
            }
            override fun onPermissionRequested() {
                LimeLog.info("麦克风权限请求已发送")
            }
        })

        bindExternalDisplay()
    }

    override fun onResume() {
        super.onResume()
        // Extreme Resume can keep the connection alive and skip prepareConnection().
        if (connected) {
            val latest = PreferenceConfiguration.readPreferences(this, currentTargetDisplay)
            refreshDesktopMouseMode(
                latest.absoluteMouseMode, latest.absoluteMouseLockEnabled,
                connectionRetained = true,
                externalMouseSelected = latest.enableNativeMousePointer
            )
            prefConfig.nativeTouchFingersToToggleKeyboard = latest.nativeTouchFingersToToggleKeyboard
        }
        usbForeground = true
        withUsbForwarding { it.startForeground() }
        if (::floatBallHandler.isInitialized &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isInPictureInPictureMode) &&
            !pipInteractiveOverlayState.isActive() &&
            pendingPipExitSnapshot == null &&
            floatBallHandler.isRequestedVisible()
        ) {
            floatBallHandler.show()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Reconcile OEM callback gaps after rapid PiP transitions.
            applyPictureInPictureUiState(isInPictureInPictureMode, activityResumed = true)
        }
        if (audioVibrationService != null) {
            updateAudioHapticsRuntimeEnabled(true)
            if (connected) audioVibrationService?.resumeAfterForeground()
        }
        streamInForeground = true
        updateControllerWindowFocus()
        hostUnlockController?.onStreamForegroundChanged(true)
        Dialog.setVisibilityListener { updateKeyboardInterception() }
        KeyboardAccessibilityService.connectionListener = keyboardAccessibilityConnectionListener
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isInPictureInPictureMode) {
            bindKeyboardAccessibility(KeyboardAccessibilityService.instance)
            KeyboardAccessibilityEnabler.requestEnableForCurrentForegroundCycle(this)
        }

        if (microphoneManager != null && micButton != null) {
            microphoneManager?.updateMicrophoneButtonState()
        }

        if (streamSession.consumePendingKeepAlivePreparation()) {
            prepareKeepAliveNotification()
        }
    }

    private val keyboardAccessibilityConnectionListener =
        object : KeyboardAccessibilityService.ConnectionListener {
            override fun onKeyboardAccessibilityConnected(service: KeyboardAccessibilityService) {
                if (!isFinishing) bindKeyboardAccessibility(service)
            }

            override fun onKeyboardAccessibilityDisconnected() {
                if (!isFinishing) refreshMetaKeyCaptureState()
            }
        }

    private fun bindKeyboardAccessibility(service: KeyboardAccessibilityService?) {
        if (service != null) {
            service.keyEventCallback = this
        } else {
            LimeLog.warning("KeyboardAccessibilityService is not running.")
        }
        updateKeyboardInterception()
    }

    override fun onKeyEvent(event: KeyEvent) {
        isEventFromAccessibilityService = true
        try {
            if (event.action == KeyEvent.ACTION_DOWN) {
                onKeyDown(event.keyCode, event)
            } else if (event.action == KeyEvent.ACTION_UP) {
                onKeyUp(event.keyCode, event)
            }
        } finally {
            isEventFromAccessibilityService = false
        }
    }

    override fun onKeyboardCaptureLost() {
        if (::keyboardInputHandler.isInitialized) keyboardInputHandler.releaseAccessibilityKeys()
        refreshMetaKeyCaptureState()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        microphoneManager?.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == KEEP_ALIVE_NOTIFICATION_ID) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (streamInForeground) {
                    prepareKeepAliveNotification()
                } else {
                    streamSession.deferKeepAlivePreparation()
                }
            } else {
                Toast.makeText(this, getString(R.string.toast_no_notification_permission), Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        orientationManager.onConfigurationChanged()
        reconcileAbsoluteMouseLock()

        virtualController?.refreshLayout()
        controllerManager?.refreshLayout()
        performanceOverlayManager?.onConfigurationChanged()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            applyPictureInPictureUiState(isInPictureInPictureMode)
        }

        // PiP 下不重显浮层：进入 PiP 分支已 hideImmediate()，此处仅在非 PiP 时按偏好显隐
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isInPictureInPictureMode) {
            jitterMonitorManager?.applyVisibility()
        }
        refreshDisplayPosition()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        reconcileAbsoluteMouseLock()
        applyPictureInPictureUiState(isInPictureInPictureMode)
    }

    private fun applyPictureInPictureUiState(
        inPictureInPicture: Boolean,
        activityResumed: Boolean = lifecycle.currentState.isAtLeast(
            androidx.lifecycle.Lifecycle.State.RESUMED
        )
    ) {
        if (inPictureInPicture) {
            val pendingSnapshot = pendingPipExitSnapshot
            if (pendingSnapshot != null) {
                cancelPendingPipOverlayRestore()
            }
            val isFirstEntry = pipInteractiveOverlayState.enter(
                pendingSnapshot ?: PipInteractiveOverlaySnapshot(
                    virtualControllerVisible = isVirtualControllerVisible(),
                    crownControllerVisible = controllerManager?.isVisible() == true,
                    microphoneButtonVisible = micButton?.visibility == View.VISIBLE,
                    floatBallVisible = ::floatBallHandler.isInitialized &&
                            floatBallHandler.isRequestedVisible()
                )
            )
            enforcePictureInPictureUiState()
            if (isFirstEntry) {
                UiHelper.notifyStreamEnteringPiP(this)
            }
            return
        }

        val snapshot = pipInteractiveOverlayState.exitIfResumed(activityResumed) ?: return
        // onResume may arrive while the platform still reports PiP. In that
        // order, the later PiP exit callback must restore the floating window.
        if (prefConfig.enableFloatBall && ::floatBallHandler.isInitialized &&
            activityResumed
        ) {
            schedulePipOverlayRestore(snapshot)
        }

        if (snapshot.virtualControllerVisible && prefConfig.onscreenController) {
            virtualController?.show()
        } else {
            virtualController?.hide()
        }
        if (snapshot.crownControllerVisible && prefConfig.enableCrownFeatures) {
            controllerManager?.show()
        } else {
            controllerManager?.hide()
        }
        performanceOverlayManager?.applyRequestedVisibility()
        jitterMonitorManager?.applyVisibility()
        notificationOverlayManager.setHiding(false)
        micButton?.visibility = if (
            snapshot.microphoneButtonVisible && prefConfig.enableMic
        ) View.VISIBLE else View.GONE
        bindKeyboardAccessibility(KeyboardAccessibilityService.instance)
        KeyboardAccessibilityEnabler.requestEnableForCurrentForegroundCycle(this)
        controllerHandler.enableSensors()
        UiHelper.notifyStreamExitingPiP(this)
    }

    private fun schedulePipOverlayRestore(snapshot: PipInteractiveOverlaySnapshot) {
        cancelPendingPipOverlayRestore()
        pendingPipExitSnapshot = snapshot
        val generation = ++pipOverlayRestoreGeneration
        fun restoreAfterWindowExit() {
            window.decorView.doOnPreDraw {
                if (generation != pipOverlayRestoreGeneration || isFinishing || isDestroyed) {
                    return@doOnPreDraw
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode) {
                    // Some OEMs report the PiP exit callback before the window
                    // leaves PiP. Keep waiting instead of losing the snapshot.
                    window.decorView.postOnAnimation { restoreAfterWindowExit() }
                    return@doOnPreDraw
                }
                val activityResumed = lifecycle.currentState.isAtLeast(
                    androidx.lifecycle.Lifecycle.State.RESUMED
                )
                if (!activityResumed) {
                    pendingPipExitSnapshot = null
                    return@doOnPreDraw
                }

                pendingPipExitSnapshot = null
                if (snapshot.floatBallVisible) {
                    floatBallHandler.show()
                } else {
                    floatBallHandler.hide()
                }
            }
        }
        restoreAfterWindowExit()
    }

    private fun cancelPendingPipOverlayRestore() {
        pipOverlayRestoreGeneration++
        pendingPipExitSnapshot = null
    }

    private fun enforcePictureInPictureUiState() {
        virtualController?.hide()
        controllerManager?.hide()
        micButton?.visibility = View.GONE
        if (::floatBallHandler.isInitialized) floatBallHandler.suppress()
        controllerShortcutHintView?.visibility = View.GONE
        hideStartHoldWheel()
        performanceOverlayManager?.hideOverlayImmediate()
        jitterMonitorManager?.hideImmediate()
        notificationOverlayManager.setHiding(true)
        controllerHandler.disableSensors()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun getPictureInPictureParams(autoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(prefConfig.width, prefConfig.height))
            .setSourceRectHint(
                Rect(
                    streamView.left, streamView.top,
                    streamView.right, streamView.bottom
                )
            )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            builder.setSeamlessResizeEnabled(true)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (appName != null) {
                builder.setTitle(appName)
                if (pcName != null) {
                    builder.setSubtitle(pcName)
                }
            } else if (pcName != null) {
                builder.setTitle(pcName)
            }
        }

        return builder.build()
    }

    fun updatePipAutoEnter() {
        if (!prefConfig.enablePip) return

        val autoEnter = connected && suppressPipRefCount == 0

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setPictureInPictureParams(getPictureInPictureParams(autoEnter))
        } else {
            autoEnterPip = autoEnter
        }
    }

    fun setMetaKeyCaptureState(enabled: Boolean) {
        if (enabled && KeyboardAccessibilityService.instance?.isReadyFor(this) == true) {
            disableSystemKeyboardCapture()
            return
        }

        disableSystemKeyboardCapture()
        if (!enabled) return

        // Samsung's proprietary path must be tried before Android 16.1 native capture.
        val samsungCaptureApplied = requestSamsungMetaKeyEvent(true)
        val nativeCaptureAvailable =
            com.limelight.binding.input.capture.NativeKeyboardCapture.isAvailable(window)

        // Samsung's API targets the Activity window. The external Presentation needs
        // its own native request whenever Android supports it.
        externalDisplayManager?.setKeyboardCaptureEnabled(nativeCaptureAvailable)
        if (samsungCaptureApplied) return

        // Use Android's native capture only when no higher-priority path is active.
        if (com.limelight.binding.input.capture.NativeKeyboardCapture.apply(window, true)) {
            return
        }
    }

    fun refreshMetaKeyCaptureState() {
        setMetaKeyCaptureState(
            grabbedInput && connected && streamInForeground && !hasLocalInputOverlay()
        )
    }

    private fun disableSystemKeyboardCapture() {
        com.limelight.binding.input.capture.NativeKeyboardCapture.apply(window, false)
        externalDisplayManager?.setKeyboardCaptureEnabled(false)
        requestSamsungMetaKeyEvent(false)
    }

    private fun requestSamsungMetaKeyEvent(enabled: Boolean): Boolean {
        try {
            val semWindowManager = Class.forName("com.samsung.android.view.SemWindowManager")
            val getInstanceMethod = semWindowManager.getMethod("getInstance")
            val manager = getInstanceMethod.invoke(null)

            if (manager != null) {
                val parameterTypes = arrayOf<Class<*>>(ComponentName::class.java, Boolean::class.javaPrimitiveType!!)
                val requestMetaKeyEventMethod = semWindowManager.getDeclaredMethod("requestMetaKeyEvent", *parameterTypes)
                requestMetaKeyEventMethod.invoke(manager, this.componentName, enabled)
                return true
            } else {
                LimeLog.warning("SemWindowManager.getInstance() returned null")
            }
        } catch (_: ClassNotFoundException) {
        } catch (_: NoSuchMethodException) {
        } catch (_: InvocationTargetException) {
        } catch (_: IllegalAccessException) {
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        } catch (_: ExceptionInInitializerError) {
        } catch (_: NoClassDefFoundError) {
        }
        return false
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            if (autoEnterPip) {
                try {
                    enterPictureInPictureMode(getPictureInPictureParams(false))
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onPictureInPictureRequested(): Boolean {
        if (autoEnterPip && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            enterPictureInPictureMode(getPictureInPictureParams(false))
        }
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        updateControllerWindowFocus()
        if (::controllerMouseHud.isInitialized) controllerMouseHud.onWindowFocusChanged(hasFocus)
        if (!hasFocus && externalStreamView?.hasWindowFocus() != true && ::touchInputHandler.isInitialized) {
            touchInputHandler.releasePointerInput()
        }
        resetVirtualKeyboardInput()
        reconcileAbsoluteMouseLock()
        inputCaptureProvider.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // Android only delivers OnPrimaryClipChangedListener events while
            // the app holds input focus; clips copied in another app while
            // Game was paused are silently dropped. Re-poll on focus regain.
            clipboardSyncManager?.onFocusGained()
        }
    }

    private fun resetVirtualKeyboardInput() {
        if (!::keyboardInputHandler.isInitialized) return
        // Cancel pending local shortcuts before releasing any virtual modifiers.
        keyboardInputHandler.clearModifierState()
        standaloneKeyboardUI?.resetInputState()
        controllerManager?.resetKeyboardInputState()
    }

    private fun selectDisplayModeForRendering(
        acceptableHdrTypes: IntArray = IntArray(0),
    ): DisplayModeManager.DisplayModeSelection {
        val display = currentTargetDisplay

        val presentationFps = framegenPresentationFps()
        val displayConfig = if (presentationFps != prefConfig.fps) {
            prefConfig.copy().apply {
                fps = presentationFps
            }
        } else {
            prefConfig
        }
        if (displayConfig.fps != prefConfig.fps) {
            LimeLog.info("Framegen display target FPS: ${prefConfig.fps} -> ${displayConfig.fps}")
        }

        return DisplayModeManager.selectBestDisplayMode(display, displayConfig, acceptableHdrTypes)
    }

    private fun applyDisplayModeForRendering(
        selection: DisplayModeManager.DisplayModeSelection,
    ): Float {
        selectedDisplayMode = selection

        if (!targetDisplayResolver.isExternalDisplaySelected()) {
            DisplayModeWindowApplier.apply(window, selection)
            if (::floatBallHandler.isInitialized) {
                floatBallHandler.manager?.syncHostDisplayMode()
            }
        } else {
            externalDisplayManager?.updateDisplayMode(selection)
        }

        updateStreamViewSize(prefConfig.width, prefConfig.height, selection.aspectRatioMatch)
        desiredRefreshRate = selection.refreshRate
        return selection.refreshRate
    }

    @SuppressLint("InlinedApi")
    private val hideSystemUiRunnable = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        } else {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    fun hideSystemUi(delay: Int) {
        val h = window.decorView.handler
        if (h != null) {
            h.removeCallbacks(hideSystemUiRunnable)
            h.postDelayed(hideSystemUiRunnable, delay.toLong())
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    @Deprecated("Deprecated in Java")
    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean) {
        super.onMultiWindowModeChanged(isInMultiWindowMode)
        if (isInMultiWindowMode) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            decoderRenderer?.notifyVideoBackground()
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            decoderRenderer?.notifyVideoForeground()
        }
        hideSystemUi(50)
    }

    override fun onDestroy() {
        destroying = true
        suspendAbsoluteMouseLock()
        crownInputDialog?.dismiss()
        endStartWheelDisconnect(disconnect = false)
        resolutionSwitchController.cancel()
        if (conn != null) stopConnection(StreamStopReason.ACTIVITY_DESTROYED)
        // 会话真正结束(finish)时丢弃未消费的暂存画面;recreate() 重建不在此列
        if (isFinishing) {
            StreamReconnectBackdrop.clear()
        }
        if (::streamConnectionListener.isInitialized) {
            MoonBridge.detachConnectionListener(streamConnectionListener)
        }
        if (::streamView.isInitialized) {
            streamView.setInputCallbacks(null)
        }
        usbForwarding?.close()
        usbForwarding = null
        usbForwardingReadyActions.clear()
        if (isFinishing && !isChangingConfigurations) {
            cancelKeepAliveNotification()
        }
        micButtonPositionController?.dispose()
        hostUnlockController?.release()
        hostUnlockController = null
        virtualController?.cleanup()
        if (::remoteImeController.isInitialized) {
            remoteImeController.dispose()
        }
        micButtonPositionController = null
        if (::cursorServiceManager.isInitialized) {
            cursorServiceManager.destroy()
        }
        if (::orientationManager.isInitialized) {
            orientationManager.cleanup()
        }
        performanceOverlayManager?.cancelPendingTasks()
        if (::floatBallHandler.isInitialized) {
            floatBallHandler.release()
        }

        if (audioVibrationService != null) {
            updateAudioHapticsRuntimeEnabled(false)
            MoonBridge.setAudioHapticsSessionHandle(0L)
            audioVibrationService?.release()
            audioVibrationService = null
        }

        super.onDestroy()

        usbDriverServiceManager?.stopAndUnbind()

        if (::controllerHandler.isInitialized) {
            controllerHandler.destroy()
        }

        if (::keyboardInputHandler.isInitialized) {
            val inputManager = getSystemService(INPUT_SERVICE) as InputManager
            inputManager.unregisterInputDeviceListener(keyboardInputHandler.keyboardTranslator)
            inputManager.unregisterInputDeviceListener(pointerCaptureDeviceListener)
        }

        lowLatencyWifiLock?.release()
        highPerfWifiLock?.release()
        jitterMonitorManager?.destroy()
        jitterMonitorManager = null
        if (::inputCaptureProvider.isInitialized) {
            inputCaptureProvider.destroy()
        }
        externalDisplayManager?.cleanup()
        microphoneManager?.stopMicrophoneStream()
        clipboardSyncManager?.stop()
        clipboardSyncManager = null
        framegenSurfaceGeneration.incrementAndGet()
        framegenSurfaceExecutor.shutdownNow()
    }

    override fun onPause() {
        if (::controllerMouseHud.isInitialized) controllerMouseHud.clear()
        performanceOverlayManager?.cancelOverlayInteraction()
        if (::prefConfig.isInitialized && prefConfig.screenDs5Touchpad &&
            ::touchInputHandler.isInitialized && ::controllerHandler.isInitialized
        ) {
            screenDs5Touchpad.cancelGesture()
        }
        crownConfigPicker?.dismiss()
        controllerManager?.elementController?.cancelDirectConfigSwitch()
        updateAudioHapticsRuntimeEnabled(false)
        audioVibrationService?.stop()
        if (::floatBallHandler.isInitialized) {
            floatBallHandler.suppress()
        }
        streamInForeground = false
        hostUnlockController?.onStreamForegroundChanged(false)
        Dialog.setVisibilityListener(null)
        updateKeyboardInterception()
        KeyboardAccessibilityService.instance?.keyEventCallback = null
        KeyboardAccessibilityService.connectionListener = null
        KeyboardAccessibilityEnabler.resetForegroundAttempt()

        if (isFinishing) {
            if (::controllerHandler.isInitialized) {
                controllerHandler.stop()
            }
            if (::inputCaptureProvider.isInitialized) {
                setInputGrabState(false)
            }
        }
        super.onPause()
    }

    private fun hasLocalInputOverlay(): Boolean =
        activeGameMenu?.isShowing() == true || Dialog.hasVisibleDialog() ||
            crownConfigHasFocus || crownInputDialog?.isShowing == true || hostUnlockController?.isOverlayVisible == true

    private fun updateControllerWindowFocus(overlayVisible: Boolean = hasLocalInputOverlay()) {
        if (!::controllerHandler.isInitialized) return
        val focusedExternalView = externalStreamView?.takeIf { it.hasWindowFocus() }
        val focused = streamInForeground && (hasWindowFocus() || focusedExternalView != null)
        controllerHandler.onControllerWindowFocusChanged(focused, overlayVisible)
        // A menu may have owned focus when the guide was requested. If input returns to the
        // presentation, deliver the confirmation there instead of waiting for the phone window.
        if (focused && !overlayVisible && focusedExternalView != null && controllerMouseHud.takePendingGuide()) {
            showControllerMouseToast(true, focusedExternalView.context)
        }
    }

    private fun updateKeyboardInterception() {
        val overlayVisible = hasLocalInputOverlay()
        updateControllerWindowFocus(overlayVisible)
        val intercepting = streamInForeground && !overlayVisible
        streamAcceptsPointer = intercepting
        reconcileAbsoluteMouseLock()
        if (!intercepting && ::keyboardInputHandler.isInitialized) {
            resetVirtualKeyboardInput()
            keyboardInputHandler.releaseForwardedKeys()
        }
        KeyboardAccessibilityService.setIntercepting(intercepting)
        refreshMetaKeyCaptureState()
    }

    private fun updateAudioHapticsRuntimeEnabled(foreground: Boolean) {
        val featureEnabled = foreground && prefConfig.enableAudioVibration
        MoonBridge.setAudioHapticsOutputEnabled(featureEnabled)
    }

    private fun bindAudioHapticsTouchArbitration() {
        val service = audioVibrationService ?: return
        if (!::controllerHandler.isInitialized) return
        controllerHandler.setDeviceTouchAudioCallbacks(
            onPreemptRequested = service::preemptDeviceOutputForTouch,
            onFinished = service::resumeDeviceOutputAfterTouch,
        )
    }

    internal fun stopAudioHapticsForStream() {
        audioVibrationService?.stop()
    }

    /**
     * Applies Game Menu audio-haptics changes to the active stream.
     *
     * Android's system audio-coupled generator owns the device motor for the
     * lifetime of its AudioTrack. Reconfiguring it in place would leave the UI
     * and actual route out of sync, so those uncommon changes are persisted for
     * the next stream instead.
     */
    internal fun applyAudioHapticsSettings(settings: AudioHapticsSettings): Boolean {
        val service = audioVibrationService ?: return false
        val canApply = AudioHapticsRuntimePolicy.canApplyImmediately(
            systemAudioCoupledActive = service.systemAudioCoupledDeviceActive,
            applied = currentAudioHapticsSettings(),
            desired = settings
        )
        if (!canApply) return false

        service.setSettings(
            settings.enabled,
            settings.strength,
            settings.mode,
            settings.scene
        )
        appliedAudioHapticsSettings = settings
        MoonBridge.setAudioHapticsSceneMode(settings.scene)
        updateAudioHapticsRuntimeEnabled(true)
        return true
    }

    internal fun currentAudioHapticsSettings(): AudioHapticsSettings {
        return appliedAudioHapticsSettings ?: AudioHapticsSettings(
            enabled = prefConfig.enableAudioVibration,
            strength = prefConfig.audioVibrationStrength,
            mode = prefConfig.audioVibrationMode,
            scene = prefConfig.audioVibrationScene
        )
    }

    internal fun applyAudioHapticsStrength(strength: Int): Boolean {
        val service = audioVibrationService ?: return false
        if (service.systemAudioCoupledDeviceActive) return false

        val bounded = strength.coerceIn(0, AudioVibrationService.MAX_STRENGTH)
        val settings = currentAudioHapticsSettings().copy(strength = bounded)
        service.setSettings(
            settings.enabled,
            settings.strength,
            settings.mode,
            settings.scene
        )
        appliedAudioHapticsSettings = settings
        return true
    }

    /** The draft is already saved, so either path can recover the exact requested settings. */
    internal fun applyDisplaySettings(previous: DisplayReconnectSettings) {
        if (isApplyingDisplaySettings || destroying || isFinishing) return
        val connection = conn
        val renderer = decoderRenderer
        val requested = DisplayReconnectSettings.capture(prefConfig)
        val canSwitch = requested.canSwitchResolutionFrom(previous, prefConfig.enableAdaptiveBitrate) && connected &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            prefConfig.resolutionScale == 100 && framegenCapture == null && !shouldUseFramegen() &&
            externalDisplayManager?.isUsingExternalDisplay() != true
        if (!canSwitch || connection == null || renderer == null) {
            Toast.makeText(this, R.string.display_settings_reconnecting, Toast.LENGTH_SHORT).show()
            changeResolution(restartHostApp = previous.screenCombinationMode != requested.screenCombinationMode)
            return
        }
        displaySettingsCommitted = true
        activeGameMenu?.dismiss()
        activeGameMenu = null
        resolutionSwitchController.start(connection, renderer, requested, previous.bitrate, activeStreamView) {
            !destroying && conn === connection && decoderRenderer === renderer
        }
    }

    fun changeResolution(restartHostApp: Boolean = false) {
        runOnUiThread {
            if (isChangingResolution) return@runOnUiThread
            isChangingResolution = true
            displaySettingsCommitted = true
            activeGameMenu?.dismiss()
            activeGameMenu = null
            val finishTransition = if (restartHostApp) ::restartHostAppForScreenMode else ::recreateAfterResolutionChange
            val backdrop = resolutionSwitchController.takeBackdrop()
            if (backdrop != null) {
                StreamReconnectBackdrop.stage(backdrop)
                finishTransition()
            } else if (activeStreamView == null) {
                finishTransition()
            } else {
                stageReconnectBackdrop(finishTransition)
            }
        }
    }

    /** Saves the current stream frame before the surface is destroyed. Failure still rebuilds. */
    private fun stageReconnectBackdrop(onComplete: () -> Unit) {
        ResolutionTransitionOverlay.captureFrame(this, activeStreamView) { frame ->
            frame?.let { StreamReconnectBackdrop.stage(it) }
            onComplete()
        }
    }

    private fun recreateAfterResolutionChange() {
        runOnUiThread {
            if (!isFinishing &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR1 || !isDestroyed)
            ) {
                recreate()
            } else {
                // 重建被跳过时丢弃暂存画面,避免残留到下一次无关会话的开屏海报
                StreamReconnectBackdrop.clear()
            }
        }
    }

    /** Ends the host app first so a screen-mode change reconnects with /launch. */
    private fun restartHostAppForScreenMode() {
        val connection = conn
        if (connection == null) {
            recreateAfterResolutionChange()
            return
        }

        adoptResumedApp(connection)
        val hostRequest = directStreamUse?.retain()
        stopConnection(StreamStopReason.USER_REQUEST)
        Thread {
            val hostIdle = try {
                if (LanDirectRuntime.hasLaunchClaim(intent) && hostRequest == null) false
                else connection.stopAndQuitHost(HOST_APP_EXIT_TIMEOUT_MS)
            } finally {
                hostRequest?.close()
            }
            runOnUiThread {
                if (!isFinishing && !destroying && isChangingResolution) {
                    intent.putExtra(EXTRA_FORCE_LAUNCH_CURRENT_APP, true)
                    intent.putExtra(EXTRA_HOST_RESTART_FAILED, !hostIdle)
                    recreateAfterResolutionChange()
                } else {
                    StreamReconnectBackdrop.clear()
                }
            }
        }.start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList("usb_auto_suppressed", ArrayList(usbAutoShareSession.suppressedGroups))
        outState.putBoolean(STATE_DISPLAY_SETTINGS_COMMITTED, displaySettingsCommitted)
        controllerManager?.pageConfigController?.sessionConfigId?.let {
            val layer = findViewById<View>(R.id.layer_2_element)
            if (layer != null) outState.putLongArray(
                STATE_CROWN_SESSION_CONFIG, longArrayOf(it, layer.width.toLong(), layer.height.toLong())
            )
        }
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        super.onStop()
        // Leaving the foreground cancels a disconnect that has not run yet, so it can never end the
        // session from the background.
        endStartWheelDisconnect(disconnect = false)
        resolutionSwitchController.onStop(isChangingResolution)
        usbForeground = false
        usbForwarding?.stopForeground()

        if (!isFinishing &&
            (isChangingResolution || streamSession.shouldKeepConnectionInBackground(
                extremeResumeEnabled = isExtremeResumeEnabled,
                isFinishing = isFinishing,
                resumeEnabled = isResumeStreamEnabled,
            ))
        ) {
            LimeLog.info("Extreme Resume: onStop intercepted.")
            if (!isChangingResolution && isResumeStreamEnabled) {
                showKeepAliveNotification()
            }
            return
        }

        if (isStreamingActive && lastActiveTime > 0) {
            accumulatedStreamTime += System.currentTimeMillis() - lastActiveTime
            isStreamingActive = false
            LimeLog.info("串流时长计时暂停，已累计: ${accumulatedStreamTime / 1000} 秒")
        }

        if (progressOverlay != null) {
            progressOverlay?.dismiss()
            progressOverlay = null
        }
        Dialog.closeDialogs()
        activeGameMenu?.dismiss()
        activeGameMenu = null

        if (!isFinishing) {
            virtualControllerVisibleBeforeStop =
                pipInteractiveOverlayState.virtualControllerVisibleForStop(isVirtualControllerVisible())
        }
        if (virtualController != null) {
            virtualController?.hide()
        }

        val decoderMessage = getDecoderFormatLabel()

        val keepAliveForBackgroundResume = streamSession.shouldKeepAliveForBackgroundStop(
            isFinishing = isFinishing,
            resumeEnabled = isResumeStreamEnabled,
        )

        if (conn != null) {
            displayedFailureDialog = true
            stopConnection(
                if (keepAliveForBackgroundResume) {
                    StreamStopReason.BACKGROUND_RESUME
                } else {
                    StreamStopReason.USER_REQUEST
                }
            )
            showLatencyToast(decoderMessage)

            if (!reportedCrash && tombstonePrefs.getInt("CrashCount", 0) != 0) {
                tombstonePrefs.edit {
                    putInt("CrashCount", 0)
                        .putInt("LastNotifiedCrashCount", 0)
                }
            }
        }

        reportStreamAnalytics(decoderMessage)

        if (keepAliveForBackgroundResume) {
            showKeepAliveNotification()
            LimeLog.info("应用进入后台，保持 Activity 存活以备快速恢复。连接已断开。")
        } else {
            finish()
        }
    }

    private fun getDecoderFormatLabel(): String {
        if (decoderRenderer == null) return "UNKNOWN"
        val videoFormat = (decoderRenderer?.getActiveVideoFormat() ?: 0)
        var label = when {
            (videoFormat and MoonBridge.VIDEO_FORMAT_PYROWAVE) != 0 -> "PyroWave"
            (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H264) != 0 -> "H.264"
            (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H265) != 0 -> "HEVC"
            (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_AV1) != 0 -> "AV1"
            else -> "UNKNOWN"
        }
        if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0) {
            label += if (requestSdr10) " 10-bit SDR" else " HDR"
        }
        return label
    }

    fun isPyrowaveSessionActive(): Boolean {
        val videoFormat = decoderRenderer?.getActiveVideoFormat() ?: return false
        return (videoFormat and MoonBridge.VIDEO_FORMAT_PYROWAVE) != 0
    }

    private fun showLatencyToast(decoderMessage: String) {
        if (!prefConfig.enableLatencyToast) return
        val averageEndToEndLat = (decoderRenderer?.getAverageEndToEndLatency() ?: 0)
        val averageDecoderLat = (decoderRenderer?.getAverageDecoderLatency() ?: 0)
        var message: String? = null
        if (averageEndToEndLat > 0) {
            message = resources.getString(R.string.conn_client_latency) + " " + averageEndToEndLat + " ms"
            if (averageDecoderLat > 0) {
                message += " (" + resources.getString(R.string.conn_client_latency_hw) + " " + averageDecoderLat + " ms)"
            }
        } else if (averageDecoderLat > 0) {
            message = resources.getString(R.string.conn_hardware_latency) + " " + averageDecoderLat + " ms"
        }

        if (message != null) {
            message += " [$decoderMessage]"
        }

        if (prefConfig.enableMic && microphoneManager != null) {
            val micStats = AudioDiagnostics.getCurrentStats(this)
            message = if (message != null) "$message [mic]$micStats" else micStats
        }

        val surfaceFlingerStats = decoderRenderer?.getSurfaceFlingerStats() ?: ""
        if (surfaceFlingerStats.isNotEmpty()) {
            message = if (message != null) "$message\n$surfaceFlingerStats" else surfaceFlingerStats
        }

        if (message != null) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun reportStreamAnalytics(decoderMessage: String) {
        if (analyticsManager == null || pcName == null || streamStartTime <= 0) return

        var effectiveStreamDuration = accumulatedStreamTime
        if (isStreamingActive && lastActiveTime > 0) {
            effectiveStreamDuration += System.currentTimeMillis() - lastActiveTime
        }
        val totalElapsedTime = System.currentTimeMillis() - streamStartTime

        var resolutionWidth = 0
        var resolutionHeight = 0
        var averageEndToEndLatency = 0
        var averageDecoderLatency = 0
        if (decoderRenderer != null) {
            resolutionWidth = prefConfig.width
            resolutionHeight = prefConfig.height
            averageEndToEndLatency = (decoderRenderer?.getAverageEndToEndLatency() ?: 0)
            averageDecoderLatency = (decoderRenderer?.getAverageDecoderLatency() ?: 0)
        }

        analyticsManager?.logGameStreamEnd(
            pcName ?: "", appName, effectiveStreamDuration,
            decoderMessage, resolutionWidth, resolutionHeight,
            averageEndToEndLatency, averageDecoderLatency
        )
        LimeLog.info("串流统计 - 有效时长: ${effectiveStreamDuration / 1000}秒, 总耗时: ${totalElapsedTime / 1000}秒")
        streamStartTime = 0
        accumulatedStreamTime = 0
        isStreamingActive = false
    }

    fun setInputGrabState(grab: Boolean) {
        if (lockCaptureRequested && (!grab || !prefConfig.usesSystemMousePointer)) suspendAbsoluteMouseLock()
        val capturePointer = grab && !prefConfig.usesSystemMousePointer
        if (!grab && ::touchInputHandler.isInitialized) {
            touchInputHandler.releasePointerInput()
            touchInputHandler.cancelThreeFingerPanZoom()
        } else if (::touchInputHandler.isInitialized && capturePointer != inputCaptureProvider.isCapturingEnabled()) {
            touchInputHandler.cancelNonRootTouchpad()
        }
        if (!grab && grabbedInput && ::keyboardInputHandler.isInitialized) {
            resetVirtualKeyboardInput()
            keyboardInputHandler.releaseForwardedKeys()
        }
        if (capturePointer) {
            inputCaptureProvider.enableCapture()
            if (cursorVisible) {
                inputCaptureProvider.showCursor()
            }
        } else if (!lockCaptureRequested) {
            inputCaptureProvider.disableCapture()
        }
        grabbedInput = grab
        refreshMetaKeyCaptureState()
        reconcileAbsoluteMouseLock()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (usbForwarding?.consumes(event.device) == true) return true
        if (::prefConfig.isInitialized) screenDs5Touchpad.onScreenTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            controllerManager?.elementController?.cancelDirectConfigSwitch()
        }
        return try {
            super.dispatchTouchEvent(event)
        } finally {
            // The final UP reaches all old input receivers before a Crown layout is replaced.
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                controllerManager?.elementController?.finishStreamTouch(event.actionMasked)
            }
        }
    }

    private fun isCrownNavigationKey(keyCode: Int): Boolean = when (keyCode) {
        in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_TAB -> crownConfigHasFocus
        else -> false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (usbForwarding?.consumes(event.device) == true) return true
        if (isCrownNavigationKey(keyCode)) return super.onKeyDown(keyCode, event)
        return keyboardInputHandler.handleKeyDown(event) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (usbForwarding?.consumes(event.device) == true) return true
        if (isCrownNavigationKey(keyCode)) return super.onKeyUp(keyCode, event)
        return keyboardInputHandler.handleKeyUp(event) || super.onKeyUp(keyCode, event)
    }

    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean {
        if (usbForwarding?.consumes(event.device) == true) return true
        return keyboardInputHandler.handleKeyMultiple(event) || super.onKeyMultiple(keyCode, repeatCount, event)
    }

    override fun handleKeyDown(event: KeyEvent): Boolean {
        return keyboardInputHandler.handleKeyDown(event)
    }

    override fun handleKeyUp(event: KeyEvent): Boolean {
        return keyboardInputHandler.handleKeyUp(event)
    }

    override fun handleText(text: String) {
        conn?.sendUtf8Text(text)
    }

    override fun handleDelete() {
        keyboardInputHandler.handleKeyDown(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        keyboardInputHandler.handleKeyUp(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
    }

    override fun handleForwardDelete() {
        keyboardInputHandler.handleKeyDown(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL))
        keyboardInputHandler.handleKeyUp(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_FORWARD_DEL))
    }

    override fun handleEnter() {
        keyboardInputHandler.handleKeyDown(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        keyboardInputHandler.handleKeyUp(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
    }

    val relativeTouchContextMap: Array<TouchContext?>
        get() = touchInputHandler.relativeTouchContextMap

    internal val touchpadInputSettings by lazy {
        com.limelight.binding.input.touch.TouchpadInputSettings(this)
    }

    fun updateTouchpadSensitivity(percent: Int) {
        touchpadInputSettings.setSensitivity(percent)
    }

    fun updateCrownWheelSpeed(speed: Int) {
        touchpadInputSettings.setWheelSpeed(speed)
    }

    fun shouldApplyCrownInputProfile(profileId: Long): Boolean =
        touchpadInputSettings.enterCrownProfile(profileId)

    fun setTouchMode(enableRelativeTouch: Boolean) {
        touchInputHandler.setTouchMode(enableRelativeTouch)
    }

    fun setEnhancedTouch(enableRelativeTouch: Boolean) {
        touchInputHandler.setEnhancedTouch(enableRelativeTouch)
    }

    override fun toggleKeyboard() {
        remoteImeController.toggleLocalKeyboard()
    }

    override fun onRemoteTextContext(context: RemoteTextContext) {
        if (!destroying && ::remoteImeController.isInitialized) {
            remoteImeController.handle(context)
        }
    }

    fun enableNativeMousePointer(enable: Boolean) {
        LimeLog.info("Setting native mouse pointer: $enable")
        prefConfig.enableNativeMousePointer = enable

        cursorVisible = prefConfig.usesSystemMousePointer
        setInputGrabState(if (enable) grabbedInput else true)
        if (cursorVisible && !absoluteMouseLocked) {
            val cursorOverlay = findViewById<CursorView>(R.id.cursorOverlay)
            cursorOverlay?.hide()
        }
        cursorServiceManager.refreshCursorMode()
    }

    fun setExternalMouseDesktopMode(enabled: Boolean) {
        val preferences = defaultPreferences()
        LegacySettingsModeStore(preferences).ensureTouchDefaults(
            packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        )
        prefConfig.absoluteMouseMode = enabled
        preferences.edit()
            .putBoolean(PreferenceConfiguration.ABSOLUTE_MOUSE_MODE_PREF_STRING, enabled)
            .putBoolean(PreferenceConfiguration.ENABLE_NATIVE_MOUSE_POINTER_PREF_STRING, true)
            .apply()
        enableNativeMousePointer(true)
    }

    fun resetThreeFingerPanZoomTransform() {
        panZoomHandler.resetTransform()
    }

    fun toggleExternalMouseDesktopMode() {
        // The shortcut can arrive on the evdev reader thread, which has no Looper.
        runOnUiThread {
            if (!prefConfig.supportsDesktopMouseMode) return@runOnUiThread
            val enabled = !prefConfig.absoluteMouseMode
            setExternalMouseDesktopMode(enabled)
            Toast.makeText(
                this,
                getString(
                    if (enabled) R.string.toast_absolute_mouse_mode_enabled
                    else R.string.toast_relative_mouse_mode_enabled
                ),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (usbForwarding?.consumes(event.device) == true) return true
        return touchInputHandler.handleMotionEvent(getMotionEventTargetView(), event) || super.onGenericMotionEvent(event)
    }

    override fun onGenericMotion(view: View, event: MotionEvent): Boolean {
        if (usbForwarding?.consumes(event.device) == true) return true
        return touchInputHandler.handleMotionEvent(view, event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        if (usbForwarding?.consumes(event.device) == true) return true
        if (event.action == MotionEvent.ACTION_DOWN) {
            if (!prefConfig.syncTouchEventWithDisplay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                view.requestUnbufferedDispatch(event)
            }
        }
        return touchInputHandler.handleMotionEvent(view, event)
    }

    /** Returns whether callbacks from [connection] still belong to this session. */
    private fun isCurrentStream(connection: NvConnection): Boolean =
        conn === connection && !destroying && !isFinishing && streamSession.hasAttemptedConnection

    override fun stageStarting(stage: String) {
        connectionCallbackHandler.stageStarting(stage)
    }

    override fun stageComplete(stage: String) {
        connectionCallbackHandler.stageComplete(stage)
    }

    override fun stageFailed(stage: String, portFlags: Int, errorCode: Int) {
        runOnUiThread {
            if (!streamSession.hasAttemptedConnection || destroying || isFinishing) return@runOnUiThread
            val connection = conn ?: return@runOnUiThread
            if (isChangingResolution) return@runOnUiThread
            val retryAppId = connection.startedAppId
            val instance = connection.startedInstance
            val retrySdr8 = instance > 0 && errorCode == -6410 && requestSdr10 &&
                retryAppId != StreamConfiguration.INVALID_APP_ID && !intent.hasExtra(EXTRA_SDR8_RETRY_APP_ID)
            if (retrySdr8) {
                // Enter the existing recreation path before teardown so the retained
                // LanDirect owner survives the one-shot retry with a fresh launch ticket.
                isChangingResolution = true
                intent.putExtra(EXTRA_SDR8_RETRY_APP_ID, retryAppId)
                intent.putExtra(EXTRA_SDR8_RETRY_INSTANCE, instance)
            }
            stopConnection(StreamStopReason.CONNECTION_TERMINATED)
            if (retrySdr8) {
                Toast.makeText(this, R.string.sdr10_fallback, Toast.LENGTH_LONG).show()
                recreateAfterResolutionChange()
                return@runOnUiThread
            }
            Thread { connectionCallbackHandler.stageFailed(stage, portFlags, errorCode, connection) }.start()
        }
    }

    override fun connectionTerminated(errorCode: Int) {
        // Decide on the same thread as frame completion; an earlier WAITING snapshot can go stale.
        runOnUiThread {
            if (destroying || isFinishing || !streamSession.hasAttemptedConnection || isChangingResolution ||
                resolutionSwitchController.connectionTerminated(errorCode)) return@runOnUiThread
            val connection = conn ?: return@runOnUiThread
            stopConnection(StreamStopReason.CONNECTION_TERMINATED)
            if (::remoteImeController.isInitialized) {
                remoteImeController.resetSession()
            }
            usbForwarding?.stopForeground()
            // The existing termination handler probes network connectivity before displaying UI.
            Thread { connectionCallbackHandler.connectionTerminated(errorCode, connection) }.start()
        }
    }

    override fun connectionStatusUpdate(connectionStatus: Int) {
        connectionCallbackHandler.connectionStatusUpdate(connectionStatus)
    }

    /** Accepted on the UI thread, together with connection resources and PiP state. */
    private fun onConnectionEstablished(): Boolean {
        if (!streamSession.markConnectionEstablished()) return false
        intent.removeExtra(EXTRA_SDR8_RETRY_APP_ID)
        intent.removeExtra(EXTRA_SDR8_RETRY_INSTANCE)
        conn?.let(::adoptResumedApp)
        refreshMetaKeyCaptureState()
        orientationManager.connected = true
        updatePipAutoEnter()
        return true
    }

    private fun adoptResumedApp(connection: NvConnection) {
        val appId = connection.resumedAppId ?: return
        if (appId == app.appId) return
        val cached = AppCacheManager(this).getAppInfo(computerUuid, appId)
        val name = if (appId == NvApp.DESKTOP_APP_ID) NvApp.DESKTOP_APP_NAME else "app"
        val currentApp = cached ?: NvApp(name, appId, false)
        app = currentApp
        appName = currentApp.appName
        intent.putExtra(EXTRA_APP_ID, appId)
        intent.putExtra(EXTRA_APP_NAME, currentApp.appName)
        intent.putExtra(EXTRA_APP_HDR, currentApp.isHdrSupported())
        val commands = currentApp.cmdList
        if (commands != null) intent.putExtra(EXTRA_APP_CMD, commands.toString())
        else intent.removeExtra(EXTRA_APP_CMD)
    }

    /**
     * 停止连接并清理相关资源。
     * 后台恢复保留保活服务，Surface 销毁和 onStop 的先后顺序不影响该决定。
     */
    private fun stopConnection(reason: StreamStopReason) {
        dolbyVisionRequestedForSession = false
        FramegenInterceptor.configureHdrMetadata(null)
        suspendAbsoluteMouseLock()
        if (::notificationOverlayManager.isInitialized) notificationOverlayManager.reset()
        if (::touchInputHandler.isInitialized) {
            touchInputHandler.releasePointerInput()
        }
        if (::keyboardInputHandler.isInitialized) {
            resetVirtualKeyboardInput()
            keyboardInputHandler.releaseForwardedKeys()
        }
        setMetaKeyCaptureState(false)
        val connection = conn
        connection?.requestStop()

        val wasConnected = connected
        val decision = streamSession.beginStop(
            reason = reason,
            isFinishing = isFinishing,
            resumeEnabled = isResumeStreamEnabled,
        )

        if (!decision.keepAliveService) cancelKeepAliveNotification()
        val directUse = directStreamUse
        directStreamUse = null
        // The retained Activity owner covers explicit resume and recreation. A terminal
        // protocol failure can release it before the error dialog is dismissed.
        if (reason == StreamStopReason.CONNECTION_TERMINATED && !isChangingResolution &&
            LanDirectRuntime.hasLaunchClaim(intent)) directRoute.release()
        stopAudioHapticsForStream()

        if (wasConnected) {
            orientationManager.connected = false
            updatePipAutoEnter()

            // 停止智能码率
            stopAdaptiveBitrate()

            controllerHandler?.stop()

            // 停止并释放 USB 控制器接管
            usbDriverServiceManager?.stopAndUnbind()

            // 停止麦克风流
            microphoneManager?.stopMicrophoneStream()

            // Update GameManager state to indicate we're no longer in game
            UiHelper.notifyStreamEnded(this)

            // Save current settings for this app before stopping connection
            val uuid = computerUuid
            if (uuid != null) {
                // Per-app last settings only carry the normal profile. The metered value is a
                // global network configuration and must not leak into the next unmetered launch.
                val settingsForApp = if (activeBitrateProfile == BitrateProfile.METERED) {
                    prefConfig.copy().apply { bitrate = normalBitrateForActiveSession }
                } else {
                    prefConfig
                }
                appSettingsManager?.saveAppLastSettings(uuid, app, settingsForApp)
            }

            // Restore host-composited cursor mode before native control-stream teardown.
            cursorServiceManager.stopService()
        }

        // A pending startup also needs teardown, even before connectionStarted().
        // Native shutdown remains off the UI thread.
        if (connection == null) {
            directUse?.close()
        } else {
            Thread {
                try {
                    connection.stop()
                } finally {
                    directUse?.close()
                }
            }.start()
        }
    }

    override fun connectionStarted() {
        runOnUiThread {
            if (destroying || isFinishing || !onConnectionEstablished()) return@runOnUiThread
            remoteImeController.resetSession()
            connectionCallbackHandler.connectionStarted()
            restoreCrownAiProfile()
            withUsbForwarding { it.startForeground() }
            if (!displayedFailureDialog && !pyrowaveFallbackDialogShown &&
                prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE &&
                !isPyrowaveSessionActive()
            ) {
                val codec = getDecoderFormatLabel()
                if (codec != "UNKNOWN") {
                    pyrowaveFallbackDialogShown = true
                    Dialog.displayDialog(
                        this, getString(R.string.conn_error_title),
                        getString(R.string.pyrowave_negotiation_fallback, codec), false,
                    )
                }
            }
            screenDs5TouchpadHostSupport = ScreenDs5HostSupport.UNKNOWN
            // Retries run first so pending arrivals populate the metadata cache;
            // the DS5 declaration then re-declares slot 0 with DualSense capabilities.
            controllerHandler.retryPendingControllerArrivals { screenDs5Touchpad.redeclareOnHost() }
            startClipboardSyncIfEnabled()
        }
    }

    private fun startClipboardSyncIfEnabled() {
        if (clipboardSyncManager != null) return
        // moonlight-common-c PR #5 does not advertise a feature flag; we rely on the
        // user opting in. If the host doesn't speak 0x5508 the native send returns
        // -2 and inbound packets simply never arrive — no observable harm.
        val wantText = prefConfig.enableClipboardSyncText
        val wantImage = prefConfig.enableClipboardSyncImage
        if (!wantText && !wantImage) return
        val mgr = ClipboardSyncManager(
            context = applicationContext,
            syncText = wantText,
            syncImage = wantImage,
            fileProviderAuthority = "$packageName.clipboard_fileprovider",
            // Lazily resolve NvHTTP each time so the manager outlives transient
            // disconnects without us caching a stale instance. conn is set
            // before connectionStarted fires, so this is safe at construction.
            nvHttpProvider = { conn?.createNvHttp() },
        )
        runCatching { mgr.start() }
            .onFailure { LimeLog.warning("Clipboard sync start failed: ${it.message}") }
            .onSuccess { clipboardSyncManager = mgr }
    }

    /** 启动智能码率（如设置已开启）。在连接建立后调用。*/
    fun startAdaptiveBitrateIfEnabled() {
        if (!prefConfig.enableAdaptiveBitrate) return
        if (adaptiveBitrateService != null) return
        val c = conn ?: return
        val service = AdaptiveBitrateService(
            nvHttpFactory = { c.createNvHttp() },
            statsProvider = {
                latestPerfInfo?.let { p ->
                    AdaptiveBitrateService.AbrStats(
                        packetLoss = p.lostFrameRate,
                        rttMs = (p.rttInfo shr 32).toInt(),
                        decodeFps = p.totalFps,
                        droppedFrames = 0
                    )
                }
            },
            onBitrateChanged = { kbps, _ ->
                // service 已成功通知服务端，仅同步本地配置
                c.applyBitrateLocally(kbps)
            }
        )
        service.start(prefConfig.bitrate, prefConfig.abrMode)
        adaptiveBitrateService = service
    }

    /** 停止智能码率，恢复初始码率。*/
    fun stopAdaptiveBitrate() {
        adaptiveBitrateService?.stop()
        adaptiveBitrateService = null
    }

    override fun onStart() {
        super.onStart()
        if (resolutionSwitchController.onStart()) return

        val stoppedVirtualControllerVisibility = restoreVirtualControllerAfterStop()

        if (!isStreamingActive && streamStartTime > 0) {
            lastActiveTime = System.currentTimeMillis()
            isStreamingActive = true
            LimeLog.info("串流时长计时恢复，之前累计: ${accumulatedStreamTime / 1000} 秒")
        }

        if (isExtremeResumeEnabled && connected) {
            LimeLog.info("Extreme Resume: Returning to foreground with active connection.")
            if (progressOverlay != null) {
                progressOverlay?.dismiss()
                progressOverlay = null
            }
            hideSystemUi(500)
            finalizeVirtualControllerAfterStop(stoppedVirtualControllerVisibility)
            return
        }

        if (streamSession.shouldResumeSession) {
            LimeLog.info("从后台恢复，正在快速重连...")
            Dialog.closeDialogs()
            displayedFailureDialog = false

            showProgressOverlay()

            try {
                prepareConnection()
            } catch (e: Exception) {
                LimeLog.severe("Failed to prepare connection: ${e.message}")
                finalizeVirtualControllerAfterStop(stoppedVirtualControllerVisibility)
                finish()
                return
            }

            // Keep Surface callbacks blocked until the new connection and renderer exist.
            if (streamSession.prepareForReconnect()) {
                orientationManager.connected = false
                streamView.requestLayout()
                streamView.invalidate()
            }
        }
        finalizeVirtualControllerAfterStop(stoppedVirtualControllerVisibility)
    }

    private fun restoreVirtualControllerAfterStop(): Boolean? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode) return null
        return virtualControllerVisibleBeforeStop
    }

    private fun finalizeVirtualControllerAfterStop(wasVisible: Boolean?) {
        if (wasVisible == null) return
        if (wasVisible && prefConfig.onscreenController) {
            virtualController?.show()
        } else {
            virtualController?.hide()
        }
        virtualControllerVisibleBeforeStop = null
    }

    override fun displayMessage(message: String) {
        runOnUiThread { Toast.makeText(this@Game, message, Toast.LENGTH_LONG).show() }
    }

    override fun displayTransientMessage(message: String) {
        if (!prefConfig.disableWarnings) displayMessage(message)
    }

    override fun rumble(controllerNumber: Short, lowFreqMotor: Short, highFreqMotor: Short) {
        LimeLog.info(String.format(null as Locale?, "Rumble on gamepad %d: %04x %04x", controllerNumber, lowFreqMotor, highFreqMotor))
        controllerManager?.elementController?.gameVibrator(lowFreqMotor, highFreqMotor)
        controllerHandler.handleRumble(controllerNumber, lowFreqMotor, highFreqMotor)
    }

    override fun rumbleTriggers(controllerNumber: Short, leftTrigger: Short, rightTrigger: Short) {
        LimeLog.info(String.format(null as Locale?, "Rumble on gamepad triggers %d: %04x %04x", controllerNumber, leftTrigger, rightTrigger))
        controllerHandler.handleRumbleTriggers(controllerNumber, leftTrigger, rightTrigger)
    }

    override fun setAdaptiveTriggers(
        controllerNumber: Short,
        eventFlags: Byte,
        typeLeft: Byte,
        typeRight: Byte,
        left: ByteArray,
        right: ByteArray
    ) {
        controllerHandler.handleSetAdaptiveTriggers(
            controllerNumber,
            eventFlags,
            typeLeft,
            typeRight,
            left,
            right
        )
    }

    internal fun shouldNotifySdr10Fallback(): Boolean =
        requestSdr10 && ((decoderRenderer?.getActiveVideoFormat() ?: 0) and MoonBridge.VIDEO_FORMAT_MASK_10BIT) == 0

    override fun setHdrMode(enabled: Boolean, hdrMetadata: ByteArray?) {
        if (requestSdr10) return
        LimeLog.info("Display HDR mode: ${if (enabled) "enabled" else "disabled"}")
        applyHdrOutputState(enabled)
        FramegenInterceptor.configureHdrMetadata(if (enabled) hdrMetadata else null)
        decoderRenderer?.setHdrMode(enabled, hdrMetadata)
    }

    /** Prepares the window/framegen path without fabricating a host HDR activation event. */
    internal fun prepareInitialHdrOutput() {
        if (!prefConfig.enableHdr || !negotiatedHdrEnabled) {
            LimeLog.info("Skipping initial HDR output preparation: HDR was not negotiated")
            return
        }
        LimeLog.info("Preparing initial HDR output state")
        applyHdrOutputState(true)
    }

    internal fun isNegotiatedHdrEnabled(): Boolean = negotiatedHdrEnabled

    private fun applyHdrOutputState(enabled: Boolean) {
        framegenInputHdrEnabled = enabled
        val framegenHdrMode = if (enabled) {
            HdrModePolicy.toProtocolMode(prefConfig.hdrMode)
        } else {
            MoonBridge.HDR_MODE_SDR
        }
        FramegenInterceptor.configureHdrMode(framegenHdrMode, shouldUseFullRangeHdr(framegenHdrMode))

        // Do not darken the overlay for frame-generation sessions that still present SDR.
        performanceOverlayManager?.setHdrPresentationOutputEnabled(enabled && !willFramegenOutputSdr())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            notifySystemHdrStatus(enabled)
        }
    }

    private fun notifySystemHdrStatus(hdrEnabled: Boolean) {
        runOnUiThread {
            try {
                val framegenSdrOutput = willFramegenOutputSdr()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.colorMode =
                        if (hdrEnabled && !framegenSdrOutput) {
                            ActivityInfo.COLOR_MODE_HDR
                        } else {
                            ActivityInfo.COLOR_MODE_DEFAULT
                        }
                }

                val params = window.attributes
                if (hdrEnabled && !framegenSdrOutput) {
                    if (prefConfig.enableHdrHighBrightness) {
                        params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                    }
                } else {
                    params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                window.attributes = params

                LimeLog.info(
                    "ColorOS HDR notification: hdr=${if (hdrEnabled) "enabled" else "disabled"} " +
                        "framegenSdr=$framegenSdrOutput"
                )
            } catch (e: Exception) {
                LimeLog.warning("Failed to notify ColorOS system HDR status: ${e.message}")
            }
        }
    }

    private fun willFramegenOutputSdr(): Boolean =
        (framegenCapture != null || pyrowaveFramegenActive || shouldUseFramegen()) && !framegenInputHdrEnabled

    private fun shouldUseFullRangeHdr(hdrMode: Int): Boolean {
        val preferredRange = decoderRenderer?.getPreferredColorRange()
            ?: ColorRangePolicy.fromPreference(prefConfig.fullRange)
        return ColorRangePolicy.isFullRangeHdr(hdrMode, preferredRange)
    }

    override fun setMotionEventState(controllerNumber: Short, motionType: Byte, reportRateHz: Short) {
        controllerHandler.handleSetMotionEventState(controllerNumber, motionType, reportRateHz)
    }

    override fun onResolutionChanged(width: Int, height: Int) {
        val alignedWidth = width and 1.inv()
        val alignedHeight = height and 1.inv()

        val baseWidth: Int
        val baseHeight: Int

        if (prefConfig.resolutionScale != 100) {
            baseWidth = (alignedWidth * 100 / prefConfig.resolutionScale) and 1.inv()
            baseHeight = (alignedHeight * 100 / prefConfig.resolutionScale) and 1.inv()
            LimeLog.info("Resolution scale conversion: actual=${alignedWidth}x${alignedHeight}, base=${baseWidth}x${baseHeight}, scale=${prefConfig.resolutionScale}%")
        } else {
            baseWidth = alignedWidth
            baseHeight = alignedHeight
        }

        if (isChangingResolution || !resolutionSwitchController.acceptsNotification(baseWidth, baseHeight)) return

        if (!receivedFirstVideoFrame && (baseWidth != prefConfig.width || baseHeight != prefConfig.height)) {
            LimeLog.info(
                "Ignoring stale pre-first-frame host resolution notice ${baseWidth}x${baseHeight} " +
                    "(expected ${prefConfig.width}x${prefConfig.height})"
            )
            return
        }

        // Keep the host notice separate from UI scaling. H.264 decoder sizing comes from the SPS.
        if (connected) {
            decoderRenderer?.onResolutionChanged(alignedWidth, alignedHeight)
        }

        runOnUiThread {
            // Only a confirmed frame may update display metadata during a switch. A pending
            // reconnect must retain the saved target even after its decoder wait was cancelled.
            if (destroying || isFinishing || isApplyingDisplaySettings) return@runOnUiThread
            cursorServiceManager.onStreamResolutionChanged(baseWidth, baseHeight)
            orientationManager.syncOrientationOnFirstFrame(baseWidth, baseHeight)
            if (prefConfig.width == baseWidth && prefConfig.height == baseHeight) return@runOnUiThread
            LimeLog.info("Resolution changed: ${prefConfig.width}x${prefConfig.height} -> ${baseWidth}x${baseHeight}")
            prefConfig.width = baseWidth
            prefConfig.height = baseHeight
            Toast.makeText(this, getString(R.string.host_resolution_changed, baseWidth, baseHeight), Toast.LENGTH_SHORT).show()
            orientationManager.onServerResolutionChanged(baseWidth > baseHeight)
            updateStreamViewSize(baseWidth, baseHeight)
            if (framegenCapture != null) {
                if (FramegenSettings.isCaptureResolutionSupported(baseWidth, baseHeight)) {
                    rearmFramegenCaptureAfterResolutionChange(baseWidth, baseHeight)
                } else {
                    setFramegenLiveMode(enabled = false, multiplierMode = null)
                }
            }
        }
    }

    override fun onCursorUpdate(
        flags: Int,
        shapeId: Int,
        width: Int,
        height: Int,
        hotspotX: Int,
        hotspotY: Int,
        bgraPixels: ByteArray?
    ) {
        cursorServiceManager.onCursorUpdate(
            flags,
            shapeId,
            width,
            height,
            hotspotX,
            hotspotY,
            bgraPixels
        )
    }

    private fun syncGlobalUpscaleSettingsToNative(prefs: SharedPreferences = defaultPreferences()) {
        val unlocked = com.limelight.preferences.DeveloperUnlockSettings.isUnlocked(prefs)
        FramegenInterceptor.configureGlobalUpscaleEnabled(
            unlocked && FramegenSettings.isGlobalUpscaleEnabled(prefs)
        )
        FramegenInterceptor.configureUpscaleMode(
            FramegenSettings.upscaleModeCode(prefs)
        )
    }

    private fun updateStreamViewSize(width: Int, height: Int, forceFixedSize: Boolean) {
        val screenSize = Point()
        currentTargetDisplay.getRealSize(screenSize)

        val exceedsScreenSize = width > screenSize.x || height > screenSize.y
        val useFixedSize = prefConfig.stretchVideo || (forceFixedSize && !exceedsScreenSize)
        val prefs = defaultPreferences()
        val pyrowaveSelected = prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE
        val unlocked = com.limelight.preferences.DeveloperUnlockSettings.isUnlocked(prefs)
        val pyrowaveWantsPhysicalSurface = pyrowaveSelected &&
            unlocked &&
            FramegenSettings.isSpatialUpscalerSelected(prefs) &&
            !PyrowaveFramegenPolicy.isNativeVividMode(prefConfig.hdrMode) &&
            (FramegenSettings.isGlobalUpscaleEnabled(prefs) || shouldUseFramegen(prefs))

        if (useFixedSize) {
            if (pyrowaveWantsPhysicalSurface) {
                // Keep PyroWave's Vulkan swapchain at physical display content size so
                // 1x/ZeroFG SGSR1/FSR1 actually upscales instead of being locked to stream size.
                streamView.holder.setSizeFromLayout()
                streamView.setDesiredAspectRatio(
                    if (prefConfig.stretchVideo) 0.0 else width.toDouble() / height
                )
                streamView.requestLayout()
                LimeLog.info(
                    "PyroWave spatial upscale: keeping physical surface size for ${width}x${height} " +
                        "(screen: ${screenSize.x}x${screenSize.y}, stretch=${prefConfig.stretchVideo})"
                )
            } else {
                streamView.setDesiredAspectRatio(0.0)
                streamView.holder.setFixedSize(width, height)
                LimeLog.info("Set fixed surface size: ${width}x${height} (screen: ${screenSize.x}x${screenSize.y})")
            }
            if (::framegenView.isInitialized) {
                // Never lock framegenView to stream fixed size: Vulkan swapchain must retain
                // physical display content resolution so SGSR1/FSR1 actually upscales to panel pixels.
                framegenView.holder.setSizeFromLayout()
                framegenView.setDesiredAspectRatio(
                    if (prefConfig.stretchVideo) 0.0 else width.toDouble() / height
                )
                framegenView.requestLayout()
            }
        } else {
            if (exceedsScreenSize) {
                LimeLog.info("Host resolution ${width}x${height} exceeds screen size ${screenSize.x}x${screenSize.y}, using aspect ratio scaling")
            }
            streamView.holder.setSizeFromLayout()
            streamView.setDesiredAspectRatio(width.toDouble() / height)
            streamView.requestLayout()
            if (::framegenView.isInitialized) {
                framegenView.holder.setSizeFromLayout()
                framegenView.setDesiredAspectRatio(width.toDouble() / height)
                framegenView.requestLayout()
            }
        }
    }

    private fun updateStreamViewSize(width: Int, height: Int) {
        updateStreamViewSize(width, height, false)
    }

    override fun setControllerLED(controllerNumber: Short, r: Byte, g: Byte, b: Byte) {
        controllerHandler.handleSetControllerLED(controllerNumber, r, g, b)
    }

    override fun ds5HapticsIr(frame: com.limelight.nvstream.Ds5HapticsIrFrame) {
        controllerHandler.handleDs5HapticsIr(frame)
    }

    override fun ds5HapticsIrExtended(frame: com.limelight.nvstream.Ds5HapticsIrExtendedFrame) {
        controllerHandler.handleDs5HapticsIrExtended(frame)
    }

    override fun ds5HapticsPcm(frame: Ds5HapticsPcmFrame) {
        controllerHandler.handleDs5HapticsPcm(frame)
    }

    override fun ds5HapticsState(controllerNumber: Short, state: Ds5HapticsState) {
        controllerHandler.handleDs5HapticsState(controllerNumber, state)
    }

    private fun runWhenFramegenSurfaceReady(generation: Int, onReady: (Surface) -> Unit) {
        if (!::framegenView.isInitialized) {
            return
        }
        framegenView.visibility = View.VISIBLE
        val existingSurface = framegenView.holder.surface
        if (framegenSurfaceCreated && existingSurface != null && existingSurface.isValid) {
            pendingFramegenSurfaceAction = null
            onReady(existingSurface)
        } else {
            pendingFramegenSurfaceAction = generation to onReady
        }
    }

    private fun prepareFramegenSurface(showEnabledToast: Boolean) {
        releaseFramegenCapture()
        syncGlobalUpscaleSettingsToNative()

        if (isExternalDisplayActive()) {
            if (::framegenView.isInitialized) {
                framegenView.visibility = View.GONE
            }
            configureFramegenOutputSurface(null)
            LimeLog.info("Framegen disabled on external display; using direct decoder output")
            return
        }

        val (contentW, contentH) = computeTargetContentSize(prefConfig.width, prefConfig.height)
        val config = FramegenRuntimePlanner.configForStream(
            defaultPreferences(),
            prefConfig.width,
            prefConfig.height,
            prefConfig.fps,
            framegenInputHdrEnabled,
            prefConfig.hdrMode,
            shouldUseFullRangeHdr(prefConfig.hdrMode),
            maxDisplayRefreshRateFps(),
            contentWidth = contentW,
            contentHeight = contentH
        ) ?: return
        val pyrowaveSelected = prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE
        if (config.pureUpscaleOnly && (pyrowaveSelected || isMediaCodecDolbyVisionActive())) {
            framegenPureUpscaleActive = false
            return
        }
        applyFramegenConfig(config)

        if (pyrowaveSelected) {
            val allowed = PyrowaveFramegenPolicy.isAllowed(
                useZeroFgBackend = FramegenSettings.isZeroFgBackend(defaultPreferences()),
                isExternalDisplay = isExternalDisplayActive(),
                isNativeVivid = PyrowaveFramegenPolicy.isNativeVividMode(prefConfig.hdrMode) ||
                    decoderRenderer?.isPyrowaveNativeVividActive() == true,
                inputFps = prefConfig.fps,
                width = prefConfig.width,
                height = prefConfig.height
            ) && PyrowaveFramegenPolicy.isHdrModeSupportedWithZeroFg(prefConfig.hdrMode)
            if (::framegenView.isInitialized) {
                framegenView.visibility = View.GONE
            }
            if (!allowed) {
                pyrowaveFramegenActive = false
                decoderRenderer?.setPyrowaveFramegenEnabled(false)
                LimeLog.info("PyroWave ZeroFG disabled for current stream policy; keeping direct output")
                return
            }
            pyrowaveFramegenActive = true
            decoderRenderer?.setPyrowaveFramegenEnabled(true)
            updateWindowRefreshRateHint(config.presentationFps)
            LimeLog.info(
                "PyroWave ZeroFG armed ${prefConfig.width}x${prefConfig.height} " +
                    "fps=${config.presentationFps} hdrIn=${config.inputHdrEnabled}"
            )
            if (showEnabledToast && !framegenEnabledToastShown) {
                framegenEnabledToastShown = true
                runOnUiThread {
                    Toast.makeText(this, R.string.toast_framegen_stream_enabled, Toast.LENGTH_LONG).show()
                }
            }
            return
        }

        decoderRenderer?.setFramegenCaptureSwitchReady(false)

        val capture = FramegenCapture.create(
            prefConfig.width,
            prefConfig.height,
            onFallbackToDirect = { reason ->
                runOnUiThread {
                    if (isFinishing || destroying) return@runOnUiThread
                    if (framegenCapture == null) return@runOnUiThread
                    LimeLog.warning("Framegen auto-fallback to direct output requested: $reason")
                    val fallbackOk = setFramegenLiveMode(enabled = false, multiplierMode = null)
                    if (!fallbackOk) {
                        // Force-teardown capture if codec switch-back reported failure during boot fault.
                        completeLiveDisableTeardown(defaultPreferences(), lateCompletion = false)
                    }
                    Toast.makeText(
                        this,
                        R.string.toast_framegen_turnip_mediacodec_fallback,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
        if (capture == null) {
            configureFramegenOutputSurface(null)
            LimeLog.warning("Framegen capture unavailable; using direct decoder output")
            return
        }

        framegenCapture = capture
        framegenPureUpscaleActive = config.pureUpscaleOnly
        decoderRenderer?.framegenSurface = capture.surface
        updateFramegenViewFrameRateCategory(true)
        val gen = framegenSurfaceGeneration.incrementAndGet()
        runWhenFramegenSurfaceReady(gen) { overlaySurface ->
            prewarmFramegen(overlaySurface, gen)
        }

        LimeLog.info(
            "Framegen capture armed ${prefConfig.width}x${prefConfig.height} " +
                "fps=${config.presentationFps} hdrIn=${config.inputHdrEnabled} " +
                "pureUpscale=${config.pureUpscaleOnly} content=${contentW}x${contentH}"
        )
        if (showEnabledToast && !config.pureUpscaleOnly && !framegenEnabledToastShown) {
            framegenEnabledToastShown = true
            runOnUiThread {
                Toast.makeText(this, R.string.toast_framegen_stream_enabled, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun applyFramegenConfig(config: FramegenRuntimeConfig) {
        val prefs = defaultPreferences()
        FramegenVulkanDriverManager.syncToNative(this, prefs)
        val unlocked = com.limelight.preferences.DeveloperUnlockSettings.isUnlocked(prefs)
        FramegenInterceptor.configureGlobalUpscaleEnabled(
            unlocked && FramegenSettings.isGlobalUpscaleEnabled(prefs)
        )
        FramegenInterceptor.configurePureUpscaleOnly(config.pureUpscaleOnly)
        FramegenInterceptor.configureBackend(config.backendCode)
        FramegenInterceptor.configureMultiplierMode(config.multiplierModeCode)
        FramegenInterceptor.configureZeroPacer(config.zeroPacerEnabled)
        FramegenInterceptor.configureSwapchainPresentModes(
            config.sdrPresentModeCode,
            config.hdrPresentModeCode
        )
        FramegenInterceptor.configureUpscaleMode(config.upscaleModeCode)
        if (config.losslessDllPath.isNotBlank()) {
            FramegenInterceptor.configureLosslessDllPath(config.losslessDllPath)
        }
        FramegenInterceptor.configureHdrMode(config.inputHdrMode, config.inputHdrFullRange)
        FramegenInterceptor.configureOutputFrameRate(config.presentationFps)
        FramegenInterceptor.configureTuning(
            config.internalWidth,
            config.presentMode,
            config.slowFrameThresholdMs,
            config.presentQueueMax,
            config.allowAdaptiveWithoutDoubling
        )
        framegenAdaptiveController.configure(
            FramegenAdaptiveController.Config(
                inputFps = config.inputFps,
                presentationFps = config.presentationFps,
                adaptiveEnabled = config.adaptiveEnabled,
                allowAdaptiveWithoutDoubling = config.allowAdaptiveWithoutDoubling,
                internalWidth = config.internalWidth,
                presentMode = config.presentMode,
                slowFrameThresholdMs = config.slowFrameThresholdMs,
                presentQueueMax = config.presentQueueMax
            )
        )
    }

    private fun rearmFramegenCaptureAfterResolutionChange(width: Int, height: Int) {
        val prefs = defaultPreferences()
        if (isExternalDisplayActive()) {
            setFramegenLiveMode(enabled = false, multiplierMode = null)
            return
        }
        val (contentW, contentH) = computeTargetContentSize(width, height)
        val config = FramegenRuntimePlanner.configForStream(
            prefs,
            width,
            height,
            prefConfig.fps,
            framegenInputHdrEnabled,
            prefConfig.hdrMode,
            shouldUseFullRangeHdr(prefConfig.hdrMode),
            maxDisplayRefreshRateFps(),
            contentWidth = contentW,
            contentHeight = contentH
        ) ?: run {
            setFramegenLiveMode(enabled = false, multiplierMode = null)
            return
        }
        if (config.pureUpscaleOnly && isMediaCodecDolbyVisionActive()) {
            setFramegenLiveMode(enabled = false, multiplierMode = null)
            return
        }
        LimeLog.info("Re-arming FramegenCapture after live host resolution change -> ${width}x${height}")
        val switchedBack = decoderRenderer?.switchToDirectOutputSurfaceLive(
            onLateComplete = { lateSucceeded, releaseInFlight ->
                if (!lateSucceeded) {
                    releaseInFlight()
                    return@switchToDirectOutputSurfaceLive
                }
                try {
                    runOnUiThread {
                        try {
                            if (!isFinishing && !destroying) {
                                completeLiveDisableTeardown(prefs, lateCompletion = true)
                            }
                        } finally {
                            releaseInFlight()
                        }
                    }
                } catch (t: Throwable) {
                    LimeLog.warning(
                        "Framegen resolution re-arm late disable dispatch failed: " +
                            "${t.javaClass.simpleName}: ${t.message}"
                    )
                    releaseInFlight()
                }
            }
        ) ?: true
        if (!switchedBack) {
            LimeLog.warning("Framegen resolution re-arm deferred: codec switch back to direct surface failed")
            return
        }
        val oldCapture = framegenCapture
        framegenCapture = null
        framegenAdaptiveController.reset()
        decoderRenderer?.setFramegenCaptureSwitchReady(false)
        val prevGen = framegenSurfaceGeneration.incrementAndGet()
        pendingFramegenSurfaceAction = null
        enqueueFramegenSurfaceTask {
            if (framegenSurfaceGeneration.get() == prevGen) {
                FramegenInterceptor.configureOutputSurface(null)
                FramegenInterceptor.nativeResetFrameCounter()
            }
            runOnUiThread {
                oldCapture?.release()
            }
        }
        applyFramegenConfig(config)
        val newCapture = FramegenCapture.create(width, height)
        if (newCapture == null) {
            if (::framegenView.isInitialized) {
                framegenView.visibility = View.GONE
            }
            updateFramegenViewFrameRateCategory(false)
            updateWindowRefreshRateHint(prefConfig.fps, restoreStartupMode = true)
            LimeLog.warning("Framegen capture recreate failed for ${width}x${height}; staying on direct output")
            return
        }
        framegenCapture = newCapture
        decoderRenderer?.armLiveFramegenCaptureSwitch(newCapture.surface)
        updateFramegenViewFrameRateCategory(true)
        val gen = framegenSurfaceGeneration.incrementAndGet()
        runWhenFramegenSurfaceReady(gen) { overlaySurface ->
            prewarmFramegen(overlaySurface, gen, revertOnFailure = true)
        }
        updateWindowRefreshRateHint(config.presentationFps)
    }

    data class FramegenMenuState(
        val available: Boolean,
        val unavailableReasonRes: Int?,
        val activeMode: String,
        val useZeroFg: Boolean = true
    )

    fun getFramegenMenuState(): FramegenMenuState {
        val prefs = defaultPreferences()
        val useZeroFg = FramegenSettings.isZeroFgBackend(prefs)
        val unavailableReason = resolveFramegenUnavailableReason(prefs)
        val activeMode = FramegenRuntimePlanner.activeMenuMode(
            captureActive = (framegenCapture != null && !framegenPureUpscaleActive) || pyrowaveFramegenActive,
            multiplierMode = FramegenSettings.multiplierMode(prefs),
            useZeroFg = useZeroFg
        )
        return FramegenMenuState(
            available = unavailableReason == null,
            unavailableReasonRes = unavailableReason,
            activeMode = activeMode,
            useZeroFg = useZeroFg
        )
    }

    private fun resolveFramegenUnavailableReason(prefs: SharedPreferences): Int? {
        if (!FramegenInterceptor.isAvailable() || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return R.string.game_menu_framegen_unavailable_generic
        }
        val pyrowaveSelected = prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE
        val isNativeVivid = pyrowaveSelected && (
            PyrowaveFramegenPolicy.isNativeVividMode(prefConfig.hdrMode) ||
                decoderRenderer?.isPyrowaveNativeVividActive() == true
            )
        when (PyrowaveFramegenPolicy.resolveUnavailableReason(
            pyrowaveSelected = pyrowaveSelected,
            useZeroFgBackend = FramegenSettings.isZeroFgBackend(prefs),
            isExternalDisplay = isExternalDisplayActive(),
            isNativeVivid = isNativeVivid,
            inputFps = prefConfig.fps,
            width = prefConfig.width,
            height = prefConfig.height
        )) {
            "pyrowave" -> return R.string.game_menu_framegen_unavailable_pyrowave
            "external_display", "fps_cap" -> return R.string.game_menu_framegen_unavailable_generic
            "resolution" -> return R.string.game_menu_framegen_unavailable_resolution
        }
        if (isExternalDisplayActive()) {
            return R.string.game_menu_framegen_unavailable_generic
        }
        if (!FramegenSettings.isCaptureResolutionSupported(prefConfig.width, prefConfig.height)) {
            return R.string.game_menu_framegen_unavailable_resolution
        }
        if (prefConfig.fps >= FramegenSettings.MAX_PRESENTATION_FPS ||
            (prefConfig.fps !in 1..FramegenRuntimePlanner.MAX_DOUBLING_INPUT_FPS &&
                !FramegenSettings.isAdaptiveEnabled(prefs))
        ) {
            return R.string.game_menu_framegen_unavailable_generic
        }
        if (!pyrowaveSelected && (decoderRenderer?.isDolbyVisionActive() == true ||
            (dolbyVisionRequestedForSession && framegenCapture == null))) {
            return R.string.game_menu_framegen_unavailable_hdr
        }
        if (!FramegenSettings.isReadyForUser(prefs)) {
            return if (FramegenSettings.isZeroFgBackend(prefs)) {
                R.string.game_menu_framegen_unavailable_unlock
            } else {
                R.string.game_menu_framegen_unavailable_dll
            }
        }
        return null
    }

    private fun completeLiveDisableTeardown(prefs: SharedPreferences, lateCompletion: Boolean) {
        framegenLiveDisabledInSession = true
        framegenPureUpscaleActive = false
        prefs.edit().putBoolean(FramegenSettings.PREF_ENABLED, false).apply()
        val gen = framegenSurfaceGeneration.incrementAndGet()
        pendingFramegenSurfaceAction = null
        val oldCapture = framegenCapture
        framegenCapture = null
        framegenAdaptiveController.reset()
        enqueueFramegenSurfaceTask {
            if (framegenSurfaceGeneration.get() == gen) {
                FramegenInterceptor.configureOutputSurface(null)
                FramegenInterceptor.nativeResetFrameCounter()
            }
            runOnUiThread {
                if (framegenSurfaceGeneration.get() == gen && ::framegenView.isInitialized) {
                    framegenView.visibility = View.GONE
                }
                oldCapture?.release()
            }
        }
        updateFramegenViewFrameRateCategory(false)
        updateWindowRefreshRateHint(prefConfig.fps, restoreStartupMode = true)
        if (lateCompletion) {
            LimeLog.info("Framegen live disable completed late; tore down capture (gen=$gen)")
        } else {
            LimeLog.info("Framegen live disabled cleanly (gen=$gen)")
        }
    }

    fun setFramegenLiveMode(enabled: Boolean, multiplierMode: String?): Boolean {
        val prefs = defaultPreferences()
        if (prefConfig.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE) {
            if (!enabled) {
                framegenLiveDisabledInSession = true
                pyrowaveFramegenActive = false
                prefs.edit().putBoolean(FramegenSettings.PREF_ENABLED, false).apply()
                decoderRenderer?.setPyrowaveFramegenEnabled(false)
                updateWindowRefreshRateHint(prefConfig.fps, restoreStartupMode = true)
                LimeLog.info("PyroWave ZeroFG live disabled")
                return true
            }
            val unavailableReason = resolveFramegenUnavailableReason(prefs)
            if (unavailableReason != null) {
                runOnUiThread {
                    Toast.makeText(this, unavailableReason, Toast.LENGTH_LONG).show()
                }
                return false
            }
            val targetMode = when (multiplierMode) {
                FramegenSettings.MULTIPLIER_3X -> FramegenSettings.MULTIPLIER_3X
                FramegenSettings.MULTIPLIER_4X -> FramegenSettings.MULTIPLIER_4X
                FramegenSettings.MULTIPLIER_ADAPTIVE -> FramegenSettings.MULTIPLIER_ADAPTIVE
                else -> FramegenSettings.MULTIPLIER_2X
            }
            val targetFps = FramegenRuntimePlanner.computePresentationFps(
                inputFps = prefConfig.fps,
                useZeroFg = true,
                multiplierMode = targetMode,
                maxDisplayFps = maxDisplayRefreshRateFps()
            )
            val modeCode = FramegenSettings.multiplierModeCode(targetMode)
            val zeroPacerEnabled = FramegenSettings.isZeroPacerEnabled(prefs)
            val sdrPresentModeCode = FramegenSettings.sdrPresentModeCode(prefs)
            val hdrPresentModeCode = FramegenSettings.hdrPresentModeCode(prefs)
            val upscaleModeCode = FramegenSettings.upscaleModeCode(prefs)
            val internalWidth = FramegenSettings.resolveInternalWidth(prefs, prefConfig.width)
            val presentMode = if (prefs.getBoolean(FramegenSettings.PREF_PRESENT_REAL_FIRST, false)) 1 else 0
            val slowThresholdMs = prefs.getInt(
                FramegenSettings.PREF_SLOW_THRESHOLD_MS,
                FramegenSettings.DEFAULT_SLOW_THRESHOLD_MS
            )
            val targetQueueMax = FramegenSettings.resolveQueueMax(
                FramegenSettings.DEFAULT_PRESENT_QUEUE_MAX,
                targetMode,
                true
            )
            prefs.edit()
                .putBoolean(FramegenSettings.PREF_ENABLED, true)
                .putString(FramegenSettings.PREF_MULTIPLIER_MODE, targetMode)
                .apply()
            framegenLiveDisabledInSession = false
            pyrowaveFramegenActive = true
            enqueueFramegenSurfaceTask {
                FramegenInterceptor.configureBackend(FramegenInterceptor.BACKEND_ZEROFG)
                FramegenInterceptor.configureMultiplierMode(modeCode)
                FramegenInterceptor.configureZeroPacer(zeroPacerEnabled)
                FramegenInterceptor.configureSwapchainPresentModes(
                    sdrPresentModeCode,
                    hdrPresentModeCode
                )
                FramegenInterceptor.configureUpscaleMode(upscaleModeCode)
                FramegenInterceptor.configureOutputFrameRate(targetFps)
                FramegenInterceptor.configureTuning(
                    internalWidth,
                    presentMode,
                    slowThresholdMs,
                    targetQueueMax,
                    false
                )
            }
            decoderRenderer?.setPyrowaveFramegenEnabled(true)
            updateWindowRefreshRateHint(targetFps)
            LimeLog.info("PyroWave ZeroFG live mode -> $targetMode targetFps=$targetFps")
            return true
        }
        if (decoderRenderer?.isLiveDisableInFlight() == true) {
            LimeLog.warning("Framegen live switch ignored: previous live disable is still running")
            runOnUiThread {
                Toast.makeText(this, R.string.toast_framegen_live_switch_failed, Toast.LENGTH_LONG).show()
            }
            return false
        }
        if (!enabled) {
            if (framegenCapture == null) {
                framegenLiveDisabledInSession = true
                pendingFramegenSurfaceAction = null
                if (::framegenView.isInitialized) {
                    framegenView.visibility = View.GONE
                }
                prefs.edit().putBoolean(FramegenSettings.PREF_ENABLED, false).apply()
                updateFramegenViewFrameRateCategory(false)
                updateWindowRefreshRateHint(prefConfig.fps, restoreStartupMode = true)
                return true
            }

            // Switch MediaCodec back to the clean primary streamView FIRST.
            // If that fails (or times out while still running), NEVER release FramegenCapture
            // or hide framegenView immediately; instead complete teardown only if the running
            // switch later reports success for this same generation and capture instance.
            val genAtAttempt = framegenSurfaceGeneration.get()
            val captureAtAttempt = framegenCapture
            val switchedBack = decoderRenderer?.switchToDirectOutputSurfaceLive(
                onLateComplete = { succeeded, releaseInFlight ->
                    try {
                        runOnUiThread {
                            try {
                                if (!succeeded || isFinishing || destroying) {
                                    LimeLog.warning(
                                        "Framegen live disable late completion ignored " +
                                            "(succeeded=$succeeded, finishing=$isFinishing, destroying=$destroying)"
                                    )
                                    return@runOnUiThread
                                }
                                if (framegenSurfaceGeneration.get() != genAtAttempt ||
                                    framegenCapture !== captureAtAttempt
                                ) {
                                    LimeLog.warning(
                                        "Framegen live disable late completion stale; skipping teardown " +
                                            "(gen=${framegenSurfaceGeneration.get()} expected=$genAtAttempt)"
                                    )
                                    return@runOnUiThread
                                }
                                completeLiveDisableTeardown(prefs, lateCompletion = true)
                            } finally {
                                releaseInFlight()
                            }
                        }
                    } catch (t: Throwable) {
                        LimeLog.warning(
                            "Framegen live disable late completion dispatch failed: " +
                                "${t.javaClass.simpleName}: ${t.message}"
                        )
                        releaseInFlight()
                    }
                }
            ) ?: true
            if (!switchedBack) {
                LimeLog.warning("Framegen live disable aborted: codec switch back failed; keeping capture alive")
                runOnUiThread {
                    Toast.makeText(this, R.string.toast_framegen_live_switch_failed, Toast.LENGTH_LONG).show()
                }
                return false
            }

            completeLiveDisableTeardown(prefs, lateCompletion = false)
            return true
        }

        val unavailableReason = resolveFramegenUnavailableReason(prefs)
        if (unavailableReason != null) {
            runOnUiThread {
                Toast.makeText(this, unavailableReason, Toast.LENGTH_LONG).show()
            }
            return false
        }

        val targetMode = when (multiplierMode) {
            FramegenSettings.MULTIPLIER_3X -> FramegenSettings.MULTIPLIER_3X
            FramegenSettings.MULTIPLIER_4X -> FramegenSettings.MULTIPLIER_4X
            FramegenSettings.MULTIPLIER_ADAPTIVE -> FramegenSettings.MULTIPLIER_ADAPTIVE
            else -> FramegenSettings.MULTIPLIER_2X
        }
        val useZeroFg = FramegenSettings.isZeroFgBackend(prefs)
        val maxDisplayFps = maxDisplayRefreshRateFps()
        val targetFps = FramegenRuntimePlanner.computePresentationFps(
            inputFps = prefConfig.fps,
            useZeroFg = useZeroFg,
            multiplierMode = targetMode,
            maxDisplayFps = maxDisplayFps
        )
        val targetQueueMax = FramegenSettings.resolveQueueMax(
            FramegenSettings.DEFAULT_PRESENT_QUEUE_MAX,
            targetMode,
            useZeroFg
        )
        val zeroPacerEnabled = FramegenSettings.isZeroPacerEnabled(prefs)
        val sdrPresentModeCode = FramegenSettings.sdrPresentModeCode(prefs)
        val hdrPresentModeCode = FramegenSettings.hdrPresentModeCode(prefs)
        val upscaleModeCode = FramegenSettings.upscaleModeCode(prefs)
        val internalWidth = FramegenSettings.resolveInternalWidth(prefs, prefConfig.width)
        val presentMode = if (prefs.getBoolean(FramegenSettings.PREF_PRESENT_REAL_FIRST, false)) 1 else 0
        val slowThresholdMs = prefs.getInt(
            FramegenSettings.PREF_SLOW_THRESHOLD_MS,
            FramegenSettings.DEFAULT_SLOW_THRESHOLD_MS
        )
        val adaptiveEnabled = FramegenSettings.isAdaptiveEnabled(prefs)

        // Case A: already active — hot-switch multiplier without recreating ImageReader/decoder.
        if (framegenCapture != null) {
            framegenLiveDisabledInSession = false
            framegenPureUpscaleActive = false
            prefs.edit()
                .putBoolean(FramegenSettings.PREF_ENABLED, true)
                .putString(FramegenSettings.PREF_MULTIPLIER_MODE, targetMode)
                .apply()
            val modeCode = FramegenSettings.multiplierModeCode(targetMode)
            val gen = framegenSurfaceGeneration.get()
            enqueueFramegenSurfaceTask {
                if (framegenSurfaceGeneration.get() == gen) {
                    FramegenInterceptor.configurePureUpscaleOnly(false)
                    FramegenInterceptor.configureMultiplierMode(modeCode)
                    FramegenInterceptor.configureZeroPacer(zeroPacerEnabled)
                    FramegenInterceptor.configureSwapchainPresentModes(
                        sdrPresentModeCode,
                        hdrPresentModeCode
                    )
                    FramegenInterceptor.configureUpscaleMode(upscaleModeCode)
                    FramegenInterceptor.configureOutputFrameRate(targetFps)
                    FramegenInterceptor.configureTuning(
                        internalWidth,
                        presentMode,
                        slowThresholdMs,
                        targetQueueMax,
                        false
                    )
                }
            }
            framegenAdaptiveController.configure(
                FramegenAdaptiveController.Config(
                    inputFps = prefConfig.fps,
                    presentationFps = targetFps,
                    adaptiveEnabled = adaptiveEnabled,
                    allowAdaptiveWithoutDoubling = false,
                    internalWidth = internalWidth,
                    presentMode = presentMode,
                    slowFrameThresholdMs = slowThresholdMs,
                    presentQueueMax = targetQueueMax
                )
            )
            updateFramegenViewFrameRateCategory(true)
            updateWindowRefreshRateHint(targetFps)
            LimeLog.info("Framegen live multiplier -> $targetMode targetFps=$targetFps qMax=$targetQueueMax")
            return true
        }

        // Case C: enable mid-stream using the dedicated framegenView overlay Surface.
        if (!::framegenView.isInitialized || !surfaceCreated) {
            runOnUiThread {
                Toast.makeText(this, R.string.toast_framegen_live_switch_failed, Toast.LENGTH_SHORT).show()
            }
            return false
        }

        prefs.edit()
            .putBoolean(FramegenSettings.PREF_ENABLED, true)
            .putString(FramegenSettings.PREF_MULTIPLIER_MODE, targetMode)
            .apply()

        val config = FramegenRuntimePlanner.configForStream(
            prefs,
            prefConfig.width,
            prefConfig.height,
            prefConfig.fps,
            framegenInputHdrEnabled,
            prefConfig.hdrMode,
            shouldUseFullRangeHdr(prefConfig.hdrMode),
            maxDisplayFps
        ) ?: run {
            prefs.edit().putBoolean(FramegenSettings.PREF_ENABLED, false).apply()
            runOnUiThread {
                Toast.makeText(this, R.string.toast_framegen_live_switch_failed, Toast.LENGTH_SHORT).show()
            }
            return false
        }

        val capture = FramegenCapture.create(
            prefConfig.width,
            prefConfig.height,
            onFallbackToDirect = { reason ->
                runOnUiThread {
                    if (isFinishing || destroying) return@runOnUiThread
                    if (framegenCapture == null) return@runOnUiThread
                    LimeLog.warning("Framegen auto-fallback to direct output requested: $reason")
                    val fallbackOk = setFramegenLiveMode(enabled = false, multiplierMode = null)
                    if (!fallbackOk) {
                        // Force-teardown capture if codec switch-back reported failure during boot fault.
                        completeLiveDisableTeardown(defaultPreferences(), lateCompletion = false)
                    }
                    Toast.makeText(
                        this,
                        R.string.toast_framegen_turnip_mediacodec_fallback,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
        if (capture == null) {
            prefs.edit().putBoolean(FramegenSettings.PREF_ENABLED, false).apply()
            runOnUiThread {
                Toast.makeText(this, R.string.toast_framegen_live_switch_failed, Toast.LENGTH_SHORT).show()
            }
            return false
        }

        applyFramegenConfig(config)
        framegenLiveDisabledInSession = false
        framegenCapture = capture
        decoderRenderer?.armLiveFramegenCaptureSwitch(capture.surface)
        val gen = framegenSurfaceGeneration.incrementAndGet()
        runWhenFramegenSurfaceReady(gen) { overlaySurface ->
            prewarmFramegen(overlaySurface, gen, revertOnFailure = true)
        }
        updateFramegenViewFrameRateCategory(true)
        updateWindowRefreshRateHint(config.presentationFps)
        LimeLog.info("Framegen live enabled mode=$targetMode targetFps=${config.presentationFps} gen=$gen")
        return true
    }

    private fun updateFramegenViewFrameRateCategory(active: Boolean) {
        if (Build.VERSION.SDK_INT < 35 || !::framegenView.isInitialized) {
            return
        }
        runOnUiThread {
            if (!::framegenView.isInitialized) {
                return@runOnUiThread
            }
            framegenView.requestedFrameRate = if (active) {
                View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
            } else {
                View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            }
            LimeLog.info("FramegenView requestedFrameRate=${framegenView.requestedFrameRate} (active=$active)")
        }
    }

    private fun updateWindowRefreshRateHint(
        targetFps: Int,
        restoreStartupMode: Boolean = false
    ) {
        if (targetDisplayResolver.isExternalDisplaySelected() || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return
        }
        if (restoreStartupMode) {
            val startupSelection = selectedDisplayMode
            if (startupSelection != null) {
                runOnUiThread {
                    if (!isFinishing && !destroying) {
                        DisplayModeWindowApplier.apply(window, startupSelection)
                    }
                }
                return
            }
        }
        val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager?.defaultDisplay
        val currentMode = activeDisplay?.mode
        val matchingModeId = activeDisplay?.supportedModes
            ?.asSequence()
            ?.filter { mode ->
                currentMode == null ||
                    (mode.physicalWidth == currentMode.physicalWidth &&
                        mode.physicalHeight == currentMode.physicalHeight)
            }
            ?.firstOrNull { kotlin.math.abs(it.refreshRate - targetFps.toFloat()) < 2f }
            ?.modeId
            ?: 0
        runOnUiThread {
            if (!isFinishing && !destroying) {
                val lp = window.attributes
                lp.preferredDisplayModeId = matchingModeId
                window.attributes = lp
            }
        }
    }

    private fun prewarmFramegen(
        outputSurface: Surface,
        generation: Int,
        revertOnFailure: Boolean = false
    ) {
        enqueueFramegenSurfaceTask {
            if (framegenSurfaceGeneration.get() != generation) {
                return@enqueueFramegenSurfaceTask
            }
            val startedAtMs = SystemClock.uptimeMillis()
            FramegenInterceptor.configureOutputSurface(outputSurface)
            val ok = FramegenInterceptor.prewarmContext(prefConfig.width, prefConfig.height)
            if (framegenSurfaceGeneration.get() == generation) {
                decoderRenderer?.setFramegenCaptureSwitchReady(ok)
                if (!ok && revertOnFailure) {
                    runOnUiThread {
                        if (framegenSurfaceGeneration.get() == generation) {
                            setFramegenLiveMode(enabled = false, multiplierMode = null)
                            activeGameMenu?.refreshFramegenStateIfShowing()
                            Toast.makeText(this, R.string.toast_framegen_live_switch_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            LimeLog.info(
                "Framegen prewarm ok=$ok elapsed=${SystemClock.uptimeMillis() - startedAtMs}ms"
            )
        }
    }

    private fun configureFramegenOutputSurface(surface: Surface?) {
        enqueueFramegenSurfaceTask {
            FramegenInterceptor.configureOutputSurface(surface)
        }
    }

    private fun enqueueFramegenSurfaceTask(task: () -> Unit) {
        try {
            framegenSurfaceExecutor.execute { task() }
        } catch (e: RejectedExecutionException) {
            LimeLog.warning("Framegen surface task ignored after shutdown")
        }
    }

    private fun releaseFramegenCapture() {
        framegenSurfaceGeneration.incrementAndGet()
        pendingFramegenSurfaceAction = null
        framegenCapture?.release()
        framegenCapture = null
        pyrowaveFramegenActive = false
        // Only clear Kotlin state during teardown; calling setPyrowaveFramegenEnabled(false)
        // against a dying PyroWave handle triggers a pointless zerofg-disable swapchain rebuild
        // that races with Surface destruction (VK_ERROR_SURFACE_LOST_KHR).
        framegenAdaptiveController.reset()
        decoderRenderer?.setFramegenCaptureSwitchReady(false)
        decoderRenderer?.framegenSurface = null
        if (::framegenView.isInitialized) {
            framegenView.visibility = View.GONE
        }
        updateFramegenViewFrameRateCategory(false)
        enqueueFramegenSurfaceTask {
            FramegenInterceptor.configureOutputSurface(null)
            FramegenInterceptor.nativeResetFrameCounter()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (!surfaceCreated) {
            throw IllegalStateException("Surface changed before creation!")
        }
        if (destroying || isFinishing || streamSession.isTerminal || streamSession.shouldResumeSession) return

        val shouldPrepareFramegen =
            streamSession.canStartConnection ||
                (connected && framegenCapture == null && !pyrowaveFramegenActive && shouldUseFramegen())

        decoderRenderer?.setRenderTarget(holder)

        if (shouldPrepareFramegen) {
            prepareFramegenSurface(streamSession.canStartConnection)
        }

        if (streamSession.markConnectionAttempted()) {
            UiHelper.notifyStreamConnecting(this)

            val enableSystemAudioHaptics =
                audioVibrationService?.wantsSystemAudioCoupledDeviceHaptics() == true
            this.audioRenderer = com.limelight.binding.audio.SmartAudioRenderer(
                context = this,
                enableAudioFx = prefConfig.enableAudioFx,
                enableSpatializer = prefConfig.enableSpatializer,
                passthroughBufferBytes = prefConfig.audioPassthroughBufferBytes,
                useAc3Iec61937 = prefConfig.useAc3Iec61937,
                enableSystemAudioHaptics = enableSystemAudioHaptics,
                onSystemAudioHapticsActiveChanged = { active ->
                    audioVibrationService?.setSystemAudioCoupledDeviceActive(active)
                },
                onAudioPresentationClock = { framePosition, systemNanoTime, sampleRate ->
                    audioVibrationService?.updateAudioPresentationClock(
                        framePosition,
                        systemNanoTime,
                        sampleRate
                    )
                }
            )
            val direct = LanDirectRuntime.hasLaunchClaim(intent)
            val use = if (direct) directRoute.use?.retain() else null
            val startup = use?.retain()
            directStreamUse = use
            if (direct && startup == null) {
                stopConnection(StreamStopReason.CONNECTION_TERMINATED)
                Toast.makeText(this, R.string.lan_direct_connect_failed, Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            val connection = conn
            if (connection == null) {
                startup?.close()
                stopConnection(StreamStopReason.CONNECTION_TERMINATED)
                finish()
                return
            }
            val appContext = applicationContext
            connection.start(this.audioRenderer!!, decoderRenderer!!, streamConnectionListener,
                checkRoute = startup?.let { { LanDirectRuntime.verifyUse(appContext, it) } },
                onStartupFinished = startup?.let { it::close })

            streamView.post { cursorServiceManager.syncCursorWithStream() }
        } else if (connected && isExtremeResumeEnabled) {
            streamView.post { cursorServiceManager.syncCursorWithStream() }
            audioRenderer?.resumeProcessing()
            decoderRenderer?.resumeProcessing()
        }

        panZoomHandler.handleSurfaceChange()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceCreated = true

        val outputFps = framegenPresentationFps()
        val desiredFrameRate: Float = if (DisplayModeManager.mayReduceRefreshRate(prefConfig) || desiredRefreshRate < outputFps) {
            outputFps.toFloat()
        } else {
            desiredRefreshRate
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            holder.surface.setFrameRate(
                desiredFrameRate,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                Surface.CHANGE_FRAME_RATE_ALWAYS
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            holder.surface.setFrameRate(
                desiredFrameRate,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            )
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (!surfaceCreated) {
            throw IllegalStateException("Surface destroyed before creation!")
        }

        // Detach the optional native Surface consumer before Android releases
        // the window. This is a no-op for MediaCodec and prevents a pending
        // PyroWave decode from touching a destroyed ANativeWindow.
        decoderRenderer?.setRenderTarget(null)
        cursorServiceManager.destroyLocalCursorRenderers()

        if (streamSession.hasAttemptedConnection) {
            if (streamSession.shouldKeepConnectionInBackground(
                    isExtremeResumeEnabled, isFinishing, isResumeStreamEnabled
                )
            ) {
                val globalPrefs = PreferenceManager.getDefaultSharedPreferences(this)
                if (!globalPrefs.getBoolean("checkbox_background_audio", false)) {
                    audioRenderer?.pauseProcessing()
                    LimeLog.info("Extreme Resume: Audio muted for background.")
                }
                decoderRenderer?.pauseProcessing()
                releaseFramegenCapture()
                return
            } else {
                decoderRenderer?.prepareForStop()
                releaseFramegenCapture()
                // Surface destruction may precede onStop(). Preserve the same
                // resume decision in either lifecycle order, including pending startup.
                val resumeAfterSurfaceLoss = !streamInForeground &&
                    streamSession.shouldKeepAliveForBackgroundStop(isFinishing, isResumeStreamEnabled)
                stopConnection(
                    if (resumeAfterSurfaceLoss) StreamStopReason.BACKGROUND_RESUME
                    else StreamStopReason.SURFACE_DESTROYED
                )
            }
        } else {
            releaseFramegenCapture()
        }
    }

    @SuppressLint("BatteryLife")
    fun prepareKeepAliveNotification() {
        if (isFinishing || destroying || streamSession.isTerminal || !isResumeStreamEnabled) {
            return
        }

        if (!streamInForeground) {
            streamSession.deferKeepAlivePreparation()
            return
        }

        if (!connected) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                    KEEP_ALIVE_NOTIFICATION_ID
                )
                return
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val prefs = PreferenceManager.getDefaultSharedPreferences(this)
                val isResumeEnabled = prefs.getBoolean("checkbox_resume_stream", false)
                val hasRequestedOptimization = prefs.getBoolean("pref_battery_optimization_requested", false)

                if (isResumeEnabled && !hasRequestedOptimization) {
                    if (ContextCompat.checkSelfPermission(this, "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")
                        == PackageManager.PERMISSION_GRANTED
                    ) {
                        val pm = getSystemService(POWER_SERVICE) as PowerManager
                        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                            val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            intent.data = "package:$packageName".toUri()
                            try {
                                startActivity(intent)
                                prefs.edit {
                                    putBoolean(
                                        "pref_battery_optimization_requested",
                                        true
                                    )
                                }
                            } catch (e: Exception) {
                                LimeLog.warning("Cannot open battery optimization settings: ${e.message}")
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun showKeepAliveNotification() {
        // POST_NOTIFICATIONS controls notification visibility, not FGS startup.
        StreamNotificationService.start(this, pcName, appName)
    }

    fun cancelKeepAliveNotification() {
        StreamNotificationService.stop(this)
    }

    override fun mouseMove(deltaX: Int, deltaY: Int) {
        conn?.sendMouseMove(deltaX.toShort(), deltaY.toShort())
    }

    override fun mouseButtonEvent(buttonId: Int, down: Boolean) {
        val buttonIndex: Byte = when (buttonId) {
            EvdevListener.BUTTON_LEFT -> MouseButtonPacket.BUTTON_LEFT
            EvdevListener.BUTTON_MIDDLE -> MouseButtonPacket.BUTTON_MIDDLE
            EvdevListener.BUTTON_RIGHT -> MouseButtonPacket.BUTTON_RIGHT
            EvdevListener.BUTTON_X1 -> MouseButtonPacket.BUTTON_X1
            EvdevListener.BUTTON_X2 -> MouseButtonPacket.BUTTON_X2
            else -> {
                LimeLog.warning("Unhandled button: $buttonId")
                return
            }
        }
        if (down) conn?.sendMouseButtonDown(buttonIndex)
        else conn?.sendMouseButtonUp(buttonIndex)
    }

    override fun mouseVScroll(amount: Byte) {
        conn?.sendMouseScroll(amount)
    }

    override fun mouseHScroll(amount: Byte) {
        conn?.sendMouseHScroll(amount)
    }

    override fun keyboardEvent(buttonDown: Boolean, keyCode: Short, isRepeat: Boolean) {
        keyboardInputHandler.keyboardEvent(buttonDown, keyCode, isRepeat)
    }

    override fun touchpadEvent(
        eventType: Byte,
        pointerId: Int,
        x: Float,
        y: Float,
        pressure: Float,
        contactAreaMajor: Float,
        contactAreaMinor: Float,
        rotation: Short,
        deviceWidthMm: Short,
        deviceHeightMm: Short,
        buttonState: Byte
    ) {
        val speedPercent = prefConfig.hardwareTouchpadPointerSpeedPercent
        conn?.sendTouchpadEvent(
            eventType, pointerId, x, y, pressure,
            contactAreaMajor, contactAreaMinor, rotation,
            TouchpadPointerSpeed.scaledSizeMm(deviceWidthMm.toInt(), speedPercent).toShort(),
            TouchpadPointerSpeed.scaledSizeMm(deviceHeightMm.toInt(), speedPercent).toShort(),
            buttonState
        )
    }

    override fun touchpadFrameEvent(
        contactCount: Byte,
        eventTypes: ByteArray,
        pointerIds: IntArray,
        x: FloatArray,
        y: FloatArray,
        pressure: FloatArray,
        rotation: Short,
        deviceWidthMm: Short,
        deviceHeightMm: Short,
        buttonState: Byte
    ): Int {
        val speedPercent = prefConfig.hardwareTouchpadPointerSpeedPercent
        return conn?.sendTouchpadFrameEvent(
            contactCount, eventTypes, pointerIds,
            x, y, pressure, rotation,
            TouchpadPointerSpeed.scaledSizeMm(deviceWidthMm.toInt(), speedPercent).toShort(),
            TouchpadPointerSpeed.scaledSizeMm(deviceHeightMm.toInt(), speedPercent).toShort(),
            buttonState
        ) ?: MoonBridge.LI_ERR_UNSUPPORTED
    }

    @Deprecated("Deprecated in Java")
    override fun onSystemUiVisibilityChange(visibility: Int) {
        if (!connected) return
        if ((visibility and View.SYSTEM_UI_FLAG_FULLSCREEN) == 0 ||
            (visibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0
        ) {
            hideSystemUi(2000)
        }
    }

    override fun onPerfUpdateV(performanceInfo: PerformanceInfo) {
        if (framegenCapture != null) {
            framegenAdaptiveController.onPerformanceInfo(performanceInfo)
        }
        enrichFramegenPerformanceInfo(performanceInfo)
        performanceOverlayManager?.updatePerformanceInfo(performanceInfo)
    }

    override fun isPerfOverlayVisible(): Boolean {
        return performanceOverlayManager?.isPerfOverlayVisible() == true
    }

    override fun onPerfUpdateWG(performanceInfo: PerformanceInfo) {
        enrichFramegenPerformanceInfo(performanceInfo)
        // 缓存最新性能数据，供 ABR 服务使用
        latestPerfInfo = performanceInfo

        runOnUiThread {
            if (controllerManager != null && performanceInfoDisplays.isNotEmpty()) {
                val perfAttrs = HashMap<String, String>()
                perfAttrs[getString(R.string.perf_decoder)] = performanceInfo.decoder ?: ""
                perfAttrs[getString(R.string.perf_hdr_format)] = performanceInfo.hdrFormat.displayName
                perfAttrs[getString(R.string.perf_resolution)] = "${performanceInfo.initialWidth}x${performanceInfo.initialHeight}"
                perfAttrs[getString(R.string.perf_fps)] = String.format(Locale.getDefault(), "%.0f", performanceInfo.totalFps)
                perfAttrs[getString(R.string.perf_rx_fps)] = String.format(Locale.getDefault(), "%.0f", performanceInfo.receivedFps)
                perfAttrs[getString(R.string.perf_rd_fps)] = String.format(Locale.getDefault(), "%.0f", performanceInfo.renderedFps)
                perfAttrs[getString(R.string.perf_fg_fps)] = if (performanceInfo.framegenFps > 0.5f) {
                    String.format(Locale.getDefault(), "%.0f", performanceInfo.framegenFps)
                } else {
                    "0"
                }
                perfAttrs[getString(R.string.perf_frame_loss)] = String.format(Locale.getDefault(), "%.1f", performanceInfo.lostFrameRate)
                perfAttrs[getString(R.string.perf_network_rtt)] = String.format(Locale.getDefault(), "%d", (performanceInfo.rttInfo shr 32).toInt())
                perfAttrs[getString(R.string.perf_host_latency)] = String.format(Locale.getDefault(), "%.2f", performanceInfo.aveHostProcessingLatency)
                perfAttrs[getString(R.string.perf_decode_time)] = if (performanceInfo.pyrowaveTimingFrames > 0) {
                    String.format(
                        Locale.getDefault(),
                        "%.2f+%.2f",
                        performanceInfo.pyrowaveDecodeTimeMs,
                        performanceInfo.pyrowavePresentTimeMs,
                    )
                } else {
                    String.format(Locale.getDefault(), "%.2f", performanceInfo.decodeTimeMs)
                }
                perfAttrs[getString(R.string.perf_bandwidth)] = performanceInfo.bandWidth ?: ""
                perfAttrs[getString(R.string.perf_render_latency)] = String.format(Locale.getDefault(), "%.2f", performanceInfo.renderingLatencyMs)
                com.limelight.utils.PerformanceTemplateTokens.addCanonicalAliases(perfAttrs)
                for (display in performanceInfoDisplays) {
                    display.display(perfAttrs)
                }
            }
        }
    }

    override fun onVideoFrameLoss(framesLost: Int, frameNumber: Int) {
        if (framegenCapture != null) {
            framegenAdaptiveController.onFrameLossEvent(framesLost, frameNumber)
        }
    }

    private fun enrichFramegenPerformanceInfo(performanceInfo: PerformanceInfo) =
        FramegenPerformanceEnricher.update(
            performanceInfo,
            framegenActive = (framegenCapture != null && !framegenPureUpscaleActive) || pyrowaveFramegenActive,
            baseFps = prefConfig.fps,
            outputFps = framegenAdaptiveController.activePresentationFps
                .takeIf { it > 0 }
                ?: framegenPresentationFps()
        )

    fun removePerformanceInfoDisplay(display: PerformanceInfoDisplay) {
        performanceInfoDisplays.remove(display)
    }

    override fun onUsbPermissionPromptStarting() {
        suppressPipRefCount++
        updatePipAutoEnter()
    }

    override fun onUsbPermissionPromptCompleted() {
        suppressPipRefCount--
        updatePipAutoEnter()
    }

    internal fun getBitrateCardController(connection: NvConnection): BitrateCardController {
        bitrateCardControllerCache?.let { (cachedConnection, controller) ->
            if (cachedConnection === connection) return controller
            controller.stop()
        }
        return BitrateCardController(
            this,
            connection,
            supportsExtendedBitrate = isPyrowaveSessionActive()
        ).also { bitrateCardControllerCache = connection to it }
    }

    private fun obtainHostUnlockController(): HostUnlockController? {
        if (destroying) return null
        return hostUnlockController ?: HostUnlockController(this) {
            updateKeyboardInterception()
        }.also {
            hostUnlockController = it
            it.onStreamForegroundChanged(streamInForeground)
        }
    }

    fun startHostUnlock() {
        obtainHostUnlockController()?.startManual()
    }

    override fun onHostSessionStateChanged(locked: Boolean) {
        runOnUiThread {
            obtainHostUnlockController()?.onHostSessionStateChanged(locked)
        }
    }

    override fun showGameMenu(device: GameInputDevice?): Boolean {
        return showGameMenuInternal(device, openedFromUsbShortcut = false)
    }

    fun showPerformanceOverlayMenu(): Boolean {
        return showGameMenuInternal(null, openedFromUsbShortcut = false) { menu ->
            menu.showPerformancePage()
        }
    }

    internal fun reopenCrownGameMenu(device: GameInputDevice?): Boolean {
        if (destroying || isFinishing || isDestroyed || conn == null) return false
        // This is a new menu opening, not an active USB shortcut request: restore
        // controller capture for all devices, including the original opener.
        return showGameMenuInternal(device, openedFromUsbShortcut = false) { menu ->
            menu.showCrownFunctionMenu()
        }
    }

    private fun showGameMenuInternal(
        device: GameInputDevice?,
        openedFromUsbShortcut: Boolean,
        directPage: ((GameMenu) -> Unit)? = null
    ): Boolean {
        if (isApplyingDisplaySettings) return true
        if (directPage != null) return showGameMenuDialog(device, afterShow = directPage)

        return when (crownSessionController.backKeyMenuMode) {
            BackKeyMenuMode.CROWN_MODE -> {
                if (controllerManager != null && prefConfig.enableCrownFeatures) {
                    controllerManager?.superPagesController?.returnOperation()
                }
                false
            }
            BackKeyMenuMode.NO_MENU -> {
                if (prefConfig.enableCrownFeatures) {
                    controllerManager?.superPagesController?.returnOperation()
                }
                false
            }
            BackKeyMenuMode.NO_MENU_LOCKED -> false
            BackKeyMenuMode.GAME_MENU -> showGameMenuDialog(device, openedFromUsbShortcut = openedFromUsbShortcut)
        }
    }

    private fun showGameMenuDialog(
        device: GameInputDevice?,
        openedFromUsbShortcut: Boolean = false,
        afterShow: ((GameMenu) -> Unit)? = null
    ): Boolean {
        val existingMenu = activeGameMenu
        if (existingMenu?.isShowing() == true) {
            afterShow?.invoke(existingMenu)
            return true
        }

        suspendAbsoluteMouseLock()
        existingMenu?.dismiss()
        activeGameMenu = null
        performanceOverlayManager?.cancelOverlayInteraction()

        val menu = GameMenu(this, app, conn!!, device) { dismissedMenu ->
            if (activeGameMenu === dismissedMenu) {
                activeGameMenu = null
                updateKeyboardInterception()
            }
            if (::controllerHandler.isInitialized) {
                controllerHandler.onExternalGameMenuDismissed()
            }
            // Preserve the opener-specific dismissal callback. USB contexts are also
            // covered by the handler-wide reset above; their callback is idempotent.
            device?.onGameMenuDismissed()
        }
        activeGameMenu = menu
        updateKeyboardInterception()
        val opened = activeGameMenu?.isShowing() == true
        if (opened) {
            afterShow?.invoke(menu)
            if (!openedFromUsbShortcut && ::controllerHandler.isInitialized) {
                controllerHandler.onExternalGameMenuOpened()
            }
        }
        return opened
    }

    override fun showGameMenuFromUsb(device: GameInputDevice): Boolean {
        return showGameMenuInternal(device, openedFromUsbShortcut = true)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // 特殊按键导入：二维码扫描与相册选图结果转发给当前游戏菜单。
        if (activeGameMenu?.handleExternalActivityResult(requestCode, resultCode, data) == true) {
            return
        }
    }

    override fun dispatchUsbControllerMenuKey(event: KeyEvent): Boolean {
        if (startWheelDisconnectPending) {
            // The prompt holds the input: B calls the disconnect off, everything else is swallowed.
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
                endStartWheelDisconnect(disconnect = false)
            }
            return true
        }
        crownInputDialog?.takeIf { it.isShowing }?.let {
            it.dispatchKeyEvent(event)
            return true
        }
        if (virtualController?.dispatchMenuKey(event) == true) return true
        crownConfigPicker?.takeIf { it.isShowing }?.let {
            it.dispatchKeyEvent(event)
            return true
        }
        val menu = activeGameMenu ?: return false
        if (!menu.dispatchControllerKeyEvent(event)) return false
        return activeGameMenu === menu && menu.isShowing()
    }

    override fun dispatchUsbControllerMenuAxes(
        controllerId: Int,
        leftStickX: Float,
        leftStickY: Float,
        rightStickX: Float,
        rightStickY: Float
    ): Boolean {
        // Crown input dialogs accept digital keys. Keep stick motion local while editing.
        if (startWheelDisconnectPending || crownInputDialog?.isShowing == true) return true
        if (virtualController?.dispatchMenuAxes(ControllerHandler.usbGameMenuAxisSourceId(controllerId),
                leftStickX, leftStickY, rightStickY) == true) return true
        crownConfigPicker?.takeIf { it.isShowing }?.let {
            it.dispatchAxes(
                ControllerHandler.usbGameMenuAxisSourceId(controllerId),
                listOf(leftStickX to leftStickY), rightStickY
            )
            return true
        }
        val menu = activeGameMenu ?: return false
        if (!menu.dispatchControllerAxes(
                sourceId = ControllerHandler.usbGameMenuAxisSourceId(controllerId),
                axisPairs = if (menu.usesMicrophoneInput()) listOf(leftStickX to leftStickY) else listOf(
                    leftStickX to leftStickY,
                    rightStickX to rightStickY
                ),
                rightStickY = if (menu.usesMicrophoneInput()) rightStickY else 0f
            )
        ) {
            return false
        }
        return activeGameMenu === menu && menu.isShowing()
    }

    override fun releaseControllerMenuAxisSource(sourceId: Int) {
        virtualController?.releaseMenuSource(sourceId)
        crownConfigPicker?.releaseSource(sourceId)
        activeGameMenu?.releaseControllerAxisSource(sourceId)
    }

    fun showCrownInputDialog(dialog: android.app.AlertDialog) {
        if (isFinishing || isDestroyed || crownInputDialog != null) return
        dialog.setOnDismissListener {
            if (crownInputDialog !== dialog) return@setOnDismissListener
            crownInputDialog = null
            controllerHandler.onExternalGameMenuDismissed()
            updateKeyboardInterception()
        }
        try {
            dialog.show()
        } catch (_: android.view.WindowManager.BadTokenException) {
            return
        }
        crownInputDialog = dialog
        controllerHandler.onExternalGameMenuOpened()
        updateKeyboardInterception()
    }

    fun showCrownConfigPicker(
        choices: List<CrownConfigChoice>,
        onSelected: (CrownConfigChoice) -> Unit,
        onDismiss: () -> Unit
    ) {
        if (isFinishing || isDestroyed || choices.isEmpty() || crownConfigPicker != null) return
        val picker = CrownConfigPickerDialog(
            this, choices,
            readAxes = { controllerHandler.getScrollableMenuAxes(it) },
            onInputFocusLost = { controllerHandler.onGameMenuFocusLost() },
            onSelected = onSelected
        )
        crownConfigPicker = picker
        picker.setOnDismissListener {
            if (crownConfigPicker === picker) {
                crownConfigPicker = null
                controllerHandler.onExternalGameMenuDismissed()
                onDismiss()
            }
        }
        try {
            picker.show()
            controllerHandler.onExternalGameMenuOpened()
        } catch (exception: android.view.WindowManager.BadTokenException) {
            crownConfigPicker = null
            onDismiss()
        }
    }

    override fun showUsbControllerShortcutHint() {
        controllerShortcutHintView?.apply {
            visibility = View.VISIBLE
            bringToFront()
        }
    }

    override fun hideUsbControllerShortcutHint() {
        controllerShortcutHintView?.visibility = View.GONE
    }

    private fun showControllerMouseModeFeedback(enabled: Boolean, fromWheel: Boolean, flipFaceButtons: Boolean) {
        runOnUiThread {
            if (!streamInForeground || isFinishing || destroying) return@runOnUiThread
            val focusedExternalView = externalStreamView?.takeIf { it.hasWindowFocus() }
            if (enabled && focusedExternalView == null) {
                val guideRequested = controllerMouseHud.showFirstUseGuide(
                    fromWheel, prefConfig.analogStickForScrolling, flipFaceButtons,
                )
                if (guideRequested) return@runOnUiThread
            }
            if (!enabled) controllerMouseHud.clear()
            showControllerMouseToast(enabled, focusedExternalView?.context ?: this)
        }
    }

    private fun showControllerMouseToast(enabled: Boolean, context: android.content.Context) {
        val message = if (enabled) R.string.game_menu_toggle_mouse_on else R.string.game_menu_toggle_mouse_off
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    private fun installStartHoldWheelOverlay(parent: FrameLayout) {
        startHoldWheelView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
            setOnTouchListener { _, _ -> false }
            setContent {
                StartHoldWheelOverlay(
                    state = startHoldWheelState.value,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        parent.addView(
            startHoldWheelView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    override fun showStartHoldWheel(device: GameInputDevice?) {
        runOnUiThread {
            startHoldWheelDevice = device
            startHoldWheelFeatures = startWheelFeatureState()
            showStartWheelOverlay(startWheelUiState(StartWheelSnapshot(visible = true)))
        }
    }

    override fun updateStartHoldWheel(wheel: StartWheelSnapshot) {
        runOnUiThread {
            // A snapshot queued behind a hide must not bring the wheel back.
            val current = startHoldWheelState.value
            if (!current.visible || current.wheel == wheel) return@runOnUiThread
            startHoldWheelState.value = startWheelUiState(wheel)
        }
    }

    override fun hideStartHoldWheel() {
        runOnUiThread {
            startHoldWheelDevice = null
            fadeStartWheelOverlay()
        }
    }

    /** Puts the overlay up in [state], taking over from whatever it showed or was fading out of. */
    private fun showStartWheelOverlay(state: StartWheelUiState) {
        val view = startHoldWheelView ?: return
        view.animate().cancel()
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        view.visibility = View.VISIBLE
        view.bringToFront()
        startHoldWheelState.value = state
    }

    /** The overlay keeps its last frame while the view shrinks away; the state is cleared after. */
    private fun fadeStartWheelOverlay() {
        val view = startHoldWheelView
        if (view == null) {
            startHoldWheelState.value = StartWheelUiState()
            return
        }
        view.animate()
            .alpha(0f)
            .scaleX(0.94f)
            .scaleY(0.94f)
            .setDuration(WHEEL_CLOSE_ANIMATION_MS)
            .withEndAction {
                startHoldWheelState.value = StartWheelUiState()
                view.visibility = View.GONE
            }
            .start()
    }

    /** Joins the wheel's selection with the feature state read when it opened. */
    private fun startWheelUiState(wheel: StartWheelSnapshot): StartWheelUiState =
        StartWheelUiState(wheel = wheel, features = startHoldWheelFeatures)

    private fun startWheelFeatureState(): StartWheelFeatureState {
        val controllerHandler = if (::controllerHandler.isInitialized) controllerHandler else null
        return StartWheelFeatureState(
            perfOverlayVisible = performanceOverlayMode != PerformanceOverlayMode.HIDDEN,
            gyroEnabled = GyroAssistantMode.from(prefConfig) != GyroAssistantMode.OFF,
            mouseEmulationActive = startHoldWheelDevice?.mouseEmulationActive == true,
            keyboardVisible = isLocalKeyboardVisible(),
            // One rule for which items exist, shared with the reducer.
            unavailable = controllerHandler?.let { handler ->
                StartWheelAction.entries.filterNot(handler::isStartWheelItemAvailable).toSet()
            } ?: emptySet()
        )
    }

    private fun isLocalKeyboardVisible(): Boolean =
        ViewCompat.getRootWindowInsets(streamView)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    /** Runs an item committed from the Start hold wheel. Always called on the main thread. */
    private fun runStartWheelAction(action: StartWheelAction) {
        // Which item was used, never what it was used on.
        analyticsManager?.logCustomEvent(
            "start_wheel_action",
            Bundle().apply { putString("action", action.name) }
        )
        when (action) {
            StartWheelAction.KEYBOARD -> toggleKeyboard()
            StartWheelAction.PERFORMANCE_TOGGLE -> togglePerformanceOverlayVisibility()
            StartWheelAction.GYRO -> toggleGyroAssistant()
            StartWheelAction.GAME_BAR -> startWheelStreamActions.execute("open_game_bar")
            StartWheelAction.WIN -> startWheelStreamActions.execute("send_win")
            StartWheelAction.DISCONNECT -> beginStartWheelDisconnect()
            // The menu opens through the reducer's own request protocol; mouse mode belongs to its controller.
            StartWheelAction.MENU, StartWheelAction.MOUSE -> Unit
        }
    }

    private fun toggleGyroAssistant() {
        if (!::controllerHandler.isInitialized) return
        val current = controllerHandler.getGyroAssistantMode()
        val next = if (current == GyroAssistantMode.OFF) {
            startWheelLastGyroMode ?: GyroAssistantMode.RIGHT_STICK
        } else {
            startWheelLastGyroMode = current
            GyroAssistantMode.OFF
        }
        controllerHandler.setGyroAssistantMode(next)
        prefConfig.writePreferences(this)
        Toast.makeText(
            this,
            getString(
                if (next == GyroAssistantMode.OFF) {
                    R.string.start_wheel_toast_gyro_off
                } else {
                    R.string.start_wheel_toast_gyro_on
                }
            ),
            Toast.LENGTH_SHORT
        ).show()
    }

    /**
     * Disconnects after a short window in which B still calls it off. The prompt owns the input for
     * that time, so nothing pressed meanwhile reaches the game.
     */
    private fun beginStartWheelDisconnect() {
        runOnUiThread {
            if (startWheelDisconnectPending || isFinishing) return@runOnUiThread
            startWheelDisconnectPending = true
            // The wheel is still fading out; the prompt takes its place instead.
            showStartWheelOverlay(StartWheelUiState(disconnectCountdown = true))
            if (::controllerHandler.isInitialized) {
                controllerHandler.onLocalCancelRequested = { endStartWheelDisconnect(disconnect = false) }
                controllerHandler.onExternalGameMenuOpened()
            }
            startWheelDisconnectHandler.postDelayed(
                startWheelDisconnectTimeout,
                START_WHEEL_DISCONNECT_COUNTDOWN_MS
            )
        }
    }

    /**
     * Ends the window. The stream goes on when B called the disconnect off or the activity left the
     * foreground; otherwise the time ran out and the session ends.
     */
    private fun endStartWheelDisconnect(disconnect: Boolean) {
        runOnUiThread {
            if (!startWheelDisconnectPending) return@runOnUiThread
            startWheelDisconnectPending = false
            startWheelDisconnectHandler.removeCallbacks(startWheelDisconnectTimeout)
            if (::controllerHandler.isInitialized) {
                controllerHandler.onLocalCancelRequested = null
                controllerHandler.onExternalGameMenuDismissed()
            }
            if (disconnect && !isFinishing && !isDestroyed) {
                startHoldWheelState.value = StartWheelUiState()
                startHoldWheelView?.visibility = View.GONE
                disconnect()
            } else {
                fadeStartWheelOverlay()
            }
        }
    }

    override fun onKey(view: View, keyCode: Int, keyEvent: KeyEvent): Boolean {
        if (usbForwarding?.consumes(keyEvent.device) == true) return true
        return when (keyEvent.action) {
            KeyEvent.ACTION_DOWN -> keyboardInputHandler.handleKeyDown(keyEvent)
            KeyEvent.ACTION_UP -> keyboardInputHandler.handleKeyUp(keyEvent)
            KeyEvent.ACTION_MULTIPLE -> keyboardInputHandler.handleKeyMultiple(keyEvent)
            else -> false
        }
    }

    fun disconnect() {
        performanceOverlayManager?.cancelPendingTasks()
        finish()
    }

    internal fun disconnectAndQuitHost() {
        val connection = conn
        val direct = LanDirectRuntime.hasLaunchClaim(intent)
        val hostRequest = if (direct && connection != null) directRoute.use?.retain() else null
        disconnect()
        if (!direct || hostRequest != null) {
            connection?.doStopAndQuit(onFinished = hostRequest?.let { it::close })
        }
    }

    @SuppressLint("MissingSuperCall")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        showGameMenu(null)
    }

    fun togglePerformanceOverlay() {
        val nextMode = when (performanceOverlayMode) {
            PerformanceOverlayMode.HIDDEN -> PerformanceOverlayMode.FLOATING
            PerformanceOverlayMode.FLOATING -> PerformanceOverlayMode.LOCKED
            PerformanceOverlayMode.LOCKED -> PerformanceOverlayMode.HIDDEN
        }
        setPerformanceOverlayMode(nextMode)
    }

    /**
     * Shows or hides the overlay without cycling through its display modes, and brings it back the
     * way it was last shown. The Start wheel's category shortcut: hiding from "pinned" must not
     * require a trip through "floating" first.
     */
    fun togglePerformanceOverlayVisibility() {
        // While it is shown, how it is shown is the answer; the remembered mode only fills in when hidden.
        val resume = when (performanceOverlayMode) {
            PerformanceOverlayMode.LOCKED -> PerformanceOverlayMode.LOCKED
            PerformanceOverlayMode.FLOATING -> PerformanceOverlayMode.FLOATING
            PerformanceOverlayMode.HIDDEN -> if (performanceOverlayManager?.lastPerfOverlayModeWasLocked == true) {
                PerformanceOverlayMode.LOCKED
            } else {
                PerformanceOverlayMode.FLOATING
            }
        }
        setPerformanceOverlayModeWithFeedback(
            if (performanceOverlayMode == PerformanceOverlayMode.HIDDEN) resume else PerformanceOverlayMode.HIDDEN
        )
    }

    private fun setPerformanceOverlayModeWithFeedback(mode: PerformanceOverlayMode) {
        setPerformanceOverlayMode(mode)
        Toast.makeText(
            this,
            getString(
                when (mode) {
                    PerformanceOverlayMode.HIDDEN -> R.string.start_wheel_toast_perf_hidden
                    PerformanceOverlayMode.FLOATING -> R.string.start_wheel_toast_perf_floating
                    PerformanceOverlayMode.LOCKED -> R.string.start_wheel_toast_perf_locked
                }
            ),
            Toast.LENGTH_SHORT
        ).show()
    }

    fun showPerformanceOverlayDelayed() {
        performanceOverlayManager?.showPerformanceOverlayDelayed()
    }

    enum class PerformanceOverlayMode {
        HIDDEN,
        FLOATING,
        LOCKED
    }

    val performanceOverlayMode: PerformanceOverlayMode
        get() = when {
            !prefConfig.enablePerfOverlay -> PerformanceOverlayMode.HIDDEN
            prefConfig.perfOverlayLocked -> PerformanceOverlayMode.LOCKED
            else -> PerformanceOverlayMode.FLOATING
        }

    fun setPerformanceOverlayMode(mode: PerformanceOverlayMode) {
        if (performanceOverlayManager == null) return
        val previous = performanceOverlayMode
        prefConfig.enablePerfOverlay = mode != PerformanceOverlayMode.HIDDEN
        prefConfig.perfOverlayLocked = mode == PerformanceOverlayMode.LOCKED
        // Hiding keeps no mode of its own; the overlay remembers how it was last shown. The previous
        // mode can come from anywhere (stream settings, an older version), so it is read here too.
        performanceOverlayManager?.rememberPerfOverlayMode(
            if (mode == PerformanceOverlayMode.HIDDEN) {
                previous == PerformanceOverlayMode.LOCKED
            } else {
                mode == PerformanceOverlayMode.LOCKED
            }
        )
        performanceOverlayManager?.applyOverlayState()
        prefConfig.writePreferences(this)
    }

    val perfOverlayStyle: PerfHudDensity
        get() = prefConfig.perfOverlayStyle

    val isPerfOverlayDocked: Boolean
        get() = performanceOverlayManager?.isPerfOverlayDocked == true

    val isPerfOverlayMovable: Boolean
        get() = performanceOverlayMode != PerformanceOverlayMode.HIDDEN &&
            performanceOverlayManager?.isPerfOverlayMovable == true

    fun setPerfOverlayStyle(style: PerfHudDensity) {
        performanceOverlayManager?.setPerfOverlayStyle(style)
    }

    val perfOverlayGestureMode: String
        get() = performanceOverlayManager?.perfOverlayGestureState?.mode
            ?: com.limelight.perfhud.PerfOverlayGestures.FULL

    val hasCustomPerfOverlayPosition: Boolean
        get() = performanceOverlayManager?.hasCustomPerfOverlayPosition == true

    fun setPerfOverlayGestureMode(mode: String) {
        performanceOverlayManager?.setPerfOverlayGestureMode(mode)
    }

    fun setPerfOverlayDisplayItems(items: Set<String>) {
        performanceOverlayManager?.setPerfOverlayDisplayItems(items)
    }

    fun resetPerfOverlayPosition() {
        performanceOverlayManager?.resetPerfOverlayPosition()
    }

    fun toggleMicrophoneButton() {
        if (micButton != null) {
            if (micButton?.visibility == View.VISIBLE) {
                micButton?.visibility = View.GONE
                Toast.makeText(this, getString(R.string.toast_mic_button_hidden), Toast.LENGTH_SHORT).show()
            } else {
                micButton?.visibility = View.VISIBLE
                Toast.makeText(this, getString(R.string.toast_mic_button_shown), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleMicrophoneMenuAction() {
        if (prefConfig.micMenuActionMode == PreferenceConfiguration.MIC_MENU_ACTION_TOGGLE_MIC) {
            microphoneManager?.toggleMicrophone()
                ?: Toast.makeText(this, getString(R.string.toast_enable_mic_redirect), Toast.LENGTH_SHORT).show()
        } else {
            toggleMicrophoneButton()
        }
    }

    fun toggleVirtualController() {
        if (virtualController != null && virtualController?.elements?.isNotEmpty() == true) {
            if (isVirtualControllerVisible()) {
                virtualController?.hide()
                Toast.makeText(this, getString(R.string.toast_virtual_controller_hidden), Toast.LENGTH_SHORT).show()
            } else {
                virtualController?.show()
                Toast.makeText(this, getString(R.string.toast_virtual_controller_shown), Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, getString(R.string.toast_virtual_controller_not_enabled), Toast.LENGTH_SHORT).show()
        }
    }

    fun isVirtualControllerVisible(): Boolean =
        virtualController?.elements?.firstOrNull()?.visibility == View.VISIBLE

    fun initializeControllerManager() {
        val manager = controllerManager ?: ControllerManager(streamView.parent as FrameLayout, this)
            .also { controllerManager = it }
        if (manager.keyboardUIController == null) {
            manager.keyboardUIController = getOrCreateKeyboardUIController()
        }
        manager.setVirtualElementsSuppressedByKeyboard(
            manager.keyboardUIController?.isVisible == true
        )
        manager.refreshLayout()
    }

    /** Launchers and Desktop do not identify the actual game inside the video frame. */
    internal fun crownAiLaunchName(): String? {
        if (!::app.isInitialized || conn?.crownAiStreamMatchesLaunch != true ||
            app.appId <= 0 || app.appId == NvApp.DESKTOP_APP_ID) return null
        val name = app.appName.trim()
        return name.takeIf(CrownAiLayout::isSpecificGameName)
    }

    private fun restoreCrownAiProfile() {
        if (restoredCrownAiSelection || !connected || !isCrownFeatureEnabled ||
            conn?.crownAiStreamMatchesLaunch != true) return
        val controller = controllerManager?.pageConfigController ?: return
        val layer = findViewById<View>(R.id.layer_2_element) ?: return
        if (layer.width <= 0 || layer.height <= 0) {
            layer.doOnPreDraw { if (!destroying && !isFinishing) restoreCrownAiProfile() }
            return
        }
        restoredCrownAiSelection = true
        carriedCrownConfig?.let { (id, width, height) ->
            carriedCrownConfig = null
            if (width == layer.width.toLong() && height == layer.height.toLong() &&
                controller.switchToSessionConfig(id)) return
        }
        val host = computerUuid?.takeIf(String::isNotBlank) ?: return
        if (crownAiLaunchName() == null) return
        val memory = CrownAiProfileMemory(this)
        val id = memory.lookup(host, app.appId, layer.width, layer.height) ?: return
        if (controllerManager?.superConfigDatabaseHelper?.configExists(id) == true) {
            controller.switchToSessionConfig(id)
        } else {
            memory.forget(host, app.appId)
        }
    }

    internal fun onCrownAiProfileApplied(id: Long, previousId: Long, remember: Boolean) {
        crownAiPreviousConfig = id to previousId
        controllerManager?.show()
        val host = computerUuid?.takeIf(String::isNotBlank) ?: return
        if (!remember || crownAiLaunchName() == null) return
        val layer = findViewById<View>(R.id.layer_2_element) ?: return
        CrownAiProfileMemory(this).remember(host, app.appId, id, layer.width, layer.height)
    }

    internal fun canUndoCrownAiProfile(): Boolean {
        val (applied, previous) = crownAiPreviousConfig ?: return false
        val manager = controllerManager ?: return false
        return manager.pageConfigController?.currentConfigId == applied &&
            manager.superConfigDatabaseHelper?.configExists(previous) == true
    }

    internal fun undoCrownAiProfile() {
        if (!canUndoCrownAiProfile()) return
        val previous = crownAiPreviousConfig?.second ?: return
        if (controllerManager?.pageConfigController?.switchToSessionConfig(previous) == true) {
            crownAiPreviousConfig = null
            Toast.makeText(this, R.string.crown_ai_undo_done, Toast.LENGTH_SHORT).show()
        }
    }

    internal fun hasRememberedCrownAiProfile(): Boolean {
        val host = computerUuid?.takeIf(String::isNotBlank) ?: return false
        return crownAiLaunchName() != null && CrownAiProfileMemory(this).lookup(host, app.appId) != null
    }

    internal fun forgetCrownAiProfile() {
        val host = computerUuid ?: return
        if (crownAiLaunchName() != null) {
            CrownAiProfileMemory(this).forget(host, app.appId)
            Toast.makeText(this, R.string.crown_ai_forgotten, Toast.LENGTH_SHORT).show()
        }
    }

    var isCrownFeatureEnabled: Boolean
        get() = prefConfig.enableCrownFeatures
        set(value) {
            prefConfig.enableCrownFeatures = value
            prefConfig.onscreenKeyboard = value
            if (value) {
                initializeControllerManager()
                controllerManager?.show()
                restoreCrownAiProfile()
            } else {
                controllerManager?.hide()
            }
        }

    fun addPerformanceInfoDisplay(performanceInfoDisplay: PerformanceInfoDisplay) {
        performanceInfoDisplays.add(performanceInfoDisplay)
    }

    fun refreshDisplayPosition() {
        DisplayPositionManager(
            this,
            prefConfig,
            streamView,
            mirrorView = if (::framegenView.isInitialized) framegenView else null
        ).refreshDisplayPosition(surfaceCreated)
    }

    val activeStreamView: StreamView?
        get() {
            if (externalDisplayManager?.isUsingExternalDisplay() == true && externalStreamView != null) {
                return externalStreamView
            }
            return streamView
        }

    fun getHandleMotionEvent(streamView: StreamView, event: MotionEvent): Boolean {
        if (usbForwarding?.consumes(event.device) == true) return true
        return touchInputHandler.handleMotionEvent(streamView, event)
    }

    private fun applyLastSettingsToCurrentSession() {
        if (appSettingsManager != null) {
            val applied = appSettingsManager?.applyLastSettingsFromIntent(intent, prefConfig) == true
            if (applied) {
                Toast.makeText(this, getString(R.string.app_last_settings_start_with_last), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
                Toast.makeText(this, getString(R.string.toast_enable_notification_for_bg), Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private const val ABSOLUTE_MOUSE_CAPTURE_TIMEOUT_MS = 1500L
        private const val STATE_DISPLAY_SETTINGS_COMMITTED = "display_settings_committed"
        private const val STATE_CROWN_SESSION_CONFIG = "crown_session_config"
        private const val HOST_APP_EXIT_TIMEOUT_MS = 10_000L
        val REFERENCE_HORIZ_RES = 1280
        val REFERENCE_VERT_RES = 720

        val EXTRA_HOST = "Host"
        val EXTRA_PORT = "Port"
        val EXTRA_HTTPS_PORT = "HttpsPort"
        val EXTRA_APP_NAME = "AppName"
        val EXTRA_APP_ID = "AppId"
        val EXTRA_UNIQUEID = "UniqueId"
        val EXTRA_PC_UUID = "UUID"
        val EXTRA_PC_NAME = "PcName"
        val EXTRA_PAIR_NAME = "PairName"
        val EXTRA_APP_HDR = "HDR"
        val EXTRA_SERVER_CERT = "ServerCert"
        val EXTRA_PC_USEVDD = "usevdd"
        val EXTRA_APP_CMD = "CmdList"
        val EXTRA_DISPLAY_NAME = "DisplayName"
        val EXTRA_SCREEN_COMBINATION_MODE = "Screen combination mode"
        val EXTRA_FORCE_RESUME_CURRENT_SESSION = "ForceResumeCurrentSession"
        internal const val EXTRA_RESUME_IF_RUNNING = "ResumeIfRunning"
        private const val EXTRA_SDR8_RETRY_INSTANCE = "Sdr8RetryInstance"
        private const val EXTRA_SDR8_RETRY_APP_ID = "Sdr8RetryAppId"
        val EXTRA_FORCE_LAUNCH_CURRENT_APP = "ForceLaunchCurrentApp"
        val EXTRA_HOST_RESTART_FAILED = "HostRestartFailed"

        private const val KEEP_ALIVE_NOTIFICATION_ID = 1001


        private const val WHEEL_CLOSE_ANIMATION_MS = 140L
    }
}
