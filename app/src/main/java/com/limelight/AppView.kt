@file:Suppress("DEPRECATION")
package com.limelight

import java.io.IOException
import java.io.StringReader
import java.security.cert.X509Certificate
import java.util.HashSet
import java.util.concurrent.ConcurrentHashMap

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

import org.xmlpull.v1.XmlPullParserException

import com.limelight.ui.ThemedComponentActivity
import com.limelight.binding.PlatformBinding
import com.limelight.computers.ComputerManagerService
import com.limelight.computers.InitialAppListRead
import com.limelight.computers.hasTrustedRouteState
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.computers.PairStatePreflight
import com.limelight.grid.AppGridAdapter
import com.limelight.grid.assets.CachedAppAssetLoader
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.NvHTTP.DisplayInfo
import com.limelight.nvstream.http.PairingManager
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.ui.AdapterFragment
import com.limelight.ui.AdapterFragmentCallbacks
import com.limelight.ui.AdapterRecyclerBridge
import com.limelight.ui.AppDisplayOption
import com.limelight.ui.AppScreenCombinationOption
import com.limelight.ui.AppSettingsPanel
import com.limelight.ui.FeatureGuideRegistry
import com.limelight.ui.LastSettingsPanel
import com.limelight.ui.ScreenCombinationModePickerView
import com.limelight.ui.ScreenCombinationModeSpan
import com.limelight.ui.SelectionIndicatorAnimator
import com.limelight.ui.TopPanelHandleController
import com.limelight.ui.VIRTUAL_DISPLAY_ID
import com.limelight.ui.ViewFeatureGuide
import com.limelight.ui.ViewFeatureGuideStep
import com.limelight.ui.screenCombinationModeIconRes
import com.limelight.utils.AppSettingsManager
import com.limelight.utils.LastSettingsSummary
import com.limelight.utils.AppActionSheet
import com.limelight.utils.AppBackgroundMode
import com.limelight.utils.BackgroundImageManager
import com.limelight.utils.BackgroundTitleColor
import com.limelight.utils.CacheHelper
import com.limelight.utils.HostCacheKey
import com.limelight.utils.Dialog
import com.limelight.utils.FrameMetricsLogger
import com.limelight.utils.ServerHelper
import com.limelight.utils.easytier.LanDirectConfig
import com.limelight.utils.easytier.LanDirectActivityRoute
import com.limelight.utils.easytier.LanDirectRuntime
import com.limelight.utils.easytier.LanEnrollmentClient
import com.limelight.utils.easytier.LanEnrollmentFlow
import com.limelight.utils.easytier.LanEnrollmentNetwork
import com.limelight.utils.easytier.LanEnrollmentStore
import com.limelight.utils.easytier.LanEnrolledHostRoute
import com.limelight.utils.ShortcutHelper
import com.limelight.utils.SoftBackgroundColorExtractor
import com.limelight.utils.SpinnerDialog
import com.limelight.utils.UiHelper
import com.limelight.utils.AppTheme

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.edit
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.view.isNotEmpty
import androidx.preference.PreferenceManager
import kotlin.math.ceil

internal fun shouldScheduleAppViewFeatureGuide(
    alreadyScheduled: Boolean,
    initialComputerStateLoaded: Boolean
): Boolean = !alreadyScheduled && initialComputerStateLoaded

internal fun shouldEnableAppViewResumeTitle(runningAppId: Int): Boolean = runningAppId != 0

internal fun resolveInitialAppFocusPosition(
    visibleAppIds: List<Int>,
    runningAppId: Int
): Int {
    if (visibleAppIds.isEmpty()) return -1
    if (runningAppId != 0) {
        val runningIndex = visibleAppIds.indexOf(runningAppId)
        if (runningIndex >= 0) return runningIndex
    }
    return 0
}

internal fun shouldAttemptInitialAppFocus(
    initialComputerStateLoaded: Boolean,
    freshHostStatusLoaded: Boolean,
    pendingInitialFocus: Boolean,
    hasUserMovedFocus: Boolean,
    visibleAppIds: List<Int>
): Boolean = initialComputerStateLoaded && freshHostStatusLoaded && pendingInitialFocus &&
    !hasUserMovedFocus && visibleAppIds.isNotEmpty()

internal fun isAppViewFocusNavigationKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_UP,
    KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_TAB -> true
    else -> false
}

internal fun restoreAppViewRoute(host: ComputerDetails, address: String?, port: Int, httpsPort: Int): HostRoute? {
    val explicit = address?.let { runCatching { RouteEndpoint(it, port) }.getOrNull() }
    val endpoint = explicit ?: host.preferredRoute ?: return null
    val known = host.knownRoutes().find { it.endpoint == endpoint } ?: HostRoute(endpoint)
    return if (explicit != null && httpsPort in 1..65535) known.copy(httpsPort = httpsPort) else known
}

internal fun authenticatedSessionRoute(host: ComputerDetails, selected: HostRoute): HostRoute {
    if (host.activeAddress != selected.endpoint.asTuple() || !host.hasTrustedRouteState(forPairing = false) ||
        host.httpsPort !in 1..65535 || selected.httpsPort == host.httpsPort) return selected
    return selected.copy(httpsPort = host.httpsPort)
}

internal fun ComputerDetails.allowsSessionRoute(route: HostRoute): Boolean =
    !(ipv6Disabled && ':' in route.endpoint.host) && knownRoutes().any { it.endpoint == route.endpoint }

internal fun ComputerDetails.refreshSessionGameFrom(details: ComputerDetails): Boolean {
    if (uuid == null || uuid != details.uuid || serverCert == null || serverCert != details.serverCert ||
        !details.hasTrustedRouteState(forPairing = false)) return false
    runningGameId = details.runningGameId
    return true
}

internal data class AppViewDisplayTarget(val endpoint: ComputerDetails.AddressTuple, val httpsPort: Int, val certificate: X509Certificate)

internal fun ComputerDetails.displayTarget(): AppViewDisplayTarget? {
    val address = activeAddress ?: return null
    val certificate = serverCert ?: return null
    return AppViewDisplayTarget(address, httpsPort, certificate)
}

internal class AppViewDisplayLookup(private val scope: CoroutineScope) {
    var target: AppViewDisplayTarget? = null
        private set
    private var job: Job? = null

    fun update(next: AppViewDisplayTarget?, fetch: suspend (AppViewDisplayTarget) -> NvHTTP.DisplayCatalog?,
               publish: (AppViewDisplayTarget, NvHTTP.DisplayCatalog) -> Unit) {
        if (next == target && (next == null || job != null)) return
        job?.cancel()
        target = next
        job = next?.let { requested ->
            scope.launch {
                val catalog = fetch(requested) ?: return@launch
                if (isActive && target == requested) publish(requested, catalog)
            }
        }
    }

    fun pause() {
        if (job?.isActive == true) {
            job?.cancel()
            job = null
        }
    }
}

internal fun restoredDisplaySelection(
    selectedId: Int?,
    previous: List<DisplayInfo>?,
    displays: List<DisplayInfo>,
    supportsVdd: Boolean
): Int? {
    if (selectedId == null) return null
    if (selectedId == VIRTUAL_DISPLAY_ID) return selectedId.takeIf { supportsVdd }
    val selected = previous?.getOrNull(selectedId) ?: return null
    return displays.indices.singleOrNull { index ->
        val display = displays[index]
        if (selected.guid.isNotBlank()) display.guid == selected.guid
        else selected.displayName.isNotBlank() && display.displayName == selected.displayName
    }
}

class AppView : ThemedComponentActivity(), AdapterFragmentCallbacks {
    private val directRoute by lazy { ViewModelProvider(this)[LanDirectActivityRoute::class.java] }

    private fun ownsDirectRoute(host: ComputerDetails, address: ComputerDetails.AddressTuple?): Boolean =
        directRoute.use?.let { LanDirectRuntime.isCurrent(it, host, address) } == true

    // 主线程作用域，用于收集 ComputerManagerService 的 Flow。
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lanEnrollment = LanEnrollmentFlow(this, uiScope) { inForeground }
    private var lanEnrollmentCertificate: X509Certificate? = null
    private var lanApprovalDismissed = false
    private var lanApprovalText: String? = null
    private var lanEnrollmentResult: Int? = null
    private var pollingCollectJob: Job? = null
    private var sessionReachabilityJob: Job? = null
    private var nextSessionCheckMs = 0L
    private var featureGuideScheduled = false
    private var initialComputerStateLoaded = false
    private var initialHostStatusPollBaselineMs: Long? = null
    private var hasFreshInitialHostStatus = false

    // ==================== 上下文菜单 ID ====================
    companion object {
        private const val START_OR_RESUME_ID = 1
        private const val QUIT_ID = 2
        private const val START_WITH_QUIT = 4
        private const val VIEW_DETAILS_ID = 5
        private const val CREATE_SHORTCUT_ID = 6
        private const val HIDE_APP_ID = 7
        private const val START_WITH_LAST_SETTINGS_ID = 8

        // ==================== Intent Extras & 偏好键 ====================
        const val HIDDEN_APPS_PREF_FILENAME = "HiddenApps"
        const val NAME_EXTRA = "Name"
        const val UUID_EXTRA = "UUID"
        const val NEW_PAIR_EXTRA = "NewPair"
        const val SHOW_HIDDEN_APPS_EXTRA = "ShowHiddenApps"
        const val SELECTED_ADDRESS_EXTRA = "SelectedAddress"
        const val SELECTED_PORT_EXTRA = "SelectedPort"
        const val SELECTED_HTTPS_PORT_EXTRA = "SelectedHttpsPort"
        const val STRICT_DIRECT_EXTRA = "StrictDirect"
        internal const val VERIFIED_LAN_NETWORK_EXTRA = "VerifiedLanNetwork"
        internal const val VERIFIED_LAN_CERT_EXTRA = "VerifiedLanCert"
        internal const val RETRY_INITIAL_ROUTE_EXTRA = "RetryInitialRoute"
        internal const val INITIAL_ROUTE_CERT_EXTRA = "InitialRouteCert"
        internal const val RESULT_INITIAL_ROUTE_UNREACHABLE = android.app.Activity.RESULT_FIRST_USER
        private const val INITIAL_APP_LIST_LOADED_STATE = "InitialAppListLoaded"

        // ==================== 布局常量 ====================
        private const val DEFAULT_VERTICAL_SPAN_COUNT = 2
        private const val DEFAULT_HORIZONTAL_SPAN_COUNT = 1
        private const val VERTICAL_SINGLE_ROW_THRESHOLD = 5
        private const val BACKGROUND_CHANGE_DELAY = 300 // ms
        private const val DISPLAY_CHECK_DELAY_MS = 800L
        private const val NOT_PAIRED_EXIT_CONFIRMATION_UPDATES = 2
        private const val SCREEN_COMBINATION_MODE_PREF_KEY = "list_screen_combination_mode"
        private const val TITLE_HOST_SCALE = 0.86f
        private const val MAX_INITIAL_FOCUS_RETRIES = 6
        private const val INITIAL_FOCUS_RETRY_DELAY_MS = 50L
    }

    // ==================== 核心数据 ====================
    private var appGridAdapter: AppGridAdapter? = null
    private lateinit var uuidString: String
    private var computer: ComputerDetails? = null
    private var sessionRoute: HostRoute? = null
    private lateinit var computerName: String
    private var lastRawApplist: String? = null
    private var hasUsableAppList = false
    private var initialAppListLoaded = false
    private var lastRunningAppId = 0
    private var notPairedExitUpdateCount = 0
    private var suspendGridUpdates = false
    private var inForeground = false
    private var showHiddenApps = false
    private val hiddenAppIds = HashSet<Int>()

    // ==================== 服务 & 工具 ====================
    private var managerBinder: ComputerManagerService.ComputerManagerBinder? = null
    private var poller: ComputerManagerService.ApplistPoller? = null
    private lateinit var shortcutHelper: ShortcutHelper
    private var blockingLoadSpinner: SpinnerDialog? = null

    // ==================== UI 组件 - 背景 ====================
    private var appBackgroundImageBlur: ImageView? = null
    private lateinit var appBackgroundImageClear: ImageView
    private var backgroundImageManager: BackgroundImageManager? = null
    private val backgroundChangeHandler = Handler(Looper.getMainLooper())
    private var backgroundChangeRunnable: Runnable? = null
    private val displayLookup = AppViewDisplayLookup(uiScope)
    private var appBackgroundMode by mutableStateOf(AppBackgroundMode.Artwork)
    private var activeBackgroundAppId: Int? = null
    private var activeBackgroundMode: AppBackgroundMode? = null
    private var backgroundRequestSerial = 0
    private val appSoftColorCache = ConcurrentHashMap<Int, Int>()

    // ==================== UI 组件 - 选中框 & 列表 ====================
    private var selectionAnimator: SelectionIndicatorAnimator? = null
    private var currentRecyclerView: RecyclerView? = null
    private var currentAdapterBridge: AdapterRecyclerBridge? = null
    private var pendingAdapterFragmentView: View? = null
    private var selectedPosition = -1
    private var selectedAppId = 0
    private var isFirstFocus = true
    private var pendingInitialAppFocus = true
    private var hasUserInteractedWithFocus = false
    private var focusInteractionGeneration = 0
    private var initialFocusRetryCount = 0
    private var pendingInitialFocusRunnable: Runnable? = null
    private var touchModeListenerRegistered = false
    private val touchModeChangeListener = ViewTreeObserver.OnTouchModeChangeListener { isInTouchMode ->
        if (!isInTouchMode) {
            // Delay focus assignment past ViewRootImpl.leaveTouchMode() so Android consumes the
            // touch-mode-exit navigation key instead of also moving right to the second item.
            scheduleInitialAppFocus()
        }
    }
    private var frameMetricsLogger: FrameMetricsLogger? = null

    // ==================== UI 组件 - 上一次设置 ====================
    private var appSettingsManager: AppSettingsManager? = null
    private var lastSettingsSummary by mutableStateOf<LastSettingsSummary?>(null)
    private var lastSettingsExpanded by mutableStateOf(false)
    private var reuseLastSettings by mutableStateOf(false)
    private lateinit var appViewTargetReminder: TextView

    // ==================== UI 组件 - 顶部下拉面板 & 显示器选择 ====================
    private lateinit var topPanelScrim: View
    private lateinit var topDropdownPanel: ComposeView
    private lateinit var topPanelHandleController: TopPanelHandleController
    private var isPanelOpen by mutableStateOf(false)
    private var displayOptions by mutableStateOf<List<AppDisplayOption>>(emptyList())
    private var selectedDisplayId by mutableStateOf<Int?>(null)
    private var screenCombinationOptions by mutableStateOf<List<AppScreenCombinationOption>>(emptyList())
    private lateinit var screenCombinationModeOverlay: FrameLayout
    private var selectedScreenCombinationMode by mutableStateOf(-1)
    private var currentModeNames: Array<String>? = null
    private var currentModeValues: Array<String>? = null
    private var availableDisplays: List<DisplayInfo>? = null
    private val topPanelBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closeTopPanel()
        }
    }
    private val screenCombinationBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            hideScreenCombinationModeView()
        }
    }

    // ==================== 服务连接 ====================

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, binder: IBinder) {
            val localBinder = binder as ComputerManagerService.ComputerManagerBinder

            uiScope.launch {
                var routeInvalid = false
                // Wait in IO to avoid stalling the UI
                val ready = withContext(Dispatchers.IO) {
                    localBinder.waitForReady()

                    val comp = localBinder.getComputerSnapshot(uuidString) ?: return@withContext false
                    val selectedAddress = intent.getStringExtra(SELECTED_ADDRESS_EXTRA)
                    val selectedPort = intent.getIntExtra(SELECTED_PORT_EXTRA, -1)
                    val selectedHttpsPort = intent.getIntExtra(SELECTED_HTTPS_PORT_EXTRA, 0)
                    sessionRoute = restoreAppViewRoute(comp, selectedAddress, selectedPort, selectedHttpsPort)
                    val invalidDirect = intent.getBooleanExtra(STRICT_DIRECT_EXTRA, false) &&
                        !ownsDirectRoute(comp, initialEndpoint()?.asTuple())
                    routeInvalid = invalidDirect || !isSelectedLanCurrent(comp, sessionRoute)
                    if (routeInvalid) return@withContext false
                    computer = sessionRoute?.let(comp::forRoute) ?: ComputerDetails(comp)

                    shortcutHelper.createAppViewShortcut(computer!!, true, intent.getBooleanExtra(NEW_PAIR_EXTRA, false))
                    shortcutHelper.reportComputerShortcutUsed(computer!!)

                    try {
                        appGridAdapter = AppGridAdapter(this@AppView,
                                PreferenceConfiguration.readPreferences(this@AppView),
                                computer!!, localBinder.getUniqueId(),
                                showHiddenApps)
                    } catch (e: Exception) {
                        e.printStackTrace()
                        return@withContext false
                    }

                    appGridAdapter?.updateHiddenApps(hiddenAppIds, true)
                    managerBinder = localBinder
                    localBinder.setForegroundComputer(uuidString)
                    true
                }

                if (!ready) {
                    if (!routeInvalid || !finishInitialRouteFailure(localBinder.getComputerSnapshot(uuidString), initialEndpoint())) {
                        finish()
                    }
                    return@launch
                }

                if (isFinishing || isChangingConfigurations) return@launch

                val snapshotRunningGameId = computer?.runningGameId ?: 0
                if (snapshotRunningGameId != 0 && lastRunningAppId == 0) {
                    lastRunningAppId = snapshotRunningGameId
                    refreshTitle()
                }

                populateAppGridWithCache()
                startComputerUpdates()
                scheduleDisplayCheck()

                pendingAdapterFragmentView?.let { pendingView ->
                    pendingAdapterFragmentView = null
                    receiveAdapterView(pendingView)
                }

                try {
                    if (fragmentManager.findFragmentById(R.id.appFragmentContainer) == null) {
                        fragmentManager.beginTransaction()
                                .replace(R.id.appFragmentContainer, AdapterFragment())
                                .commitAllowingStateLoss()
                    }
                } catch (e: IllegalStateException) {
                    e.printStackTrace()
                }
            }
        }

        override fun onServiceDisconnected(className: ComponentName) {
            cancelSessionCheck()
            poller?.stop()
            poller = null
            managerBinder = null
            scheduleDisplayCheck()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyTitleTextResources()
        refreshTitle()
        findViewById<View>(R.id.appListText).post { refreshTitleColor() }

        // If appGridAdapter is initialized, let it know about the configuration change.
        // If not, it will pick it up when it initializes.
        if (appGridAdapter != null) {
            // Update the app grid adapter to create grid items with the correct layout
            appGridAdapter?.updateLayoutWithPreferences(this, PreferenceConfiguration.readPreferences(this))

            val restoreGridFocus = currentRecyclerView?.hasFocus() == true
            val expectedFocusGeneration = focusInteractionGeneration
            try {
                // Reinflate the app grid itself to pick up the layout change
                fragmentManager.beginTransaction()
                        .replace(R.id.appFragmentContainer, AdapterFragment())
                        .commitAllowingStateLoss()

                // 延迟检查布局，等待Fragment重新创建完成
                Handler(Looper.getMainLooper()).postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    currentRecyclerView?.let { rv ->
                        checkAndUpdateLayout(rv)
                        if (restoreGridFocus &&
                                focusInteractionGeneration == expectedFocusGeneration &&
                                selectedPosition >= 0 &&
                                !rv.hasFocus()) {
                            focusSelectedApp()
                        }
                    }
                }, 100)
            } catch (e: IllegalStateException) {
                e.printStackTrace()
            }
        }
    }

    // ==================== 计算机轮询管理 ====================

    private fun startComputerUpdates() {
        // Don't start polling if we're not bound or in the foreground
        val binder = managerBinder ?: return
        if (!inForeground) return
        // The service emits its stored snapshot before the first fresh host poll.
        val initialPollBaselineMs = initialHostStatusPollBaselineMs
            ?: binder.getLastSuccessfulPollMs(uuidString).also { initialHostStatusPollBaselineMs = it }

        pollingCollectJob?.cancel()
        pollingCollectJob = uiScope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (intent.getBooleanExtra(STRICT_DIRECT_EXTRA, false)) {
                val use = directRoute.use
                val ready = use != null && withContext(Dispatchers.IO) {
                    LanDirectRuntime.verifyUse(applicationContext, use)
                }
                if (!ready) {
                    if (!finishInitialRouteFailure(binder.getComputerSnapshot(uuidString), sessionRoute?.endpoint)) {
                        finishDisconnected()
                    }
                    return@launch
                }
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                binder.computerUpdates
                    .filter { !suspendGridUpdates }
                    .filter { it.uuid.equals(uuidString, ignoreCase = true) }
                    .collect {
                        if (!hasFreshInitialHostStatus &&
                            binder.getLastSuccessfulPollMs(uuidString) > initialPollBaselineMs) {
                            hasFreshInitialHostStatus = true
                        }
                        val snapshot = binder.getComputerSnapshot(uuidString)
                        if (snapshot == null) finishDisconnected() else handleComputerUpdate(snapshot)
                    }
            }
            binder.startPolling()
            binder.getComputerSnapshot(uuidString)?.let { prepareAppListPoller(it, resume = true) }
        }
    }

    private fun isSelectedLanCurrent(details: ComputerDetails, route: HostRoute?): Boolean {
        if (!intent.hasExtra(VERIFIED_LAN_NETWORK_EXTRA)) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val endpoint = route?.endpoint ?: return false
        val certificate = intent.getByteArrayExtra(VERIFIED_LAN_CERT_EXTRA) ?: return false
        if (endpoint.host != intent.getStringExtra(SELECTED_ADDRESS_EXTRA) ||
            endpoint.httpPort != intent.getIntExtra(SELECTED_PORT_EXTRA, 0) ||
            route.httpsPort != intent.getIntExtra(SELECTED_HTTPS_PORT_EXTRA, 0)) return false
        return try {
            details.serverCert?.encoded?.contentEquals(certificate) == true &&
                LanEnrollmentNetwork.routeNetwork(this, endpoint.host).networkHandle ==
                intent.getLongExtra(VERIFIED_LAN_NETWORK_EXTRA, 0)
        } catch (_: Exception) {
            false
        }
    }

    private fun prepareAppListPoller(details: ComputerDetails, resume: Boolean = false): Boolean {
        val route = sessionRoute
        val invalidDirect = intent.getBooleanExtra(STRICT_DIRECT_EXTRA, false) &&
            !ownsDirectRoute(details, route?.endpoint?.asTuple())
        if (!isSelectedLanCurrent(details, route) || invalidDirect ||
            (route != null && !details.allowsSessionRoute(route))) {
            if (!finishInitialRouteFailure(details, route?.endpoint)) finishDisconnected()
            return false
        }
        if (computer?.serverCert != details.serverCert) {
            cancelSessionCheck()
            // Keep the selected endpoint, taking its port and session state from the restored identity.
            sessionRoute = route?.let { selected -> details.knownRoutes().first { it.endpoint == selected.endpoint } }
            val replacement = sessionRoute?.let(details::forRoute) ?: details
            useSession(replacement)
            lastRawApplist = null
            hasUsableAppList = false
            updateUiWithAppList(emptyList())
        }
        val previous = poller
        poller = managerBinder?.getAppListPoller(details, sessionRoute, previous)
        if (resume || poller !== previous) poller?.let(::startAppListPolling)
        if (poller != null) beginLanEnrollment(details, route)
        return poller != null
    }

    private fun beginLanEnrollment(details: ComputerDetails, route: HostRoute?) {
        val certificate = details.serverCert ?: return
        if (!inForeground || lanEnrollmentCertificate != null || !LanDirectRuntime.isFeatureEnabled() ||
            details.pairState == PairingManager.PairState.NOT_PAIRED || intent.getBooleanExtra(STRICT_DIRECT_EXTRA, false)) return
        lanEnrollmentCertificate = certificate
        if (intent.getBooleanExtra(NEW_PAIR_EXTRA, false)) {
            observeFreshLanEnrollment(details, certificate)
            return
        }
        val target = route?.let(details::forRoute) ?: details
        var wasEnrolled: Boolean? = null
        lanEnrollment.start(uuidString, certificate, onApproval = ::showLanApproval, onActivation = { message ->
            if (managerBinder?.getComputerSnapshot(uuidString)?.serverCert == certificate &&
                (message == R.string.lan_enrollment_expired ||
                    (message == R.string.lan_pair_direct_ready && wasEnrolled == false))) {
                showLanEnrollmentResult(message)
            }
        }) {
            if (wasEnrolled == null) wasEnrolled = LanEnrolledHostRoute.hasEnrollment(applicationContext, target)
            LanEnrollmentClient.enrollPairedHost(applicationContext, target,
                PlatformBinding.getCryptoProvider(applicationContext))
        }
    }

    private fun observeFreshLanEnrollment(details: ComputerDetails, certificate: X509Certificate) {
        // PcView owns the PIN enrollment. Saved grants survive process-local revisions.
        uiScope.launch {
            val pending = launch {
                lanEnrollment.approvalUpdates(uuidString, certificate).collect(::showLanApprovalMessage)
            }
            try {
                LanEnrollmentStore.activeRevisions.map { it[uuidString] }.distinctUntilChanged().first {
                    withContext(Dispatchers.IO) {
                        LanEnrolledHostRoute.hasEnrollment(applicationContext, details)
                    }
                }
                if (managerBinder?.getComputerSnapshot(uuidString)?.serverCert == certificate) {
                    showLanEnrollmentResult(R.string.lan_pair_direct_ready)
                }
            } finally {
                pending.cancel()
            }
        }
    }

    private fun showLanEnrollmentResult(message: Int) {
        lanEnrollmentResult = message
        lanApprovalDismissed = false
        showLanApproval(null)
    }

    private fun showLanApproval(code: String?) {
        showLanApprovalMessage(code?.let { getString(R.string.lan_enrollment_approval, it) })
    }

    private fun showLanApprovalMessage(message: String?) {
        lanApprovalText = message
        renderLanEnrollmentNotice()
    }

    private fun renderLanEnrollmentNotice() {
        val banner = findViewById<View>(R.id.lanApprovalNotice)
        val message = lanApprovalText ?: lanEnrollmentResult?.let { getString(it) }
        if (message == null || lanApprovalDismissed || !inForeground ||
            lanEnrollmentCertificate != computer?.serverCert) {
            banner.visibility = View.GONE
            return
        }
        findViewById<TextView>(R.id.lanApprovalMessage).text = message
        banner.visibility = View.VISIBLE
    }

    private fun handleComputerUpdate(details: ComputerDetails) {
        if (!prepareAppListPoller(details)) return
        val route = sessionRoute
        val offline = details.state == ComputerDetails.State.OFFLINE
        val verifiedLan = intent.hasExtra(VERIFIED_LAN_NETWORK_EXTRA)
        val differentRoute = verifiedLan && route != null &&
            (details.activeAddress != route.endpoint.asTuple() || details.httpsPort != route.httpsPort)
        if (offline || differentRoute) {
            if (route == null) {
                finishDisconnected()
            } else {
                // The app-list reply uses the selected route even when background discovery does not.
                val session = computer ?: details.forRoute(route)
                details.rawAppList?.let { session.rawAppList = it }
                val currentGame = differentRoute && session.refreshSessionGameFrom(details)
                displayAppListUpdate(session)
                if (offline || (differentRoute && !currentGame)) confirmSessionReachability(route)
            }
            return
        }
        if (shouldExitForNotPaired(details)) {
            shortcutHelper.disableComputerShortcut(details,
                    resources.getString(R.string.scut_not_paired))
            Toast.makeText(this, resources.getText(R.string.scut_not_paired), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        if (route != null && !verifiedLan) {
            val fresh = authenticatedSessionRoute(details, route)
            val reported = details.savedRoutes.find { it.endpoint == route.endpoint }
            if (fresh.httpsPort != route.httpsPort) {
                cancelSessionCheck()
                updateSessionRoute(fresh, details)
            } else if (details.activeAddress != route.endpoint.asTuple() &&
                reported != null && reported.httpsPort in 1..65535 && reported.httpsPort != route.httpsPort) {
                // The first response can be from another endpoint. Verify this one's changed port before using it.
                confirmSessionReachability(route)
            } else {
                cancelSessionCheck()
            }
        }
        val session = sessionRoute?.let(details::forRoute) ?: ComputerDetails(details)
        useSession(session)
        displayAppListUpdate(session)
    }

    private fun confirmSessionReachability(route: HostRoute) {
        val binder = managerBinder ?: return
        if (!inForeground || sessionReachabilityJob?.isActive == true ||
                SystemClock.elapsedRealtime() < nextSessionCheckMs) return

        val expectedCertificate = computer?.serverCert
        val check = uiScope.launch(start = CoroutineStart.LAZY) {
            try {
                nextSessionCheckMs = SystemClock.elapsedRealtime() + 10_000L
                val result = binder.probeRoute(uuidString, route.endpoint)
                if (!inForeground || isFinishing || isDestroyed || managerBinder !== binder ||
                        sessionRoute?.endpoint != route.endpoint) return@launch
                val latest = binder.getComputerSnapshot(uuidString)
                if (latest == null || !latest.allowsSessionRoute(route)) {
                    finishDisconnected()
                    return@launch
                }
                // A network or pairing change may invalidate the inspection before it can return a result.
                if (result == null || latest.serverCert != expectedCertificate || !result.isCurrentFor(latest)) return@launch
                val verified = result.computer
                if (verified == null) {
                    if (latest.state == ComputerDetails.State.OFFLINE) finishDisconnected()
                    return@launch
                }
                if (!isSelectedLanCurrent(verified, result.route)) return@launch
                verified.rawAppList = latest.rawAppList ?: computer?.rawAppList
                useSession(verified)
                updateSessionRoute(result.route, verified)
                displayAppListUpdate(verified)
            } finally {
                if (sessionReachabilityJob === coroutineContext[Job]) sessionReachabilityJob = null
            }
        }
        sessionReachabilityJob = check
        check.start()
    }

    private fun updateSessionRoute(route: HostRoute, host: ComputerDetails) {
        val portChanged = sessionRoute?.httpsPort != route.httpsPort
        sessionRoute = route
        if (portChanged) {
            poller = managerBinder?.getAppListPoller(host, route, poller)
            poller?.let(::startAppListPolling)
        }
    }

    private fun startAppListPolling(current: ComputerManagerService.ApplistPoller) {
        if (!intent.hasExtra(RETRY_INITIAL_ROUTE_EXTRA) || initialAppListLoaded) {
            current.start()
            return
        }
        current.start { result ->
            uiScope.launch { handleInitialAppListRead(current, result) }
        }
    }

    private fun handleInitialAppListRead(current: ComputerManagerService.ApplistPoller, result: InitialAppListRead) {
        if (isFinishing || isDestroyed) return
        when (result) {
            is InitialAppListRead.Loaded -> {
                // A port refresh can replace the poller after it has published a valid list.
                val host = managerBinder?.getComputerSnapshot(uuidString) ?: return
                if (host.serverCert == result.certificate && host.pairState != PairingManager.PairState.NOT_PAIRED) {
                    initialAppListLoaded = true
                }
            }
            InitialAppListRead.TransportFailed -> if (poller === current) {
                finishInitialRouteFailure(managerBinder?.getComputerSnapshot(uuidString), sessionRoute?.endpoint)
            }
        }
    }

    private fun initialEndpoint(): RouteEndpoint? = intent.getStringExtra(SELECTED_ADDRESS_EXTRA)?.let {
        RouteEndpoint.fromLegacy(ComputerDetails.AddressTuple(it, intent.getIntExtra(SELECTED_PORT_EXTRA, 0)))
    }

    private fun finishInitialRouteFailure(host: ComputerDetails?, endpoint: RouteEndpoint?): Boolean {
        if (!inForeground || isFinishing || isDestroyed || initialAppListLoaded || endpoint == null ||
            host == null || host.preferredRoute != null || host.pairState == PairingManager.PairState.NOT_PAIRED ||
            !intent.hasExtra(RETRY_INITIAL_ROUTE_EXTRA)) return false
        val certificate = intent.getByteArrayExtra(INITIAL_ROUTE_CERT_EXTRA) ?: return false
        if (host.serverCert?.encoded?.contentEquals(certificate) != true) return false
        if (intent.getBooleanExtra(RETRY_INITIAL_ROUTE_EXTRA, false)) {
            setResult(RESULT_INITIAL_ROUTE_UNREACHABLE, Intent()
                .putExtra(UUID_EXTRA, uuidString)
                .putExtra(INITIAL_ROUTE_CERT_EXTRA, certificate)
                .putExtra(SELECTED_ADDRESS_EXTRA, endpoint.host)
                .putExtra(SELECTED_PORT_EXTRA, endpoint.httpPort)
                .putExtra(STRICT_DIRECT_EXTRA, intent.getBooleanExtra(STRICT_DIRECT_EXTRA, false))
                .putExtra(SHOW_HIDDEN_APPS_EXTRA, showHiddenApps))
            finish()
        } else finishDisconnected()
        return true
    }

    private fun useSession(session: ComputerDetails) {
        val certificateChanged = computer?.serverCert != session.serverCert
        computer = session
        if (certificateChanged) {
            lanApprovalText = null
            lanEnrollmentResult = null
            renderLanEnrollmentNotice()
        }
        appGridAdapter?.updateSessionComputer(session)
        scheduleDisplayCheck()
    }

    private fun cancelSessionCheck() {
        sessionReachabilityJob?.cancel()
        sessionReachabilityJob = null
        nextSessionCheckMs = 0L
    }

    private fun finishDisconnected() {
        if (isFinishing || isDestroyed) return
        Toast.makeText(this, resources.getText(R.string.lost_connection), Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun displayAppListUpdate(details: ComputerDetails) {
        // Reuse the last successfully parsed list when this update has no new payload.
        if (details.rawAppList == null || details.rawAppList == lastRawApplist) {
            if (!hasUsableAppList) return

            if (details.runningGameId != lastRunningAppId) {
                lastRunningAppId = details.runningGameId
                updateUiWithServerinfo(details)
            }
            initialComputerStateLoaded = true
            maybeShowAppViewFeatureGuide()
            scheduleInitialAppFocus()
            return
        }

        try {
            val parsedAppList = NvHTTP.getAppListByReader(StringReader(details.rawAppList))
            lastRunningAppId = details.runningGameId
            updateUiWithAppList(parsedAppList)

            lastRawApplist = details.rawAppList
            hasUsableAppList = true
            initialComputerStateLoaded = true
            updateUiWithServerinfo(details)

            if (blockingLoadSpinner != null) {
                blockingLoadSpinner?.dismiss()
                blockingLoadSpinner = null
            }
            scheduleInitialAppFocus()
            maybeShowAppViewFeatureGuide()
        } catch (e: XmlPullParserException) {
            e.printStackTrace()
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }

    private fun shouldExitForNotPaired(details: ComputerDetails): Boolean {
        if (details.state != ComputerDetails.State.ONLINE ||
            details.pairState == PairingManager.PairState.PAIRED
        ) {
            notPairedExitUpdateCount = 0
            return false
        }

        notPairedExitUpdateCount++
        if (notPairedExitUpdateCount < NOT_PAIRED_EXIT_CONFIRMATION_UPDATES) {
            LimeLog.warning(
                "AppView: deferring NOT_PAIRED update for ${details.name ?: details.uuid} " +
                        "($notPairedExitUpdateCount/$NOT_PAIRED_EXIT_CONFIRMATION_UPDATES)"
            )
            return false
        }

        return true
    }

    private fun stopComputerUpdates() {
        cancelSessionCheck()
        poller?.stop()

        pollingCollectJob?.cancel()
        pollingCollectJob = null
        managerBinder?.stopPolling()

        appGridAdapter?.cancelQueuedOperations()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initialAppListLoaded = savedInstanceState?.getBoolean(INITIAL_APP_LIST_LOADED_STATE) == true

        if (intent.getBooleanExtra(STRICT_DIRECT_EXTRA, false)) {
            directRoute.claim(intent, intent.getStringExtra(UUID_EXTRA),
                intent.getStringExtra(SELECTED_ADDRESS_EXTRA), intent.getIntExtra(SELECTED_PORT_EXTRA, 0))
        }

        // Assume we're in the foreground when created to avoid a race
        // between binding to CMS and onResume()
        inForeground = true

        shortcutHelper = ShortcutHelper(this)

        UiHelper.setLocale(this)

        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)

        setContentView(R.layout.activity_app_view)
        findViewById<View>(R.id.lanApprovalDismiss).setOnClickListener {
            lanApprovalDismissed = true
            renderLanEnrollmentNotice()
        }

        // Initialize background image views
        appBackgroundImageBlur = findViewById(R.id.appBackgroundImageBlur)
        appBackgroundImageClear = findViewById(R.id.appBackgroundImageClear)
        // 竖屏：仅保留模糊层铺满屏幕（blur 图本身经 RenderEffect / StackBlur 处理后已是装饰性背景）
        // 横屏：保留双层（模糊+清晰）原视觉
        val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        backgroundImageManager = BackgroundImageManager(
            this,
            appBackgroundImageBlur!!,
            appBackgroundImageClear,
            artworkBlurOnly = isPortrait,
            onBackgroundApplied = { refreshTitleColor() }
        )

        // Initialize app settings manager and UI components
        appSettingsManager = AppSettingsManager(this)
        findViewById<ComposeView>(R.id.lastSettingsInfo).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                lastSettingsSummary?.let { summary ->
                    LastSettingsPanel(
                        summary = summary,
                        expanded = lastSettingsExpanded,
                        reuse = reuseLastSettings,
                        onToggleDetails = { lastSettingsExpanded = !lastSettingsExpanded },
                        onReuseChanged = { enabled ->
                            reuseLastSettings = enabled
                            appSettingsManager?.setUseLastSettingsEnabled(enabled)
                        },
                        onReturnToApp = ::focusSelectedApp
                    )
                }
            }
        }
        appViewTargetReminder = findViewById(R.id.appViewTargetReminder)

        // Initialize top dropdown panel
        topPanelScrim = findViewById(R.id.topPanelScrim)
        topPanelScrim.setOnClickListener {
            closeTopPanel()
        }
        topDropdownPanel = findViewById(R.id.topDropdownPanel)
        appBackgroundMode = readAppBackgroundMode()

        // Initialize display selection UI components
        screenCombinationModeOverlay = findViewById(R.id.screenCombinationModeOverlay)
        onBackPressedDispatcher.addCallback(this, topPanelBackCallback)
        onBackPressedDispatcher.addCallback(this, screenCombinationBackCallback)
        topDropdownPanel.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        topDropdownPanel.setContent {
            AppSettingsPanel(
                isOpen = isPanelOpen,
                backgroundMode = appBackgroundMode,
                screenCombinationOptions = screenCombinationOptions,
                selectedScreenCombinationMode = selectedScreenCombinationMode,
                displayOptions = displayOptions,
                selectedDisplayId = selectedDisplayId,
                onOpenSettings = { openStreamSettings() },
                onBackgroundModeSelected = { selectAppBackgroundMode(it) },
                onScreenCombinationClick = { showScreenCombinationModeView() },
                onScreenCombinationSelected = { selectScreenCombinationMode(it) },
                onDisplaySelected = {
                    selectedDisplayId = it
                    updateAppViewTargetReminder()
                },
                onClearDisplaySelection = { clearDisplaySelection() }
            )
        }
        refreshScreenCombinationModeFromPreferences()

        // Initialize selection indicator animator
        val selectionIndicator = findViewById<View>(R.id.selectionIndicator)
        selectionAnimator = SelectionIndicatorAnimator(
                selectionIndicator,
                null, // RecyclerView will be set later
                null, // Adapter will be set later
                findViewById(R.id.appCatalogFrame)
        )
        selectionAnimator?.setPositionProvider { selectedPosition }

        // Allow floating expanded PiP overlays while browsing apps
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setShouldDockBigOverlays(false)
        }

        UiHelper.notifyNewRootView(this)

        showHiddenApps = intent.getBooleanExtra(SHOW_HIDDEN_APPS_EXTRA, false)
        uuidString = intent.getStringExtra(UUID_EXTRA) ?: ""

        val hiddenAppsPrefs = getSharedPreferences(HIDDEN_APPS_PREF_FILENAME, MODE_PRIVATE)
        for (hiddenAppIdStr in (hiddenAppsPrefs.getStringSet(uuidString, HashSet()) ?: emptySet())) {
            hiddenAppIds.add(hiddenAppIdStr.toInt())
        }

        computerName = intent.getStringExtra(NAME_EXTRA) ?: ""

        val label = findViewById<TextView>(R.id.appListText)
        label.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refreshTitleColor() }
        applyTitleTextResources()
        title = computerName
        refreshTitle()
        // 点击标题恢复串流
        label.setOnClickListener {
            markUserInteractedWithFocus()
            LimeLog.info("Title clicked, lastRunningAppId=$lastRunningAppId")
            if (lastRunningAppId != 0 && appGridAdapter != null) {
                for (i in 0 until (appGridAdapter?.count ?: 0)) {
                    val app = appGridAdapter?.getItem(i) as AppObject
                    if (app.app.appId == lastRunningAppId) {
                            startStreamWithLastSettingsIfEnabled(app, forceResumeCurrentSession = true)
                        break
                    }
                }
            }
        }
        label.setOnKeyListener { _, keyCode, event ->
            when (keyCode) {
                KeyEvent.KEYCODE_BUTTON_A -> {
                    if (event.action == KeyEvent.ACTION_UP) label.performClick()
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        markUserInteractedWithFocus()
                        findViewById<View>(R.id.topPanelToggle).requestFocus()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) markUserInteractedWithFocus()
                    if (!hasAppsForControllerFocus()) return@setOnKeyListener false
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        focusSelectedApp()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_TAB -> {
                    if (event.action == KeyEvent.ACTION_DOWN) markUserInteractedWithFocus()
                    false
                }
                else -> false
            }
        }
        updateResumeTitleInteractivity(label)

        // Setup top panel toggle handle
        val topPanelToggle = findViewById<TextView>(R.id.topPanelToggle)
        topPanelToggle.contentDescription = getString(R.string.appview_quick_settings_title)
        topPanelHandleController = TopPanelHandleController(topPanelToggle)
        AppTheme.observeAccent(this, this) { topPanelHandleController.refreshAccentColor() }
        topPanelToggle.setOnClickListener {
            markUserInteractedWithFocus()
            toggleTopPanel()
        }
        topPanelToggle.setOnKeyListener { _, keyCode, event ->
            when (keyCode) {
                KeyEvent.KEYCODE_BUTTON_A -> {
                    if (event.action == KeyEvent.ACTION_UP) topPanelToggle.performClick()
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) markUserInteractedWithFocus()
                    if (!hasAppsForControllerFocus()) return@setOnKeyListener false
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        focusSelectedApp()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val resumeTitle = findViewById<View>(R.id.appListText)
                    if (event.action == KeyEvent.ACTION_DOWN) markUserInteractedWithFocus()
                    if (!resumeTitle.isFocusable) return@setOnKeyListener false
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        resumeTitle.requestFocus()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_TAB -> {
                    if (event.action == KeyEvent.ACTION_DOWN) markUserInteractedWithFocus()
                    false
                }
                else -> false
            }
        }

        // 动态设置手柄 margin 使其精确贴合状态栏底部
        topPanelToggle.setOnApplyWindowInsetsListener { v, insets ->
            val statusBarHeight = insets.systemWindowInsetTop
            val params = v.layoutParams as android.widget.RelativeLayout.LayoutParams
            params.topMargin = statusBarHeight
            v.layoutParams = params
            applyHeaderSafeArea(WindowInsetsCompat.toWindowInsetsCompat(insets, v))
            insets
        }

        // Bind to the computer manager service
        window.decorView.viewTreeObserver.addOnTouchModeChangeListener(touchModeChangeListener)
        touchModeListenerRegistered = true

        bindService(Intent(this, ComputerManagerService::class.java), serviceConnection,
            BIND_AUTO_CREATE
        )

    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            scheduleInitialAppFocus()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(INITIAL_APP_LIST_LOADED_STATE, initialAppListLoaded)
    }

    private fun openStreamSettings() {
        closeTopPanel()
        startActivity(Intent(this, com.limelight.preferences.StreamSettings::class.java))
    }

    // ==================== UI 更新 ====================

    private fun updateHiddenApps(hideImmediately: Boolean) {
        val hiddenAppIdStringSet = HashSet<String>()

        for (hiddenAppId in hiddenAppIds) {
            hiddenAppIdStringSet.add(hiddenAppId.toString())
        }

        getSharedPreferences(HIDDEN_APPS_PREF_FILENAME, MODE_PRIVATE)
                .edit {
                    putStringSet(uuidString, hiddenAppIdStringSet)
                }

        appGridAdapter?.updateHiddenApps(hiddenAppIds, hideImmediately)
    }

    /**
     * 从当前选中项和运行状态刷新标题。
     */
    private fun refreshTitle() {
        if (!::computerName.isInitialized) return

        // 找到当前选中的应用名，或运行中的应用名
        var appName: String? = null
        if (selectedPosition >= 0 && appGridAdapter != null && selectedPosition < (appGridAdapter?.count ?: 0)) {
            val app = appGridAdapter?.getItem(selectedPosition) as AppObject
            appName = app.app.appName
        } else if (lastRunningAppId != 0 && appGridAdapter != null) {
            // 没有选中项时，尝试显示运行中应用的名称
            for (i in 0 until (appGridAdapter?.count ?: 0)) {
                val app = appGridAdapter?.getItem(i) as AppObject
                if (app.app.appId == lastRunningAppId) {
                    appName = app.app.appName
                    break
                }
            }
        }
        updateTitle(appName)
    }

    @SuppressLint("SetTextI18n")
    private fun updateTitle(appName: String?) {
        val label = findViewById<TextView>(R.id.appListText)
        val hasRunningApp = lastRunningAppId != 0
        val arrow = if (hasRunningApp) " ▸" else ""
        updateResumeTitleInteractivity(label)

        val mode = selectedScreenCombinationMode.takeIf { it != -1 }
        val icon = mode?.let { screenCombinationModeIconRes(it) }?.let { getDrawable(it)?.mutate() }
        val prefix = if (icon != null) "\uFFFC\u00A0" else ""
        val separator = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "  "
        } else {
            "\n"
        }
        val appTitle = if (appName.isNullOrEmpty()) "" else "$separator$appName"
        val text = "$prefix$computerName$appTitle$arrow"
        val spannableString = SpannableString(text)

        // Keep the host identity and its mode icon quieter than the selected app name.
        // Applying the same metric span to both gives the replacement span the same
        // scaled paint and therefore keeps its visible artwork on the host baseline.
        if (computerName.isNotEmpty()) {
            val hostStart = prefix.length
            spannableString.setSpan(
                    RelativeSizeSpan(TITLE_HOST_SCALE),
                    hostStart,
                    hostStart + computerName.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        if (appTitle.isNotEmpty()) {
            val appNameStart = prefix.length + computerName.length + separator.length
            spannableString.setSpan(
                    TypefaceSpan("sans-serif"),
                    appNameStart,
                    appNameStart + appName.orEmpty().length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            spannableString.setSpan(
                    StyleSpan(Typeface.BOLD),
                    appNameStart,
                    appNameStart + appName.orEmpty().length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        if (icon != null) {
            spannableString.setSpan(
                    RelativeSizeSpan(TITLE_HOST_SCALE),
                    0,
                    prefix.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            spannableString.setSpan(ScreenCombinationModeSpan(icon, computerName), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        label.text = spannableString
        val modeLabel = mode?.let { value ->
            screenCombinationOptions.firstOrNull { it.value == value }?.label
        }
        label.contentDescription = listOfNotNull(modeLabel, text.removePrefix(prefix)).joinToString(", ")
    }

    private fun refreshTitleColor() {
        if (isFinishing || isDestroyed) return
        val label = findViewById<TextView>(R.id.appListText)
        val color = BackgroundTitleColor.sample(
            label,
            listOfNotNull(appBackgroundImageBlur, appBackgroundImageClear),
            ContextCompat.getColor(this, R.color.advance_setting_background)
        )
        label.setTextColor(color)
        ViewCompat.setBackgroundTintList(label, ColorStateList.valueOf(color))
    }

    private fun applyHeaderSafeArea(insets: WindowInsetsCompat?) {
        val systemBars = insets?.getInsets(WindowInsetsCompat.Type.systemBars())
        val displayCutout = insets?.getInsets(WindowInsetsCompat.Type.displayCutout())
        val safeLeft = maxOf(systemBars?.left ?: 0, displayCutout?.left ?: 0)
        val safeRight = maxOf(systemBars?.right ?: 0, displayCutout?.right ?: 0)
        val header = findViewById<View>(R.id.appContentColumn)
        val baseMargin = resources.getDimensionPixelSize(R.dimen.appview_content_margin)
        val isRtl = header.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val startMargin = baseMargin + if (isRtl) safeRight else safeLeft
        val endMargin = baseMargin + if (isRtl) safeLeft else safeRight
        val headerParams = header.layoutParams as RelativeLayout.LayoutParams
        if (headerParams.marginStart != startMargin || headerParams.marginEnd != endMargin) {
            headerParams.marginStart = startMargin
            headerParams.marginEnd = endMargin
            header.layoutParams = headerParams
        }

        val leadingSpace = findViewById<View>(R.id.appHeaderLeadingSpace)
        val spaceParams = leadingSpace.layoutParams as LinearLayout.LayoutParams
        val spaceWeight = resources.getInteger(R.integer.appview_header_spacer_weight).toFloat()
        // Compensate for side insets so the weighted header still clears the centered panel handle.
        val spaceWidth = resources.getDimensionPixelSize(R.dimen.appview_header_spacer_width) +
                if (spaceWeight > 0f) safeLeft + safeRight else 0
        if (spaceParams.width != spaceWidth || spaceParams.weight != spaceWeight) {
            spaceParams.width = spaceWidth
            spaceParams.weight = spaceWeight
            leadingSpace.layoutParams = spaceParams
        }
    }

    /** Apply header resources when configuration changes without recreating the activity. */
    private fun applyTitleTextResources() {
        applyHeaderSafeArea(ViewCompat.getRootWindowInsets(window.decorView))

        val label = findViewById<TextView>(R.id.appListText)
        label.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            resources.getDimension(R.dimen.appview_title_text_size)
        )
        label.minimumHeight = resources.getDimensionPixelSize(R.dimen.appview_title_min_height)
        label.maxLines = resources.getInteger(R.integer.appview_title_max_lines)
        // The view stays anchored to the end; start-align ellipsized lines to keep the icon intact.
        label.gravity = if (label.maxLines == 1) android.view.Gravity.START else android.view.Gravity.END
        appViewTargetReminder.maxLines = resources.getInteger(R.integer.appview_target_reminder_max_lines)
    }

    private fun updateResumeTitleInteractivity(label: TextView) {
        val enabled = shouldEnableAppViewResumeTitle(lastRunningAppId)
        label.isClickable = enabled
        label.isFocusable = enabled
    }

    private fun requestAppBackground(app: AppObject?, debounce: Boolean, force: Boolean = false) {
        backgroundChangeRunnable?.let { backgroundChangeHandler.removeCallbacks(it) }
        if (app == null || !isBackgroundEligible(app)) {
            backgroundChangeRunnable = null
            return
        }

        val runnable = Runnable {
            applyAppBackground(app, force)
            backgroundChangeRunnable = null
        }
        backgroundChangeRunnable = runnable

        if (debounce) {
            backgroundChangeHandler.postDelayed(runnable, BACKGROUND_CHANGE_DELAY.toLong())
        } else {
            runnable.run()
        }
    }

    private fun applyAppBackground(appObject: AppObject, force: Boolean = false) {
        if (isFinishing || isDestroyed) {
            return
        }

        val manager = backgroundImageManager ?: return
        val mode = appBackgroundMode
        val appId = appObject.app.appId
        if (!force && activeBackgroundAppId == appId && activeBackgroundMode == mode && manager.hasBackground) {
            return
        }

        activeBackgroundAppId = appId
        activeBackgroundMode = mode
        val requestId = ++backgroundRequestSerial

        when (mode) {
            AppBackgroundMode.Artwork -> {
                val loader = appGridAdapter?.getLoader() ?: return
                loader.loadFullBitmap(appObject.app) { bitmap ->
                    runOnUiThread {
                        if (requestId == backgroundRequestSerial) {
                            manager.setBackgroundSmoothly(bitmap)
                        }
                    }
                }
            }
            AppBackgroundMode.Acrylic -> {
                val loader = appGridAdapter?.getLoader() ?: return
                loader.loadFullBitmap(appObject.app) { bitmap ->
                    runOnUiThread {
                        if (requestId == backgroundRequestSerial) {
                            manager.setAcrylicBackgroundSmoothly(bitmap)
                        }
                    }
                }
            }
            AppBackgroundMode.SoftColor -> {
                applySoftColorBackground(appObject, requestId, manager)
            }
        }
    }

    private fun applySoftColorBackground(appObject: AppObject, requestId: Int, manager: BackgroundImageManager) {
        val app = appObject.app
        appSoftColorCache[app.appId]?.let {
            manager.setBackgroundColorSmoothly(it)
            return
        }

        val fallbackColor = SoftBackgroundColorExtractor.fallbackFor(app)
        manager.setBackgroundColorSmoothly(fallbackColor)

        val loader = appGridAdapter?.getLoader() ?: return
        loader.loadFullBitmap(app) { bitmap ->
            uiScope.launch(Dispatchers.Default) {
                val color = SoftBackgroundColorExtractor.fromBitmap(bitmap, fallbackColor)
                appSoftColorCache[app.appId] = color
                withContext(Dispatchers.Main.immediate) {
                    if (!isFinishing &&
                            !isDestroyed &&
                            requestId == backgroundRequestSerial &&
                            appBackgroundMode == AppBackgroundMode.SoftColor &&
                            activeBackgroundAppId == app.appId) {
                        manager.setBackgroundColorSmoothly(color)
                    }
                }
            }
        }
    }

    private fun resolveCurrentBackgroundCandidate(): AppObject? {
        val adapter = appGridAdapter ?: return null
        val focused = if (selectedPosition in 0 until adapter.count) {
            adapter.getItem(selectedPosition) as? AppObject
        } else {
            null
        }
        if (focused != null && isBackgroundEligible(focused)) return focused

        findFirstBackgroundCandidate { it.isRunning }?.let { return it }
        findFirstBackgroundCandidate { it.app.appName.equals("desktop", ignoreCase = true) }?.let { return it }
        return findFirstBackgroundCandidate { true }
    }

    private fun findFirstBackgroundCandidate(predicate: (AppObject) -> Boolean): AppObject? {
        val adapter = appGridAdapter ?: return null
        for (i in 0 until adapter.count) {
            val app = adapter.getItem(i) as? AppObject ?: continue
            if (isBackgroundEligible(app) && predicate(app)) {
                return app
            }
        }
        return null
    }

    private fun isBackgroundEligible(app: AppObject): Boolean = !app.isHidden || showHiddenApps

    /**
     * 计算最优的spanCount
     *
     * @param orientation 屏幕方向
     * @return 最优的行数
     */
    private fun calculateOptimalSpanCount(orientation: Int): Int {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            return DEFAULT_HORIZONTAL_SPAN_COUNT
        } else {
            // 竖屏：根据app数量固定阈值判断
            if (appGridAdapter == null) {
                return DEFAULT_VERTICAL_SPAN_COUNT
            }

            val appCount = appGridAdapter?.count ?: 0
            if (appCount == 0) {
                return DEFAULT_VERTICAL_SPAN_COUNT
            }

            return if (appCount <= VERTICAL_SINGLE_ROW_THRESHOLD) {
                DEFAULT_HORIZONTAL_SPAN_COUNT
            } else {
                DEFAULT_VERTICAL_SPAN_COUNT
            }
        }
    }

    /**
     * 处理选中项变化
     *
     * @param position 选中位置
     * @param app      选中的应用对象
     */
    private fun handleSelectionChange(position: Int, app: AppObject, immediateBackground: Boolean = false) {
        if (!isFirstFocus && selectedPosition == position && selectedAppId == app.app.appId) {
            updateSelectionPosition()
            return
        }

        selectedPosition = position
        selectedAppId = app.app.appId
        refreshTitle()
        if (appGridAdapter != null) {
            appGridAdapter?.selectedPosition = position
        }

        // Initial focus loads its background immediately to avoid a redundant transition.
        requestAppBackground(app, debounce = !immediateBackground)

        // 移动选中框动画
        if (selectionAnimator != null) {
            selectionAnimator?.moveToPosition(position, isFirstFocus)
            isFirstFocus = false // 第一次后设置为false
        }

        updateLastSettingsInfo(app)
    }

    /**
     * 更新上一次设置信息显示
     *
     * @param app 应用对象
     */
    private fun updateLastSettingsInfo(app: AppObject) {
        val manager = appSettingsManager ?: return
        val uuid = computer?.uuid ?: return

        lastSettingsExpanded = false
        lastSettingsSummary = manager.getLastSettingsSummary(uuid, app.app)
        reuseLastSettings = manager.isUseLastSettingsEnabled
    }

    /** 当前已有选中项时刷新一次，避免从串流返回后仍显示旧数值。 */
    private fun refreshLastSettingsInfoIfPossible() {
        val adapter = appGridAdapter ?: return
        if (selectedPosition < 0 || selectedPosition >= adapter.count) return
        val app = adapter.getItem(selectedPosition) as? AppObject ?: return
        updateLastSettingsInfo(app)
    }

    /**
     * 启动串流，如果勾选了使用上一次设置则使用上一次设置
     *
     * @param app 应用对象
     */
    private fun startStreamWithLastSettingsIfEnabled(app: AppObject, forceResumeCurrentSession: Boolean = false) {
        var displayGuid: String? = null
        var useVdd: Boolean? = null

        if (displayOptions.isNotEmpty() && availableDisplays != null) {
            val selectedId = selectedDisplayId
            if (selectedId == VIRTUAL_DISPLAY_ID) {
                useVdd = true
            } else if (selectedId != null && selectedId >= 0 && selectedId < (availableDisplays?.size ?: 0)) {
                val selectedDisplay = availableDisplays!![selectedId]
                displayGuid = selectedDisplay.guid.ifEmpty { selectedDisplay.name }
                useVdd = false
            }
        }

            doStartStream(app, displayGuid, useVdd, forceResumeCurrentSession)
    }

    // ==================== 顶部下拉面板 ====================

    private fun animateTopPanelToggle(expanded: Boolean, onAppearanceSwap: (() -> Unit)? = null) {
        topPanelHandleController.animate(expanded, onAppearanceSwap)
    }

    /**
     * 切换顶部下拉面板的显示/隐藏
     */
    private fun toggleTopPanel() {
        if (isPanelOpen) {
            closeTopPanel()
        } else {
            openTopPanel()
        }
    }

    /**
     * 打开顶部面板 (带动画)
     */
    @SuppressLint("SetTextI18n")
    private fun openTopPanel() {
        if (isPanelOpen) return
        markUserInteractedWithFocus()
        isPanelOpen = true
        topPanelBackCallback.isEnabled = true

        val toggle = findViewById<TextView>(R.id.topPanelToggle)
        topPanelScrim.animate().cancel()
        topPanelScrim.alpha = 1f
        topPanelScrim.bringToFront()
        topDropdownPanel.bringToFront()
        toggle?.bringToFront()
        toggle?.translationZ = topDropdownPanel.elevation + 1f
        topDropdownPanel.alpha = 1f
        topDropdownPanel.translationY = 0f
        topDropdownPanel.animate().cancel()
        // Let the lightweight handle animation establish motion first. The
        // already measured Compose panel is revealed at the glyph swap instead
        // of being alpha-rendered across every animation frame.
        animateTopPanelToggle(expanded = true) {
            if (!isPanelOpen) return@animateTopPanelToggle
            topPanelScrim.visibility = View.VISIBLE
            topDropdownPanel.visibility = View.VISIBLE
        }
    }

    /**
     * 关闭顶部面板 (带动画)
     */
    @SuppressLint("CutPasteId", "SetTextI18n")
    private fun closeTopPanel(restoreToggleFocus: Boolean = true) {
        if (!isPanelOpen) return
        isPanelOpen = false
        topPanelBackCallback.isEnabled = false

        val toggle = findViewById<TextView>(R.id.topPanelToggle)
        animateTopPanelToggle(expanded = false)

        topPanelScrim.animate().cancel()
        topPanelScrim.animate()
                .alpha(0f)
                .setDuration(190)
                .setInterpolator(PathInterpolator(0.4f, 0f, 1f, 1f))
                .start()
        topDropdownPanel.animate().cancel()
        topDropdownPanel.animate()
                .alpha(0f)
                .translationY(-8f * resources.displayMetrics.density)
                .setDuration(210)
                .setInterpolator(PathInterpolator(0.4f, 0f, 1f, 1f))
                .withEndAction {
                    // Keep the ComposeView measured so subsequent openings do
                    // not pay another layout cost on the animation's first frame.
                    topDropdownPanel.visibility = View.INVISIBLE
                    topDropdownPanel.translationY = 0f
                    topPanelScrim.visibility = View.GONE
                    toggle?.translationZ = 0f
                    if (restoreToggleFocus) {
                        // 关闭后将焦点还给触发手柄。打开全屏子页面时由子页面接管焦点。
                        val toggleView = findViewById<View>(R.id.topPanelToggle)
                        toggleView?.requestFocus()
                    }
                }
                .start()
    }

    private fun selectAppBackgroundMode(newMode: AppBackgroundMode) {
        if (newMode == appBackgroundMode) return
        appBackgroundMode = newMode
        AppBackgroundMode.write(this, newMode)
        resolveCurrentBackgroundCandidate()?.let {
            requestAppBackground(it, debounce = false, force = true)
        }
    }

    private fun readAppBackgroundMode(): AppBackgroundMode {
        return AppBackgroundMode.read(this)
    }

    private fun scheduleDisplayCheck() {
        if (!inForeground || isFinishing || isDestroyed) return
        val binder = managerBinder
        val target = binder?.let { computer?.displayTarget() }
        if (target?.certificate != displayLookup.target?.certificate) {
            availableDisplays = null
            displayOptions = emptyList()
            clearDisplaySelection()
        }
        displayLookup.update(target, fetch = { requested ->
            delay(DISPLAY_CHECK_DELAY_MS)
            try {
                withContext(Dispatchers.IO) {
                    NvHTTP(requested.endpoint, requested.httpsPort, requireNotNull(binder).getUniqueId(), "", requested.certificate,
                        PlatformBinding.getCryptoProvider(this@AppView)).getDisplays()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LimeLog.warning("Failed to get displays: " + e.message)
                null
            }
        }, publish = { requested, catalog ->
            if (inForeground && !isFinishing && !isDestroyed && managerBinder === binder && computer?.displayTarget() == requested) {
                updateDisplaySelectionUI(catalog, catalog.supportsVdd(computer?.vddCapabilityVersion))
            }
        })
    }

    /**
     * 更新显示器选择UI
     *
     * @param displays 显示器列表
     */
    private fun updateDisplaySelectionUI(
        catalog: NvHTTP.DisplayCatalog,
        supportsVdd: Boolean
    ) {
        val displays = catalog.displays
        selectedDisplayId = restoredDisplaySelection(selectedDisplayId, availableDisplays, displays, supportsVdd)
        availableDisplays = displays
        val options = mutableListOf<AppDisplayOption>()

        LimeLog.info("Displays: " + displays.size)

        // 添加所有物理显示器选项
        for (i in displays.indices) {
            val display = displays[i]
            val displayName = display.name.ifEmpty { "Display " + (display.index + 1) }
            LimeLog.info("Display " + (display.index + 1) + ": " + display.name + " (guid: " + display.guid + ")")

            options.add(AppDisplayOption(i, displayName))
        }

        if (supportsVdd) {
            options.add(
                AppDisplayOption(
                    VIRTUAL_DISPLAY_ID,
                    resources.getString(R.string.applist_menu_start_with_vdd)
                )
            )
        }

        displayOptions = options
        updateAppViewTargetReminder()
    }

    /**
     * 执行启动串流
     *
     * @param app 应用对象
     * @param displayName 选择的显示器名称，如果为null则不指定显示器
     * @param useVdd 是否使用VDD虚拟显示器
     */
    private fun doStartStream(app: AppObject, displayName: String?, useVdd: Boolean?, forceResumeCurrentSession: Boolean = false) {
        val comp = computer ?: run {
            Toast.makeText(this, resources.getText(R.string.lost_connection), Toast.LENGTH_SHORT).show()
            return
        }
        val binder = managerBinder ?: run {
            Toast.makeText(this, resources.getText(R.string.lost_connection), Toast.LENGTH_SHORT).show()
            return
        }

        if (PairStatePreflight.hasTrustedPairState(comp)) {
            launchStartStream(app, comp, binder, displayName, useVdd, forceResumeCurrentSession)
            return
        }

        uiScope.launch {
            if (PairStatePreflight.isConfirmedNotPaired(comp, binder, "Starting stream")) {
                if (!isFinishing && !isDestroyed) {
                    shortcutHelper.disableComputerShortcut(comp,
                            resources.getString(R.string.scut_not_paired))
                    Toast.makeText(this@AppView, resources.getText(R.string.scut_not_paired), Toast.LENGTH_SHORT).show()
                    finish()
                }
                return@launch
            }

            if (!isFinishing && !isDestroyed) {
                launchStartStream(app, comp, binder, displayName, useVdd, forceResumeCurrentSession)
            }
        }
    }

    private fun launchStartStream(
        app: AppObject,
        comp: ComputerDetails,
        binder: ComputerManagerService.ComputerManagerBinder,
        displayName: String?,
        useVdd: Boolean?,
        forceResumeCurrentSession: Boolean
    ) {
        val target = if (intent.hasExtra(VERIFIED_LAN_NETWORK_EXTRA)) {
            val route = sessionRoute
            val current = binder.getComputerSnapshot(uuidString)
            if (route == null || current == null || current.serverCert != comp.serverCert ||
                !isSelectedLanCurrent(current, route)) {
                finishDisconnected()
                return
            }
            comp.forRoute(route)
        } else comp
        val direct = LanDirectRuntime.activeAddress(target)?.takeIf { it == target.activeAddress }
        if (intent.getBooleanExtra(STRICT_DIRECT_EXTRA, false) &&
            !ownsDirectRoute(target, sessionRoute?.endpoint?.asTuple())) {
            Toast.makeText(this, R.string.lan_direct_connect_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val startIntent = if (appSettingsManager != null) {
            appSettingsManager?.createStartIntentWithLastSettingsIfEnabled(
                this, app.app, target, binder, useVdd = useVdd,
                forceResumeCurrentSession = forceResumeCurrentSession) ?: return
        } else {
            ServerHelper.createStartIntent(this, app.app, target, binder,
                useVdd = useVdd, forceResumeCurrentSession = forceResumeCurrentSession)
        }
        if (direct != null) {
            if (!LanDirectRuntime.hasLaunchClaim(startIntent) || LanDirectRuntime.activeAddress(target) != direct) {
                Toast.makeText(this, R.string.lan_direct_connect_failed, Toast.LENGTH_SHORT).show()
                return
            }
            startIntent.putExtra(Game.EXTRA_HTTPS_PORT, direct.port + LanDirectConfig.HTTPS_OFFSET)
        }
        if (displayName != null) startIntent.putExtra(Game.EXTRA_DISPLAY_NAME, displayName)
        addScreenCombinationModeToIntent(startIntent)
        startActivity(startIntent)
    }

    /**
     * 将屏幕组合模式添加到 Intent
     */
    private fun addScreenCombinationModeToIntent(intent: Intent) {
        if (selectedScreenCombinationMode != -1) {
            intent.putExtra(Game.EXTRA_SCREEN_COMBINATION_MODE, selectedScreenCombinationMode)
        }
    }

    /**
     * 更新屏幕组合模式标签显示文本
     */
    private fun refreshScreenCombinationModeOptions() {
        currentModeNames = resources.getStringArray(R.array.screen_combination_mode_names)
        currentModeValues = resources.getStringArray(R.array.screen_combination_mode_values)
        screenCombinationOptions = currentModeNames!!.zip(currentModeValues!!).mapNotNull { (name, value) ->
            value.toIntOrNull()?.let { AppScreenCombinationOption(it, name) }
        }
    }

    private fun refreshScreenCombinationModeFromPreferences() {
        refreshScreenCombinationModeOptions()
        selectedScreenCombinationMode = PreferenceConfiguration.readPreferences(this).screenCombinationMode
        refreshTitle()
    }

    private fun persistScreenCombinationMode() {
        PreferenceManager.getDefaultSharedPreferences(this).edit {
            putString(SCREEN_COMBINATION_MODE_PREF_KEY, selectedScreenCombinationMode.toString())
        }
    }

    private fun selectScreenCombinationMode(mode: Int) {
        if (selectedScreenCombinationMode == mode) return
        selectedScreenCombinationMode = mode
        persistScreenCombinationMode()
        refreshTitle()
    }

    private fun clearDisplaySelection() {
        selectedDisplayId = null
        updateAppViewTargetReminder()
    }

    /**
     * Refreshes the non-focusable display reminder.
     */
    private fun updateAppViewTargetReminder() {
        if (!::appViewTargetReminder.isInitialized) return

        val displayLabel = selectedDisplayId?.let { id ->
            if (id == VIRTUAL_DISPLAY_ID) {
                getString(R.string.appview_display_selection_virtual)
            } else {
                displayOptions.firstOrNull { it.id == id }?.label
            }
        }
        val reminder = displayLabel.orEmpty()

        appViewTargetReminder.text = reminder
        appViewTargetReminder.contentDescription = reminder.takeIf { it.isNotEmpty() }
        appViewTargetReminder.visibility = if (reminder.isEmpty()) View.GONE else View.VISIBLE
    }

    /**
     * 打开屏幕组合模式全屏选择视图。
     */
    private fun showScreenCombinationModeView() {
        if (currentModeNames == null || currentModeValues == null) {
            return
        }

        if (isPanelOpen) {
            closeTopPanel(restoreToggleFocus = false)
        }

        val checkedIndex = findScreenCombinationModeIndex()
        val descriptions = resources.getStringArray(R.array.screen_combination_mode_descriptions)
        screenCombinationModeOverlay.removeAllViews()
        screenCombinationModeOverlay.addView(
            ScreenCombinationModePickerView(
                context = this,
                names = currentModeNames!!,
                descriptions = descriptions,
                values = currentModeValues!!,
                checkedIndex = checkedIndex,
                onClose = { hideScreenCombinationModeView() },
                onModeSelected = { modeValue ->
                    selectScreenCombinationMode(modeValue)
                    hideScreenCombinationModeView()
                }
            ),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        screenCombinationModeOverlay.visibility = View.VISIBLE
        screenCombinationBackCallback.isEnabled = true
        screenCombinationModeOverlay.requestFocus()
    }

    private fun hideScreenCombinationModeView() {
        screenCombinationBackCallback.isEnabled = false
        screenCombinationModeOverlay.visibility = View.GONE
        screenCombinationModeOverlay.removeAllViews()
        // The top panel is closed while the picker is shown, so its label is no longer a
        // valid focus target. Return controller focus to the panel toggle on the app page.
        findViewById<View>(R.id.topPanelToggle)?.requestFocus()
    }

    private fun findScreenCombinationModeIndex(): Int {
        val values = currentModeValues ?: return 0
        val targetValue = selectedScreenCombinationMode.toString()
        return values.indexOfFirst { it == targetValue }.takeIf { it >= 0 } ?: 0
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density + 0.5f).toInt()
    }

    /**
     * 获取当前使用的item宽度
     *
     * @return item宽度（像素）
     */
    private fun getCurrentItemWidth(): Int {
        val prefs = PreferenceConfiguration.readPreferences(this)
        return AppGridAdapter.getItemWidthForPreferences(this, prefs)
    }

    /**
     * 检查并更新布局（竖屏时根据app数量调整行数）
     */
    private fun checkAndUpdateLayout(recyclerView: RecyclerView) {
        if (appGridAdapter == null) {
            return
        }

        // 检查LayoutManager是否已经设置
        if (recyclerView.layoutManager == null) {
            return
        }

        val orientation = resources.configuration.orientation
        var layoutManagerReplaced = false
        val hadFocusInGrid = recyclerView.hasFocus()
        if (orientation == Configuration.ORIENTATION_PORTRAIT) {
            val currentSpanCount = (recyclerView.layoutManager as GridLayoutManager).spanCount
            val optimalSpanCount = calculateOptimalSpanCount(orientation)

            if (currentSpanCount != optimalSpanCount) {
                // 需要更新布局
                val newGlm = GridLayoutManager(this, optimalSpanCount, GridLayoutManager.HORIZONTAL, false)
                recyclerView.layoutManager = newGlm
                layoutManagerReplaced = true
            }
        }

        if (layoutManagerReplaced) {
            if (shouldAttemptInitialAppFocusNow()) {
                scheduleInitialAppFocus(recyclerView)
            } else if (hadFocusInGrid && selectedPosition >= 0) {
                val expectedFocusGeneration = focusInteractionGeneration
                runAfterRecyclerViewLayout(recyclerView) {
                    if (focusInteractionGeneration == expectedFocusGeneration && selectedPosition >= 0) {
                        focusSelectedApp()
                    }
                }
            }
        } else if (selectionAnimator != null && shouldShowGridSelectionIndicator(recyclerView)) {
            // 屏幕旋转后，等待布局完成后重新计算选中框位置
            runAfterRecyclerViewLayout(recyclerView) {
                if (shouldShowGridSelectionIndicator(recyclerView)) {
                    selectionAnimator?.moveToPosition(selectedPosition, false)
                }
            }
        }
    }

    private fun populateAppGridWithCache() {
        try {
            // Try to load from cache
            val cacheKey = HostCacheKey.fromUuid(uuidString)
                ?: throw IOException("Host cache identifier is unavailable")
            val cachedRawAppList = CacheHelper.readInputStreamToString(
                CacheHelper.openCacheFileForInput(cacheDir, "applist", cacheKey)
            )
            val applist = NvHTTP.getAppListByReader(StringReader(cachedRawAppList))
            updateUiWithAppList(applist)
            lastRawApplist = cachedRawAppList
            hasUsableAppList = true
            LimeLog.info("Loaded applist from cache xxxx")
        } catch (e: IOException) {
            LimeLog.warning("Unable to load the saved applist; requesting it from the host")
            e.printStackTrace()
            lastRawApplist = null
            hasUsableAppList = false
            LimeLog.info("Loading applist from the network")
            // We'll need to load from the network
            loadAppsBlocking()
        } catch (e: XmlPullParserException) {
            LimeLog.warning("Saved applist is invalid; requesting it from the host")
            e.printStackTrace()
            lastRawApplist = null
            hasUsableAppList = false
            LimeLog.info("Loading applist from the network")
            loadAppsBlocking()
        }
    }

    private fun loadAppsBlocking() {
        blockingLoadSpinner = SpinnerDialog.displayDialog(this, resources.getString(R.string.applist_refresh_title),
                resources.getString(R.string.applist_refresh_msg), true)
    }

    override fun onDestroy() {
        if (::topPanelHandleController.isInitialized) {
            topPanelHandleController.release()
        }
        pendingInitialFocusRunnable?.let { currentRecyclerView?.removeCallbacks(it) }
        pendingInitialFocusRunnable = null
        if (touchModeListenerRegistered && window.decorView.viewTreeObserver.isAlive) {
            window.decorView.viewTreeObserver.removeOnTouchModeChangeListener(touchModeChangeListener)
            touchModeListenerRegistered = false
        }
        super.onDestroy()

        uiScope.cancel()
        SpinnerDialog.closeDialogs(this)
        Dialog.closeDialogs()

        // Cancel any pending image loading operations
        appGridAdapter?.cancelQueuedOperations()

        // Clear background image to prevent memory leaks
        backgroundImageManager?.clearBackground()

        // 清理防抖Handler
        if (backgroundChangeRunnable != null) {
            backgroundChangeHandler.removeCallbacks(backgroundChangeRunnable!!)
            backgroundChangeRunnable = null
        }
        managerBinder?.clearForegroundComputer(uuidString)
        if (managerBinder != null) {
            unbindService(serviceConnection)
        }

        // 清理AdapterRecyclerBridge
        if (currentAdapterBridge != null) {
            currentAdapterBridge?.cleanup()
            currentAdapterBridge = null
        }

        frameMetricsLogger?.stop()
        frameMetricsLogger = null
    }

    override fun onResume() {
        super.onResume()

        // Display a decoder crash notification if we've returned after a crash
        UiHelper.showDecoderCrashDialog(this)

        inForeground = true
        managerBinder?.setForegroundComputer(uuidString)
        renderLanEnrollmentNotice()
        refreshScreenCombinationModeFromPreferences()
        startComputerUpdates()
        scheduleDisplayCheck()
        // 回到前台时，上一次设置可能已经被上一局串流刷新过
        refreshLastSettingsInfoIfPossible()
        maybeShowAppViewFeatureGuide()

        if (BuildConfig.DEBUG && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            frameMetricsLogger?.stop(reportIfNeeded = false)
            frameMetricsLogger = FrameMetricsLogger(this, "AppView").also { it.start() }
        }
    }

    private fun maybeShowAppViewFeatureGuide() {
        if (!shouldScheduleAppViewFeatureGuide(featureGuideScheduled, initialComputerStateLoaded)) return
        featureGuideScheduled = true
        ViewFeatureGuide.showWhenReady(
            activity = this,
            spec = FeatureGuideRegistry.AppViewDiscovery,
            onDismiss = { scheduleInitialAppFocus() }
        ) {
            buildList {
                findViewById<View>(R.id.topPanelToggle)?.let {
                    add(ViewFeatureGuideStep(
                        it,
                        getString(R.string.appview_guide_panel_title),
                        getString(R.string.appview_guide_panel_body)
                    ))
                }
                findViewById<View>(R.id.appListText)?.let {
                    if (lastRunningAppId != 0) {
                        add(ViewFeatureGuideStep(
                            it,
                            getString(R.string.appview_guide_resume_title),
                            getString(R.string.appview_guide_resume_body)
                        ))
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()

        inForeground = false
        lanEnrollment.dismissConfirmation()
        managerBinder?.clearForegroundComputer(uuidString)
        displayLookup.pause()
        stopComputerUpdates()
        frameMetricsLogger?.stop()
        frameMetricsLogger = null
    }

    // ==================== 应用操作 Action Sheet ====================

    private fun buildAppActions(selectedApp: AppObject, targetView: View?): List<AppActionSheet.Action> = buildList {
        fun add(
            id: Int,
            titleRes: Int,
            destructive: Boolean = false,
            checked: Boolean? = null,
            sectionStart: Boolean = false
        ) {
            add(AppActionSheet.Action(
                id = id,
                title = getString(titleRes),
                destructive = destructive,
                checked = checked,
                sectionStart = sectionStart
            ))
        }

        if (lastRunningAppId != 0) {
            if (lastRunningAppId == selectedApp.app.appId) {
                add(START_OR_RESUME_ID, R.string.applist_menu_resume)
            } else {
                add(START_WITH_QUIT, R.string.applist_menu_quit_and_start)
            }
        }

        // Only show the hide checkbox if this is not the currently running app or it's already hidden
        if (lastRunningAppId != selectedApp.app.appId || selectedApp.isHidden) {
            var sectionStarted = false
            // Add "Start with Last Settings" option if last settings exist
            if (appSettingsManager != null && computer?.uuid != null &&
                appSettingsManager?.hasLastSettings(computer?.uuid!!, selectedApp.app) == true) {
                add(START_WITH_LAST_SETTINGS_ID, R.string.applist_menu_start_with_last_settings, sectionStart = true)
                sectionStarted = true
            }

            add(
                HIDE_APP_ID,
                R.string.applist_menu_hide_app,
                checked = selectedApp.isHidden,
                sectionStart = !sectionStarted
            )
        }

        add(VIEW_DETAILS_ID, R.string.applist_menu_details, sectionStart = true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Only add an option to create shortcut if box art is loaded
            // and when we're in grid-mode (not list-mode).
            if (targetView != null) {
                val appImageView = targetView.findViewById<ImageView>(R.id.grid_image)
                if (appImageView != null) {
                    // We have a grid ImageView, so we must be in grid-mode
                    val drawable = appImageView.drawable as? BitmapDrawable
                    if (drawable != null && drawable.bitmap != null) {
                        // We have a bitmap loaded too
                        add(CREATE_SHORTCUT_ID, R.string.applist_menu_scut)
                    }
                }
            }
        }
        if (lastRunningAppId == selectedApp.app.appId) {
            add(QUIT_ID, R.string.applist_menu_quit, destructive = true, sectionStart = true)
        }
    }

    private fun handleAppAction(itemId: Int, app: AppObject, targetView: View?): Boolean {
        when (itemId) {
            START_WITH_QUIT -> {
                // Display a confirmation dialog first
                UiHelper.displayQuitConfirmationDialog(this,
                        { startStreamWithLastSettingsIfEnabled(app) },
                        null)
                return true
            }

            START_OR_RESUME_ID -> {
                startStreamWithLastSettingsIfEnabled(app, forceResumeCurrentSession = true)
                return true
            }

            START_WITH_LAST_SETTINGS_ID -> {
                startStreamWithLastSettingsIfEnabled(app)
                return true
            }

            QUIT_ID -> {
                val comp = computer ?: run {
                    Toast.makeText(this, resources.getText(R.string.lost_connection), Toast.LENGTH_SHORT).show()
                    return true
                }
                val binder = managerBinder ?: run {
                    Toast.makeText(this, resources.getText(R.string.lost_connection), Toast.LENGTH_SHORT).show()
                    return true
                }
                // Display a confirmation dialog first
                UiHelper.displayQuitConfirmationDialog(this, {
                    suspendGridUpdates = true
                    ServerHelper.doQuit(this, comp, app.app, binder) {
                        // Trigger a poll immediately
                        suspendGridUpdates = false
                        poller?.pollNow()
                    }
                }, null)
                return true
            }

            VIEW_DETAILS_ID -> {
                Dialog.displayDetailsDialog(this@AppView, resources.getString(R.string.title_details), app.app.toString(), false)
                return true
            }

            HIDE_APP_ID -> {
                if (app.isHidden) {
                    // Transitioning hidden to shown
                    hiddenAppIds.remove(app.app.appId)
                } else {
                    // Transitioning shown to hidden
                    hiddenAppIds.add(app.app.appId)
                }
                updateHiddenApps(false)
                return true
            }

            CREATE_SHORTCUT_ID -> {
                val comp = computer ?: run {
                    Toast.makeText(this, resources.getText(R.string.lost_connection), Toast.LENGTH_SHORT).show()
                    return true
                }
                // 对于RecyclerView，我们需要从缓存中获取bitmap
                var appBitmap: Bitmap? = null

                // 首先尝试从目标视图获取bitmap
                if (targetView != null) {
                    val appImageView = targetView.findViewById<ImageView>(R.id.grid_image)
                    if (appImageView != null && appImageView.drawable is BitmapDrawable) {
                        val drawable = appImageView.drawable as BitmapDrawable
                        appBitmap = drawable.bitmap
                    }
                }

                // 如果从视图获取失败,尝试从缓存获取
                if (appBitmap == null && appGridAdapter != null && appGridAdapter?.getLoader() != null) {
                    val tuple = CachedAppAssetLoader.LoaderTuple(comp, app.app)
                    val cachedBitmap = appGridAdapter?.getLoader()?.getBitmapFromCache(tuple)
                    if (cachedBitmap != null) {
                        appBitmap = cachedBitmap.bitmap
                    }
                }

                // 创建快捷方式
                if (appBitmap != null) {
                    if (!shortcutHelper.createPinnedGameShortcut(comp, app.app, appBitmap)) {
                        Toast.makeText(this@AppView, resources.getString(R.string.unable_to_pin_shortcut), Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(this@AppView, resources.getString(R.string.unable_to_pin_shortcut), Toast.LENGTH_LONG).show()
                }
                return true
            }

            else -> return false
        }
    }

    private fun updateUiWithServerinfo(details: ComputerDetails) {
        runOnUiThread {
            var updated = false
            var hasRunningApp = false

            // Look through our current app list to tag the running app
            for (i in 0 until (appGridAdapter?.count ?: 0)) {
                val existingApp = appGridAdapter?.getItem(i) as AppObject

                // There can only be one or zero apps running.
                if (existingApp.isRunning &&
                        existingApp.app.appId == details.runningGameId) {
                    // This app was running and still is, so we're done now
                    // 但仍需要确保箭头可见
                    refreshTitle()
                    return@runOnUiThread
                } else if (existingApp.app.appId == details.runningGameId) {
                    // This app wasn't running but now is
                    hasRunningApp = true
                    existingApp.isRunning = true
                    updated = true
                } else if (existingApp.isRunning) {
                    // This app was running but now isn't
                    existingApp.isRunning = false
                    updated = true
                } else {
                    // This app wasn't running and still isn't
                }
            }

            if (updated) {
                appGridAdapter?.notifyDataSetChanged()
                if (selectedPosition < 0) {
                    requestAppBackground(resolveCurrentBackgroundCandidate(), debounce = false)
                }
            }

            // 根据是否有运行中的应用来显示/隐藏恢复按钮
            refreshTitle()
        }
    }

    private fun updateUiWithAppList(appList: List<NvApp>) {
        runOnUiThread {
            // Prepare list of AppObjects in server order
            val newAppObjects = ArrayList<AppObject>()

            // Create AppObjects from server list, preserving order
            for (app in appList) {
                // Look for existing AppObject to preserve running state
                var existingApp: AppObject? = null
                for (i in 0 until (appGridAdapter?.count ?: 0)) {
                    val candidate = appGridAdapter?.getItem(i) as AppObject
                    if (candidate.app.appId == app.appId) {
                        existingApp = candidate
                        // Update app properties if needed
                        if (candidate.app.appName != app.appName) {
                            candidate.app.appName = app.appName
                        }
                        break
                    }
                }

                if (existingApp != null) {
                    // Use existing AppObject and keep running state aligned with lastRunningAppId
                    existingApp.isRunning = lastRunningAppId != 0 && app.appId == lastRunningAppId
                    newAppObjects.add(existingApp)
                } else {
                    // Create new AppObject for new app
                    val newAppObject = AppObject(app).apply {
                        isRunning = lastRunningAppId != 0 && app.appId == lastRunningAppId
                    }
                    newAppObjects.add(newAppObject)

                    // Enable shortcuts for new apps
                    shortcutHelper.enableAppShortcut(computer!!, app)
                }
            }

            // Handle removed apps - disable shortcuts
            for (i in 0 until (appGridAdapter?.count ?: 0)) {
                val existingApp = appGridAdapter?.getItem(i) as AppObject
                var stillExists = false

                for (app in appList) {
                    if (existingApp.app.appId == app.appId) {
                        stillExists = true
                        break
                    }
                }

                if (!stillExists) {
                    shortcutHelper.disableAppShortcut(computer!!, existingApp.app, this.getString(R.string.shortcut_app_removed))
                }
            }

            // Rebuild the entire list in server order
            appGridAdapter?.rebuildAppList(newAppObjects)
            appGridAdapter?.notifyDataSetChanged()

            val visibleCount = appGridAdapter?.count ?: 0
            if (selectedPosition >= visibleCount) {
                selectedPosition = -1
                selectedAppId = 0
                selectionAnimator?.hideIndicator()
            }

            // Establish the initial background from the same priority path used by focus changes.
            setFirstAppAsBackground(newAppObjects)

            // 检查并更新布局（竖屏时根据app数量调整行数）
            if (currentRecyclerView != null) {
                checkAndUpdateLayout(currentRecyclerView!!)

                // 重新计算居中布局并在布局完成后处理初始落焦/选中框同步
                val orientation = resources.configuration.orientation
                val spanCount = calculateOptimalSpanCount(orientation)
                setupCenterAlignment(currentRecyclerView!!, spanCount)
            }
        }
    }

    private fun setFirstAppAsBackground(appObjects: List<AppObject>) {
        // Check if activity is still valid
        if (isFinishing || isDestroyed) {
            return
        }

        // Only set background if we don't have one already and there are apps
        if (backgroundImageManager?.hasBackground != true &&
            appObjects.isNotEmpty() &&
            appBackgroundImageBlur != null) {

            requestAppBackground(resolveCurrentBackgroundCandidate(), debounce = false)
        }
    }

    override fun getAdapterFragmentLayoutId(): Int {
        return if (PreferenceConfiguration.readPreferences(this@AppView).smallIconMode)
            R.layout.app_grid_view_small else R.layout.app_grid_view
    }

    fun receiveAbsListView(listView: AbsListView) {
        // Backwards-compatible wrapper: if a RecyclerView was passed as a View,
        // AdapterFragmentCallbacks signature was generalized but compile-time this
        // method remains for binary compat. Delegate to the View-based method.
        receiveAdapterView(listView)
    }

    override fun receiveAbsListView(gridView: View?) {
        // Implementation for the generalized interface method
        if (gridView == null) {
            LimeLog.warning("AdapterFragment callback did not include a fragment view; ignoring setup")
            return
        }

        receiveAdapterView(gridView)
    }

    // New generalized receiver to accept RecyclerView or legacy AbsListView
    fun receiveAdapterView(view: View) {
        if (appGridAdapter == null) {
            pendingAdapterFragmentView = view
            LimeLog.warning("AdapterFragment callback arrived before AppView adapter initialization; deferring setup")
            return
        }

        pendingAdapterFragmentView = null

        if (view is RecyclerView) {
            setupRecyclerView(view)
        } else if (view is AbsListView) {
            setupAbsListView(view)
        }
    }

    // ==================== RecyclerView 设置 ====================

    private fun setupRecyclerView(rv: RecyclerView) {
        val adapter = appGridAdapter ?: run {
            pendingAdapterFragmentView = rv
            return
        }

        currentRecyclerView = rv

        // 更新selectionAnimator的RecyclerView和Adapter引用
        selectionAnimator?.updateReferences(rv, adapter)

        // 创建并设置bridge adapter
        setupBridgeAdapter(rv)

        // 配置布局管理器
        setupLayoutManager(rv)

        // 优化RecyclerView性能
        optimizeRecyclerViewPerformance(rv)

        // 设置事件监听器
        setupRecyclerViewListeners(rv)
    }

    private fun visibleAppIds(): List<Int> {
        val adapter = appGridAdapter ?: return emptyList()
        return List(adapter.count) { index -> (adapter.getItem(index) as AppObject).app.appId }
    }

    private fun markUserInteractedWithFocus() {
        hasUserInteractedWithFocus = true
        pendingInitialAppFocus = false
        focusInteractionGeneration++
    }

    private fun shouldShowGridSelectionIndicator(recyclerView: RecyclerView): Boolean {
        if (selectedPosition < 0 || isPanelOpen || screenCombinationModeOverlay.isVisible) return false
        return if (recyclerView.isInTouchMode) true else recyclerView.hasFocus()
    }

    private fun canApplyInitialAppFocusNow(): Boolean {
        if (isFinishing || isDestroyed || !inForeground || !hasWindowFocus()) return false
        if (isPanelOpen || screenCombinationModeOverlay.isVisible || blockingLoadSpinner != null) return false
        if (ViewFeatureGuide.isShowing(this)) return false
        return true
    }

    private fun shouldAttemptInitialAppFocusNow(
        visibleIds: List<Int> = visibleAppIds()
    ): Boolean = shouldAttemptInitialAppFocus(
        initialComputerStateLoaded = initialComputerStateLoaded,
        freshHostStatusLoaded = hasFreshInitialHostStatus,
        pendingInitialFocus = pendingInitialAppFocus,
        hasUserMovedFocus = hasUserInteractedWithFocus,
        visibleAppIds = visibleIds
    )

    private fun runAfterRecyclerViewLayout(rv: RecyclerView, action: () -> Unit) {
        if (rv.isLayoutRequested || rv.width == 0 || rv.height == 0) {
            rv.doOnNextLayout {
                rv.post {
                    if (!isFinishing && !isDestroyed && currentRecyclerView === rv) {
                        action()
                    }
                }
            }
        } else {
            rv.post {
                if (!isFinishing && !isDestroyed && currentRecyclerView === rv) {
                    action()
                }
            }
        }
    }

    private fun scheduleInitialAppFocus(rv: RecyclerView? = currentRecyclerView) {
        val visibleIds = visibleAppIds()
        if (visibleIds.isEmpty()) {
            if (initialComputerStateLoaded && pendingInitialAppFocus &&
                    hasFreshInitialHostStatus && !hasUserInteractedWithFocus &&
                    canApplyInitialAppFocusNow()) {
                val fallback = findViewById<View>(R.id.topPanelToggle)
                if (fallback != null && currentFocus !== fallback) {
                    fallback.requestFocus()
                }
            }
            return
        }
        val recyclerView = rv ?: return
        if (!shouldAttemptInitialAppFocusNow(visibleIds)) return

        initialFocusRetryCount = 0
        pendingInitialFocusRunnable?.let { recyclerView.removeCallbacks(it) }
        val attempt = Runnable {
            pendingInitialFocusRunnable = null
            if (!isFinishing && !isDestroyed && currentRecyclerView === recyclerView) {
                tryApplyInitialAppFocus(recyclerView)
            }
        }
        pendingInitialFocusRunnable = attempt
        runAfterRecyclerViewLayout(recyclerView) {
            if (pendingInitialFocusRunnable === attempt) {
                attempt.run()
            }
        }
    }

    private fun tryApplyInitialAppFocus(rv: RecyclerView) {
        if (!canApplyInitialAppFocusNow()) return
        val visibleIds = visibleAppIds()
        if (visibleIds.isEmpty()) {
            if (initialComputerStateLoaded && hasFreshInitialHostStatus &&
                    pendingInitialAppFocus && !hasUserInteractedWithFocus) {
                val fallback = findViewById<View>(R.id.topPanelToggle)
                if (fallback != null && currentFocus !== fallback) {
                    fallback.requestFocus()
                }
            }
            return
        }
        if (!shouldAttemptInitialAppFocusNow(visibleIds)) return
        val adapter = appGridAdapter ?: return
        val targetPosition = resolveInitialAppFocusPosition(visibleIds, lastRunningAppId)
        if (targetPosition !in 0 until adapter.count) return

        val holder = rv.findViewHolderForAdapterPosition(targetPosition)
        if (holder == null) {
            if (initialFocusRetryCount >= MAX_INITIAL_FOCUS_RETRIES) return
            initialFocusRetryCount++
            rv.scrollToPosition(targetPosition)
            scheduleInitialAppFocusRetry(rv)
            return
        }

        val itemView = holder.itemView
        if (itemView.width <= 0 || itemView.height <= 0) {
            if (initialFocusRetryCount >= MAX_INITIAL_FOCUS_RETRIES) return
            initialFocusRetryCount++
            scheduleInitialAppFocusRetry(rv)
            return
        }

        if (!itemView.requestFocus()) return

        val app = adapter.getItem(targetPosition) as AppObject
        pendingInitialAppFocus = false
        initialFocusRetryCount = 0
        handleSelectionChange(targetPosition, app, immediateBackground = true)
    }

    private fun scheduleInitialAppFocusRetry(rv: RecyclerView) {
        pendingInitialFocusRunnable?.let { rv.removeCallbacks(it) }
        val retry = Runnable {
            pendingInitialFocusRunnable = null
            if (!isFinishing && !isDestroyed && currentRecyclerView === rv) {
                tryApplyInitialAppFocus(rv)
            }
        }
        pendingInitialFocusRunnable = retry
        rv.postDelayed(retry, INITIAL_FOCUS_RETRY_DELAY_MS)
    }

    private fun setupBridgeAdapter(rv: RecyclerView) {
        val bridge = AdapterRecyclerBridge(this, appGridAdapter)
        rv.adapter = bridge

        // 清理之前的bridge并保存新的引用
        if (currentAdapterBridge != null) {
            currentAdapterBridge?.cleanup()
        }
        currentAdapterBridge = bridge

        // 设置点击监听器
        bridge.setOnItemClickListener { position, item -> handleItemClick(position, item) }

        // 设置按键监听器
        bridge.setOnItemKeyListener { position, item, keyCode, event -> handleItemKey(position, item, keyCode, event) }

        // 设置长按监听器
        bridge.setOnItemLongClickListener { position, item -> handleItemLongClick(position, item) }
    }

    private fun setupLayoutManager(rv: RecyclerView) {
        val orientation = resources.configuration.orientation
        val spanCount = calculateOptimalSpanCount(orientation)
        val glm = GridLayoutManager(this, spanCount, GridLayoutManager.HORIZONTAL, false)
        rv.layoutManager = glm

        // 设置预加载
        glm.initialPrefetchItemCount = (spanCount * 4).coerceAtLeast(4)

        // 设置居中布局，布局完成后按优先级执行初始落焦
        setupCenterAlignment(rv, spanCount)
    }

    /**
     * 设置RecyclerView的居中对齐
     */
    private fun setupCenterAlignment(rv: RecyclerView, spanCount: Int) {
        rv.post {
            if (isFinishing || isDestroyed || currentRecyclerView !== rv || appGridAdapter == null) {
                return@post
            }

            val itemCount = appGridAdapter?.count ?: 0
            val totalRows = ceil(itemCount.toDouble() / spanCount).toInt()
            var actualItemSize = getCurrentItemWidth()

            // 如果RecyclerView已经有子视图,优先使用实际测量的尺寸
            if (rv.isNotEmpty()) {
                val firstChild = rv.getChildAt(0)
                if (firstChild != null && firstChild.width > 0) {
                    actualItemSize = firstChild.width
                }
            }

            // 计算并设置居中padding
            val totalWidth = actualItemSize * totalRows
            val rootInsets = ViewCompat.getRootWindowInsets(rv)
            val systemBars = rootInsets?.getInsets(WindowInsetsCompat.Type.systemBars())
            val displayCutout = rootInsets?.getInsets(WindowInsetsCompat.Type.displayCutout())
            val safeLeft = maxOf(systemBars?.left ?: 0, displayCutout?.left ?: 0)
            val safeRight = maxOf(systemBars?.right ?: 0, displayCutout?.right ?: 0)
            val availableWidth = ((if (rv.width > 0) rv.width else resources.displayMetrics.widthPixels) -
                    safeLeft - safeRight).coerceAtLeast(0)
            val minimumEdgePadding = resources.getDimensionPixelSize(R.dimen.appview_edge_margin)
            val contentPadding = if (totalWidth < availableWidth) {
                ((availableWidth - totalWidth) / 2).coerceAtLeast(minimumEdgePadding)
            } else {
                minimumEdgePadding
            }
            val newLeftPadding = safeLeft + contentPadding
            val newRightPadding = safeRight + contentPadding
            val paddingChanged = rv.paddingLeft != newLeftPadding || rv.paddingRight != newRightPadding
            if (paddingChanged) {
                rv.setPadding(
                    newLeftPadding,
                    rv.paddingTop,
                    newRightPadding,
                    rv.paddingBottom
                )
            }

            // padding 生效并完成布局后再执行初始落焦，或在已聚焦时重新对齐选中框
            if (itemCount == 0 || shouldAttemptInitialAppFocusNow()) {
                scheduleInitialAppFocus(rv)
            } else if (paddingChanged && selectedPosition >= 0 && rv.hasFocus()) {
                runAfterRecyclerViewLayout(rv) {
                    if (rv.hasFocus() && selectedPosition >= 0) {
                        updateSelectionPosition()
                    }
                }
            }
        }
    }

    private fun optimizeRecyclerViewPerformance(rv: RecyclerView) {
        // 基础性能优化
        rv.setHasFixedSize(true)
        rv.setItemViewCacheSize(24)
        rv.isNestedScrollingEnabled = false

        // 滑动性能优化
        rv.overScrollMode = View.OVER_SCROLL_NEVER
        rv.itemAnimator = null

        // 回收池优化
        val pool = rv.recycledViewPool
        pool.setMaxRecycledViews(0, 32)
    }

    private fun setupRecyclerViewListeners(rv: RecyclerView) {
        // 添加滚动监听器
        rv.addOnScrollListener(createScrollListener())

        // 添加子项焦点变化监听
        rv.addOnChildAttachStateChangeListener(createChildAttachStateChangeListener(rv))
    }

    private fun createScrollListener(): RecyclerView.OnScrollListener {
        return object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                super.onScrollStateChanged(recyclerView, newState)
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    selectionAnimator?.showIndicator()
                    updateSelectionPosition()
                } else if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    markUserInteractedWithFocus()
                    selectionAnimator?.hideIndicator()
                } else if (newState == RecyclerView.SCROLL_STATE_SETTLING) {
                    selectionAnimator?.hideIndicator()
                }
            }
        }
    }

    private fun createChildAttachStateChangeListener(rv: RecyclerView): RecyclerView.OnChildAttachStateChangeListener {
        return object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                view.onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                    if (!hasFocus) {
                        v.post {
                            if (!isFinishing && !isDestroyed && !rv.isInTouchMode && !rv.hasFocus()) {
                                selectionAnimator?.hideIndicator()
                            }
                        }
                        return@OnFocusChangeListener
                    }

                    // 延迟处理焦点变化，确保点击事件优先处理
                    v.post {
                        if (!v.hasFocus()) return@post

                        val pos = rv.getChildAdapterPosition(v)
                        if (pos < 0 || pos >= (appGridAdapter?.count ?: 0)) return@post

                        val app = appGridAdapter?.getItem(pos) as AppObject
                        handleSelectionChange(pos, app)
                    }
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {
                view.onFocusChangeListener = null
            }
        }
    }

    // ==================== 事件处理 ====================

    private fun handleItemClick(position: Int, item: Any) {
        markUserInteractedWithFocus()
        val app = item as AppObject
        handleSelectionChange(position, app)

        if (lastRunningAppId != 0) {
            showAppActionSheetForPosition(position)
        } else {
            startStreamWithLastSettingsIfEnabled(app)
        }
    }

    private fun handleItemKey(position: Int, item: Any, keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (event.action != android.view.KeyEvent.ACTION_DOWN) {
            return false
        }

        if (isAppViewFocusNavigationKey(keyCode)) {
            markUserInteractedWithFocus()
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && isAppInTopVisualRow(position)) {
            selectionAnimator?.hideIndicator()
            findViewById<View>(R.id.topPanelToggle).requestFocus()
            return true
        }

        if (keyCode == android.view.KeyEvent.KEYCODE_BUTTON_X ||
                keyCode == android.view.KeyEvent.KEYCODE_BUTTON_Y) {
            markUserInteractedWithFocus()
            val app = item as AppObject
            handleSelectionChange(position, app)
            showAppActionSheetForPosition(position)
            return true
        }

        return false
    }

    private fun isAppInTopVisualRow(position: Int): Boolean {
        val layoutManager = currentRecyclerView?.layoutManager as? GridLayoutManager ?: return position == 0
        return layoutManager.spanSizeLookup.getSpanIndex(position, layoutManager.spanCount) == 0
    }

    private fun hasAppsForControllerFocus(): Boolean {
        return currentRecyclerView != null && (appGridAdapter?.count ?: 0) > 0
    }

    private fun focusSelectedApp() {
        val recyclerView = currentRecyclerView ?: return
        val itemCount = appGridAdapter?.count ?: return
        if (itemCount <= 0) return

        val targetPosition = selectedPosition.takeIf { it in 0 until itemCount }
            ?: resolveInitialAppFocusPosition(visibleAppIds(), lastRunningAppId).coerceAtLeast(0)
        val holder = recyclerView.findViewHolderForAdapterPosition(targetPosition)
        if (holder?.itemView?.requestFocus() == true) {
            return
        }

        recyclerView.scrollToPosition(targetPosition)
        runAfterRecyclerViewLayout(recyclerView) {
            recyclerView.findViewHolderForAdapterPosition(targetPosition)?.itemView?.requestFocus()
        }
    }

    private fun handleItemLongClick(position: Int, item: Any): Boolean {
        markUserInteractedWithFocus()
        val app = item as AppObject
        handleSelectionChange(position, app)
        return showAppActionSheetForPosition(position)
    }

    private fun showAppActionSheetForPosition(position: Int): Boolean {
        if (currentRecyclerView == null) return false

        val viewHolder = currentRecyclerView?.findViewHolderForAdapterPosition(position)
        if (viewHolder != null) {
            return showAppActionSheet(position, viewHolder.itemView)
        }
        return false
    }

    private fun showAppActionSheet(position: Int, targetView: View?): Boolean {
        val adapter = appGridAdapter ?: return false
        if (position !in 0 until adapter.count) return false
        val app = adapter.getItem(position) as AppObject
        AppActionSheet.show(
            context = this,
            title = app.app.appName,
            actions = buildAppActions(app, targetView),
            onAction = { handleAppAction(it.id, app, targetView) }
        )
        return true
    }

    private fun updateSelectionPosition() {
        if (selectedPosition >= 0 && selectionAnimator != null) {
            // 尝试更新到当前选中位置
            val positionUpdated = selectionAnimator?.updatePosition(selectedPosition)

            // 如果更新失败（item滑出屏幕外），隐藏焦点框
            if (positionUpdated != true) {
                selectionAnimator?.hideIndicator()
            }
        }
    }

    private fun setupAbsListView(listView: AbsListView) {
        val adapter = appGridAdapter ?: run {
            pendingAdapterFragmentView = listView
            return
        }

        listView.setAdapter(adapter)
        listView.setOnItemClickListener { _, view, pos, _ ->
            val app = adapter.getItem(pos) as AppObject
            handleSelectionChange(pos, app)

            if (lastRunningAppId != 0) {
                showAppActionSheet(pos, view)
            } else {
                startStreamWithLastSettingsIfEnabled(app)
            }
        }

        listView.setOnItemLongClickListener { _, view, pos, _ ->
            val app = adapter.getItem(pos) as AppObject
            handleSelectionChange(pos, app)
            showAppActionSheet(pos, view)
        }
    }

    // ==================== 顶部面板 - 事件处理 ====================

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        // 面板打开时点击外部自动关闭
        if (isPanelOpen && ev.action == android.view.MotionEvent.ACTION_DOWN) {
            val x = ev.rawX
            val y = ev.rawY
            if (!isTouchInsideView(topDropdownPanel, x, y)
                    && !isTouchInsideView(findViewById(R.id.topPanelToggle), x, y)) {
                closeTopPanel()
                return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (screenCombinationModeOverlay.isVisible &&
                keyCode == android.view.KeyEvent.KEYCODE_BUTTON_B) {
            hideScreenCombinationModeView()
            return true
        }

        // 面板打开时按返回键/B键关闭面板而非退出界面
        if (isPanelOpen && keyCode == android.view.KeyEvent.KEYCODE_BUTTON_B) {
            closeTopPanel()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BUTTON_B && lastSettingsExpanded) {
            lastSettingsExpanded = false
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /**
     * 判断触摸点是否在指定 View 的范围内
     */
    private fun isTouchInsideView(view: View?, x: Float, y: Float): Boolean {
        if (view == null) return false
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return x >= location[0] && x <= location[0] + view.width
                && y >= location[1] && y <= location[1] + view.height
    }

    // ==================== 内部类 ====================

    class AppObject(val app: NvApp) {
        var isRunning = false
        var isHidden = false

        override fun toString(): String {
            return app.appName
        }
    }
}
