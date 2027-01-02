package com.limelight.utils.easytier

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.PairingManager.PairState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanDirectRuntimeRouteTest {
    @Test
    fun failedEnrollmentCanRecoverWithoutChangingThePairedCertificates() {
        val cert = HeldCertificate.Builder().build().certificate
        val hosts = mapOf("ready" to cert, "missing" to cert, "locked" to cert)
        val partial = LanDirectPreflight.checkEnrollments(hosts) { id, _ ->
            if (id == "locked") throw java.io.IOException()
            id == "ready"
        }
        assertEquals(setOf("ready"), partial.enrolled.keys)
        assertNull(partial.checked)

        val recovered = LanDirectPreflight.checkEnrollments(hosts) { id, _ -> id != "missing" }
        assertEquals(setOf("ready", "locked"), recovered.enrolled.keys)
        assertEquals(hosts, recovered.checked)
    }

    @Test
    fun lateBackgroundHandshakeMayFinishWithoutExtendingForegroundTimeout() {
        val probe = newProbe()
        try {
            assertTrue(probe.canFinishVerification(20_500L))
            assertFalse(probe.canFinishVerification(22_000L))
            probe.foregroundWaiter = Any()
            assertTrue(probe.canFinishVerification(64_999L))
            assertFalse(probe.canFinishVerification(65_000L))
            probe.retired = true
            assertFalse(probe.canFinishVerification(1_000L))
        } finally {
            LanDirectRuntime.endOpen(probe)
        }
    }

    @Test
    fun aKnownNatTypeDoesNotImplyADirectConnection() {
        val stun = JSONObject().put("udp_nat_type", 0)
        val info = JSONObject().put("my_node_info", JSONObject().put("stun_info", stun))
        assertFalse(LanDirectRuntime.observeRoute(info, "10.4.2.1").udpNatKnown)
        stun.put("udp_nat_type", 3)
        val state = LanDirectRuntime.observeRoute(info, "10.4.2.1")
        assertTrue(state.udpNatKnown)
        assertFalse(state.directHostRoute)
    }

    @Test
    fun failedRoundsBackOffWithoutWaitingForAnotherNetworkChange() {
        assertEquals(listOf(5_000L, 20_000L, 60_000L, 60_000L),
            (0..3).map { LanDirectPreflight.retryDelayMs(it) })
    }

    @Test
    fun onlyForegroundDiscoveryWithoutProgressMayRestartWithinTheOriginalBudget() {
        val probe = newProbe()
        try {
            assertFalse(probe.shouldRestartDiscovery(20_000L, false, false))
            probe.foregroundWaiter = Any()
            assertFalse(probe.shouldRestartDiscovery(19_999L, false, false))
            assertTrue(probe.shouldRestartDiscovery(20_000L, false, false))
            assertFalse(probe.shouldRestartDiscovery(20_000L, true, false))
            assertFalse(probe.shouldRestartDiscovery(20_000L, false, true))
            assertFalse(probe.shouldRestartDiscovery(65_000L, false, false))
            probe.retired = true
            assertFalse(probe.shouldRestartDiscovery(20_000L, false, false))
        } finally {
            LanDirectRuntime.endOpen(probe)
        }
    }

    @Test
    fun lastSuccessfulHostMovesFirstWithoutAddingMissingHosts() {
        val cert = HeldCertificate.Builder().build().certificate
        val hosts = linkedMapOf("a" to cert, "b" to cert, "c" to cert)
        fun order(id: String?) = LanDirectPreflight.probeOrder(hosts, id).map { it.key }
        assertEquals(listOf("c", "a", "b"), order("c"))
        assertEquals(hosts.keys.toList(), order(null))
        assertEquals(hosts.keys.toList(), order("removed"))
    }

    @Test
    fun prioritizingATapDoesNotSendManualRetryFeedback() {
        val request = LanDirectPreflight.Retry("host", automatic = true)
        request.report(LanDirectPreflight.ManualResult.FAILED, null) { _, _ -> error("duplicate feedback") }
        assertTrue(request.handled)
    }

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
    fun openingAnotherHostPreemptsABackgroundProbeAndBlocksNewProbes() {
        val host = ComputerDetails().apply {
            uuid = "host"
            serverCert = HeldCertificate.Builder().build().certificate
        }
        val probe = requireNotNull(LanDirectRuntime.beginOpen(host, preflight = true))
        val open = requireNotNull(LanDirectRuntime.beginOpen(ComputerDetails(host).apply { uuid = "other" }))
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

    private fun newProbe(): LanDirectRuntime.OpenAttempt {
        val host = ComputerDetails().apply {
            uuid = "host"
            serverCert = HeldCertificate.Builder().build().certificate
            routeNetworkGeneration = 7
        }
        return requireNotNull(LanDirectRuntime.beginOpen(host, preflight = true))
    }

    @Test
    fun sameHostWaitsForTheOriginalProbeAndExtendsItsBudget() = runBlocking {
        val attempt = newProbe()
        try {
            val probe = LanDirectPreflight.PendingProbe(attempt, 1L)
            assertEquals(20_000L, attempt.timeoutMs)
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                probe.await(ComputerDetails(attempt.host), 1L) {}
            }
            assertFalse(waiter.isCompleted)
            assertEquals(65_000L, attempt.timeoutMs)
            assertTrue(attempt.hasRouteBudget(20_000L))
            assertFalse(attempt.failedForOtherWaiter)
            assertEquals("verified", LanDirectRuntime.publishIfCurrent(attempt) { "verified" })
            probe.finish(true)
            assertEquals(true, waiter.await())
            assertFalse(attempt.retired)
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }

    @Test
    fun foregroundOwnsManualProbeFeedbackEvenAfterCollectorRestarts() = runBlocking {
        for (success in listOf(false, true)) {
            val attempt = newProbe()
            try {
                val retry = LanDirectPreflight.Retry(attempt.uuid)
                val probe = LanDirectPreflight.PendingProbe(attempt, null)
                val waiter = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, null) {} }
                val result = if (success) LanDirectPreflight.ManualResult.READY else LanDirectPreflight.ManualResult.FAILED
                retry.report(result, probe) { _, _ -> error("duplicate manual feedback") }
                probe.finish(success)
                assertEquals(success, waiter.await())
                probe.finishFeedback(consumed = true)
                probe.finishFeedback(consumed = false)
                assertTrue(retry.handled)
                retry.report(result, null) { _, _ -> error("consumed retry replayed") }
            } finally {
                LanDirectRuntime.endOpen(attempt)
            }
        }
    }

    @Test
    fun abandoningAfterCompletionReturnsFeedbackExactlyOnce() = runBlocking {
        val attempt = newProbe()
        try {
            val retry = LanDirectPreflight.Retry(attempt.uuid)
            val probe = LanDirectPreflight.PendingProbe(attempt, null)
            val messages = mutableListOf<String>()
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, null) {} }
            retry.report(LanDirectPreflight.ManualResult.READY, probe) { id, result -> messages += "$id/$result" }
            probe.finish(true)
            assertEquals(true, waiter.await())
            assertTrue(messages.isEmpty())
            repeat(2) { probe.finishFeedback(consumed = false) }
            retry.report(LanDirectPreflight.ManualResult.READY, null) { _, _ -> error("retry replayed") }
            assertEquals(listOf("host/READY"), messages)
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }

    @Test
    fun cancellingTheOpenerLeavesOneManualResult() = runBlocking {
        val attempt = newProbe()
        try {
            val probe = LanDirectPreflight.PendingProbe(attempt, null)
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, null) {} }
            waiter.cancelAndJoin()
            val retry = LanDirectPreflight.Retry(attempt.uuid)
            val messages = mutableListOf<String>()
            repeat(2) {
                retry.report(LanDirectPreflight.ManualResult.FAILED, probe) { id, result -> messages += "$id/$result" }
            }
            assertEquals(listOf("host/FAILED"), messages)
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }

    @Test
    fun foregroundTimeoutBelongsOnlyToTheWaiterThatSpentItsBudget() = runBlocking {
        for (retry in listOf(false, true)) {
            val attempt = newProbe()
            try {
                val probe = LanDirectPreflight.PendingProbe(attempt, 1L)
                fun joinProbe() = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, 1L) {} }
                val first = joinProbe()
                assertFalse(attempt.hasRouteBudget(65_000L))
                val current = if (retry) {
                    first.cancelAndJoin()
                    joinProbe()
                } else first
                probe.finish(false)
                if (retry) assertNull(current.await()) else assertEquals(false, current.await())
            } finally {
                LanDirectRuntime.endOpen(attempt)
            }
        }
    }

    @Test
    fun joiningAfterNativeStartFailureDoesNotInheritItDuringCleanup() = runBlocking {
        val attempt = newProbe()
        try {
            val probe = LanDirectPreflight.PendingProbe(attempt, 1L)
            attempt.recordFailure()
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, 1L) {} }
            attempt.recordFailure() // The worker returns after native cleanup.
            probe.finish(false)
            assertNull(waiter.await())
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }

    @Test
    fun joiningDuringBackgroundTimeoutCleanupDoesNotInheritFailure() = runBlocking {
        val attempt = newProbe()
        try {
            val probe = LanDirectPreflight.PendingProbe(attempt, 1L)
            assertFalse(attempt.hasRouteBudget(20_000L))
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, 1L) {} }
            assertFalse(waiter.isCompleted)
            probe.finish(false)
            assertNull(waiter.await())
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }

    @Test
    fun completedProbeDoesNotApplyToNewEnrollmentOrRetiredPairing() = runBlocking {
        val attempt = newProbe()
        try {
            val probe = LanDirectPreflight.PendingProbe(attempt, 1L)
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, 1L) {} }
            probe.finish(false)
            assertEquals(false, waiter.await())
            assertTrue(probe.matches(attempt.host, 1L))
            assertFalse(probe.matches(attempt.host, 2L))
            assertFalse(probe.matches(ComputerDetails(attempt.host).apply { pairState = PairState.NOT_PAIRED }, 1L))
            assertFalse(probe.matches(null, 1L))
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }

    @Test
    fun otherIdentityNetworkOrEnrollmentCannotJoin() = runBlocking {
        val attempt = newProbe()
        try {
            val probe = LanDirectPreflight.PendingProbe(attempt, 1L)
            val host = attempt.host
            for (changed in listOf(
                ComputerDetails(host).apply { uuid = "other" },
                ComputerDetails(host).apply { serverCert = HeldCertificate.Builder().build().certificate },
                ComputerDetails(host).apply { pairState = PairState.NOT_PAIRED },
                ComputerDetails(host).apply { routeNetworkGeneration++ }
            )) {
                assertNull(probe.await(changed, 1L) { error("unexpected wait") })
            }
            assertNull(probe.await(host, 2L) { error("replaced enrollment") })
            LanDirectRuntime.retire(attempt.uuid, attempt.certificate, this)
            assertNull(probe.await(host, 1L) { error("retired pairing") })
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }

    @Test
    fun interruptedProbeReleasesTheWaiterWithoutAResult() = runBlocking {
        val attempt = newProbe()
        try {
            val probe = LanDirectPreflight.PendingProbe(attempt, null)
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, null) {} }
            LanDirectRuntime.retire(attempt.uuid, attempt.certificate, this)
            probe.finish(null)
            assertNull(waiter.await())
            assertNull(LanDirectRuntime.publishIfCurrent(attempt) { "stale" })
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }

    @Test
    fun cancelledWaiterRestoresBudgetAndFailureDoesNotPublishSuccess() = runBlocking {
        val attempt = newProbe()
        try {
            val probe = LanDirectPreflight.PendingProbe(attempt, null)
            val first = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, null) {} }
            first.cancelAndJoin()
            assertEquals(20_000L, attempt.timeoutMs)
            val second = async(start = CoroutineStart.UNDISPATCHED) { probe.await(attempt.host, null) {} }
            probe.finish(false)
            assertEquals(false, second.await())
        } finally {
            LanDirectRuntime.endOpen(attempt)
        }
    }
}
