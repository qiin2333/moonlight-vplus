package com.limelight.nvstream.http

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteAddressInputTest {
    @Test fun rawIpv6NeverUsesItsLastNumericGroupAsAPort() {
        assertEquals(RouteEndpoint("2001:db8::1:100", 47989), parseRouteAddress("2001:db8::1:100"))
        assertEquals(RouteEndpoint("2001:db8::1", 41000), parseRouteAddress("[2001:0db8:0:0::1]:41000"))
        assertEquals(RouteEndpoint("2001:db8::1", 41000), parseRouteAddress("2001:db8::1", "41000"))
    }

    @Test fun hostAndPortAreValidatedBeforeSavingOrSchedulingARequest() {
        assertEquals(RouteEndpoint("games.example", 50000), parseRouteAddress(" Games.Example:50000 "))
        assertEquals(RouteEndpoint("192.168.1.2", 47989), parseRouteAddress("192.168.1.2"))
        for (bad in listOf("alice@host", "https://host", "host:0", "host:65536", "host:",
            "host/a", "host?x=1", "[::1", "[::1]extra", "[host]:50000", "300.168.0.1",
            "[fe80::1%wlan0]:41000", "fe80::1%3", "[fe80::1%25wlan0]")) {
            assertNull(bad, parseRouteAddress(bad))
        }
        assertNull(parseRouteAddress("games.example:47989", "50000"))
    }
}
