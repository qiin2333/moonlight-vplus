package com.limelight.utils.easytier

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.limelight.LimeLog
import com.limelight.binding.PlatformBinding
import com.limelight.computers.ComputerManagerService
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.PairingManager.PairState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.security.cert.X509Certificate

/** Owns the host-list probe lifecycle and publishes only an authenticated warm route. */
internal class LanDirectPreflight(
    context: Context,
    private val scope: CoroutineScope,
    private val foregroundOpen: StateFlow<Boolean>,
    private val onManualResult: (uuid: String, result: ManualResult) -> Unit,
    private val onEnrolled: (Map<String, X509Certificate>) -> Unit,
    private val onProbing: (String?) -> Unit,
    private val onReady: (ComputerDetails?) -> Unit
) {
    private val app = context.applicationContext
    private data class Candidate(val certificate: X509Certificate, val needsProbe: Boolean)
    private val candidates = MutableStateFlow<Map<String, Candidate>>(emptyMap())
    private val requestedProbe = MutableStateFlow<Retry?>(null)
    private var eligible = emptyMap<String, X509Certificate>()
    private var job: Job? = null
    private var delayedStop: Job? = null
    private var exiting = false
    private val paused = MutableStateFlow(false)
    private var opened: OpenedRoute? = null
    private var pending: PendingProbe? = null

    companion object {
        private const val PREFS = "remote_preflight"
        private const val LAST_HOST = "last_host"

        internal fun retryDelayMs(round: Int) = when (round) {
            0 -> 5_000L
            1 -> 20_000L
            else -> 60_000L
        }

        fun rememberConnectedHost(context: Context, uuid: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(LAST_HOST, uuid).apply()
        }

        internal fun probeOrder(hosts: Map<String, X509Certificate>, preferred: String?) =
            hosts.entries.sortedByDescending { it.key == preferred }

        internal fun checkEnrollments(
            hosts: Map<String, X509Certificate>,
            read: (String, X509Certificate) -> Boolean
        ): EnrollmentCheck {
            var complete = true
            val enrolled = hosts.filter { (uuid, certificate) ->
                try {
                    read(uuid, certificate)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    complete = false
                    false
                } catch (_: LinkageError) {
                    complete = false
                    false
                }
            }
            return EnrollmentCheck(enrolled, if (complete) hosts else null)
        }
    }

    internal data class EnrollmentCheck(
        val enrolled: Map<String, X509Certificate>,
        val checked: Map<String, X509Certificate>?
    )

    enum class ManualResult { READY, FAILED, BUSY }

    internal class Retry(val uuid: String, val automatic: Boolean = false) {
        var handled = false
            private set

        fun report(result: ManualResult, probe: PendingProbe?, notify: (String, ManualResult) -> Unit) {
            if (handled) return
            handled = true
            if (automatic) return
            if (probe?.deferFeedback(uuid) { notify(uuid, result) } != true) notify(uuid, result)
        }
    }

    /** The foreground action waits for publication, never owns an unverified endpoint. */
    internal class PendingProbe(private val attempt: LanDirectRuntime.OpenAttempt, private val revision: Long?) {
        private val ready = CompletableDeferred<Boolean?>()

        // The open may still be cancelled after await() returns, before route adoption.
        private var deferredFeedback: (() -> Unit)? = null

        fun deferFeedback(uuid: String, notify: () -> Unit): Boolean {
            if (attempt.uuid != uuid || attempt.foregroundWaiter == null) return false
            deferredFeedback = notify
            return true
        }

        fun finishFeedback(consumed: Boolean) {
            val notify = deferredFeedback ?: return
            deferredFeedback = null
            if (!consumed) notify()
        }

        fun matches(host: ComputerDetails?, currentRevision: Long? = LanEnrollmentStore.activeRevisions.value[attempt.uuid]) =
            host != null && !attempt.retired && attempt.uuid == host.uuid && attempt.certificate == host.serverCert &&
                host.pairState != PairState.NOT_PAIRED && revision == currentRevision &&
                attempt.host.routeNetworkGeneration == host.routeNetworkGeneration

        // null means that no matching probe completed. Re-check the latest routes in that case.
        suspend fun await(host: ComputerDetails, currentRevision: Long?, onWaiting: () -> Unit): Boolean? {
            if (!matches(host, currentRevision)) return null
            val waiter = Any()
            attempt.foregroundWaiter = waiter
            return try {
                onWaiting()
                ready.await()
            } finally {
                if (attempt.foregroundWaiter === waiter) attempt.foregroundWaiter = null
            }
        }

        fun finish(success: Boolean?) {
            // A late join still waits for cleanup, but gets its own foreground attempt.
            ready.complete(if (attempt.failedForOtherWaiter) null else success)
        }
    }

    suspend fun awaitMatchingProbe(host: ComputerDetails, onWaiting: (PendingProbe) -> Unit): Boolean? {
        val probe = pending ?: return null
        return probe.await(host, LanEnrollmentStore.activeRevisions.value[host.uuid]) { onWaiting(probe) }
    }

    private data class OpenedRoute(val uuid: String, val certificate: X509Certificate,
                                   val revision: Long?, val use: LanDirectRuntime.Use)

    private data class Occupancy(val openingHost: Boolean, val activeInstance: String?)

    private data class Inputs(
        val network: Network?,
        val candidates: Map<String, Candidate>,
        val enrollmentRevisions: Map<String, Long>,
        val retry: Retry?,
        val occupancy: Occupancy
    )

    fun start(binder: ComputerManagerService.ComputerManagerBinder) {
        delayedStop?.cancel()
        delayedStop = null
        paused.value = false
        if (job?.isActive == true) return
        val previous = job
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Keep the cleanup chain intact across repeated pause/resume.
            withContext(NonCancellable) { previous?.join() }
            ensureActive()
            collect(binder)
        }
    }

    fun pause() {
        if (delayedStop != null || (job?.isActive != true && opened == null)) return
        paused.value = true
        delayedStop = scope.launch {
            delay(LanDirectOwners.BACKGROUND_GRACE_MS)
            delayedStop = null
            stop()
        }
    }

    fun stop(keepOpened: Boolean = false) {
        delayedStop?.cancel()
        delayedStop = null
        job?.cancel()
        requestedProbe.value = null
        if (!keepOpened) releaseOpened()
    }

    // Back finishes PcView, so its coroutine scope cannot own the grace timer.
    fun exit() {
        exiting = true
        stop()
    }

    /** Keep the same authenticated instance across navigation to AppView or Game and back. */
    fun retainOpened(host: ComputerDetails) {
        val uuid = host.uuid ?: return
        val certificate = host.serverCert ?: return
        val use = LanDirectRuntime.retainSelection(host) ?: return
        releaseOpened()
        opened = OpenedRoute(uuid, certificate, LanEnrollmentStore.activeRevisions.value[uuid], use)
    }

    fun releaseOpened(exceptUuid: String? = null) {
        val previous = opened ?: return
        if (previous.uuid == exceptUuid) return
        opened = null
        if (exiting) previous.use.close() else previous.use.closeNow()
    }

    fun updateHost(host: ComputerDetails) {
        val uuid = host.uuid ?: return
        val candidate = host.serverCert?.takeUnless { host.pairState == PairState.NOT_PAIRED }?.let {
            Candidate(it, LanEnrolledHostRoute.probeCertificate(host) != null)
        }
        val current = candidates.value
        if (current[uuid] != candidate) {
            candidates.value = if (candidate == null) current - uuid else current + (uuid to candidate)
        }
    }

    fun removeHost(uuid: String) {
        candidates.value -= uuid
        if (opened?.uuid == uuid) releaseOpened()
    }

    fun canRetry(host: ComputerDetails): Boolean {
        val cert = LanEnrolledHostRoute.probeCertificate(host) ?: return false
        return eligible[host.uuid] == cert
    }

    fun retry(uuid: String) {
        requestedProbe.value = Retry(uuid)
    }

    fun prioritize(host: ComputerDetails) {
        val uuid = host.uuid ?: return
        if (!canRetry(host) || pending?.matches(host) == true) return
        val queued = requestedProbe.value
        if (queued != null && !queued.handled && (!queued.automatic || queued.uuid == uuid)) return
        requestedProbe.value = Retry(uuid, automatic = true)
    }

    private suspend fun collect(binder: ComputerManagerService.ComputerManagerBinder) {
        val lastHost = withContext(Dispatchers.IO) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(LAST_HOST, null)
        }
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val attempted = mutableMapOf<String, X509Certificate>()
        var network: Network? = null
        var enrollmentRevisions = emptyMap<String, Long>()
        var enrollments = EnrollmentCheck(emptyMap(), null)
        var warm: LanDirectRuntime.Result.Connected? = null
        var warmVisible = false

        fun showWarm(visible: Boolean) {
            if (warmVisible == visible) return
            warmVisible = visible
            onReady(if (visible) warm?.details else null)
        }

        suspend fun clearWarm() {
            val connection = warm ?: return
            showWarm(false)
            warm = null
            release(connection)
        }

        suspend fun monitorWarm(currentNetwork: Network, justVerified: Boolean = false) {
            val connection = warm ?: return
            suspend fun isReady() = withContext(Dispatchers.IO) {
                LanDirectRuntime.isPreflightReady(connection, currentNetwork)
            }

            // The fresh probe already checked TLS. Let an opener claim it before the next check.
            var verified = justVerified
            while (true) {
                paused.first { !it }
                if (!verified && !isReady()) {
                    showWarm(false)
                    val recovered = listOf(1_000L, 3_000L, 8_000L).any { backoff ->
                        delay(backoff)
                        paused.first { !it }
                        isReady()
                    }
                    if (!recovered) {
                        clearWarm()
                        return
                    }
                }
                showWarm(true)
                verified = false
                delay(5_000)
            }
        }

        try {
            combine(
                LanEnrollmentNetwork.activeNetworkChanges(connectivity), candidates,
                LanEnrollmentStore.activeRevisions, requestedProbe,
                combine(foregroundOpen, LanDirectRuntime.activeInstance, ::Occupancy)
            ) { currentNetwork, hosts, revisions, retry, occupancy ->
                Inputs(currentNetwork, hosts, revisions, retry, occupancy)
            }.collectLatest { inputs ->
                if (network != inputs.network) {
                    clearWarm()
                    attempted.clear()
                    network = inputs.network
                }
                val changedEnrollments = inputs.enrollmentRevisions.filter { (uuid, revision) ->
                    enrollmentRevisions[uuid] != revision
                }.keys
                val paired = inputs.candidates.mapValues { it.value.certificate }
                if (paired != enrollments.checked || changedEnrollments.isNotEmpty()) {
                    enrollments = withContext(Dispatchers.IO) { enrolledHosts(paired) }
                    onEnrolled(enrollments.enrolled)
                }
                enrollmentRevisions = inputs.enrollmentRevisions
                eligible = enrollments.enrolled.filterKeys { inputs.candidates[it]?.needsProbe == true }
                attempted.keys.removeAll(changedEnrollments)
                attempted.keys.retainAll(eligible.keys)
                val ready = warm?.details
                if (ready != null && (ready.uuid in changedEnrollments ||
                    eligible[ready.uuid] != ready.serverCert)) clearWarm()
                val retry = inputs.retry?.takeUnless { it.handled }?.takeIf {
                    if (it.uuid in eligible) true else {
                        it.report(ManualResult.FAILED, pending, onManualResult)
                        false
                    }
                }
                val currentNetwork = inputs.network
                fun reportManualResult(result: ManualResult) {
                    retry?.report(result, pending, onManualResult)
                }
                if (inputs.occupancy.openingHost) {
                    reportManualResult(ManualResult.BUSY)
                    return@collectLatest
                }
                if (opened?.use?.instance != inputs.occupancy.activeInstance) releaseOpened()
                if (inputs.occupancy.activeInstance != null) {
                    val held = opened?.takeIf { it.use.instance == inputs.occupancy.activeInstance }
                    if (held != null) {
                        if (retry != null && retry.uuid != held.uuid) releaseOpened()
                        else {
                            while (opened === held) {
                                paused.first { !it }
                                if (opened !== held) break
                                val host = binder.getComputerSnapshot(held.uuid)
                                if (currentNetwork == null || host?.serverCert != held.certificate ||
                                    host.pairState == PairState.NOT_PAIRED ||
                                    inputs.enrollmentRevisions[held.uuid] != held.revision ||
                                    !withContext(Dispatchers.IO) { LanDirectRuntime.verifyUse(app, held.use) }) {
                                    if (opened === held) releaseOpened()
                                    reportManualResult(ManualResult.FAILED)
                                    break
                                }
                                reportManualResult(ManualResult.READY)
                                delay(5_000)
                            }
                            return@collectLatest
                        }
                    }
                    if (retry == null) return@collectLatest
                    when (runInterruptible(Dispatchers.IO) { LanDirectRuntime.recoverManualProbeSlot() }) {
                        // Restart from the slot's new snapshot. Continuing with the occupied
                        // snapshot can race cancellation of this collectLatest block.
                        LanDirectRuntime.ProbeSlot.AVAILABLE -> return@collectLatest
                        LanDirectRuntime.ProbeSlot.BUSY -> {
                            reportManualResult(ManualResult.BUSY)
                            return@collectLatest
                        }
                        LanDirectRuntime.ProbeSlot.CLEANUP_FAILED -> {
                            reportManualResult(ManualResult.FAILED)
                            return@collectLatest
                        }
                    }
                }
                if (currentNetwork == null) {
                    reportManualResult(ManualResult.FAILED)
                    return@collectLatest
                }

                if (retry != null) {
                    if (retry.automatic) warm?.details?.uuid?.let { attempted.remove(it) }
                    clearWarm()
                    attempted.remove(retry.uuid)
                }
                monitorWarm(currentNetwork)
                var round = 0
                while (eligible.isNotEmpty()) {
                    val manual = retry?.takeIf { !it.automatic && !it.handled }
                    val hosts = if (manual == null) eligible else eligible.filterKeys { it == manual.uuid }
                    val preferred = retry?.uuid ?: LanDirectRuntime.parkedHost() ?: lastHost
                    for ((uuid, certificate) in probeOrder(hosts, preferred)) {
                        if (attempted[uuid] == certificate) continue
                        paused.first { !it }
                        if (LanEnrollmentNetwork.activeNetwork(connectivity) != currentNetwork) return@collectLatest
                        val attempt = binder.beginVerifiedDirectOpen(uuid, certificate, preflight = true)
                        if (attempt == null) {
                            reportManualResult(ManualResult.FAILED)
                            continue
                        }
                        var connected: LanDirectRuntime.Result.Connected? = null
                        var success: Boolean? = null
                        val probe = PendingProbe(attempt, enrollmentRevisions[uuid])
                        pending = probe
                        try {
                            LimeLog.info("Remote preflight started (round=${round + 1})")
                            onProbing(uuid)
                            val result = runInterruptible(Dispatchers.IO) {
                                LanDirectRuntime.connect(app, attempt).also {
                                    if (it == LanDirectRuntime.Result.Failed) attempt.recordFailure()
                                    connected = it as? LanDirectRuntime.Result.Connected
                                }
                            }
                            if (attempt.retired || currentNetwork != LanEnrollmentNetwork.activeNetwork(connectivity)) continue
                            if (result == LanDirectRuntime.Result.Busy) {
                                reportManualResult(ManualResult.BUSY)
                                return@collectLatest
                            }
                            // Cancellation or a network change never counts as a completed attempt.
                            attempted[uuid] = certificate
                            success = connected != null
                            reportManualResult(if (success) ManualResult.READY else ManualResult.FAILED)
                            warm = connected
                        } finally {
                            onProbing(null)
                            pending = null
                            LanDirectRuntime.endOpen(attempt)
                            probe.finish(success)
                            if (warm !== connected) connected?.let { release(it) }
                        }
                        monitorWarm(currentNetwork, justVerified = true)
                        if (connected != null) round = 0
                    }
                    val backoff = retryDelayMs(round++)
                    LimeLog.info("Remote preflight will retry in $backoff ms while in foreground")
                    delay(backoff)
                    attempted.clear()
                }
            }
        } finally {
            eligible = emptyMap()
            clearWarm()
        }
    }

    private suspend fun release(connection: LanDirectRuntime.Result.Connected) {
        val keepWarm = exiting
        withContext(NonCancellable + Dispatchers.IO) { LanDirectRuntime.releasePreflight(connection, keepWarm) }
    }

    private fun enrolledHosts(hosts: Map<String, X509Certificate>): EnrollmentCheck {
        if (hosts.isEmpty()) return EnrollmentCheck(emptyMap(), hosts)
        val clientCert = try {
            PlatformBinding.getCryptoProvider(app).getClientCertificate()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return EnrollmentCheck(emptyMap(), null)
        } catch (_: LinkageError) {
            return EnrollmentCheck(emptyMap(), null)
        }
        return checkEnrollments(hosts) { uuid, certificate ->
            LanEnrollmentStore.read(app, uuid, certificate, clientCert) != null
        }
    }
}
