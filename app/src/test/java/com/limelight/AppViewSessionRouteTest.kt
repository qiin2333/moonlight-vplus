package com.limelight

import com.limelight.computers.hotAutomaticRoute
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.ui.VIRTUAL_DISPLAY_ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.tls.HeldCertificate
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
        val refreshed = ComputerDetails(host).forRoute(selected)
        assertEquals(49222, refreshed.httpsPort)
        assertEquals(vpn.endpoint.asTuple(), refreshed.activeAddress)
        assertEquals(lan, refreshed.preferredRoute)
    }

    @Test fun oldIntentsUseOnlyACachedPortForTheSameEndpoint() {
        assertEquals(49084, restoreAppViewRoute(host, "desk.example", 49089, 0)?.httpsPort)
        assertEquals(0, restoreAppViewRoute(host, "desk.example", 50000, 0)?.httpsPort)
        host.preferredRoute = lan
        assertEquals(47984, restoreAppViewRoute(host, "desk.example", -1, 49222)?.httpsPort)
    }

    @Test fun sessionPortChangesOnlyForAnAuthenticatedReplyOnTheSelectedEndpoint() {
        host.pairState = PairingManager.PairState.PAIRED
        host.pairStateTrusted = true
        host.serverInfoTrustedByCert = true
        host.httpsPort = 50010
        assertEquals(vpn, authenticatedSessionRoute(host, vpn))
        host.activeAddress = vpn.endpoint.asTuple()
        assertEquals(vpn.copy(httpsPort = 50010), authenticatedSessionRoute(host, vpn))
        host.serverInfoTrustedByCert = false
        assertEquals(vpn, authenticatedSessionRoute(host, vpn))
    }

    @Test fun authenticatedGameStatusFromAnotherRouteKeepsTheSelectedEndpointAndPort() {
        val pin = HeldCertificate.Builder().build().certificate
        val poll = ComputerDetails(host).apply {
            uuid = "host"
            serverCert = pin
            pairState = PairingManager.PairState.PAIRED
            pairStateTrusted = true
            serverInfoTrustedByCert = true
            runningGameId = 42
        }
        val session = poll.forRoute(vpn).apply { runningGameId = 0 }

        assertTrue(session.refreshSessionGameFrom(poll))
        assertEquals(42, session.runningGameId)
        assertEquals(vpn.endpoint.asTuple(), session.activeAddress)
        assertEquals(vpn.httpsPort, session.httpsPort)

        poll.runningGameId = 43
        poll.serverCert = HeldCertificate.Builder().build().certificate
        assertFalse(session.refreshSessionGameFrom(poll))
        poll.serverCert = pin
        poll.serverInfoTrustedByCert = false
        assertFalse(session.refreshSessionGameFrom(poll))
        assertEquals(42, session.runningGameId)
    }

    @Test fun newDisplayPortStartsOneLookupAndIgnoresLateOldCatalog() = runBlocking {
        host.serverCert = HeldCertificate.Builder().build().certificate
        val oldTarget = host.displayTarget()!!
        host.httpsPort = 50010
        val newTarget = host.displayTarget()!!
        val lookup = AppViewDisplayLookup(CoroutineScope(coroutineContext + Dispatchers.Unconfined))
        val oldReply = CompletableDeferred<NvHTTP.DisplayCatalog>()
        val empty = NvHTTP.DisplayCatalog(emptyList(), null, NvHTTP.VddState.UNKNOWN)
        val current = empty.copy(displays = listOf(NvHTTP.DisplayInfo(0, "Monitor", "abc")))
        val requests = mutableListOf<AppViewDisplayTarget>()
        val published = mutableListOf<NvHTTP.DisplayCatalog>()
        val fetch: suspend (AppViewDisplayTarget) -> NvHTTP.DisplayCatalog = { target ->
            requests.add(target)
            if (target == oldTarget) withContext(NonCancellable) { oldReply.await() } else current
        }
        val publish: (AppViewDisplayTarget, NvHTTP.DisplayCatalog) -> Unit = { _, catalog -> published.add(catalog) }

        lookup.update(oldTarget, fetch, publish)
        lookup.update(newTarget, fetch, publish)
        lookup.update(newTarget, fetch, publish)
        oldReply.complete(empty)
        yield()

        assertEquals(listOf(oldTarget, newTarget), requests)
        assertEquals(listOf(current), published)
    }

    @Test fun refreshedDisplayMenuKeepsSelectionsThatTheHostStillSupports() {
        val first = NvHTTP.DisplayInfo(0, "First", "first")
        val second = NvHTTP.DisplayInfo(1, "Second", "second")
        val previous = listOf(first, second)
        val reordered = listOf(NvHTTP.DisplayInfo(0, "Renamed", "second"), first)
        assertEquals(0, restoredDisplaySelection(1, previous, reordered, true))
        assertNull(restoredDisplaySelection(1, previous, listOf(first), true))
        assertEquals(VIRTUAL_DISPLAY_ID, restoredDisplaySelection(VIRTUAL_DISPLAY_ID, previous, reordered, true))
        assertNull(restoredDisplaySelection(VIRTUAL_DISPLAY_ID, previous, reordered, false))
    }

    @Test fun webUiSkipsDisabledIpv6IncludingActiveAndSavedAddresses() {
        host.activeAddress = ComputerDetails.AddressTuple("fe80::1%wlan0", 47989)
        assertEquals("https://desk.example:49090", resolveSunshineWebUiUrl(host))
        val ipv6 = RouteEndpoint("2001:db8::1", 47989)
        host.activeAddress = ipv6.asTuple()
        host.ipv6Address = ipv6.asTuple()
        assertEquals("https://[2001:db8::1]:47990", resolveSunshineWebUiUrl(host))
        host.ipv6Disabled = true
        assertEquals("https://desk.example:49090", resolveSunshineWebUiUrl(host))
        host.savedRoutes = listOf(HostRoute(ipv6))
        assertNull(resolveSunshineWebUiUrl(host))
    }

    @Test fun removedOrDisabledRoutesStopAnExistingSessionEvenWhenAnotherAddressIsOnline() {
        assertTrue(host.allowsSessionRoute(vpn))
        host.savedRoutes = emptyList()
        assertFalse(host.allowsSessionRoute(vpn))
        val ipv6 = HostRoute(RouteEndpoint("2001:db8::2", 47989))
        host.recordRoute(ipv6)
        assertTrue(host.allowsSessionRoute(ipv6))
        host.ipv6Disabled = true
        assertFalse(host.allowsSessionRoute(ipv6))
    }
}
