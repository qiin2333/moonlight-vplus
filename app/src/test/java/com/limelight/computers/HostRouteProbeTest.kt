package com.limelight.computers

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.PairingManager.PairState
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import com.limelight.utils.easytier.LanDirectConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

class HostRouteProbeTest {
    @Test fun directSelectionInvalidatesOldPollAndOnlyOwnsItsAppListEndpoint() {
        val live = hostAt(primary, 4810)
        val tuple = PollingTuple(live, null)
        val old = RouteInspection(tuple, ComputerDetails(live), 1, tuple.pairStateEpoch)
        val oldKey = pollKeyFor(live, tuple, 1)
        val endpoint = RouteEndpoint(LanDirectConfig.LOOPBACK, 47989)
        val selection = DirectSelection("warm", endpoint.asTuple())
        tuple.publishVerifiedDirect(selection, 100L)
        assertFalse(old.isCurrentIn(listOf(tuple), 1))
        assertNotEquals(oldKey.pairEpoch, tuple.pairStateEpoch)
        assertTrue(tuple.selectionForAppList(endpoint) === selection)
        assertNull(tuple.selectionForAppList(primary))
        assertEquals(47984, live.httpsPort)
        assertEquals(100L, tuple.lastSuccessfulPollMs)
    }

    @Test fun onlyTransportErrorsQualifyForAppListRecovery() {
        assertTrue(ConnectException().isAppListTransportFailure())
        assertTrue(IOException(SocketTimeoutException()).isAppListTransportFailure())
        assertFalse(IOException("Invalid app list").isAppListTransportFailure())
        val tlsError = SSLHandshakeException("Untrusted host").apply { initCause(EOFException()) }
        assertFalse(tlsError.isAppListTransportFailure())
        assertFalse(IOException(tlsError).isAppListTransportFailure())
        assertFalse(ProtocolException("invalid HTTP status line").isAppListTransportFailure())
        assertFalse(EOFException().isAppListTransportFailure())
    }

    @Test fun incompleteHttpResponsesQualifyForAppListRecovery() {
        assertTrue(IOException(EOFException()).isAppListTransportFailure())
        assertTrue(ProtocolException("unexpected end of stream").isAppListTransportFailure())
    }

    private val primary = RouteEndpoint("desk.example", 4800)
    private val secondary = RouteEndpoint("vpn.example", 4900)
    private val certificate by lazy { HeldCertificate.Builder().build().certificate }

    private fun hostAt(endpoint: RouteEndpoint, port: Int) = ComputerDetails().apply {
        uuid = "pc"
        activeAddress = endpoint.asTuple()
        httpsPort = port
    }

    private fun trustedReply(endpoint: RouteEndpoint, port: Int) = hostAt(endpoint, port).apply {
        state = ComputerDetails.State.ONLINE
        pairState = PairState.PAIRED
        serverInfoTrustedByCert = true
        pairStateTrusted = true
        runningGameId = 7
    }

    private fun PollingTuple.publishActivePort(port: Int) {
        computer.httpsPort = port
        refreshRoutePortVersions()
    }

    @Test fun publishingRouteEditsKeepsOnlyTheLiveDirectAddress() {
        val direct = RouteEndpoint(LanDirectConfig.LOOPBACK, 4800)
        val saved = hostAt(primary, 4810)
        val savedRoutes = saved.knownRoutes().associateBy(HostRoute::endpoint)
        val live = trustedReply(direct, 4795).apply {
            availableAddresses = arrayListOf(direct.asTuple(), primary.asTuple(), secondary.asTuple())
        }

        live.reconcileSavedRouteAddresses(saved, savedRoutes, direct.asTuple())
        assertEquals(direct.asTuple(), live.activeAddress)
        assertEquals(4795, live.httpsPort)
        assertEquals(listOf(direct.asTuple(), primary.asTuple()), live.availableAddresses)
        assertEquals(ComputerDetails.State.ONLINE, live.state)
        assertTrue(live.pairStateTrusted)

        live.reconcileSavedRouteAddresses(saved, savedRoutes, null)
        assertEquals(primary.asTuple(), live.activeAddress)
        assertEquals(4810, live.httpsPort)
        assertEquals(listOf(primary.asTuple()), live.availableAddresses)
        assertEquals(ComputerDetails.State.UNKNOWN, live.state)
        assertFalse(live.pairStateTrusted)
    }

    @Test fun delayedPollCannotUndoRediscoveryOrRestoreObsoleteProbeCandidates() {
        val live = hostAt(primary, 4810).apply {
            localAddress = activeAddress
            remoteAddress = RouteEndpoint("old.example", 4800).asTuple()
            ipv6Address = RouteEndpoint("2001:db8::1", 4800).asTuple()
            addAvailableAddress(activeAddress)
        }
        val tuple = PollingTuple(live, null)
        val pending = pollKeyFor(live, tuple, 1)
        val delayed = ComputerDetails(live).apply {
            runningGameId = 7
            pairState = PairState.PAIRED
            recordRoute(HostRoute(primary, sources = setOf(RouteSource.LOCAL)))
        }
        val newer = hostAt(secondary, 4910).apply {
            localAddress = activeAddress
            remoteAddress = RouteEndpoint("new.example", 4900).asTuple()
            ipv6Address = RouteEndpoint("2001:db8::2", 4900).asTuple()
            addAvailableAddress(activeAddress)
        }
        tuple.publishRediscovery(newer)
        assertTrue(pending.supersededByDiscovery)
        live.update(pending.reconcileReply(delayed, live))
        tuple.refreshRoutePortVersions()
        assertEquals(newer.localAddress, live.localAddress)
        assertEquals(newer.remoteAddress, live.remoteAddress)
        assertEquals(newer.ipv6Address, live.ipv6Address)
        assertEquals(newer.activeAddress, live.activeAddress)
        assertEquals(newer.httpsPort, live.httpsPort)
        assertEquals(newer.availableAddresses, live.availableAddresses)
        assertEquals(newer.knownRoutes(), live.knownRoutes())
        assertEquals(PairState.PAIRED, live.pairState)
        assertEquals(7, live.runningGameId)
        assertEquals(primary.asTuple(), delayed.activeAddress)
    }

    @Test fun delayedPollAndReplayPreserveTheLatestPortForEachEndpoint() {
        val live = hostAt(primary, 4810).apply { recordRoute(HostRoute(secondary)) }
        val tuple = PollingTuple(live, null)
        val initial = pollKeyFor(live, tuple, 1)
        val reply = trustedReply(primary, 4820).apply {
            recordRoute(HostRoute(primary, httpsPort = 4820))
            recordRoute(HostRoute(secondary, httpsPort = 4910))
        }

        tuple.publishActivePort(4830)
        val delayed = reply.withCurrentPollPorts(initial.expectedPorts, live, initial.portVersions)
        assertEquals(4830, delayed.httpsPort)
        assertEquals(4910, delayed.savedRoutes.single { it.endpoint == secondary }.httpsPort)
        assertFalse(delayed.serverInfoTrustedByCert)
        assertEquals(ComputerDetails.State.ONLINE, delayed.state)
        assertEquals(7, delayed.runningGameId)

        live.recordRoute(HostRoute(secondary, httpsPort = 4950))
        tuple.publishActivePort(4810)
        val replay = reply.withCurrentPollPorts(initial.expectedPorts, live, initial.portVersions)
        assertEquals(4810, replay.httpsPort)
        assertEquals(4810, replay.savedRoutes.single { it.endpoint == primary }.httpsPort)
        assertEquals(4950, replay.savedRoutes.single { it.endpoint == secondary }.httpsPort)
        assertFalse(replay.pairStateTrusted)

        val latest = pollKeyFor(live, tuple, 1)
        val fresh = reply.withCurrentPollPorts(latest.expectedPorts, live, latest.portVersions)
        assertEquals(4820, fresh.httpsPort)
        assertEquals(4910, fresh.savedRoutes.single { it.endpoint == secondary }.httpsPort)
        assertTrue(fresh.serverInfoTrustedByCert)
    }

    @Test fun rediscoveryCacheKeyTracksCanonicalPortEvenWhenAdvertisementHasNoPort() {
        val supplied = ComputerDetails().apply {
            uuid = "pc"
            manualAddress = primary.asTuple()
        }
        val tuple = PollingTuple(hostAt(primary, 4810), null)
        val initial = pollKeyFor(supplied, tuple, 1)
        tuple.publishActivePort(4810)
        assertEquals(initial, pollKeyFor(supplied, tuple, 1))
        tuple.publishActivePort(4830)
        assertNotEquals(initial, pollKeyFor(supplied, tuple, 1))
        tuple.publishActivePort(4810)
        assertNotEquals(initial, pollKeyFor(supplied, tuple, 1))
    }

    @Test fun probeResultsExpireWhenTheirEndpointChanges() {
        val route = HostRoute(primary)
        val host = ComputerDetails().apply {
            uuid = "pc"
            recordRoute(route)
        }
        val success = verifiedRouteResult(host, route, trustedReply(primary, 4810))
        val failure = verifiedRouteResult(host, route, null)
        assertTrue(success.isCurrentFor(host)) // A discovered port is usable before it is cached.
        assertTrue(failure.isCurrentFor(host))
        host.recordRoute(route.copy(httpsPort = 4810))
        assertTrue(success.isCurrentFor(host))
        assertFalse(failure.isCurrentFor(host))
        host.recordRoute(route.copy(httpsPort = 4830))
        assertFalse(success.isCurrentFor(host))
        host.savedRoutes = emptyList()
        assertFalse(success.isCurrentFor(host))
    }

    @Test fun changingNetworksInvalidatesBothProbeOutcomesEvenWithTheSameEndpointAndPort() {
        val route = HostRoute(primary, httpsPort = 4810)
        val request = hostAt(primary, 4810).apply { routeNetworkGeneration = 7 }
        val success = verifiedRouteResult(request, route, trustedReply(primary, 4820))
        val failure = verifiedRouteResult(request, route, null)
        val latest = ComputerDetails(request)
        assertTrue(success.isCurrentFor(latest)) // The optional cache write may leave 4810 in place.
        assertTrue(failure.isCurrentFor(latest))
        latest.routeNetworkGeneration++
        assertFalse(success.isCurrentFor(latest))
        assertFalse(failure.isCurrentFor(latest))
    }

    @Test fun pairResponsesRequireTheCurrentVersionOfTheContactedEndpoint() {
        val live = hostAt(primary, 0)
        val tuple = PollingTuple(live, null)
        fun inspect() = RouteInspection(tuple, ComputerDetails(live), 1, tuple.pairStateEpoch)
        val fromUnknown = inspect()
        val response = RoutePortChange(primary, 4810, 4810)
        assertTrue(fromUnknown.acceptsPairResponse(response)) // An uncached one-time session.
        tuple.publishActivePort(4810)
        assertFalse(fromUnknown.acceptsPairResponse(response))
        val from4810 = inspect()
        assertTrue(from4810.acceptsPairResponse(response))
        tuple.publishActivePort(4830)
        assertFalse(inspect().acceptsPairResponse(response))
        tuple.publishActivePort(4810)
        assertFalse(from4810.acceptsPairResponse(response))
    }

    @Test fun routeInspectionRejectsResponsesAcrossUnpairReaddAndNetworkChange() {
        val host = hostAt(primary, 4810).apply { serverCert = certificate }
        val tuple = PollingTuple(host, null)
        val request = RouteInspection(tuple, ComputerDetails(host), 7, tuple.pairStateEpoch)
        val current = listOf(tuple)
        assertTrue(request.isCurrentIn(current, 7))
        host.serverCert = null
        assertFalse(request.isCurrentIn(current, 7))
        host.serverCert = certificate
        assertFalse(request.isCurrentIn(listOf(PollingTuple(host, null)), 7))
        assertFalse(request.isCurrentIn(current, 8))
        tuple.pairStateEpoch++
        assertFalse(request.isCurrentIn(current, 7))
    }

    @Test fun authenticatedProbeCreatesAnAlternateSessionWithoutChangingTheColdHost() {
        val route = HostRoute(secondary, httpsPort = 4900)
        val host = hostAt(primary, 4810).apply {
            serverCert = certificate
            recordRoute(route)
        }
        val reply = trustedReply(secondary, 4910)
        val result = verifiedRouteResult(host, route, reply)
        val session = requireNotNull(result.computer)
        assertTrue(result.isCurrentFor(host)) // The saved endpoint can still have its previous nonzero port.
        assertEquals(4910, result.route.httpsPort)
        assertEquals(secondary.asTuple(), session.activeAddress)
        assertEquals(4910, session.httpsPort)
        assertEquals(7, session.runningGameId)
        assertEquals(certificate, session.serverCert)
        assertEquals(primary.asTuple(), host.activeAddress)
        assertEquals(4810, host.httpsPort)
        assertEquals(ComputerDetails.State.UNKNOWN, host.state)

        reply.serverInfoTrustedByCert = false
        assertFalse(verifiedRouteResult(host, route, reply).reachable)
    }

    @Test fun routeSelectionIgnoresAReachableResultAfterItsRouteIsRemoved() {
        val primaryRoute = HostRoute(primary, httpsPort = 4810)
        val backupRoute = HostRoute(secondary, httpsPort = 4910)
        val host = hostAt(primary, 4810).apply {
            serverCert = certificate
            recordRoute(backupRoute)
        }
        val backup = verifiedRouteResult(host, backupRoute, trustedReply(secondary, 4910))
        val active = verifiedRouteResult(host, primaryRoute, trustedReply(primary, 4810))

        assertEquals(listOf(active, backup), listOf(backup, active).currentReachableRoutes(host))
        host.savedRoutes = emptyList()
        assertEquals(listOf(active), listOf(backup, active).currentReachableRoutes(host))
        assertTrue(listOf(backup).currentReachableRoutes(host).isEmpty())
    }

    @Test fun rePairingAcceptsOnlyTheSameHostAndAnAuthenticatedPairState() {
        val host = hostAt(primary, 4810).apply {
            serverCert = certificate
            state = ComputerDetails.State.ONLINE
        }
        val route = HostRoute(primary)
        val reply = trustedReply(primary, 4810).apply { pairState = PairState.NOT_PAIRED }
        for (verifiedServerInfo in listOf(false, true)) {
            reply.serverInfoTrustedByCert = verifiedServerInfo
            val session = verifiedRouteResult(host, route, reply, forPairing = true).computer
            assertEquals(PairState.NOT_PAIRED, session?.pairState)
            assertEquals(certificate, session?.serverCert)
            assertFalse(verifiedRouteResult(host, route, reply).reachable)
        }
        reply.uuid = "other"
        assertFalse(verifiedRouteResult(host, route, reply, forPairing = true).reachable)
        reply.uuid = host.uuid
        reply.pairStateTrusted = false
        assertFalse(verifiedRouteResult(host, route, reply, forPairing = true).reachable)

        assertNull(host.hotAutomaticRoute(forPairing = true))
        host.pairStateTrusted = true
        host.pairState = PairState.NOT_PAIRED
        assertEquals(primary, host.hotAutomaticRoute(forPairing = true)?.endpoint)
        assertNull(host.hotAutomaticRoute())
    }

    @Test fun verifyingAnotherEndpointCannotReplaceAutomaticEndpointTrustOrMetadata() {
        val host = hostAt(primary, 4810).apply { serverCert = certificate }
        val other = trustedReply(RouteEndpoint(primary.host, 55000), 55001)
        applyVerifiedPairState(host, other)
        assertEquals(PairState.PAIRED, host.pairState)
        assertFalse(host.pairStateTrusted)
        assertFalse(host.serverInfoTrustedByCert)
        assertEquals(4810, host.httpsPort)
        assertEquals(0, host.runningGameId)

        applyVerifiedPairState(host, trustedReply(primary, 4820))
        assertTrue(host.hasTrustedRouteState(forPairing = false))
        assertEquals(4820, host.httpsPort)
        assertEquals(7, host.runningGameId)
        applyVerifiedPairState(host, other)
        assertTrue(host.hasTrustedRouteState(forPairing = false))
        assertEquals(4820, host.httpsPort)
    }

    @Test fun selectedAppListRouteRequiresPairingAndRespectsIpv6SettingsWhileOffline() {
        val host = hostAt(primary, 4810).apply { serverCert = certificate }
        val ipv6 = HostRoute(RouteEndpoint("2001:db8::1", 47989))
        val ipv4 = HostRoute(primary)
        assertTrue(canPollAppList(host, ipv6))
        assertFalse(canPollAppList(host, null))
        host.state = ComputerDetails.State.OFFLINE
        assertTrue(canPollAppList(host, ipv6))
        host.ipv6Disabled = true
        assertFalse(canPollAppList(host, ipv6))
        assertTrue(canPollAppList(host, ipv4))
        host.pairState = PairState.NOT_PAIRED
        host.pairStateTrusted = true
        assertFalse(canPollAppList(host, ipv4))
        host.activeAddress = RouteEndpoint("127.0.0.3", 47989).asTuple()
        assertTrue(canPollAppList(host, ipv4))
        host.pairStateTrusted = false
        host.serverCert = null
        assertFalse(canPollAppList(host, ipv4))
    }

    @Test fun untrustedPollObservationPreservesTheEditedLabelAndCachedPort() {
        val started = HostRoute(primary, label = "Old name", httpsPort = 4810)
        val edited = started.copy(label = "VPN", httpsPort = 4830)
        val host = ComputerDetails().apply { recordRoute(edited) }
        val reply = hostAt(primary, 4820)
        host.recordRoute(started.pollObservation(reply, pinned = true))
        assertEquals(edited, host.savedRoutes.single())
        reply.pairStateTrusted = true
        host.recordRoute(started.pollObservation(reply, pinned = true))
        assertEquals(edited.copy(httpsPort = 4820), host.savedRoutes.single())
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

    @Test(timeout = 5000)
    fun cancellingFastPollDoesNotCancelThePickerWaitingForTheSameEndpoint() = runBlocking {
        val probes = HostRouteProbe<String, Int>(this, 1)
        val started = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Int>()
        val fast = async {
            probes.request("primary") {
                started.complete(Unit)
                reply.await()
            }
        }
        started.await()
        val picker = async(start = CoroutineStart.UNDISPATCHED) {
            probes.request("primary") { error("duplicate probe") }
        }
        fast.cancelAndJoin()
        reply.complete(4810)
        assertEquals(4810, picker.await())
    }

    @Test(timeout = 5000)
    fun lastSubscriberCancelsBlockedIoAndReleasesTheSlotForAnotherPort() = runBlocking {
        val probes = HostRouteProbe<String, Int>(this, 1)
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val first = async {
            probes.request("primary") {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        }
        started.await()
        val nextStarted = CompletableDeferred<Unit>()
        val next = async(start = CoroutineStart.UNDISPATCHED) {
            probes.request("secondary") {
                nextStarted.complete(Unit)
                7
            }
        }
        yield()
        assertFalse(nextStarted.isCompleted)
        first.cancelAndJoin()
        cancelled.await()
        assertEquals(7, next.await())
        assertEquals(9, probes.request("primary") { 9 })
    }
}
