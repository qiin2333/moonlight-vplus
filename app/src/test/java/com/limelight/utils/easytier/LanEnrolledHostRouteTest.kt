package com.limelight.utils.easytier

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.PairingManager.PairState
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanEnrolledHostRouteTest {
    @Test
    fun onlyAnInvitationMayStartRegistrationWithoutAnActiveGrant() {
        assertEquals(false, LanEnrollmentClient.mayRegister(invited = false, hasGrant = false))
        assertEquals(true, LanEnrollmentClient.mayRegister(invited = false, hasGrant = true))
        assertEquals(true, LanEnrollmentClient.mayRegister(invited = true, hasGrant = false))
        assertEquals(true, LanEnrollmentClient.mayRegister(invited = true, hasGrant = true))
    }

    @Test
    fun remoteAutomaticOpenReusesThePinnedOnlineEndpoint() {
        val endpoint = RouteEndpoint("desk.example", 48989)
        val host = ComputerDetails().apply {
            state = ComputerDetails.State.ONLINE
            activeAddress = endpoint.asTuple()
            httpsPort = 48984
            serverCert = HeldCertificate.Builder().build().certificate
            pairState = PairState.PAIRED
            pairStateTrusted = true
            serverInfoTrustedByCert = true
        }
        val remote = LanEnrolledHostRoute.Result.Remote

        assertEquals(endpoint, LanEnrolledHostRoute.reusePolledRoute(remote, host)?.endpoint)
        assertEquals(48984, LanEnrolledHostRoute.reusePolledRoute(remote, host)?.httpsPort)

        host.preferredRoute = endpoint
        assertNull(LanEnrolledHostRoute.reusePolledRoute(remote, host))
        host.preferredRoute = null
        // Clearing a failed preference does not invalidate the earlier ONLINE result.
        assertNull(LanEnrolledHostRoute.reusePolledRoute(remote, host, refresh = true))
        host.state = ComputerDetails.State.UNKNOWN
        assertNull(LanEnrolledHostRoute.reusePolledRoute(remote, host))
        host.state = ComputerDetails.State.ONLINE
        host.serverInfoTrustedByCert = false
        assertNull(LanEnrolledHostRoute.reusePolledRoute(remote, host))
        host.serverInfoTrustedByCert = true
        val loopback = RouteEndpoint(LanDirectConfig.LOOPBACK, 48989)
        host.activeAddress = loopback.asTuple()
        assertNull(LanEnrolledHostRoute.reusePolledRoute(remote, host))
        host.manualAddress = loopback.asTuple()
        assertEquals(loopback, LanEnrolledHostRoute.reusePolledRoute(remote, host)?.endpoint)
    }

    @Test
    fun coldIpv6CandidateRespectsTheHostPreference() {
        val host = ComputerDetails().apply { ipv6Address = ComputerDetails.AddressTuple("fd12::2", 47989) }
        assertEquals(host.ipv6Address, LanEnrolledHostRoute.candidates(host, 47989).single().endpoint.asTuple())
        host.ipv6Disabled = true
        assertEquals(emptyList<HostRoute>(), LanEnrolledHostRoute.candidates(host, 47989))
    }

    @Test
    fun offlineHostCanReturnToItsLanAfterRemoteStreaming() {
        val host = ComputerDetails().apply {
            state = ComputerDetails.State.OFFLINE
            activeAddress = ComputerDetails.AddressTuple(LanDirectConfig.LOOPBACK, 51000)
            httpsPort = 50995
            localAddress = ComputerDetails.AddressTuple("192.168.18.101", 51000)
        }

        val route = LanEnrolledHostRoute.candidates(host, 51000).single()
        assertEquals(host.localAddress, route.endpoint.asTuple())
        assertEquals(50995, route.httpsPort)
        assertEquals(host.localAddress, host.forRoute(route).activeAddress)
    }

    @Test
    fun explicitCandidateKeepsItsOwnHttpsPortAndPrecedesAutomaticChoice() {
        val explicit = RouteEndpoint("192.168.18.102", 52000)
        val local = RouteEndpoint("192.168.18.101", 51000)
        val host = ComputerDetails().apply {
            preferredRoute = explicit
            savedRoutes = listOf(HostRoute(explicit, httpsPort = 52340))
            activeAddress = local.asTuple()
            localAddress = local.asTuple()
            httpsPort = 51340
        }

        val candidates = LanEnrolledHostRoute.candidates(host, 51000)
        assertEquals(listOf(explicit, local), candidates.map(HostRoute::endpoint))
        assertEquals(listOf(52340, 51340), candidates.map(HostRoute::httpsPort))
    }

    @Test
    fun enrollmentPortIsOnlyUsedForAMatchingGameStreamBasePort() {
        val host = ComputerDetails().apply {
            localAddress = ComputerDetails.AddressTuple("192.168.18.101", 52000)
        }

        assertEquals(emptyList<HostRoute>(), LanEnrolledHostRoute.candidates(host, 51000))
    }

    @Test
    fun lanCanBeProbedWhenTheRemoteEnrollmentPortIsUnavailable() {
        val local = ComputerDetails.AddressTuple("192.168.18.101", 52000)
        val host = ComputerDetails().apply { localAddress = local }

        val route = LanEnrolledHostRoute.candidates(host, null).single()
        assertEquals(local, route.endpoint.asTuple())
        assertEquals(51995, route.httpsPort)
    }

    @Test
    fun aSavedLanEndpointSurvivesAnOldOverlayLocalIpObservation() {
        val local = HostRoute(RouteEndpoint("192.168.18.101", 47989), httpsPort = 47984,
            sources = setOf(RouteSource.MDNS))
        val host = ComputerDetails().apply {
            localAddress = ComputerDetails.AddressTuple("100.89.12.1", 47989)
            activeAddress = ComputerDetails.AddressTuple(LanDirectConfig.LOOPBACK, 47989)
            savedRoutes = listOf(local)
        }

        assertEquals(local, LanEnrolledHostRoute.candidates(host, 47989).last())
    }

    @Test
    fun savedLanRoutesRemainAvailableForPhysicalNetworkFiltering() {
        val localRoutes = (1..5).map { octet ->
            HostRoute(RouteEndpoint("192.168.19.$octet", 47989), httpsPort = 47984,
                sources = setOf(RouteSource.MDNS))
        }
        val host = ComputerDetails().apply { savedRoutes = localRoutes }

        assertEquals(localRoutes, LanEnrolledHostRoute.candidates(host, null))
    }

}
