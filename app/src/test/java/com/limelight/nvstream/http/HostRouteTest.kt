package com.limelight.nvstream.http

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HostRouteTest {
    @Test fun forwardedWanPortCannotReplaceLanPortUntilTheLanEndpointResponds() {
        val original = HostRoute(RouteEndpoint("192.168.1.2", 47989), httpsPort = 47984,
            sources = setOf(RouteSource.LOCAL))
        val inferred = RouteEndpoint(original.endpoint.host, 49000)
        val wan = RouteEndpoint("203.0.113.2", inferred.httpPort)
        val host = ComputerDetails().apply {
            savedRoutes = listOf(original)
            localAddress = inferred.asTuple()
            remoteAddress = wan.asTuple()
            activeAddress = remoteAddress
            addAvailableAddress(activeAddress)
        }
        val encoded = JSONObject()
        HostRouteJson.write(encoded, host.knownRoutes(), null)
        host.savedRoutes = HostRouteJson.routes(encoded)
        host.availableAddresses.clear()
        assertTrue(original in host.knownRoutes())
        assertTrue(host.knownRoutes().any { it.endpoint == inferred })

        host.addAvailableAddress(inferred.asTuple())
        assertFalse(host.knownRoutes().any { it.endpoint == original.endpoint })
        host.availableAddresses.clear()
        host.activeAddress = inferred.asTuple()
        assertEquals(setOf(inferred, wan), host.knownRoutes().map { it.endpoint }.toSet())
    }

    @Test fun addressChangesReplaceAutomaticHistoryIncludingStunAndPortChanges() {
        val host = ComputerDetails()
        for (n in 1..8) {
            host.localAddress = RouteEndpoint("192.168.1.$n", 47989).asTuple()
            host.remoteAddress = RouteEndpoint("203.0.113.$n", 48000 + n).asTuple()
            host.remoteAddressFromStun = n % 2 == 0
            host.ipv6Address = RouteEndpoint("2001:db8::$n", 47989).asTuple()
            host.activeAddress = host.localAddress
            host.recordRoute(HostRoute(RouteEndpoint.from(host.localAddress!!), sources = setOf(RouteSource.MDNS)))
            val saved = JSONObject()
            HostRouteJson.write(saved, host.knownRoutes(), null)
            host.savedRoutes = HostRouteJson.routes(saved)
            assertEquals(setOf(host.localAddress, host.remoteAddress, host.ipv6Address),
                host.savedRoutes.map { it.endpoint.asTuple() }.toSet())
        }
        host.remoteAddress = ComputerDetails.AddressTuple("203.0.113.8", 49000)
        assertFalse(host.knownRoutes().any { it.endpoint.httpPort == 48008 })
    }

    @Test fun staleAutomaticRoutesNeverDisplaceCurrentManualPreferredOrResponsiveEndpoints() {
        val old = (1..6).map {
            HostRoute(RouteEndpoint("192.168.1.$it", 47989), httpsPort = 48000 + it,
                sources = setOf(RouteSource.LOCAL, RouteSource.MDNS, RouteSource.LAST_ACTIVE))
        }
        val host = ComputerDetails().apply {
            savedRoutes = old
            recordRoute(HostRoute(old[0].endpoint, "Desk", sources = setOf(RouteSource.MANUAL)))
            preferredRoute = old[1].endpoint
            activeAddress = old[2].endpoint.asTuple()
            addAvailableAddress(old[3].endpoint.asTuple())
            localAddress = old[5].endpoint.asTuple()
        }
        val routes = host.knownRoutes()
        assertEquals(old.map { it.endpoint } - old[4].endpoint, routes.map { it.endpoint })
        assertEquals("Desk", routes.first().label)
        assertEquals(48001, routes.first().httpsPort)
        host.preferredRoute = null
        host.availableAddresses.clear()
        assertEquals(listOf(old[0], old[2], old[5]).map { it.endpoint }, host.knownRoutes().map { it.endpoint })
    }

    @Test fun mixedMdnsSourcesSurviveOverlayAddressesUntilRediscoveryOfTheirOwnFamily() {
        val lan = HostRoute(RouteEndpoint("192.168.1.2", 47989), httpsPort = 47984,
            sources = setOf(RouteSource.MDNS, RouteSource.LOCAL))
        val v6 = HostRoute(RouteEndpoint("2001:db8::2", 47989),
            sources = setOf(RouteSource.MDNS, RouteSource.IPV6))
        val host = ComputerDetails().apply {
            savedRoutes = listOf(lan, v6)
            localAddress = RouteEndpoint("100.89.12.1", 47989).asTuple()
            ipv6Address = RouteEndpoint("fd00::1", 47989).asTuple()
            activeAddress = localAddress
            manualAddress = activeAddress
        }
        val backup = JSONObject()
        HostRouteJson.write(backup, host.knownRoutes(), null)
        assertTrue(HostRouteJson.routes(backup).containsAll(listOf(lan, v6)))

        val next = RouteEndpoint("192.168.1.3", 47989)
        host.recordRoute(HostRoute(next, sources = setOf(RouteSource.MDNS)))
        host.addAvailableAddress(next.asTuple())
        assertFalse(host.knownRoutes().any { it.endpoint == lan.endpoint })
        assertTrue(v6 in host.knownRoutes())
        host.recordRoute(HostRoute(RouteEndpoint.from(host.ipv6Address!!), sources = setOf(RouteSource.MDNS)))
        assertFalse(host.knownRoutes().any { it.endpoint == v6.endpoint })
    }

    @Test fun standaloneMdnsNeedsANewDiscoveryOfTheSameAddressFamily() {
        val old = HostRoute(RouteEndpoint("192.168.1.1", 47989), sources = setOf(RouteSource.MDNS))
        val v6 = HostRoute(RouteEndpoint("2001:db8::1", 47989), sources = setOf(RouteSource.MDNS))
        val host = ComputerDetails().apply { savedRoutes = listOf(old, v6) }
        assertEquals(listOf(old, v6), host.knownRoutes())
        val next = RouteEndpoint("192.168.1.2", 47989)
        host.localAddress = next.asTuple()
        assertTrue(old in host.knownRoutes())
        host.recordRoute(HostRoute(next, sources = setOf(RouteSource.MDNS)))
        assertEquals(listOf(v6.endpoint, next), host.knownRoutes().map { it.endpoint })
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
