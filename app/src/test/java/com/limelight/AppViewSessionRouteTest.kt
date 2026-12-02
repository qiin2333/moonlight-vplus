package com.limelight

import com.limelight.computers.hotAutomaticRoute
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import org.junit.Assert.*
import org.junit.Test

class AppViewSessionRouteTest {
    private val lan = RouteEndpoint("10.0.0.1", 47989)
    private val vpn = HostRoute(RouteEndpoint("desk.example", 49089), httpsPort = 49084)
    private val host = ComputerDetails().apply {
        state = ComputerDetails.State.ONLINE
        activeAddress = lan.asTuple()
        httpsPort = 47984
        recordRoute(vpn)
    }

    @Test fun onlyOnlineAutomaticHostsUseTheCurrentEndpointImmediately() {
        assertEquals(lan, host.hotAutomaticRoute()?.endpoint)
        host.preferredRoute = vpn.endpoint
        assertNull(host.hotAutomaticRoute())
        host.preferredRoute = null
        host.state = ComputerDetails.State.UNKNOWN
        assertNull(host.hotAutomaticRoute())
        host.state = ComputerDetails.State.ONLINE
        host.ipv6Disabled = true
        host.activeAddress = RouteEndpoint("2001:db8::1", 47989).asTuple()
        assertNull(host.hotAutomaticRoute())
    }

    @Test fun restoredOneTimeRouteSurvivesPollUpdatesAndKeepsTheSavedPreference() {
        host.preferredRoute = lan
        val selected = restoreAppViewRoute(host, "desk.example", 49089, 49222)!!
        assertEquals(49222, host.forRoute(selected).httpsPort)
        assertEquals(vpn.endpoint.asTuple(), host.forRoute(selected).activeAddress)
        val refresh = ComputerDetails(host)
        assertEquals(49222, refresh.forRoute(selected).httpsPort)
        assertEquals(lan, refresh.preferredRoute)
        assertEquals(lan.asTuple(), host.activeAddress)
    }

    @Test fun oldIntentsUseOnlyACachedPortForTheSameEndpoint() {
        assertEquals(49084, restoreAppViewRoute(host, "desk.example", 49089, 0)?.httpsPort)
        assertEquals(0, restoreAppViewRoute(host, "desk.example", 50000, 0)?.httpsPort)
        host.preferredRoute = lan
        assertEquals(47984, restoreAppViewRoute(host, "desk.example", -1, 49222)?.httpsPort)
    }
}
