package com.limelight.computers

import android.app.Activity
import android.widget.Toast
import com.limelight.R
import com.limelight.displayName
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.utils.AppActionSheet
import com.limelight.utils.SpinnerDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import kotlin.coroutines.resume

internal fun ComputerDetails.hotAutomaticRoute(forPairing: Boolean = false): HostRoute? {
    if (preferredRoute != null || state != ComputerDetails.State.ONLINE) return null
    if (serverCert != null && !hasTrustedRouteState(forPairing)) return null
    val endpoint = RouteEndpoint.fromLegacy(activeAddress) ?: return null
    if (ipv6Disabled && ':' in endpoint.host) return null
    return knownRoutes().find { it.endpoint == endpoint }
}

/** Resolves one user action on the main thread. A fallback belongs only to this invocation. */
internal object HostRouteLauncher {
    private val pending = WeakHashMap<Activity, Job>()

    fun cancel(activity: Activity) {
        pending.remove(activity)?.cancel()
    }

    fun run(
        activity: Activity,
        scope: CoroutineScope,
        binder: ComputerManagerService.ComputerManagerBinder,
        computer: ComputerDetails,
        forPairing: Boolean = false,
        onCancel: () -> Unit = {},
        onReady: (ComputerDetails) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed || pending[activity]?.isActive == true) return
        val uuid = computer.uuid ?: return onCancel()
        val host = binder.getComputerSnapshot(uuid) ?: return onCancel()
        host.hotAutomaticRoute(forPairing)?.let { return onReady(host.forRoute(it)) }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val preferred = host.preferredRoute
                if (preferred != null) {
                    val fixed = withProgress(activity, onCancel) {
                        binder.probeRoute(uuid, preferred, forPairing = forPairing)
                    }
                    if (activity.isFinishing || activity.isDestroyed) return@launch
                    val session = fixed?.computer
                    if (session != null && fixed.isCurrentFor(binder.getComputerSnapshot(uuid))) {
                        onReady(session)
                        return@launch
                    }
                }

                val results = withProgress(activity, onCancel) {
                    binder.probeRoutes(uuid, excluding = preferred, forPairing = forPairing)
                }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                val latest = binder.getComputerSnapshot(uuid)
                val reachable = results.filter { it.reachable && it.isCurrentFor(latest) }
                val active = RouteEndpoint.fromLegacy(host.activeAddress)
                val chosen = if (preferred == null) {
                    reachable.firstOrNull { it.route.endpoint == active } ?: reachable.firstOrNull()
                } else {
                    chooseFallback(activity, host, preferred, reachable) {
                        val restored = withContext(Dispatchers.IO) { binder.setPreferredRoute(uuid, null) }
                        if (!restored) Toast.makeText(activity, R.string.host_route_save_error, Toast.LENGTH_SHORT).show()
                        restored
                    }?.let { backup ->
                        // The network or pairing can change while the chooser is open.
                        val current = withProgress(activity, onCancel) {
                            binder.probeRoute(uuid, backup.route.endpoint, forPairing = forPairing)
                        }?.takeIf { it.isCurrentFor(binder.getComputerSnapshot(uuid)) }
                        if (current?.reachable != true) {
                            Toast.makeText(activity, R.string.error_pc_offline, Toast.LENGTH_SHORT).show()
                        }
                        current
                    }
                }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                val session = chosen?.computer
                if (session == null) {
                    if (preferred == null) Toast.makeText(activity, R.string.error_pc_offline, Toast.LENGTH_SHORT).show()
                    onCancel()
                } else {
                    onReady(session)
                }
            } finally {
                if (pending[activity] === coroutineContext[Job]) pending.remove(activity)
            }
        }
        pending[activity] = job
        job.start()
    }

    private suspend fun <T> withProgress(activity: Activity, onCancel: () -> Unit, block: suspend () -> T): T = coroutineScope {
        var spinner: SpinnerDialog? = null
        val feedback = launch {
            delay(350)
            spinner = SpinnerDialog.displayDialog(activity, activity.getString(R.string.conn_establishing_title),
                activity.getString(R.string.route_launch_checking)) {
                cancel(activity)
                onCancel()
            }
        }
        try {
            block()
        } finally {
            feedback.cancel()
            spinner?.dismiss()
        }
    }

    private suspend fun chooseFallback(
        activity: Activity,
        host: ComputerDetails,
        preferred: RouteEndpoint,
        available: List<RouteProbeResult>,
        restoreAutomatic: suspend () -> Boolean
    ): RouteProbeResult? {
        val preferredName = host.knownRoutes().find { it.endpoint == preferred }?.displayName(activity) ?: preferred.toString()
        val active = RouteEndpoint.fromLegacy(host.activeAddress)
        val candidates = available.sortedBy { it.route.endpoint != active }
        val first = candidates.firstOrNull()
        val actions = buildList {
            if (first != null) {
                val route = first.route
                add(AppActionSheet.Action(0, activity.getString(R.string.route_launch_once, route.displayName(activity)),
                    description = route.endpoint.toString()))
            }
            if (candidates.size > 1) add(AppActionSheet.Action(1, activity.getString(R.string.route_launch_other), opensSubmenu = true))
            if (first != null) add(AppActionSheet.Action(3, activity.getString(R.string.host_route_restore_auto)))
            add(AppActionSheet.Action(2, activity.getString(android.R.string.cancel)))
        }
        return when (select(activity, activity.getString(R.string.route_launch_unavailable, preferredName),
            activity.getString(if (first == null) R.string.route_launch_none else R.string.route_launch_keep), actions)) {
            0 -> first
            1 -> {
                val choices = candidates.mapIndexed { index, result ->
                    val route = result.route
                    AppActionSheet.Action(index, route.displayName(activity), description = route.endpoint.toString())
                }
                select(activity, activity.getString(R.string.route_launch_select_once),
                    activity.getString(R.string.route_launch_keep), choices)?.let(candidates::get)
            }
            3 -> if (restoreAutomatic()) first else null
            else -> null
        }
    }

    private suspend fun select(activity: Activity, title: String, message: String, actions: List<AppActionSheet.Action>): Int? =
        suspendCancellableCoroutine { continuation ->
            val dialog = AppActionSheet.show(activity, title, actions = actions, supportingText = message, onAction = {},
                onDismiss = { action -> if (continuation.isActive) continuation.resume(action?.id) })
            continuation.invokeOnCancellation { activity.runOnUiThread { if (dialog.isShowing) dialog.dismiss() } }
        }
}
