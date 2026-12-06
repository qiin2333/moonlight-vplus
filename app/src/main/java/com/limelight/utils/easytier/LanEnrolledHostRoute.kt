package com.limelight.utils.easytier

import android.content.Context
import android.net.Network
import android.os.Build
import com.limelight.binding.PlatformBinding
import com.limelight.computers.activePolledRoute
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.PairingManager.PairState
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket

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
        class VerifiedLan internal constructor(val route: HostRoute, private val network: Network,
                                               private val current: () -> Boolean) : Result {
            val networkHandle: Long get() =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) network.networkHandle else 0L

            fun isCurrent(): Boolean = runCatching(current).getOrDefault(false)
        }
    }

    /** Reuse the latest certificate-pinned serverinfo result on the active physical LAN. */
    fun fromPolledLan(context: Context, host: ComputerDetails): Result.VerifiedLan? {
        if (host.serverCert == null || host.httpsPort !in 1..65535) return null
        val route = host.activePolledRoute()?.copy(httpsPort = host.httpsPort) ?: return null
        if (host.preferredRoute != null && host.preferredRoute != route.endpoint) return null
        val address = route.endpoint.host
        val network = runCatching { LanEnrollmentNetwork.routeNetwork(context, address) }.getOrNull() ?: return null
        return Result.VerifiedLan(route, network) { LanEnrollmentNetwork.routeNetwork(context, address) == network }
    }

    /** Call from a worker. Pending and imported records never create a new enrollment. */
    fun decide(context: Context, host: ComputerDetails): Result {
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
            val pin = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            val tls = try {
                EnrollmentTlsTrust.create(pin, arrayOf(EnrollmentTlsTrust.clientKeyManager(crypto)))
            } finally {
                pin.fill(0)
            }
            for ((route, lease) in lanCandidates(context, host, record?.httpPort)) {
                val address = route.endpoint.host
                val port = route.httpsPort
                try {
                    lease.network.socketFactory.createSocket().use { socket ->
                        socket.connect(InetSocketAddress(address, port), 1500)
                        socket.soTimeout = 1500
                        (tls.context.socketFactory.createSocket(socket, address, port, true) as SSLSocket).use {
                            it.startHandshake()
                        }
                    }
                    lease.requireCurrent()
                    return Result.VerifiedLan(route, lease.network) {
                        lease.requireCurrent()
                        true
                    }
                } catch (_: Exception) {
                    // Another Wi-Fi can have the same subnet and even have another host at this IP.
                }
            }
            if (record == null) Result.Failed else Result.Remote
        } catch (_: Exception) {
            Result.Failed
        } catch (_: LinkageError) {
            Result.Failed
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
            RouteEndpoint.fromLegacy(host.localAddress))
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
