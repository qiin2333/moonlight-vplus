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

internal fun ComputerDetails.hotAutomaticRoute(forPairing: Boolean = false): HostRoute? =
    if (preferredRoute == null) activePolledRoute(forPairing) else null

internal fun ComputerDetails.activePolledRoute(forPairing: Boolean = false): HostRoute? {
    if (state != ComputerDetails.State.ONLINE) return null
    if (serverCert != null && !hasTrustedRouteState(forPairing)) return null
    val endpoint = RouteEndpoint.fromLegacy(activeAddress) ?: return null
    if (ipv6Disabled && ':' in endpoint.host) return null
    return knownRoutes().find { it.endpoint == endpoint }
}

/** Resolves one user action on the main thread. A fallback belongs only to this invocation. */
internal object HostRouteLauncher {
    private val pending = WeakHashMap<Activity, Job>()

    class DirectFallback(
        val canTry: suspend (ComputerDetails) -> Boolean,
        val openDirect: (ComputerDetails) -> Unit,
        val openAutomatic: (ComputerDetails) -> Unit
    )

    internal sealed interface FallbackChoice {
        data class Once(val result: RouteProbeResult) : FallbackChoice
        data object Direct : FallbackChoice
        data object Automatic : FallbackChoice
    }

    fun isRunning(activity: Activity): Boolean = pending[activity]?.isActive == true

    fun cancel(activity: Activity) {
        pending.remove(activity)?.cancel()
    }

    fun run(
        activity: Activity,
        scope: CoroutineScope,
        binder: ComputerManagerService.ComputerManagerBinder,
        computer: ComputerDetails,
        forPairing: Boolean = false,
        refresh: Boolean = false,
        onCancel: () -> Unit = {},
        directFallback: DirectFallback? = null,
        onReady: (ComputerDetails) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed || isRunning(activity)) return
        val uuid = computer.uuid ?: return onCancel()
        val host = binder.getComputerSnapshot(uuid) ?: return onCancel()
        if (!refresh) host.hotAutomaticRoute(forPairing)?.let { return onReady(host.forRoute(it)) }

        fun currentPreferredHost(preferred: RouteEndpoint?): ComputerDetails? =
            binder.getComputerSnapshot(uuid)?.takeIf {
                it.serverCert == host.serverCert && it.preferredRoute == preferred
            }

        val cancelCheck = {
            cancel(activity)
            onCancel()
        }
        suspend fun probeCandidates(excluding: RouteEndpoint? = null): List<RouteProbeResult> {
            val results = withProgress(activity, cancelCheck) {
                binder.probeRoutes(uuid, excluding = excluding, forPairing = forPairing,
                    includeTemporaryDirect = !refresh && directFallback == null)
            }
            val latest = binder.getComputerSnapshot(uuid)
            if (latest == null || latest.serverCert != host.serverCert) return emptyList()
            val active = RouteEndpoint.fromLegacy(latest.activeAddress)
            return results.filter { it.reachable && it.isCurrentFor(latest) }
                .sortedBy { it.route.endpoint != active }
        }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val preferred = host.preferredRoute
                if (preferred != null) {
                    val fixed = withProgress(activity, cancelCheck) {
                        binder.probeRoute(uuid, preferred, forPairing = forPairing)
                    }
                    if (activity.isFinishing || activity.isDestroyed) return@launch
                    val session = fixed?.computer
                    val latestPreferred = currentPreferredHost(preferred)
                    if (latestPreferred == null) {
                        onCancel()
                        return@launch
                    }
                    if (session != null && fixed.isCurrentFor(latestPreferred)) {
                        onReady(session)
                        return@launch
                    }
                }

                val reachable = probeCandidates(excluding = preferred)
                if (activity.isFinishing || activity.isDestroyed) return@launch
                val chosen = if (preferred == null) {
                    reachable.firstOrNull()
                } else {
                    val preferredName = host.knownRoutes().find { it.endpoint == preferred }
                        ?.displayName(activity) ?: preferred.toString()
                    val latest = currentPreferredHost(preferred)
                    if (latest == null) {
                        onCancel()
                        return@launch
                    }
                    val canTryDirect = directFallback?.canTry?.invoke(latest) == true
                    if (activity.isFinishing || activity.isDestroyed) return@launch
                    val choice = chooseFallback(activity, preferredName, reachable, canTryDirect)
                    val currentHost = currentPreferredHost(preferred)
                    if (currentHost == null || activity.isFinishing || activity.isDestroyed) {
                        onCancel()
                        return@launch
                    }
                    when (choice) {
                        is FallbackChoice.Once -> {
                            // The network or pairing can change while the chooser is open.
                            val current = withProgress(activity, cancelCheck) {
                                binder.probeRoute(uuid, choice.result.route.endpoint, forPairing = forPairing)
                            }?.takeIf { it.isCurrentFor(binder.getComputerSnapshot(uuid)) }
                            if (current?.reachable != true) {
                                Toast.makeText(activity, R.string.error_pc_offline, Toast.LENGTH_SHORT).show()
                            }
                            current
                        }
                        FallbackChoice.Direct -> {
                            pending.remove(activity)
                            directFallback?.openDirect?.invoke(currentHost)
                            return@launch
                        }
                        FallbackChoice.Automatic -> {
                            val restored = withContext(Dispatchers.IO) { binder.clearPreferredRoute(uuid, preferred) }
                            if (!restored) {
                                Toast.makeText(activity, R.string.host_route_save_error, Toast.LENGTH_SHORT).show()
                                onCancel()
                                return@launch
                            }
                            val restoredHost = currentPreferredHost(null)
                            if (restoredHost == null || activity.isFinishing || activity.isDestroyed) {
                                onCancel()
                                return@launch
                            }
                            if (directFallback != null) {
                                pending.remove(activity)
                                directFallback.openAutomatic(restoredHost)
                                return@launch
                            }
                            probeCandidates().firstOrNull().also {
                                if (it == null) Toast.makeText(activity, R.string.error_pc_offline, Toast.LENGTH_SHORT).show()
                            }
                        }
                        null -> null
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

    internal suspend fun <T> withProgress(activity: Activity, onCancel: (() -> Unit)? = null,
                                          block: suspend () -> T): T = coroutineScope {
        var spinner: SpinnerDialog? = null
        val feedback = launch {
            delay(350)
            val title = activity.getString(R.string.conn_establishing_title)
            val message = activity.getString(R.string.route_launch_checking)
            spinner = if (onCancel == null) SpinnerDialog.displayDialog(activity, title, message, false)
            else SpinnerDialog.displayDialog(activity, title, message, onCancel)
        }
        try {
            block()
        } finally {
            feedback.cancel()
            spinner?.dismiss()
        }
    }

    internal suspend fun chooseFallback(
        activity: Activity,
        preferredName: String,
        candidates: List<RouteProbeResult>,
        canTryDirect: Boolean
    ): FallbackChoice? {
        val first = candidates.firstOrNull()
        val canRecover = first != null || canTryDirect
        val actions = buildList {
            if (first != null) {
                val route = first.route
                add(AppActionSheet.Action(0, activity.getString(R.string.route_launch_once, route.displayName(activity)),
                    description = route.endpoint.toString()))
            }
            if (candidates.size > 1) add(AppActionSheet.Action(1, activity.getString(R.string.route_launch_other), opensSubmenu = true))
            if (canTryDirect) add(AppActionSheet.Action(4, activity.getString(R.string.route_launch_try_direct)))
            if (canRecover) add(AppActionSheet.Action(3, activity.getString(R.string.host_route_restore_auto)))
            add(AppActionSheet.Action(2, activity.getString(android.R.string.cancel)))
        }
        return when (select(activity, activity.getString(R.string.route_launch_unavailable, preferredName),
            activity.getString(if (canRecover) R.string.route_launch_keep else R.string.route_launch_none), actions)) {
            0 -> first?.let { FallbackChoice.Once(it) }
            1 -> {
                val choices = candidates.mapIndexed { index, result ->
                    val route = result.route
                    AppActionSheet.Action(index, route.displayName(activity), description = route.endpoint.toString())
                }
                select(activity, activity.getString(R.string.route_launch_select_once),
                    activity.getString(R.string.route_launch_keep), choices)?.let { FallbackChoice.Once(candidates[it]) }
            }
            3 -> FallbackChoice.Automatic
            4 -> FallbackChoice.Direct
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
