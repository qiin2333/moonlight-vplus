package com.limelight.nvstream.wol

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.RouteSource

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress

object WakeOnLanSender {
    internal fun wakeDestinations(resolved: Array<InetAddress>, ipv6Disabled: Boolean): List<InetAddress> =
        resolved.filterNot { ipv6Disabled && it is Inet6Address }

    // These ports will always be tried as-is.
    private val STATIC_PORTS_TO_TRY = intArrayOf(
        9,     // Standard WOL port (privileged port)
        47009, // Port opened by Moonlight Internet Hosting Tool for WoL (non-privileged port)
    )

    // These ports will be offset by the base port number (47989) to support alternate ports.
    private val DYNAMIC_PORTS_TO_TRY = intArrayOf(
        47998, 47999, 48000, 48002, 48010, // Ports opened by GFE
    )

    internal fun wakePorts(httpPort: Int): List<Int> =
        STATIC_PORTS_TO_TRY.toList() + DYNAMIC_PORTS_TO_TRY.asList().mapNotNull { port ->
            (httpPort + (port - 47989)).takeIf { it in 1..65535 }
        }

    internal fun wakeAddresses(computer: ComputerDetails): Set<ComputerDetails.AddressTuple> =
        buildSet {
            computer.localAddress?.let(::add)
            computer.remoteAddress?.let(::add)
            computer.manualAddress?.let(::add)
            computer.ipv6Address?.let(::add)
            // Editing a manual route may leave its replacement only in savedRoutes.
            for (route in computer.savedRoutes) {
                if (RouteSource.MANUAL in route.sources) add(route.endpoint.asTuple())
            }
        }

    @Throws(IOException::class)
    private fun sendPacketsForAddress(address: InetAddress, httpPort: Int, sock: DatagramSocket, payload: ByteArray) {
        var lastException: IOException? = null
        var sentWolPacket = false

        for (port in wakePorts(httpPort)) {
            try {
                sock.send(DatagramPacket(payload, payload.size, address, port))
                sentWolPacket = true
            } catch (e: IOException) {
                lastException = e
            }
        }

        if (!sentWolPacket) {
            throw lastException ?: IOException("No valid Wake-on-LAN port")
        }
    }

    @Throws(IOException::class)
    fun sendWolPacket(computer: ComputerDetails, macAddress: String) {
        val payload = WolMac.payload(macAddress)
        var lastException: IOException? = null
        var sentWolPacket = false

        val addresses = wakeAddresses(computer)
        if (addresses.isEmpty()) throw IOException("No Wake-on-LAN destination is available")

        DatagramSocket(0).use { sock ->
            for (address in addresses) {
                try {
                    sendPacketsForAddress(InetAddress.getByName("255.255.255.255"), address.port, sock, payload)
                    sentWolPacket = true
                } catch (e: IOException) {
                    e.printStackTrace()
                    lastException = e
                }

                try {
                    for (resolvedAddress in wakeDestinations(InetAddress.getAllByName(address.address), computer.ipv6Disabled)) {
                        try {
                            sendPacketsForAddress(resolvedAddress, address.port, sock, payload)
                            sentWolPacket = true
                        } catch (e: IOException) {
                            e.printStackTrace()
                            lastException = e
                        }
                    }
                } catch (e: IOException) {
                    e.printStackTrace()
                    lastException = e
                }
            }
        }

        if (!sentWolPacket) {
            throw lastException ?: IOException("No Wake-on-LAN packet sent")
        }
    }
}
