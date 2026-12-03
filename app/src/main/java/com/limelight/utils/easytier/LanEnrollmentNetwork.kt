package com.limelight.utils.easytier

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import java.net.Inet4Address

/** Restricts registration to a peer on the currently active physical LAN. */
internal object LanEnrollmentNetwork {
    internal class Lease(private val connectivity: ConnectivityManager, val network: Network) {
        fun requireCurrent() {
            check(activeNetwork(connectivity) == network && isPhysicalLan(connectivity.getNetworkCapabilities(network))) {
                "LAN network changed"
            }
        }

        fun requireNoVirtualSubnetConflict(virtualAddress: String) {
            requireCurrent()
            val overlay = address(LanEnrollmentProtocol.ipv4(virtualAddress))
            val allNetworks = connectivity.allNetworks.toList()
            check(allNetworks.contains(network)) { "LAN network unavailable" }
            for (candidate in allNetworks) {
                val properties = connectivity.getLinkProperties(candidate) ?: continue
                for (entry in properties.linkAddresses) {
                    val local = entry.address as? Inet4Address ?: continue
                    if (local.isLoopbackAddress || local.isAnyLocalAddress) continue
                    check(!overlaps(address(local.address.map { it.toInt() and 0xff }), entry.prefixLength, overlay, 24)) {
                        "Virtual subnet conflicts with an active interface"
                    }
                }
            }
            requireCurrent()
        }
    }

    internal fun activeNetwork(connectivity: ConnectivityManager): Network? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) connectivity.activeNetwork else null

    fun acquire(context: Context, hostIpv4: String): Lease {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) { "LAN enrollment requires Android 6 or later" }
        val octets = LanEnrollmentProtocol.ipv4(hostIpv4)
        require(octets[0] in 1..223 && octets[0] != 127 && octets[3] != 0 && octets[3] != 255) { "Invalid LAN host" }
        val host = address(octets)
        val connectivity = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = requireNotNull(activeNetwork(connectivity)) { "No active LAN" }
        check(isPhysicalLan(connectivity.getNetworkCapabilities(network))) { "No active physical LAN" }
        val properties = requireNotNull(connectivity.getLinkProperties(network)) { "No active LAN properties" }
        val onLink = properties.linkAddresses.any { entry ->
            val local = entry.address as? Inet4Address ?: return@any false
            if (local.isLoopbackAddress || local.isAnyLocalAddress || entry.prefixLength !in 1..30) return@any false
            val value = address(local.address.map { it.toInt() and 0xff })
            value != host && sameSubnet(value, host, entry.prefixLength)
        }
        check(onLink) { "Paired host is not on this LAN" }
        return Lease(connectivity, network).also { it.requireCurrent() }
    }

    internal fun overlaps(first: Long, firstPrefix: Int, second: Long, secondPrefix: Int): Boolean {
        require(firstPrefix in 0..32 && secondPrefix in 0..32)
        return sameSubnet(first, second, minOf(firstPrefix, secondPrefix))
    }

    private fun sameSubnet(first: Long, second: Long, prefix: Int): Boolean {
        require(prefix in 0..32)
        val mask = if (prefix == 0) 0 else (0xffffffffL shl (32 - prefix)) and 0xffffffffL
        return (first and mask) == (second and mask)
    }

    private fun address(parts: List<Int>): Long = parts.fold(0L) { result, part -> (result shl 8) or part.toLong() }

    private fun isPhysicalLan(capabilities: NetworkCapabilities?): Boolean = capabilities != null &&
        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
}
