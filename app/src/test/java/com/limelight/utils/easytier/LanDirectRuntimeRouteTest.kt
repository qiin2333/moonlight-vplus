package com.limelight.utils.easytier

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
}
