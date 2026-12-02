package com.limelight.nvstream.http

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HostRouteTest {
    @Test fun canonicalKeysKeepPortsAndAliasesDistinct() {
        assertEquals(RouteEndpoint("DESK.Example", 47000), RouteEndpoint("desk.example", 47000))
        assertEquals(RouteEndpoint("[2001:0db8:0:0::1]", 80), RouteEndpoint("2001:db8::1", 80))
        assertNotEquals(RouteEndpoint("desk.example", 80), RouteEndpoint("desk.example", 81))
        assertNotEquals(RouteEndpoint("desk.example", 80), RouteEndpoint("other.example", 80))
    }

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
            preferredRoute = alternate.endpoint
            recordRoute(alternate)
        }
        val routes = details.knownRoutes()
        assertEquals(3, routes.size)
        assertEquals(setOf(RouteSource.LOCAL, RouteSource.MANUAL, RouteSource.LAST_ACTIVE), routes.single { it.endpoint == active }.sources)
        assertEquals(53212, details.forRoute(alternate).httpsPort)
        assertEquals(0, details.forRoute(HostRoute(RouteEndpoint("other.example", 80))).httpsPort)
        val copy = details.forRoute(alternate)
        assertTrue(copy.ipv6Disabled)
        assertEquals(details.ipv6Address, copy.ipv6Address)
        assertEquals(active.asTuple(), details.activeAddress)
        copy.availableAddresses.clear()
        copy.recordRoute(HostRoute(RouteEndpoint("private.example", 80)))
        assertEquals(3, details.knownRoutes().size)
    }

    @Test fun observationsAndBackupPreserveManualAliasesAndLabels() {
        val first = HostRoute(RouteEndpoint("first.example", 47989), "Office", 49000, setOf(RouteSource.MANUAL))
        val details = ComputerDetails().apply {
            recordRoute(first)
            manualAddress = first.endpoint.asTuple()
            preferredRoute = first.endpoint
        }
        details.update(ComputerDetails().apply {
            manualAddress = RouteEndpoint("second.example", 47989).asTuple()
            recordRoute(HostRoute(first.endpoint, httpsPort = 49111, sources = setOf(RouteSource.MDNS)))
        })
        val encoded = JSONObject()
        HostRouteJson.write(encoded, details.knownRoutes(), details.preferredRoute)
        val routes = HostRouteJson.routes(JSONObject(encoded.toString()))
        assertEquals(2, routes.size)
        assertEquals(first.endpoint, HostRouteJson.preferred(encoded))
        assertEquals(first.copy(httpsPort = 49111, sources = setOf(RouteSource.MANUAL, RouteSource.MDNS)), routes.first())
    }
}
