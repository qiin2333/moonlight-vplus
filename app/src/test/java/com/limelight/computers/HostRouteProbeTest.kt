package com.limelight.computers

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.tls.HeldCertificate

class HostRouteProbeTest {
    @Test fun delayedPollCannotReplaceAPortThatChangedAwayAndBack() {
        val endpoint = RouteEndpoint("office.example", 4800)
        val live = ComputerDetails().apply {
            activeAddress = endpoint.asTuple()
            httpsPort = 4810
        }
        val tuple = PollingTuple(live, null)
        val atRead = ComputerDetails(live)
        val expected = mapOf(endpoint to 4810)
        val reply = ComputerDetails(atRead).apply {
            httpsPort = 4820
            recordRoute(HostRoute(endpoint, httpsPort = 4820))
            serverInfoTrustedByCert = true
            pairStateTrusted = true
        }

        live.httpsPort = 4830
        tuple.refreshRoutePortVersions()
        live.httpsPort = 4810
        tuple.refreshRoutePortVersions()

        val delayed = reply.withCurrentPollPorts(expected, live, atRead.routePortVersions)
        assertEquals(4810, delayed.httpsPort)
        assertEquals(4810, delayed.savedRoutes.single().httpsPort)
        assertFalse(delayed.serverInfoTrustedByCert)
        assertFalse(delayed.pairStateTrusted)
        val fresh = reply.withCurrentPollPorts(expected, live, live.routePortVersions)
        assertEquals(4820, fresh.httpsPort)
        assertTrue(fresh.serverInfoTrustedByCert)
    }

    @Test fun detachedRediscoveryWithUnknownPortCannotReuseAReplyAfterALivePortChange() {
        val endpoint = RouteEndpoint("office.example", 4800)
        val supplied = ComputerDetails().apply {
            uuid = "pc"
            manualAddress = endpoint.asTuple()
        }
        val live = ComputerDetails(supplied).apply {
            activeAddress = endpoint.asTuple()
            httpsPort = 4810
        }
        val tuple = PollingTuple(live, null)
        val first = pollKeyFor(ComputerDetails(supplied), tuple, 7)
        val recentReplies = mapOf(first to 4810)
        assertEquals(4810, recentReplies[pollKeyFor(ComputerDetails(supplied), tuple, 7)])

        live.httpsPort = 4830
        tuple.refreshRoutePortVersions()
        assertNull(recentReplies[pollKeyFor(ComputerDetails(supplied), tuple, 7)])
        live.httpsPort = 4810
        tuple.refreshRoutePortVersions()
        assertNull(recentReplies[pollKeyFor(ComputerDetails(supplied), tuple, 7)])
        assertEquals(0, supplied.knownRoutes().single().httpsPort)
    }

    @Test fun backgroundPollAndCacheReplayKeepNewerPortsWithoutDiscardingOtherResults() {
        val primary = RouteEndpoint("home.example", 4800)
        val secondary = RouteEndpoint("vpn.example", 4900)
        val expected = mapOf(primary to 4801, secondary to 0)
        val live = ComputerDetails().apply {
            activeAddress = primary.asTuple()
            httpsPort = 4801
            recordRoute(HostRoute(secondary))
        }
        val reply = ComputerDetails().apply {
            state = ComputerDetails.State.ONLINE
            runningGameId = 7
            activeAddress = primary.asTuple()
            httpsPort = 4810
            serverInfoTrustedByCert = true
            pairStateTrusted = true
            recordRoute(HostRoute(primary, httpsPort = 4810))
            recordRoute(HostRoute(secondary, httpsPort = 4910))
        }

        live.httpsPort = 4830
        val delayed = reply.withCurrentPollPorts(expected, live, emptyMap())
        assertEquals(4830, delayed.httpsPort)
        assertEquals(4830, delayed.savedRoutes.first { it.endpoint == primary }.httpsPort)
        assertFalse(delayed.serverInfoTrustedByCert)
        assertEquals(4910, delayed.savedRoutes.first { it.endpoint == secondary }.httpsPort)
        assertEquals(ComputerDetails.State.ONLINE, delayed.state)
        assertEquals(7, delayed.runningGameId)

        live.recordRoute(HostRoute(secondary, httpsPort = 4950))
        val replay = reply.withCurrentPollPorts(expected, live, emptyMap())
        assertEquals(4950, replay.savedRoutes.first { it.endpoint == secondary }.httpsPort)
        assertEquals(4810, reply.httpsPort)
        assertTrue(reply.serverInfoTrustedByCert)
        assertEquals(4910, reply.savedRoutes.first { it.endpoint == secondary }.httpsPort)
    }

    @Test fun probeResultsRemainUsableOnlyUntilAnotherPortSupersedesThem() {
        for (initialPort in listOf(0, 4801)) {
            val route = HostRoute(RouteEndpoint("office.example", 4800), httpsPort = initialPort)
            val host = ComputerDetails().apply { uuid = "office"; recordRoute(route) }
            val reply = ComputerDetails().apply { uuid = host.uuid; httpsPort = 4802 }
            val success = verifiedRouteResult(host, route, reply, 10)
            val failure = verifiedRouteResult(host, route, null, null)
            assertTrue(success.isCurrentFor(host)) // The optional port cache hasn't been written.
            assertTrue(failure.isCurrentFor(host))
            host.recordRoute(route.copy(httpsPort = 4802))
            assertTrue(success.isCurrentFor(host))
            assertFalse(failure.isCurrentFor(host))
            host.recordRoute(route.copy(httpsPort = 4803))
            assertFalse(success.isCurrentFor(host))
            host.savedRoutes = emptyList()
            assertFalse(success.isCurrentFor(host))
        }
    }

    @Test fun pairResponsesFromAnOldPortCannotOverrideTheLivePortOrClearPairing() {
        val endpoint = RouteEndpoint("desk.example", 4800)
        val live = ComputerDetails().apply { activeAddress = endpoint.asTuple() }
        val tuple = PollingTuple(live, null)
        val fromUnknownPort = RouteInspection(tuple, ComputerDetails(live), 1, 0)
        val fromOneTimePort = RoutePortChange(endpoint, 4810, 4810)
        val discovery = RoutePortChange(endpoint, 0, 4810)
        assertTrue(fromUnknownPort.acceptsPairResponse(fromOneTimePort))
        live.httpsPort = 4810
        assertTrue(fromUnknownPort.acceptsPairResponse(discovery))
        val startedOn4810 = RouteInspection(tuple, ComputerDetails(live), 1, 0)
        live.httpsPort = 4830
        assertFalse(fromUnknownPort.acceptsPairResponse(discovery))
        assertFalse(startedOn4810.acceptsPairResponse(fromOneTimePort))
        val detachedSession = RouteInspection(tuple, ComputerDetails(live), 1, 0)
        assertFalse(detachedSession.acceptsPairResponse(fromOneTimePort))
        assertTrue(detachedSession.acceptsPairResponse(RoutePortChange(endpoint, 4830, 4830)))
    }

    @Test fun staleLanAddressesAreOnlySkippedForAutomaticOffLanProbes() {
        val old = HostRoute(RouteEndpoint("192.168.20.5", 47989), sources = setOf(RouteSource.LOCAL, RouteSource.MDNS))
        val current = RouteEndpoint("192.168.20.9", 47989)
        for (network in listOf(NetworkDiagnostics.NetworkType.WAN, NetworkDiagnostics.NetworkType.MOBILE)) {
            assertFalse(old.allowsBackgroundProbe(network, current, null))
            assertTrue(old.allowsBackgroundProbe(network, old.endpoint, null))
            assertTrue(old.allowsBackgroundProbe(network, current, old.endpoint))
            assertTrue(old.copy(sources = setOf(RouteSource.MANUAL)).allowsBackgroundProbe(network, current, null))
        }
        assertTrue(old.allowsBackgroundProbe(NetworkDiagnostics.NetworkType.LAN, current, null))
        assertTrue(old.allowsBackgroundProbe(NetworkDiagnostics.NetworkType.VPN, current, null))
    }

    @Test
    fun selectedIpv6AppListStopsWhenIpv6IsDisabledBetweenPolls() {
        val host = ComputerDetails().apply {
            serverCert = HeldCertificate.Builder().build().certificate
            state = ComputerDetails.State.OFFLINE
        }
        val ipv6 = HostRoute(RouteEndpoint("2001:db8::1", 47989))
        val ipv4 = HostRoute(RouteEndpoint("192.168.1.2", 47989))
        assertTrue(canPollAppList(host, ipv6))
        host.ipv6Disabled = true
        assertFalse(canPollAppList(host, ipv6))
        assertTrue(canPollAppList(host, ipv4))
    }

    @Test
    fun coldPairedHostUsesOnlyAuthenticatedMatchingReplyAndKeepsItsActiveRoute() {
        val first = HostRoute(RouteEndpoint("10.0.0.1", 47989), httpsPort = 47984)
        val second = HostRoute(RouteEndpoint("host.example", 55000), httpsPort = 55001)
        val host = ComputerDetails().apply {
            uuid = "pc"
            activeAddress = first.endpoint.asTuple()
            httpsPort = first.httpsPort
            preferredRoute = second.endpoint
            serverCert = HeldCertificate.Builder().build().certificate
        }
        val reply = ComputerDetails().apply {
            uuid = "pc"
            state = ComputerDetails.State.ONLINE
            pairState = PairingManager.PairState.PAIRED
            pairStateTrusted = true
            serverInfoTrustedByCert = true
            httpsPort = 55005
            runningGameId = 81
        }
        val result = verifiedRouteResult(host, second, reply, 13)
        assertTrue(result.reachable)
        assertEquals(55005, result.route.httpsPort)
        val session = result.computer!!
        assertEquals(second.endpoint.asTuple(), session.activeAddress)
        assertEquals(55005, session.httpsPort)
        assertEquals(81, session.runningGameId)
        assertEquals(host.serverCert, session.serverCert)
        assertEquals(first.endpoint.asTuple(), host.activeAddress)
        assertEquals(first.httpsPort, host.httpsPort)
        assertEquals(ComputerDetails.State.UNKNOWN, host.state)
        assertTrue(canPollAppList(host, second))
        assertFalse(canPollAppList(host, null))
        host.state = ComputerDetails.State.OFFLINE
        assertTrue(canPollAppList(host, second))

        reply.uuid = "another-pc"
        assertNull(verifiedRouteResult(host, second, reply, 12).computer)
        reply.uuid = host.uuid
        reply.serverInfoTrustedByCert = false
        assertFalse(verifiedRouteResult(host, second, reply, 12).reachable)
        reply.pairState = PairingManager.PairState.NOT_PAIRED
        assertNull(verifiedRouteResult(host, second, reply, 12).computer)
        assertFalse(verifiedRouteResult(host, second, null, null).reachable)
        host.pairState = PairingManager.PairState.NOT_PAIRED
        host.pairStateTrusted = true
        assertFalse(canPollAppList(host, second))
        host.serverCert = null
        assertFalse(canPollAppList(host, second))
    }

    @Test
    fun rePairingAcceptsOnlyTheSameHostAndAnAuthenticatedPairState() {
        val route = HostRoute(RouteEndpoint("desk.local", 47989), httpsPort = 47984)
        val host = ComputerDetails().apply {
            uuid = "pc"
            serverCert = HeldCertificate.Builder().build().certificate
            activeAddress = route.endpoint.asTuple()
            state = ComputerDetails.State.ONLINE
        }
        val reply = ComputerDetails(host).apply {
            preferredRoute = route.endpoint
            pairState = PairingManager.PairState.NOT_PAIRED
            pairStateTrusted = true
        }
        for (verifiedServerInfo in listOf(false, true)) {
            reply.serverInfoTrustedByCert = verifiedServerInfo
            val session = verifiedRouteResult(host, route, reply, 1, forPairing = true).computer!!
            assertEquals(PairingManager.PairState.NOT_PAIRED, session.pairState)
            assertEquals(host.serverCert, session.serverCert)
            assertNull(verifiedRouteResult(host, route, reply, 1).computer)
        }
        reply.uuid = "other"
        assertNull(verifiedRouteResult(host, route, reply, 1, forPairing = true).computer)
        reply.uuid = host.uuid
        reply.serverInfoTrustedByCert = false
        reply.pairStateTrusted = false
        assertNull(verifiedRouteResult(host, route, reply, 1, forPairing = true).computer)
        assertNull(verifiedRouteResult(host, route, null, 1, forPairing = true).computer)
        assertNull(host.hotAutomaticRoute(forPairing = true))
        host.pairStateTrusted = true
        host.pairState = PairingManager.PairState.NOT_PAIRED
        assertEquals(route.endpoint, host.hotAutomaticRoute(forPairing = true)?.endpoint)
        assertNull(host.hotAutomaticRoute())
    }

    @Test
    fun verifyingAnotherPortPreservesTheAutomaticEndpointsOwnTrustAndMetadata() {
        val host = ComputerDetails().apply {
            serverCert = HeldCertificate.Builder().build().certificate
            activeAddress = ComputerDetails.AddressTuple("DESK.EXAMPLE", 47989)
            httpsPort = 47984
        }
        val other = ComputerDetails(host).apply {
            state = ComputerDetails.State.ONLINE
            activeAddress = RouteEndpoint("desk.example", 55000).asTuple()
            httpsPort = 55001
            pairState = PairingManager.PairState.PAIRED
            pairStateTrusted = true
            serverInfoTrustedByCert = true
            runningGameId = 7
        }
        applyVerifiedPairState(host, other)
        assertEquals(PairingManager.PairState.PAIRED, host.pairState)
        assertFalse(host.pairStateTrusted)
        assertFalse(host.serverInfoTrustedByCert)
        assertEquals(47984, host.httpsPort)
        assertEquals(0, host.runningGameId)

        val same = ComputerDetails(other).apply {
            activeAddress = RouteEndpoint("desk.example", 47989).asTuple()
            httpsPort = 49000
        }
        applyVerifiedPairState(host, same)
        assertTrue(host.hasTrustedRouteState(forPairing = false))
        assertEquals(49000, host.httpsPort)
        assertEquals(7, host.runningGameId)

        applyVerifiedPairState(host, other)
        assertTrue(host.hasTrustedRouteState(forPairing = false))
        assertEquals(49000, host.httpsPort)
    }

    @Test
    fun routeInspectionRejectsResponsesAcrossUnpairReaddAndNetworkChange() {
        val originalCert = HeldCertificate.Builder().build().certificate
        val host = ComputerDetails().apply {
            uuid = "pc"
            serverCert = originalCert
        }
        val tuple = PollingTuple(host, null)
        val request = RouteInspection(tuple, ComputerDetails(host), 7, tuple.pairStateEpoch)
        val currentHosts = listOf(tuple)
        assertTrue(request.isCurrentIn(currentHosts, 7))

        host.serverCert = null
        assertFalse(request.isCurrentIn(currentHosts, 7))
        host.serverCert = originalCert
        assertFalse(request.isCurrentIn(listOf(PollingTuple(host, null)), 7))
        assertFalse(request.isCurrentIn(currentHosts, 8))
        tuple.pairStateEpoch++
        assertFalse(request.isCurrentIn(currentHosts, 7))
    }

    @Test
    fun delayedPollCannotReplaceANewLabelOrAnUnverifiedSecondaryPort() {
        val endpoint = RouteEndpoint("host.example", 4800)
        val started = HostRoute(endpoint, label = "Old name", httpsPort = 4810)
        val edited = started.copy(label = "VPN", httpsPort = 4830)
        val host = ComputerDetails().apply { recordRoute(edited) }
        val reply = ComputerDetails().apply { httpsPort = 4820 }
        host.recordRoute(started.pollObservation(reply, pinned = true))
        assertEquals(edited, host.savedRoutes.single())
        reply.pairStateTrusted = true
        host.recordRoute(started.pollObservation(reply, pinned = true))
        assertEquals("VPN", host.savedRoutes.single().label)
        assertEquals(4820, host.savedRoutes.single().httpsPort)
    }

    @Test
    fun networkHostAndPortHaveIndependentHealth() {
        val first = RouteHealthKey(1, "pc", RouteEndpoint("example.local", 47989))
        assertNotEquals(first, first.copy(networkGeneration = 2))
        assertNotEquals(first, first.copy(hostUuid = "another"))
        assertNotEquals(first, first.copy(endpoint = RouteEndpoint("example.local", 49000)))
    }

    @Test(timeout = 5000)
    fun cancellingFastPollDoesNotCancelThePickerWaitingForTheSameEndpoint() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val probes = HostRouteProbe<String, Int>(scope, 1)
            val started = CompletableDeferred<Unit>()
            val reply = CompletableDeferred<Int>()
            val reads = AtomicInteger()
            val fast = async(start = CoroutineStart.UNDISPATCHED) {
                probes.request("host:48000") {
                    reads.incrementAndGet()
                    started.complete(Unit)
                    reply.await()
                }
            }
            started.await()
            val picker = async(start = CoroutineStart.UNDISPATCHED) {
                probes.request("host:48000") { error("duplicate probe") }
            }
            fast.cancelAndJoin()
            reply.complete(48003)
            assertEquals(48003, picker.await())
            assertEquals(1, reads.get())
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 5000)
    fun lastSubscriberCancelsBlockedIoAndReleasesTheSlotForAnotherPort() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val probes = HostRouteProbe<String, Int>(scope, 1)
            val entered = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                probes.request("host:47989") {
                    try {
                        entered.complete(Unit)
                        awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
            }
            entered.await()
            val next = async(start = CoroutineStart.UNDISPATCHED) { probes.request("host:48000") { 7 } }
            assertFalse(next.isCompleted)
            first.cancelAndJoin()
            cancelled.await()
            assertEquals(7, next.await())
            assertEquals(9, probes.request("host:47989") { 9 })
        } finally {
            scope.cancel()
        }
    }
}
