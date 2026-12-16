package com.limelight.nvstream.wol

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import java.io.IOException
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class WakeOnLanSenderTest {
    @Test fun highHttpPortsKeepStaticAndValidDerivedPorts() {
        assertEquals(listOf(9, 47009, 65529, 65530, 65531, 65533), WakeOnLanSender.wakePorts(65520))
        assertEquals(listOf(9, 47009, 65535), WakeOnLanSender.wakePorts(65526))
        assertEquals(listOf(9, 47009), WakeOnLanSender.wakePorts(65535))
        assertEquals(listOf(9, 47009, 47998, 47999, 48000, 48002, 48010), WakeOnLanSender.wakePorts(47989))
    }

    @Test fun editedManualRouteWorksWithoutLegacyAddressAndIsNotDuplicated() {
        val endpoint = RouteEndpoint("192.0.2.1", 47989)
        val computer = ComputerDetails().apply {
            savedRoutes = listOf(HostRoute(endpoint, sources = setOf(RouteSource.MANUAL)))
        }
        assertEquals(setOf(endpoint.asTuple()), WakeOnLanSender.wakeAddresses(computer))
        computer.manualAddress = endpoint.asTuple()
        assertEquals(setOf(endpoint.asTuple()), WakeOnLanSender.wakeAddresses(computer))
    }

    @Test(expected = IOException::class)
    fun noDestinationFailsInsteadOfReportingSuccess() {
        WakeOnLanSender.sendWolPacket(ComputerDetails(), "02:11:22:33:44:55")
    }

    @Test fun disabledIpv6SkipsIpv6WakeTargetsWhileRetainingIpv4() {
        val ipv4 = InetAddress.getByName("192.168.1.12")
        val ipv6 = InetAddress.getByName("2001:db8::12")
        val addresses = arrayOf(ipv6, ipv4)
        assertEquals(listOf(ipv4), WakeOnLanSender.wakeDestinations(addresses, ipv6Disabled = true))
        assertEquals(addresses.toList(), WakeOnLanSender.wakeDestinations(addresses, ipv6Disabled = false))
    }
}
