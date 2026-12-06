package com.limelight

import android.app.Dialog
import android.content.Context
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.limelight.computers.ComputerManagerService.ComputerManagerBinder
import com.limelight.computers.RouteProbeResult
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import com.limelight.nvstream.http.parseRouteAddress
import com.limelight.ui.UiDismissKeyHandler
import com.limelight.utils.AppActionSheet
import com.limelight.utils.NetHelper
import com.limelight.utils.easytier.LanDirectConfig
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
    knownRoutes().filterNot {
        it.endpoint.host == LanDirectConfig.LOOPBACK && RouteSource.MANUAL !in it.sources
    }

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

internal fun showHostRouteSheet(context: Context, computer: ComputerDetails, binder: ComputerManagerBinder,
                                onDismiss: () -> Unit): Dialog {
    val uuid = requireNotNull(computer.uuid)
    lateinit var dialog: Dialog
    var adding by mutableStateOf(false)
    dialog = AppActionSheet.showCustom(context) {
        val scope = rememberCoroutineScope()
        var routes by remember { mutableStateOf(computer.selectableHostRoutes()) }
        var results by remember { mutableStateOf(emptyMap<RouteEndpoint, RouteProbeResult>()) }
        var revision by remember { mutableIntStateOf(0) }
        var checking by remember { mutableStateOf(false) }
        var writing by remember { mutableStateOf(false) }
        val preferred = computer.preferredRoute?.takeIf { preferred -> routes.any { it.endpoint == preferred } }
        val selected = preferred?.takeUnless { computer.ipv6Disabled && ':' in it.host }
        val focus = remember { FocusRequester() }
        val input = LocalInputModeManager.current
        val hasFocus = LocalWindowInfo.current.isWindowFocused
        val controller = AppActionSheet.isControllerFocusMode()
        LaunchedEffect(adding, hasFocus) {
            if (hasFocus && controller) {
                input.requestInputMode(InputMode.Keyboard)
                focus.requestFocus()
            }
        }
        LaunchedEffect(revision) {
            checking = true
            try {
                results = withContext(Dispatchers.IO) { binder.probeRoutes(uuid) }.associateBy { it.route.endpoint }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, R.string.host_route_probe_error, Toast.LENGTH_SHORT).show()
            } finally {
                checking = false
            }
        }
        fun persist(write: () -> Boolean, onSuccess: () -> Unit) {
            if (writing) return
            writing = true
            scope.launch {
                try {
                    if (withContext(Dispatchers.IO) { write() }) onSuccess()
                    else Toast.makeText(context, R.string.host_route_save_error, Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.host_route_save_error, Toast.LENGTH_SHORT).show()
                } finally {
                    writing = false
                }
            }
        }
        BackHandler(enabled = adding) { adding = false }
        AppActionSheet.ActionSheetContainer {
            AppActionSheet.ActionSheetHeader(
                stringResource(if (adding) R.string.host_route_add else R.string.host_route_title),
                computer.name, false
            )
            Column(Modifier.fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.68f).dp)
                .verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)
            ) {
                if (adding) {
                    RouteAddressEditor(focus, writing, routes, onCancel = { adding = false }) { endpoint, label ->
                        persist({ binder.addManualRoute(uuid, endpoint, label) }) {
                            routes = binder.getComputerSnapshot(uuid)?.selectableHostRoutes() ?: routes
                            adding = false
                        }
                    }
                } else {
                    val active = RouteEndpoint.fromLegacy(computer.activeAddress)
                    val direct = LanDirectRuntime.activeAddress(computer)?.let(RouteEndpoint::fromLegacy)
                    val knownGood = results[active]?.takeIf { result ->
                        result.reachable && routes.any { it.endpoint == result.route.endpoint }
                    } ?: routes.firstNotNullOfOrNull { results[it.endpoint]?.takeIf { result -> result.reachable } }
                    val first = knownGood?.route ?: routes.firstOrNull {
                        checking && it.endpoint == active && computer.state == ComputerDetails.State.ONLINE &&
                            !(computer.ipv6Disabled && ':' in it.endpoint.host)
                    }
                    Column(Modifier.selectableGroup()) {
                        AppActionSheet.ActionSheetRow(
                            AppActionSheet.Action(-1, stringResource(R.string.host_route_auto),
                                description = if (direct != null && direct == active) stringResource(R.string.lan_direct_active_route)
                                    else first?.let { stringResource(R.string.host_route_priority, it.displayName(context)) }
                                    ?: stringResource(R.string.host_route_waiting),
                                checked = preferred == null, enabled = !writing),
                            modifier = if (selected == null || routes.none { it.endpoint == selected }) Modifier.focusRequester(focus) else Modifier,
                            singleChoice = true, onAction = {
                                persist({ binder.setPreferredRoute(uuid, null) }, dialog::dismiss)
                            })
                        routes.forEachIndexed { index, route ->
                            val endpoint = route.endpoint
                            val disabled = computer.ipv6Disabled && ':' in endpoint.host
                            val result = results[endpoint]
                            val status = when {
                                disabled -> stringResource(R.string.host_route_ipv6_disabled)
                                result == null -> stringResource(R.string.host_route_unknown)
                                !result.reachable -> stringResource(R.string.host_route_offline)
                                else -> stringResource(R.string.host_route_reachable)
                            }
                            AppActionSheet.ActionSheetRow(
                                AppActionSheet.Action(index, route.displayName(context), description = endpoint.toString(),
                                    trailingText = status, checked = preferred == endpoint, enabled = !writing && !disabled,
                                    sectionStart = index == 0),
                                modifier = if (selected == endpoint) Modifier.focusRequester(focus) else Modifier,
                                singleChoice = true, onAction = {
                                    persist({ binder.setPreferredRoute(uuid, endpoint) }, dialog::dismiss)
                                })
                        }
                    }
                    AppActionSheet.ActionSheetRow(AppActionSheet.Action(-2, stringResource(R.string.host_route_refresh),
                        trailingText = if (checking) stringResource(R.string.host_route_testing) else null,
                        sectionStart = true, enabled = !checking && !writing), onAction = { revision++ })
                    AppActionSheet.ActionSheetRow(AppActionSheet.Action(-3, stringResource(R.string.host_route_add),
                        enabled = !writing, opensSubmenu = true), onAction = { adding = true })
                }
            }
        }
    }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    dialog.setOnKeyListener { _, key, event ->
        UiDismissKeyHandler.handle(event.action, key) {
            if (adding) adding = false else dialog.cancel()
        }
    }
    dialog.setOnDismissListener { onDismiss() }
    return dialog
}

@Composable
internal fun RouteAddressEditor(focus: FocusRequester, writing: Boolean, existing: List<HostRoute>,
                               onCancel: () -> Unit, onAdd: (RouteEndpoint, String?) -> Unit) {
    var address by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var error by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(address, {
            address = it
            error = 0
        }, Modifier.fillMaxWidth().focusRequester(focus),
            enabled = !writing, singleLine = true, isError = error != 0,
            label = { Text(stringResource(R.string.host_route_address)) },
            placeholder = { Text(stringResource(R.string.host_route_hint)) })
        OutlinedTextField(label, { label = it.take(30) }, Modifier.fillMaxWidth(), enabled = !writing, singleLine = true,
            label = { Text(stringResource(R.string.host_route_label)) })
        Text(stringResource(if (error == 0) R.string.host_route_default_port else error),
            style = MaterialTheme.typography.bodySmall,
            color = if (error == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            AppActionSheet.ActionSheetFooterAction(stringResource(android.R.string.cancel), onCancel, enabled = !writing)
            AppActionSheet.ActionSheetFooterAction(stringResource(R.string.host_route_submit), {
                val parsed = parseRouteAddress(address)
                when {
                    parsed == null -> error = routeAddressError(address)
                    existing.any { it.endpoint == parsed } -> error = R.string.host_route_duplicate
                    else -> onAdd(parsed, label.trim().takeIf(String::isNotEmpty))
                }
            }, enabled = !writing, primary = true)
        }
    }
}
