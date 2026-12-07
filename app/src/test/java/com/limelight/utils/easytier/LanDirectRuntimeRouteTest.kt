package com.limelight.utils.easytier

import com.limelight.nvstream.http.ComputerDetails
import kotlinx.coroutines.runBlocking
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanDirectRuntimeRouteTest {
    private val target = "10.4.2.1"
    private val targetInteger = (10L shl 24) or (4L shl 16) or (2L shl 8) or 1L

    private fun route(ip: Long, peer: Long, next: Long): JSONObject = JSONObject()
        .put("ipv4_addr", JSONObject().put("address", JSONObject().put("addr", ip)))
        .put("peer_id", peer).put("next_hop_peer_id", next)

    @Test
    fun matchingTargetWithDifferentNextHopIsNotDirect() {
        val input = JSONObject().put("routes", JSONArray().put(route(targetInteger, 17, 18)))
        assertEquals(LanDirectRuntime.RouteObservation(false, true, false), LanDirectRuntime.observeRoute(input, target))
    }

    @Test
    fun directRequiresBothTheExpectedAddressAndSamePositiveNextHop() {
        val routes = JSONArray().put(route(targetInteger + 1, 19, 19)).put(route(targetInteger, 0, 0))
        assertEquals(LanDirectRuntime.RouteObservation(false, false, false),
            LanDirectRuntime.observeRoute(JSONObject().put("routes", routes), target))
        routes.put(route(targetInteger, 20, 20))
        assertEquals(LanDirectRuntime.RouteObservation(false, true, true),
            LanDirectRuntime.observeRoute(JSONObject().put("routes", routes), target))
    }

    @Test
    fun openPeerIsOnlyAProgressSignalAndDoesNotCreateARoute() {
        val peer = JSONObject().put("conns", JSONArray().put(JSONObject().put("is_closed", false)))
        val input = JSONObject().put("peers", JSONArray().put(peer))
        assertEquals(LanDirectRuntime.RouteObservation(true, false, false), LanDirectRuntime.observeRoute(input, target))
    }

    @Test
    fun retiringAPairingPreventsPendingPublicationEvenWithoutAnActiveInstance() = runBlocking {
        val certificate = HeldCertificate.Builder().build().certificate
        val host = ComputerDetails().apply {
            uuid = "retired-host"
            serverCert = certificate
        }
        val other = ComputerDetails().apply {
            uuid = "other-host"
            serverCert = certificate
        }
        val pending = requireNotNull(LanDirectRuntime.beginOpen(host))
        val otherPending = requireNotNull(LanDirectRuntime.beginOpen(other))
        try {
            LanDirectRuntime.retire("retired-host", certificate, this)
            assertTrue(pending.retired)
            assertNull(LanDirectRuntime.publishIfCurrent(pending) { "stale" })
            assertEquals("other", LanDirectRuntime.publishIfCurrent(otherPending) { "other" })
        } finally {
            LanDirectRuntime.endOpen(pending)
            LanDirectRuntime.endOpen(otherPending)
        }
        assertNull(LanDirectRuntime.publishIfCurrent(otherPending) { "released" })
    }

    @Test
    fun openingAHostPreemptsABackgroundProbeAndBlocksNewProbes() {
        val host = ComputerDetails().apply {
            uuid = "host"
            serverCert = HeldCertificate.Builder().build().certificate
        }
        val probe = requireNotNull(LanDirectRuntime.beginOpen(host, preflight = true))
        val open = requireNotNull(LanDirectRuntime.beginOpen(host))
        try {
            assertTrue(probe.retired)
            assertNull(LanDirectRuntime.publishIfCurrent(probe) { "probe result" })
            assertNull(LanDirectRuntime.beginOpen(host, preflight = true))
            assertEquals("opened", LanDirectRuntime.publishIfCurrent(open) { "opened" })
        } finally {
            LanDirectRuntime.endOpen(probe)
            LanDirectRuntime.endOpen(open)
        }
    }
}
