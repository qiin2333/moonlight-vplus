package com.limelight.utils.easytier

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button as ComposeButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog as ComposeDialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.doOnLayout
import com.easytier.jni.EasyTierJNI
import com.easytier.jni.EasyTierVpnService
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.ui.UiDismissKeyHandler
import com.limelight.ui.theme.AppShapes
import com.limelight.utils.AppDialogStyler
import com.limelight.utils.AppSwitch
import com.limelight.utils.appAccentColor
import dalvik.system.BaseDexClassLoader
import org.json.JSONArray
import org.json.JSONObject

private fun Modifier.handleGamepadConfirm(onClick: () -> Unit): Modifier =
        onPreviewKeyEvent { event ->
            val nativeEvent = event.nativeKeyEvent
            if (nativeEvent.keyCode != KeyEvent.KEYCODE_BUTTON_A) {
                false
            } else {
                if (nativeEvent.action == KeyEvent.ACTION_UP) onClick()
                true
            }
        }

/**
 * EasyTier功能控制器
 * 集中管理EasyTier的所有功能：配置、状态、UI对话框、服务控制
 */
class EasyTierController(
        private val activity: Activity,
        private val vpnCallback: VpnPermissionCallback,
        retainedSession: Long?
) {
    internal var ownedSession: Long? = retainedSession
        private set
    private var currentDialog: Dialog? = null
    private val instanceName = "Default"

    private enum class EasyTierTab {
        STATUS,
        CONFIG
    }

    private data class EasyTierDialogUiState(
            val selectedTab: EasyTierTab = EasyTierTab.STATUS,
            val config: EasyTierConfigUiState?,
            val advancedExpanded: Boolean = false
    )

    private sealed class EasyTierDialogAction {
        data class SelectTab(val tab: EasyTierTab) : EasyTierDialogAction()
        data class UpdateConfig(val config: EasyTierConfigUiState) : EasyTierDialogAction()
        data class SetAdvancedExpanded(val expanded: Boolean) : EasyTierDialogAction()
        object RefreshStatus : EasyTierDialogAction()
        object ToggleService : EasyTierDialogAction()
        object SaveConfig : EasyTierDialogAction()
        object Close : EasyTierDialogAction()
    }

    interface VpnPermissionCallback {
        fun requestVpnPermission()
    }

    fun startOnEntry() {
        if (prefs.getBoolean(KEY_AUTO_START, false) && !EasyTierVpnService.isRequested && checkNativeLibrariesAvailable()) {
            vpnCallback.requestVpnPermission()
        }
    }

    fun onDestroy() {
        if (!activity.isChangingConfigurations) ownedSession?.let(EasyTierVpnService::stopIfOwner)
        if (currentDialog != null && currentDialog?.isShowing == true) {
            currentDialog?.dismiss()
        }
    }

    // ==================== 主要公共方法 ====================

    fun showControlDialog() {
        if (!checkNativeLibrariesAvailable()) return

        createAndShowDialog()
    }

    fun handleVpnPermissionResult(resultCode: Int) {
        if (resultCode == Activity.RESULT_OK) {
            if (!checkNativeLibrariesAvailable()) return

            LimeLog.info("$TAG: VPN权限已获取，启动EasyTier Manager。")
            EasyTierVpnService.requestStart(activity)?.let {
                ownedSession = it
                Toast.makeText(activity, R.string.easytier_starting, Toast.LENGTH_SHORT).show()
            }
        } else {
            LimeLog.warning("$TAG: VPN权限被拒绝。")
            Toast.makeText(activity, R.string.easytier_vpn_permission_required, Toast.LENGTH_LONG).show()
        }
    }

    private fun checkNativeLibrariesAvailable(): Boolean {
        // Use the JNI class's loader: device ABIs may also include 64-bit ABIs when
        // this process is 32-bit. findLibrary also handles libraries loaded from APKs.
        val loader = EasyTierJNI::class.java.classLoader as? BaseDexClassLoader
        if (loader?.findLibrary("easytier_android_jni") != null &&
                loader.findLibrary("easytier_ffi") != null) {
            return true
        }

        Toast.makeText(activity, R.string.easytier_native_libraries_unavailable, Toast.LENGTH_LONG).show()
        return false
    }

    // ==================== 对话框管理 ====================

    private fun createAndShowDialog() {
        val initialState = EasyTierDialogUiState(config = loadConfigurationState())

        var focusRequestGeneration by mutableIntStateOf(0)
        val composeView = ComposeView(activity).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val uiState = remember { mutableStateOf(initialState) }
                LaunchedEffect(identityRevision) {
                    val state = uiState.value
                    val config = state.config ?: return@LaunchedEffect
                    uiState.value = state.copy(config = config.withStoredIdentity(storedIdentity()))
                }
                val dispatch = { action: EasyTierDialogAction ->
                    handleDialogAction(action, uiState.value) { uiState.value = it }
                }

                EasyTierPanel(
                        state = uiState.value,
                        focusRequestGeneration = focusRequestGeneration,
                        onAction = dispatch
                )
            }
        }

        val dialog = ComponentDialog(activity, R.style.AppDialogStyle).apply {
            setContentView(composeView)
            // Keep this floating window's viewport stable while Compose scrolls the focused field.
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
            setOnShowListener {
                composeView.doOnLayout {
                    if (isShowing) {
                        composeView.requestFocus()
                        focusRequestGeneration++
                    }
                }
            }
        }
        currentDialog = dialog
        dialog.show()
        AppDialogStyler.applyCustomContent(dialog, activity)
    }

    private fun handleDialogAction(
            action: EasyTierDialogAction,
            state: EasyTierDialogUiState,
            updateState: (EasyTierDialogUiState) -> Unit
    ) {
        when (action) {
            is EasyTierDialogAction.SelectTab -> updateState(state.copy(selectedTab = action.tab))
            is EasyTierDialogAction.UpdateConfig -> updateState(state.copy(config = action.config))
            is EasyTierDialogAction.SetAdvancedExpanded -> updateState(state.copy(advancedExpanded = action.expanded))
            EasyTierDialogAction.RefreshStatus -> {
                runningManager?.refreshStatus()
                Toast.makeText(activity, R.string.easytier_status_refreshed, Toast.LENGTH_SHORT).show()
            }
            EasyTierDialogAction.ToggleService -> {
                if (EasyTierVpnService.isRequested) {
                    if (EasyTierVpnService.stop()) {
                        Toast.makeText(activity, R.string.easytier_stopped, Toast.LENGTH_SHORT).show()
                        currentDialog?.dismiss()
                    }
                } else {
                    val config = state.config?.withStoredIdentity(storedIdentity())?.withoutRemovedPeers() ?: return
                    if (!saveConfiguration(config, showToast = false)) return
                    vpnCallback.requestVpnPermission()
                    currentDialog?.dismiss()
                }
            }
            EasyTierDialogAction.SaveConfig -> {
                val config = state.config?.withStoredIdentity(storedIdentity())?.withoutRemovedPeers() ?: return
                if (!saveConfiguration(config, showToast = true)) return
                updateState(state.copy(config = config.copy(quickTile = tileEnabled(activity))))
            }
            EasyTierDialogAction.Close -> currentDialog?.dismiss()
        }
    }

    @Composable
    private fun EasyTierPanel(
            state: EasyTierDialogUiState,
            focusRequestGeneration: Int,
            onAction: (EasyTierDialogAction) -> Unit
    ) {
        val network = runningManager
        val requested by EasyTierVpnService.requested.collectAsState()
        val failedStop by EasyTierVpnService.failedStop.collectAsState()
        val accent = appAccentColor()
        val panel = colorResource(R.color.easytier_panel_background)
        val card = colorResource(R.color.easytier_section_background)
        val input = colorResource(R.color.easytier_input_background)
        val textPrimary = colorResource(R.color.easytier_text_primary)
        val textSecondary = colorResource(R.color.easytier_text_secondary)
        val initialFocusRequester = remember { FocusRequester() }
        val inputModeManager = LocalInputModeManager.current
        var initialFocusTargetLaidOut by remember { mutableStateOf(false) }
        var handledFocusRequestGeneration by remember { mutableIntStateOf(0) }

        LaunchedEffect(focusRequestGeneration, initialFocusTargetLaidOut) {
            if (initialFocusTargetLaidOut &&
                    focusRequestGeneration > handledFocusRequestGeneration) {
                inputModeManager.requestInputMode(InputMode.Keyboard)
                initialFocusRequester.requestFocus()
                handledFocusRequestGeneration = focusRequestGeneration
            }
        }

        // Pink accents that read fine on the dark panel lose contrast on the light one.
        val primary = if (panel.luminance() > 0.5f) lerp(accent, Color.Black, 0.3f) else accent

        MaterialTheme(
                colorScheme = darkColorScheme(
                        primary = primary,
                        surface = panel,
                        onSurface = textPrimary,
                        surfaceVariant = input,
                        onSurfaceVariant = textSecondary
                )
        ) {
            Box(modifier = Modifier.padding(10.dp)) {
                Surface(
                        modifier = Modifier
                                .widthIn(max = 560.dp)
                                .heightIn(max = 560.dp),
                        shape = AppShapes.medium,
                        color = panel,
                        tonalElevation = 0.dp,
                        shadowElevation = 12.dp
                ) {
                    Column(
                            modifier = Modifier.padding(18.dp)
                    ) {
                        Text(
                                text = stringResource(R.string.easytier_panel_title),
                                color = textPrimary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        TabRow(
                                selectedTabIndex = if (state.selectedTab == EasyTierTab.STATUS) 0 else 1,
                                containerColor = Color.Transparent,
                                contentColor = primary
                        ) {
                            Tab(
                                    selected = state.selectedTab == EasyTierTab.STATUS,
                                    onClick = { onAction(EasyTierDialogAction.SelectTab(EasyTierTab.STATUS)) },
                                    modifier = Modifier
                                            .focusRequester(initialFocusRequester)
                                            .onGloballyPositioned { initialFocusTargetLaidOut = true }
                                            .handleGamepadConfirm {
                                                onAction(EasyTierDialogAction.SelectTab(EasyTierTab.STATUS))
                                            },
                                    text = { Text(stringResource(R.string.easytier_tab_status)) }
                            )
                            Tab(
                                    selected = state.selectedTab == EasyTierTab.CONFIG,
                                    onClick = { onAction(EasyTierDialogAction.SelectTab(EasyTierTab.CONFIG)) },
                                    modifier = Modifier.handleGamepadConfirm {
                                        onAction(EasyTierDialogAction.SelectTab(EasyTierTab.CONFIG))
                                    },
                                    text = { Text(stringResource(R.string.easytier_tab_config)) }
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Box(
                                modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                        .heightIn(max = 360.dp)
                        ) {
                            when (state.selectedTab) {
                                EasyTierTab.STATUS -> EasyTierStatusTab(
                                        network,
                                        requested = requested != null,
                                        stopFailed = requested != null && requested == failedStop,
                                        onRefresh = { onAction(EasyTierDialogAction.RefreshStatus) }
                                )
                                EasyTierTab.CONFIG -> if (state.config == null) {
                                    Text(stringResource(R.string.easytier_secure_mode_save_failed))
                                } else EasyTierConfigTab(
                                        config = state.config,
                                        advancedExpanded = state.advancedExpanded,
                                        onConfigChange = { onAction(EasyTierDialogAction.UpdateConfig(it)) },
                                        onAdvancedExpandedChange = { onAction(EasyTierDialogAction.SetAdvancedExpanded(it)) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                    onClick = { onAction(EasyTierDialogAction.Close) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .handleGamepadConfirm { onAction(EasyTierDialogAction.Close) },
                                    shape = AppShapes.medium
                            ) {
                                Text(stringResource(R.string.dialog_button_close))
                            }
                            ComposeButton(
                                    onClick = { onAction(EasyTierDialogAction.SaveConfig) },
                                    enabled = state.config != null,
                                    modifier = Modifier
                                        .weight(1.25f)
                                        .handleGamepadConfirm { onAction(EasyTierDialogAction.SaveConfig) },
                                    shape = AppShapes.medium,
                                    colors = ButtonDefaults.buttonColors(
                                            containerColor = input,
                                            contentColor = textPrimary
                                    ),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(stringResource(R.string.config_sync_action_export), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            ComposeButton(
                                    onClick = { onAction(EasyTierDialogAction.ToggleService) },
                                    enabled = requested != null || state.config != null,
                                    modifier = Modifier
                                        .weight(1.25f)
                                        .handleGamepadConfirm { onAction(EasyTierDialogAction.ToggleService) },
                                    shape = AppShapes.medium,
                                    colors = ButtonDefaults.buttonColors(
                                            containerColor = accent,
                                            contentColor = colorResource(R.color.app_dialog_text_primary)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(
                                        stringResource(if (requested != null) R.string.dialog_button_stop else R.string.easytier_start_manual),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun EasyTierStatusTab(
            network: com.easytier.jni.EasyTierManager?,
            requested: Boolean,
            stopFailed: Boolean,
            onRefresh: () -> Unit
    ) {
        val statusJson = network?.latestNetworkInfoJson
        Column(
                modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (network == null && !requested) {
                EasyTierInfoCard {
                    Text(
                            text = stringResource(R.string.easytier_remote_streaming_tip),
                            color = colorResource(R.color.easytier_text_primary),
                            fontSize = 14.sp
                    )
                }
                return@Column
            }

            Text(
                    text = stringResource(when {
                        stopFailed -> R.string.easytier_stop_failed
                        network == null -> R.string.easytier_starting
                        else -> R.string.easytier_status_running
                    }),
                    color = colorResource(R.color.easytier_text_secondary),
                    fontSize = 13.sp
            )
            if (network == null) return@Column

            ComposeButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .handleGamepadConfirm(onRefresh),
                    shape = AppShapes.medium,
                    colors = ButtonDefaults.buttonColors(
                            containerColor = colorResource(R.color.easytier_input_background),
                            contentColor = colorResource(R.color.easytier_text_primary)
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(stringResource(R.string.easytier_refresh_status))
            }

            if (statusJson.isNullOrEmpty()) {
                EasyTierInfoCard {
                    Text(
                            text = stringResource(R.string.easytier_status_waiting),
                            color = colorResource(R.color.easytier_text_primary),
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                            text = stringResource(R.string.easytier_refresh_hint),
                            color = colorResource(R.color.easytier_text_secondary),
                            fontSize = 13.sp
                    )
                }
                return@Column
            }

            val displayInfo = remember(statusJson) {
                parseNetworkInfoForDialog(statusJson, instanceName)
            }

            EasyTierSectionTitle(stringResource(R.string.easytier_local_info))
            EasyTierInfoCard {
                EasyTierInfoRow(stringResource(R.string.easytier_hostname), displayInfo.hostname)
                EasyTierInfoRow(stringResource(R.string.easytier_virtual_ip), displayInfo.virtualIp)
                EasyTierInfoRow(stringResource(R.string.easytier_public_ip), displayInfo.publicIp)
                EasyTierInfoRow(stringResource(R.string.easytier_nat_type), displayInfo.natType)
            }

            EasyTierSectionTitle(stringResource(R.string.easytier_peers_count, displayInfo.finalPeerList.size))
            if (displayInfo.finalPeerList.isEmpty()) {
                EasyTierInfoCard {
                    Text(
                            text = stringResource(R.string.easytier_no_peers),
                            color = colorResource(R.color.easytier_text_secondary),
                            fontSize = 13.sp
                    )
                }
            } else {
                displayInfo.finalPeerList.forEach { peer ->
                    EasyTierPeerCard(peer)
                }
            }
        }
    }

    @Composable
    private fun EasyTierConfigTab(
            config: EasyTierConfigUiState,
            advancedExpanded: Boolean,
            onConfigChange: (EasyTierConfigUiState) -> Unit,
            onAdvancedExpandedChange: (Boolean) -> Unit
    ) {
        val invalidKey = remember(config.secureMode) { config.secureMode.hasInvalidPrivateKey() }
        val onSecureModeChange: (Boolean) -> Unit = toggle@{ enabled ->
            if (enabled && invalidKey) {
                Toast.makeText(activity, R.string.easytier_secure_mode_invalid_key, Toast.LENGTH_LONG).show()
                return@toggle
            }
            val mode = try {
                val candidate = config.secureMode.withEnabled(enabled)
                if (enabled && config.secureMode.localPrivateKey.isBlank()) {
                    // Commit only the identity. The switch and all form edits remain pending until Save or Start.
                    val (_, stored) = loadConfig(activity, candidate.localPrivateKey)
                    check(stored.pinsToConfirm.isEmpty() && !stored.secureMode.hasInvalidPrivateKey())
                    stored.secureMode.copy(enabled = true)
                } else candidate
            } catch (_: Exception) {
                null
            } catch (_: LinkageError) {
                null
            }
            if (mode == null) showSecurityError() else onConfigChange(config.copy(secureMode = mode))
        }

        Column(
                modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            EasyTierTextField(
                    label = stringResource(R.string.layout_dlg_easytier_panel_text_7095b),
                    value = config.networkName,
                    onValueChange = { onConfigChange(config.copy(networkName = it)) },
                    placeholder = stringResource(R.string.layout_dlg_easytier_panel_hint_99c30)
            )
            EasyTierTextField(
                    label = stringResource(R.string.layout_dlg_easytier_panel_text_89d10),
                    value = config.networkSecret,
                    onValueChange = { onConfigChange(config.copy(networkSecret = it)) }
            )
            EasyTierTextField(
                    label = stringResource(R.string.layout_dlg_easytier_panel_text_4af73),
                    value = config.ipv4,
                    onValueChange = { onConfigChange(config.copy(ipv4 = it)) },
                    placeholder = stringResource(R.string.layout_dlg_easytier_panel_hint_8913a)
            )
            EasyTierTextField(
                    label = stringResource(R.string.layout_dlg_easytier_panel_text_ed11e),
                    value = config.listeners,
                    onValueChange = { onConfigChange(config.copy(listeners = it)) },
                    placeholder = stringResource(R.string.layout_dlg_easytier_panel_hint_388a0),
                    minLines = 2
            )
            EasyTierTextField(
                    label = stringResource(R.string.layout_dlg_easytier_panel_text_89168),
                    value = config.peers,
                    onValueChange = { onConfigChange(config.withPeers(it)) },
                    placeholder = stringResource(R.string.layout_dlg_easytier_panel_hint_eabff),
                    minLines = 2
            )
            if (!advancedExpanded && config.pinsToConfirm.isNotEmpty()) {
                PeerPublicKeyFields(config, onConfigChange)
            }

            TextButton(
                    onClick = { onAdvancedExpandedChange(!advancedExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .handleGamepadConfirm {
                            onAdvancedExpandedChange(!advancedExpanded)
                        },
                    shape = AppShapes.medium
            ) {
                Text(stringResource(
                        if (advancedExpanded) R.string.easytier_hide_advanced_flags
                        else R.string.easytier_show_advanced_flags
                ))
            }

            if (advancedExpanded) {
                EasyTierSwitchSection(stringResource(R.string.layout_dlg_easytier_panel_text_e7e21))
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_4ad29), config.useSmoltcp) { onConfigChange(config.copy(useSmoltcp = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_6785a), config.latencyFirst) { onConfigChange(config.copy(latencyFirst = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_faebe), config.disableP2p) { onConfigChange(config.copy(disableP2p = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_fd3ab), config.privateMode) { onConfigChange(config.copy(privateMode = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_c2266), config.disableIpv6) { onConfigChange(config.copy(disableIpv6 = it)) }

                EasyTierSwitchSection(stringResource(R.string.layout_dlg_easytier_panel_text_416db))
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_93070), config.enableKcpProxy) { onConfigChange(config.copy(enableKcpProxy = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_6ea99), config.disableKcpInput) { onConfigChange(config.copy(disableKcpInput = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_6618e), config.enableQuicProxy) { onConfigChange(config.copy(enableQuicProxy = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_02eb9), config.disableQuicInput) { onConfigChange(config.copy(disableQuicInput = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_4b503), config.proxyForwardBySystem) { onConfigChange(config.copy(proxyForwardBySystem = it)) }

                EasyTierSwitchSection(stringResource(R.string.layout_dlg_easytier_panel_text_9c403))
                EasyTierSwitchRow(stringResource(R.string.easytier_auto_start), config.autoStart) { onConfigChange(config.copy(autoStart = it)) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    EasyTierSwitchRow(stringResource(R.string.easytier_quick_tile), config.quickTile) { onConfigChange(config.copy(quickTile = it)) }
                }
                SecureModeSettings(config.secureMode, invalidKey, onSecureModeChange) { replacement ->
                    onConfigChange(config.copy(secureMode = replacement))
                }
                PeerPublicKeyFields(config, onConfigChange)
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_e7fa3), config.disableEncryption) { onConfigChange(config.copy(disableEncryption = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_c5d9c), config.disableUdpHolePunching) { onConfigChange(config.copy(disableUdpHolePunching = it)) }
                EasyTierSwitchRow(stringResource(R.string.layout_dlg_easytier_panel_text_8ccac), config.disableSymHolePunching) { onConfigChange(config.copy(disableSymHolePunching = it)) }
            }
        }
    }

    @Composable
    private fun PeerPublicKeyFields(config: EasyTierConfigUiState, onConfigChange: (EasyTierConfigUiState) -> Unit) {
        val pending = config.withoutRemovedPeers().pinsToConfirm
        if (config.secureMode.enabled || pending.isNotEmpty()) {
            for (address in config.peers.peerAddresses()) {
                if (!config.secureMode.enabled && address.uri !in pending) continue
                key(address) {
                    Text(address.uri, color = colorResource(R.color.easytier_text_secondary), fontSize = 12.sp)
                    EasyTierTextField(
                            label = stringResource(R.string.easytier_secure_mode_peer_public_keys),
                            value = config.peerPublicKeys[address].orEmpty(),
                            singleLine = true,
                            onValueChange = { value ->
                                val keys = if (value.isBlank()) config.peerPublicKeys - address
                                        else config.peerPublicKeys + (address to value.trim())
                                onConfigChange(config.copy(peerPublicKeys = keys))
                            }
                    )
                }
            }
            if (pending.isNotEmpty()) {
                val confirmPins = { onConfigChange(config.copy(pinsToConfirm = config.pinsToConfirm - pending)) }
                Text(stringResource(R.string.easytier_secure_mode_verify_pins, pending.joinToString(", ")))
                TextButton(onClick = confirmPins, modifier = Modifier.handleGamepadConfirm(confirmPins)) {
                    Text(stringResource(R.string.dialog_button_ok))
                }
            }
        }
    }

    private enum class SecurityPage { HELP, KEY, REPLACE }

    @Composable
    private fun SecureModeSettings(
            mode: EasyTierSecureModeConfig,
            invalidKey: Boolean,
            onToggle: (Boolean) -> Unit,
            onReplace: (EasyTierSecureModeConfig) -> Unit
    ) {
        var page by remember { mutableStateOf<SecurityPage?>(null) }
        val helpFocus = remember { FocusRequester() }
        val keyFocus = remember { FocusRequester() }
        val helpLabel = stringResource(R.string.easytier_secure_mode_help_button_description)
        val primary = MaterialTheme.colorScheme.primary
        val openHelp = { page = SecurityPage.HELP }
        val openKey = { page = SecurityPage.KEY }
        Column(Modifier.fillMaxWidth().background(colorResource(R.color.easytier_section_background), AppShapes.small)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.easytier_secure_mode), fontSize = 13.sp,
                            color = colorResource(R.color.easytier_text_primary), modifier = Modifier.weight(1f, fill = false))
                    IconButton(onClick = openHelp, modifier = Modifier.focusRequester(helpFocus)
                            .semantics { contentDescription = helpLabel }.handleGamepadConfirm(openHelp)) {
                        Box(Modifier.size(21.dp).border(1.5.dp, primary, CircleShape), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.easytier_secure_mode_help_button), color = primary,
                                    fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 16.sp)
                        }
                    }
                }
                AppSwitch(checked = mode.enabled, onCheckedChange = onToggle,
                        modifier = Modifier.handleGamepadConfirm { onToggle(!mode.enabled) })
            }
            if (mode.enabled || invalidKey) {
                TextButton(onClick = openKey, shape = AppShapes.small,
                        modifier = Modifier.fillMaxWidth().focusRequester(keyFocus).handleGamepadConfirm(openKey),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(stringResource(R.string.easytier_secure_mode_public_key), modifier = Modifier.weight(1f))
                    Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null)
                }
            }
        }
        val visible = page ?: return
        val dismiss: () -> Unit = {
            if (visible == SecurityPage.REPLACE) {
                openKey()
            } else {
                page = null
                if (visible == SecurityPage.HELP || !mode.enabled && !invalidKey) helpFocus.requestFocus()
                else keyFocus.requestFocus()
            }
        }
        ComposeDialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val screen = LocalConfiguration.current
            val compact = screen.screenHeightDp < 470 && screen.screenWidthDp >= 480
            val firstFocus = remember(visible) { FocusRequester() }
            var ready by remember(visible) { mutableStateOf(false) }
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(ready, visible) {
                if (ready) {
                    inputMode.requestInputMode(InputMode.Keyboard)
                    firstFocus.requestFocus()
                }
            }
            val initial = Modifier.focusRequester(firstFocus).onGloballyPositioned { ready = true }
            val title = when (visible) {
                SecurityPage.HELP -> helpLabel
                SecurityPage.KEY -> stringResource(R.string.easytier_secure_mode_public_key)
                SecurityPage.REPLACE -> stringResource(R.string.easytier_secure_mode_replace)
            }
            Surface(
                    color = colorResource(R.color.easytier_panel_background).copy(alpha = 1f),
                    contentColor = colorResource(R.color.easytier_text_primary),
                    shape = AppShapes.overlay,
                    modifier = Modifier.padding(16.dp).widthIn(max = if (compact && visible == SecurityPage.KEY) 560.dp else 380.dp)
                            .fillMaxWidth().onPreviewKeyEvent {
                                val event = it.nativeKeyEvent
                                UiDismissKeyHandler.handle(event.action, event.keyCode, dismiss)
                            }
            ) {
                key(visible) {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f))
                            if (visible == SecurityPage.KEY) {
                                IconButton(onClick = dismiss, modifier = Modifier.handleGamepadConfirm(dismiss)) {
                                    Icon(painterResource(R.drawable.ic_about_close),
                                            contentDescription = stringResource(R.string.dialog_button_close))
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        when (visible) {
                            SecurityPage.HELP -> {
                                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                                    Text(stringResource(R.string.easytier_secure_mode_help), fontSize = 14.sp, lineHeight = 21.sp)
                                    Spacer(Modifier.height(12.dp))
                                    Text(stringResource(R.string.easytier_secure_mode_peer_config_help),
                                            fontSize = 13.sp, lineHeight = 19.sp, color = colorResource(R.color.easytier_text_secondary))
                                }
                                TextButton(onClick = dismiss, modifier = initial.align(Alignment.End).handleGamepadConfirm(dismiss)) {
                                    Text(stringResource(R.string.dialog_button_ok))
                                }
                            }
                            SecurityPage.KEY -> PublicKeyDetails(
                                    publicKey = if (invalidKey) null else mode.localPublicKey,
                                    compact = compact,
                                    initial = initial,
                                    replace = { page = SecurityPage.REPLACE }
                            )
                            SecurityPage.REPLACE -> {
                                val active by EasyTierVpnService.requested.collectAsState()
                                Text(stringResource(if (active != null) R.string.easytier_secure_mode_stop_first
                                        else R.string.easytier_secure_mode_replace_warning),
                                        fontSize = 14.sp, lineHeight = 21.sp,
                                        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
                                val replace: () -> Unit = {
                                    if (page == SecurityPage.REPLACE) {
                                        rotateSecureModeIdentity(mode)?.let {
                                            onReplace(it)
                                            openKey()
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = dismiss, modifier = initial.handleGamepadConfirm(dismiss)) {
                                        Text(stringResource(R.string.dialog_button_cancel))
                                    }
                                    Spacer(Modifier.weight(1f))
                                    if (active == null) {
                                        TextButton(onClick = replace, modifier = Modifier.handleGamepadConfirm(replace)) {
                                            Text(stringResource(R.string.easytier_secure_mode_replace),
                                                    color = colorResource(R.color.easytier_warning))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun PublicKeyDetails(
            publicKey: String?,
            compact: Boolean,
            initial: Modifier,
            replace: () -> Unit
    ) {
        val primary = MaterialTheme.colorScheme.primary
        val qr = remember(publicKey) { publicKey?.let { createSecureModeQrBitmap(it) } }
        val size = if (compact) (LocalConfiguration.current.screenHeightDp - 132).coerceIn(96, 200).dp else 202.dp
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (compact && qr != null) PublicKeyQr(qr, size)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (publicKey == null) {
                    Text(stringResource(R.string.easytier_secure_mode_invalid_key), fontSize = 14.sp)
                } else {
                    if (qr == null) {
                        Text(stringResource(R.string.easytier_secure_mode_qr_failed))
                    } else if (!compact) {
                        PublicKeyQr(qr, size)
                    }
                    SelectionContainer {
                        Text(publicKey, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodySmall.copy(
                                        textDirection = TextDirection.Ltr, lineBreak = LineBreak.Heading),
                                fontSize = 13.sp, lineHeight = 18.sp)
                    }
                    val copyKey = { copySecureModePublicKey(publicKey) }
                    ComposeButton(onClick = copyKey, shape = AppShapes.medium,
                            colors = ButtonDefaults.buttonColors(containerColor = primary,
                                    contentColor = if (primary.luminance() > 0.18f) Color.Black else Color.White),
                            modifier = initial.fillMaxWidth().handleGamepadConfirm(copyKey)) {
                        Text(stringResource(R.string.easytier_secure_mode_copy_public_key))
                    }
                }
                TextButton(onClick = replace, modifier = (if (publicKey == null) initial else Modifier)
                        .handleGamepadConfirm(replace)) {
                    Text(stringResource(R.string.easytier_secure_mode_replace),
                            color = colorResource(R.color.easytier_text_secondary))
                }
            }
        }
    }

    @Composable
    private fun PublicKeyQr(bitmap: Bitmap, size: Dp) {
        Image(bitmap = bitmap.asImageBitmap(), filterQuality = FilterQuality.None,
                contentDescription = stringResource(R.string.easytier_secure_mode_qr_description),
                modifier = Modifier.size(size).background(Color.White, AppShapes.medium).padding(4.dp))
    }

    @Composable
    private fun EasyTierInfoCard(content: @Composable () -> Unit) {
        Card(
                colors = CardDefaults.cardColors(containerColor = colorResource(R.color.easytier_section_background)),
                shape = AppShapes.small,
                modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                    modifier = Modifier.padding(12.dp),
                    content = { content() }
            )
        }
    }

    @Composable
    private fun EasyTierPeerCard(peer: FinalPeerInfo) {
        val titleColor = if (!peer.isInSameSubnet) {
            colorResource(R.color.easytier_warning)
        } else {
            colorResource(R.color.easytier_text_primary)
        }
        EasyTierInfoCard {
            Text(
                    text = peerTitle(peer),
                    color = titleColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(8.dp))
            EasyTierInfoRow(stringResource(R.string.easytier_virtual_ip), peer.virtualIp)
            EasyTierInfoRow(stringResource(R.string.easytier_nat_type), peer.natType)
            EasyTierInfoRow(
                    stringResource(if (peer.isDirectConnection) R.string.easytier_physical_address else R.string.easytier_next_hop),
                    peer.connectionDetails
            )
            EasyTierInfoRow(stringResource(R.string.easytier_latency), peer.latency)
            EasyTierInfoRow(stringResource(R.string.easytier_traffic), peer.traffic)
        }
    }

    private fun peerTitle(peer: FinalPeerInfo): String {
        return when {
            !peer.isInSameSubnet -> "${peer.hostname} (${activity.getString(R.string.easytier_subnet_mismatch)}!)"
            !peer.isDirectConnection -> "${peer.hostname} (${activity.getString(R.string.easytier_relayed)})"
            else -> peer.hostname
        }
    }

    @Composable
    private fun EasyTierInfoRow(label: String, value: String?) {
        Row(
                modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
        ) {
            Text(
                    text = label,
                    color = colorResource(R.color.easytier_text_primary),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(104.dp)
            )
            Text(
                    text = value ?: stringResource(R.string.easytier_unknown),
                    color = colorResource(R.color.easytier_text_secondary),
                    fontSize = 12.5.sp,
                    modifier = Modifier.weight(1f)
            )
        }
    }

    @Composable
    private fun EasyTierSectionTitle(title: String) {
        Text(
                text = title,
                color = colorResource(R.color.easytier_text_primary),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp)
        )
    }

    @Composable
    private fun EasyTierTextField(
            label: String,
            value: String,
            onValueChange: (String) -> Unit,
            placeholder: String = "",
            minLines: Int = 1,
            singleLine: Boolean = false
    ) {
        OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(label) },
                placeholder = {
                    if (placeholder.isNotBlank()) {
                        Text(placeholder)
                    }
                },
                minLines = minLines,
                singleLine = singleLine,
                modifier = Modifier.fillMaxWidth(),
                shape = AppShapes.small
        )
    }

    @Composable
    private fun EasyTierSwitchSection(title: String) {
        Text(
                text = title,
                color = colorResource(R.color.easytier_text_secondary),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
        )
    }

    @Composable
    private fun EasyTierSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
        Row(
                modifier = Modifier
                        .fillMaxWidth()
                        .background(colorResource(R.color.easytier_section_background), AppShapes.small)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                    text = label,
                    color = colorResource(R.color.easytier_text_primary),
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(10.dp))
            AppSwitch(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    modifier = Modifier.handleGamepadConfirm { onCheckedChange(!checked) }
            )
        }
    }

    // ==================== 配置管理 ====================

    private fun storedIdentity(): EasyTierSecureModeConfig {
        val toml = prefs.getString(KEY_TOML_CONFIG, null) ?: Defaults.defaultConfig
        return EasyTierTomlCodec.parseConfig(toml).secureMode
    }

    private fun loadConfigurationState(): EasyTierConfigUiState? = try {
        loadConfig(activity).second.copy(
                autoStart = prefs.getBoolean(KEY_AUTO_START, false), quickTile = tileEnabled(activity))
    } catch (_: Exception) {
        showSecurityError()
        null
    } catch (_: LinkageError) {
        showSecurityError()
        null
    }

    private fun showSecurityError() {
        Toast.makeText(activity, R.string.easytier_secure_mode_save_failed, Toast.LENGTH_LONG).show()
    }

    private fun rotateSecureModeIdentity(current: EasyTierSecureModeConfig): EasyTierSecureModeConfig? {
        if (EasyTierVpnService.isRequested) return null
        return try {
            val (original, saved) = loadConfig(activity)
            if (saved.pinsToConfirm.isNotEmpty()) {
                Toast.makeText(activity, saved.startError(activity), Toast.LENGTH_LONG).show()
                return null
            }
            check(saved.secureMode.localPrivateKey == current.localPrivateKey)
            val updated = EasyTierTomlCodec.rotateIdentity(original)
            val config = EasyTierTomlCodec.parseConfig(updated)
            check(storeConfig(prefs, updated, EasyTierTomlCodec.securityBackup(config)))
            identityRevision++
            config.secureMode.copy(enabled = current.enabled)
        } catch (_: Exception) {
            showSecurityError()
            null
        } catch (_: LinkageError) {
            showSecurityError()
            null
        }
    }

    private fun copySecureModePublicKey(publicKey: String) {
        val message = try {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("EasyTier public key", publicKey))
            R.string.easytier_secure_mode_public_key_copied
        } catch (_: RuntimeException) {
            R.string.easytier_secure_mode_copy_failed
        }
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    private object Defaults {
        val defaultConfig = "instance_name = \"Default\"\n" +
                "hostname = \"moonlight-V+\"\n" +
                "ipv4 = \"10.0.0.1/24\"\n" +
                "dhcp = false\n" +
                "listeners = [\"tcp://0.0.0.0:11010\", \"udp://0.0.0.0:11010\", \"wg://0.0.0.0:11011\"]\n" +
                "rpc_portal = \"0.0.0.0:0\"\n" +
                "\n" +
                "[network_identity]\n" +
                "network_name = \"easytier\"\n" +
                "network_secret = \"\"\n" +
                "\n" +
                "[[peer]]\n" +
                "uri = \"tcp://public.easytier.top:11010\"\n" +
                "\n" +
                "[flags]\n"
    }

    private fun saveConfiguration(config: EasyTierConfigUiState, showToast: Boolean): Boolean {
        val error = config.startError(activity)
        if (error != null) {
            Toast.makeText(activity, error, Toast.LENGTH_LONG).show()
            return false
        }
        val previous = prefs.getString(KEY_TOML_CONFIG, null) ?: Defaults.defaultConfig
        val networkConfig = config.copy(autoStart = false, quickTile = false)
        val changed = networkConfig != EasyTierTomlCodec.parseConfig(previous)
        val backup = EasyTierTomlCodec.securityBackup(networkConfig)
        val previousBackup = prefs.getString(KEY_SECURITY_BACKUP, null).orEmpty()
        val backupChanged = backup != previousBackup
        val launchChanged = config.autoStart != prefs.getBoolean(KEY_AUTO_START, false)
        if (changed || launchChanged || backupChanged) {
            val toml = if (changed) EasyTierTomlCodec.build(networkConfig) else previous
            val saved = storeConfig(prefs, toml, backup, config.autoStart)
            if (!saved) {
                val canStart = !showToast && !changed && !launchChanged &&
                        EasyTierTomlCodec.canStartFromStorage(previous, previousBackup, networkConfig)
                if (!canStart) {
                    showSecurityError()
                    return false
                }
            }
        }
        val stopRequired = changed || EasyTierVpnService.failedStop.value != null
        val stopped = !stopRequired || EasyTierVpnService.stop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && config.quickTile != tileEnabled(activity)) {
            try {
                activity.packageManager.setComponentEnabledSetting(tileComponent(activity),
                        if (config.quickTile) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP)
            } catch (failure: RuntimeException) {
                LimeLog.warning("Unable to change the EasyTier tile setting: " + failure.javaClass.simpleName)
                Toast.makeText(activity, R.string.easytier_tile_unavailable, Toast.LENGTH_LONG).show()
                return stopped
            }
            prefs.edit().putBoolean(KEY_TILE_OFFER_PENDING, config.quickTile).apply()
        }
        if (!stopped) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && config.quickTile && showToast &&
                prefs.getBoolean(KEY_TILE_OFFER_PENDING, false)) {
            prefs.edit().remove(KEY_TILE_OFFER_PENDING).apply()
            EasyTierTileService.offerTile(activity)
        }

        if (showToast) {
            Toast.makeText(activity, R.string.easytier_config_saved, Toast.LENGTH_LONG).show()
        }
        return true
    }

    // ==================== 状态管理 ====================

    private fun parseNetworkInfoForDialog(jsonString: String, instanceName: String): EasyTierDisplayInfo {
        val displayInfo = EasyTierDisplayInfo()
        try {
            val root = JSONObject(jsonString)
            val instance = resolveInstanceInfo(root, instanceName)
                    ?: throw IllegalStateException("No EasyTier network info instance found")

            // 解析本机信息
            val myNode = instance.getJSONObject("my_node_info")
            var myIp: String? = null
            var myPrefix = 0
            displayInfo.hostname = myNode.getString("hostname")
            displayInfo.version = myNode.getString("version")

            val virtualIpv4 = myNode.optJSONObject("virtual_ipv4")
            if (virtualIpv4 != null) {
                myPrefix = virtualIpv4.getInt("network_length")
                myIp = ipFromInt(virtualIpv4.getJSONObject("address").getInt("addr"))
                displayInfo.virtualIp = "$myIp/$myPrefix"
            } else {
                displayInfo.virtualIp = activity.getString(R.string.easytier_loading)
            }

            val stunInfo = myNode.getJSONObject("stun_info")
            val publicIps = stunInfo.optJSONArray("public_ip")
            if (publicIps != null && publicIps.length() > 0) {
                val ipBuilder = StringBuilder()
                for (i in 0 until publicIps.length()) {
                    if (i > 0) ipBuilder.append("\n")
                    ipBuilder.append(publicIps.getString(i))
                }
                displayInfo.publicIp = ipBuilder.toString()
            } else {
                displayInfo.publicIp = activity.getString(R.string.easytier_unknown)
            }

            displayInfo.natType = parseNatType(stunInfo.getInt("udp_nat_type"))

            // 解析路由和对等连接
            val routesMap = parseRoutesToMap(instance.getJSONArray("routes"))
            val peersMap = parsePeersToMap(instance.getJSONArray("peers"))

            val finalPeerList = ArrayList<FinalPeerInfo>()
            for (route in routesMap.values) {
                var inSameSubnet = true
                if (myIp != null && myPrefix > 0 && route.virtualIp != activity.getString(R.string.easytier_none)) {
                    inSameSubnet = isInSameSubnet(myIp, route.virtualIp, myPrefix)
                }

                val peerConn = peersMap[route.peerId]

                if (peerConn != null) {
                    // 直接连接
                    finalPeerList.add(FinalPeerInfo(
                            route.hostname,
                            route.virtualIp,
                            true,
                            inSameSubnet,
                            peerConn.physicalAddr,
                            "${peerConn.latencyUs / 1000} ms",
                            "${formatBytes(peerConn.rxBytes)} / ${formatBytes(peerConn.txBytes)}",
                            route.version,
                            route.natType,
                            route.cost,
                            route.nextHopPeerId,
                            route.peerId,
                            route.instId
                    ))
                } else {
                    // 中继路由
                    val nextHop = routesMap[route.nextHopPeerId]
                    val nextHopHostname = nextHop?.hostname ?: activity.getString(R.string.easytier_unknown)
                    finalPeerList.add(FinalPeerInfo(
                            route.hostname,
                            route.virtualIp,
                            false,
                            inSameSubnet,
                            activity.getString(R.string.easytier_via_peer, nextHopHostname),
                            activity.getString(R.string.easytier_path_latency, route.pathLatency),
                            activity.getString(R.string.easytier_unknown),
                            route.version,
                            route.natType,
                            route.cost,
                            route.nextHopPeerId,
                            route.peerId,
                            route.instId
                    ))
                }
            }

            finalPeerList.sortBy { it.hostname }
            displayInfo.finalPeerList = finalPeerList

        } catch (e: Exception) {
            LimeLog.warning("解析JSON失败:$e")
            displayInfo.hostname = activity.getString(R.string.easytier_parse_error)
            displayInfo.version = e.message
        }
        return displayInfo
    }

    // ==================== 工具方法 ====================

    private fun resolveInstanceInfo(root: JSONObject, preferredName: String): JSONObject? {
        val instances = root.optJSONObject("map") ?: return null
        instances.optJSONObject(preferredName)?.let { return it }

        val keys = instances.keys()
        while (keys.hasNext()) {
            val fallbackName = keys.next()
            val fallback = instances.optJSONObject(fallbackName)
            if (fallback != null) {
                LimeLog.warning("EasyTier instance '$preferredName' not found; using '$fallbackName'")
                return fallback
            }
        }

        return null
    }

    private fun ipFromInt(addr: Int): String {
        return "${(addr ushr 24) and 0xFF}.${(addr ushr 16) and 0xFF}.${(addr ushr 8) and 0xFF}.${addr and 0xFF}"
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val exp = (Math.log(bytes.toDouble()) / Math.log(1024.0)).toInt()
        val pre = "KMGTPE"[exp - 1]
        return String.format(java.util.Locale.US, "%.1f %sB", bytes / Math.pow(1024.0, exp.toDouble()), pre)
    }

    private fun parseNatType(typeCode: Int): String {
        return when (typeCode) {
            0 -> activity.getString(R.string.easytier_nat_unknown)
            1 -> activity.getString(R.string.easytier_nat_open_internet)
            2 -> activity.getString(R.string.easytier_nat_no_pat)
            3 -> activity.getString(R.string.easytier_nat_full_cone)
            4 -> activity.getString(R.string.easytier_nat_restricted_cone)
            5 -> activity.getString(R.string.easytier_nat_port_restricted)
            6 -> activity.getString(R.string.easytier_nat_symmetric)
            7 -> activity.getString(R.string.easytier_nat_symmetric_udp_firewall)
            8 -> activity.getString(R.string.easytier_nat_symmetric_easy_inc)
            9 -> activity.getString(R.string.easytier_nat_symmetric_easy_dec)
            else -> activity.getString(R.string.easytier_nat_other, typeCode)
        }
    }

    private fun isInSameSubnet(ip1: String, ip2: String, prefix: Int): Boolean {
        try {
            val ip1Int = ipToInt(ip1)
            val ip2Int = ipToInt(ip2)
            val mask = -1 shl (32 - prefix)
            val network1 = ip1Int and mask
            val network2 = ip2Int and mask
            return network1 == network2
        } catch (e: Exception) {
            LimeLog.warning("未能检查子网的IP：$ip1, $ip2$e")
            return false
        }
    }

    private fun ipToInt(ip: String): Int {
        val parts = ip.split(".")
        return (parts[0].toInt() shl 24) or
                (parts[1].toInt() shl 16) or
                (parts[2].toInt() shl 8) or
                parts[3].toInt()
    }

    private fun parseRoutesToMap(routesJson: JSONArray): Map<Long, RouteData> {
        val map = HashMap<Long, RouteData>()
        for (i in 0 until routesJson.length()) {
            val route = routesJson.getJSONObject(i)
            val peerId = route.getLong("peer_id")
            val ipv4AddrJson = route.optJSONObject("ipv4_addr")
            val virtualIp = if (ipv4AddrJson != null) ipFromInt(ipv4AddrJson.getJSONObject("address").getInt("addr")) else activity.getString(R.string.easytier_none)

            map[peerId] = RouteData(
                    peerId,
                    route.getString("hostname"),
                    virtualIp,
                    route.getLong("next_hop_peer_id"),
                    route.getInt("path_latency"),
                    route.getInt("cost"),
                    route.getString("version"),
                    parseNatType(route.getJSONObject("stun_info").getInt("udp_nat_type")),
                    route.getString("inst_id")
            )
        }
        return map
    }

    private fun parsePeersToMap(peersJson: JSONArray): Map<Long, PeerConnectionData> {
        val map = HashMap<Long, PeerConnectionData>()
        for (i in 0 until peersJson.length()) {
            val peer = peersJson.getJSONObject(i)
            val conns = peer.getJSONArray("conns")
            if (conns.length() > 0) {
                val conn = conns.getJSONObject(0)
                val peerId = conn.getLong("peer_id")
                map[peerId] = PeerConnectionData(
                        peerId,
                        conn.getJSONObject("tunnel").getJSONObject("remote_addr").getString("url"),
                        conn.getJSONObject("stats").getLong("latency_us"),
                        conn.getJSONObject("stats").getLong("rx_bytes"),
                        conn.getJSONObject("stats").getLong("tx_bytes")
                )
            }
        }
        return map
    }

    // ==================== 内部数据类 ====================

    private class EasyTierDisplayInfo {
        var hostname: String? = null
        var version: String? = null
        var virtualIp: String? = null
        var publicIp: String? = null
        var natType: String? = null
        var finalPeerList: List<FinalPeerInfo> = ArrayList()
    }

    private class FinalPeerInfo(
            val hostname: String,
            val virtualIp: String?,
            val isDirectConnection: Boolean,
            val isInSameSubnet: Boolean,
            val connectionDetails: String?,
            val latency: String?,
            val traffic: String?,
            val version: String?,
            val natType: String?,
            val routeCost: Int,
            val nextHopPeerId: Long,
            val peerId: Long,
            val instId: String?
    )

    private class RouteData(
            val peerId: Long,
            val hostname: String,
            val virtualIp: String,
            val nextHopPeerId: Long,
            val pathLatency: Int,
            val cost: Int,
            val version: String,
            val natType: String,
            val instId: String
    )

    private class PeerConnectionData(
            val peerId: Long,
            val physicalAddr: String,
            val latencyUs: Long,
            val rxBytes: Long,
            val txBytes: Long
    )

    private val prefs get() = activity.getSharedPreferences(EASYTIER_PREFS, Context.MODE_PRIVATE)

    internal class ConfigException(val userMessage: String) : IllegalStateException("Invalid EasyTier configuration")

    companion object {
        // Separate PcView instances can have open panels with independent drafts.
        private var identityRevision by mutableIntStateOf(0)
        private const val KEY_AUTO_START = "auto_start_on_app_launch"
        private const val KEY_TILE_OFFER_PENDING = "pending_tile_offer"

        private fun EasyTierConfigUiState.startError(context: Context): String? = when {
            pinsToConfirm.isNotEmpty() -> context.getString(R.string.easytier_secure_mode_verify_pins,
                    pinsToConfirm.joinToString(", "))
            secureMode.enabled && secureMode.hasInvalidPrivateKey() -> context.getString(R.string.easytier_secure_mode_invalid_key)
            else -> null
        }

        internal fun readConfig(context: Context): String {
            val (toml, config) = loadConfig(context)
            val error = config.startError(context)
            if (error != null) throw ConfigException(error)
            return toml
        }

        private fun loadConfig(context: Context, newPrivateKey: String = ""): Pair<String, EasyTierConfigUiState> {
            val prefs = context.getSharedPreferences(EASYTIER_PREFS, Context.MODE_PRIVATE)
            val toml = prefs.getString(KEY_TOML_CONFIG, null) ?: Defaults.defaultConfig
            val backup = prefs.getString(KEY_SECURITY_BACKUP, null).orEmpty()
            val legacyKey = prefs.getString(KEY_SECURE_MODE_PRIVATE_KEY, null).orEmpty()
            val result = EasyTierTomlCodec.recoverConfig(toml, backup, legacyKey.ifBlank { newPrivateKey })
            val (restored, config) = result
            if (config.pinsToConfirm.isNotEmpty() || config.secureMode.hasInvalidPrivateKey()) return result
            val updatedBackup = EasyTierTomlCodec.securityBackup(config)
            if (restored != toml || backup != updatedBackup) {
                val saved = storeConfig(prefs, restored, updatedBackup)
                // A missing recovery copy must not block an already durable configuration.
                check(saved || restored == toml)
            }
            return result
        }

        private fun storeConfig(prefs: SharedPreferences, toml: String, backup: String,
                                autoStart: Boolean = prefs.getBoolean(KEY_AUTO_START, false)): Boolean {
            val oldToml = prefs.getString(KEY_TOML_CONFIG, null)
            val oldBackup = prefs.getString(KEY_SECURITY_BACKUP, null)
            val oldAutoStart = prefs.getBoolean(KEY_AUTO_START, false)
            val success = prefs.edit()
                    .putBoolean(KEY_AUTO_START, autoStart)
                    .putString(KEY_TOML_CONFIG, toml)
                    .putString(KEY_SECURITY_BACKUP, backup)
                    .commit()
            if (!success) {
                // SharedPreferences updates its in-memory map even if the disk write fails.
                prefs.edit().putBoolean(KEY_AUTO_START, oldAutoStart)
                        .putString(KEY_TOML_CONFIG, oldToml).putString(KEY_SECURITY_BACKUP, oldBackup).apply()
            } else if (prefs.contains(KEY_SECURE_MODE_PRIVATE_KEY)) {
                prefs.edit().remove(KEY_SECURE_MODE_PRIVATE_KEY).remove("secure_mode_public_key")
                        .remove("secure_mode_enabled").apply()
            }
            return success
        }

        private val runningManager get() = EasyTierVpnService.manager

        internal fun tileComponent(context: Context) = ComponentName(context, "com.limelight.utils.easytier.EasyTierTileService")

        internal fun tileEnabled(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            return try {
                context.packageManager.getComponentEnabledSetting(tileComponent(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } catch (failure: RuntimeException) {
                LimeLog.warning("Unable to read the EasyTier tile setting: " + failure.javaClass.simpleName)
                false
            }
        }

        private const val TAG = "EasyTierController"
        private const val EASYTIER_PREFS = "easytier_preferences"
        private const val KEY_TOML_CONFIG = "toml_config_string"
        private const val KEY_SECURITY_BACKUP = "saved_security_toml"
        private const val KEY_SECURE_MODE_PRIVATE_KEY = "secure_mode_private_key"
    }
}

private fun createSecureModeQrBitmap(publicKey: String): Bitmap? = runCatching {
    val matrix = QRCodeWriter().encode(publicKey, BarcodeFormat.QR_CODE, 360, 360)
    BarcodeEncoder().createBitmap(matrix)
}.getOrNull()
