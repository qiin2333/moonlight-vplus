package com.limelight.nvstream.http

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HostRouteTest {
    @Test fun unusableScopedRoutesFromLegacyFieldsAndBackupsLeaveOtherEndpointsAvailable() {
        val scoped = ComputerDetails.AddressTuple("fe80::1%wlan0", 47989)
        val ipv4 = RouteEndpoint("192.168.1.10", 47989)
        val details = ComputerDetails().apply {
            localAddress = scoped
            manualAddress = ipv4.asTuple()
        }
        assertEquals(listOf(ipv4), details.knownRoutes().map { it.endpoint })

        val saved = JSONObject("""{"routes":[{"address":"fe80::1%7","port":47989},{"address":"192.168.1.10","port":47989}],"preferredRoute":{"address":"fe80::1%7","port":47989}}""")
        assertEquals(listOf(ipv4), HostRouteJson.routes(saved).map { it.endpoint })
        assertNull(HostRouteJson.preferred(saved))
    }

    @Test fun snapshotsUseOnlyTheirOwnHttpsPortAndPreserveIpv6Policy() {
        val active = RouteEndpoint("10.0.0.1", 47989)
        val alternate = HostRoute(RouteEndpoint("vpn.example", 53211), httpsPort = 53212)
        val details = ComputerDetails().apply {
            activeAddress = active.asTuple()
            manualAddress = active.asTuple()
            localAddress = active.asTuple()
            httpsPort = 47984
            ipv6Disabled = true
            ipv6Address = RouteEndpoint("2001:db8::1", 47989).asTuple()
            recordRoute(alternate)
        }
        val routes = details.knownRoutes()
        assertEquals(setOf(RouteSource.LOCAL, RouteSource.MANUAL, RouteSource.LAST_ACTIVE), routes.single { it.endpoint == active }.sources)
        assertEquals(0, details.forRoute(HostRoute(RouteEndpoint("other.example", 80))).httpsPort)
        val copy = details.forRoute(alternate)
        assertEquals(53212, copy.httpsPort)
        assertTrue(copy.ipv6Disabled)
        assertEquals(details.ipv6Address, copy.ipv6Address)
        assertEquals(active.asTuple(), details.activeAddress)
        copy.addAvailableAddress(alternate.endpoint.asTuple())
        assertTrue(details.availableAddresses.isEmpty())
    }

    @Test fun observationsAndBackupPreserveManualAliasesAndLabels() {
        val first = HostRoute(RouteEndpoint("first.example", 47989), "Office", 49000, setOf(RouteSource.MANUAL))
        val second = HostRoute(RouteEndpoint("second.example", 47989), sources = setOf(RouteSource.MANUAL))
        val details = ComputerDetails().apply {
            recordRoute(first)
            manualAddress = first.endpoint.asTuple()
            preferredRoute = first.endpoint
        }
        details.update(ComputerDetails().apply {
            manualAddress = second.endpoint.asTuple()
            recordRoute(HostRoute(first.endpoint, httpsPort = 49111, sources = setOf(RouteSource.MDNS)))
        })
        val encoded = JSONObject()
        HostRouteJson.write(encoded, details.knownRoutes(), details.preferredRoute)
        assertEquals(first.endpoint, HostRouteJson.preferred(encoded))
        val observed = first.copy(httpsPort = 49111, sources = setOf(RouteSource.MANUAL, RouteSource.MDNS))
        assertEquals(listOf(observed, second), HostRouteJson.routes(encoded))
    }
}
