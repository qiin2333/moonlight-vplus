package com.limelight.utils.easytier

import android.content.Context
import android.net.Network
import android.os.Build
import com.limelight.binding.PlatformBinding
import com.limelight.computers.activePolledRoute
import com.limelight.computers.hotAutomaticRoute
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.PairingManager.PairState
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A matching private IPv4 prefix alone does not identify the paired LAN. */
internal object LanEnrolledHostRoute {
    fun probeCertificate(host: ComputerDetails): X509Certificate? =
        host.serverCert?.takeIf {
            host.state != ComputerDetails.State.ONLINE && host.pairState != PairState.NOT_PAIRED
        }

    /** Read enrollment eligibility without probing or opening a direct connection. */
    fun hasEnrollment(context: Context, host: ComputerDetails): Boolean {
        val uuid = host.uuid ?: return false
        val certificate = host.serverCert ?: return false
        return try {
            val clientCertificate = PlatformBinding.getCryptoProvider(context.applicationContext).getClientCertificate()
            LanEnrollmentStore.read(context.applicationContext, uuid, certificate, clientCertificate) != null
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    sealed interface Result {
        data object NotEnrolled : Result
        data object Remote : Result
        data object Failed : Result
        class VerifiedLan internal constructor(val route: HostRoute, internal val network: Network,
                                               private val current: () -> Boolean) : Result {
            val networkHandle: Long get() =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) network.networkHandle else 0L

            fun isCurrent(): Boolean = runCatching(current).getOrDefault(false)
        }
    }

    /** Fall back to the current pinned poll result when no physical LAN route was verified. */
    fun reusePolledRoute(result: Result, host: ComputerDetails, refresh: Boolean = false): HostRoute? {
        if (refresh || (result != Result.Remote && result != Result.Failed)) return null
        // EasyTier still needs to revalidate and claim its runtime before launching a child.
        return host.hotAutomaticRoute()?.takeUnless {
            host.isTemporaryDirectEndpoint(it.endpoint) ||
                LanDirectRuntime.activeAddress(host) == it.endpoint.asTuple()
        }
    }

    /** Reuse the latest certificate-pinned serverinfo result on the active physical LAN. */
    fun fromPolledLan(context: Context, host: ComputerDetails): Result.VerifiedLan? {
        if (host.serverCert == null || host.httpsPort !in 1..65535) return null
        val route = host.activePolledRoute()?.copy(httpsPort = host.httpsPort) ?: return null
        val address = route.endpoint.host
        val network = runCatching { LanEnrollmentNetwork.routeNetwork(context, address) }.getOrNull() ?: return null
        return Result.VerifiedLan(route, network) { LanEnrollmentNetwork.routeNetwork(context, address) == network }
    }

    /** Call from a worker. Pending and imported records never create a new enrollment. */
    suspend fun decide(context: Context, host: ComputerDetails, allowHandshake: Boolean, warmAppList: Boolean = false,
                       probe: suspend (Result.VerifiedLan) -> Boolean): Result {
        val uuid = host.uuid ?: return Result.NotEnrolled
        val certificate = host.serverCert ?: return Result.NotEnrolled
        val crypto = try { PlatformBinding.getCryptoProvider(context.applicationContext) } catch (_: Exception) {
            return Result.Failed
        } catch (_: LinkageError) { return Result.Failed }
        val record = try {
            LanEnrollmentStore.read(context.applicationContext, uuid, certificate, crypto.getClientCertificate())
                ?: return Result.NotEnrolled
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
        return try {
            // A broken remote enrollment must not hide a still-paired physical LAN host.
            val tls by lazy {
                val pin = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                try {
                    EnrollmentTlsTrust.create(pin, arrayOf(EnrollmentTlsTrust.clientKeyManager(crypto)))
                } finally {
                    pin.fill(0)
                }
            }
            var remainingIpv4 = 4
            var tryIpv6 = !host.ipv6Disabled
            val parallel = mutableListOf<Result.VerifiedLan>()
            fun verify(lan: Result.VerifiedLan, socket: Socket): Boolean {
                val address = lan.route.endpoint.host
                val port = lan.route.httpsPort
                socket.connect(InetSocketAddress(address, port), 1500)
                socket.soTimeout = 1500
                (tls.context.socketFactory.createSocket(socket, address, port, true) as SSLSocket).use {
                    it.startHandshake()
                }
                return lan.isCurrent()
            }
            for (route in candidates(host, record?.httpPort)) {
                currentCoroutineContext().ensureActive()
                if (remainingIpv4 == 0 && !tryIpv6) break
                val address = route.endpoint.host
                val ipv6 = ':' in address
                if ((ipv6 && !tryIpv6) || (!ipv6 && remainingIpv4 == 0)) continue
                val network = runCatching { LanEnrollmentNetwork.routeNetwork(context, address) }.getOrNull() ?: continue
                if (ipv6) tryIpv6 = false else remainingIpv4--
                val lan = Result.VerifiedLan(route, network) { LanEnrollmentNetwork.routeNetwork(context, address) == network }
                if (probe(lan) && lan.isCurrent()) return lan
                if (!allowHandshake) continue
                if (warmAppList && record != null && LanDirectRuntime.hasWarmRoute(record, network)) {
                    parallel.add(lan)
                    continue
                }
                currentCoroutineContext().ensureActive()
                try {
                    if (network.socketFactory.createSocket().use { verify(lan, it) }) return lan
                } catch (_: Exception) {
                    // Another Wi-Fi can have the same subnet and even have another host at this IP.
                }
            }
            if (parallel.isNotEmpty()) {
                firstVerifiedLan(parallel, ::verify)?.let { return it }
            }
            if (record == null) Result.Failed else Result.Remote
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.Failed
        } catch (_: LinkageError) {
            Result.Failed
        }
    }

    // With a warm remote fallback, all on-link addresses share a single LAN head start.
    private suspend fun firstVerifiedLan(routes: List<Result.VerifiedLan>,
                                         verify: (Result.VerifiedLan, Socket) -> Boolean): Result.VerifiedLan? = coroutineScope {
        val results = Channel<Result.VerifiedLan?>(routes.size)
        val sockets = mutableListOf<Socket>()
        try {
            for (route in routes) {
                val socket = try { route.network.socketFactory.createSocket() } catch (_: Exception) { continue }
                sockets.add(socket)
                launch(Dispatchers.IO) {
                    val valid = try { verify(route, socket) } catch (_: Exception) { false }
                    results.trySend(route.takeIf { valid })
                }
            }
            withTimeoutOrNull(600L) {
                repeat(sockets.size) {
                    val route = results.receive()
                    if (route != null && route.isCurrent()) return@withTimeoutOrNull route
                }
                null
            }
        } finally {
            sockets.forEach { runCatching { it.close() } }
        }
    }

    internal fun lanCandidates(context: Context, host: ComputerDetails, enrolledHttpPort: Int?) =
        candidates(host, enrolledHttpPort).asSequence().mapNotNull { route ->
            val lease = runCatching { LanEnrollmentNetwork.acquire(context, route.endpoint.host) }.getOrNull()
            lease?.let { route to it }
        }.take(4)

    internal fun candidates(host: ComputerDetails, enrolledHttpPort: Int?): List<HostRoute> {
        val known = host.knownRoutes().associateBy(HostRoute::endpoint)
        val preferred = listOfNotNull(host.preferredRoute, RouteEndpoint.fromLegacy(host.activeAddress),
            RouteEndpoint.fromLegacy(host.localAddress), RouteEndpoint.fromLegacy(host.ipv6Address)?.takeUnless { host.ipv6Disabled })
        val savedLan = host.savedRoutes.filter { RouteSource.LOCAL in it.sources || RouteSource.MDNS in it.sources }
        return (preferred + savedLan.map(HostRoute::endpoint)).distinct().mapNotNull { endpoint ->
            if (endpoint.host == LanDirectConfig.LOOPBACK) return@mapNotNull null
            val route = known[endpoint] ?: return@mapNotNull null
            val httpsPort = route.httpsPort.takeIf { it in 1..65535 }
                ?: (endpoint.httpPort + LanDirectConfig.HTTPS_OFFSET)
                    .takeIf { (enrolledHttpPort == null || endpoint.httpPort == enrolledHttpPort) && it in 1..65535 }
                ?: return@mapNotNull null
            route.copy(httpsPort = httpsPort)
        }
    }
}
