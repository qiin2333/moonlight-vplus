@file:Suppress("DEPRECATION")
package com.limelight

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.StringReader
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import android.graphics.drawable.Drawable
import com.bumptech.glide.request.FutureTarget
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.signature.ObjectKey
import com.limelight.ui.ThemedActivity
import com.limelight.utils.AppTheme
import com.limelight.unlock.HostUnlockCredentialStore
import com.limelight.unlock.HostUnlockUi
import com.limelight.binding.PlatformBinding
import com.limelight.binding.crypto.AndroidCryptoProvider
import com.limelight.computers.ComputerManagerService
import com.limelight.computers.PairStatePreflight
import com.limelight.networkquality.NetworkQualitySheet
import com.limelight.networkquality.StreamDeviceDisplay
import com.limelight.networkquality.StreamNetworkQuality
import com.limelight.networkquality.StreamNetworkQualityStore
import com.limelight.networkquality.StreamNetworkRecommendation
import com.limelight.networkquality.StreamNetworkTestResult
import com.limelight.networkquality.supportsNetworkQualityProbe
import com.limelight.networkquality.canRunNetworkQualityProbe
import com.limelight.networkquality.matchesProbeHost
import com.limelight.computers.HostRouteLauncher
import com.limelight.computers.currentReachableRoutes
import com.limelight.grid.PcGridAdapter
import com.limelight.grid.assets.DiskAssetLoader
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.PairingManager.PairState
import com.limelight.nvstream.http.PairStateTrust
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.wol.WakeOnLanSender
import com.limelight.perfhud.PerfHudDensity
import com.limelight.preferences.AddComputerManually
import com.limelight.preferences.bindAddComputerPage
import com.limelight.preferences.BackgroundSource
import com.limelight.preferences.BitrateProfile
import com.limelight.preferences.BitrateProfileResolver
import com.limelight.utils.background.PipwImages
import com.limelight.utils.background.PipwImageStore
import com.limelight.utils.background.BackgroundImageExport
import com.limelight.preferences.CustomResolutionsStore
import com.limelight.preferences.ResolutionValidator
import com.limelight.preferences.GlPreferences
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.preferences.StreamSettings
import com.limelight.ui.AdapterFragment
import com.limelight.ui.AdapterFragmentCallbacks
import com.limelight.ui.FeatureGuideRegistry
import com.limelight.ui.MoonWheelDrawable
import com.limelight.ui.PixelMapBackgroundDrawable
import com.limelight.ui.UiDismissKeyHandler
import com.limelight.ui.ViewFeatureGuide
import com.limelight.ui.ViewFeatureGuideStep
import com.limelight.utils.AboutDialogLauncher
import com.limelight.utils.AnalyticsManager
import com.limelight.utils.AppDialogStyler
import com.limelight.utils.AppActionSheet
import com.limelight.utils.AppCacheManager
import com.limelight.utils.BgAccent
import com.limelight.utils.CacheHelper
import com.limelight.utils.HostCacheKey
import com.limelight.utils.ConfigurationSyncScheduler
import com.limelight.utils.Dialog
import com.limelight.utils.easytier.EasyTierController
import com.limelight.utils.easytier.LanDirectConfig
import com.limelight.utils.easytier.LanDirectPreflight
import com.limelight.utils.easytier.LanDirectRuntime
import com.limelight.utils.easytier.LanEnrollmentClient
import com.limelight.utils.easytier.RemoteFailureHints
import com.limelight.utils.easytier.LanEnrollmentProtocol
import com.limelight.utils.easytier.LanEnrolledHostRoute
import com.limelight.utils.HelpLauncher
import com.limelight.utils.Iperf3Tester
import com.limelight.utils.NetHelper
import com.limelight.utils.ServerHelper
import com.limelight.utils.ShortcutHelper
import com.limelight.utils.SpinnerDialog
import com.limelight.utils.UiHelper
import com.limelight.utils.UpdateManager
import com.squareup.seismic.ShakeDetector

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

import com.google.zxing.integration.android.IntentIntegrator

import org.json.JSONException
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParserException

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.hardware.SensorManager
import android.net.Uri
import android.net.VpnService
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.preference.PreferenceManager
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.animation.ObjectAnimator
import android.animation.AnimatorSet
import androidx.core.animation.doOnEnd
import android.view.animation.DecelerateInterpolator
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.view.animation.LayoutAnimationController
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.EditText
import android.widget.GridView
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.text.InputType
import android.text.InputFilter
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi

import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.opengles.GL10

import jp.wasabeef.glide.transformations.BlurTransformation
import jp.wasabeef.glide.transformations.ColorFilterTransformation
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

internal class PcViewExitGate(private val timeoutMillis: Long = 2_000L) {
    private var armedUntil = 0L

    fun requestExit(nowMillis: Long): Boolean {
        if (armedUntil != 0L && nowMillis <= armedUntil) {
            armedUntil = 0L
            return true
        }
        armedUntil = nowMillis + timeoutMillis
        return false
    }

    fun cancel() {
        armedUntil = 0L
    }
}

internal fun resolveSunshineWebUiUrl(details: ComputerDetails): String? {
    val legacy = sequenceOf(details.activeAddress, details.localAddress, details.manualAddress,
        details.remoteAddress, details.ipv6Address).mapNotNull(RouteEndpoint::fromLegacy)
    val known = details.savedRoutes.asSequence().map { it.endpoint }
    val endpoint = (legacy + known).firstOrNull {
        it.httpPort < 65535 && (!details.ipv6Disabled || ':' !in it.host)
    } ?: return null
    return "https://${ComputerDetails.AddressTuple(endpoint.host, endpoint.httpPort + 1)}"
}

class PcView : ThemedActivity(), AdapterFragmentCallbacks, ShakeDetector.Listener, EasyTierController.VpnPermissionCallback {

    // Constants
    companion object {
        private const val REFRESH_DEBOUNCE_DELAY = 150L
        private const val STARTUP_UPDATE_CHECK_DELAY = 5000L
        private const val STARTUP_DIALOG_GAP_DELAY = 250L
        private const val SHAKE_DEBOUNCE_INTERVAL = 3000L
        private const val MAX_DAILY_REFRESH = 7
        private const val VPN_PERMISSION_REQUEST_CODE = 101
        private const val ADD_COMPUTER_REQUEST_CODE = 102
        private const val INITIAL_APP_LIST_REQUEST_CODE = 103

        private const val REFRESH_PREF_NAME = "RefreshLimit"
        private const val REFRESH_COUNT_KEY = "refresh_count"
        private const val REFRESH_DATE_KEY = "refresh_date"
        private const val SCENE_PREF_NAME = "SceneConfigs"
        private const val SCENE_KEY_PREFIX = "scene_"

        // Menu item IDs
        private const val PAIR_ID = 2
        private const val UNPAIR_ID = 3
        private const val WOL_ID = 4
        private const val DELETE_ID = 5
        private const val RESUME_ID = 6
        private const val QUIT_ID = 7
        private const val VIEW_DETAILS_ID = 8
        private const val FULL_APP_LIST_ID = 9
        private const val TEST_NETWORK_ID = 10
        private const val GAMESTREAM_EOL_ID = 11
        private const val SLEEP_ID = 12
        private const val IPERF3_TEST_ID = 13
        private const val SECONDARY_SCREEN_ID = 14
        private const val DISABLE_IPV6_ID = 15
        private const val OPEN_WEBUI_ID = 16
        private const val MORE_ACTIONS_ID = 17
        private const val NETWORK_QUALITY_ID = 18
        private const val ADD_PC_MANUALLY_ID = 19
        private const val ADD_PC_QR_SCAN_ID = 20
        private const val ADD_PC_INVITE_ID = 30
        private const val AUTO_UNLOCK_ID = 21
        private const val CONNECTION_ROUTES_ID = 22
        private const val RETRY_DIRECT_PROBE_ID = 23
        private const val FORGET_REMOTE_ID = 31

    }

    // UI Components
    private val hostUnlockUi by lazy { HostUnlockUi(this) }
    private var noPcFoundLayout: View? = null
    private lateinit var pcGridAdapter: PcGridAdapter
    private var pcListView: AbsListView? = null
    private var backgroundImageView: ImageView? = null
    /** 当前主题 overlay 已使用的背景色相桶（用于检测背景刷新后的桶位变化）。 */
    private var themedBgAccentBucket = Int.MIN_VALUE
    private var topSafeArea: Space? = null

    // State
    private var isFirstLoad = true
    private var freezeUpdates = false
    private var runningPolling = false
    private var inForeground = false
    private var completeOnCreateCalled = false
    private var pendingSplashFadeIn = true
    private var backgroundSourceDialogShowing = false
    private var startupUpdateCheckPending = false
    private var startupUpdateCheckRan = false
    private var lastShakeTime = 0L
    private var activeSceneNumber: Int? = null
    private var pendingAddedComputerUuid: String? = null
    private val exitGate = PcViewExitGate()

    // Helpers
    private lateinit var shortcutHelper: ShortcutHelper
    private var easyTierController: EasyTierController? = null
    private var analyticsManager: AnalyticsManager? = null
    private var shakeDetector: ShakeDetector? = null
    private var currentAddressDialog: android.app.Dialog? = null
    private var backgroundImageRefreshReceiver: BroadcastReceiver? = null

    // Single Job owning the current async background load. Replacing it on every
    // reload cancels any in-flight Glide work from the previous source so a late
    // completion cannot overpaint the newer selection.
    private var backgroundLoadJob: Job? = null
    private val backgroundTargetLock = Any()
    private var backgroundLoadGeneration = 0
    private var backgroundFutureTarget: FutureTarget<Bitmap>? = null
    /** 背景显示层的异步 Glide 请求（CustomTarget），换代时显式取消，防旧图迟到覆盖新图。 */
    private var backgroundDisplayTarget: Target<Drawable>? = null
    private var pipwBackgroundLease: PipwImageStore.Lease? = null
    private var displayedBackgroundKey: String? = null
    private var lastBackgroundSource: BackgroundSource? = null
    private var backgroundPrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    // Managers
    private var managerBinder: ComputerManagerService.ComputerManagerBinder? = null

    // Handlers
    private val refreshHandler = Handler(Looper.getMainLooper())
    private var pendingRefreshRunnable: Runnable? = null

    // 主线程作用域，用于收集 ComputerManagerService 的 Flow。onDestroy 时 cancel。
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pollingCollectJob: Job? = null
    private var pendingAppListRouteFailure: Intent? = null
    private var appListRecoveryJob: Job? = null
    private val foregroundDirectOpen = MutableStateFlow(false)
    private val remoteFailures = RemoteFailureHints()
    private val directPreflight by lazy {
        LanDirectPreflight(applicationContext, uiScope, foregroundDirectOpen, ::showDirectProbeResult,
            onEnrolled = { pcGridAdapter.setEnrolledHosts(it) },
            onProbing = { pcGridAdapter.setProbingHost(it) },
            onReady = { host ->
                host?.uuid?.let(remoteFailures::reset)
                pcGridAdapter.setVerifiedDirectHost(host)
            })
    }

    lateinit var clientName: String

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, binder: IBinder) {
            val localBinder = binder as ComputerManagerService.ComputerManagerBinder

            // 立即赋值并启动轮询，让 first-poll 的 SSL 握手与下面的预热并行——
            // pollComputer 路径只依赖 idManager.uniqueId（service.onCreate 已同步初始化），
            // 证书在 NvHTTP 第一次握手时才需要。原本在这里串行 waitForReady() +
            // getClientCertificate() 会把证书 IO/RSA keygen 的 100~2000ms 全部摞在
            // "PC 卡片亮起绿点" 的关键路径上，没必要。
            //
            // 即便预热慢于首次 tryPollIp，也只是把"加密初始化"这段时间从串行变成
            // 与网络往返重叠，最坏情况持平、最佳情况节省整段证书时间。
            managerBinder = localBinder
            if (inForeground) invitationService.value = localBinder
            showPendingAddedComputer()
            startComputerUpdates()

            // 后台预热：等 DiscoveryService bind（mDNS 可能还没好），并把客户端证书
            // 提到内存。这两件事都不在已知 PC 的 first-poll 关键路径上。
            uiScope.launch(Dispatchers.IO) {
                localBinder.waitForReady()
                AndroidCryptoProvider(this@PcView).getClientCertificate()
            }
        }

        override fun onServiceDisconnected(className: ComponentName) {
            managerBinder = null
            invitationService.value = null
            invitationJob?.cancel()
            directPreflight.stop()
            stopComputerUpdates()
        }
    }

    // Lifecycle Methods

    override fun onCreate(savedInstanceState: Bundle?) {
        // Install the SplashScreen API BEFORE super.onCreate so the system can hand off
        // the launch theme. On API 31+ this is the system SplashScreen; on lower APIs the
        // androidx core-splashscreen backport shows the static icon over splash_bg and then
        // hands control to postSplashScreenTheme (AppTheme).
        val splashScreen = installSplashScreen()
        themedBgAccentBucket = BgAccent.bucket(this)
        // Hold the splash on screen until PcView's real content view is inflated
        // (completeOnCreate -> initializeViews -> setContentView(activity_pc_view)).
        // Without this, the system fires onExitAnimationListener as soon as the
        // GL-detection surfaceView reports its first frame, which is just a tiny
        // black surface — causing a visible "black flash" before the real UI.
        // Safety cap: 1500ms — never block UI longer than that even on slow GL probes.
        val splashDeadline = SystemClock.uptimeMillis() + 1500L
        splashScreen.setKeepOnScreenCondition {
            !completeOnCreateCalled && SystemClock.uptimeMillis() < splashDeadline
        }
        // 自定义退场：纯淡出 + 极轻微的放大（1f→1.04f），用 Decelerate 收尾。
        // 之前的 AnticipateInterpolator(1.2f) + scale 1→1.15→0.7 是“反向回弹再急速缩小”
        // 的弹射动画，与 PcView 内容淡入并行时观感非常跳。改为单调减速、轻位移，
        // 让 splash 静静淡出、PcView 同步淡入，形成连贯的 cross-fade。
        splashScreen.setOnExitAnimationListener { provider ->
            val splashView = provider.view
            // provider.iconView is declared non-null in androidx core-splashscreen,
            // but on some OEM ROMs (e.g. Xiaomi HyperOS / Android 16) the system
            // SplashScreenView.getIconView() returns null and the Kotlin intrinsic
            // null-check (or the underlying NPE) crashes the launch. Guard it.
            val icon: View? = try { provider.iconView } catch (_: Throwable) { null }
            val animators = mutableListOf<android.animation.Animator>(
                ObjectAnimator.ofFloat(splashView, View.ALPHA, 1f, 0f)
            )
            if (icon != null) {
                animators += ObjectAnimator.ofFloat(icon, View.SCALE_X, 1f, 1.04f)
                animators += ObjectAnimator.ofFloat(icon, View.SCALE_Y, 1f, 1.04f)
                animators += ObjectAnimator.ofFloat(icon, View.ALPHA, 1f, 0f)
            }
            val set = AnimatorSet().apply {
                duration = 280L
                interpolator = DecelerateInterpolator(1.6f)
                playTogether(animators)
            }
            set.doOnEnd { provider.remove() }
            set.start()
        }
        super.onCreate(savedInstanceState)
        ConfigurationSyncScheduler.runNow(this)

        easyTierController = EasyTierController(this, this, lastNonConfigurationInstance as? Long)
        if (savedInstanceState == null) {
            easyTierController?.startOnEntry()
        }
        inForeground = true

        val glPrefs = GlPreferences.readPreferences(this)
        if (glPrefs.savedFingerprint != Build.FINGERPRINT || glPrefs.glRenderer.isEmpty()) {
            initGlRenderer(glPrefs)
        } else {
            LimeLog.info("Cached GL Renderer: " + glPrefs.glRenderer)
            completeOnCreate()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (completeOnCreateCalled) {
            initializeViews()
        }
        AboutDialogLauncher.onConfigurationChanged(this, newConfig)
    }

    override fun onResume() {
        super.onResume()
        UiHelper.showDecoderCrashDialog(this)
        inForeground = true
        invitationService.value = managerBinder
        startComputerUpdates()

        analyticsManager?.startUsageTracking()
        startShakeDetector()
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        requestPcViewExit()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode != KeyEvent.KEYCODE_BUTTON_B &&
            event.keyCode != KeyEvent.KEYCODE_ESCAPE &&
            event.keyCode != KeyEvent.KEYCODE_BACK
        ) {
            exitGate.cancel()
        }

        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_B ||
            event.keyCode == KeyEvent.KEYCODE_ESCAPE
        ) {
            if (super.dispatchKeyEvent(event)) {
                exitGate.cancel()
                return true
            }
            return UiDismissKeyHandler.handle(
                event.action,
                event.keyCode,
                ::requestPcViewExit,
                dismissOnBack = false
            )
        }
        return super.dispatchKeyEvent(event)
    }

    private fun requestPcViewExit() {
        if (exitGate.requestExit(SystemClock.uptimeMillis())) {
            finish()
        } else {
            showToast(getString(R.string.pcview_press_back_again_to_exit))
        }
    }

    override fun onPause() {
        super.onPause()
        exitGate.cancel()
        inForeground = false
        invitationService.value = null
        if (isFinishing) invitationJob?.cancel()
        val opening = remoteConnectJob
        val enrolled = resumableOpen
        resumableOpen = null
        if (!isFinishing && enrolled != null && opening?.isActive == true) {
            uiScope.launch {
                opening.join()
                val binder = invitationService.first { it != null } ?: return@launch
                val current = binder.getComputerSnapshot(enrolled.uuid ?: return@launch) ?: return@launch
                if (current.serverCert == enrolled.serverCert && current.pairState != PairState.NOT_PAIRED) {
                    openRemoteHost(current, DirectHostAction.APP_LIST, directOnly = true,
                        justEnrolled = true, resumeAfterPause = false)
                }
            }
        }
        opening?.cancel()
        appListRecoveryJob?.cancel()
        if (isFinishing) {
            directPreflight.exit()
        } else if (openingDirectChild || isChangingConfigurations) {
            directPreflight.stop(keepOpened = openingDirectChild)
        } else {
            directPreflight.pause()
        }
        openingDirectChild = false
        HostRouteLauncher.cancel(this)
        currentAddressDialog?.dismiss()
        stopComputerUpdates()

        analyticsManager?.stopUsageTracking()
        stopShakeDetector()
    }

    override fun onStop() {
        cancelQualityProbe?.invoke()
        super.onStop()
        Dialog.closeDialogs()
    }

    override fun onRetainNonConfigurationInstance(): Any? = easyTierController?.ownedSession

    override fun onDestroy() {
        AboutDialogLauncher.release(this)
        UpdateManager.cleanup()
        hostUnlockUi.release()
        directPreflight.stop()
        super.onDestroy()

        invitationInput?.dismiss()
        manualPairing?.cancel()
        uiScope.cancel()
        easyTierController?.onDestroy()
        if (managerBinder != null) {
            unbindService(serviceConnection)
        }
        if (currentAddressDialog != null) {
            currentAddressDialog?.dismiss()
            currentAddressDialog = null
        }
        unregisterBackgroundReceiver()
        unregisterBackgroundPrefsListener()
        cancelPreviousBackgroundLoad()
        pipwBackgroundLease?.close()
        pipwBackgroundLease = null

        analyticsManager?.cleanup()
        if (pendingRefreshRunnable != null) {
            refreshHandler.removeCallbacks(pendingRefreshRunnable!!)
            pendingRefreshRunnable = null
        }
    }

    // Initialization Methods

    private fun initGlRenderer(glPrefs: GlPreferences) {
        val surfaceView = GLSurfaceView(this)
        // This surface only queries GL_RENDERER. The default chooser insists on
        // RGB888 with no alpha and a depth buffer, which some devices lack.
        surfaceView.setEGLConfigChooser { egl, display ->
            val attributes = intArrayOf(
                EGL10.EGL_RED_SIZE, 4,
                EGL10.EGL_GREEN_SIZE, 4,
                EGL10.EGL_BLUE_SIZE, 4,
                EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                EGL10.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(egl.eglChooseConfig(display, attributes, configs, configs.size, count) && count[0] > 0) {
                "No EGL window config available for renderer probe"
            }
            checkNotNull(configs[0])
        }
        surfaceView.setRenderer(object : GLSurfaceView.Renderer {
            override fun onSurfaceCreated(gl10: GL10, eglConfig: EGLConfig) {
                glPrefs.glRenderer = gl10.glGetString(GL10.GL_RENDERER)
                glPrefs.savedFingerprint = Build.FINGERPRINT
                glPrefs.writePreferences()
                LimeLog.info("Fetched GL Renderer: " + glPrefs.glRenderer)
                runOnUiThread { completeOnCreate() }
            }

            override fun onSurfaceChanged(gl10: GL10, i: Int, i1: Int) {}

            override fun onDrawFrame(gl10: GL10) {}
        })
        setContentView(surfaceView)
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun completeOnCreate() {
        completeOnCreateCalled = true
        shortcutHelper = ShortcutHelper(this)
        UiHelper.setLocale(this)

        analyticsManager = AnalyticsManager.getInstance(this)
        analyticsManager?.logAppLaunch()
        // 延后 5 秒再做更新检查，避免一打开 PcView 就被对话框打断浏览
        scheduleStartupUpdateCheck()

        bindService(Intent(this, ComputerManagerService::class.java), serviceConnection,
            BIND_AUTO_CREATE
        )

        pcGridAdapter = PcGridAdapter(this, PreferenceConfiguration.readPreferences(this))
        pcGridAdapter.onAvatarClick = { openHost(it, DirectHostAction.QUICK_START) }

        initShakeDetector()
        registerBackgroundReceiver()
        registerBackgroundPrefsListener()
        initializeViews()
    }

    private fun initializeViews() {
        val loadGeneration = cancelPreviousBackgroundLoad()
        setContentView(R.layout.activity_pc_view)
        UiHelper.notifyNewRootView(this)

        // PcView 根布局从 0 淡入，与 splash 退场同时开始，形成 cross-fade：
        // - splash 退场 280ms，内容淡入 320ms + Decelerate，后者略长以接住视觉重量
        // - splash_bg 与 advance_setting_background 同色，背景层不会闪烁
        // - 仅首次 inflation 执行，旋转/配置变化不重复
        if (pendingSplashFadeIn) {
            pendingSplashFadeIn = false
            findViewById<View>(R.id.pcViewRootLayout)?.let { root ->
                root.alpha = 0f
                root.animate()
                    .alpha(1f)
                    .setDuration(320L)
                    .setInterpolator(DecelerateInterpolator(1.4f))
                    .start()
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setShouldDockBigOverlays(false)
        }

        topSafeArea = findViewById(R.id.topSafeArea)
        topSafeArea?.let {
            ViewCompat.setOnApplyWindowInsetsListener(it) { v, windowInsets ->
                val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
                v.layoutParams.height = insets.top
                windowInsets
            }
        }

        // Keep the edge-anchored scene rail clear of navigation bars and display cutouts.
        findViewById<View>(R.id.scenePresetContainer)?.let { sceneRail ->
            val initialParams = sceneRail.layoutParams as ViewGroup.MarginLayoutParams
            val baseBottomMargin = initialParams.bottomMargin
            val baseEndMargin = initialParams.marginEnd
            ViewCompat.setOnApplyWindowInsetsListener(sceneRail) { v, windowInsets ->
                val systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
                val displayCutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
                val safeBottom = maxOf(systemBars.bottom, displayCutout.bottom)
                val safeEnd = if (ViewCompat.getLayoutDirection(v) == ViewCompat.LAYOUT_DIRECTION_RTL) {
                    maxOf(systemBars.left, displayCutout.left)
                } else {
                    maxOf(systemBars.right, displayCutout.right)
                }
                (v.layoutParams as ViewGroup.MarginLayoutParams).apply {
                    bottomMargin = baseBottomMargin + safeBottom
                    marginEnd = baseEndMargin + safeEnd
                    v.layoutParams = this
                }
                windowInsets
            }
            ViewCompat.requestApplyInsets(sceneRail)
        }

        clientName = Settings.Global.getString(contentResolver, "device_name")
            ?: Build.MODEL
            ?: "Moonlight V+ Client"
        backgroundImageView = findViewById(R.id.pcBackgroundImage)

        loadBackgroundImage(loadGeneration)
        setupBackgroundImageLongPress()
        initSceneButtons()
        maybeShowBackgroundSourceDialog()
        // Surface any uncaught crash captured by CrashReporter on a previous run
        // so the user can ship the log back to the dev with one tap.
        com.limelight.crash.CrashReportPrompt.maybeShow(this)

        pcGridAdapter.updateLayoutWithPreferences(this, PreferenceConfiguration.readPreferences(this))
        setupButtons()
        setupAdapterFragment()

        noPcFoundLayout = findViewById(R.id.no_pc_found_layout)
        addAddComputerCard()
        updateNoPcFoundVisibility()
        handleInitialLoad()
        maybeShowPcViewFeatureGuide()
    }

    private fun maybeShowPcViewFeatureGuide() {
        ViewFeatureGuide.showWhenReady(
            activity = this,
            spec = FeatureGuideRegistry.PcViewDiscovery
        ) {
            val hostCard = currentGuideHostCard() ?: return@showWhenReady emptyList()

            buildList {
                add(ViewFeatureGuideStep(
                    { currentGuideHostCard() },
                    getString(R.string.pcview_guide_host_title),
                    getString(R.string.pcview_guide_host_body)
                ))
                findViewById<View>(R.id.pcToolbarMenuButton)?.let {
                    add(ViewFeatureGuideStep(
                        it,
                        getString(R.string.pcview_guide_more_title),
                        getString(R.string.pcview_guide_more_body)
                    ))
                }
                findViewById<View>(R.id.scenePresetContainer)?.let {
                    add(ViewFeatureGuideStep(
                        it,
                        getString(R.string.pcview_guide_scene_title),
                        getString(R.string.pcview_guide_scene_body)
                    ))
                }
            }
        }
    }

    private fun currentGuideHostCard(): View? {
        val list = pcListView ?: return null
        for (childIndex in 0 until list.childCount) {
            val adapterPosition = list.firstVisiblePosition + childIndex
            val item = pcGridAdapter.getItem(adapterPosition) as? ComputerObject ?: continue
            if (!PcGridAdapter.isAddComputerCard(item)) {
                return list.getChildAt(childIndex)
            }
        }
        return null
    }

    private fun setupButtons() {
        val settingsButton = findViewById<ImageButton>(R.id.settingsButton)
        val aboutButton = findViewById<ImageButton>(R.id.aboutButton)
        val easyTierButton = findViewById<ImageButton>(R.id.easyTierControlButton)
        val toolbarMenuButton = findViewById<ImageButton>(R.id.pcToolbarMenuButton)

        refreshAccentTintedToolbarIcons()
        settingsButton.setOnClickListener { startActivity(Intent(this, StreamSettings::class.java)) }

        aboutButton?.setOnClickListener { AboutDialogLauncher.show(this) }
        easyTierButton?.apply {
            val label = getString(R.string.easytier_panel_title)
            contentDescription = label
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, label)
            setOnClickListener { showEasyTierControlDialog() }
        }
        toolbarMenuButton?.setOnClickListener { showPcToolbarMenu(it) }
    }

    private fun showPcToolbarMenu(anchor: View) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val popupWidth = dpToPx(if (isLandscape) 256 else 236)

        lateinit var popup: PopupWindow
        val menu = object : LinearLayout(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (UiDismissKeyHandler.handle(event.action, event.keyCode, popup::dismiss)) {
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(4), dpToPx(6), dpToPx(4), dpToPx(6))
            background = ContextCompat.getDrawable(this@PcView, R.drawable.pc_toolbar_menu_panel_bg)
        }

        popup = PopupWindow(menu, popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                elevation = dpToPx(8).toFloat()
            }
        }

        addToolbarMenuItem(
            menu,
            R.drawable.ic_restore,
            getString(R.string.pcview_toolbar_restore_session)
        ) {
            popup.dismiss()
            restoreLastSession()
        }

        val showUnpaired = pcGridAdapter.isShowUnpairedDevices()
        addToolbarMenuItem(
            menu,
            if (showUnpaired) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
            getString(
                if (showUnpaired) R.string.pcview_toolbar_toggle_unpaired_hide
                else R.string.pcview_toolbar_toggle_unpaired_show
            )
        ) {
            popup.dismiss()
            toggleUnpairedDevices()
        }

        addToolbarMenuItem(
            menu,
            R.drawable.ic_theme_mode,
            getString(R.string.pcview_toolbar_theme),
            getThemeSummary(),
            accent = true
        ) {
            popup.dismiss()
            showAppThemeSheet(this) { recreate() }
        }

        menu.measure(
            View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        val anchorLocation = IntArray(2)
        anchor.getLocationOnScreen(anchorLocation)
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val menuHeight = menu.measuredHeight
        val anchorLeft = anchorLocation[0]
        val anchorTop = anchorLocation[1]
        val anchorRight = anchorLeft + anchor.width
        val anchorBottom = anchorTop + anchor.height

        val popupX = if (isLandscape) {
            anchorRight
        } else {
            anchorRight - popupWidth
        }.coerceIn(0, (screenWidth - popupWidth).coerceAtLeast(0))
        val desiredY = if (anchorBottom + menuHeight > screenHeight) {
            anchorTop - menuHeight
        } else {
            anchorBottom
        }
        val popupY = desiredY.coerceIn(0, (screenHeight - menuHeight).coerceAtLeast(0))
        popup.showAtLocation(anchor.rootView, Gravity.NO_GRAVITY, popupX, popupY)
    }

    private fun addToolbarMenuItem(
        parent: LinearLayout,
        iconRes: Int,
        title: String,
        subtitle: String? = null,
        accent: Boolean = false,
        onClick: () -> Unit
    ) {
        val iconColor = ColorStateList.valueOf(
            if (accent) UiHelper.accentColor(this)
            else ContextCompat.getColor(this, R.color.ui_shell_text_secondary)
        )
        val titleColor = ContextCompat.getColor(this, R.color.ui_shell_text_primary)
        val subtitleColor = ContextCompat.getColor(this, R.color.ui_shell_text_secondary)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            background = ContextCompat.getDrawable(this@PcView, R.drawable.pc_toolbar_menu_item_bg)
            minimumHeight = dpToPx(if (subtitle == null) 46 else 50)
            setPadding(dpToPx(10), dpToPx(6), dpToPx(10), dpToPx(6))
            setOnClickListener { onClick() }
        }

        row.addView(ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = iconColor
        }, LinearLayout.LayoutParams(dpToPx(22), dpToPx(22)).apply {
            marginEnd = dpToPx(10)
        })

        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@PcView).apply {
                text = title
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(titleColor)
                includeFontPadding = false
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            if (subtitle != null) {
                addView(TextView(this@PcView).apply {
                    text = subtitle
                    textSize = 11f
                    setTextColor(subtitleColor)
                    includeFontPadding = false
                    setPadding(0, dpToPx(3), 0, 0)
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ))
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        parent.addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dpToPx(1)
            bottomMargin = dpToPx(1)
        })
    }

    private fun getThemeSummary(): String = getString(
        R.string.theme_summary,
        getThemeModeLabel(AppTheme.getAppThemeMode(this)),
        getString(if (AppTheme.getAccentMode(this) == AppTheme.ACCENT_MODE_BG)
            R.string.theme_accent_background else R.string.theme_accent_pink),
    )

    /**
     * 背景换桶后重染工具栏上以 ?attr/appAccent 着色的图标。
     * 矢量在膨胀时一次性解析主题属性，主题 overlay 更新后不会自动重解析。
     */
    private fun refreshAccentTintedToolbarIcons() {
        val tint = ColorStateList.valueOf(UiHelper.accentColor(this))
        findViewById<ImageButton?>(R.id.settingsButton)?.setImageDrawable(
            MoonWheelDrawable(
                density = resources.displayMetrics.density,
                graphiteColor = ContextCompat.getColor(this, R.color.ui_shell_text_primary),
                accentColor = UiHelper.accentColor(this)
            )
        )
        findViewById<ImageButton?>(R.id.aboutButton)?.imageTintList = tint
        findViewById<ImageButton?>(R.id.easyTierControlButton)?.imageTintList = tint
        findViewById<ImageButton?>(R.id.pcToolbarMenuButton)?.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ui_shell_text_primary))
    }

    private fun getThemeModeLabel(mode: String): String {
        return when (mode) {
            AppTheme.THEME_MODE_LIGHT -> getString(R.string.pcview_theme_light)
            AppTheme.THEME_MODE_DARK -> getString(R.string.pcview_theme_dark)
            else -> getString(R.string.pcview_theme_follow_system)
        }
    }

    private fun dpToPx(value: Int): Int {
        return (value * resources.displayMetrics.density + 0.5f).toInt()
    }

    private fun setupAdapterFragment() {
        fragmentManager.beginTransaction()
                .replace(R.id.pcFragmentContainer, AdapterFragment())
                .commitAllowingStateLoss()
    }

    private fun updateNoPcFoundVisibility() {
        val isEmpty = pcGridAdapter.count == 0 ||
                (pcGridAdapter.count == 1 && PcGridAdapter.isAddComputerCard(pcGridAdapter.getItem(0) as ComputerObject))
        noPcFoundLayout?.visibility = if (isEmpty) View.VISIBLE else View.INVISIBLE
    }

    private fun handleInitialLoad() {
        if (isFirstLoad) {
            if (pendingRefreshRunnable != null) {
                refreshHandler.removeCallbacks(pendingRefreshRunnable!!)
                pendingRefreshRunnable = null
            }
            if (pcListView != null) {
                pcGridAdapter.notifyDataSetChanged()
            }
        } else {
            debouncedNotifyDataSetChanged()
        }
    }

    // Background Image Methods
    //
    // Design (issue #263 follow-up refactor): `BackgroundSource` is the single
    // authority over "where does the wallpaper come from" — it handles pref I/O,
    // URL construction, TV detection, legacy migration, and broadcasting
    // refreshes. This class just drives Glide against whatever target the
    // source returns, and cancels any in-flight load on reload so a stale
    // request can never overpaint a newer one.

    private fun loadBackgroundImage(existingGeneration: Int? = null, isFromShake: Boolean = false) {
        if (backgroundImageView == null) return

        val loadGeneration = existingGeneration ?: cancelPreviousBackgroundLoad()

        val orientation = resources.configuration.orientation
        val resolved = BackgroundSource.resolveCurrentTarget(this, orientation)
        if (loadGeneration != backgroundLoadGeneration) return
        val source = resolved.source
        val target = resolved.target
        lastBackgroundSource = source
        val guarded = PipwImages.handles(resolved)
        val hadPipwBackground = pipwBackgroundLease != null
        if (!guarded || pipwBackgroundLease?.key != resolved.cacheKey) {
            pipwBackgroundLease?.close()
            pipwBackgroundLease = null
        }
        if (guarded || hadPipwBackground) {
            backgroundImageView?.setImageDrawable(null)
            BgAccent.clear(this)
            refreshBackgroundAccent(BgAccent.NO_BUCKET)
        }

        if (target == null) {
            backgroundImageView?.setImageDrawable(
                when (source) {
                    BackgroundSource.Auto, BackgroundSource.Api, BackgroundSource.Local -> PixelMapBackgroundDrawable(this)
                    else -> null
                }
            )
            BgAccent.clear(this)
            refreshBackgroundAccent(BgAccent.NO_BUCKET)
            return
        }

        backgroundLoadJob = uiScope.launch {
            try {
                val lease = if (guarded) {
                    pipwBackgroundLease ?: PipwImages.get(this@PcView).acquire(resolved, orientation).also { pipwBackgroundLease = it }
                } else null
                val verified = lease?.await()
                val bitmap = withContext(Dispatchers.IO) {
                    decodeBackgroundBitmap(resolved, loadGeneration, verified)
                }
                if (isActive) {
                    applyNewBackgroundAndAccent(bitmap, loadGeneration, resolved.cacheKey, guarded)
                    if (isFromShake && loadGeneration == backgroundLoadGeneration) {
                        showToast(getString(R.string.background_refreshed_with_remaining, getRemainingRefreshCount()))
                    }
                }
            } catch (_: CancellationException) {
                // Superseded by a newer load; nothing to do.
            } catch (e: ExecutionException) {
                if (guarded) LimeLog.warning("Pipw background decode failed") else handleGlideException(e)
                if (isFromShake && loadGeneration == backgroundLoadGeneration) {
                    showToast(getString(R.string.refresh_failed_network))
                }
            } catch (e: Exception) {
                if (guarded) LimeLog.warning("Pipw background unavailable") else e.printStackTrace()
                if (isFromShake && loadGeneration == backgroundLoadGeneration) {
                    showToast(getString(R.string.refresh_failed_with_error, friendlyNetworkError(e)))
                }
            }
        }
    }

    /** Glide target normalization: HTTP URLs go straight, filesystem paths become Files. */
    private fun resolveGlideTarget(target: String): Any {
        if (target.startsWith("http")) return target
        val localFile = File(target)
        return if (localFile.exists()) localFile
        else target // let Glide surface the error
    }

    /**
     * Local backgrounds never need more pixels than the display. Decoding a
     * gallery image at its original dimensions can exceed Android's Canvas
     * bitmap limit before the ImageView can scale it (issue #447).
     */
    private fun backgroundDecodeSize(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        return metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
    }

    private fun decodeBackgroundBitmap(
        resolved: BackgroundSource.ResolvedTarget,
        loadGeneration: Int,
        verified: File? = null
    ): Bitmap {
        val target = requireNotNull(resolved.target)
        val (width, height) = backgroundDecodeSize()
        val request = Glide.with(this@PcView as Context)
            .asBitmap()
            .load(verified ?: resolveGlideTarget(target))
            .skipMemoryCache(true)
            .signature(ObjectKey(resolved.cacheKey))
            // Keep the exact response bytes so settings can reuse the image
            // selected by random-image APIs instead of issuing a second draw.
            .diskCacheStrategy(if (verified != null) DiskCacheStrategy.NONE else DiskCacheStrategy.DATA)
            // 显示解码一律按屏幕尺寸降采样。随机图源可能返回 8K 级原图，
            // 全分辨率位图塞进 ImageView 会触发 "Canvas: trying to draw too
            // large bitmap" 崩溃；长按保存走 DATA 磁盘缓存独立重解码，不受影响。
            .override(width, height)
            .downsample(DownsampleStrategy.CENTER_INSIDE)

        val futureTarget = if (resolved.source !== BackgroundSource.Local) {
            request.submit()
        } else {
            request
                .apply(
                    RequestOptions()
                        .format(DecodeFormat.PREFER_RGB_565)
                )
                .submit(width, height)
        }

        val retained = synchronized(backgroundTargetLock) {
            if (loadGeneration != backgroundLoadGeneration) {
                false
            } else {
                backgroundFutureTarget = futureTarget
                true
            }
        }
        if (!retained) {
            futureTarget.cancel(true)
            Glide.with(applicationContext).clear(futureTarget)
            throw CancellationException("Background load was superseded")
        }

        return futureTarget.get()
    }

    /**
     * Stops the previous decode after releasing both Glide targets. Returns a
     * token that prevents an older request from replacing a newer wallpaper.
     */
    private fun cancelPreviousBackgroundLoad(): Int {
        backgroundLoadJob?.cancel()
        displayedBackgroundKey = null
        backgroundImageView?.let { Glide.with(applicationContext).clear(it) }
        backgroundDisplayTarget?.let { Glide.with(applicationContext).clear(it) }
        backgroundDisplayTarget = null

        val (generation, previousTarget) = synchronized(backgroundTargetLock) {
            backgroundLoadGeneration += 1
            backgroundLoadGeneration to backgroundFutureTarget.also {
                backgroundFutureTarget = null
            }
        }
        previousTarget?.let {
            it.cancel(true)
            Glide.with(applicationContext).clear(it)
        }
        return generation
    }

    /**
     * 新背景位图落地：先提取主导色相并同步强调色（跟随壁纸模式下桶位变化时
     * 重叠 overlay、重绑列表、重染工具栏图标——不能 recreate：随机图源每次
     * 加载都是新图，recreate 会触发无限循环），再做模糊处理上屏。
     * 所有背景加载路径（loadBackgroundImage / refreshBackgroundImage）都必须走这里，
     * 否则强调色会落后背景一次刷新。
     */
    private suspend fun applyNewBackgroundAndAccent(bitmap: Bitmap, loadGeneration: Int, key: String, guarded: Boolean) {
        // 先于模糊处理提取主导色相（源头图信息量最大）
        val bucket = withContext(Dispatchers.Default) { BgAccent.extractHueBucket(bitmap) }
        if (loadGeneration != backgroundLoadGeneration) return
        BgAccent.saveBucket(this, bucket)
        refreshBackgroundAccent(bucket)
        applyBlurredBackground(bitmap, loadGeneration, key, guarded)
    }

    private fun refreshBackgroundAccent(bucket: Int) {
        if (bucket == themedBgAccentBucket) return
        themedBgAccentBucket = bucket
        AppTheme.applyTo(this)
        pcGridAdapter.notifyDataSetChanged()
        refreshAccentTintedToolbarIcons()
        findViewById<com.limelight.ui.HostSearchRadarView>(R.id.host_search_radar)?.refreshAccentColor()
    }

    private fun applyBlurredBackground(bitmap: Bitmap, loadGeneration: Int, key: String, guarded: Boolean) {
        if (backgroundImageView == null) return
        // 兜底钳制：任何路径传入的位图都不得超过 2 倍屏幕像素，防止 Canvas 崩溃
        val metrics = resources.displayMetrics
        val maxPixels = metrics.widthPixels.toLong() * metrics.heightPixels * 2
        val bitmapPixels = bitmap.width.toLong() * bitmap.height
        val safe = if (bitmapPixels > maxPixels) {
            val scale = Math.sqrt(maxPixels.toDouble() / bitmapPixels)
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        val displayTarget = object : CustomTarget<Drawable>() {
            override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                // 代际守卫：旧代的慢速模糊完成后不得覆盖新一代背景
                if (loadGeneration == backgroundLoadGeneration) {
                    backgroundImageView?.setImageDrawable(resource)
                    displayedBackgroundKey = key
                }
            }

            override fun onLoadCleared(placeholder: Drawable?) {
                if (loadGeneration == backgroundLoadGeneration) {
                    backgroundImageView?.setImageDrawable(placeholder)
                }
            }
        }
        backgroundDisplayTarget = displayTarget
        Glide.with(this as Context)
                .load(safe)
                .diskCacheStrategy(if (guarded) DiskCacheStrategy.NONE else DiskCacheStrategy.AUTOMATIC)
                .skipMemoryCache(guarded)
                .apply(RequestOptions.bitmapTransform(BlurTransformation(2, 3)))
                .transform(ColorFilterTransformation(Color.argb(120, 0, 0, 0)))
                .into(displayTarget)
    }

    private fun handleGlideException(e: ExecutionException) {
        val cause = e.cause
        if (cause != null) {
            val msg = cause.message
            if (msg != null && (msg.contains("HttpException") || msg.contains("SocketException") || msg.contains("MediaMetadataRetriever"))) {
                LimeLog.warning("Background image download failed: $msg")
                return
            }
        }
        e.printStackTrace()
    }

    private fun setupBackgroundImageLongPress() {
        backgroundImageView?.setOnLongClickListener {
            saveImageWithPermissionCheck()
            true
        }
    }

    private fun scheduleStartupUpdateCheck(delayMs: Long = STARTUP_UPDATE_CHECK_DELAY) {
        refreshHandler.postDelayed({ runStartupUpdateCheckWhenIdle() }, delayMs)
    }

    private fun runStartupUpdateCheckWhenIdle() {
        if (startupUpdateCheckRan || isFinishing || isDestroyed) {
            return
        }
        if (backgroundSourceDialogShowing) {
            startupUpdateCheckPending = true
            return
        }

        startupUpdateCheckPending = false
        startupUpdateCheckRan = true
        UpdateManager.checkForUpdatesOnStartup(this)
    }

    private fun resumePendingStartupUpdateCheck() {
        if (!startupUpdateCheckPending || backgroundSourceDialogShowing) {
            return
        }
        scheduleStartupUpdateCheck(STARTUP_DIALOG_GAP_DELAY)
    }

    /**
     * First-launch background source picker (issue #263).
     *
     * - TV / Leanback devices: no dialog. Keep the offline V/+ map default.
     * - Everyone else on a fresh install: one-time picker so nobody is
     *   ambushed by animé wallpapers in public / at work.
     * - Anyone who already picked, or who already saw+dismissed the dialog,
     *   is skipped (idempotent).
     */
    private fun maybeShowBackgroundSourceDialog() {
        if (BackgroundSource.isDialogShown(this)) return

        // Running current() also runs the legacy migration once, so after this
        // call `background_source` is authoritative.
        val existing = BackgroundSource.current(this)
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        if (prefs.contains(BackgroundSource.KEY_SOURCE) && existing !is BackgroundSource.Auto) {
            // User already picked something explicit; just remember we're done.
            BackgroundSource.markDialogShown(this)
            return
        }
        if (BackgroundSource.isTvDevice(this)) {
            BackgroundSource.setActive(this, BackgroundSource.Auto)
            return
        }

        val choices = listOf(
            BackgroundSource.Picsum to R.string.background_source_picsum,
            BackgroundSource.Pipw   to R.string.background_source_pipw,
            BackgroundSource.None   to R.string.background_source_none,
        )

        val dialog = AlertDialog.Builder(this, R.style.AppDialogStyle)
            .setCustomTitle(createBackgroundSourceDialogHeader())
            .setItems(choices.map { getString(it.second) }.toTypedArray()) { _, which ->
                BackgroundSource.setActive(this, choices[which].first)
            }
            .setNegativeButton(R.string.background_source_dialog_later) { _, _ ->
                // Defer: remember the nag, keep Auto default.
                BackgroundSource.setActive(this, BackgroundSource.Auto)
            }
            .setOnCancelListener {
                BackgroundSource.setActive(this, BackgroundSource.Auto)
            }
            .create()

        dialog.setOnDismissListener {
            backgroundSourceDialogShowing = false
            resumePendingStartupUpdateCheck()
        }
        backgroundSourceDialogShowing = true
        dialog.show()
        AppDialogStyler.applySystemChoiceList(dialog, this)
    }

    private fun createBackgroundSourceDialogHeader(): View {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        fun matchWrapParams() = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(22), dp(28), dp(8))
            addView(TextView(this@PcView).apply {
                text = getString(R.string.background_source_dialog_title)
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                textSize = 20f
                setTextColor(ContextCompat.getColor(this@PcView, R.color.app_dialog_title_color))
                setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }, matchWrapParams())
            addView(TextView(this@PcView).apply {
                text = getString(R.string.background_source_dialog_message)
                gravity = Gravity.CENTER
                textSize = 14f
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(8), 0, 0)
                setTextColor(ContextCompat.getColor(this@PcView, R.color.app_dialog_subtitle_color))
                setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }, matchWrapParams())
        }
    }

    private fun refreshBackgroundImage(isFromShake: Boolean) {
        BackgroundSource.invalidateResolvedTarget()
        loadBackgroundImage(isFromShake = isFromShake)
    }

    /** 把 Glide / 网络异常翻译成给用户看的简短提示，避免展示 stack trace 风格的英文。 */
    private fun friendlyNetworkError(e: Throwable): String {
        // 拆掉 ExecutionException 包装
        val cause = (e as? ExecutionException)?.cause ?: e
        val msg = cause.message ?: ""
        return when {
            cause is IOException -> getString(R.string.refresh_failed_network)
            msg.contains("HttpException") || msg.contains("status code") ||
            msg.contains("SocketException") || msg.contains("UnknownHost") ||
            msg.contains("timeout", ignoreCase = true) ->
                getString(R.string.refresh_failed_network)
            else -> cause.javaClass.simpleName
        }
    }

    // Image Save Methods

    private fun saveImageWithPermissionCheck() {
        val resolved = BackgroundSource.resolveCurrentTarget(
            this,
            resources.configuration.orientation
        )
        if (resolved.target == null || backgroundImageView?.drawable == null || displayedBackgroundKey != resolved.cacheKey) {
            showToast(getString(R.string.image_not_loaded_please_retry))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            showToast(getString(R.string.storage_permission_required))
            requestStoragePermission()
            return
        }
        showToast(getString(R.string.downloading_image_please_wait))
        saveResolvedBackground(resolved)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun requestStoragePermission() {
        try {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            intent.data = "package:$packageName".toUri()
            startActivity(intent)
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    /**
     * Save only the bytes belonging to the wallpaper currently on screen.
     * A cache miss must never fall back to a fresh network request because
     * random-image endpoints can return a different wallpaper for the same URL.
     */
    private fun saveResolvedBackground(resolved: BackgroundSource.ResolvedTarget) {
        val snapshot = if (PipwImages.handles(resolved)) pipwBackgroundLease?.retainReady() else null
        if (PipwImages.handles(resolved) && snapshot == null) {
            showToast(getString(R.string.image_not_loaded_please_retry))
            return
        }
        val saveJob = uiScope.launch {
            try {
                val verified = snapshot?.await()
                val file = withContext(Dispatchers.IO) {
                    if (verified != null) saveReviewedPipwImage(verified)
                    else saveResolvedBackgroundFromCache(resolved)
                }
                refreshSystemPic(file)
                showToast(getString(R.string.image_saved_successfully))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (snapshot == null) e.printStackTrace() else LimeLog.warning("Pipw image export failed")
                if (snapshot != null) showToast(getString(R.string.toast_image_save_failed))
                else showToast(getString(R.string.image_save_failed_with_error, e.message))
            } finally {
                snapshot?.close()
            }
        }
        saveJob.invokeOnCompletion { snapshot?.close() }
    }

    private fun saveResolvedBackgroundFromCache(
        resolved: BackgroundSource.ResolvedTarget
    ): File {
        val target = requireNotNull(resolved.target)
        val futureTarget = Glide.with(applicationContext)
            .asBitmap()
            .load(resolveGlideTarget(target))
            .apply(
                RequestOptions()
                    .signature(ObjectKey(resolved.cacheKey))
                    .diskCacheStrategy(DiskCacheStrategy.DATA)
                    .onlyRetrieveFromCache(true)
            )
            .submit()

        try {
            return writeBitmapToFile(futureTarget.get())
        } finally {
            Glide.with(applicationContext).clear(futureTarget)
        }
    }

    private fun backgroundSaveDirectory(): File {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "vplus"
        )
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Failed to create directory")
        }
        return dir
    }

    private fun saveReviewedPipwImage(verified: File): File {
        val extension = PipwImages.imageExtension(verified)
        return BackgroundImageExport.write(backgroundSaveDirectory(), extension) { output ->
            verified.inputStream().use { it.copyTo(output) }
        }
    }

    private fun writeBitmapToFile(bitmap: Bitmap): File {
        return BackgroundImageExport.write(backgroundSaveDirectory(), "png") { outputStream ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)) {
                throw IOException("Failed to encode bitmap")
            }
        }
    }

    private fun refreshSystemPic(file: File) {
        val intent = Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE)
        intent.data = Uri.fromFile(file)
        sendBroadcast(intent)
    }

    // Shake Detection Methods

    private fun initShakeDetector() {
        shakeDetector = ShakeDetector(this)
        shakeDetector?.setSensitivity(ShakeDetector.SENSITIVITY_MEDIUM)
    }

    private fun startShakeDetector() {
        if (shakeDetector == null) return
        try {
            shakeDetector?.start(getSystemService(SENSOR_SERVICE) as SensorManager)
        } catch (e: Exception) {
            LimeLog.warning("shakeDetector start failed: " + e.message)
        }
    }

    private fun stopShakeDetector() {
        if (shakeDetector == null) return
        try {
            shakeDetector?.stop()
        } catch (e: Exception) {
            LimeLog.warning("shakeDetector stop failed: " + e.message)
        }
    }

    override fun hearShake() {
        // Procedural/empty backgrounds have nothing to refresh and consume no download quota.
        if (BackgroundSource.resolveCurrentTarget(this, resources.configuration.orientation).target == null) return
        val currentTime = System.currentTimeMillis()

        if (currentTime - lastShakeTime < SHAKE_DEBOUNCE_INTERVAL) {
            val remaining = (SHAKE_DEBOUNCE_INTERVAL - (currentTime - lastShakeTime)) / 1000
            runOnUiThread { showToast(getString(R.string.please_wait_seconds, remaining)) }
            return
        }

        if (!canRefreshToday()) {
            runOnUiThread { showToast(getString(R.string.daily_limit_reached)) }
            return
        }

        lastShakeTime = currentTime
        incrementRefreshCount()
        val remaining = getRemainingRefreshCount()

        runOnUiThread {
            showToast(getString(R.string.refreshing_with_remaining, remaining))
            refreshBackgroundImage(true)
        }
    }

    private fun getTodayDateString(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    private fun canRefreshToday(): Boolean {
        val prefs = getSharedPreferences(REFRESH_PREF_NAME, MODE_PRIVATE)
        val today = getTodayDateString()
        val savedDate = prefs.getString(REFRESH_DATE_KEY, "")
        val count = prefs.getInt(REFRESH_COUNT_KEY, 0)

        if (today != savedDate) {
            prefs.edit {
                putString(REFRESH_DATE_KEY, today)
                    .putInt(REFRESH_COUNT_KEY, 0)
            }
            return true
        }
        return count < MAX_DAILY_REFRESH
    }

    private fun getRemainingRefreshCount(): Int {
        val prefs = getSharedPreferences(REFRESH_PREF_NAME, MODE_PRIVATE)
        val today = getTodayDateString()
        val savedDate = prefs.getString(REFRESH_DATE_KEY, "")
        val count = prefs.getInt(REFRESH_COUNT_KEY, 0)

        return if (today == savedDate) 0.coerceAtLeast(MAX_DAILY_REFRESH - count) else MAX_DAILY_REFRESH
    }

    private fun incrementRefreshCount() {
        val prefs = getSharedPreferences(REFRESH_PREF_NAME, MODE_PRIVATE)
        val today = getTodayDateString()
        val savedDate = prefs.getString(REFRESH_DATE_KEY, "")
        val count = if (today == savedDate) prefs.getInt(REFRESH_COUNT_KEY, 0) else 0

        prefs.edit {
            putString(REFRESH_DATE_KEY, today)
                .putInt(REFRESH_COUNT_KEY, count + 1)
        }
    }

    // Background Receiver Methods

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerBackgroundReceiver() {
        backgroundImageRefreshReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (BackgroundSource.ACTION_REFRESH == intent.action) {
                    loadBackgroundImage()
                }
            }
        }

        val filter = IntentFilter(BackgroundSource.ACTION_REFRESH)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(backgroundImageRefreshReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(backgroundImageRefreshReceiver, filter)
        }
    }

    private fun unregisterBackgroundReceiver() {
        if (backgroundImageRefreshReceiver != null) {
            try {
                unregisterReceiver(backgroundImageRefreshReceiver)
            } catch (e: IllegalArgumentException) {
                LimeLog.warning("Failed to unregister background receiver: " + e.message)
            }
        }
    }

    /**
     * Live-reload the background when any related preference changes (ListPreference
     * in Settings, EditTextPreference for custom API URL, or the local path written
     * by the image picker). This replaces the previous onResume-snapshot
     * hack — as soon as the user confirms a change in Settings, we react.
     */
    private fun registerBackgroundPrefsListener() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        backgroundPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                BackgroundSource.KEY_SOURCE,
                BackgroundSource.KEY_API_URL,
                BackgroundSource.KEY_LOCAL_PATH -> loadBackgroundImage()
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(backgroundPrefsListener)
    }

    private fun unregisterBackgroundPrefsListener() {
        backgroundPrefsListener?.let {
            PreferenceManager.getDefaultSharedPreferences(this)
                .unregisterOnSharedPreferenceChangeListener(it)
        }
        backgroundPrefsListener = null
    }

    // Computer Manager Methods

    private fun startComputerUpdates() {
        val binder = managerBinder ?: return
        if (inForeground) {
            pendingAppListRouteFailure?.let {
                pendingAppListRouteFailure = null
                recoverInitialAppListRoute(binder, it)
            }
        }
        // Pairing pauses polling, but AppView route recovery is independent of it.
        if (manualPairing != null || invitationJob != null) return
        if (inForeground && LanDirectRuntime.isFeatureEnabled()) {
            directPreflight.start(binder)
        }
        if (runningPolling || !inForeground) return

        freezeUpdates = false
        pollingCollectJob?.cancel()
        pollingCollectJob = uiScope.launch(start = CoroutineStart.UNDISPATCHED) {
            binder.computerUpdates
                .filter { !freezeUpdates }
                .collect { update ->
                    val details = update.uuid?.let(binder::getComputerSnapshot) ?: return@collect
                    updateComputer(details)
                    if (details.pairState == PairState.PAIRED) {
                        shortcutHelper.createAppViewShortcutForOnlineHost(details)
                    }
                }
        }
        // A direct session can finish while the host list is paused. Refresh its temporary
        // address before an initial poll could leave the old card appearing online.
        val directHosts = (0 until pcGridAdapter.rawCount).mapNotNull { index ->
            val row = pcGridAdapter.getRawItem(index)
            if (PcGridAdapter.isAddComputerCard(row) || row.details.activeAddress?.address != LanDirectConfig.LOOPBACK) null
            else row.details.uuid
        }
        directHosts.mapNotNull(binder::getComputerSnapshot).forEach(::updateComputer)
        binder.startPolling()
        runningPolling = true
    }

    private fun stopComputerUpdates() {
        if (!runningPolling) return

        freezeUpdates = true
        pollingCollectJob?.cancel()
        pollingCollectJob = null
        managerBinder?.stopPolling()

        runningPolling = false
    }

    private suspend fun stopComputerUpdatesAndWait() {
        val binder = managerBinder
        val shouldWait = binder != null && runningPolling
        stopComputerUpdates()
        if (shouldWait) {
            runInterruptible(Dispatchers.IO) {
                binder?.waitForPollingStopped()
            }
        }
    }

    private fun debouncedNotifyDataSetChanged() {
        if (pendingRefreshRunnable != null) {
            refreshHandler.removeCallbacks(pendingRefreshRunnable!!)
        }

        pendingRefreshRunnable = Runnable {
            // FLIP 重排动画：对当前可见 item 在 notifyDataSetChanged 前后做位置 diff，
            // 把"被搬走"的 view 先视觉上拉回旧位置，再 animate 到新位置，O(可见数) 开销。
            animateReorderAndNotify()
            pendingRefreshRunnable = null
        }

        refreshHandler.postDelayed(pendingRefreshRunnable!!, REFRESH_DEBOUNCE_DELAY)
    }

    private fun animateReorderAndNotify() {
        val listView = pcListView
        if (listView == null || isFirstLoad) {
            pcGridAdapter.notifyDataSetChanged()
            return
        }

        // 1. 快照可见 item 的顺序与位置：UUID -> (left, top)（含 translation 兼容上一轮 FLIP）
        // 注意：GridView 同行交换 top 不变，必须同时记录 left 才能感知水平位移
        // ⚠️ UUID 必须从 view.tag 反查（pc_grid_item 在 getView 中绑定），不能调 adapter.getItem(pos)
        //     —— 调用方在 resort() 之后才进来，此时 itemList 已经是 NEW 顺序，但可见 children 还在旧布局
        val firstVisible = listView.firstVisiblePosition
        val visibleCount = listView.childCount
        val oldPositions = HashMap<String, IntArray>(visibleCount)
        val oldOrder = ArrayList<String>(visibleCount)
        for (i in 0 until visibleCount) {
            val v = listView.getChildAt(i)
            val uuid = v.getTag(R.id.grid_text) as? String ?: continue
            oldPositions[uuid] = intArrayOf(
                v.left + v.translationX.toInt(),
                v.top + v.translationY.toInt()
            )
            oldOrder.add(uuid)
        }

        pcGridAdapter.notifyDataSetChanged()

        if (oldOrder.isEmpty()) return

        // 早退：可见区 UUID 顺序未变 → 跳过 FLIP（绝大多数轮询通知都走这条路）
        var orderChanged = false
        for (i in oldOrder.indices) {
            val pos = firstVisible + i
            val item = pcGridAdapter.getItem(pos) as? ComputerObject
            if (item?.details?.uuid != oldOrder[i]) {
                orderChanged = true
                break
            }
        }
        if (!orderChanged) return

        // 2. 下一帧布局完成时：把每个仍可见的旧 UUID 视图先拉到旧位置，再动画归零
        listView.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                listView.viewTreeObserver.removeOnPreDrawListener(this)
                for (i in 0 until listView.childCount) {
                    val view = listView.getChildAt(i)
                    val uuid = view.getTag(R.id.grid_text) as? String ?: continue
                    val old = oldPositions[uuid] ?: continue
                    val dx = old[0] - view.left
                    val dy = old[1] - view.top
                    if (dx == 0 && dy == 0) continue
                    // 取消上一轮 FLIP 动画，避免叠加导致跳变
                    view.animate().cancel()
                    view.translationX = dx.toFloat()
                    view.translationY = dy.toFloat()
                    view.animate()
                        .translationX(0f)
                        .translationY(0f)
                        .setDuration(280L)
                        .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                        .start()
                }
                return true
            }
        })
    }

    private fun updateComputer(details: ComputerDetails) {
        if (PcGridAdapter.ADD_COMPUTER_UUID == details.uuid) return

        val existingEntry = findComputerByUuid(details.uuid)

        if (existingEntry != null) {
            existingEntry.details = details
            pcGridAdapter.resort()
        } else {
            addNewComputer(details)
        }

        if (LanDirectRuntime.isFeatureEnabled()) directPreflight.updateHost(details)
        debouncedNotifyDataSetChanged()
    }

    private fun findComputerByUuid(uuid: String?): ComputerObject? {
        for (i in 0 until pcGridAdapter.rawCount) {
            val computer = pcGridAdapter.getRawItem(i)
            if (!PcGridAdapter.isAddComputerCard(computer) && uuid != null && uuid == computer.details.uuid) {
                return computer
            }
        }
        return null
    }

    private fun addNewComputer(details: ComputerDetails) {
        val newComputer = ComputerObject(details)
        pcGridAdapter.addComputer(newComputer)

        val isUnpaired = details.state == ComputerDetails.State.ONLINE
                && details.pairState == PairState.NOT_PAIRED

        if (isUnpaired && !pcGridAdapter.isShowUnpairedDevices()) {
            pcGridAdapter.setShowUnpairedDevices(true)
            showToast(getString(R.string.new_unpaired_device_shown))
        }

        noPcFoundLayout?.visibility = View.INVISIBLE

        if (pcListView != null && !isFirstLoad) {
            pcListView?.scheduleLayoutAnimation()
        }
    }

    private fun removeComputerFromGrid(details: ComputerDetails) {
        details.uuid?.let(remoteFailures::reset)
        directPreflight.removeHost(details.uuid!!)
        for (i in 0 until pcGridAdapter.rawCount) {
            val computer = pcGridAdapter.getRawItem(i)
            if (!PcGridAdapter.isAddComputerCard(computer) && details.uuid == computer.details.uuid) {
                pcGridAdapter.removeComputer(computer)
                pcGridAdapter.notifyDataSetChanged()

                if (countRealComputers() == 0) {
                    noPcFoundLayout?.visibility = View.VISIBLE
                }
                break
            }
        }
    }

    private fun countRealComputers(): Int {
        var count = 0
        for (i in 0 until pcGridAdapter.rawCount) {
            if (!PcGridAdapter.isAddComputerCard(pcGridAdapter.getRawItem(i))) {
                count++
            }
        }
        return count
    }

    private fun addAddComputerCard() {
        for (i in 0 until pcGridAdapter.rawCount) {
            if (PcGridAdapter.isAddComputerCard(pcGridAdapter.getRawItem(i))) {
                return
            }
        }

        val addDetails = ComputerDetails()
        addDetails.uuid = PcGridAdapter.ADD_COMPUTER_UUID
        try {
            addDetails.name = getString(R.string.title_add_pc)
        } catch (e: Exception) {
            addDetails.name = getString(R.string.title_add_pc_choose)
        }
        addDetails.state = ComputerDetails.State.UNKNOWN

        pcGridAdapter.addComputer(ComputerObject(addDetails))
        pcGridAdapter.notifyDataSetChanged()

        noPcFoundLayout?.visibility = View.INVISIBLE
    }

    // Toggle Unpaired Hosts

    private fun toggleUnpairedDevices() {
        val newState = !pcGridAdapter.isShowUnpairedDevices()
        pcGridAdapter.setShowUnpairedDevices(newState)
        showToast(if (newState) getString(R.string.unpaired_devices_shown) else getString(R.string.unpaired_devices_hidden))
    }

    // Scene Configuration Methods

    private data class SceneConfiguration(
            val width: Int,
            val height: Int,
            val isNativeResolution: Boolean,
            val isCustomResolution: Boolean,
            val fps: Int,
            val bitrate: Int,
            val enableAdaptiveBitrate: Boolean,
            val abrMode: String,
            val videoFormat: PreferenceConfiguration.FormatOption,
            val framePacing: Int,
            val stretchVideo: Boolean,
            val enableSops: Boolean,
            val unlockFps: Boolean,
            val reduceRefreshRate: Boolean,
            val fullRange: Boolean,
            val enable10BitEncoding: Boolean,
            val enableHdr: Boolean,
            val enableHdrHighBrightness: Boolean,
            val hdrMode: Int,
            val enablePerfOverlay: Boolean,
            val perfOverlayLocked: Boolean,
            val perfOverlayBgOpacity: Int,
            val perfOverlayOrientation: PreferenceConfiguration.PerfOverlayOrientation,
            val perfOverlayPosition: PreferenceConfiguration.PerfOverlayPosition,
            val perfOverlayStyle: PerfHudDensity
    ) {
        fun applyTo(prefs: PreferenceConfiguration): PreferenceConfiguration {
            prefs.width = width
            prefs.height = height
            prefs.isNativeResolution = isNativeResolution
            prefs.isCustomResolution = isCustomResolution
            prefs.fps = fps
            prefs.bitrate = bitrate
            prefs.enableAdaptiveBitrate = enableAdaptiveBitrate
            prefs.abrMode = abrMode
            prefs.videoFormat = videoFormat
            prefs.framePacing = framePacing
            prefs.stretchVideo = stretchVideo
            prefs.enableSops = enableSops
            prefs.unlockFps = unlockFps
            prefs.reduceRefreshRate = reduceRefreshRate
            prefs.fullRange = fullRange
            prefs.enable10BitEncoding = enable10BitEncoding
            prefs.enableHdr = enableHdr
            prefs.enableHdrHighBrightness = enableHdrHighBrightness
            prefs.hdrMode = hdrMode
            prefs.enablePerfOverlay = enablePerfOverlay
            prefs.perfOverlayLocked = perfOverlayLocked
            prefs.perfOverlayBgOpacity = perfOverlayBgOpacity
            prefs.perfOverlayOrientation = perfOverlayOrientation
            prefs.perfOverlayPosition = perfOverlayPosition
            prefs.perfOverlayStyle = perfOverlayStyle
            return prefs
        }

        fun toJson(): JSONObject {
            return JSONObject().apply {
                put("width", width)
                put("height", height)
                put("isNativeResolution", isNativeResolution)
                put("isCustomResolution", isCustomResolution)
                put("fps", fps)
                put("bitrate", bitrate)
                put("enableAdaptiveBitrate", enableAdaptiveBitrate)
                put("abrMode", abrMode)
                put("videoFormat", videoFormat.name)
                put("framePacing", framePacing)
                put("stretchVideo", stretchVideo)
                put("enableSops", enableSops)
                put("unlockFps", unlockFps)
                put("reduceRefreshRate", reduceRefreshRate)
                put("fullRange", fullRange)
                put("enable10BitEncoding", enable10BitEncoding)
                put("enableHdr", enableHdr)
                put("enableHdrHighBrightness", enableHdrHighBrightness)
                put("hdrMode", hdrMode)
                put("enablePerfOverlay", enablePerfOverlay)
                put("perfOverlayLocked", perfOverlayLocked)
                put("perfOverlayBgOpacity", perfOverlayBgOpacity)
                put("perfOverlayOrientation", perfOverlayOrientation.name)
                put("perfOverlayPosition", perfOverlayPosition.name)
                put("perfOverlayStyle", perfOverlayStyle.prefValue)
            }
        }

        companion object {
            fun fromPreferences(prefs: PreferenceConfiguration): SceneConfiguration {
                return SceneConfiguration(
                        width = prefs.width,
                        height = prefs.height,
                        isNativeResolution = prefs.isNativeResolution,
                        isCustomResolution = prefs.isCustomResolution,
                        fps = prefs.fps,
                        bitrate = prefs.bitrate,
                        enableAdaptiveBitrate = prefs.enableAdaptiveBitrate,
                        abrMode = prefs.abrMode,
                        videoFormat = prefs.videoFormat,
                        framePacing = prefs.framePacing,
                        stretchVideo = prefs.stretchVideo,
                        enableSops = prefs.enableSops,
                        unlockFps = prefs.unlockFps,
                        reduceRefreshRate = prefs.reduceRefreshRate,
                        fullRange = prefs.fullRange,
                        enable10BitEncoding = prefs.enable10BitEncoding,
                        enableHdr = prefs.enableHdr,
                        enableHdrHighBrightness = prefs.enableHdrHighBrightness,
                        hdrMode = prefs.hdrMode,
                        enablePerfOverlay = prefs.enablePerfOverlay,
                        perfOverlayLocked = prefs.perfOverlayLocked,
                        perfOverlayBgOpacity = prefs.perfOverlayBgOpacity,
                        perfOverlayOrientation = prefs.perfOverlayOrientation,
                        perfOverlayPosition = prefs.perfOverlayPosition,
                        perfOverlayStyle = prefs.perfOverlayStyle)
            }

            fun fromJson(json: JSONObject, fallback: PreferenceConfiguration): SceneConfiguration {
                val width = json.optInt("width", fallback.width)
                val height = json.optInt("height", fallback.height)
                val resolutionMode = resolveSceneResolutionMode(
                    json,
                    width,
                    height,
                    PreferenceConfiguration.RESOLUTIONS.asList()
                )
                return SceneConfiguration(
                        width = width,
                        height = height,
                        isNativeResolution = resolutionMode.isNative,
                        isCustomResolution = resolutionMode.isCustom,
                        fps = json.optInt("fps", fallback.fps),
                        bitrate = json.optInt("bitrate", fallback.bitrate),
                        enableAdaptiveBitrate = json.optBoolean("enableAdaptiveBitrate", fallback.enableAdaptiveBitrate),
                        abrMode = json.optString("abrMode", fallback.abrMode),
                        videoFormat = parseEnum(json.optString("videoFormat", fallback.videoFormat.name), fallback.videoFormat),
                        framePacing = json.optInt("framePacing", fallback.framePacing),
                        stretchVideo = json.optBoolean("stretchVideo", fallback.stretchVideo),
                        enableSops = json.optBoolean("enableSops", fallback.enableSops),
                        unlockFps = json.optBoolean("unlockFps", fallback.unlockFps),
                        reduceRefreshRate = json.optBoolean("reduceRefreshRate", fallback.reduceRefreshRate),
                        fullRange = json.optBoolean("fullRange", fallback.fullRange),
                        enable10BitEncoding = json.optBoolean("enable10BitEncoding", fallback.enable10BitEncoding),
                        enableHdr = json.optBoolean("enableHdr", fallback.enableHdr),
                        enableHdrHighBrightness = json.optBoolean("enableHdrHighBrightness", fallback.enableHdrHighBrightness),
                        hdrMode = json.optInt("hdrMode", fallback.hdrMode),
                        enablePerfOverlay = json.optBoolean("enablePerfOverlay", fallback.enablePerfOverlay),
                        perfOverlayLocked = json.optBoolean("perfOverlayLocked", fallback.perfOverlayLocked),
                        perfOverlayBgOpacity = json.optInt("perfOverlayBgOpacity", fallback.perfOverlayBgOpacity),
                        perfOverlayOrientation = parseEnum(json.optString("perfOverlayOrientation", fallback.perfOverlayOrientation.name), fallback.perfOverlayOrientation),
                        perfOverlayPosition = parseEnum(json.optString("perfOverlayPosition", fallback.perfOverlayPosition.name), fallback.perfOverlayPosition),
                        perfOverlayStyle = if (json.has("perfOverlayStyle")) {
                            PerfHudDensity.fromPreference(json.optString("perfOverlayStyle"))
                        } else {
                            fallback.perfOverlayStyle
                        })
            }

            private inline fun <reified T : Enum<T>> parseEnum(value: String, fallback: T): T {
                return runCatching { enumValueOf<T>(value.uppercase(Locale.US)) }.getOrDefault(fallback)
            }
        }
    }

    private fun initSceneButtons() {
        try {
            val sceneButtonIds = intArrayOf(R.id.scene1Btn, R.id.scene2Btn, R.id.scene3Btn, R.id.scene4Btn, R.id.scene5Btn)

            for (i in sceneButtonIds.indices) {
                val sceneNumber = i + 1
                val btn = findViewById<ImageButton>(sceneButtonIds[i])

                if (btn == null) {
                    LimeLog.warning("Scene button $sceneNumber not found!")
                    continue
                }

                btn.isFocusable = true
                btn.isFocusableInTouchMode = true
                btn.nextFocusUpId = sceneButtonIds[(i - 1).coerceAtLeast(0)]
                btn.nextFocusDownId = sceneButtonIds[(i + 1).coerceAtMost(sceneButtonIds.lastIndex)]
                btn.setOnClickListener { applySceneConfiguration(sceneNumber) }
                btn.setOnLongClickListener {
                    showSaveConfirmationDialog(sceneNumber)
                    true
                }
                btn.setOnKeyListener { _, keyCode, event ->
                    if (keyCode != KeyEvent.KEYCODE_BUTTON_A) {
                        false
                    } else {
                        if (event.action == KeyEvent.ACTION_UP) btn.performClick()
                        true
                    }
                }
            }
            updateSceneButtonStates()
        } catch (e: Exception) {
            LimeLog.warning("Scene init failed: $e")
        }
    }

    private fun updateSceneButtonStates() {
        val sceneButtonIds = intArrayOf(R.id.scene1Btn, R.id.scene2Btn, R.id.scene3Btn, R.id.scene4Btn, R.id.scene5Btn)
        val prefs = getSharedPreferences(SCENE_PREF_NAME, MODE_PRIVATE)

        for (i in sceneButtonIds.indices) {
            val sceneNumber = i + 1
            val btn = findViewById<ImageButton>(sceneButtonIds[i]) ?: continue
            val isConfigured = prefs.contains(SCENE_KEY_PREFIX + sceneNumber)
            val isActive = activeSceneNumber == sceneNumber

            btn.alpha = when {
                isActive -> 1.0f
                isConfigured -> 0.9f
                else -> 0.68f
            }
            btn.imageTintList = ColorStateList.valueOf(when {
                isActive -> Color.WHITE
                isConfigured -> Color.argb(230, 255, 255, 255)
                else -> Color.argb(190, 255, 255, 255)
            })
            btn.contentDescription = getString(
                    if (isConfigured) R.string.scene_configured_content_description else R.string.scene_empty_content_description,
                    sceneNumber)
        }
    }

    @SuppressLint("DefaultLocale")
    private fun applySceneConfiguration(sceneNumber: Int) {
        try {
            val prefs = getSharedPreferences(SCENE_PREF_NAME, MODE_PRIVATE)
            val configJson = prefs.getString(SCENE_KEY_PREFIX + sceneNumber, null)

            if (configJson == null) {
                showUnconfiguredSceneDialog(sceneNumber)
                return
            }

            val configPrefs = PreferenceConfiguration.readPreferences(this)
            SceneConfiguration.fromJson(JSONObject(configJson), configPrefs).applyTo(configPrefs)

            if (!configPrefs.writeScenePreferences(this)) {
                showToast(getString(R.string.config_save_failed))
                return
            }

            pcGridAdapter.updateLayoutWithPreferences(this, configPrefs)
            activeSceneNumber = sceneNumber
            updateSceneButtonStates()
            showToast(getString(R.string.scene_config_applied, sceneNumber, configPrefs.width, configPrefs.height,
                    configPrefs.fps, configPrefs.bitrate / 1000.0, configPrefs.videoFormat.toString(),
                    if (configPrefs.enableHdr) "On" else "Off"))

        } catch (e: Exception) {
            LimeLog.warning("Scene apply failed: $e")
            showToast(getString(R.string.config_apply_failed))
        }
    }

    private fun showUnconfiguredSceneDialog(sceneNumber: Int) {
        AlertDialog.Builder(this, R.style.AppDialogStyle)
                .setTitle(getString(R.string.scene_empty_title, sceneNumber))
                .setMessage(getString(R.string.scene_empty_message, sceneNumber))
                .setPositiveButton(R.string.save_current_config_to_scene) { _, _ -> saveCurrentConfiguration(sceneNumber) }
                .setNegativeButton(R.string.dialog_button_cancel, null)
                .show()
                .also { AppDialogStyler.installDismissKeys(it) }
    }

    private fun showSaveConfirmationDialog(sceneNumber: Int) {
        AlertDialog.Builder(this, R.style.AppDialogStyle)
                .setTitle(getString(R.string.save_to_scene, sceneNumber))
                .setMessage(getString(R.string.overwrite_scene_config, sceneNumber))
                .setPositiveButton(R.string.dialog_button_save) { _, _ -> saveCurrentConfiguration(sceneNumber) }
                .setNegativeButton(R.string.dialog_button_cancel, null)
                .show()
                .also { AppDialogStyler.installDismissKeys(it) }
    }

    private fun saveCurrentConfiguration(sceneNumber: Int) {
        saveConfigurationToScene(
            sceneNumber,
            PreferenceConfiguration.readPreferences(this),
            markActive = true
        )
    }

    private fun saveConfigurationToScene(
        sceneNumber: Int,
        preferences: PreferenceConfiguration,
        markActive: Boolean
    ): Boolean {
        try {
            val config = SceneConfiguration
                    .fromPreferences(preferences)
                    .toJson()

            getSharedPreferences(SCENE_PREF_NAME, MODE_PRIVATE)
                    .edit {
                        putString(SCENE_KEY_PREFIX + sceneNumber, config.toString())
                    }

            if (markActive) {
                activeSceneNumber = sceneNumber
            }
            updateSceneButtonStates()
            showToast(getString(R.string.scene_saved_successfully, sceneNumber))
            return true
        } catch (e: JSONException) {
            showToast(getString(R.string.config_save_failed))
            return false
        }
    }

    // PC Actions

    private class ManualPairing(val hostId: String) {
        var pin: String? = null
        var http: NvHTTP? = null
        var dialog: Dialog? = null
        var cancelled = false
            private set

        fun cancel() {
            cancelled = true
            http?.cancelPairing()
        }
    }

    private var manualPairing: ManualPairing? = null
    private var invitationJob: Job? = null
    private val invitationService = MutableStateFlow<ComputerManagerService.ComputerManagerBinder?>(null)
    private var invitationInput: android.app.Dialog? = null

    private fun doPair(computer: ComputerDetails) {
        val attempt = manualPairing
        if (attempt != null) {
            if (attempt.hostId == computer.uuid) showPairingPin(attempt)
            else showToast(getString(R.string.pair_already_in_progress))
            return
        }
        withHostRoute(computer, forPairing = true, onReady = ::pairOnRoute)
    }

    private fun showPairingPin(attempt: ManualPairing) {
        if (!inForeground || attempt.cancelled || attempt.dialog?.isShowing() == true) return
        val pin = attempt.pin
        if (pin == null) {
            showToast(getString(R.string.pair_already_in_progress))
            return
        }
        attempt.dialog = Dialog.displayCancellableDialog(
            this, getString(R.string.pair_pairing_title),
            getString(R.string.pair_pairing_msg) + " " + pin + "\n\n" + getString(R.string.pair_pairing_help),
            onCancel = attempt::cancel
        )
    }

    private fun pairOnRoute(computer: ComputerDetails) {
        val hostId = computer.uuid ?: return
        if (manualPairing != null || invitationJob != null) return
        if (computer.state == ComputerDetails.State.OFFLINE || computer.activeAddress == null) {
            showToast(getString(R.string.pair_pc_offline))
            return
        }
        if (managerBinder == null) {
            showToast(getString(R.string.error_manager_not_running))
            return
        }
        val attempt = ManualPairing(hostId)
        manualPairing = attempt

        showToast(getString(R.string.pairing))
        uiScope.launch {
            var message: String?
            var success = false

            try {
                stopComputerUpdatesAndWait()

                val result = withContext(Dispatchers.IO) {
                    val binder = managerBinder ?: return@withContext Triple<String?, Boolean, Pair<String, String>?>(
                        getString(R.string.error_manager_not_running), false, null)
                    val httpConn = NvHTTP(
                            ServerHelper.getCurrentAddressFromComputer(computer),
                            computer.httpsPort,
                            binder.getUniqueId(),
                            clientName,
                            computer.serverCert,
                            PlatformBinding.getCryptoProvider(this@PcView)
                    )

                    if (httpConn.getPairState() == PairState.PAIRED) {
                        return@withContext Triple<String?, Boolean, Pair<String, String>?>(null, true, null)
                    }

                    val pinStr = PairingManager.generatePinString()
                    withContext(Dispatchers.Main) {
                        attempt.http = httpConn
                        attempt.pin = pinStr
                        showPairingPin(attempt)
                    }

                    val pairResult = binder.pairComputer(computer, httpConn, pinStr)

                    when (pairResult.state) {
                        PairState.PIN_WRONG ->
                            Triple<String?, Boolean, Pair<String, String>?>(getString(R.string.pair_incorrect_pin), false, null)
                        PairState.FAILED ->
                            Triple<String?, Boolean, Pair<String, String>?>(
                                if (computer.runningGameId != 0) getString(R.string.pair_pc_ingame) else getString(R.string.pair_fail),
                                false, null
                            )
                        PairState.ALREADY_IN_PROGRESS ->
                            Triple<String?, Boolean, Pair<String, String>?>(getString(R.string.pair_already_in_progress), false, null)
                        PairState.PAIRED -> {
                            Triple<String?, Boolean, Pair<String, String>?>(null, true, computer.uuid!! to pairResult.pairName)
                        }
                        else -> Triple<String?, Boolean, Pair<String, String>?>(null, false, null)
                    }
                }

                message = result.first
                success = result.second
                result.third?.let { (uuid, pairName) ->
                    getSharedPreferences("pair_name_map", MODE_PRIVATE)
                            .edit {
                                putString(uuid, pairName)
                            }
                    managerBinder?.invalidateStateForComputer(uuid)
                }
            } catch (e: UnknownHostException) {
                message = getString(R.string.error_unknown_host)
            } catch (e: FileNotFoundException) {
                message = getString(R.string.error_404)
            } catch (e: InterruptedException) {
                message = getString(R.string.pair_fail)
            } catch (e: XmlPullParserException) {
                message = e.message
            } catch (e: IOException) {
                message = e.message
            } finally {
                attempt.dialog?.dismiss()
                manualPairing = null
            }

            if (!inForeground || isFinishing || isDestroyed) return@launch
            if (message != null && !attempt.cancelled) {
                showToast(message)
            }
            if (success && !attempt.cancelled) {
                openVerifiedAppList(computer, newlyPaired = true, showHiddenGames = false)
            } else {
                startComputerUpdates()
            }
        }
    }

    private fun showAddComputerActionSheet() {
        val supportsInvite = LanDirectRuntime.isFeatureEnabled()
        AppActionSheet.show(
            context = this,
            title = getString(R.string.title_add_pc_choose),
            actions = listOf(
                AppActionSheet.Action(
                    id = ADD_PC_MANUALLY_ID,
                    title = getString(R.string.addpc_manual),
                    description = getString(R.string.addpc_manual_description),
                    iconRes = R.drawable.ic_add_host_address,
                    opensSubmenu = true
                ),
                AppActionSheet.Action(
                    id = ADD_PC_QR_SCAN_ID,
                    title = getString(R.string.addpc_qr_scan),
                    description = getString(R.string.qr_scan_prompt),
                    iconRes = R.drawable.ic_add_host_scan,
                    opensSubmenu = true
                ),
                AppActionSheet.Action(
                    id = ADD_PC_INVITE_ID,
                    title = getString(R.string.remote_invite_paste),
                    description = getString(if (supportsInvite) R.string.remote_invite_source else R.string.remote_invite_unsupported),
                    enabled = supportsInvite,
                    iconRes = R.drawable.ic_add_host_address,
                    opensSubmenu = true
                )
            ),
            onAction = { action ->
                when (action.id) {
                    ADD_PC_MANUALLY_ID ->
                    startActivityForResult(
                        Intent(this, AddComputerManually::class.java),
                        ADD_COMPUTER_REQUEST_CODE
                    )
                    ADD_PC_QR_SCAN_ID -> startQrScan()
                    ADD_PC_INVITE_ID -> showInvitationInput()
                }
            }
        )
    }

    private fun showInvitationInput() {
        if (!LanDirectRuntime.isFeatureEnabled()) {
            showToast(getString(R.string.remote_invite_unsupported))
            return
        }
        if (invitationInput != null || directConnectPending) return
        val dialog = android.app.Dialog(this, R.style.AppTheme)
        dialog.window?.apply {
            addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        }
        dialog.setContentView(R.layout.activity_add_computer_manually)
        val page = requireNotNull(dialog.findViewById<View>(R.id.addPcPage))
        bindAddComputerPage(requireNotNull(dialog.window), page)
        page.findViewById<TextView>(R.id.manuallyAddPcText).setText(R.string.remote_invite_paste)
        page.findViewById<TextView>(R.id.addPcSubtitle).setText(R.string.invite_page_subtitle)
        page.findViewById<TextView>(R.id.addPcInputLabel).setText(R.string.remote_invite_link)
        page.findViewById<View>(R.id.addPcAddressAnnotations).visibility = View.GONE
        page.findViewById<View>(R.id.addPcPortSeparator).visibility = View.GONE
        page.findViewById<View>(R.id.portTextView).visibility = View.GONE
        page.findViewById<TextView>(R.id.addPcInputNote).setText(R.string.remote_invite_source)
        val back = page.findViewById<View>(R.id.backButton)
        val paste = page.findViewById<View>(R.id.pasteInviteButton).apply { visibility = View.VISIBLE }
        val next = page.findViewById<View>(R.id.addPcButton).apply {
            nextFocusUpId = R.id.hostTextView
            nextFocusLeftId = paste.id
        }
        val input = page.findViewById<EditText>(R.id.hostTextView).apply {
            hint = "moonlight://…"
            nextFocusForwardId = paste.id
            nextFocusRightId = paste.id
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
            isFocusableInTouchMode = true
            showSoftInputOnFocus = false
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(InputFilter.LengthFilter(LanEnrollmentProtocol.MAX_INVITE_LENGTH + 1))
        }
        back.setOnClickListener { dialog.cancel() }
        invitationInput = dialog
        dialog.setOnDismissListener {
            input.text.clear()
            if (invitationInput === dialog) invitationInput = null
        }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val ime = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        var editing = false
        fun leaveEditor() {
            editing = false
            input.showSoftInputOnFocus = false
            ime.hideSoftInputFromWindow(input.windowToken, 0)
            input.requestFocus()
        }
        fun submit() {
            val link = input.text.toString().trim()
            if (!link.startsWith(LanEnrollmentProtocol.INVITE_PREFIX) || link.length > LanEnrollmentProtocol.MAX_INVITE_LENGTH) {
                input.error = getString(R.string.remote_invite_invalid)
                input.requestFocus()
                return
            }
            dialog.dismiss()
            openInvitation(link)
        }
        next.setOnClickListener { submit() }
        paste.setOnClickListener {
            val clip = (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
            val link = if (clip?.itemCount == 1) clip.getItemAt(0).text?.toString()?.trim() else null
            when {
                link.isNullOrEmpty() -> input.error = getString(R.string.remote_invite_empty)
                !link.startsWith(LanEnrollmentProtocol.INVITE_PREFIX) || link.length > LanEnrollmentProtocol.MAX_INVITE_LENGTH ->
                    input.error = getString(R.string.remote_invite_invalid)
                else -> {
                    input.setText(link)
                    leaveEditor()
                    next.requestFocus()
                }
            }
        }
        input.setOnClickListener {
            editing = true
            input.showSoftInputOnFocus = true
            ime.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
        input.setOnFocusChangeListener { _, focused ->
            if (!focused) {
                editing = false
                input.showSoftInputOnFocus = false
                ime.hideSoftInputFromWindow(input.windowToken, 0)
            }
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { submit(); true } else false
        }
        dialog.setOnKeyListener { _, key, event ->
            if (UiDismissKeyHandler.handle(event.action, key, {
                    if (editing) leaveEditor() else dialog.cancel()
                })) return@setOnKeyListener true
            val focus = dialog.currentFocus
            if (focus === input && com.limelight.ui.isMenuConfirmKey(key)) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    if (editing) submit() else input.performClick()
                }
                return@setOnKeyListener true
            }
            if (editing && focus === input) return@setOnKeyListener false
            if (focus !== input) return@setOnKeyListener false
            val destination = when (key) {
                KeyEvent.KEYCODE_DPAD_DOWN -> next
                KeyEvent.KEYCODE_DPAD_UP -> back
                KeyEvent.KEYCODE_DPAD_RIGHT -> paste
                KeyEvent.KEYCODE_DPAD_LEFT -> back
                else -> return@setOnKeyListener false
            }
            if (event.action == KeyEvent.ACTION_DOWN) destination.requestFocus()
            true
        }
        input.requestFocus()
    }

    private fun startQrScan() {
        val integrator = IntentIntegrator(this)
        integrator.setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
        integrator.setPrompt(getString(R.string.qr_scan_prompt))
        integrator.setBeepEnabled(false)
        integrator.setOrientationLocked(false)
        integrator.initiateScan()
    }

    private fun invitationPrompt(title: Int, message: String, owner: Job): AlertDialog {
        val dialog = AlertDialog.Builder(this, R.style.AppDialogStyle)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel) { _, _ -> owner.cancel() }
            .setOnCancelListener { owner.cancel() }
            .show()
        dialog.setCanceledOnTouchOutside(false)
        AppDialogStyler.apply(dialog, this)
        AppDialogStyler.installDismissKeys(dialog, dismissOnBack = true)
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        AppDialogStyler.focusWaitingMessage(dialog, dialog.findViewById(android.R.id.message))
        return dialog
    }

    private suspend fun confirmRemoteAction(title: Int, message: String, action: Int, focusCancel: Boolean = false) {
        val decision = CompletableDeferred<Boolean>()
        val dialog = AlertDialog.Builder(this, R.style.AppDialogStyle)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(action) { _, _ -> decision.complete(true) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> decision.complete(false) }
            .setOnCancelListener { decision.complete(false) }
            .show()
        AppDialogStyler.apply(dialog, this)
        AppDialogStyler.installDismissKeys(dialog, dismissOnBack = true)
        dialog.getButton(if (focusCancel) AlertDialog.BUTTON_NEGATIVE else AlertDialog.BUTTON_POSITIVE).requestFocus()
        try {
            if (!decision.await()) throw CancellationException()
        } finally {
            dialog.dismiss()
        }
    }

    private suspend fun registerInvitation(route: LanDirectRuntime.InviteRoute,
                                           cert: java.security.cert.X509Certificate, newlyPaired: Boolean) {
        val crypto = PlatformBinding.getCryptoProvider(this)
        var approval: AlertDialog? = null
        var progress: SpinnerDialog? = null
        var code: String? = null
        val owner = requireNotNull(kotlin.coroutines.coroutineContext[Job])
        try {
            while (true) {
                if (approval == null && inForeground) {
                    progress = SpinnerDialog.displayDialog(this, getString(R.string.lan_direct_connect_title),
                        getString(R.string.remote_invite_registering), showCancelButton = true) { owner.cancel() }
                }
                try {
                    check(runInterruptible(Dispatchers.IO) {
                        LanEnrollmentClient.registerInvited(applicationContext, route, cert, crypto, newlyPaired)
                    })
                    return
                } catch (request: LanEnrollmentClient.ApprovalRequired) {
                    progress?.dismiss()
                    progress = null
                    if (code != request.code) {
                        approval?.dismiss()
                        code = request.code
                        invitationService.first { it != null }
                        approval = invitationPrompt(R.string.lan_enrollment_approval_title,
                            getString(R.string.remote_invite_approve, request.code), owner)
                    }
                    delay(5000)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    approval?.dismiss()
                    approval = null
                    code = null
                    progress?.dismiss()
                    progress = null
                    // Retry the authenticated registration only, never the GameStream PIN.
                    runInterruptible(Dispatchers.IO) { route.requireCurrent() }
                    invitationService.first { it != null }
                    confirmRemoteAction(R.string.lan_direct_connect_failed,
                        getString(R.string.remote_invite_retry), R.string.lan_direct_retry_action)
                }
            }
        } finally {
            progress?.dismiss()
            approval?.dismiss()
        }
    }

    private fun openInvitation(link: String) {
        if (!LanDirectRuntime.isFeatureEnabled()) {
            showToast(getString(R.string.remote_invite_unsupported))
            return
        }
        if (manualPairing != null || directConnectPending || HostRouteLauncher.isRunning(this)) {
            showToast(getString(R.string.lan_direct_busy))
            return
        }
        val job = uiScope.launch(start = CoroutineStart.LAZY) {
            val owner = requireNotNull(coroutineContext[Job])
            val progress = HostConnectionProgress(owner)
            var owned: LanDirectRuntime.InviteRoute? = null
            var ready: ComputerDetails? = null
            var failure = R.string.remote_invite_invalid
            var error: Int? = null
            try {
                val invitation = withContext(Dispatchers.Default) {
                    LanEnrollmentProtocol.invitation(link, System.currentTimeMillis() / 1000)
                }
                failure = R.string.remote_invite_failed
                withTimeout(invitation.expiresAt * 1000 - System.currentTimeMillis()) {
                    val binder = withTimeoutOrNull(10_000L) { invitationService.first { it != null } }
                    if (binder == null) {
                        error = R.string.error_manager_not_running
                        return@withTimeout
                    }
                    directPreflight.stop()
                    stopComputerUpdatesAndWait()
                    invitationService.first { it === binder }
                    progress.show(R.string.lan_direct_connect_message)
                    val existing = binder.getComputerSnapshot(invitation.uuid)?.serverCert
                    val crypto = PlatformBinding.getCryptoProvider(this@PcView)
                    val (route, http, host) = runInterruptible(Dispatchers.IO) {
                        val path = LanDirectRuntime.startInvitation(applicationContext, invitation)
                        owned = path
                        LanDirectRuntime.awaitInvitation(path)
                        val connection = NvHTTP(path.address, path.httpsPort, binder.getUniqueId(), clientName, existing, crypto,
                            invitationOnly = true)
                        val details = connection.getComputerDetails(true)
                        check(details.uuid == path.uuid && details.httpsPort == path.httpsPort)
                        path.requireCurrent()
                        Triple(path, connection, details)
                    }
                    progress.dismiss(owner)
                    invitationService.first { it === binder }
                    val needsPin = PairStateTrust.invitationNeedsPin(host, existing != null)
                    confirmRemoteAction(R.string.remote_invite_select,
                        getString(if (needsPin) R.string.remote_invite_pair_host else R.string.remote_invite_connect_host,
                            host.name?.takeIf { it.isNotBlank() } ?: route.uuid),
                        R.string.addpc_action_connect)
                    val certificate = if (needsPin) {
                        val pin = PairingManager.generatePinString()
                        val prompt = invitationPrompt(R.string.pair_pairing_title,
                            getString(R.string.remote_invite_pin, pin), owner)
                        // The PIN request intentionally has no read timeout. Closing the
                        // activity or losing the invitation must also cancel its OkHttp call.
                        val monitor = launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                while (isActive) {
                                    delay(2000)
                                    runInterruptible(Dispatchers.IO) { route.requireCurrent() }
                                }
                            } finally {
                                http.cancelPairing()
                            }
                        }
                        val result = try {
                            runInterruptible(Dispatchers.IO) { binder.pairInvited(route, http, pin) }
                        } finally {
                            monitor.cancel()
                            prompt.dismiss()
                        }
                        if (result.state == PairState.PIN_WRONG) failure = R.string.pair_incorrect_pin
                        if (result.certificateChanged) failure = R.string.remote_invite_identity_changed
                        check(result.state == PairState.PAIRED)
                        getSharedPreferences("pair_name_map", MODE_PRIVATE).edit { putString(route.uuid, result.pairName) }
                        requireNotNull(http.pairingManager.pairedCert)
                    } else requireNotNull(existing)
                    failure = R.string.remote_invite_enrollment_failed
                    registerInvitation(route, certificate, needsPin)
                    ready = requireNotNull(binder.getComputerSnapshot(route.uuid)?.takeIf { it.serverCert == certificate })
                }
            } catch (_: LanEnrollmentProtocol.ExpiredInvitation) {
                error = R.string.remote_invite_expired
            } catch (_: LanEnrollmentProtocol.InvitationClockSkew) {
                error = R.string.remote_invite_clock
            } catch (_: TimeoutCancellationException) {
                error = R.string.remote_invite_expired
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                error = if (e is LanEnrollmentClient.HostKeyChanged ||
                    generateSequence<Throwable>(e) { it.cause }.any { it is NvHTTP.HostCertificateChanged }
                ) R.string.remote_invite_identity_changed else failure
            } catch (_: LinkageError) {
                error = R.string.remote_invite_unsupported
            } finally {
                progress.dismiss(owner)
                try {
                    owned?.let { withContext(NonCancellable + Dispatchers.IO) { LanDirectRuntime.finishInvitation(it) } }
                    if (isActive && !inForeground && !isFinishing) invitationService.first { it != null }
                } finally {
                    // Returning from IO can resume a cancelled job. Always release the UI gate.
                    invitationJob = null
                    if (inForeground) startComputerUpdates()
                }
            }
            if (!isActive || !inForeground || isFinishing || isDestroyed) return@launch
            error?.let {
                if (it == R.string.remote_invite_identity_changed) {
                    Dialog.displayDialog(this@PcView, getString(R.string.lan_direct_connect_failed), getString(it), false)
                } else Toast.makeText(this@PcView, it, Toast.LENGTH_LONG).show()
                return@launch
            }
            ready?.let { paired ->
                val current = managerBinder?.getComputerSnapshot(requireNotNull(paired.uuid))
                    ?.takeIf { it.serverCert == paired.serverCert } ?: return@launch
                updateComputer(current)
                current.uuid?.let(remoteFailures::reset)
                openRemoteHost(current, DirectHostAction.APP_LIST, directOnly = true, justEnrolled = true)
            }
        }
        invitationJob = job
        job.start()
    }

    private fun handleQrPairResult(url: String) {
        if (url.startsWith(LanEnrollmentProtocol.INVITE_PREFIX)) {
            openInvitation(url)
            return
        }
        val uri = url.toUri()
        if ("moonlight" != uri.scheme || "pair" != uri.host) {
            showToast(getString(R.string.qr_invalid_code))
            return
        }

        val host = uri.getQueryParameter("host")
        val portStr = uri.getQueryParameter("port")
        val pin = uri.getQueryParameter("pin")

        if (host == null || pin == null) {
            showToast(getString(R.string.qr_invalid_code))
            return
        }

        var port = NvHTTP.DEFAULT_HTTP_PORT
        if (portStr != null) {
            try { port = portStr.toInt() } catch (ignored: NumberFormatException) {}
        }

        showToast(getString(R.string.qr_pairing))
        val finalPort = port
        uiScope.launch {
            var message: String?
            var pairedComputer: ComputerDetails? = null

            try {
                stopComputerUpdatesAndWait()

                val result = withContext(Dispatchers.IO) {
                    val binder = managerBinder ?: return@withContext QrPairResult(getString(R.string.error_manager_not_running), null, null)
                    val computer = ComputerDetails().apply {
                        manualAddress = ComputerDetails.AddressTuple(host, finalPort)
                    }
                    if (!binder.addComputerBlocking(computer)) {
                        return@withContext QrPairResult(getString(R.string.addpc_fail), null, null)
                    }

                    // Pair at the verified address from the QR code, including its negotiated HTTPS port.
                    val httpConn = NvHTTP(
                        ServerHelper.getCurrentAddressFromComputer(computer),
                        computer.httpsPort,
                        binder.getUniqueId(),
                        clientName,
                        computer.serverCert,
                        PlatformBinding.getCryptoProvider(this@PcView)
                    )

                    if (httpConn.getPairState() == PairState.PAIRED) {
                        return@withContext QrPairResult(null, computer, null)
                    }

                    val pairResult = binder.pairComputer(computer, httpConn, pin)
                    when (pairResult.state) {
                        PairState.PIN_WRONG ->
                            QrPairResult(getString(R.string.pair_incorrect_pin), null, null)
                        PairState.FAILED ->
                            QrPairResult(getString(R.string.pair_fail), null, null)
                        PairState.ALREADY_IN_PROGRESS ->
                            QrPairResult(getString(R.string.pair_already_in_progress), null, null)
                        PairState.PAIRED -> {
                            QrPairResult(null, computer, computer.uuid!! to pairResult.pairName)
                        }
                        else -> QrPairResult(null, null, null)
                    }
                }

                message = result.message
                pairedComputer = result.computer
                result.saveName?.let { (uuid, pairName) ->
                    getSharedPreferences("pair_name_map", MODE_PRIVATE)
                        .edit {
                            putString(uuid, pairName)
                        }
                    managerBinder?.invalidateStateForComputer(uuid)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message
            }

            if (message != null) {
                showToast(message)
            }
            // Pairing is finished. Route selection can still be cancelled on this screen.
            startComputerUpdates()
            if (pairedComputer != null) {
                showToast(getString(R.string.qr_pair_success))
                doAppList(pairedComputer, newlyPaired = true, showHiddenGames = false)
            }
        }
    }

    private data class QrPairResult(
        val message: String?,
        val computer: ComputerDetails?,
        val saveName: Pair<String, String>?
    )

    private fun doWakeOnLan(computer: ComputerDetails) {
        if (computer.state == ComputerDetails.State.ONLINE) {
            showToast(getString(R.string.wol_pc_online))
            return
        }
        if (computer.macAddress == null) {
            showToast(getString(R.string.wol_no_mac))
            return
        }

        uiScope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    WakeOnLanSender.sendWolPacket(computer)
                    getString(R.string.wol_waking_msg)
                } catch (e: IOException) {
                    getString(R.string.wol_fail)
                }
            }
            showToast(message)
        }
    }

    private fun doUnpair(computer: ComputerDetails) {
        if (computer.state == ComputerDetails.State.OFFLINE || computer.activeAddress == null) {
            showToast(getString(R.string.error_pc_offline))
            return
        }
        if (managerBinder == null) {
            showToast(getString(R.string.error_manager_not_running))
            return
        }

        showToast(getString(R.string.unpairing))
        val binder = managerBinder!!
        uiScope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    val httpConn = NvHTTP(
                            ServerHelper.getCurrentAddressFromComputer(computer),
                            computer.httpsPort,
                            binder.getUniqueId(),
                            clientName,
                            computer.serverCert,
                            PlatformBinding.getCryptoProvider(this@PcView)
                    )

                    if (httpConn.getPairState() == PairState.PAIRED) {
                        httpConn.unpair()
                        if (httpConn.getPairState() == PairState.NOT_PAIRED) {
                            binder.markComputerNotPaired(computer, "Local unpair")
                            getString(R.string.unpair_success)
                        } else {
                            getString(R.string.unpair_fail)
                        }
                    } else {
                        getString(R.string.unpair_error)
                    }
                } catch (e: UnknownHostException) {
                    getString(R.string.error_unknown_host)
                } catch (e: FileNotFoundException) {
                    getString(R.string.error_404)
                } catch (e: XmlPullParserException) {
                    e.message ?: getString(R.string.unpair_fail)
                } catch (e: IOException) {
                    e.message ?: getString(R.string.unpair_fail)
                } catch (e: InterruptedException) {
                    getString(R.string.error_interrupted)
                }
            }
            showToast(message)
        }
    }

    private fun withHostRoute(computer: ComputerDetails, forPairing: Boolean = false, refresh: Boolean = false,
                              directFallback: HostRouteLauncher.DirectFallback? = null,
                              onReady: (ComputerDetails) -> Unit) {
        val binder = managerBinder
        if (binder == null) {
            showToast(getString(R.string.error_manager_not_running))
            return
        }
        HostRouteLauncher.run(this, uiScope, binder, computer, forPairing = forPairing, refresh = refresh,
            directFallback = directFallback, onReady = onReady)
    }

    private fun doAppList(computer: ComputerDetails, newlyPaired: Boolean, showHiddenGames: Boolean) {
        withHostRoute(computer) { openVerifiedAppList(it, newlyPaired, showHiddenGames) }
    }

    private fun openVerifiedAppList(target: ComputerDetails, newlyPaired: Boolean, showHiddenGames: Boolean) {
        val binder = managerBinder ?: return
        if (PairStatePreflight.hasTrustedPairState(target)) {
            openAppList(target, newlyPaired, showHiddenGames)
            return
        }

        val spinner = SpinnerDialog.displayDialog(this,
                resources.getString(R.string.applist_refresh_title),
                resources.getString(R.string.applist_refresh_msg),
                false)

        uiScope.launch {
            val isNotPaired = PairStatePreflight.isConfirmedNotPaired(target, binder, "Opening app list")

            spinner.dismiss()
            if (!inForeground || isFinishing || isDestroyed) {
                return@launch
            }

            if (isNotPaired) {
                showToast(getString(R.string.scut_not_paired))
                startComputerUpdates()
            } else {
                openAppList(target, newlyPaired, showHiddenGames)
            }
        }
    }

    private fun openAppList(
        computer: ComputerDetails,
        newlyPaired: Boolean,
        showHiddenGames: Boolean,
        verifiedLan: LanEnrolledHostRoute.Result.VerifiedLan? = null,
        strictDirect: Boolean = false,
        retriedRoute: Boolean = false
    ) {
        val i = Intent(this, AppView::class.java)
        i.putExtra(AppView.NAME_EXTRA, computer.name)
        i.putExtra(AppView.UUID_EXTRA, computer.uuid)
        i.putExtra(AppView.NEW_PAIR_EXTRA, newlyPaired)
        i.putExtra(AppView.SHOW_HIDDEN_APPS_EXTRA, showHiddenGames)
        val direct = LanDirectRuntime.activeAddress(computer)
        val requiresDirect = strictDirect || (direct != null && computer.activeAddress == direct)
        if (requiresDirect) {
            i.putExtra(AppView.STRICT_DIRECT_EXTRA, true)
            LanDirectRuntime.reserveLaunch(i, computer)
        }
        verifiedLan?.let {
            i.putExtra(AppView.VERIFIED_LAN_NETWORK_EXTRA, it.networkHandle)
            i.putExtra(AppView.VERIFIED_LAN_CERT_EXTRA, computer.serverCert?.encoded)
        }

        if (computer.activeAddress != null) {
            i.putExtra(AppView.SELECTED_ADDRESS_EXTRA, computer.activeAddress?.address)
            i.putExtra(AppView.SELECTED_PORT_EXTRA, computer.activeAddress!!.port)
            i.putExtra(AppView.SELECTED_HTTPS_PORT_EXTRA, computer.httpsPort)
        }

        val automatic = !newlyPaired && computer.preferredRoute == null && computer.serverCert != null &&
            computer.activeAddress != null && computer.pairState != PairState.NOT_PAIRED
        if (automatic) {
            i.putExtra(AppView.RETRY_INITIAL_ROUTE_EXTRA, !retriedRoute)
            i.putExtra(AppView.INITIAL_ROUTE_CERT_EXTRA, computer.serverCert?.encoded)
        }
        val recoverOnFailure = automatic && !retriedRoute
        if (requiresDirect) startDirectChild(i, computer, recoverOnFailure)
        else if (recoverOnFailure) startActivityForResult(i, INITIAL_APP_LIST_REQUEST_CODE)
        else startActivity(i)
    }

    private fun startDirectChild(intent: Intent, computer: ComputerDetails, recoverAppList: Boolean = false) {
        directPreflight.retainOpened(computer)
        openingDirectChild = true
        if (recoverAppList) startActivityForResult(intent, INITIAL_APP_LIST_REQUEST_CODE)
        else startActivity(intent)
    }

    private fun recoverInitialAppListRoute(binder: ComputerManagerService.ComputerManagerBinder, data: Intent) {
        val uuid = data.getStringExtra(AppView.UUID_EXTRA) ?: return
        val address = data.getStringExtra(AppView.SELECTED_ADDRESS_EXTRA) ?: return
        val failed = RouteEndpoint.fromLegacy(ComputerDetails.AddressTuple(address,
            data.getIntExtra(AppView.SELECTED_PORT_EXTRA, 0))) ?: return
        val certificate = data.getByteArrayExtra(AppView.INITIAL_ROUTE_CERT_EXTRA) ?: return
        val showHiddenApps = data.getBooleanExtra(AppView.SHOW_HIDDEN_APPS_EXTRA, false)
        val failedDirect = data.getBooleanExtra(AppView.STRICT_DIRECT_EXTRA, false)
        fun currentHost() = binder.getComputerSnapshot(uuid)?.takeIf {
            it.preferredRoute == null && it.pairState != PairState.NOT_PAIRED &&
                it.serverCert?.encoded?.contentEquals(certificate) == true
        }

        if (directConnectPending || HostRouteLauncher.isRunning(this)) return
        val host = currentHost() ?: return showToast(getString(R.string.lost_connection))
        fun latestHost() = currentHost()?.takeIf { it.routeNetworkGeneration == host.routeNetworkGeneration }
        fun canContinue() = inForeground && !isFinishing && !isDestroyed && managerBinder === binder

        val job = uiScope.launch(start = CoroutineStart.LAZY) {
            val owner = requireNotNull(coroutineContext[Job])
            val progress = HostConnectionProgress(owner)
            try {
                val canTryDirect = try {
                    progress.show(R.string.route_launch_checking)
                    val results = binder.probeRoutes(uuid, excluding = failed, includeTemporaryDirect = false)
                    if (!canContinue()) return@launch
                    val current = latestHost()
                    if (current == null) {
                        showToast(getString(R.string.lost_connection))
                        return@launch
                    }
                    val reachable = results.currentReachableRoutes(current).mapNotNull { it.computer }
                    val lan = reachable.firstNotNullOfOrNull { candidate ->
                        LanEnrolledHostRoute.fromPolledLan(applicationContext, candidate)?.let { candidate to it }
                    }
                    val candidate = lan?.first ?: reachable.firstOrNull()
                    if (candidate != null) {
                        openAppList(candidate, newlyPaired = false, showHiddenGames = showHiddenApps,
                            verifiedLan = lan?.second, retriedRoute = true)
                        return@launch
                    }
                    !failedDirect && LanDirectRuntime.isFeatureEnabled() && withContext(Dispatchers.IO) {
                        LanEnrolledHostRoute.hasEnrollment(applicationContext, current)
                    }
                } finally {
                    appListRecoveryJob = null
                }
                if (!canContinue()) return@launch
                val current = latestHost()
                if (current == null) {
                    showToast(getString(R.string.lost_connection))
                    return@launch
                }
                val action = if (showHiddenApps) DirectHostAction.FULL_APP_LIST else DirectHostAction.APP_LIST
                val retry = { message: Int ->
                    showDirectRetry(R.string.lan_direct_retry_open_list, message) { openHost(current, action) }
                }
                if (canTryDirect) {
                    openRemoteHost(current, action, onFailure = retry,
                        retriedAppListRoute = true, progress = progress)
                } else retry(R.string.lan_direct_retry_message)
            } finally {
                progress.dismiss(owner)
            }
        }
        appListRecoveryJob = job
        job.start()
    }

    private suspend fun resolveQuickStartApp(computer: ComputerDetails, secondaryScreen: Boolean): NvApp? =
        withContext(Dispatchers.IO) {
            val runningGameId = computer.runningGameId
            when {
                runningGameId == 0 -> getDefaultQuickStartApp(computer)
                secondaryScreen -> resolveRunningApp(runningGameId, computer.uuid!!)
                else -> getNvAppById(runningGameId, computer.uuid!!)
            }
        }

    private fun quickStartOnRoute(computer: ComputerDetails, secondaryScreen: Boolean = false,
                                  verifiedLan: LanEnrolledHostRoute.Result.VerifiedLan? = null) {
        val binder = managerBinder ?: return
        uiScope.launch {
            val app = resolveQuickStartApp(computer, secondaryScreen)
            if (!inForeground || verifiedLan?.isCurrent() == false) return@launch
            if (app == null) {
                showToast(getString(R.string.quick_start_load_app_list_first))
                if (verifiedLan == null) openVerifiedAppList(computer, newlyPaired = false, showHiddenGames = false)
                else openAppList(computer, newlyPaired = false, showHiddenGames = false, verifiedLan = verifiedLan)
                return@launch
            }
            if (PairStatePreflight.isConfirmedNotPaired(computer, binder, "Quick start")) {
                showToast(getString(R.string.scut_not_paired))
                return@launch
            }
            if (!inForeground || verifiedLan?.isCurrent() == false) return@launch
            if (secondaryScreen) {
                val intent = ServerHelper.createStartIntent(this@PcView, app, computer, binder, useVdd = true,
                    resumeIfRunning = verifiedLan != null)
                intent.putExtra(Game.EXTRA_SCREEN_COMBINATION_MODE, 4)
                startActivity(intent)
            } else {
                startQuickStreamWithNetworkCheck(app, computer, verifiedLan)
            }
        }
    }

    private fun startQuickStreamWithNetworkCheck(app: NvApp, computer: ComputerDetails,
                                                 verifiedLan: LanEnrolledHostRoute.Result.VerifiedLan?) {
        val binder = managerBinder ?: return
        fun start() {
            if (verifiedLan?.isCurrent() == false) {
                showToast(getString(R.string.error_pc_offline))
                return
            }
            ServerHelper.doStart(this, app, computer, binder, resumeIfRunning = verifiedLan != null)
        }
        if (!computer.supportsNetworkQualityProbe()) {
            start()
            return
        }
        val endpointIdentity = computer.activeAddress?.let { "${it.address}:${it.port}" }
        val result = StreamNetworkQualityStore.load(this, computer.uuid, endpointIdentity)
        val prefs = PreferenceConfiguration.readPreferences(this)
        val activeBitrateProfile = BitrateProfileResolver.resolve(
            prefs.enableMeteredBitrate,
            NetHelper.isStreamNetworkMetered(this)
        )
        val activeBitrate = when (activeBitrateProfile) {
            BitrateProfile.METERED -> prefs.meteredBitrate
            BitrateProfile.NORMAL -> prefs.bitrate
        }
        val recommendation = result?.recommendationFor(networkDeviceDisplay())
        if (computer.runningGameId != 0 || result == null || recommendation == null ||
            !result.shouldWarnForBitrate(activeBitrate, recommendation)
        ) {
            start()
            return
        }

        NetworkQualitySheet.showStartWarning(
            context = this,
            computerName = computer.name.orEmpty(),
            currentBitrateKbps = activeBitrate,
            recommendation = recommendation,
            onContinue = ::start,
            onUseRecommendation = {
                if (applyNetworkRecommendation(recommendation)) {
                    start()
                }
            }
        )
    }

    // App Cache Methods

    private fun getAppListFromCache(uuid: String): List<NvApp>? {
        try {
            val cacheKey = HostCacheKey.fromUuid(uuid) ?: return null
            val rawAppList = CacheHelper.readInputStreamToString(
                    CacheHelper.openCacheFileForInput(cacheDir, "applist", cacheKey))
            return if (rawAppList.isEmpty()) null else NvHTTP.getAppListByReader(StringReader(rawAppList))
        } catch (e: IOException) {
            LimeLog.warning("Failed to read app list from cache: " + e.message)
            return null
        } catch (e: XmlPullParserException) {
            LimeLog.warning("Failed to read app list from cache: " + e.message)
            return null
        }
    }

    private fun getDefaultQuickStartApp(computer: ComputerDetails): NvApp? {
        if (computer.supportsDesktopSpecialApp) {
            return NvApp(NvApp.DESKTOP_APP_NAME, NvApp.DESKTOP_APP_ID, false)
        }

        val appList = getAppListFromCache(computer.uuid!!)
        return if (!appList.isNullOrEmpty()) appList[0] else null
    }

    private fun getNvAppById(appId: Int, uuid: String): NvApp? {
        val appList = getAppListFromCache(uuid)
        if (appList != null) {
            for (app in appList) {
                if (app.appId == appId) {
                    AppCacheManager(this).saveAppInfo(uuid, app)
                    return app
                }
            }
        }
        return AppCacheManager(this).getAppInfo(uuid, appId)
    }

    private fun resolveRunningApp(appId: Int, uuid: String): NvApp =
        getNvAppById(appId, uuid) ?: NvApp("app", appId, false)

    private fun restoreLastSession() {
        if (managerBinder == null) {
            showToast(getString(R.string.error_manager_not_running))
            return
        }

        var target: ComputerDetails? = null
        for (i in 0 until pcGridAdapter.rawCount) {
            val host = pcGridAdapter.getRawItem(i).details
            if (host.pairState != PairState.PAIRED || host.runningGameId == 0) continue
            if (host.state == ComputerDetails.State.ONLINE) {
                target = host
                break
            }
            if (target == null && host.preferredRoute != null) target = host
        }

        if (target == null) {
            showToast(getString(R.string.no_online_computer_with_running_game))
            return
        }

        showToast(getString(R.string.restoring_session, target.name))
        withHostRoute(target) { handleResume(it, verifiedLan = null) }
    }

    private fun showConnectionRoutes(computer: ComputerDetails) {
        val binder = managerBinder
        val snapshot = computer.uuid?.let { binder?.getComputerSnapshot(it) }
        if (binder == null || snapshot == null) {
            showToast(getString(R.string.error_manager_not_running))
            startComputerUpdates()
            return
        }
        currentAddressDialog?.dismiss()
        currentAddressDialog = showHostRouteSheet(this, snapshot, binder) {
            currentAddressDialog = null
            startComputerUpdates()
        }
    }

    // Host Action Sheet

    private fun showHostActionSheet(details: ComputerDetails) {
        stopComputerUpdates()

        val state = if (pcGridAdapter.hasVerifiedDirectHost(details)) ComputerDetails.State.ONLINE else details.state
        val status = when (state) {
            ComputerDetails.State.ONLINE -> getString(R.string.pcview_menu_header_online)
            ComputerDetails.State.OFFLINE -> getString(R.string.pcview_menu_header_offline)
            else -> getString(R.string.pcview_menu_header_unknown)
        }
        AppActionSheet.show(
            context = this,
            title = details.name.orEmpty(),
            subtitle = status,
            activeStatus = state == ComputerDetails.State.ONLINE,
            actions = buildHostPrimaryActions(details),
            onAction = { handleHostAction(it.id, details) },
            onDismiss = { selectedAction ->
                if (selectedAction?.id != MORE_ACTIONS_ID && selectedAction?.id != CONNECTION_ROUTES_ID) {
                    startComputerUpdates()
                }
            }
        )
    }

    private fun buildHostPrimaryActions(details: ComputerDetails): List<AppActionSheet.Action> = buildList {
        fun add(
            id: Int,
            titleRes: Int,
            destructive: Boolean = false,
            sectionStart: Boolean = false,
            opensSubmenu: Boolean = false
        ) {
            add(AppActionSheet.Action(
                id = id,
                title = getString(titleRes),
                destructive = destructive,
                sectionStart = sectionStart,
                opensSubmenu = opensSubmenu
            ))
        }

        val directOnline = pcGridAdapter.hasVerifiedDirectHost(details)
        val paired = directOnline || details.pairState == PairState.PAIRED
        if (!directOnline && (details.state == ComputerDetails.State.OFFLINE || details.state == ComputerDetails.State.UNKNOWN)) {
            add(WOL_ID, R.string.pcview_menu_send_wol)
            if (paired && details.preferredRoute != null) {
                add(FULL_APP_LIST_ID, R.string.pcview_menu_app_list)
            }
        } else if (!paired) {
            add(PAIR_ID, R.string.pcview_menu_pair_pc)
        } else {
            if (details.runningGameId != 0) {
                add(RESUME_ID, R.string.applist_menu_resume)
            }
            add(FULL_APP_LIST_ID, R.string.pcview_menu_app_list)
            if (details.vddCapabilityVersion != 0) {
                add(SECONDARY_SCREEN_ID, R.string.pcview_menu_secondary_screen)
            }
            if (!details.nvidiaServer &&
                HostUnlockUi.availability(this@PcView) != HostUnlockUi.Availability.UNSUPPORTED
            ) {
                this.add(AppActionSheet.Action(
                    id = AUTO_UNLOCK_ID,
                    title = getString(R.string.pcview_menu_auto_unlock),
                    description = getString(R.string.pcview_menu_auto_unlock_summary),
                    toggle = true,
                    checked = HostUnlockCredentialStore.has(this@PcView, details.uuid)
                ))
            }
        }

        if (!directOnline && directPreflight.canRetry(details)) {
            add(RETRY_DIRECT_PROBE_ID, R.string.lan_direct_retry_probe, sectionStart = true)
        }
        this.add(AppActionSheet.Action(
            id = CONNECTION_ROUTES_ID,
            title = getString(R.string.host_route_title),
            trailingText = hostRoutePreferenceName(this@PcView, details),
            sectionStart = true,
            opensSubmenu = true
        ))

        val directReady = directOnline || details.activeAddress?.let { it == LanDirectRuntime.activeAddress(details) } == true
        if (details.canRunNetworkQualityProbe(directReady)) {
            val endpointIdentity = (details.preferredRoute?.asTuple() ?: details.activeAddress)?.let { "${it.address}:${it.port}" }
            val cached = StreamNetworkQualityStore.load(this@PcView, details.uuid, endpointIdentity)
                ?.takeIf { it.isFresh() }
            val trailing = cached?.let {
                val qualityRes = when (it.quality) {
                    StreamNetworkQuality.EXCELLENT -> R.string.network_quality_excellent
                    StreamNetworkQuality.GOOD -> R.string.network_quality_good
                    StreamNetworkQuality.FAIR -> R.string.network_quality_fair
                    StreamNetworkQuality.POOR -> R.string.network_quality_poor
                }
                getString(
                    R.string.network_quality_menu_summary,
                    getString(qualityRes),
                    DateUtils.getRelativeTimeSpanString(
                        it.testedAtEpochMs,
                        System.currentTimeMillis(),
                        DateUtils.MINUTE_IN_MILLIS
                    )
                )
            }
            this.add(AppActionSheet.Action(
                id = NETWORK_QUALITY_ID,
                title = getString(R.string.network_quality_test_title),
                sectionStart = true,
                trailingText = trailing
            ))
        } else {
            add(TEST_NETWORK_ID, R.string.pcview_menu_test_network, sectionStart = true)
        }
        add(
            MORE_ACTIONS_ID,
            R.string.pcview_menu_more_actions,
            opensSubmenu = true
        )
        if (paired && details.runningGameId != 0 && !directOnline) {
            add(QUIT_ID, R.string.applist_menu_quit, destructive = true, sectionStart = true)
        }
    }

    private fun showHostMoreActionSheet(details: ComputerDetails) {
        stopComputerUpdates()
        AppActionSheet.show(
            context = this,
            title = details.name.orEmpty(),
            subtitle = getString(R.string.pcview_menu_more_actions),
            actions = buildHostMoreActions(details),
            onAction = { handleHostAction(it.id, details) },
            onDismiss = { startComputerUpdates() }
        )
    }

    private fun buildHostMoreActions(details: ComputerDetails): List<AppActionSheet.Action> = buildList {
        fun add(id: Int, titleRes: Int, destructive: Boolean = false, sectionStart: Boolean = false) {
            add(AppActionSheet.Action(
                id = id,
                title = getString(titleRes),
                destructive = destructive,
                sectionStart = sectionStart
            ))
        }

        add(IPERF3_TEST_ID, R.string.network_bandwidth_test)
        if (!details.nvidiaServer && resolveSunshineWebUiUrl(details) != null) {
            add(OPEN_WEBUI_ID, R.string.pcview_menu_open_webui)
        }
        add(VIEW_DETAILS_ID, R.string.pcview_menu_details, sectionStart = true)
        if (details.pairState == PairState.PAIRED && details.state == ComputerDetails.State.ONLINE) {
            add(SLEEP_ID, R.string.send_sleep_command)
        }
        add(
            DISABLE_IPV6_ID,
            if (details.ipv6Disabled) R.string.pcview_menu_enable_ipv6
            else R.string.pcview_menu_disable_ipv6
        )
        if (details.nvidiaServer) {
            add(GAMESTREAM_EOL_ID, R.string.pcview_menu_eol)
        }
        val enrolled = pcGridAdapter.isEnrolled(details)
        if (enrolled) {
            add(FORGET_REMOTE_ID, R.string.lan_direct_forget, destructive = true, sectionStart = true)
        }
        add(DELETE_ID, R.string.pcview_menu_delete_pc, destructive = true, sectionStart = !enrolled)
    }

    private fun handleHostAction(itemId: Int, details: ComputerDetails): Boolean {
        return when (itemId) {
            PAIR_ID -> {
                doPair(details)
                true
            }
            UNPAIR_ID -> {
                withHostRoute(details, onReady = ::doUnpair)
                true
            }
            WOL_ID -> {
                doWakeOnLan(details)
                true
            }
            FORGET_REMOTE_ID -> {
                forgetRemoteConnection(details)
                true
            }
            DELETE_ID -> {
                handleDeletePc(details)
                true
            }
            FULL_APP_LIST_ID -> {
                openHost(details, DirectHostAction.FULL_APP_LIST)
                true
            }
            RETRY_DIRECT_PROBE_ID -> {
                details.uuid?.let(::retryDirectProbe)
                true
            }
            RESUME_ID -> {
                openHost(details, DirectHostAction.RESUME)
                true
            }
            QUIT_ID -> {
                withHostRoute(details, onReady = ::handleQuit)
                true
            }
            SLEEP_ID -> {
                withHostRoute(details, onReady = ::handleSleep)
                true
            }
            VIEW_DETAILS_ID -> {
                showHostDetails(details)
                true
            }
            TEST_NETWORK_ID -> {
                ServerHelper.doNetworkTest(this)
                true
            }
            CONNECTION_ROUTES_ID -> {
                showConnectionRoutes(details)
                true
            }
            NETWORK_QUALITY_ID -> {
                openHost(details, DirectHostAction.NETWORK_QUALITY)
                true
            }
            IPERF3_TEST_ID -> {
                withHostRoute(details, onReady = ::handleIperf3Test)
                true
            }
            SECONDARY_SCREEN_ID -> {
                handleSecondaryScreen(details)
                true
            }
            GAMESTREAM_EOL_ID -> {
                HelpLauncher.launchGameStreamEolFaq(this)
                true
            }
            DISABLE_IPV6_ID -> {
                handleToggleIpv6Disabled(details)
                true
            }
            OPEN_WEBUI_ID -> {
                handleOpenSunshineWebUi(details)
                true
            }
            MORE_ACTIONS_ID -> {
                showHostMoreActionSheet(details)
                true
            }
            AUTO_UNLOCK_ID -> {
                toggleAutoUnlock(details)
                true
            }
            else -> false
        }
    }

    private fun toggleAutoUnlock(details: ComputerDetails) {
        val hostUuid = details.uuid ?: return
        val hostName = details.name.orEmpty()
        if (!HostUnlockCredentialStore.has(this, hostUuid)) {
            hostUnlockUi.showSetup(hostUuid, hostName) { pin ->
                java.util.Arrays.fill(pin, '\u0000')
                showToast(getString(R.string.host_unlock_enabled))
            }
            return
        }

        val dialog = AlertDialog.Builder(this, R.style.AppDialogStyle)
            .setTitle(R.string.host_unlock_disable_title)
            .setMessage(getString(R.string.host_unlock_disable_message, hostName))
            .setPositiveButton(R.string.host_unlock_disable_confirm) { _, _ ->
                HostUnlockCredentialStore.remove(this, hostUuid)
                showToast(getString(R.string.host_unlock_disabled))
            }
            .setNegativeButton(R.string.dialog_button_cancel, null)
            .create()
        dialog.show()
        AppDialogStyler.apply(dialog, this)
    }

    private var cancelQualityProbe: (() -> Unit)? = null

    private fun runNetworkQualityTest(computer: ComputerDetails) {
        val binder = managerBinder
        val uuid = computer.uuid
        if (binder == null || computer.activeAddress == null || uuid.isNullOrBlank()) {
            showToast(getString(R.string.error_pc_offline))
            return
        }
        val direct = LanDirectRuntime.activeAddress(computer) == computer.activeAddress
        fun stillCurrent(): Boolean =
            managerBinder === binder && computer.matchesProbeHost(binder.getComputerSnapshot(uuid)) &&
                (!direct || LanDirectRuntime.activeAddress(computer) == computer.activeAddress)

        cancelQualityProbe?.invoke()
        var testJob: Job? = null
        val activeProbe = AtomicReference<NvHTTP?>()
        val cancelProbe = {
            testJob?.cancel()
            activeProbe.getAndSet(null)?.cancelNetworkProbe()
            Unit
        }
        val testingSheet = NetworkQualitySheet.showTesting(
            this,
            computer.name.orEmpty(),
            onCancel = cancelProbe
        )

        cancelQualityProbe = cancelProbe
        testJob = uiScope.launch {
            try {
                val measurement = runInterruptible(Dispatchers.IO) {
                    val http = NvHTTP(
                        ServerHelper.getCurrentAddressFromComputer(computer),
                        computer.httpsPort,
                        binder.getUniqueId(),
                        clientName,
                        computer.serverCert,
                        PlatformBinding.getCryptoProvider(this@PcView)
                    )
                    activeProbe.set(http)
                    try {
                        http.runNetworkProbe(testingSheet::updateProgress)
                    } finally {
                        activeProbe.compareAndSet(http, null)
                    }
                }
                if (!isActive) return@launch
                if (!stillCurrent()) {
                    testingSheet.dismiss()
                    showToast(getString(R.string.network_quality_test_failed_detail))
                    return@launch
                }

                val result = StreamNetworkTestResult(
                    bandwidthMbps = measurement.bandwidthMbps,
                    responseLatencyMs = measurement.responseLatencyMs,
                    responseJitterMs = measurement.responseJitterMs
                )
                val endpointIdentity = computer.activeAddress?.let { "${it.address}:${it.port}" }
                StreamNetworkQualityStore.save(this@PcView, computer.uuid, endpointIdentity, result)
                val recommendation = result.recommendationFor(networkDeviceDisplay())
                pcGridAdapter.notifyDataSetChanged()
                testingSheet.dismiss()
                if (!isFinishing && !isDestroyed) {
                    NetworkQualitySheet.showResult(
                        this@PcView,
                        computer.name.orEmpty(),
                        result,
                        recommendation,
                        onSaveToSceneOne = {
                            if (stillCurrent()) recommendation?.let(::saveNetworkRecommendationToSceneOne)
                            else showToast(getString(R.string.network_quality_test_failed_detail))
                        },
                        onContinue = {
                            if (!stillCurrent()) {
                                showToast(getString(R.string.network_quality_test_failed_detail))
                            } else if (recommendation != null && applyNetworkRecommendation(recommendation)) {
                                openHost(computer, DirectHostAction.QUICK_START)
                            }
                        }
                    )
                }
            } catch (_: CancellationException) {
                testingSheet.dismiss()
            } catch (e: Exception) {
                testingSheet.dismiss()
                if (!isActive) return@launch
                if (!isFinishing && !isDestroyed) {
                    NetworkQualitySheet.showError(
                        this@PcView,
                        computer.name.orEmpty(),
                        networkProbeErrorMessage(e)
                    )
                }
            } finally {
                if (cancelQualityProbe === cancelProbe) cancelQualityProbe = null
            }
        }
    }

    private fun networkProbeErrorMessage(error: Exception): String {
        if (error is FileNotFoundException) {
            return getString(R.string.network_quality_unsupported)
        }
        if (error is NvHTTP.NetworkProbeException) {
            return when (error.reason) {
                "stream_active" -> getString(R.string.network_quality_stream_active)
                "not_paired" -> getString(R.string.scut_not_paired)
                "rate_limited" -> getString(R.string.network_quality_rate_limited)
                "unsupported_version", "invalid_capabilities" -> getString(R.string.network_quality_unsupported)
                else -> getString(R.string.network_quality_test_failed_detail)
            }
        }
        return getString(R.string.network_quality_test_failed_detail)
    }

    private fun recommendedPreferences(
        recommendation: StreamNetworkRecommendation,
        bitrateProfile: BitrateProfile = BitrateProfile.NORMAL,
    ): PreferenceConfiguration = PreferenceConfiguration.readPreferences(this).apply {
        val bitrateKey = if (bitrateProfile == BitrateProfile.METERED) {
            PreferenceConfiguration.METERED_BITRATE_PREF_STRING
        } else {
            PreferenceConfiguration.BITRATE_PREF_STRING
        }
            width = recommendation.width
            height = recommendation.height
            isNativeResolution = recommendation.usesNativeResolution
            isCustomResolution = !recommendation.usesNativeResolution &&
                !PreferenceConfiguration.RESOLUTIONS.contains("${recommendation.width}x${recommendation.height}")
            fps = recommendation.fps
            bitrate = recommendation.bitrateKbps
            bitratePreferenceKey = bitrateKey
            if (bitrateProfile == BitrateProfile.METERED) {
                meteredBitrate = recommendation.bitrateKbps
            }
            enableAdaptiveBitrate = true
        }

    private fun saveNetworkRecommendationToSceneOne(recommendation: StreamNetworkRecommendation): Boolean {
        persistRecommendedCustomResolution(recommendation)
        return saveConfigurationToScene(
            sceneNumber = 1,
            preferences = recommendedPreferences(recommendation),
            markActive = false
        )
    }

    private fun applyNetworkRecommendation(recommendation: StreamNetworkRecommendation): Boolean {
        val currentPreferences = PreferenceConfiguration.readPreferences(this)
        val activeBitrateProfile = BitrateProfileResolver.resolve(
            currentPreferences.enableMeteredBitrate,
            NetHelper.isStreamNetworkMetered(this),
        )
        val prefs = recommendedPreferences(recommendation, activeBitrateProfile)
        persistRecommendedCustomResolution(recommendation)
        val bitratePreferenceKey = if (activeBitrateProfile == BitrateProfile.METERED) {
            PreferenceConfiguration.METERED_BITRATE_PREF_STRING
        } else {
            PreferenceConfiguration.BITRATE_PREF_STRING
        }
        if (!prefs.writeScenePreferences(this, bitratePreferenceKey)) {
            showToast(getString(R.string.config_save_failed))
            return false
        }

        pcGridAdapter.updateLayoutWithPreferences(this, prefs)
        showToast(getString(R.string.network_quality_recommendation_applied))
        return true
    }

    private fun persistRecommendedCustomResolution(recommendation: StreamNetworkRecommendation) {
        if (recommendation.usesNativeResolution) return
        val resolution = "${recommendation.width}x${recommendation.height}"
        if (PreferenceConfiguration.RESOLUTIONS.contains(resolution)) return

        ResolutionValidator.parseResolution(resolution)?.let {
            CustomResolutionsStore.add(this, it)
        }
    }

    private fun networkDeviceDisplay(): StreamDeviceDisplay {
        val targetDisplay = TargetDisplayResolver(this).resolve(
            PreferenceConfiguration.isExternalDisplayEnabled(this)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val modes = targetDisplay.supportedModes
            val nativeMode = modes.maxByOrNull {
                it.physicalWidth.toLong() * it.physicalHeight.toLong()
            } ?: targetDisplay.mode
            val maxRefreshRate = modes.asSequence()
                .filter {
                    it.physicalWidth == nativeMode.physicalWidth &&
                        it.physicalHeight == nativeMode.physicalHeight
                }
                .maxOfOrNull { it.refreshRate }
                ?: nativeMode.refreshRate
            return StreamDeviceDisplay(
                nativeWidth = nativeMode.physicalWidth,
                nativeHeight = nativeMode.physicalHeight,
                maxFps = maxRefreshRate.roundToInt()
            )
        }

        val size = android.graphics.Point()
        targetDisplay.getRealSize(size)
        return StreamDeviceDisplay(size.x, size.y, targetDisplay.refreshRate.toInt())
    }

    private fun handleOpenSunshineWebUi(details: ComputerDetails) {
        val url = resolveSunshineWebUiUrl(details)
        if (url == null) {
            showToast(getString(R.string.pcview_open_webui_unavailable))
            return
        }
        // LAN（私网 IP）下 Sunshine 用自签证书，Android System WebView 147+ 在
        // 私网 IP + self-signed 组合下即使 onReceivedSslError → proceed() 也会
        // 进入 ERR_TOO_MANY_RETRIES 死循环（chromium 不缓存 trust 决定）。
        // 此场景跳转系统浏览器，由用户在浏览器里"高级 → 继续访问"绕过。
        if (NetHelper.isPrivateNetworkUrl(url)) {
            try {
                val view = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(view)
                return
            } catch (e: Exception) {
                LimeLog.warning("No external browser for $url: ${e.message}")
                showToast(getString(R.string.pcview_open_webui_no_browser))
                return
            }
        }
        try {
            val certDer = details.serverCert?.encoded
            val intent = SunshineWebUiActivity.createIntent(
                this,
                url,
                getString(R.string.pcview_menu_open_webui) + " - " + (details.name ?: ""),
                certDer
            )
            startActivity(intent)
        } catch (e: Exception) {
            LimeLog.warning("Failed to launch in-app WebUI for $url: ${e.message}")
            showToast(getString(R.string.pcview_open_webui_no_browser))
        }
    }

    private fun forgetRemoteConnection(details: ComputerDetails) {
        val uuid = details.uuid ?: return
        val cert = details.serverCert ?: return
        if (ActivityManager.isUserAMonkey()) return
        uiScope.launch {
            val removed = try {
                val (client, grant) = withContext(Dispatchers.IO) {
                    val client = PlatformBinding.getCryptoProvider(applicationContext).getClientCertificate()
                    client to LanEnrollmentClient.prepareForget(applicationContext, uuid, cert, client)
                }
                if (!inForeground || isFinishing || isDestroyed) return@launch
                if (grant == null) {
                    true
                } else if (grant.activeRecord == null || managerBinder?.getComputerSnapshot(uuid)?.serverCert != cert) {
                    false
                } else {
                    confirmRemoteAction(R.string.lan_direct_forget,
                        getString(R.string.lan_direct_forget_message, details.name.orEmpty()),
                        R.string.lan_direct_forget, focusCancel = true)
                    withContext(NonCancellable + Dispatchers.IO) {
                        LanEnrollmentClient.forget(applicationContext, uuid, cert, client, grant)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (removed) remoteFailures.reset(uuid)
            if (inForeground && !isFinishing && !isDestroyed) {
                showToast(getString(if (removed) R.string.lan_direct_forgotten else R.string.lan_direct_forget_failed))
            }
        }
    }

    private fun handleDeletePc(details: ComputerDetails) {
        val uuid = details.uuid ?: return
        if (uuid == PcGridAdapter.ADD_COMPUTER_UUID) return
        if (ActivityManager.isUserAMonkey()) {
            LimeLog.info("Ignoring delete PC request from monkey")
            return
        }
        UiHelper.displayDeletePcConfirmationDialog(this, details, {
            val binder = managerBinder
            if (binder == null) {
                showToast(getString(R.string.error_manager_not_running))
                return@displayDeletePcConfirmationDialog
            }
            uiScope.launch {
                val deleted = withContext(NonCancellable + Dispatchers.IO) {
                    if (!binder.removeComputer(details)) return@withContext false
                    HostUnlockCredentialStore.remove(applicationContext, uuid)
                    getSharedPreferences(AppView.HIDDEN_APPS_PREF_FILENAME, MODE_PRIVATE).edit { remove(uuid) }
                    DiskAssetLoader(applicationContext).deleteAssetsForComputer(uuid)
                    shortcutHelper.disableComputerShortcut(details, getString(R.string.scut_deleted_pc))
                    true
                }
                if (isFinishing || isDestroyed) return@launch
                if (deleted) removeComputerFromGrid(details) else showToast(getString(R.string.delete_pc_failed))
            }
        }, null)
    }

    private fun handleResume(details: ComputerDetails, verifiedLan: LanEnrolledHostRoute.Result.VerifiedLan?) {
        if (managerBinder == null) {
            showToast(getString(R.string.error_manager_not_running))
            return
        }
        if (details.runningGameId == 0) {
            showToast(getString(R.string.no_online_computer_with_running_game))
            return
        }
        val app = resolveRunningApp(details.runningGameId, details.uuid!!)
        val binder = managerBinder!!
        uiScope.launch {
            if (PairStatePreflight.isConfirmedNotPaired(details, binder, "Resume session")) {
                showToast(getString(R.string.scut_not_paired))
                return@launch
            }
            if (inForeground && verifiedLan?.isCurrent() != false) {
                ServerHelper.doStart(this@PcView, app, details, binder, forceResumeCurrentSession = true)
            }
        }
    }

    private fun handleQuit(details: ComputerDetails) {
        if (managerBinder == null) {
            showToast(getString(R.string.error_manager_not_running))
            return
        }
        UiHelper.displayQuitConfirmationDialog(this,
                { ServerHelper.doQuit(this, details, NvApp("app", 0, false), managerBinder!!, null) },
                null)
    }

    private fun handleSleep(details: ComputerDetails) {
        val binder = managerBinder
        if (binder == null) {
            showToast(getString(R.string.error_manager_not_running))
            return
        }
        UiHelper.displaySleepConfirmationDialog(this, details, {
            ServerHelper.pcSleep(this, details, binder, null)
        }, null)
    }

    private fun handleIperf3Test(details: ComputerDetails) {
        try {
            val ip = ServerHelper.getCurrentAddressFromComputer(details).address
            Iperf3Tester(this, ip).show()
        } catch (e: IOException) {
            showToast(getString(R.string.unable_to_get_pc_address, e.message))
        }
    }

    private fun handleSecondaryScreen(details: ComputerDetails) {
        if (details.vddCapabilityVersion == 0) {
            showToast(getString(R.string.error_vdd_unsupported))
            return
        }
        openHost(details, DirectHostAction.SECONDARY_SCREEN)
    }

    private fun handleToggleIpv6Disabled(details: ComputerDetails) {
        val binder = managerBinder ?: return
        val uuid = details.uuid ?: return
        val snapshot = binder.getComputerSnapshot(uuid) ?: return
        snapshot.ipv6Disabled = !snapshot.ipv6Disabled
        uiScope.launch {
            withContext(Dispatchers.IO) { binder.updateComputer(snapshot) }
            val saved = binder.getComputerSnapshot(uuid) ?: return@launch
            showToast(getString(if (saved.ipv6Disabled) R.string.pcview_ipv6_disabled else R.string.pcview_ipv6_enabled))
            startComputerUpdates()
        }
    }

    // Adapter Fragment Callbacks

    override fun getAdapterFragmentLayoutId(): Int {
        return R.layout.pc_grid_view
    }

    override fun receiveAbsListView(gridView: View?) {
        if (gridView == null) return

        receiveAdapterView(gridView)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun receiveAdapterView(view: View) {
        if (view !is AbsListView) return

        val listView = view
        pcListView = listView
        listView.setSelector(android.R.color.transparent)
        listView.setAdapter(pcGridAdapter)

        setupListAnimation(listView)
        handleFirstLoadAnimation(listView)
        setupListItemClick(listView)
        setupGridColumnWidth(view)
        setupEmptyAreaLongPress(listView)

        UiHelper.applyStatusBarPadding(listView)
        setupHostActionSheet(listView)
    }

    private fun setupListAnimation(listView: AbsListView) {
        // stagger 0.08：在 splash 退场窗口（~280ms）内启动级联，留一点呼吸感避免“齐刷刷”僵硬。
        // 单卡 380ms，整体在 splash 收尾后再多 120ms 内完成 — 视觉接力而非二段式。
        val controller = LayoutAnimationController(
                AnimationUtils.loadAnimation(this, R.anim.pc_grid_item_sort), 0.08f)
        controller.order = LayoutAnimationController.ORDER_NORMAL
        listView.layoutAnimation = controller
    }

    private fun handleFirstLoadAnimation(listView: AbsListView) {
        if (!isFirstLoad) return

        // 首屏不再额外加 listView 整体淡入（之前 250ms postDelayed + 200ms alpha）——
        // 那样会让卡片在 splash 退完后才入场，造成明显脱节。
        // 现在直接调度 layoutAnimation，让卡片与 splash 退场同步澌起。
        listView.alpha = 1f
        pcGridAdapter.notifyDataSetChanged()
        listView.scheduleLayoutAnimation()
        isFirstLoad = false
    }

    private fun setupListItemClick(listView: AbsListView) {
        listView.setOnItemClickListener { _, view, _, _ ->
            // The adapter can sort before the visible cards are rebound.
            val uuid = view?.getTag(R.id.grid_text) as? String ?: return@setOnItemClickListener
            if (uuid == PcGridAdapter.ADD_COMPUTER_UUID) {
                showAddComputerActionSheet()
                return@setOnItemClickListener
            }

            findComputerByUuid(uuid)?.let { openHost(it.details, DirectHostAction.APP_LIST) }
        }
    }

    // Block duplicate taps while selecting a route without cancelling a matching preflight.
    private val directConnectPending: Boolean
        get() = invitationJob != null || remoteConnectJob != null || appListRecoveryJob != null || foregroundDirectOpen.value
    private var remoteConnectJob: Job? = null
    private var resumableOpen: ComputerDetails? = null
    private var openingDirectChild = false

    private fun openHost(computer: ComputerDetails, action: DirectHostAction, retrySavedRoutes: Boolean = false) {
        if (!inForeground) return
        val uuid = computer.uuid ?: return
        manualPairing?.takeIf { it.hostId == uuid && action == DirectHostAction.APP_LIST }?.let {
            showPairingPin(it)
            return
        }
        if (directConnectPending || HostRouteLauncher.isRunning(this)) return
        val binder = managerBinder ?: return
        val current = binder.getComputerSnapshot(uuid) ?: return
        if (current.preferredRoute == null && !retrySavedRoutes && openPolledLan(current, action)) return
        val recoverSavedRoutes: (() -> Unit)? = if (!retrySavedRoutes) null else {
            {
                val latest = binder.getComputerSnapshot(uuid)
                if (inForeground && managerBinder === binder && latest != null &&
                    latest.serverCert == current.serverCert && latest.preferredRoute == null) {
                    withHostRoute(latest, refresh = true) { openSavedRoute(it, action) }
                }
            }
        }
        when {
            current.preferredRoute != null && current.serverCert != null && current.pairState != PairState.NOT_PAIRED -> {
                val fallback = HostRouteLauncher.DirectFallback(
                    canTry = { host ->
                        LanDirectRuntime.isFeatureEnabled() &&
                            (pcGridAdapter.hasVerifiedDirectHost(host) || withContext(Dispatchers.IO) {
                                LanEnrolledHostRoute.hasEnrollment(applicationContext, host)
                            })
                    },
                    openDirect = { openRemoteHost(it, action, directOnly = true) },
                    openAutomatic = { openHost(it, action, retrySavedRoutes = true) }
                )
                withHostRoute(current, directFallback = fallback) {
                    openSavedRoute(it, action)
                }
            }
            // A warm EasyTier route may still be visible after the phone changes networks.
            LanDirectRuntime.isFeatureEnabled() && current.serverCert != null && current.pairState != PairState.NOT_PAIRED ->
                openEnrolledHost(current, action, binder, recoverSavedRoutes)
            recoverSavedRoutes != null -> recoverSavedRoutes()
            else -> openHostNormally(current, action)
        }
    }

    private fun openSavedRoute(target: ComputerDetails, action: DirectHostAction) {
        if (!openPolledLan(target, action)) openOnHostRoute(target, action)
    }

    private fun openPolledLan(host: ComputerDetails, action: DirectHostAction): Boolean {
        if (!LanDirectRuntime.isFeatureEnabled()) return false
        val lan = LanEnrolledHostRoute.fromPolledLan(applicationContext, host) ?: return false
        openOnHostRoute(host.forRoute(lan.route), action, lan)
        return true
    }

    private fun openOnHostRoute(target: ComputerDetails, action: DirectHostAction,
                                verifiedLan: LanEnrolledHostRoute.Result.VerifiedLan? = null) {
        when (action) {
            DirectHostAction.APP_LIST, DirectHostAction.FULL_APP_LIST -> {
                val showHiddenGames = action == DirectHostAction.FULL_APP_LIST
                if (verifiedLan == null) openVerifiedAppList(target, newlyPaired = false, showHiddenGames = showHiddenGames)
                else openAppList(target, newlyPaired = false, showHiddenGames = showHiddenGames, verifiedLan = verifiedLan)
            }
            DirectHostAction.RESUME -> handleResume(target, verifiedLan)
            DirectHostAction.NETWORK_QUALITY -> runNetworkQualityTest(target)
            DirectHostAction.QUICK_START, DirectHostAction.SECONDARY_SCREEN ->
                quickStartOnRoute(target, secondaryScreen = action == DirectHostAction.SECONDARY_SCREEN,
                    verifiedLan = verifiedLan)
        }
    }

    private fun openEnrolledHost(snapshot: ComputerDetails, action: DirectHostAction,
                                 binder: ComputerManagerService.ComputerManagerBinder,
                                 recoverSavedRoutes: (() -> Unit)?) {
        val uuid = snapshot.uuid ?: return
        if (snapshot.serverCert == null) return
        val warm = pcGridAdapter.hasVerifiedDirectHost(snapshot)
        if (!warm) directPreflight.prioritize(snapshot)
        val job = uiScope.launch(start = CoroutineStart.LAZY) {
            val owner = requireNotNull(coroutineContext[Job])
            val progress = HostConnectionProgress(owner)
            fun connectDirect(host: ComputerDetails) = openRemoteHost(host, action,
                onFailure = recoverSavedRoutes?.let { recover -> { _: Int -> recover() } }, progress = progress)
            try {
                var probeResult: com.limelight.computers.RouteProbeResult? = null
                suspend fun decideLan() = withContext(Dispatchers.IO) {
                    LanEnrolledHostRoute.decide(applicationContext, snapshot, action.opensAppList || action == DirectHostAction.QUICK_START,
                        warmAppList = warm && action.opensAppList) { lan ->
                        probeResult = if (action.opensAppList) null else binder.probeRoute(uuid, lan)
                        probeResult?.reachable == true
                    }
                }
                val route = try {
                    progress.show(R.string.route_launch_checking)
                    val started = SystemClock.elapsedRealtime()
                    decideLan()
                        .also { LimeLog.info("Remote route selection took ${SystemClock.elapsedRealtime() - started} ms (warm=$warm)") }
                } finally {
                    if (remoteConnectJob === owner) remoteConnectJob = null
                }
                if (!inForeground || isFinishing || isDestroyed || managerBinder !== binder) return@launch
                val current = binder.getComputerSnapshot(uuid)
                if (current == null || current.serverCert != snapshot.serverCert) {
                    showToast(getString(R.string.lan_direct_connect_failed))
                    return@launch
                }
                if (current.preferredRoute != snapshot.preferredRoute ||
                    current.routeNetworkGeneration != snapshot.routeNetworkGeneration) {
                    openHost(current, action, retrySavedRoutes = recoverSavedRoutes != null)
                    return@launch
                }
                LanEnrolledHostRoute.reusePolledRoute(route, current, refresh = recoverSavedRoutes != null)?.let {
                    openOnHostRoute(current.forRoute(it), action)
                    return@launch
                }
                when (route) {
                    LanEnrolledHostRoute.Result.NotEnrolled -> recoverSavedRoutes?.invoke() ?: openHostNormally(current, action)
                    LanEnrolledHostRoute.Result.Failed -> recoverSavedRoutes?.invoke() ?: showDirectRetry { openHost(current, action) }
                    LanEnrolledHostRoute.Result.Remote -> connectDirect(current)
                    is LanEnrolledHostRoute.Result.VerifiedLan -> {
                        if (!route.isCurrent() || current.knownRoutes().none { it.endpoint == route.route.endpoint }) {
                            connectDirect(current)
                            return@launch
                        }
                        val target = current.forRoute(route.route)
                        if (action.opensAppList) {
                            openOnHostRoute(target, action, route)
                            return@launch
                        }

                        val ready = probeResult?.takeIf { it.isCurrentFor(current) }?.computer
                        when {
                            ready != null -> openOnHostRoute(ready, action, route)
                            action == DirectHostAction.QUICK_START -> openOnHostRoute(target, DirectHostAction.APP_LIST, route)
                            else -> connectDirect(current)
                        }
                    }
                }
            } finally {
                progress.dismiss(owner)
            }
        }
        remoteConnectJob = job
        job.start()
    }

    private fun openHostNormally(computer: ComputerDetails, action: DirectHostAction) {
        if (action != DirectHostAction.APP_LIST && action != DirectHostAction.QUICK_START) {
            withHostRoute(computer) { openOnHostRoute(it, action) }
            return
        }
        if (computer.state == ComputerDetails.State.UNKNOWN || computer.state == ComputerDetails.State.OFFLINE) {
            showHostActionSheet(computer)
        } else if (computer.pairState != PairState.PAIRED) {
            if (action == DirectHostAction.QUICK_START) showHostActionSheet(computer)
            else doPair(computer)
        } else if (action == DirectHostAction.QUICK_START) {
            withHostRoute(computer) { openOnHostRoute(it, action) }
        } else {
            doAppList(computer, newlyPaired = false, showHiddenGames = false)
        }
    }

    private enum class DirectHostAction(val opensAppList: Boolean = false) {
        APP_LIST(true), FULL_APP_LIST(true), QUICK_START, RESUME, SECONDARY_SCREEN, NETWORK_QUALITY
    }

    private fun retryDirectProbe(uuid: String) {
        showToast(getString(R.string.lan_direct_probe_running))
        directPreflight.retry(uuid)
    }

    private fun showDirectProbeResult(uuid: String, result: LanDirectPreflight.ManualResult) {
        if (!inForeground || isFinishing || isDestroyed) return
        val host = managerBinder?.getComputerSnapshot(uuid) ?: return
        if (host.pairState == PairState.NOT_PAIRED) return
        when (result) {
            LanDirectPreflight.ManualResult.READY -> {
                remoteFailures.reset(uuid)
                showToast(getString(R.string.lan_direct_probe_ready))
            }
            LanDirectPreflight.ManualResult.BUSY -> showToast(getString(R.string.lan_direct_busy))
            LanDirectPreflight.ManualResult.FAILED -> showDirectRetry(message = remoteFailureMessage(uuid)) { retryDirectProbe(uuid) }
        }
    }

    private fun remoteFailureMessage(uuid: String, connectionFailed: Boolean = true, justEnrolled: Boolean = false): Int = when {
        connectionFailed && remoteFailures.failed(uuid) -> R.string.lan_direct_retry_permission
        justEnrolled -> R.string.remote_invite_saved_retry
        else -> R.string.lan_direct_retry_message
    }

    private fun showDirectRetry(retryLabel: Int = R.string.lan_direct_retry_action,
                                message: Int = R.string.lan_direct_retry_message, retry: () -> Unit) {
        if (!inForeground || isFinishing || isDestroyed) return
        val dialog = AlertDialog.Builder(this, R.style.AppDialogStyle)
            .setTitle(R.string.lan_direct_connect_failed)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(retryLabel) { _, _ -> retry() }
            .show()
        AppDialogStyler.apply(dialog, this)
        AppDialogStyler.installDismissKeys(dialog, dismissOnBack = true)
    }

    private fun showHostDetails(computer: ComputerDetails) {
        val uuid = computer.uuid
        val certificate = computer.serverCert
        if (!LanDirectRuntime.isFeatureEnabled() || uuid == null || certificate == null) {
            Dialog.displayDetailsDialog(this, getString(R.string.title_details), computer.toString(), false)
            return
        }
        uiScope.launch {
            val active = withContext(Dispatchers.IO) { LanEnrolledHostRoute.hasEnrollment(applicationContext, computer) }
            if (!inForeground || managerBinder?.getComputerSnapshot(uuid)?.serverCert != certificate) return@launch
            val text = if (active) getString(R.string.lan_direct_status_ready) + "\n\n$computer" else computer.toString()
            Dialog.displayDetailsDialog(this@PcView, getString(R.string.title_details), text, false)
        }
    }

    private inner class HostConnectionProgress(private var owner: Job) {
        private var spinner: SpinnerDialog? = null
        private var delayedShow: Job? = null
        private var message = R.string.route_launch_checking

        fun show(stage: Int) {
            message = stage
            spinner?.updateMessage(getString(stage))
            if (delayedShow == null && spinner == null) {
                delayedShow = uiScope.launch {
                    delay(350)
                    spinner = SpinnerDialog.displayDialog(this@PcView, getString(R.string.lan_direct_connect_title),
                        getString(message), showCancelButton = true) { owner.cancel() }
                }
            }
        }

        fun transferTo(next: Job) {
            owner = next
        }

        fun dismiss(request: Job) {
            if (owner !== request) return
            delayedShow?.cancel()
            spinner?.dismiss()
        }
    }

    private fun openRemoteHost(computer: ComputerDetails, action: DirectHostAction, onFailure: ((Int) -> Unit)? = null,
                               retriedAppListRoute: Boolean = false, progress: HostConnectionProgress? = null,
                               directOnly: Boolean = false, justEnrolled: Boolean = false,
                               resumeAfterPause: Boolean = justEnrolled) {
        if (directConnectPending || !inForeground) return
        val uuid = computer.uuid ?: return
        val binder = managerBinder ?: return
        val certificate = computer.serverCert ?: return

        fun currentHost() = binder.getComputerSnapshot(uuid)?.takeIf {
            inForeground && !isFinishing && !isDestroyed && managerBinder === binder && it.serverCert == certificate
        }
        fun isCurrent() = currentHost() != null

        directPreflight.releaseOpened(exceptUuid = uuid)
        val attempt = uiScope.launch(start = CoroutineStart.LAZY) {
            val owner = requireNotNull(coroutineContext[Job])
            val feedback = progress ?: HostConnectionProgress(owner)
            val stage = if (justEnrolled) R.string.remote_invite_opening else R.string.lan_direct_connect_message
            var opening: LanDirectRuntime.OpenAttempt? = null
            var connected: LanDirectRuntime.Result.Connected? = null
            var failed = false
            var connectionFailed = false
            val coldStart = MutableStateFlow(false)
            val connecting = launch {
                coldStart.first { it }
                feedback.show(stage)
            }
            var joinedProbe: LanDirectPreflight.PendingProbe? = null
            var feedbackConsumed = false
            try {
                val waitStarted = SystemClock.elapsedRealtime()
                val joined = directPreflight.awaitMatchingProbe(computer) { probe ->
                    joinedProbe = probe
                    feedback.show(stage)
                }
                if (joinedProbe != null) {
                    LimeLog.info("Remote probe join took ${SystemClock.elapsedRealtime() - waitStarted} ms (ready=$joined)")
                }
                val latest = currentHost() ?: return@launch
                val routeChanged = latest.routeNetworkGeneration != computer.routeNetworkGeneration ||
                    latest.preferredRoute != computer.preferredRoute ||
                    (onFailure == null && latest.preferredRoute == null &&
                        latest.state == ComputerDetails.State.ONLINE && computer.state != ComputerDetails.State.ONLINE)
                // An explicit direct attempt must never re-enter automatic transport selection.
                if (routeChanged && !directOnly) {
                    remoteConnectJob = null
                    // App-list recovery is bounded to one retry. Restoring automatic routing
                    // instead needs a fresh selection on the new network before saved-route fallback.
                    if (retriedAppListRoute && onFailure != null) onFailure(R.string.lan_direct_retry_message)
                    else openHost(latest, action, retrySavedRoutes = onFailure != null)
                    return@launch
                }
                val currentFailure = !routeChanged && joined == false && joinedProbe?.matches(latest) == true
                if (currentFailure || latest.pairState == PairState.NOT_PAIRED) {
                    connectionFailed = currentFailure && latest.pairState != PairState.NOT_PAIRED
                    failed = true
                    return@launch
                }
                // Only now may the foreground open preempt other probes and claim a warm route.
                val admitted = binder.beginVerifiedDirectOpen(uuid, certificate)
                if (admitted == null) {
                    failed = true
                    return@launch
                }
                opening = admitted
                foregroundDirectOpen.value = true
                val connectStarted = SystemClock.elapsedRealtime()
                val result = runInterruptible(Dispatchers.IO) {
                    LanDirectRuntime.connect(applicationContext, admitted) { coldStart.value = true }.also {
                        // Capture ownership even if cancellation prevents delivery to the UI.
                        connected = it as? LanDirectRuntime.Result.Connected
                    }
                }
                if (admitted.retired || !isCurrent()) return@launch
                when (result) {
                    LanDirectRuntime.Result.Failed -> {
                        connectionFailed = true
                        failed = true
                    }
                    LanDirectRuntime.Result.Busy -> {
                        if (onFailure != null) failed = true else {
                            showToast(getString(R.string.lan_direct_busy))
                            feedbackConsumed = true
                        }
                    }
                    is LanDirectRuntime.Result.Connected -> {
                        remoteFailures.reset(uuid)
                        val connectedAt = SystemClock.elapsedRealtime()
                        val adopted = runInterruptible(Dispatchers.IO) { binder.adoptVerifiedDirect(result, admitted) }
                        LimeLog.info("Remote connection took ${connectedAt - connectStarted} ms, adoption ${SystemClock.elapsedRealtime() - connectedAt} ms (cold=${coldStart.value})")
                        if (admitted.retired || !isCurrent()) return@launch
                        if (!adopted) {
                            failed = true
                            return@launch
                        }
                        feedbackConsumed = true
                        binder.getComputerSnapshot(uuid)?.let(::updateComputer)
                        when (action) {
                            DirectHostAction.NETWORK_QUALITY -> {
                                directPreflight.retainOpened(result.details)
                                runNetworkQualityTest(result.details)
                            }
                            DirectHostAction.APP_LIST, DirectHostAction.FULL_APP_LIST -> {
                                remoteConnectJob = null
                                openAppList(result.details, newlyPaired = false,
                                    showHiddenGames = action == DirectHostAction.FULL_APP_LIST, strictDirect = true,
                                    retriedRoute = retriedAppListRoute)
                            }
                            DirectHostAction.QUICK_START, DirectHostAction.RESUME, DirectHostAction.SECONDARY_SCREEN ->
                                launchVerifiedDirectStream(result.details, action, binder, markFailed = { failed = true }) {
                                    !admitted.retired && isCurrent()
                                }
                        }
                    }
                }
            } finally {
                opening?.let(LanDirectRuntime::endOpen)
                connecting.cancel()
                feedback.dismiss(owner)
                connected?.let(LanDirectRuntime::finishOpen)
                resumableOpen = null
                if (remoteConnectJob === owner) remoteConnectJob = null
                if (opening != null) foregroundDirectOpen.value = false
                val reportFailure = failed && isActive && isCurrent()
                joinedProbe?.let { probe ->
                    probe.finishFeedback(consumed = feedbackConsumed || reportFailure || !probe.matches(currentHost()))
                }
                if (reportFailure) {
                    directPreflight.releaseOpened()
                    val message = remoteFailureMessage(uuid, connectionFailed, justEnrolled)
                    if (onFailure != null) onFailure(message)
                    else showDirectRetry(
                        if (action.opensAppList) R.string.lan_direct_retry_open_list else R.string.lan_direct_retry_action,
                        message
                    ) { currentHost()?.let { openRemoteHost(it, action, directOnly = directOnly, justEnrolled = justEnrolled) } }
                }
            }
        }
        progress?.transferTo(attempt)
        resumableOpen = if (resumeAfterPause) computer else null
        remoteConnectJob = attempt
        attempt.start()
    }

    private suspend fun launchVerifiedDirectStream(
        computer: ComputerDetails,
        action: DirectHostAction,
        binder: ComputerManagerService.ComputerManagerBinder,
        markFailed: () -> Unit,
        isCurrent: () -> Boolean
    ) {
        val uuid = computer.uuid ?: return markFailed()
        val endpoint = RouteEndpoint.fromLegacy(computer.activeAddress) ?: return markFailed()
        val probe = binder.probeRoute(uuid, endpoint)
        if (!isCurrent()) return
        val snapshot = binder.getComputerSnapshot(uuid)
        val live = probe?.takeIf { it.isCurrentFor(snapshot) }?.computer
        if (live == null || !PairStatePreflight.hasTrustedPairState(live)) {
            return markFailed()
        }

        val runningGame = live.runningGameId
        val resume = action == DirectHostAction.RESUME
        if (resume && runningGame == 0) {
            showToast(getString(R.string.no_online_computer_with_running_game))
            return
        }
        val app = withContext(Dispatchers.IO) {
            if (runningGame != 0) resolveRunningApp(runningGame, uuid)
            else getDefaultQuickStartApp(live)
        }
        if (!isCurrent()) return
        if (LanDirectRuntime.activeAddress(computer) != computer.activeAddress) {
            return markFailed()
        }

        remoteConnectJob = null
        if (app == null) {
            showToast(getString(R.string.quick_start_load_app_list_first))
            openAppList(computer, newlyPaired = false, showHiddenGames = false, strictDirect = true)
        } else {
            val secondary = action == DirectHostAction.SECONDARY_SCREEN
            // Game checks serverinfo again before choosing between resume and launch.
            val intent = ServerHelper.createStartIntent(this, app, computer, binder,
                useVdd = true.takeIf { secondary }, forceResumeCurrentSession = resume, resumeIfRunning = !resume)
            if (!LanDirectRuntime.hasLaunchClaim(intent)) {
                return markFailed()
            }
            if (secondary) intent.putExtra(Game.EXTRA_SCREEN_COMBINATION_MODE, 4)
            startDirectChild(intent, computer)
        }
    }

    private fun setupGridColumnWidth(view: View) {
        if (view is GridView) {
            calculateDynamicColumnWidth(view)
        }
    }

    private fun setupHostActionSheet(listView: AbsListView) {
        listView.setOnItemLongClickListener { _, view, _, _ ->
            val uuid = view?.getTag(R.id.grid_text) as? String ?: return@setOnItemLongClickListener false
            val computer = findComputerByUuid(uuid) ?: return@setOnItemLongClickListener false
            showHostActionSheet(computer.details)
            true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupEmptyAreaLongPress(listView: AbsListView) {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                if (listView.pointToPosition(e.x.toInt(), e.y.toInt()) == AdapterView.INVALID_POSITION) {
                    saveImageWithPermissionCheck()
                }
            }
        })

        listView.setOnTouchListener { _, event ->
            if (listView.pointToPosition(event.x.toInt(), event.y.toInt()) == AdapterView.INVALID_POSITION) {
                detector.onTouchEvent(event)
            }
            false
        }
    }

    private fun calculateDynamicColumnWidth(gridView: GridView) {
        val density = resources.displayMetrics.density
        val screenWidth = resources.displayMetrics.widthPixels
        val availableWidth = screenWidth - gridView.paddingStart - gridView.paddingEnd
        val spacingPx = (15f * density).toInt()
        val minColumnPx = (180f * density).toInt()

        val numColumns = 1.coerceAtLeast((availableWidth + spacingPx) / (minColumnPx + spacingPx))
        val columnWidth = (availableWidth - (numColumns - 1) * spacingPx) / numColumns

        gridView.columnWidth = columnWidth
    }

    // Dialogs

    private fun showEasyTierControlDialog() {
        easyTierController?.showControlDialog()
    }

    // VPN Permission

    override fun requestVpnPermission() {
        val intent = VpnService.prepare(this)
        if (intent != null) {
            startActivityForResult(intent, VPN_PERMISSION_REQUEST_CODE)
        } else {
            onActivityResult(VPN_PERMISSION_REQUEST_CODE, RESULT_OK, null)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == INITIAL_APP_LIST_REQUEST_CODE) {
            super.onActivityResult(requestCode, resultCode, data)
            if (resultCode == AppView.RESULT_INITIAL_ROUTE_UNREACHABLE && data != null) {
                pendingAppListRouteFailure = data
                if (inForeground) startComputerUpdates()
            }
            return
        }
        // Handle ZXing scan result
        val scanResult = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (scanResult != null) {
            if (scanResult.contents != null) {
                handleQrPairResult(scanResult.contents.trim())
            }
            return
        }

        if (requestCode == ADD_COMPUTER_REQUEST_CODE) {
            if (resultCode == RESULT_OK) {
                pendingAddedComputerUuid = data?.getStringExtra(
                    AddComputerManually.EXTRA_ADDED_COMPUTER_UUID
                )
                showPendingAddedComputer()
            }
            return
        }

        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VPN_PERMISSION_REQUEST_CODE && easyTierController != null) {
            easyTierController?.handleVpnPermissionResult(resultCode)
        } else if (requestCode == UpdateManager.INSTALL_PERMISSION_REQUEST_CODE) {
            UpdateManager.onInstallPermissionResult(this)
        }
    }

    private fun showPendingAddedComputer() {
        val uuid = pendingAddedComputerUuid ?: return
        val details = managerBinder?.getComputerSnapshot(uuid) ?: return
        pendingAddedComputerUuid = null
        updateComputer(details)
    }

    // Utility

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // Inner Classes

    class ComputerObject(var details: ComputerDetails) {

        override fun toString(): String {
            return details.name!!
        }
    }
}
