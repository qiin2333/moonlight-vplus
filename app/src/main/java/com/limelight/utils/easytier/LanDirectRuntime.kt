package com.limelight.utils.easytier

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import androidx.annotation.WorkerThread
import com.easytier.jni.StrictEasyTierJNI
import com.limelight.BuildConfig
import com.limelight.LimeLog
import com.limelight.binding.PlatformBinding
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.PairingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.zip.ZipFile
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Starts a process-owned, no-TUN instance for one authenticated Sunshine host. */
internal object LanDirectRuntime {
    sealed interface Result {
        data object Failed : Result
        data object Busy : Result
        data class Connected(val details: ComputerDetails, internal val instance: String) : Result
    }

    enum class ProbeSlot { AVAILABLE, BUSY, CLEANUP_FAILED }

    class OpenAttempt internal constructor(
        val host: ComputerDetails, val uuid: String, val certificate: X509Certificate, internal val preflight: Boolean
    ) {
        @Volatile var retired = false
        private object Background
        @Volatile internal var foregroundWaiter: Any? = null
        @Volatile private var failureOwner: Any? = null
        internal val failedForOtherWaiter: Boolean
            get() = failureOwner?.let { it !== foregroundWaiter } == true

        // Only the worker records failures. Preserve the first decision across native cleanup
        // and dispatch back to the main thread, where another opener may already be waiting.
        internal fun recordFailure(waiter: Any? = foregroundWaiter) {
            if (failureOwner == null) failureOwner = waiter ?: Background
        }

        private fun budget(waiter: Any?) = if (preflight && waiter == null) PREFLIGHT_TIMEOUT_MS else CONNECT_TIMEOUT_MS
        val timeoutMs: Long get() = budget(foregroundWaiter)

        // Only a handshake started before the discovery deadline may finish in this window.
        internal fun canFinishVerification(elapsedMs: Long): Boolean =
            !retired && elapsedMs < minOf(timeoutMs + 2L * SOCKET_TIMEOUT_MS, CONNECT_TIMEOUT_MS)

        internal fun shouldRestartDiscovery(elapsedMs: Long, sawPeer: Boolean, sawHostRoute: Boolean): Boolean =
            !retired && !sawPeer && !sawHostRoute && elapsedMs in PREFLIGHT_TIMEOUT_MS until timeoutMs

        // Sample the owner and its budget together. Cleanup may outlive the opener that timed out.
        internal fun hasRouteBudget(elapsedMs: Long): Boolean {
            val waiter = foregroundWaiter
            if (elapsedMs < budget(waiter)) return true
            recordFailure(waiter)
            return false
        }
    }

    class Use internal constructor(internal val instance: String) : AutoCloseable {
        fun retain(): Use? = retainUse(this)
        override fun close() = releaseUse(this)
        internal fun closeNow() = releaseUse(this, keepWarm = false)
    }

    private data class Active(val enrollment: LanEnrollmentRecord, val hostCert: X509Certificate,
                              val instance: String, val credentialFile: AtomicFile, val network: Network,
                              val socketFactory: SSLSocketFactory) {
        @Volatile var retired = false
        var pendingOpens = 0
        var probe: Result.Connected? = null
        val owners = LanDirectOwners<Use>()
        val occupied: Boolean get() = !retired && !owners.isParked
        val port: Int get() = enrollment.httpPort
    }

    // Keep one native instance alive across several native NAT-probing retries.
    private const val CONNECT_TIMEOUT_MS = 65_000L
    private const val PREFLIGHT_TIMEOUT_MS = 20_000L
    private const val ROUTE_POLL_INTERVAL_MS = 300L
    private const val SOCKET_TIMEOUT_MS = 1_000
    private const val LAUNCH_CLAIM_TIMEOUT_MS = 30_000L
    private const val EXTRA_LAUNCH_CLAIM = "com.limelight.extra.DIRECT_LAUNCH_CLAIM"
    private val lock = Any()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Retirement must remain independent of the native connection timeout.
    // No network work or host-service calls may run under this lock.
    private val publicationLock = Any()
    private val opening = mutableSetOf<OpenAttempt>()
    @Volatile private var active: Active? = null
    @Volatile private var warmed: Active? = null
    private var invitation: InviteRoute? = null
    private val publishedInstance = MutableStateFlow<String?>(null)
    val activeInstance = publishedInstance.asStateFlow()

    fun parkedHost(): String? = active?.takeIf { !it.retired && it.owners.isParked }?.enrollment?.hostUuid

    // Called under the native lock, with publicationLock also held for promotion.
    private fun setActive(path: Active?) {
        active = path
        publishedInstance.value = path?.takeIf { it.occupied }?.instance
    }

    /** Called while the host service has validated the current pairing. */
    fun beginOpen(host: ComputerDetails, preflight: Boolean = false): OpenAttempt? {
        val uuid = host.uuid ?: return null
        val certificate = host.serverCert ?: return null
        return synchronized(publicationLock) {
            if (preflight && (active?.occupied == true || opening.any { !it.preflight })) return@synchronized null
            if (!preflight) opening.filter { it.preflight }.forEach { it.retired = true }
            OpenAttempt(host, uuid, certificate, preflight).also { opening.add(it) }
        }
    }

    fun endOpen(attempt: OpenAttempt) {
        synchronized(publicationLock) { opening.remove(attempt) }
    }

    internal fun <T> publishIfCurrent(attempt: OpenAttempt, publish: () -> T): T? = synchronized(publicationLock) {
        if (attempt.shouldStop() || attempt !in opening) null else publish()
    }

    private fun OpenAttempt.shouldStop(): Boolean = retired || Thread.currentThread().isInterrupted

    /** Build capability gate; the exact binary is verified before it is executed. */
    fun isFeatureEnabled(): Boolean = supportsStrictBuild(
        BuildConfig.LAN_STRICT_EASYTIER_SHA256, Build.VERSION.SDK_INT,
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && android.os.Process.is64Bit(), Build.SUPPORTED_ABIS.firstOrNull())

    internal fun supportsStrictBuild(digest: String, sdk: Int, is64Bit: Boolean, firstAbi: String?): Boolean =
        digest.matches(Regex("[0-9a-f]{64}")) && sdk >= 23 && is64Bit && firstAbi == "arm64-v8a"

    /** No address is returned for any other host, even if its ports match. */
    fun activeAddress(host: ComputerDetails, instance: String? = null): ComputerDetails.AddressTuple? {
        val path = active ?: return null
        if (!path.occupied || path.enrollment.hostUuid != host.uuid || path.hostCert != host.serverCert ||
            (instance != null && path.instance != instance)) return null
        return ComputerDetails.AddressTuple(LanDirectConfig.LOOPBACK, path.port)
    }

    fun hasLaunchClaim(intent: Intent): Boolean = intent.hasExtra(EXTRA_LAUNCH_CLAIM)

    /** Reserve a single claim before startActivity, even if the target starts after the sender stops. */
    fun reserveLaunch(intent: Intent, host: ComputerDetails) {
        val claim = UUID.randomUUID().toString()
        val path = synchronized(publicationLock) {
            active?.takeIf {
                host.activeAddress != null && activeAddress(host, it.instance) == host.activeAddress
            }?.also { it.owners.reserve(claim, Use(it.instance)) }
        }
        // A recognized direct launch with a lost reservation still requires a direct route.
        intent.putExtra(EXTRA_LAUNCH_CLAIM, if (path == null) "" else claim)
        if (path == null) return

        cleanupScope.launch {
            delay(LAUNCH_CLAIM_TIMEOUT_MS)
            val stop = synchronized(publicationLock) {
                path.owners.expire(claim) && retireIfIdle(path)
            }
            if (stop) cleanupRetired(path)
        }
    }

    fun claimLaunch(intent: Intent, uuid: String?, address: String?, port: Int): Use? =
        synchronized(publicationLock) {
            val path = active ?: return@synchronized null
            if (path.retired || path.enrollment.hostUuid != uuid ||
                address != LanDirectConfig.LOOPBACK || path.port != port) return@synchronized null
            val claim = intent.getStringExtra(EXTRA_LAUNCH_CLAIM) ?: return@synchronized null
            path.owners.claim(claim)
        }

    fun retainSelection(host: ComputerDetails): Use? = synchronized(publicationLock) {
        val path = active ?: return@synchronized null
        if (host.activeAddress == null || activeAddress(host, path.instance) != host.activeAddress) return@synchronized null
        path.owners.acquire(Use(path.instance))
    }

    fun isCurrent(use: Use, host: ComputerDetails, address: ComputerDetails.AddressTuple?): Boolean =
        address != null && activeAddress(host, use.instance) == address && owns(use)

    private fun owns(use: Use): Boolean = synchronized(publicationLock) {
        active?.let { !it.retired && it.instance == use.instance && it.owners.contains(use) } == true
    }

    private fun retainUse(use: Use): Use? = synchronized(publicationLock) {
        val path = active?.takeIf { !it.retired && it.instance == use.instance } ?: return@synchronized null
        path.owners.retain(use) { Use(path.instance) }
    }

    private fun releaseUse(use: Use, keepWarm: Boolean = true) {
        synchronized(publicationLock) {
            val path = active?.takeIf { it.instance == use.instance } ?: return
            if (!path.owners.release(use) || path.retired) return
            if (keepWarm) park(path)
            else if (retireIfIdle(path)) cleanupScope.launch { cleanupRetired(path) }
        }
    }

    // Called under publicationLock. Only connect() may publish this route again.
    private fun park(path: Active) {
        val ticket = path.owners.park(path.pendingOpens) ?: return
        publishedInstance.value = null
        cleanupScope.launch {
            delay(LanDirectOwners.BACKGROUND_GRACE_MS)
            val stop = synchronized(lock) {
                synchronized(publicationLock) {
                    path.owners.canExpire(ticket) && retireIfIdle(path)
                }
            }
            if (stop) cleanupRetired(path)
        }
    }

    /** A reconnect verifies the actual route and the pinned host on the current network. */
    @WorkerThread
    fun verifyUse(context: Context, use: Use): Boolean {
        val path = active?.takeIf { it.instance == use.instance && owns(use) } ?: return false
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = LanEnrollmentNetwork.activeNetwork(connectivity) ?: return false
        return try {
            hasNonOverlappingNetwork(connectivity, network, path.enrollment.clientVirtualIpv4) &&
                hasDirectRoute(path) && acceptsPinnedHost(path.socketFactory, path.port) &&
                owns(use) && LanEnrollmentNetwork.activeNetwork(connectivity) == network && hasDirectRoute(path)
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    private fun publishConnected(attempt: OpenAttempt, path: Active): Result {
        val result = Result.Connected(throughDirectConnection(attempt.host, path.port), path.instance)
        return publishIfCurrent(attempt) {
            if (path.retired) return@publishIfCurrent Result.Failed
            if (attempt.preflight) {
                if (active === path) setActive(null)
                path.probe = result
                warmed = path
            } else {
                if (warmed === path) warmed = null
                path.probe = null
                path.pendingOpens++
            }
            path.owners.resume()
            if (!attempt.preflight) setActive(path)
            result
        } ?: Result.Failed
    }

    @WorkerThread
    fun connect(context: Context, attempt: OpenAttempt, onColdStart: () -> Unit = {}): Result = synchronized(lock) {
        if (invitation != null) return@synchronized Result.Busy
        if (attempt.shouldStop()) return@synchronized Result.Failed
        if (!isFeatureEnabled()) return@synchronized Result.Failed
        // A probe or another host must never preempt a user's live route.
        val currentActive = active
        if (currentActive != null && currentActive.occupied &&
            (attempt.preflight || currentActive.enrollment.hostUuid != attempt.uuid ||
                currentActive.hostCert != attempt.certificate)) return@synchronized Result.Busy
        val hostUuid = attempt.uuid
        val hostCert = attempt.certificate
        val application = context.applicationContext
        try {
            val crypto = PlatformBinding.getCryptoProvider(application)
            val record = LanEnrollmentStore.read(application, hostUuid, hostCert, crypto.getClientCertificate())
                ?: return@synchronized Result.Failed
            val pin = LanEnrollmentProof.decodeHex(record.hostCertificateSha256)
            val tls by lazy { EnrollmentTlsTrust.create(pin, arrayOf(EnrollmentTlsTrust.clientKeyManager(crypto))) }
            try {
                val connectivity = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val attemptNetwork = LanEnrollmentNetwork.activeNetwork(connectivity) ?: return@synchronized Result.Failed
                val current = active ?: warmed
                if (current != null && !current.retired && current.enrollment == record && current.hostCert == hostCert &&
                    current.network == attemptNetwork &&
                    hasNonOverlappingNetwork(connectivity, attemptNetwork, record.clientVirtualIpv4) &&
                    hasDirectRoute(current) &&
                    acceptsPinnedHost(current.socketFactory, current.port) &&
                    LanEnrollmentNetwork.activeNetwork(connectivity) == attemptNetwork && hasDirectRoute(current)) {
                    return@synchronized publishConnected(attempt, current)
                }
                if (attempt.shouldStop() || active?.occupied == true) return@synchronized Result.Failed
                onColdStart()
                if (!stopWarmedLocked() || !stopLocked() || !isVerifiedNativeRuntime(application) ||
                    !hasNonOverlappingNetwork(connectivity, attemptNetwork, record.clientVirtualIpv4) ||
                    LanEnrollmentNetwork.activeNetwork(connectivity) != attemptNetwork) {
                    return@synchronized Result.Failed
                }
                val instance = "vplus-lan-${UUID.randomUUID()}"
                val file = AtomicFile(File(application.noBackupFilesDir, "$instance-public-host.json"))
                val path = Active(record, hostCert, instance, file, attemptNetwork, tls.context.socketFactory)
                var startAttempted = false
                try {
                    writeTrustedHost(file, record.hostPublicKeyHex)
                    fun startInstance() = LanEnrollmentStore.withPrivateKey(application, record) { privateKey ->
                        val config = LanDirectConfig.render(instance, record, privateKey, file.baseFile.absolutePath)
                        if (attempt.shouldStop() || LanEnrollmentNetwork.activeNetwork(connectivity) != attemptNetwork) {
                            return@withPrivateKey false
                        }
                        startAttempted = true
                        StrictEasyTierJNI.runNetworkInstance(config) == 0
                    }
                    if (!startInstance()) return@synchronized Result.Failed
                    val verified = awaitPinnedHost(path, connectivity, attempt) {
                        if (!deleteNativeInstance(instance)) return@awaitPinnedHost false
                        startAttempted = false
                        startInstance()
                    }
                    if (!verified) return@synchronized Result.Failed
                    publishConnected(attempt, path)
                } finally {
                    if (active !== path && warmed !== path) {
                        attempt.recordFailure()
                        if (!startAttempted || deleteNativeInstance(instance)) {
                            file.delete()
                        } else {
                            // Keep ownership until a later attempt can confirm the stop.
                            path.retired = true
                            if (attempt.preflight) {
                                warmed = path
                            } else {
                                setActive(path)
                                cleanupScope.launch { cleanupRetired(path) }
                            }
                            LimeLog.warning("Could not stop the unfinished EasyTier direct instance")
                        }
                    }
                }
            } finally {
                pin.fill(0)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            Result.Failed
        } catch (_: Exception) {
            Result.Failed
        } catch (_: LinkageError) {
            Result.Failed
        }
    }

    @WorkerThread
    fun recoverManualProbeSlot(): ProbeSlot = synchronized(lock) {
        if (invitation != null) return@synchronized ProbeSlot.BUSY
        val current = active ?: return@synchronized ProbeSlot.AVAILABLE
        if (current.occupied) return@synchronized ProbeSlot.BUSY
        if (!current.retired) return@synchronized ProbeSlot.AVAILABLE
        if (stopLocked()) ProbeSlot.AVAILABLE else ProbeSlot.CLEANUP_FAILED
    }

    @WorkerThread
    fun releasePreflight(connection: Result.Connected, keepWarm: Boolean) {
        synchronized(lock) {
            // A recreated host list may already have claimed the same native instance.
            val path = warmed?.takeIf { it.probe === connection } ?: return
            if (keepWarm) {
                synchronized(publicationLock) {
                    if (!path.retired && active == null) {
                        path.probe = null
                        park(path)
                        setActive(path)
                        warmed = null
                        return
                    }
                }
            }
            stopWarmedLocked()
        }
    }

    fun hasWarmRoute(record: LanEnrollmentRecord, network: Network): Boolean =
        warmed?.let { !it.retired && it.enrollment == record && it.network == network } == true

    @WorkerThread
    fun isPreflightReady(connection: Result.Connected, network: Network): Boolean {
        return try {
            val path = synchronized(lock) {
                warmed?.takeIf { it.probe === connection && !it.retired &&
                    it.network == network && hasDirectRoute(it) }
            } ?: return false
            if (!acceptsPinnedHost(path.socketFactory, path.port)) return false
            synchronized(lock) { warmed === path && !path.retired && hasDirectRoute(path) }
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    private fun stopWarmedLocked(): Boolean {
        val current = warmed ?: return true
        if (!deleteNativeInstance(current.instance)) {
            current.retired = true
            return false
        }
        warmed = null
        current.credentialFile.delete()
        return true
    }

    fun finishOpen(connection: Result.Connected) {
        val path = synchronized(publicationLock) {
            val current = active?.takeIf { it.instance == connection.instance } ?: return
            current.pendingOpens--
            current.takeIf(::retireIfIdle)
        }
        if (path != null) cleanupScope.launch { cleanupRetired(path) }
    }

    // Called with publicationLock held. Prevent new claims before scheduling native cleanup.
    private fun retireIfIdle(path: Active): Boolean {
        if (active !== path || path.retired || path.pendingOpens != 0 || !path.owners.isEmpty) return false
        path.retired = true
        return true
    }

    private suspend fun cleanupRetired(path: Active) {
        repeat(3) { attempt ->
            if (synchronized(lock) { active !== path || stopLocked() }) return
            if (attempt < 2) delay((attempt + 1) * 1_000L)
        }
        LimeLog.warning("Could not stop the retired EasyTier direct instance")
    }

    /** A null certificate retires all bindings of a deleted host. A refresh targets one binding. */
    fun retire(hostUuid: String, hostCert: X509Certificate?, scope: CoroutineScope = cleanupScope) {
        val path = synchronized(publicationLock) {
            opening.forEach { attempt ->
                if (attempt.uuid == hostUuid && (hostCert == null || attempt.certificate == hostCert)) attempt.retired = true
            }
            listOfNotNull(active, warmed).filter { it.enrollment.hostUuid == hostUuid && (hostCert == null || it.hostCert == hostCert) }
                .onEach { it.retired = true }
        }
        if (path.isEmpty()) return
        path.forEach { retired ->
            cleanupScope.launch { cleanupRetired(retired) }
        }
        scope.launch {
            synchronized(lock) {
                if (path.any { warmed === it } && !stopWarmedLocked()) LimeLog.warning("Could not stop the retired EasyTier probe")
            }
        }
    }

    private fun stopLocked(): Boolean {
        val current = active ?: return true
        if (current.occupied) return false
        current.retired = true
        if (!deleteNativeInstance(current.instance)) return false
        current.credentialFile.delete()
        setActive(null)
        return true
    }

    private fun writeTrustedHost(file: AtomicFile, hostPublicKeyHex: String) {
        val publicKey = Base64.toBase64String(LanEnrollmentProof.decodeHex(hostPublicKeyHex))
        val credentials = LanDirectConfig.trustedHostsFile(publicKey, System.currentTimeMillis() / 1000)
        val output = file.startWrite()
        try {
            output.write(credentials.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    class InviteRoute internal constructor(
        val uuid: String, val config: LanEnrollmentProtocol.Configuration,
        internal val instance: String, internal val file: AtomicFile,
        internal val connectivity: ConnectivityManager, internal val network: Network,
        internal val expiresAt: Long,
    ) {
        val address = ComputerDetails.AddressTuple(LanDirectConfig.LOOPBACK, config.httpPort)
        val httpsPort = config.httpPort + LanDirectConfig.HTTPS_OFFSET

        internal fun isConnected(): Boolean = synchronized(lock) {
            check(invitation === this && System.currentTimeMillis() / 1000 < expiresAt &&
                LanEnrollmentNetwork.activeNetwork(connectivity) == network &&
                hasNonOverlappingNetwork(connectivity, network, config.clientVirtualIpv4))
            val raw = StrictEasyTierJNI.collectNetworkInfos(256) ?: return@synchronized false
            val info = JSONObject(raw).optJSONObject("map")?.optJSONObject(instance)
            observeRoute(info, config.hostVirtualIpv4).directHostRoute
        }

        fun requireCurrent() = check(isConnected())

        fun verifyGrant(grant: LanEnrollmentProtocol.Configuration) {
            requireCurrent()
            require(grant.networkName == config.networkName && grant.hostPublicKeyHex == config.hostPublicKeyHex &&
                grant.hostVirtualIpv4 == config.hostVirtualIpv4 && grant.httpPort == config.httpPort &&
                grant.clientPublicKeyHex != config.clientPublicKeyHex && grant.clientPrivateKeyHex.isNotEmpty())
        }
    }

    // The caller owns the route until registration finishes or the UI is dismissed.
    // It is never published as an app-list or stream route.
    @WorkerThread
    fun startInvitation(context: Context, invite: LanEnrollmentProtocol.Invitation): InviteRoute = synchronized(lock) {
        val app = context.applicationContext
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = requireNotNull(LanEnrollmentNetwork.activeNetwork(connectivity))
        check(isFeatureEnabled() && invitation == null && active?.occupied != true &&
            isVerifiedNativeRuntime(app) && hasNonOverlappingNetwork(connectivity, network, invite.config.clientVirtualIpv4) &&
            stopWarmedLocked() && stopLocked())
        val instance = "vplus-lan-${UUID.randomUUID()}"
        val file = AtomicFile(File(app.noBackupFilesDir, "$instance-public-host.json"))
        val route = InviteRoute(invite.uuid, invite.config.copy(clientPrivateKeyHex = ""), instance, file,
            connectivity, network, invite.expiresAt)
        var attempted = false
        try {
            writeTrustedHost(file, invite.config.hostPublicKeyHex)
            val toml = LanDirectConfig.renderInvitation(instance, invite.config, file.baseFile.absolutePath)
            check(System.currentTimeMillis() / 1000 < invite.expiresAt)
            attempted = true
            check(StrictEasyTierJNI.runNetworkInstance(toml) == 0)
            invitation = route
            route
        } finally {
            if (invitation !== route) {
                if (attempted) {
                    invitation = route
                    finishInvitation(route)
                } else file.delete()
            }
        }
    }

    @WorkerThread
    fun awaitInvitation(route: InviteRoute) {
        val until = SystemClock.elapsedRealtime() + CONNECT_TIMEOUT_MS
        while (!route.isConnected()) {
            check(SystemClock.elapsedRealtime() < until)
            Thread.sleep(ROUTE_POLL_INTERVAL_MS)
        }
    }

    private fun stopInvitation(route: InviteRoute): Boolean = synchronized(lock) {
        if (invitation !== route) return@synchronized true
        if (!deleteNativeInstance(route.instance)) return@synchronized false
        invitation = null
        route.file.delete()
        true
    }

    @WorkerThread
    fun finishInvitation(route: InviteRoute) {
        if (stopInvitation(route)) return
        cleanupScope.launch {
            var interval = 1000L
            while (!stopInvitation(route)) {
                delay(interval)
                interval = (interval * 2).coerceAtMost(30_000L)
            }
        }
    }

    private fun deleteNativeInstance(instance: String): Boolean =
        try { StrictEasyTierJNI.deleteNetworkInstance(instance) == 0 }
        catch (_: Exception) { false } catch (_: LinkageError) { false }

    private fun throughDirectConnection(host: ComputerDetails, port: Int): ComputerDetails =
        ComputerDetails(host).apply {
            val selected = ComputerDetails.AddressTuple(LanDirectConfig.LOOPBACK, port)
            state = ComputerDetails.State.ONLINE
            pairState = PairingManager.PairState.PAIRED
            activeAddress = selected
            availableAddresses = arrayListOf(selected)
            httpsPort = port + LanDirectConfig.HTTPS_OFFSET
        }

    private fun awaitPinnedHost(path: Active, connectivity: ConnectivityManager, attempt: OpenAttempt,
                                restartDiscovery: () -> Boolean): Boolean {
        val attemptNetwork = path.network
        val started = SystemClock.elapsedRealtime()
        // Joining a probe and retrying discovery both use the original deadline.
        fun deadline() = started + attempt.timeoutMs
        var restarted = false
        var sawUdpNat = false
        var sawPeer = false
        var sawHostRoute = false
        var sawDirectRoute = false
        while (attempt.hasRouteBudget(SystemClock.elapsedRealtime() - started)) {
            if (attempt.shouldStop()) return false
            if (LanEnrollmentNetwork.activeNetwork(connectivity) != attemptNetwork) {
                LimeLog.warning("EasyTier direct attempt stopped because the active network changed")
                return false
            }
            val state = routeObservation(path)
            val elapsedMs = SystemClock.elapsedRealtime() - started
            if (!sawUdpNat && state.udpNatKnown) {
                sawUdpNat = true
                LimeLog.info("EasyTier first reported a UDP NAT type after ${elapsedMs} ms")
            }
            if (!restarted && attempt.shouldRestartDiscovery(elapsedMs,
                    sawPeer || state.peerConnected, sawHostRoute || state.hostRoute)) {
                restarted = true
                LimeLog.info("EasyTier discovery made no progress, retrying within the original deadline")
                if (!restartDiscovery()) return false
                continue
            }
            if (state.peerConnected && !sawPeer) {
                sawPeer = true
                LimeLog.info("EasyTier observed a peer connection after ${elapsedMs} ms")
            }
            if (state.hostRoute && !sawHostRoute) {
                sawHostRoute = true
                LimeLog.info("EasyTier learned the Sunshine route after ${elapsedMs} ms")
            }
            if (state.directHostRoute) {
                if (!sawDirectRoute) {
                    sawDirectRoute = true
                    LimeLog.info("EasyTier observed a direct Sunshine route after ${elapsedMs} ms")
                }
                if (SystemClock.elapsedRealtime() < deadline() && acceptsPinnedHost(path.socketFactory, path.port) &&
                    LanEnrollmentNetwork.activeNetwork(connectivity) == attemptNetwork &&
                    hasDirectRoute(path) && LanEnrollmentNetwork.activeNetwork(connectivity) == attemptNetwork &&
                    !attempt.shouldStop() && attempt.canFinishVerification(SystemClock.elapsedRealtime() - started)) {
                    LimeLog.info("EasyTier verified a direct route and paired Sunshine TLS after ${SystemClock.elapsedRealtime() - started} ms")
                    return true
                }
            }
            val remaining = deadline() - SystemClock.elapsedRealtime()
            if (remaining > 0) Thread.sleep(minOf(ROUTE_POLL_INTERVAL_MS, remaining))
        }
        if (sawDirectRoute) {
            LimeLog.warning("EasyTier found a direct route but the paired Sunshine TLS probe timed out")
        } else if (sawHostRoute) {
            LimeLog.warning("EasyTier learned a Sunshine route but it stayed indirect until timeout")
        } else {
            LimeLog.warning("EasyTier timed out before finding a direct Sunshine route")
        }
        return false
    }

    private fun hasDirectRoute(path: Active): Boolean = routeObservation(path).directHostRoute

    private fun routeObservation(path: Active): RouteObservation {
        val raw = StrictEasyTierJNI.collectNetworkInfos(256) ?: return RouteObservation(false, false, false)
        val network = JSONObject(raw).optJSONObject("map")?.optJSONObject(path.instance)
        return observeRoute(network, path.enrollment.hostVirtualIpv4)
    }

    internal data class RouteObservation(val peerConnected: Boolean, val hostRoute: Boolean, val directHostRoute: Boolean,
                                         val udpNatKnown: Boolean = false)

    /** Reads only public routing state; callers must never log the JSON snapshot. */
    internal fun observeRoute(info: JSONObject?, hostIpv4: String): RouteObservation {
        if (info == null) return RouteObservation(false, false, false)
        val address = LanEnrollmentNetwork.ipv4Number(hostIpv4)
        val peers = info.optJSONArray("peers")
        val peerConnected = peers != null && (0 until peers.length()).any { index ->
            val connections = peers.optJSONObject(index)?.optJSONArray("conns") ?: return@any false
            (0 until connections.length()).any { n ->
                connections.optJSONObject(n)?.let { !it.optBoolean("is_closed", false) } == true
            }
        }
        var hostRoute = false
        var directHostRoute = false
        val routes = info.optJSONArray("routes")
        if (routes != null) for (index in 0 until routes.length()) {
            val route = routes.optJSONObject(index) ?: continue
            val ip = route.optJSONObject("ipv4_addr")?.optJSONObject("address") ?: continue
            val id = route.optLong("peer_id", -1)
            if (id > 0 && (ip.optLong("addr") and 0xffffffffL) == address) {
                hostRoute = true
                if (id == route.optLong("next_hop_peer_id", -2)) directHostRoute = true
            }
        }
        val udpNatKnown = (info.optJSONObject("my_node_info")?.optJSONObject("stun_info")
            ?.optInt("udp_nat_type", 0) ?: 0) > 0
        return RouteObservation(peerConnected, hostRoute, directHostRoute, udpNatKnown)
    }

    private fun acceptsPinnedHost(socketFactory: SSLSocketFactory, port: Int): Boolean {
        return try {
            val address = LanDirectConfig.LOOPBACK
            val httpsPort = port + LanDirectConfig.HTTPS_OFFSET
            Socket(Proxy.NO_PROXY).use { socket ->
                socket.connect(InetSocketAddress(address, httpsPort), SOCKET_TIMEOUT_MS)
                socket.soTimeout = SOCKET_TIMEOUT_MS
                (socketFactory.createSocket(socket, address, httpsPort, true) as SSLSocket).use { tls ->
                    tls.startHandshake()
                }
            }
            true
        } catch (_: java.io.IOException) {
            false
        }
    }

    private fun hasNonOverlappingNetwork(connectivity: ConnectivityManager, network: Network, clientIpv4: String): Boolean {
        val link = connectivity.getLinkProperties(network) ?: return false
        val overlay = LanEnrollmentNetwork.ipv4Number(clientIpv4)
        return link.linkAddresses.none { assigned ->
            val address = assigned.address as? Inet4Address ?: return@none false
            LanEnrollmentNetwork.overlaps(overlay, 24, LanEnrollmentNetwork.ipv4Number(address), assigned.prefixLength)
        }
    }

    private fun isVerifiedNativeRuntime(context: Context): Boolean {
        val expected = BuildConfig.LAN_STRICT_EASYTIER_SHA256
        val info = context.applicationInfo
        val file = File(info.nativeLibraryDir, StrictEasyTierJNI.LIBRARY)
        val digest = if (file.isFile) {
            file.inputStream().use(::sha256)
        } else {
            val apks = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
            val library = "lib/arm64-v8a/${StrictEasyTierJNI.LIBRARY}"
            val digests = apks.mapNotNull { apk ->
                ZipFile(apk).use { zip -> zip.getEntry(library)?.let { zip.getInputStream(it).use(::sha256) } }
            }
            digests.singleOrNull() ?: return false
        }
        return MessageDigest.isEqual(digest, LanEnrollmentProof.decodeHex(expected)) && StrictEasyTierJNI.strictDataVersion() == 1
    }

    private fun sha256(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count <= 0) return digest.digest()
            digest.update(buffer, 0, count)
        }
    }
}
