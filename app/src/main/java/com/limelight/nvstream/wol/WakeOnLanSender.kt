package com.limelight.nvstream.wol

import com.limelight.nvstream.http.ComputerDetails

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

    @Throws(IOException::class)
    private fun sendPacketsForAddress(address: InetAddress, httpPort: Int, sock: DatagramSocket, payload: ByteArray) {
        var lastException: IOException? = null
        var sentWolPacket = false

        // Try the static ports
        for (port in STATIC_PORTS_TO_TRY) {
            try {
                val dp = DatagramPacket(payload, payload.size)
                dp.address = address
                dp.port = port
                sock.send(dp)
                sentWolPacket = true
            } catch (e: IOException) {
                e.printStackTrace()
                lastException = e
            }
        }

        // Try the dynamic ports
        for (port in DYNAMIC_PORTS_TO_TRY) {
            try {
                val dp = DatagramPacket(payload, payload.size)
                dp.address = address
                dp.port = (port - 47989) + httpPort
                sock.send(dp)
                sentWolPacket = true
            } catch (e: IOException) {
                e.printStackTrace()
                lastException = e
            }
        }

        if (!sentWolPacket) {
            throw lastException!!
        }
    }

    @Throws(IOException::class)
    fun sendWolPacket(computer: ComputerDetails, macAddress: String) {
        val payload = WolMac.payload(macAddress)
        var lastException: IOException? = null
        var sentWolPacket = false

        DatagramSocket(0).use { sock ->
            // Try all resolved remote and local addresses and broadcast addresses.
            for (address in arrayOf(
                computer.localAddress, computer.remoteAddress,
                computer.manualAddress, computer.ipv6Address,
            )) {
                if (address == null) continue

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

        if (!sentWolPacket && lastException != null) {
            throw lastException!!
        }
    }
}
