@file:Suppress("DEPRECATION")
package com.limelight.computers

import java.io.IOException
import java.io.StringReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ConnectException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.LinkedList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

import com.limelight.LimeLog
import com.limelight.binding.PlatformBinding
import com.limelight.discovery.DiscoveryService
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import com.limelight.nvstream.http.HttpRequestDeadline
import com.limelight.nvstream.http.HostHttpResponseException
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.PairStateTrust
import com.limelight.nvstream.mdns.MdnsComputer
import com.limelight.nvstream.mdns.MdnsDiscoveryListener
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.utils.CacheHelper
import com.limelight.utils.HostCacheKey
import com.limelight.utils.NetHelper
import com.limelight.utils.ServerHelper
import com.limelight.utils.easytier.LanDirectConfig
import com.limelight.utils.easytier.isTemporaryDirectEndpoint
import com.limelight.utils.easytier.LanDirectRuntime
import com.limelight.utils.easytier.LanDirectPreflight
import com.limelight.utils.easytier.LanEnrolledHostRoute
import com.limelight.utils.easytier.LanEnrollmentNetwork
import com.limelight.utils.easytier.LanEnrollmentStore

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

import android.app.Service
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.database.sqlite.SQLiteException
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.preference.PreferenceManager

import org.xmlpull.v1.XmlPullParserException

class ComputerManagerService : Service() {
    enum class PairStateVerificationResult {
        VERIFIED_PAIRED,
        NOT_PAIRED,
        UNKNOWN
    }

    private val binder = ComputerManagerBinder()

    private lateinit var dbManager: ComputerDatabaseManager
    private val dbRefCount = AtomicInteger(0)

    private lateinit var idManager: IdentityManager
    private val pollingTuples = LinkedList<PollingTuple>()
    private var removalSerial = 0L
    private val lastRemoval = mutableMapOf<String, Long>()
    private val activePollFlights = ConcurrentHashMap<PollKey, PollFlight>()
    private val recentPollResults = ConcurrentHashMap<PollKey, RecentPoll>()

    // Flow 版数据流。所有计算机状态更新从这里发射。
    private val _computerUpdates = MutableSharedFlow<ComputerDetails>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val computerUpdates: SharedFlow<ComputerDetails> = _computerUpdates.asSharedFlow()

    private val activePolls = AtomicInteger(0)
    @Volatile
    private var pollingActive = false
    @Volatile
    private var foregroundComputerUuid: String? = null
    private val stunCache = StunQueryCache<Network>()
    @Volatile private var stunJob: Job? = null
    private val preferences by lazy { PreferenceManager.getDefaultSharedPreferences(this) }
    private val stunPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == PreferenceConfiguration.ENABLE_STUN_PREF_STRING) {
            invalidateStunQuery()
        }
    }

    // Service 生命周期作用域，用于所有后台协程（轮询、STUN 等）。onDestroy 时 cancel。
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val networkGeneration = AtomicInteger()
    private val endpointProbes = HostRouteProbe<EndpointRequest, ComputerDetails?>(serviceScope, 8)
    private var legacyNetworkReceiver: BroadcastReceiver? = null
    private lateinit var networkCallback: ConnectivityManager.NetworkCallback

    // 网络诊断和动态超时管理
    private lateinit var networkDiagnostics: NetworkDiagnostics
    private var timeoutManager: DynamicTimeoutManager? = null

    private var discoveryBinder: DiscoveryService.DiscoveryBinder? = null
    private val discoveryServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, binder: IBinder) {
            synchronized(this) {
                val privateBinder = binder as DiscoveryService.DiscoveryBinder
                privateBinder.setListener(createDiscoveryListener())
                discoveryBinder = privateBinder
                // startPollingInternal() 在 DiscoveryService 连接完成前运行时（首次冷启动的常态，
                // PcView 为加速首帧不再等 waitForReady），那里的 discoveryBinder?.startDiscovery()
                // 会静默跳过。binder 到达时轮询已在进行，就必须在这里补上，否则整个会话
                // 都不会触发 mDNS 自动发现（onResume 的 startPolling 因 polling 已激活而早退）。
                if (pollingActive) {
                    LimeLog.info("DiscoveryService connected after polling active; starting deferred discovery")
                    privateBinder.startDiscovery(MDNS_QUERY_PERIOD_MS)
                }
                (this as Object).notifyAll()
            }
        }

        override fun onServiceDisconnected(className: ComponentName) {
            discoveryBinder = null
        }
    }

    // Returns true if the details object was modified
    @Throws(InterruptedException::class)
    private fun runPoll(
        details: ComputerDetails, newPc: Boolean, offlineCount: Int, addedAt: Long = 0L,
        advertised: Set<RouteEndpoint> = emptySet(), existing: RouteInspection? = null
    ): Boolean {
        if (!getLocalDatabaseReference()) return false
        activePolls.incrementAndGet()
        try {
            val tries = if (details.state == ComputerDetails.State.UNKNOWN) INITIAL_POLL_TRIES else OFFLINE_POLL_TRIES
            val pollRead = pollComputer(details)
            val key = pollRead.key
            val reply = pollRead.reply
            synchronized(hostWrites) {
                if (!isPollCurrent(key)) return false
                if (key.supersededByDiscovery && (reply == null || newPc)) return false
                val uuid = reply?.uuid ?: details.uuid ?: return false
                if (newPc) {
                    if ((lastRemoval[uuid] ?: 0L) > addedAt) return false
                    // A rediscovery is detached from the live host while its supplied endpoints are verified.
                    if (existing != null) {
                        if (!isCurrent(existing)) return false
                    } else if (findPollingTuple(details) != null) return false
                } else if (findPollingTuple(details)?.computer !== details) return false
                LanEnrollmentStore.retryUnpair(applicationContext, uuid)
                if (reply == null) {
                    if (newPc || offlineCount < tries) return false
                    details.state = ComputerDetails.State.OFFLINE
                } else {
                    val stored = dbManager.getComputerByUUID(uuid)
                    val live = existing?.tuple?.computer ?: details
                    val updated = synchronized(pollingTuples) {
                        val reconciled = key.reconcileReply(reply, live)
                        ComputerDetails(details).apply { update(PairStateTrust.sanitizePollResult(live, reconciled)) }
                    }
                    for (addr in updated.availableAddresses) {
                        val endpoint = RouteEndpoint.from(addr)
                        if (endpoint in advertised) updated.recordRoute(HostRoute(endpoint, sources = setOf(RouteSource.MDNS)))
                    }
                    val merged = stored?.also { it.update(updated) } ?: updated
                    if (!key.supersededByDiscovery && merged.canRefreshRemoteAddressWithStun) {
                        cachedStunAddress(updated)?.let(merged::updateStunRemoteAddress)
                    }
                    if (!dbManager.updateComputer(merged, allowInsert = newPc)) return false
                    // A background poll can discover an unpair before an app-list request does.
                    // Keep the host pin for re-pairing, but discard the previous remote grant.
                    if (PairStateTrust.lostPairing(live, updated)) {
                        LanDirectRuntime.retire(uuid, null, serviceScope)
                        clearLostPairing(uuid, live.serverCert)
                    }
                    synchronized(pollingTuples) {
                        details.update(updated)
                        details.remoteAddress = merged.remoteAddress
                        details.remoteAddressFromStun = merged.remoteAddressFromStun
                        if (newPc) addTuple(merged) else key.tuple?.refreshRoutePortVersions()
                    }
                }
                val tuple = findPollingTuple(details)
                // Publish the poll timestamp first so collectors can distinguish this from the
                // stored snapshot emitted when polling starts.
                if (tuple != null) {
                    tuple.lastSuccessfulPollMs = pollTimestampForCommitMs(
                        previousMs = tuple.lastSuccessfulPollMs,
                        observedAtMs = pollRead.observedAtMs,
                        completedAtMs = SystemClock.elapsedRealtime()
                    )
                }
                emitComputerUpdate(tuple?.computer ?: details)
                return true
            }
        } finally {
            activePolls.decrementAndGet()
            releaseLocalDatabaseReference()
        }
    }

    private fun startPollingInternal() {
        pollingActive = true
        discoveryBinder?.startDiscovery(MDNS_QUERY_PERIOD_MS)

        synchronized(pollingTuples) {
            for (tuple in pollingTuples) {
                if (SystemClock.elapsedRealtime() - tuple.lastSuccessfulPollMs > POLL_DATA_TTL_MS &&
                    tuple.directSelection?.let {
                        it.address == tuple.computer.activeAddress && it.isCurrentFor(tuple.computer)
                    } != true) {
                    LimeLog.info("Timing out polled state for ${tuple.computer.name}")
                    tuple.computer.state = ComputerDetails.State.UNKNOWN
                }
                emitComputerUpdate(tuple.computer)
                if (tuple.job == null) {
                    startPollingJob(tuple)
                }
            }
        }
    }

    private fun startPollingJob(tuple: PollingTuple) {
        val job = serviceScope.launch(start = CoroutineStart.LAZY) { pollUntilStopped(tuple) }
        // Publish the job before the polling loop checks that it still owns this host.
        tuple.job = job
        job.start()
    }

    private suspend fun pollUntilStopped(tuple: PollingTuple) {
        val context = currentCoroutineContext()
        var offlineCount = 0
        while (context.isActive && pollingActive && tuple.job === context[Job]) {
            try {
                tuple.nextProbeDelayMs = 0
                val polled = runInterruptible {
                    synchronized(tuple.networkLock) {
                        runPoll(tuple.computer, false, offlineCount)
                    }
                }
                if (!polled) {
                    LimeLog.warning("${tuple.computer.name} is offline (try $offlineCount)")
                    offlineCount++
                } else {
                    offlineCount = 0
                    populateExternalAddress(tuple.computer)
                }
            } catch (e: InterruptedException) {
                break
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            }
            try {
                val defaultDelayMs = getNextPollingDelayMs(tuple, offlineCount)
                val cooldownDelayMs = tuple.nextProbeDelayMs
                tuple.nextProbeDelayMs = 0
                delay(maxOf(defaultDelayMs, cooldownDelayMs))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            }
        }
    }

    private fun getNextPollingDelayMs(tuple: PollingTuple, offlineCount: Int): Long {
        val focusedUuid = foregroundComputerUuid ?: return SERVERINFO_POLLING_PERIOD_MS.toLong()
        val uuid = tuple.computer.uuid

        if (uuid == null || uuid == focusedUuid) {
            return SERVERINFO_POLLING_PERIOD_MS.toLong()
        }

        if (tuple.computer.state != ComputerDetails.State.ONLINE || offlineCount in 1 until OFFLINE_POLL_TRIES) {
            return SERVERINFO_POLLING_PERIOD_MS.toLong()
        }

        LimeLog.info("AppView foreground $focusedUuid; slowing background poll for ${tuple.computer.name}")
        return APPVIEW_BACKGROUND_POLLING_PERIOD_MS
    }

    inner class ComputerManagerBinder : Binder() {
        /**
         * Flow 版的计算机更新流。调用 [startPolling] 后，所有轮询结果都会从这里发射。
         */
        val computerUpdates: SharedFlow<ComputerDetails>
            get() = this@ComputerManagerService.computerUpdates

        fun startPolling() {
            startPollingInternal()
        }

        fun waitForReady() {
            synchronized(discoveryServiceConnection) {
                try {
                    while (discoveryBinder == null) {
                        (discoveryServiceConnection as Object).wait(1000)
                    }
                } catch (e: InterruptedException) {
                    e.printStackTrace()
                    Thread.currentThread().interrupt()
                }
            }
        }

        fun waitForPollingStopped() {
            while (activePolls.get() != 0) {
                try {
                    Thread.sleep(250)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }

        @Throws(InterruptedException::class)
        fun addComputerBlocking(fakeDetails: ComputerDetails): Boolean {
            return this@ComputerManagerService.addComputerBlocking(fakeDetails)
        }

        fun removeComputer(computer: ComputerDetails): Boolean =
            this@ComputerManagerService.removeComputer(computer)

        fun updateComputer(computer: ComputerDetails) {
            this@ComputerManagerService.updateComputer(computer)
        }

        fun markComputerNotPaired(computer: ComputerDetails, source: String) {
            this@ComputerManagerService.markComputerNotPaired(computer, source)
        }

        internal fun pairInvited(route: LanDirectRuntime.InviteRoute, http: NvHTTP, pin: String): PairingManager.PairResult {
            val failed = PairingManager.PairResult(PairingManager.PairState.FAILED, null)
            val uuid = route.uuid
            val started = synchronized(hostWrites) { removalSerial }
            route.requireCurrent()
            val info = http.getServerInfo(true)
            val host = http.getComputerDetails(info)
            val prior = http.serverCert
            if (host.uuid != uuid || host.httpsPort != route.httpsPort ||
                !PairStateTrust.invitationNeedsPin(host, prior != null)) return failed
            val manager = http.pairingManager
            val result = manager.pair(info, pin)
            if (result.state != PairingManager.PairState.PAIRED) return result
            val certificate = manager.pairedCert ?: return failed
            // Re-read the identity over paired TLS before making a durable host.
            val verified = http.getComputerDetails(true)
            if (verified.uuid != uuid || !verified.serverInfoTrustedByCert || verified.pairState != PairingManager.PairState.PAIRED) return failed
            route.requireCurrent()
            if (!getLocalDatabaseReference()) return failed
            try {
                synchronized(hostWrites) {
                    if ((lastRemoval[uuid] ?: 0L) > started || Thread.currentThread().isInterrupted) return failed
                    val previous = dbManager.getComputerByUUID(uuid)
                    // Keep the original pin throughout re-pairing. A failed PIN must
                    // leave the saved host and its routes untouched.
                    if (previous?.serverCert != prior || getComputerSnapshot(uuid)?.serverCert != prior ||
                        (prior != null && certificate != prior)) return failed
                    // Neither the loopback forward nor addresses advertised by the remote PC
                    // belong in the saved LAN route list.
                    val saved = previous ?: ComputerDetails().apply {
                        this.uuid = uuid
                        name = verified.name
                    }
                    saved.serverCert = certificate
                    saved.pairState = PairingManager.PairState.PAIRED
                    if (!dbManager.updateComputer(saved, allowInsert = true)) return failed
                    publishSavedHost(saved, invitationPaired = true)
                }
            } finally {
                releaseLocalDatabaseReference()
            }
            return result
        }

        fun pairComputer(computer: ComputerDetails, http: NvHTTP, pin: String): PairingManager.PairResult =
            this@ComputerManagerService.pairComputer(computer, http, pin)

        fun verifyCurrentPairState(computer: ComputerDetails, source: String): PairStateVerificationResult {
            return this@ComputerManagerService.verifyCurrentPairState(computer, source)
        }

        fun stopPolling() {
            this@ComputerManagerService.onUnbind(null)
        }

        fun getAppListPoller(host: ComputerDetails, route: HostRoute?, previous: ApplistPoller?): ApplistPoller? {
            val canonical = host.uuid?.let(::getComputer)?.takeIf { it.serverCert == host.serverCert }
            if (canonical != null && previous?.matches(canonical, route) == true) return previous
            previous?.stop()
            return canonical?.let { ApplistPoller(it, route) }
        }

        suspend fun probeRoutes(uuid: String, excluding: RouteEndpoint? = null, forPairing: Boolean = false,
                                includeTemporaryDirect: Boolean = true): List<RouteProbeResult> =
            probeKnownRoutes(uuid, null, excluding, forPairing, includeTemporaryDirect)

        suspend fun probeRoute(uuid: String, endpoint: RouteEndpoint, forPairing: Boolean = false): RouteProbeResult? =
            probeKnownRoutes(uuid, endpoint, forPairing = forPairing).firstOrNull()

        internal suspend fun probeRoute(uuid: String, lan: LanEnrolledHostRoute.Result.VerifiedLan): RouteProbeResult? =
            if (lan.isCurrent()) probeKnownRoutes(uuid, lan.route.endpoint, forPairing = false,
                verifiedLan = lan).firstOrNull() else null

        fun setPreferredRoute(uuid: String, endpoint: RouteEndpoint?): Boolean =
            editRouteSettings(uuid) { dbManager.setPreferredRoute(uuid, endpoint) }

        fun clearPreferredRoute(uuid: String, expected: RouteEndpoint): Boolean =
            editRouteSettings(uuid) { dbManager.clearPreferredRoute(uuid, expected) }

        fun addManualRoute(uuid: String, endpoint: RouteEndpoint, label: String?): Boolean =
            editRouteSettings(uuid) { dbManager.addManualRoute(uuid, endpoint, label) }

        fun updateManualRoute(uuid: String, previous: RouteEndpoint, endpoint: RouteEndpoint, label: String?): Boolean =
            editRouteSettings(uuid, replacesRoutes = true) { dbManager.updateManualRoute(uuid, previous, endpoint, label) }

        fun removeManualRoute(uuid: String, endpoint: RouteEndpoint): Boolean =
            editRouteSettings(uuid, replacesRoutes = true) { dbManager.removeManualRoute(uuid, endpoint) }

        fun setForegroundComputer(uuid: String?) {
            if (uuid.isNullOrEmpty()) {
                clearForegroundComputer(null)
                return
            }

            if (foregroundComputerUuid != uuid) {
                foregroundComputerUuid = uuid
                LimeLog.info("AppView foreground computer set to $uuid; background polling will slow down")
            }
        }

        fun clearForegroundComputer(uuid: String?) {
            if (uuid == null || foregroundComputerUuid == uuid) {
                if (foregroundComputerUuid != null) {
                    LimeLog.info("AppView foreground computer cleared; background polling restored")
                }
                foregroundComputerUuid = null
            }
        }

        fun getUniqueId(): String {
            return idManager.uniqueId
        }

        fun getComputer(uuid: String): ComputerDetails? {
            synchronized(pollingTuples) {
                for (tuple in pollingTuples) {
                    if (uuid == tuple.computer.uuid) {
                        return tuple.computer
                    }
                }
            }
            return null
        }

        /** Returns the timestamp of the latest completed server poll. */
        fun getLastSuccessfulPollMs(uuid: String): Long = synchronized(pollingTuples) {
            val lastCommittedPollMs = pollingTuples.firstOrNull {
                it.computer.uuid.equals(uuid, ignoreCase = true)
            }?.lastSuccessfulPollMs ?: 0L
            val recentPollTimesMs = recentPollResults.entries
                .asSequence()
                .filter { it.key.uuid.equals(uuid, ignoreCase = true) }
                .map { it.value.pollTimeMs }
                .asIterable()
            latestKnownHostPollMs(lastCommittedPollMs, recentPollTimesMs)
        }

        fun getComputerSnapshot(uuid: String): ComputerDetails? = captureRouteInspection(uuid)?.host

        // Admit the attempt before it waits on native work, using the same lock as pairing retirement.
        internal fun beginVerifiedDirectOpen(
            uuid: String, certificate: X509Certificate, preflight: Boolean = false
        ): LanDirectRuntime.OpenAttempt? =
            synchronized(pollingTuples) {
                val host = captureRouteInspection(uuid)?.host ?: return@synchronized null
                if (host.serverCert != certificate ||
                    (preflight && LanEnrolledHostRoute.probeCertificate(host) == null)) null
                else LanDirectRuntime.beginOpen(host, preflight)
            }

        /** Publish only the identity and local endpoint just verified by the strict runtime. */
        internal fun adoptVerifiedDirect(connection: LanDirectRuntime.Result.Connected, attempt: LanDirectRuntime.OpenAttempt): Boolean {
            val verified = connection.details
            if (attempt.preflight || !LanDirectRuntime.isFeatureEnabled()) return false
            val uuid = attempt.uuid
            val tuple = synchronized(pollingTuples) { pollingTuples.firstOrNull { it.computer.uuid == uuid } }
                ?: return false
            // Serialize with the poll commit, not its socket wait. The new epoch rejects late replies.
            synchronized(hostWrites) {
                synchronized(pollingTuples) {
                    if (attempt.retired || Thread.currentThread().isInterrupted || tuple !in pollingTuples) return false
                    if (attempt.host.routeNetworkGeneration != networkGeneration.get()) return false
                    val current = tuple.computer
                    val direct = LanDirectRuntime.activeAddress(current, connection.instance) ?: return false
                    if (current.serverCert == null || current.serverCert != verified.serverCert ||
                        verified.uuid != uuid || verified.state != ComputerDetails.State.ONLINE ||
                        verified.activeAddress != direct) return false
                    tuple.publishVerifiedDirect(DirectSelection(connection.instance, direct), SystemClock.elapsedRealtime())
                }
                recentPollResults.keys.removeAll { it.uuid == uuid }
                endpointProbes.invalidate { it.uuid == uuid }
                emitComputerUpdate(tuple.computer)
                return true
            }
        }

        fun invalidateStateForComputer(uuid: String) {
            // Lookup and mutation use separate acquisitions: poll threads hold a tuple's
            // networkLock for the whole runPoll() and take pollingTuples inside it, so
            // waiting on a networkLock while holding pollingTuples can deadlock them.
            // Revalidate under networkLock (re-taking pollingTuples there is the one
            // allowed nesting direction) so a tuple replaced or removed between the
            // acquisitions is not mutated.
            val targets = synchronized(pollingTuples) {
                pollingTuples.filter { uuid == it.computer.uuid }
            }
            for (tuple in targets) {
                synchronized(tuple.networkLock) {
                    if (synchronized(pollingTuples) { pollingTuples.contains(tuple) }) {
                        tuple.computer.state = ComputerDetails.State.UNKNOWN
                    }
                }
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        discoveryBinder?.stopDiscovery()

        pollingActive = false
        synchronized(pollingTuples) {
            for (tuple in pollingTuples) {
                tuple.job?.cancel()
                tuple.job = null
            }
        }

        return false
    }

    private fun populateExternalAddress(details: ComputerDetails) {
        if (!stunEnabled() || !details.canRefreshRemoteAddressWithStun || details.state != ComputerDetails.State.ONLINE) return
        try {
            val network = stunNetworkFor(details) ?: return
            val attempt = stunCache.begin(network, SystemClock.elapsedRealtime()) ?: return
            val job = serviceScope.launch(STUN_DISPATCHER, start = CoroutineStart.LAZY) {
                var result: String? = null
                try {
                    if (!stunEnabled() || !stunCache.isCurrent(attempt)) return@launch
                    val timeout = minOf(timeoutManager?.stunTimeout ?: 5000, 5000).toLong()
                    val context = coroutineContext
                    LimeLog.info("STUN query started on local network")
                    result = withTimeoutOrNull(timeout) {
                        val queryContext = coroutineContext
                        runInterruptible {
                            StunClient.query("stun.moonlight-stream.org", 3478, timeout,
                                network::getAllByName, network::bindSocket, queryContext::ensureActive)
                        }
                    }
                    context.ensureActive()
                    if (stunCache.finish(attempt, result, SystemClock.elapsedRealtime()) && result != null) {
                        LimeLog.info("STUN result ready for normal host poll")
                    } else {
                        LimeLog.info("STUN query unavailable; host polling continues independently")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    LimeLog.warning("STUN query failed; host polling continues independently")
                } finally {
                    stunCache.finish(attempt, result, SystemClock.elapsedRealtime())
                }
            }
            stunJob = job
            job.invokeOnCompletion { stunCache.finish(attempt, null, SystemClock.elapsedRealtime()) }
            job.start()
        } catch (_: RuntimeException) {
            LimeLog.warning("STUN local network unavailable")
        }
    }

    private fun stunEnabled(): Boolean =
        preferences.getBoolean(PreferenceConfiguration.ENABLE_STUN_PREF_STRING, false)

    private fun invalidateStunQuery() {
        stunCache.invalidate()
        stunJob?.cancel()
    }

    private fun stunNetworkFor(details: ComputerDetails): Network? {
        val host = details.activeAddress?.address ?: return null
        if (!NetHelper.isIpLiteral(host)) return null
        val localAddress = try { InetAddress.getByName(host) } catch (_: IOException) { return null }
        if (localAddress !is Inet4Address || !localAddress.isSiteLocalAddress) return null
        return selectStunNetwork(host)
    }

    private fun selectStunNetwork(host: String): Network? {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val hostAddress = InetAddress.getByName(host)
        val active = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) manager.activeNetwork else null
        return (listOfNotNull(active) + manager.allNetworks).distinct().firstOrNull { network ->
            manager.getNetworkCapabilities(network)?.let { caps ->
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            } == true && manager.getLinkProperties(network)?.routes?.any { route ->
                !route.isDefaultRoute && route.matches(hostAddress)
            } == true
        }
    }

    private fun cachedStunAddress(details: ComputerDetails): ComputerDetails.AddressTuple? {
        if (!stunEnabled()) return null
        return try {
            val network = stunNetworkFor(details) ?: return null
            val address = stunCache.cached(network, SystemClock.elapsedRealtime()) ?: return null
            ComputerDetails.AddressTuple(address, details.guessExternalPort())
        } catch (_: RuntimeException) {
            LimeLog.warning("STUN local network unavailable")
            null
        }
    }

    private fun editRouteSettings(uuid: String, replacesRoutes: Boolean = false, edit: () -> Boolean): Boolean {
        if (!getLocalDatabaseReference()) return false
        try {
            // Serialize preference writes and their publication, without waiting for a host's network I/O.
            synchronized(hostWrites) {
                val tuple = synchronized(pollingTuples) { pollingTuples.firstOrNull { it.computer.uuid == uuid } } ?: return false
                val current = tuple.computer
                if (!edit()) return false
                val saved = dbManager.getComputerByUUID(uuid) ?: return false
                if (replacesRoutes) {
                    publishSavedHost(saved)
                    return true
                }
                synchronized(pollingTuples) {
                    for (route in saved.savedRoutes) current.recordRoute(route)
                    current.preferredRoute = saved.preferredRoute
                    current.routeSettingsUpdatedAt = saved.routeSettingsUpdatedAt
                    current.ipv6Disabled = saved.ipv6Disabled
                    if (current.ipv6Disabled) {
                        current.ipv6Address = null
                        if (ComputerDetails.isIpv6Address(current.activeAddress)) {
                            current.activeAddress = null
                            current.httpsPort = 0
                        }
                        current.availableAddresses.removeAll(ComputerDetails::isIpv6Address)
                    }
                    tuple.refreshRoutePortVersions()
                }
                emitComputerUpdate(current)
                return true
            }
        } finally {
            releaseLocalDatabaseReference()
        }
    }

    private fun createDiscoveryListener(): MdnsDiscoveryListener {
        return object : MdnsDiscoveryListener {
            override fun notifyComputerAdded(computer: MdnsComputer) {
                val details = ComputerDetails()

                if (computer.getLocalAddress() != null) {
                    details.localAddress = ComputerDetails.AddressTuple(computer.getLocalAddress()!!.hostAddress!!, computer.getPort())
                }
                if (computer.getIpv6Address() != null) {
                    details.ipv6Address = ComputerDetails.AddressTuple(computer.getIpv6Address()!!.hostAddress!!, computer.getPort())
                }

                try {
                    if (!addComputerBlocking(details, fromMdns = true)) {
                        LimeLog.warning("Auto-discovered PC failed to respond: $details")
                    }
                } catch (e: InterruptedException) {
                    e.printStackTrace()
                    Thread.currentThread().interrupt()
                }
            }

            override fun notifyDiscoveryFailure(e: Exception) {
                LimeLog.severe("mDNS discovery failed")
                e.printStackTrace()
            }
        }
    }

    private fun addTuple(details: ComputerDetails) {
        synchronized(pollingTuples) {
            for (tuple in pollingTuples) {
                if (tuple.computer.uuid == details.uuid) {
                    tuple.publishRediscovery(details)
                    if (pollingActive && tuple.job == null) {
                        startPollingJob(tuple)
                    }
                    return
                }
            }

            val tuple = PollingTuple(details, null)
            if (pollingActive) {
                startPollingJob(tuple)
            }
            pollingTuples.add(tuple)
        }
    }

    // Called after a transaction that can replace routes commits, with hostWrites held.
    private fun publishSavedHost(saved: ComputerDetails, invitationPaired: Boolean = false) {
        val uuid = requireNotNull(saved.uuid)
        synchronized(pollingTuples) {
            val tuple = pollingTuples.firstOrNull { it.computer.uuid == uuid }
            if (tuple == null) {
                addTuple(saved)
                emitComputerUpdate(saved)
                return
            }
            val current = tuple.computer
            val routes = saved.knownRoutes().associateBy { it.endpoint }
            if (!invitationPaired && saved.serverCert == current.serverCert && saved.preferredRoute == current.preferredRoute &&
                saved.ipv6Disabled == current.ipv6Disabled && current.knownRoutes().associateBy { it.endpoint } == routes) {
                current.routeSettingsUpdatedAt = saved.routeSettingsUpdatedAt
                return
            }
            tuple.pairStateEpoch++
            recentPollResults.keys.removeAll { it.uuid == uuid }
            endpointProbes.invalidate { it.uuid == uuid }
            if (saved.serverCert != current.serverCert) {
                tuple.job?.cancel()
                pollingTuples.remove(tuple)
                HostCacheKey.fromUuid(uuid)?.let { CacheHelper.deleteCacheFile(cacheDir, "applist", it) }
                sendAppListWidgetRefresh(uuid)
                addTuple(saved)
                emitComputerUpdate(saved)
                return
            }

            if (invitationPaired) {
                PairStateTrust.acceptPairing(current, requireNotNull(saved.serverCert))
                emitComputerUpdate(current)
                return
            }

            // Keep references held by the grid and app-list poller, replacing the saved candidates
            // rather than merging addresses and labels which may have been removed.
            current.localAddress = saved.localAddress
            current.remoteAddress = saved.remoteAddress
            current.remoteAddressFromStun = saved.remoteAddressFromStun
            current.manualAddress = saved.manualAddress
            current.ipv6Address = saved.ipv6Address
            current.ipv6Disabled = saved.ipv6Disabled
            current.savedRoutes = saved.savedRoutes
            current.preferredRoute = saved.preferredRoute
            current.routeSettingsUpdatedAt = saved.routeSettingsUpdatedAt
            val direct = tuple.directSelection?.takeIf { it.isCurrentFor(current) }?.address
            current.reconcileSavedRouteAddresses(saved, routes, direct)
            tuple.refreshRoutePortVersions()
            emitComputerUpdate(current)
        }
    }

    @Throws(InterruptedException::class)
    fun addComputerBlocking(fakeDetails: ComputerDetails, fromMdns: Boolean = false): Boolean {
        val addedAt = synchronized(hostWrites) { removalSerial }
        val supplied = ComputerDetails(fakeDetails)
        val advertised = if (fromMdns) supplied.knownRoutes().map { it.endpoint }.toSet() else emptySet()
        val discovery = pollComputer(supplied)
        if (!isPollCurrent(discovery.key)) return false
        val uuid = discovery.reply?.uuid ?: return false
        supplied.uuid = uuid
        val existing = captureRouteInspection(uuid)
        if (existing != null) {
            supplied.serverCert = existing.host.serverCert
            supplied.ipv6Disabled = existing.host.ipv6Disabled
        }
        // Verify only the supplied endpoints. The initial unauthenticated serverinfo is for
        // discovering the UUID, not for supplying alternative destinations to a paired host.
        if (!runPoll(supplied, true, 0, addedAt, advertised, existing)) return false
        fakeDetails.update(supplied)
        populateExternalAddress(fakeDetails)
        return true
    }

    fun removeComputer(computer: ComputerDetails): Boolean {
        val uuid = computer.uuid ?: return false
        if (!getLocalDatabaseReference()) return false
        try {
            synchronized(hostWrites) {
                val saved = dbManager.getComputerByUUID(uuid)
                // Another window may already have removed the row. Still retire the stale card and binding.
                val removed = removeRemoteCredentials(uuid, saved?.serverCert ?: computer.serverCert) {
                    saved == null || dbManager.deleteComputer(saved)
                }
                if (!removed) return false
                lastRemoval[uuid] = ++removalSerial
                synchronized(pollingTuples) {
                    val tuple = pollingTuples.firstOrNull { it.computer.uuid == uuid }
                    LanDirectRuntime.retire(uuid, null, serviceScope)
                    tuple?.job?.cancel()
                    pollingTuples.remove(tuple)
                    recentPollResults.keys.removeAll { it.uuid == uuid }
                    endpointProbes.invalidate { it.uuid == uuid }
                }
                return true
            }
        } catch (_: SQLiteException) {
            LimeLog.warning("Could not delete saved host")
            return false
        } finally {
            releaseLocalDatabaseReference()
        }
    }

    private fun clearLostPairing(uuid: String, hostCert: X509Certificate?) {
        LanEnrollmentStore.pairingLost(applicationContext, uuid, hostCert) {
            PlatformBinding.getCryptoProvider(this).getClientCertificate()
        }
    }

    // Called with hostWrites held, outside pollingTuples, before another pairing can commit.
    private fun removeRemoteCredentials(uuid: String, hostCert: X509Certificate?,
                                        deleteHost: () -> Boolean = { true }): Boolean {
        val removed = try {
            val clientCert = hostCert?.let { PlatformBinding.getCryptoProvider(this).getClientCertificate() }
            LanEnrollmentStore.removeHost(applicationContext, uuid, hostCert, clientCert, deleteHost)
        } catch (_: Exception) {
            false
        }
        if (!removed) LimeLog.warning("Could not complete remote credential or host removal")
        return removed
    }

    fun updateComputer(computer: ComputerDetails) {
        val uuid = computer.uuid ?: return
        editRouteSettings(uuid) { dbManager.setIpv6Disabled(uuid, computer.ipv6Disabled) }
    }

    private fun captureRouteInspection(uuid: String): RouteInspection? = synchronized(pollingTuples) {
        val tuple = pollingTuples.firstOrNull { it.computer.uuid == uuid } ?: return null
        val generation = networkGeneration.get()
        val host = ComputerDetails(tuple.computer).apply {
            routeNetworkGeneration = generation
            tuple.expiredDirectSelection()?.let { forgetDirectAddress(it.address) }
        }
        RouteInspection(tuple, host, generation, tuple.pairStateEpoch)
    }

    private fun clearReleasedDirectRoutes() {
        val published = synchronized(pollingTuples) { pollingTuples.filter { it.directSelection != null } }
        for (tuple in published) {
            val updated = synchronized(tuple.networkLock) {
                synchronized(pollingTuples) route@{
                    if (tuple !in pollingTuples) return@route null
                    val expired = tuple.expiredDirectSelection() ?: return@route null
                    tuple.directSelection = null
                    tuple.pairStateEpoch++
                    tuple.computer.forgetDirectAddress(expired.address)
                    tuple.refreshRoutePortVersions()
                    tuple.computer
                }
            }
            if (updated != null) emitComputerUpdate(updated)
        }
    }

    private fun isCurrent(request: RouteInspection): Boolean = synchronized(pollingTuples) {
        request.isCurrentIn(pollingTuples, networkGeneration.get())
    }

    private fun pairComputer(computer: ComputerDetails, http: NvHTTP, pin: String): PairingManager.PairResult {
        val failed = PairingManager.PairResult(PairingManager.PairState.FAILED, null)
        val uuid = computer.uuid ?: return failed
        val request = captureRouteInspection(uuid) ?: return failed
        if (request.host.serverCert != computer.serverCert) return failed
        val endpoint = RouteEndpoint.fromLegacy(computer.activeAddress) ?: return failed
        val initialPort = http.httpsPort
        val manager = http.pairingManager
        val result = manager.pair(http.getServerInfo(true), pin)
        if (result.state != PairingManager.PairState.PAIRED) return result
        val certificate = manager.pairedCert ?: return failed
        if (!getLocalDatabaseReference()) return failed
        try {
            synchronized(request.tuple.networkLock) {
                synchronized(hostWrites) {
                    if (!isCurrent(request) ||
                        !request.acceptsPairResponse(RoutePortChange(endpoint, initialPort, http.httpsPort))) return failed
                    val canonical = request.tuple.computer
                    val saved = ComputerDetails(canonical).apply { serverCert = certificate }
                    if (!dbManager.updateComputer(saved, allowInsert = false)) return failed
                    synchronized(pollingTuples) {
                        request.tuple.pairStateEpoch++
                        PairStateTrust.acceptPairing(canonical, certificate)
                        if (computer !== canonical) PairStateTrust.acceptPairing(computer, certificate)
                    }
                    recentPollResults.keys.removeAll { it.uuid == uuid }
                    endpointProbes.invalidate { it.uuid == uuid }
                    emitComputerUpdate(canonical)
                }
            }
            return result
        } catch (e: SQLiteException) {
            LimeLog.warning("Unable to save pairing for $uuid: ${e.message}")
            return failed
        } finally {
            releaseLocalDatabaseReference()
        }
    }

    private fun markComputerNotPaired(
        computer: ComputerDetails, source: String,
        request: RouteInspection? = computer.uuid?.let(::captureRouteInspection),
        responsePort: RoutePortChange? = null
    ): Boolean {
        val uuid = computer.uuid ?: return false
        val inspection = request ?: return false
        if (inspection.host.serverCert != computer.serverCert) return false
        synchronized(inspection.tuple.networkLock) {
            synchronized(hostWrites) {
                val canonical = inspection.tuple.computer
                synchronized(pollingTuples) {
                    if (!isCurrent(inspection) || responsePort != null && !inspection.acceptsPairResponse(responsePort)) return false
                    inspection.tuple.pairStateEpoch++
                    LanDirectRuntime.retire(uuid, null, serviceScope)
                    applyNotPairedState(canonical)
                    if (canonical !== computer) applyNotPairedState(computer)
                }
                LimeLog.warning("$source reported not paired for ${canonical.name ?: uuid}")
                recentPollResults.keys.removeAll { it.uuid == uuid }
                endpointProbes.invalidate { it.uuid == uuid }
                HostCacheKey.fromUuid(uuid)?.let { CacheHelper.deleteCacheFile(cacheDir, "applist", it) }
                sendAppListWidgetRefresh(uuid)
                if (getLocalDatabaseReference()) {
                    try {
                        dbManager.updateComputer(canonical, allowInsert = false)
                    } finally {
                        releaseLocalDatabaseReference()
                    }
                }
                clearLostPairing(uuid, inspection.host.serverCert)
                emitComputerUpdate(canonical)
                return true
            }
        }
    }

    private fun verifyCurrentPairState(computer: ComputerDetails, source: String): PairStateVerificationResult {
        val request = computer.uuid?.let(::captureRouteInspection) ?: return PairStateVerificationResult.UNKNOWN
        val target = if (computer === request.tuple.computer) request.host else ComputerDetails(computer)
        if (request.host.serverCert != target.serverCert) return PairStateVerificationResult.UNKNOWN
        return try {
            val address = ServerHelper.getCurrentAddressFromComputer(target)
            val httpConn = NvHTTP(
                address,
                target.httpsPort,
                idManager.uniqueId,
                "",
                target.serverCert,
                PlatformBinding.getCryptoProvider(this)
            )
            val polled = httpConn.getComputerDetails(true)
            if (polled.uuid == null || polled.uuid != target.uuid) return PairStateVerificationResult.UNKNOWN
            polled.activeAddress = address
            val responsePort = RoutePortChange(RouteEndpoint.from(address), target.httpsPort, polled.httpsPort)
            when {
                polled.pairState == PairingManager.PairState.PAIRED && polled.serverInfoTrustedByCert -> {
                    if (markComputerVerifiedPaired(computer, polled, request, responsePort)) PairStateVerificationResult.VERIFIED_PAIRED
                    else PairStateVerificationResult.UNKNOWN
                }
                PairStateTrust.isTrustedNotPaired(polled) -> {
                    if (markComputerNotPaired(computer, source, request, responsePort)) PairStateVerificationResult.NOT_PAIRED
                    else PairStateVerificationResult.UNKNOWN
                }
                else -> {
                    LimeLog.warning("$source pair-state verification was not trusted for ${computer.name}")
                    PairStateVerificationResult.UNKNOWN
                }
            }
        } catch (e: HostHttpResponseException) {
            LimeLog.warning("$source pair-state verification failed for ${computer.name}: ${e.message}")
            PairStateVerificationResult.UNKNOWN
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            LimeLog.warning("$source pair-state verification interrupted for ${computer.name}")
            PairStateVerificationResult.UNKNOWN
        } catch (e: Exception) {
            LimeLog.warning("$source pair-state verification skipped for ${computer.name}: ${e.message}")
            PairStateVerificationResult.UNKNOWN
        }
    }

    private fun markComputerVerifiedPaired(
        computer: ComputerDetails, verified: ComputerDetails, request: RouteInspection, responsePort: RoutePortChange
    ): Boolean {
        synchronized(request.tuple.networkLock) {
            synchronized(hostWrites) {
                synchronized(pollingTuples) {
                    if (!isCurrent(request) || !request.acceptsPairResponse(responsePort)) return false
                    val canonical = request.tuple.computer
                    verified.serverCert = request.host.serverCert
                    applyVerifiedPairState(canonical, verified)
                    request.tuple.refreshRoutePortVersions()
                    if (computer !== canonical) computer.update(verified)
                    emitComputerUpdate(canonical)
                    return true
                }
            }
        }
    }

    private fun applyNotPairedState(computer: ComputerDetails) {
        computer.state = ComputerDetails.State.ONLINE
        computer.pairState = PairingManager.PairState.NOT_PAIRED
        computer.serverCert = null
        computer.rawAppList = null
        computer.serverInfoTrustedByCert = false
        computer.pairStateTrusted = false
    }

    private fun sendAppListWidgetRefresh(computerUuid: String) {
        val refreshIntent = Intent(com.limelight.widget.GameListWidgetProvider.ACTION_REFRESH_WIDGET)
        refreshIntent.component = ComponentName(this, com.limelight.widget.GameListWidgetProvider::class.java)
        refreshIntent.putExtra(com.limelight.widget.GameListWidgetProvider.EXTRA_COMPUTER_UUID, computerUuid)
        sendBroadcast(refreshIntent)
    }

    private fun getLocalDatabaseReference(): Boolean {
        while (true) {
            val count = dbRefCount.get()
            if (count == 0) return false
            if (dbRefCount.compareAndSet(count, count + 1)) return true
        }
    }

    private fun releaseLocalDatabaseReference() {
        if (dbRefCount.decrementAndGet() == 0) {
            dbManager.close()
        }
    }

    private fun emitComputerUpdate(details: ComputerDetails) {
        val trustedDetails = PairStateTrust.sanitizePollResult(details, details, "update")
        if (trustedDetails !== details) {
            details.update(trustedDetails)
        }
        _computerUpdates.tryEmit(details)
    }

    private fun toNvHttpTimeoutConfig(timeoutConfig: DynamicTimeoutManager.TimeoutConfig?): NvHTTP.TimeoutConfig {
        if (timeoutConfig == null) {
            return NvHTTP.TimeoutConfig.DEFAULT
        }

        return NvHTTP.TimeoutConfig(
            connectTimeoutMs = timeoutConfig.connectTimeout,
            readTimeoutMs = timeoutConfig.readTimeout,
            shortConnectTimeoutMs = minOf(timeoutConfig.connectTimeout, NvHTTP.SHORT_CONNECTION_TIMEOUT)
        )
    }

    private fun findPollingTuple(details: ComputerDetails): PollingTuple? {
        synchronized(pollingTuples) {
            for (tuple in pollingTuples) {
                if (tuple.computer === details ||
                    (details.uuid != null && tuple.computer.uuid == details.uuid)
                ) {
                    return tuple
                }
            }
        }
        return null
    }

    private suspend fun readEndpoint(
        host: ComputerDetails, route: HostRoute, generation: Int, pairEpoch: Long,
        strictDirect: Boolean = false, boundNetwork: Network? = null
    ): ComputerDetails? {
        val endpoint = route.endpoint
        val key = EndpointRequest(generation, pairEpoch, host.uuid, host.serverCert, endpoint, route.httpsPort,
            host.routePortVersions[endpoint] ?: 0L, boundNetwork)
        val likelyOnline = host.state == ComputerDetails.State.ONLINE && host.activeAddress == endpoint.asTuple()
        return endpointProbes.request(key) {
            if (networkGeneration.get() != generation) return@request null
            val statsKey = RouteHealthKey(generation, key.uuid, endpoint)
            val config = toNvHttpTimeoutConfig(timeoutManager?.getDynamicTimeoutConfig(statsKey))
            val deadline = HttpRequestDeadline(ROUTE_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val started = SystemClock.elapsedRealtime()
            val reply = coroutineScope {
                val work = async(Dispatchers.IO) {
                    fun read(httpsPort: Int): ComputerDetails {
                        val http = NvHTTP(endpoint.asTuple(), httpsPort, idManager.uniqueId, "", key.certificate,
                            PlatformBinding.getCryptoProvider(this@ComputerManagerService), config,
                            socketFactory = boundNetwork?.socketFactory)
                        return http.getComputerDetails(http.getServerInfo(likelyOnline, deadline))
                    }
                    try {
                        val polled = try {
                            read(key.httpsPort)
                        } catch (e: ConnectException) {
                            // A strict tunnel must never fall back to probing a different HTTPS port.
                            if (strictDirect || LanDirectRuntime.activeAddress(host) == endpoint.asTuple() ||
                                key.httpsPort == 0 || key.certificate == null || deadline.isExpired) throw e
                            read(0)
                        }
                        polled.takeIf { it.uuid != null && (key.uuid == null || key.uuid == it.uuid) &&
                            (key.certificate == null || it.pairStateTrusted) }
                    } catch (_: IOException) {
                        null
                    } catch (_: XmlPullParserException) {
                        null
                    } catch (_: InterruptedException) {
                        null
                    } catch (e: IllegalArgumentException) {
                        LimeLog.warning("Invalid serverinfo from $endpoint: ${e.message}")
                        null
                    }
                }
                try {
                    work.await()
                } finally {
                    deadline.cancel()
                }
            }
            currentCoroutineContext().ensureActive()
            if (networkGeneration.get() != generation) return@request null
            if (reply == null) {
                timeoutManager?.recordFailure(statsKey)
                null
            } else {
                val elapsed = SystemClock.elapsedRealtime() - started
                timeoutManager?.recordSuccess(statsKey, elapsed)
                reply
            }
        }
    }

    private suspend fun probeKnownRoutes(uuid: String, only: RouteEndpoint?, excluding: RouteEndpoint? = null,
                                         forPairing: Boolean, includeTemporaryDirect: Boolean = true,
                                         verifiedLan: LanEnrolledHostRoute.Result.VerifiedLan? = null): List<RouteProbeResult> {
        val request = captureRouteInspection(uuid) ?: return emptyList()
        val (tuple, host, generation, epoch) = request
        val routes = host.knownRoutes().filter {
            (only == null || only == it.endpoint) && it.endpoint != excluding &&
                (includeTemporaryDirect || !host.isTemporaryDirectEndpoint(it.endpoint))
        }
        val results = coroutineScope {
            routes.map { route ->
                async {
                    // Use the LAN handshake's port for this request without treating it as a cached observation.
                    val probe = if (route.httpsPort == 0 && verifiedLan != null) {
                        route.copy(httpsPort = verifiedLan.route.httpsPort)
                    } else route
                    val reply = if (host.ipv6Disabled && ':' in route.endpoint.host) null else try {
                        withTimeoutOrNull(ROUTE_PROBE_TIMEOUT_MS) {
                            readEndpoint(host, probe, generation, epoch, boundNetwork = verifiedLan?.network)
                        }
                    } catch (_: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        null // Network, host or pairing identity changed while the request was running.
                    }
                    verifiedRouteResult(host, route, reply, forPairing)
                }
            }.awaitAll()
        }
        return withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            synchronized(hostWrites) {
                if (!getLocalDatabaseReference()) return@synchronized emptyList()
                try {
                    if (!isCurrent(request) || verifiedLan?.isCurrent() == false) return@synchronized emptyList()
                    val current = tuple.computer
                    val usable = results.zip(routes).filter { (result, original) ->
                        result.portVersion == (current.routePortVersions[original.endpoint] ?: 0L)
                    }
                    val changes = usable.mapNotNull { (result, original) ->
                        val livePort = tuple.publishedPorts[original.endpoint] ?: return@mapNotNull null
                        if (result.reachable && original.httpsPort != result.route.httpsPort &&
                            isProbePortCurrent(livePort, original.httpsPort, result.route.httpsPort) &&
                            (!forPairing || result.computer?.serverInfoTrustedByCert == true)) {
                            RoutePortChange(original.endpoint, original.httpsPort, result.route.httpsPort)
                        } else null
                    }
                    if (changes.isNotEmpty()) {
                        try {
                            val accepted = dbManager.recordObservedRoutes(uuid, changes)
                            if (accepted.isNotEmpty()) synchronized(pollingTuples) {
                                current.applyObservedRoutePorts(accepted)
                                tuple.refreshRoutePortVersions()
                            }
                        } catch (e: android.database.sqlite.SQLiteException) {
                            LimeLog.warning("Could not cache observed route ports: ${e.message}")
                        }
                    }
                    // Our own publication can advance the version. Consumers must see that revision.
                    usable.map { (result, original) ->
                        val version = current.routePortVersions[original.endpoint] ?: 0L
                        if (version == result.portVersion) result else {
                            result.computer?.routePortVersions = current.routePortVersions
                            result.copy(portVersion = version)
                        }
                    }
                } finally {
                    releaseLocalDatabaseReference()
                }
            }
        }
    }

    @Throws(InterruptedException::class)
    private fun parallelPollPc(host: ComputerDetails, tuple: PollingTuple?, generation: Int, epoch: Long): ComputerDetails? {
        val selected = tuple?.directSelection
        val direct = selected?.let { LanDirectRuntime.activeAddress(host, it.instance) }?.takeIf { it == host.activeAddress }
        if (direct != null && selected != null) {
            val address = direct
            val route = HostRoute(RouteEndpoint.from(address), httpsPort = address.port + LanDirectConfig.HTTPS_OFFSET)
            val result = runBlocking {
                try {
                    readEndpoint(host, route, generation, epoch, strictDirect = true)
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null // The shared request was invalidated, but the poller is still active.
                }
            }
            if (result != null && result.uuid == host.uuid && result.serverInfoTrustedByCert && result.pairStateTrusted &&
                LanDirectRuntime.activeAddress(host, selected.instance) == address) return ComputerDetails(result).apply {
                activeAddress = address
                httpsPort = route.httpsPort
                // Sunshine uses the overlay interface address for LocalIP on this route.
                localAddress = null
                availableAddresses = arrayListOf(address)
            }
        }
        val active = RouteEndpoint.fromLegacy(host.activeAddress)
        val diagnostics = networkDiagnostics.getLastDiagnostics()
        val ordered = host.knownRoutes().sortedBy { if (it.endpoint == active) 0 else 1 }
        val currentLan = RouteEndpoint.fromLegacy(host.localAddress)
        var shortestCooldownMs = Long.MAX_VALUE
        val probeCandidates = ordered.filter { route ->
            val endpoint = route.endpoint
            // Quick launch can consume the address published by background polling.
            if (direct != null && runCatching { LanEnrollmentNetwork.acquire(this, endpoint.host) }.isFailure) {
                return@filter false
            }
            if (host.ipv6Disabled && ':' in endpoint.host) return@filter false
            val manual = RouteSource.MANUAL in route.sources
            if (!route.allowsBackgroundProbe(diagnostics.networkType, currentLan, host.preferredRoute)) return@filter false
            val likelyOnline = host.state == ComputerDetails.State.ONLINE && endpoint == active
            val priority = host.pairState == PairingManager.PairState.PAIRED &&
                    (endpoint == active || endpoint == host.preferredRoute || manual)
            val cooldown = timeoutManager?.getProbeCooldownRemainingMs(RouteHealthKey(generation, host.uuid, endpoint), likelyOnline,
                if (priority) PAIRED_PRIORITY_PROBE_COOLDOWN_MAX_MS else null) ?: 0
            if (cooldown > 0) shortestCooldownMs = minOf(shortestCooldownMs, cooldown)
            cooldown == 0L
        }

        if (probeCandidates.isEmpty()) {
            if (shortestCooldownMs != Long.MAX_VALUE) {
                tuple?.nextProbeDelayMs = shortestCooldownMs
            }
            LimeLog.info("Fast poll: all candidate addresses are cooling down or skipped")
            return null
        }

        // 使用 runBlocking 在当前（已是后台）线程中构造结构化并发作用域；
        // 调用方要么在 Dispatchers.IO 协程的 runInterruptible 内，要么在 mDNS 发现线程，均非主线程。
        return runBlocking {
            val results = kotlinx.coroutines.channels.Channel<Pair<HostRoute, ComputerDetails?>>(probeCandidates.size)

            // 并发探测每个地址
            val probeJobs = probeCandidates.map { route ->
                launch(Dispatchers.IO) {
                    val polled = try {
                        readEndpoint(host, route, generation, epoch)
                            ?.takeIf { direct == null || it.serverInfoTrustedByCert }
                            ?.let(::ComputerDetails)
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        null // The service cancelled the shared work, not this caller.
                    } catch (e: Exception) {
                        LimeLog.warning("Poll exception for ${route.endpoint}: ${e.message}")
                        null
                    }
                    results.trySend(route to polled)
                }
            }

            var result: ComputerDetails? = null
            var firstResponseTime = 0L
            var completed = 0

            try {
                while (completed < probeCandidates.size) {
                    val pair = if (result != null) {
                        val remaining = COLLECTION_TIMEOUT_MS - (SystemClock.elapsedRealtime() - firstResponseTime)
                        if (remaining <= 0) {
                            LimeLog.info("Fast poll: collection window elapsed (collected ${result?.availableAddresses?.size} addresses)")
                            break
                        }
                        withTimeoutOrNull(remaining) { results.receiveCatching().getOrNull() }
                            ?: run {
                                LimeLog.info("Fast poll: timed out waiting for more responses")
                                null
                            }
                    } else {
                        results.receiveCatching().getOrNull()
                    } ?: break

                    completed++
                    val (route, polled) = pair
                    val addr = route.endpoint.asTuple()

                    if (polled != null) {
                        val observation = route.pollObservation(polled, pinned = host.serverCert != null)
                        if (result == null) {
                            result = polled
                            polled.activeAddress = addr
                            polled.addAvailableAddress(addr)
                            polled.recordRoute(observation)
                            firstResponseTime = SystemClock.elapsedRealtime()
                            LimeLog.info("Fast poll: got first response from address $addr")
                            val canReturnImmediately = addr == host.activeAddress &&
                                    (host.state == ComputerDetails.State.ONLINE ||
                                            timeoutManager?.isAddressHealthy(RouteHealthKey(generation, host.uuid, route.endpoint)) == true)
                            if (canReturnImmediately) {
                                LimeLog.info("Fast poll: returning immediately for healthy active address $addr")
                                break
                            }
                        } else if (result.uuid == polled.uuid && addr !in result.availableAddresses) {
                            result.addAvailableAddress(addr)
                            result.recordRoute(observation)
                            LimeLog.info("Fast poll: also got response from address $addr")
                        }
                    }
                }

                if (result == null) {
                    LimeLog.info("Fast poll: all addresses failed")
                }
            } finally {
                // 提前结束（拿够地址或超时）时取消未完成的探测
                probeJobs.forEach { it.cancel() }
                results.close()
            }

            result
        }
    }

    @Throws(InterruptedException::class)
    private fun pollComputer(details: ComputerDetails): PollRead {
        val (host, key) = synchronized(pollingTuples) {
            val tuple = findPollingTuple(details)
            val snapshot = ComputerDetails(details).apply {
                tuple?.expiredDirectSelection()?.let { forgetDirectAddress(it.address) }
            }
            val key = pollKeyFor(snapshot, tuple, networkGeneration.get())
            snapshot.routePortVersions = key.portVersions
            snapshot to key
        }
        val now = SystemClock.elapsedRealtime()
        recentPollResults[key]?.let { recent ->
            if (now - recent.pollTimeMs <= POLL_RESULT_REUSE_MS) {
                return PollRead(key, recent.details, recent.pollTimeMs)
            }
            recentPollResults.remove(key, recent)
        }
        val flight = PollFlight()
        val existing = activePollFlights.putIfAbsent(key, flight)
        if (existing != null) {
            existing.latch.await()
            return PollRead(key, existing.result, existing.observedAtMs)
        }
        try {
            val polled = parallelPollPc(host, key.tuple, key.network, key.pairEpoch) ?: return PollRead(key, null)
            synchronized(pollingTuples) {
                if (!isPollCurrent(key)) return PollRead(key, null)
                val finished = SystemClock.elapsedRealtime()
                // Only share responses with the same inputs, network and authenticated identity.
                recentPollResults.entries.removeAll { finished - it.value.pollTimeMs > POLL_RESULT_REUSE_MS }
                recentPollResults[key] = RecentPoll(polled, finished)
                flight.result = polled
                flight.observedAtMs = finished
                return PollRead(key, polled, finished)
            }
        } finally {
            flight.latch.countDown()
            activePollFlights.remove(key, flight)
        }
    }

    private fun isPollCurrent(key: PollKey): Boolean = synchronized(pollingTuples) {
        val tuple = key.tuple
        key.network == networkGeneration.get() && (tuple == null ||
            tuple in pollingTuples && tuple.pairStateEpoch == key.pairEpoch &&
            (key.directInstance == null || LanDirectRuntime.activeAddress(tuple.computer, key.directInstance) != null) &&
            tuple.computer.serverCert == key.certificate && tuple.computer.ipv6Disabled == key.ipv6Disabled)
    }

    private fun networkChanged(state: ComputerDetails.State) {
        invalidateStunQuery()
        networkDiagnostics.diagnoseNetwork()
        synchronized(hostWrites) {
            synchronized(pollingTuples) {
                networkGeneration.incrementAndGet()
                endpointProbes.invalidate { it.network != networkGeneration.get() }
                recentPollResults.clear()
                timeoutManager?.resetStatistics()
                for (tuple in pollingTuples) {
                    tuple.computer.state = state
                    emitComputerUpdate(tuple.computer)
                }
            }
        }
    }

    override fun onCreate() {
        preferences.registerOnSharedPreferenceChangeListener(stunPreferenceListener)
        networkDiagnostics = NetworkDiagnostics(this)
        timeoutManager = DynamicTimeoutManager(networkDiagnostics)

        networkDiagnostics.diagnoseNetwork()

        bindService(
            Intent(this, DiscoveryService::class.java),
            discoveryServiceConnection, Service.BIND_AUTO_CREATE
        )

        idManager = IdentityManager(this)

        dbManager = ComputerDatabaseManager(this)
        dbRefCount.set(1)

        if (!getLocalDatabaseReference()) return

        synchronized(hostWrites) {
            for (computer in dbManager.getAllComputers()) addTuple(computer)
            runningService = java.lang.ref.WeakReference(this)
        }

        releaseLocalDatabaseReference()

        if (LanDirectRuntime.isFeatureEnabled()) {
            serviceScope.launch { LanDirectRuntime.activeInstance.collect { clearReleasedDirectRoutes() } }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = networkChanged(ComputerDetails.State.UNKNOWN)
                override fun onLost(network: Network) = networkChanged(ComputerDetails.State.OFFLINE)
            }

            val connMgr = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            connMgr.registerDefaultNetworkCallback(networkCallback)
        } else {
            legacyNetworkReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val offline = intent.getBooleanExtra(ConnectivityManager.EXTRA_NO_CONNECTIVITY, false)
                    networkChanged(if (offline) ComputerDetails.State.OFFLINE else ComputerDetails.State.UNKNOWN)
                }
            }
            registerReceiver(legacyNetworkReceiver, IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION))
        }
    }

    override fun onDestroy() {
        synchronized(hostWrites) {
            if (runningService?.get() === this) runningService = null
        }
        preferences.unregisterOnSharedPreferenceChangeListener(stunPreferenceListener)
        invalidateStunQuery()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val connMgr = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            connMgr.unregisterNetworkCallback(networkCallback)
        }

        legacyNetworkReceiver?.let(::unregisterReceiver)
        serviceScope.cancel()

        if (discoveryBinder != null) {
            unbindService(discoveryServiceConnection)
        }

        releaseLocalDatabaseReference()
    }

    override fun onBind(intent: Intent): IBinder {
        return binder
    }

    inner class ApplistPoller(private val computer: ComputerDetails, private val sessionRoute: HostRoute?) {
        internal fun matches(host: ComputerDetails, route: HostRoute?) = computer === host &&
                sessionRoute?.endpoint == route?.endpoint && sessionRoute?.httpsPort == route?.httpsPort

        private var job: Job? = null
        private val pollSignal = kotlinx.coroutines.channels.Channel<Unit>(
            capacity = kotlinx.coroutines.channels.Channel.CONFLATED
        )
        @Volatile
        private var receivedAppList = false
        private var httpClient: Pair<AppListClientKey, NvHTTP>? = null

        fun pollNow() {
            pollSignal.trySend(Unit)
        }

        private suspend fun awaitNextPoll(): Boolean {
            val delayMs = if (receivedAppList) APPLIST_POLLING_PERIOD_MS else APPLIST_FAILED_POLLING_RETRY_MS
            // 等待信号或超时，任一触发都继续下一轮轮询
            val result = withTimeoutOrNull(delayMs.toLong()) { pollSignal.receiveCatching() }
            // Channel 被关闭时终止轮询
            return result?.isClosed != true
        }

        private fun getHttpClient(request: RouteInspection, route: HostRoute): NvHTTP {
            val host = request.host
            val address = route.endpoint.asTuple()
            val timeout = timeoutManager?.getDynamicTimeoutConfig(
                RouteHealthKey(request.generation, host.uuid, route.endpoint))
            val key = AppListClientKey(address, route.httpsPort, host.routePortVersions[route.endpoint],
                host.serverCert, toNvHttpTimeoutConfig(timeout))
            httpClient?.let { (cachedKey, client) -> if (cachedKey == key) return client }
            return NvHTTP(address, key.httpsPort, idManager.uniqueId, "", key.certificate,
                PlatformBinding.getCryptoProvider(this@ComputerManagerService), key.timeout).also { client ->
                httpClient = key to client
                LimeLog.info("App list HTTP client prepared for $address")
            }
        }

        private fun publishAppList(uuid: String, appList: String) {
            val cacheKey = HostCacheKey.fromUuid(uuid)
            if (cacheKey != null) {
                try {
                    CacheHelper.openCacheFileForOutput(cacheDir, "applist", cacheKey).use { cacheOut ->
                        CacheHelper.writeStringToOutputStream(cacheOut, appList)
                    }
                } catch (e: IOException) {
                    e.printStackTrace()
                }
            } else {
                LimeLog.warning("Skipping app list cache for host without an identifier")
            }
            computer.rawAppList = appList
            receivedAppList = true
            sendAppListWidgetRefresh(uuid)
            emitComputerUpdate(computer)
        }

        internal fun start(onInitialRead: ((InitialAppListRead) -> Unit)? = null) {
            if (job?.isActive == true) return
            job = serviceScope.launch {
                var emptyAppListResponses = 0
                do {
                    val uuid = computer.uuid ?: break
                    val request = captureRouteInspection(uuid) ?: break
                    if (request.tuple.computer !== computer) break
                    if (!canPollAppList(request.host, sessionRoute)) {
                        emitComputerUpdate(computer)
                        continue
                    }

                    val route = sessionRoute ?: RouteEndpoint.fromLegacy(request.host.activeAddress)?.let {
                        HostRoute(it, httpsPort = request.host.httpsPort)
                    } ?: continue
                    var client: NvHTTP? = null
                    try {
                        runInterruptible {
                            val direct = request.tuple.selectionForAppList(route.endpoint)
                            val started = SystemClock.elapsedRealtime()
                            val appList = synchronized(direct ?: request.tuple.networkLock) {
                                if (!isCurrent(request)) return@runInterruptible
                                if (direct != null && !direct.isCurrentFor(request.host)) return@runInterruptible
                                getHttpClient(request, route).also { client = it }.getAppListRaw()
                            }
                            val list: List<NvApp> = NvHTTP.getAppListByReader(StringReader(appList))
                            synchronized(hostWrites) {
                                if (!isCurrent(request)) return@runInterruptible
                                if (direct != null && !direct.isCurrentFor(request.host)) return@runInterruptible
                                if (list.isEmpty()) {
                                    LimeLog.warning("Empty app list received from $uuid")
                                    emptyAppListResponses++
                                }
                                if (appList.isNotEmpty() && (list.isNotEmpty() || emptyAppListResponses >= EMPTY_LIST_THRESHOLD)) {
                                    if (list.isNotEmpty()) emptyAppListResponses = 0
                                    // Publishing can make AppView replace this poller. Queue success first.
                                    if (!receivedAppList && direct != null) {
                                        LanDirectPreflight.rememberConnectedHost(applicationContext, uuid)
                                        LimeLog.info("Remote app list loaded in ${SystemClock.elapsedRealtime() - started} ms")
                                    }
                                    if (!receivedAppList && onInitialRead != null) {
                                        request.host.serverCert?.let { onInitialRead(InitialAppListRead.Loaded(it)) }
                                    }
                                    publishAppList(uuid, appList)
                                } else if (appList.isEmpty()) {
                                    LimeLog.warning("Null app list received from $uuid")
                                }
                            }
                        }
                    } catch (e: HostHttpResponseException) {
                        if (e.getErrorCode() == 401 && request.host.serverCert != null) {
                            val contactedPort = client?.httpsPort ?: continue
                            val responsePort = RoutePortChange(route.endpoint, route.httpsPort, contactedPort)
                            if (markComputerNotPaired(computer, "App list request", request, responsePort)) break
                        }
                        e.printStackTrace()
                    } catch (e: IOException) {
                        if (!receivedAppList && isCurrent(request) && e.isAppListTransportFailure()) {
                            onInitialRead?.invoke(InitialAppListRead.TransportFailed)
                        }
                        e.printStackTrace()
                    } catch (e: XmlPullParserException) {
                        e.printStackTrace()
                    } catch (e: InterruptedException) {
                        LimeLog.info("App list polling interrupted for ${computer.name}")
                        break
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    }
                } while (awaitNextPoll())
            }
        }

        fun stop() {
            job?.cancel()
            job = null
            httpClient = null
        }
    }

    companion object {
        // Serialize backup restores with the active service's database writes and publication.
        private val hostWrites = Any()
        private var runningService: java.lang.ref.WeakReference<ComputerManagerService>? = null

        internal fun restoreComputer(manager: ComputerDatabaseManager, host: ComputerDetails, hasRoutes: Boolean): Boolean =
            synchronized(hostWrites) {
                if (!manager.restoreComputer(host, hasRoutes)) return false
                runningService?.get()?.let { service ->
                    manager.getComputerByUUID(requireNotNull(host.uuid))?.let(service::publishSavedHost)
                }
                true
            }
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        private val STUN_DISPATCHER = Dispatchers.IO.limitedParallelism(1)
        private const val SERVERINFO_POLLING_PERIOD_MS = 1500
        private const val APPVIEW_BACKGROUND_POLLING_PERIOD_MS: Long = 10000
        private const val APPLIST_POLLING_PERIOD_MS = 30000
        private const val APPLIST_FAILED_POLLING_RETRY_MS = 2000
        private const val MDNS_QUERY_PERIOD_MS = 1000
        private const val OFFLINE_POLL_TRIES = 3
        private const val INITIAL_POLL_TRIES = 2
        private const val EMPTY_LIST_THRESHOLD = 3
        private const val POLL_DATA_TTL_MS = 30000
        private const val POLL_RESULT_REUSE_MS: Long = 2500
        private const val ROUTE_PROBE_TIMEOUT_MS = 10_000L
        private const val COLLECTION_TIMEOUT_MS: Long = 2000
        private const val PAIRED_PRIORITY_PROBE_COOLDOWN_MAX_MS: Long = 10_000L
    }
}

internal fun HostRoute.allowsBackgroundProbe(
    network: NetworkDiagnostics.NetworkType, currentLan: RouteEndpoint?, preferred: RouteEndpoint?
): Boolean {
    if (network != NetworkDiagnostics.NetworkType.WAN && network != NetworkDiagnostics.NetworkType.MOBILE) return true
    return endpoint == currentLan || endpoint == preferred || RouteSource.MANUAL in sources || !NetHelper.isLanAddress(endpoint.host)
}

private class PollFlight {
    val latch = CountDownLatch(1)
    @Volatile var result: ComputerDetails? = null
    @Volatile var observedAtMs: Long? = null
}

private data class RecentPoll(val details: ComputerDetails, val pollTimeMs: Long)
private data class AppListClientKey(
    val address: ComputerDetails.AddressTuple, val httpsPort: Int, val portVersion: Long?, val certificate: X509Certificate?,
    val timeout: NvHTTP.TimeoutConfig
)
private data class EndpointRequest(
    val network: Int, val pairEpoch: Long, val uuid: String?, val certificate: X509Certificate?,
    val endpoint: RouteEndpoint, val httpsPort: Int, val portVersion: Long, val boundNetwork: Network?
)
internal data class RouteInspection(
    val tuple: PollingTuple, val host: ComputerDetails, val generation: Int, val pairEpoch: Long
) {
    fun isCurrentIn(tuples: Collection<PollingTuple>, currentGeneration: Int): Boolean = tuple in tuples && generation == currentGeneration &&
            tuple.pairStateEpoch == pairEpoch && tuple.computer.serverCert == host.serverCert &&
            tuple.computer.ipv6Disabled == host.ipv6Disabled

    fun acceptsPairResponse(port: RoutePortChange): Boolean {
        if (tuple.computer.routePortVersions[port.endpoint] != host.routePortVersions[port.endpoint]) return false
        val current = tuple.computer.knownRoutes().find { it.endpoint == port.endpoint }?.httpsPort ?: return false
        if (isProbePortCurrent(current, port.expectedPort, port.observedPort)) return true
        // A one-time session can use a discovered port even when the cache still has no port.
        return current == 0 && host.knownRoutes().any { it.endpoint == port.endpoint && it.httpsPort == 0 }
    }
}

internal fun HostRoute.pollObservation(reply: ComputerDetails, pinned: Boolean): HostRoute =
    copy(label = null, httpsPort = if (!pinned || reply.pairStateTrusted) reply.httpsPort else 0)

internal data class PollKey(
    val network: Int, val tuple: PollingTuple?, val pairEpoch: Long, val uuid: String?, val certificate: X509Certificate?,
    val ipv6Disabled: Boolean, val routes: Map<RouteEndpoint, Int>,
    val expectedPorts: Map<RouteEndpoint, Int>, val portVersions: Map<RouteEndpoint, Long>,
    val directInstance: String? = null,
    val discoveryRevision: Long = tuple?.discoveryRevision ?: 0L
) {
    val supersededByDiscovery: Boolean
        get() = tuple != null && discoveryRevision != tuple.discoveryRevision

    fun reconcileReply(reply: ComputerDetails, live: ComputerDetails): ComputerDetails {
        val result = reply.withCurrentPollPorts(expectedPorts, live, portVersions)
        if (!supersededByDiscovery) return result

        // Keep host metadata, but never attribute a delayed response to the new endpoint.
        if (result.activeAddress != live.activeAddress || result.httpsPort != live.httpsPort) {
            result.serverInfoTrustedByCert = false
            result.pairStateTrusted = false
        }
        result.localAddress = live.localAddress
        result.remoteAddress = live.remoteAddress
        result.remoteAddressFromStun = live.remoteAddressFromStun
        result.externalPort = live.externalPort
        result.ipv6Address = live.ipv6Address
        result.activeAddress = live.activeAddress
        result.httpsPort = live.httpsPort
        result.availableAddresses = ArrayList(live.availableAddresses)
        result.savedRoutes = live.savedRoutes
        return result
    }
}

internal fun pollKeyFor(details: ComputerDetails, tuple: PollingTuple?, generation: Int): PollKey {
    val routes = details.knownRoutes().associate { it.endpoint to it.httpsPort }
    // Rediscovery probes the supplied routes but commits against the canonical ports at read time.
    val expected = tuple?.publishedPorts?.filterKeys { it in routes } ?: routes
    val versions = tuple?.computer?.routePortVersions?.filterKeys { it in routes }.orEmpty()
    return PollKey(generation, tuple, tuple?.pairStateEpoch ?: 0L, details.uuid, details.serverCert,
        details.ipv6Disabled, routes, expected, versions, tuple?.directSelection
            ?.takeIf { it.address == details.activeAddress }?.instance)
}

private data class PollRead(val key: PollKey, val reply: ComputerDetails?, val observedAtMs: Long? = null)

internal fun latestKnownHostPollMs(lastCommittedMs: Long, recentPollTimesMs: Iterable<Long>): Long =
    recentPollTimesMs.fold(lastCommittedMs) { latest, observed -> maxOf(latest, observed) }

internal fun pollTimestampForCommitMs(previousMs: Long, observedAtMs: Long?, completedAtMs: Long): Long =
    maxOf(previousMs, observedAtMs ?: completedAtMs)

internal fun ComputerDetails.withCurrentPollPorts(
    expected: Map<RouteEndpoint, Int>, live: ComputerDetails, expectedVersions: Map<RouteEndpoint, Long>
): ComputerDetails {
    val livePorts = live.knownRoutes().associate { it.endpoint to it.httpsPort }
    fun changed(endpoint: RouteEndpoint) = live.routePortVersions[endpoint] != expectedVersions[endpoint]
    fun port(endpoint: RouteEndpoint, observed: Int): Int {
        if (changed(endpoint)) return livePorts[endpoint] ?: 0
        val initial = expected[endpoint] ?: 0
        return livePorts[endpoint]?.takeIf { it != initial } ?: observed
    }
    // A flight or recent cache entry can have multiple consumers. Reconcile a private copy at each commit.
    return ComputerDetails(this).also { result ->
        result.savedRoutes = savedRoutes.map { it.copy(httpsPort = port(it.endpoint, it.httpsPort)) }
        val active = RouteEndpoint.fromLegacy(activeAddress)
        if (active != null) result.httpsPort = port(active, httpsPort)
        if (result.httpsPort != httpsPort || active != null && changed(active)) {
            // This reply did not authenticate the endpoint at its newly cached port.
            result.serverInfoTrustedByCert = false
            result.pairStateTrusted = false
        }
    }
}

internal data class DirectSelection(val instance: String, val address: ComputerDetails.AddressTuple) {
    fun isCurrentFor(computer: ComputerDetails): Boolean =
        LanDirectRuntime.activeAddress(computer, instance) == address
}

private fun PollingTuple.expiredDirectSelection(): DirectSelection? =
    directSelection?.takeUnless { it.isCurrentFor(computer) }

internal fun ComputerDetails.reconcileSavedRouteAddresses(
    saved: ComputerDetails,
    routes: Map<RouteEndpoint, HostRoute>,
    direct: ComputerDetails.AddressTuple?
) {
    availableAddresses.removeAll {
        it != direct && (RouteEndpoint.fromLegacy(it) !in routes ||
            saved.ipv6Disabled && ComputerDetails.isIpv6Address(it))
    }
    if (direct != null && activeAddress == direct) return

    val active = routes[RouteEndpoint.fromLegacy(activeAddress)]
    if (active == null || saved.ipv6Disabled && ComputerDetails.isIpv6Address(activeAddress) ||
        active.httpsPort != httpsPort) {
        activeAddress = saved.activeAddress?.takeUnless { saved.ipv6Disabled && ComputerDetails.isIpv6Address(it) }
        httpsPort = if (activeAddress == null) 0 else saved.httpsPort
        state = ComputerDetails.State.UNKNOWN
        pairStateTrusted = false
        serverInfoTrustedByCert = false
    }
}

private fun ComputerDetails.forgetDirectAddress(address: ComputerDetails.AddressTuple) {
    if (activeAddress == address) {
        activeAddress = null
        httpsPort = 0
        state = ComputerDetails.State.UNKNOWN
    }
    availableAddresses.remove(address)
}

class PollingTuple(
    val computer: ComputerDetails,
    var job: kotlinx.coroutines.Job?
) {
    internal var discoveryRevision = 0L
        private set

    internal fun publishRediscovery(details: ComputerDetails) {
        if (computer.localAddress != details.localAddress || computer.remoteAddress != details.remoteAddress ||
            computer.remoteAddressFromStun != details.remoteAddressFromStun || computer.ipv6Address != details.ipv6Address ||
            computer.activeAddress != details.activeAddress || computer.availableAddresses != details.availableAddresses) {
            discoveryRevision++
        }
        computer.update(details)
        refreshRoutePortVersions()
    }

    @Volatile internal var directSelection: DirectSelection? = null
    internal fun selectionForAppList(endpoint: RouteEndpoint) =
        directSelection?.takeIf { it.address == endpoint.asTuple() }

    // Called under hostWrites and pollingTuples after the runtime and host identity checks.
    internal fun publishVerifiedDirect(selection: DirectSelection, nowMs: Long) {
        pairStateEpoch++
        computer.state = ComputerDetails.State.ONLINE
        computer.activeAddress = selection.address
        computer.httpsPort = selection.address.port + LanDirectConfig.HTTPS_OFFSET
        directSelection = selection
        lastSuccessfulPollMs = nowMs
        refreshRoutePortVersions()
    }

    internal var publishedPorts: Map<RouteEndpoint, Int> = emptyMap()
        private set

    init {
        refreshRoutePortVersions()
    }

    // Called under pollingTuples when a canonical change is published. Copies retain the versions
    // from their own read, including when an endpoint changes away from and back to its old port.
    internal fun refreshRoutePortVersions() {
        val ports = computer.knownRoutes().associate { it.endpoint to it.httpsPort }
        if (computer.savedRoutes.any { it.endpoint !in ports }) {
            computer.savedRoutes = computer.savedRoutes.filter { it.endpoint in ports }
        }
        if (ports == publishedPorts) return
        val versions = computer.routePortVersions.toMutableMap()
        val revision = nextPortVersion.incrementAndGet()
        for (endpoint in publishedPorts.keys + ports.keys) {
            if (publishedPorts[endpoint] != ports[endpoint]) versions[endpoint] = revision
        }
        computer.routePortVersions = versions
        publishedPorts = ports
    }

    private companion object {
        val nextPortVersion = AtomicLong()
    }

    val networkLock = Any()
    @Volatile
    var lastSuccessfulPollMs: Long = 0
    @Volatile
    var nextProbeDelayMs: Long = 0
    @Volatile
    var pairStateEpoch: Long = 0
}
