package com.limelight.computers

import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.PairStateTrust
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.RouteEndpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.EOFException
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.X509Certificate

internal sealed interface InitialAppListRead {
    data class Loaded(val certificate: X509Certificate) : InitialAppListRead
    data object TransportFailed : InitialAppListRead
}

internal fun IOException.isAppListTransportFailure(): Boolean = when {
    this is SocketException || this is SocketTimeoutException || this is UnknownHostException -> true
    // OkHttp HTTP/1 reports a body cut short with this specific error.
    this is ProtocolException -> message == "unexpected end of stream"
    // OkHttp wraps an EOF while reading response headers in a plain IOException.
    javaClass == IOException::class.java -> when (val wrapped = cause) {
        is EOFException -> true
        is IOException -> wrapped.isAppListTransportFailure()
        else -> false
    }
    else -> false
}

data class RouteProbeResult(
    val route: HostRoute,
    val computer: ComputerDetails? = null,
    private val initialHttpsPort: Int = route.httpsPort,
    internal val portVersion: Long = 0,
    private val networkGeneration: Int = computer?.routeNetworkGeneration ?: 0
) {
    val reachable: Boolean get() = computer != null

    internal fun isCurrentFor(host: ComputerDetails?): Boolean {
        if (host == null || networkGeneration != host.routeNetworkGeneration) return false
        if (host.ipv6Disabled && ':' in route.endpoint.host) return false
        if (portVersion != (host.routePortVersions[route.endpoint] ?: 0L)) return false
        if (computer != null && (computer.uuid != host.uuid || computer.serverCert != host.serverCert)) return false
        val port = host.knownRoutes().find { it.endpoint == route.endpoint }?.httpsPort ?: return false
        // A successful request is usable even if caching its discovered port failed. A third port
        // means another observation superseded this request before its result was consumed.
        return isProbePortCurrent(port, initialHttpsPort, route.httpsPort)
    }
}

internal fun isProbePortCurrent(current: Int, initial: Int, observed: Int): Boolean =
    current == initial || current == observed

internal fun List<RouteProbeResult>.currentReachableRoutes(host: ComputerDetails): List<RouteProbeResult> {
    val active = RouteEndpoint.fromLegacy(host.activeAddress)
    return filter { it.reachable && it.isCurrentFor(host) }.sortedBy { it.route.endpoint != active }
}

internal fun canPollAppList(host: ComputerDetails, sessionRoute: HostRoute?): Boolean {
    if (sessionRoute == null) {
        return host.state == ComputerDetails.State.ONLINE && host.pairState == PairingManager.PairState.PAIRED
    }
    // This request goes over pinned HTTPS on the selected endpoint. An old OFFLINE or UNKNOWN
    // from automatic discovery should not prevent /applist from checking that endpoint itself.
    val sameRoute = host.activeAddress == sessionRoute.endpoint.asTuple() &&
        (sessionRoute.httpsPort == 0 || sessionRoute.httpsPort == host.httpsPort)
    return !(host.ipv6Disabled && ':' in sessionRoute.endpoint.host) && host.serverCert != null &&
            !(sameRoute && host.pairState == PairingManager.PairState.NOT_PAIRED && host.pairStateTrusted)
}

internal fun verifiedRouteResult(
    host: ComputerDetails, route: HostRoute, reply: ComputerDetails?, forPairing: Boolean = false
): RouteProbeResult {
    val version = host.routePortVersions[route.endpoint] ?: 0L
    if (host.uuid == null || reply == null || reply.uuid != host.uuid ||
        host.serverCert != null && !reply.hasTrustedRouteState(forPairing)) {
        return RouteProbeResult(route, portVersion = version, networkGeneration = host.routeNetworkGeneration)
    }
    val observed = route.copy(httpsPort = reply.httpsPort)
    val session = host.forRoute(observed).apply {
        update(PairStateTrust.sanitizePollResult(host, reply))
        activeAddress = observed.endpoint.asTuple()
        recordRoute(observed)
    }
    return RouteProbeResult(observed, session, initialHttpsPort = route.httpsPort, portVersion = version)
}

internal fun ComputerDetails.hasTrustedRouteState(forPairing: Boolean): Boolean {
    if (state != ComputerDetails.State.ONLINE || !pairStateTrusted) return false
    // Legacy Sunshine authenticates NOT_PAIRED with a pinned HTTPS 401 and supplies metadata over HTTP.
    return (serverInfoTrustedByCert && pairState == PairingManager.PairState.PAIRED) ||
            (forPairing && pairState == PairingManager.PairState.NOT_PAIRED)
}

internal fun applyVerifiedPairState(canonical: ComputerDetails, verified: ComputerDetails) {
    val endpoint = RouteEndpoint.fromLegacy(verified.activeAddress)
    if (endpoint != null && endpoint == RouteEndpoint.fromLegacy(canonical.activeAddress)) {
        canonical.update(verified)
    } else if (!PairStateTrust.isTrustedPaired(canonical)) {
        // Pairing applies to the host; a response on another endpoint cannot attest to this route.
        canonical.pairState = verified.pairState
        canonical.serverInfoTrustedByCert = false
        canonical.pairStateTrusted = false
    }
}

/** Share a single endpoint request. A fast poll ending does not cancel a route picker still waiting on it. */
internal class HostRouteProbe<K, V>(private val scope: CoroutineScope, concurrency: Int) {
    private class Flight<V>(val work: Deferred<V>, var subscribers: Int = 0)
    private val slots = Semaphore(concurrency)
    private val flights = mutableMapOf<K, Flight<V>>()

    suspend fun request(key: K, read: suspend () -> V): V {
        val flight = synchronized(flights) {
            flights.getOrPut(key) {
                Flight(scope.async(start = CoroutineStart.LAZY) { slots.withPermit { read() } })
            }.also { it.subscribers++ }
        }
        return try {
            flight.work.await()
        } finally {
            synchronized(flights) {
                if (--flight.subscribers == 0) {
                    if (flights[key] === flight) flights.remove(key)
                    flight.work.cancel()
                }
            }
        }
    }

    fun invalidate(matches: (K) -> Boolean) {
        synchronized(flights) {
            val iterator = flights.iterator()
            while (iterator.hasNext()) {
                val (key, flight) = iterator.next()
                if (matches(key)) {
                    iterator.remove()
                    flight.work.cancel()
                }
            }
        }
    }
}
