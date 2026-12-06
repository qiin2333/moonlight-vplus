package com.limelight

import android.app.Dialog
import android.content.Context
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.limelight.computers.ComputerManagerService.ComputerManagerBinder
import com.limelight.computers.RouteProbeResult
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import com.limelight.nvstream.http.parseRouteAddress
import com.limelight.ui.UiDismissKeyHandler
import com.limelight.ui.theme.AppShapes
import com.limelight.utils.AppActionSheet
import com.limelight.utils.NetHelper
import com.limelight.utils.appAccentSoftColor
import com.limelight.utils.easytier.isTemporaryDirectEndpoint
import com.limelight.utils.easytier.LanDirectRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@StringRes
internal fun routeAddressError(input: String): Int {
    val literal = input.trim().removePrefix("[").substringBefore('%')
    return if ('%' in input && ':' in literal && NetHelper.isIpLiteral(literal)) {
        R.string.host_route_ipv6_zone
    } else R.string.host_route_invalid
}

internal fun ComputerDetails.selectableHostRoutes(): List<HostRoute> =
    knownRoutes().filterNot { isTemporaryDirectEndpoint(it.endpoint) }

internal fun hostRoutePreferenceName(context: Context, computer: ComputerDetails): String {
    val route = computer.selectableHostRoutes().firstOrNull { it.endpoint == computer.preferredRoute }
    return route?.let { it.label ?: it.endpoint.toString() } ?: context.getString(R.string.host_route_auto)
}

internal fun HostRoute.displayName(context: Context): String = label ?: when {
    RouteSource.LOCAL in sources || RouteSource.MDNS in sources -> context.getString(R.string.address_local)
    RouteSource.MANUAL in sources -> context.getString(R.string.address_manual)
    RouteSource.REMOTE in sources || RouteSource.STUN in sources -> context.getString(R.string.address_remote)
    ':' in endpoint.host -> context.getString(R.string.address_ipv6)
    else -> context.getString(R.string.host_route_last_used)
}

private enum class RoutePage { LIST, ADD, MANAGE, EDIT, REMOVE }

internal fun showHostRouteSheet(context: Context, computer: ComputerDetails, binder: ComputerManagerBinder,
                                onDismiss: () -> Unit): Dialog {
    val uuid = requireNotNull(computer.uuid)
    lateinit var dialog: Dialog
    var page by mutableStateOf(RoutePage.LIST)
    var writing by mutableStateOf(false)
    fun goBack() {
        if (writing) return
        when (page) {
            RoutePage.LIST -> dialog.cancel()
            RoutePage.EDIT, RoutePage.REMOVE -> page = RoutePage.MANAGE
            else -> page = RoutePage.LIST
        }
    }
    dialog = AppActionSheet.showCustom(context) {
        val scope = rememberCoroutineScope()
        var host by remember { mutableStateOf(computer) }
        var managedEndpoint by remember { mutableStateOf<RouteEndpoint?>(null) }
        var results by remember { mutableStateOf(emptyMap<RouteEndpoint, RouteProbeResult>()) }
        var revision by remember { mutableIntStateOf(0) }
        var checking by remember { mutableStateOf(true) }
        val routes = remember(host) { host.selectableHostRoutes() }
        val managed = routes.firstOrNull { it.endpoint == managedEndpoint }
        val preferred = host.preferredRoute?.takeIf { endpoint -> routes.any { it.endpoint == endpoint } }
        val selected = preferred?.takeUnless { host.ipv6Disabled && ':' in it.host }
        val focus = remember { FocusRequester() }
        val input = LocalInputModeManager.current
        val hasFocus = LocalWindowInfo.current.isWindowFocused
        val controller = AppActionSheet.isControllerFocusMode()

        LaunchedEffect(page, hasFocus) {
            if (hasFocus && controller) {
                input.requestInputMode(InputMode.Keyboard)
                focus.requestFocus()
            }
        }
        LaunchedEffect(revision) {
            checking = true
            try {
                results = binder.probeRoutes(uuid, includeTemporaryDirect = false).associateBy { it.route.endpoint }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, R.string.host_route_probe_error, Toast.LENGTH_SHORT).show()
            } finally {
                checking = false
            }
        }

        fun persist(recheck: Boolean = false, write: () -> Boolean) {
            if (writing) return
            writing = true
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        if (write()) binder.getComputerSnapshot(uuid) else null
                    }
                    if (saved == null) {
                        Toast.makeText(context, R.string.host_route_save_error, Toast.LENGTH_SHORT).show()
                    } else {
                        host = saved
                        page = RoutePage.LIST
                        if (recheck) {
                            results = emptyMap()
                            checking = true
                            revision++
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.host_route_save_error, Toast.LENGTH_SHORT).show()
                } finally {
                    writing = false
                }
            }
        }

        BackHandler(enabled = page != RoutePage.LIST, onBack = ::goBack)
        AppActionSheet.ActionSheetContainer(modifier = Modifier.imePadding()) {
            val title = when (page) {
                RoutePage.LIST -> stringResource(R.string.host_route_title)
                RoutePage.ADD -> stringResource(R.string.host_route_add)
                RoutePage.MANAGE -> managed?.displayName(context) ?: stringResource(R.string.host_route_title)
                RoutePage.EDIT -> stringResource(R.string.host_route_edit)
                RoutePage.REMOVE -> stringResource(R.string.host_route_remove_title)
            }
            AppActionSheet.ActionSheetHeader(title, host.name, false)
            val scroll = key(page) { rememberScrollState() }
            Column(Modifier.fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.68f).dp)
                .verticalScroll(scroll).padding(horizontal = 8.dp)
            ) {
                when (page) {
                    RoutePage.ADD, RoutePage.EDIT -> {
                        val original = managed.takeIf { page == RoutePage.EDIT }
                        RouteAddressEditor(focus, writing, routes, ::goBack, original) { endpoint, label ->
                            persist(recheck = true) {
                                if (original == null) binder.addManualRoute(uuid, endpoint, label)
                                else binder.updateManualRoute(uuid, original.endpoint, endpoint, label)
                            }
                        }
                    }
                    RoutePage.MANAGE -> if (managed != null) {
                        val isPreferred = preferred == managed.endpoint
                        val disabled = host.ipv6Disabled && ':' in managed.endpoint.host
                        Text(managed.endpoint.toString(), Modifier.padding(horizontal = 14.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        if (isPreferred || !disabled) {
                            val actionLabel = if (isPreferred) R.string.host_route_restore_auto else R.string.host_route_set_preferred
                            AppActionSheet.ActionSheetRow(
                                AppActionSheet.Action(0, stringResource(actionLabel), enabled = !writing),
                                modifier = Modifier.focusRequester(focus),
                                onAction = {
                                    persist(recheck = isPreferred) {
                                        binder.setPreferredRoute(uuid, managed.endpoint.takeUnless { isPreferred })
                                    }
                                }
                            )
                        }
                        if (RouteSource.MANUAL in managed.sources) {
                            AppActionSheet.ActionSheetRow(
                                AppActionSheet.Action(1, stringResource(R.string.host_route_edit), opensSubmenu = true, enabled = !writing),
                                modifier = if (disabled && !isPreferred) Modifier.focusRequester(focus) else Modifier,
                                onAction = { page = RoutePage.EDIT }
                            )
                            AppActionSheet.ActionSheetRow(
                                AppActionSheet.Action(2, stringResource(R.string.host_route_remove), destructive = true, enabled = !writing),
                                onAction = { page = RoutePage.REMOVE }
                            )
                        }
                        AppActionSheet.ActionSheetFooterAction(stringResource(R.string.addpc_back), ::goBack, enabled = !writing)
                    }
                    RoutePage.REMOVE -> if (managed != null) {
                        val message = if (preferred == managed.endpoint) R.string.host_route_remove_preferred else R.string.host_route_remove_message
                        val endpoint = managed.endpoint.toString()
                        val address = managed.label?.let { "$it ($endpoint)" } ?: endpoint
                        Text(stringResource(message, address),
                            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            AppActionSheet.ActionSheetFooterAction(stringResource(android.R.string.cancel), ::goBack,
                                modifier = Modifier.focusRequester(focus), enabled = !writing)
                            AppActionSheet.ActionSheetFooterAction(stringResource(R.string.host_route_remove), {
                                persist(recheck = true) { binder.removeManualRoute(uuid, managed.endpoint) }
                            }, enabled = !writing, primary = true)
                        }
                    }
                    RoutePage.LIST -> {
                        val active = RouteEndpoint.fromLegacy(host.activeAddress)
                        val direct = LanDirectRuntime.activeAddress(host)?.let(RouteEndpoint::fromLegacy)
                        val available = routes.firstOrNull { it.endpoint == active && results[it.endpoint]?.reachable == true }
                            ?: routes.firstOrNull { results[it.endpoint]?.reachable == true }
                        val description = when {
                            preferred != null -> stringResource(R.string.host_route_auto_description)
                            direct != null && direct == active -> stringResource(R.string.lan_direct_active_route)
                            available != null -> stringResource(R.string.host_route_available_via, available.displayName(context))
                            else -> stringResource(R.string.host_route_waiting)
                        }
                        AppActionSheet.ActionSheetRow(
                            AppActionSheet.Action(-1, stringResource(R.string.host_route_auto), description = description,
                                checked = preferred == null, enabled = !writing),
                            modifier = if (selected == null) Modifier.focusRequester(focus) else Modifier,
                            singleChoice = true, onAction = {
                                if (preferred != null) persist(recheck = true) { binder.setPreferredRoute(uuid, null) }
                            }
                        )
                        val (manual, discovered) = routes.withIndex().partition { RouteSource.MANUAL in it.value.sources }
                        for ((section, group) in listOf(R.string.host_route_discovered to discovered, R.string.host_route_manual to manual)) {
                            if (group.isEmpty()) continue
                            Text(stringResource(section), Modifier.padding(start = 14.dp, top = 9.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            group.forEach { (index, route) ->
                                val endpoint = route.endpoint
                                val disabled = host.ipv6Disabled && ':' in endpoint.host
                                val result = results[endpoint]
                                val status = when {
                                    disabled -> R.string.host_route_ipv6_disabled
                                    result?.reachable == true -> R.string.host_route_reachable
                                    result != null -> R.string.host_route_offline
                                    checking -> R.string.host_route_testing
                                    else -> R.string.host_route_unknown
                                }
                                val custom = RouteSource.MANUAL in route.sources
                                val label = route.displayName(context)
                                val manage = {
                                    managedEndpoint = endpoint
                                    page = RoutePage.MANAGE
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    AppActionSheet.ActionSheetRow(
                                        AppActionSheet.Action(index, label, description = endpoint.toString(),
                                            trailingText = stringResource(status), checked = preferred == endpoint,
                                            enabled = !writing && (!disabled || custom)),
                                        modifier = Modifier.semantics { this.selected = preferred == endpoint }
                                            .then(if (selected == endpoint) Modifier.focusRequester(focus) else Modifier),
                                        onAction = { manage() },
                                        containerModifier = Modifier.weight(1f)
                                    )
                                    if (custom) IconButton(onClick = manage, enabled = !writing) {
                                        Icon(painterResource(R.drawable.ic_more_vert),
                                            contentDescription = stringResource(R.string.host_route_manage, label))
                                    }
                                }
                            }
                        }
                        AppActionSheet.ActionSheetRow(AppActionSheet.Action(-3, stringResource(R.string.host_route_add),
                            enabled = !writing, opensSubmenu = true, sectionStart = true), onAction = { page = RoutePage.ADD })
                        AppActionSheet.ActionSheetRow(AppActionSheet.Action(-2, stringResource(R.string.host_route_refresh),
                            trailingText = if (checking) stringResource(R.string.host_route_testing) else null,
                            enabled = !checking && !writing), onAction = { revision++ })
                    }
                }
            }
        }
    }
    dialog.window?.let { window ->
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    dialog.setOnKeyListener { _, key, event -> UiDismissKeyHandler.handle(event.action, key, ::goBack) }
    dialog.setOnDismissListener { onDismiss() }
    return dialog
}

@Composable
internal fun RouteAddressEditor(focus: FocusRequester, writing: Boolean, existing: List<HostRoute>,
                               onCancel: () -> Unit, original: HostRoute? = null,
                               onSave: (RouteEndpoint, String?) -> Unit) {
    var address by remember(original) { mutableStateOf(original?.endpoint?.host.orEmpty()) }
    var port by remember(original) {
        mutableStateOf(original?.endpoint?.httpPort?.takeUnless { it == NvHTTP.DEFAULT_HTTP_PORT }?.toString().orEmpty())
    }
    var label by remember(original) { mutableStateOf(original?.label.orEmpty()) }
    var error by remember { mutableIntStateOf(0) }
    val portFocus = remember { FocusRequester() }
    val labelFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        if (writing) return
        val parsed = parseRouteAddress(address, port)
        when {
            parsed == null -> error = routeAddressError(address)
            existing.any { it.endpoint == parsed && it.endpoint != original?.endpoint } -> error = R.string.host_route_duplicate
            else -> {
                keyboard?.hide()
                onSave(parsed, label.trim().takeIf { it.isNotEmpty() })
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().background(appAccentSoftColor(), AppShapes.large).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RouteTextField(address, stringResource(R.string.host_route_address), stringResource(R.string.addpc_host_hint),
                Modifier.weight(1f), focus, !writing, KeyboardType.Uri, ImeAction.Next,
                onIme = { portFocus.requestFocus() }) {
                address = it
                error = 0
            }
            Icon(painterResource(R.drawable.ic_formula_colon), contentDescription = null,
                modifier = Modifier.width(10.dp), tint = MaterialTheme.colorScheme.primary)
            RouteTextField(port, stringResource(R.string.host_route_port), stringResource(R.string.addpc_port_hint),
                Modifier.width(92.dp), portFocus, !writing, KeyboardType.Number, ImeAction.Next,
                onIme = { labelFocus.requestFocus() }) {
                port = it
                error = 0
            }
        }
        RouteTextField(label, stringResource(R.string.host_route_label), stringResource(R.string.host_route_label),
            Modifier.fillMaxWidth(), labelFocus, !writing, KeyboardType.Text, ImeAction.Done, onIme = ::submit) {
            label = it.take(30)
        }
        Text(stringResource(if (error == 0) R.string.host_route_default_port else error),
            style = MaterialTheme.typography.bodySmall,
            color = if (error == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            AppActionSheet.ActionSheetFooterAction(stringResource(android.R.string.cancel), onCancel, enabled = !writing)
            AppActionSheet.ActionSheetFooterAction(stringResource(R.string.host_route_submit), ::submit,
                enabled = !writing, primary = true)
        }
    }
}

@Composable
private fun RouteTextField(value: String, name: String, hint: String, modifier: Modifier,
                           focus: FocusRequester, enabled: Boolean, keyboardType: KeyboardType, imeAction: ImeAction,
                           onIme: () -> Unit, onValueChange: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val primary = MaterialTheme.colorScheme.primary
    val textStyle = MaterialTheme.typography.bodyMedium.copy(color = colorResource(R.color.add_pc_text_primary),
        fontSize = 15.sp)
    BasicTextField(value, onValueChange,
        modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = name },
        enabled = enabled, singleLine = true, textStyle = textStyle, cursorBrush = SolidColor(primary),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onNext = { onIme() }, onDone = { onIme() }),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth().heightIn(min = 46.dp)
                .background(colorResource(R.color.add_pc_input), AppShapes.small)
                .border(if (focused) 1.5.dp else 1.dp, if (focused) primary else colorResource(R.color.add_pc_outline), AppShapes.small)
                .padding(horizontal = 11.dp, vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, style = textStyle, color = colorResource(R.color.add_pc_text_secondary),
                    maxLines = 1)
                inner()
            }
        }
    )
}
