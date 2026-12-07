package com.limelight.utils.easytier

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** Restricts registration to a peer on the currently active physical LAN. */
internal object LanEnrollmentNetwork {
    internal class Lease(private val connectivity: ConnectivityManager, val network: Network, private val host: Long) {
        fun requireCurrent() {
            check(activeNetwork(connectivity) == network && isPhysicalLan(connectivity.getNetworkCapabilities(network))) {
                "LAN network changed"
            }
            val properties = requireNotNull(connectivity.getLinkProperties(network)) { "No active LAN properties" }
            val addresses = properties.linkAddresses.mapNotNull { entry ->
                val local = entry.address as? Inet4Address ?: return@mapNotNull null
                if (local.isLoopbackAddress || local.isAnyLocalAddress) return@mapNotNull null
                ipv4Number(local) to entry.prefixLength
            }
            check(addresses.none { (local, _) -> local == host } &&
                addresses.any { (local, prefix) -> isOnLink(local, host, prefix) }) {
                "Paired host is not on this LAN"
            }
        }

        fun requireNoVirtualSubnetConflict(virtualAddress: String) {
            requireCurrent()
            val overlay = ipv4Number(virtualAddress)
            val allNetworks = connectivity.allNetworks.toList()
            check(allNetworks.contains(network)) { "LAN network unavailable" }
            for (candidate in allNetworks) {
                val properties = connectivity.getLinkProperties(candidate) ?: continue
                for (entry in properties.linkAddresses) {
                    val local = entry.address as? Inet4Address ?: continue
                    if (local.isLoopbackAddress || local.isAnyLocalAddress) continue
                    check(!overlaps(ipv4Number(local), entry.prefixLength, overlay, 24)) {
                        "Virtual subnet conflicts with an active interface"
                    }
                }
            }
            requireCurrent()
        }
    }

    internal fun activeNetwork(connectivity: ConnectivityManager): Network? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) connectivity.activeNetwork else null

    internal fun activeNetworkChanges(connectivity: ConnectivityManager) = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(activeNetwork(connectivity)) }
            override fun onLost(network: Network) { trySend(activeNetwork(connectivity)?.takeUnless { it == network }) }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(activeNetwork(connectivity))
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                connectivity.registerDefaultNetworkCallback(callback)
            } else {
                connectivity.registerNetworkCallback(
                    NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback
                )
            }
        } catch (_: RuntimeException) {
            close()
            return@callbackFlow
        }
        trySend(activeNetwork(connectivity))
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    fun acquire(context: Context, hostIpv4: String): Lease {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) { "LAN enrollment requires Android 6 or later" }
        val octets = LanEnrollmentProtocol.ipv4(hostIpv4)
        require(octets[0] in 1..223 && octets[0] != 127) { "Invalid LAN host" }
        val host = ipv4Number(octets)
        val connectivity = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = requireNotNull(activeNetwork(connectivity)) { "No active LAN" }
        return Lease(connectivity, network, host).also { it.requireCurrent() }
    }

    /** Streaming can use an already authenticated on-link IPv6 address. Enrollment stays on IPv4. */
    fun routeNetwork(context: Context, address: String): Network {
        if (':' !in address) return acquire(context, address).network
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) { "LAN routing requires Android 6 or later" }
        val host = InetAddress.getByName(address) as Inet6Address
        check(!host.isLoopbackAddress && !host.isAnyLocalAddress && !host.isMulticastAddress)
        val connectivity = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = requireNotNull(activeNetwork(connectivity))
        check(isPhysicalLan(connectivity.getNetworkCapabilities(network)))
        val properties = requireNotNull(connectivity.getLinkProperties(network))
        val route = properties.routes.filter { it.matches(host) }.maxByOrNull { it.destination.prefixLength }
        check(properties.linkAddresses.none { it.address == host } &&
            route != null && !route.isDefaultRoute && route.gateway?.isAnyLocalAddress != false)
        check(activeNetwork(connectivity) == network)
        return network
    }

    internal fun isOnLink(local: Long, host: Long, prefix: Int): Boolean {
        if (prefix !in 1..30 || host == local) return false
        val network = local and subnetMask(prefix)
        val broadcast = network + (0xffffffffL ushr prefix)
        return host > network && host < broadcast
    }

    internal fun overlaps(first: Long, firstPrefix: Int, second: Long, secondPrefix: Int): Boolean {
        require(firstPrefix in 0..32 && secondPrefix in 0..32)
        return sameSubnet(first, second, minOf(firstPrefix, secondPrefix))
    }

    private fun sameSubnet(first: Long, second: Long, prefix: Int): Boolean {
        val mask = subnetMask(prefix)
        return (first and mask) == (second and mask)
    }

    private fun subnetMask(prefix: Int): Long = (0xffffffffL shl (32 - prefix)) and 0xffffffffL

    internal fun ipv4Number(value: String): Long = ipv4Number(LanEnrollmentProtocol.ipv4(value))

    internal fun ipv4Number(value: Inet4Address): Long =
        value.address.fold(0L) { result, part -> (result shl 8) or (part.toLong() and 0xff) }

    private fun ipv4Number(parts: List<Int>): Long = parts.fold(0L) { result, part -> (result shl 8) or part.toLong() }

    private fun isPhysicalLan(capabilities: NetworkCapabilities?): Boolean = capabilities != null &&
        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
}
