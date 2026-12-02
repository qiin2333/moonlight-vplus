package com.limelight.nvstream.wol

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class WakeOnLanSenderTest {
    @Test fun disabledIpv6SkipsIpv6WakeTargetsWhileRetainingIpv4() {
        val ipv4 = InetAddress.getByName("192.168.1.12")
        val ipv6 = InetAddress.getByName("2001:db8::12")
        val addresses = arrayOf(ipv6, ipv4)
        assertEquals(listOf(ipv4), WakeOnLanSender.wakeDestinations(addresses, ipv6Disabled = true))
        assertEquals(addresses.toList(), WakeOnLanSender.wakeDestinations(addresses, ipv6Disabled = false))
    }
}
