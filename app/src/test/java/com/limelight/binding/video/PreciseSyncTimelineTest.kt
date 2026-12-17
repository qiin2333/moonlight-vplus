package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreciseSyncTimelineTest {
    private val period = 8_333_333L
    private val start = 1_000_000_000L
    private val planner = PreciseSyncTimeline(60)

    private fun times(now: Long, step: Long = period) = LongArray(14) {
        now + (it / 2 + 1) * step - if (it % 2 == 0) 5_000_000L else 0L
    }

    // The host plan is three refreshes ahead of start, just outside the 40 ms window.
    private fun submitEarlyFallback() {
        val slot = planner.choose(times(start - 2 * period), period, start + 1_000_000L,
            0L, true, start - 17_000_000L) { it }
        assertEquals(start, slot)
        planner.submitted(slot, 0L)
    }

    @Test fun fallbackRecoveryBridgesFourRefreshesThenRejoinsHostGrid() {
        submitEarlyFallback()
        val bridge = planner.choose(times(start), period, start + 18_000_000L,
            16_667L, true, start + 2_000_000L) { it }
        assertEquals(start + 4 * period, bridge)
        planner.submitted(bridge, 16_667L)
        val next = planner.choose(times(start), period, start + 34_000_000L,
            33_333L, true, start + 18_000_000L) { it }
        assertEquals(start + 7 * period, next)
    }

    @Test fun recoverySkipsExpiredCandidatesAndKeepsFeasibleHostSlot() {
        submitEarlyFallback()
        val late = times(start).also { for (i in 0..6 step 2) it[i] = start }
        val next = planner.choose(late, period, start + 18_000_000L,
            16_667L, true, start + 2_000_000L) { it }
        assertEquals(start + 5 * period, next)
    }

    @Test fun sourceGapDoesNotTriggerRecovery() {
        submitEarlyFallback()
        val next = planner.choose(times(start), period, start + 18_000_000L,
            33_333L, true, start + 2_000_000L) { it }
        assertEquals(start + 5 * period, next)
    }

    @Test fun rejectStaleAndUnsupportedTimelines() {
        assertEquals(period, PreciseSyncTimeline.periodNs(times(start), start))
        for (data in listOf(longArrayOf(), longArrayOf(1, 2), times(start, 16_666_667L),
            times(start, 11_111_111L), times(start - 12 * period), times(start + 12 * period))) {
            assertEquals(0L, PreciseSyncTimeline.periodNs(data, start))
        }
    }

    private fun replay(fps: Int, step: Int): List<Long> {
        val policy = PreciseSyncTimeline(fps)
        val slots = mutableListOf<Long>()
        for (i in 0 until 120 step step) {
            val now = start + i * period
            val pts = i * period / 1000
            var submit = now
            val slot = policy.choose(times(now), period, now, pts, true, now) {
                assertTrue(it <= now + 8_000_000L)
                submit = it
                it
            }
            if (slot > 0) {
                assertTrue(slot <= submit + 40_000_000L)
                slots.add(slot)
                policy.submitted(slot, pts)
            } else {
                assertEquals(PreciseSyncTimeline.DROP, slot)
            }
        }
        return slots
    }

    @Test fun normal60KeepsEverySourceFrame() {
        val slots = replay(60, 2)
        assertEquals(60, slots.size)
        assertTrue(slots.zipWithNext().all { (a, b) -> b - a == 2 * period })
    }

    @Test fun native120NeverEngagesSampler() {
        val slots = replay(120, 1)
        assertEquals(120, slots.size)
        assertTrue(slots.zipWithNext().all { (a, b) -> b - a == period })
    }

    @Test fun excessiveInputUsesAlternateSlotsAfterDetection() {
        val slots = replay(60, 1)
        assertTrue(slots.size in 60..62)
        assertTrue(slots.drop(3).zipWithNext().all { (a, b) -> b - a == 2 * period })
    }

    @Test fun missedDeadlineAndFallbackCannotReuseReservedSlot() {
        val slot = start + 3 * period
        planner.submitted(slot, 0)
        val expired = times(start).also { for (i in it.indices step 2) it[i] = start }
        assertEquals(0L, planner.choose(expired, period, start, 16_667L, true, start) { it })
        assertTrue(planner.conflictsWithFallback(start, 0L))
        assertTrue(planner.conflictsWithFallback(slot, slot))
        assertFalse(planner.conflictsWithFallback(slot + period, 0L))
    }

    @Test fun cappedSamplerCommitsOnlySuccessfulFramesAndExpires() {
        repeat(4) { i ->
            val now = start + i * period
            val pts = i * 8333L
            val slot = planner.choose(times(now), period, now, pts, true, now) { it }
            assertTrue(slot > 0)
            planner.submitted(slot, pts)
        }
        fun select(i: Long, pts: Long): Long {
            val now = start + i * period
            return planner.choose(times(now), period, now, pts, true, now) { it }
        }
        assertEquals(PreciseSyncTimeline.DROP, select(4, 33_333))
        assertTrue(select(5, 41_667) > 0)
        assertTrue(select(6, 50_000) > 0)
        // Drain the short-interval score, then wait out the 250 ms hold.
        for (i in 1L..20L) {
            val pts = 50_000 + i * 16_667
            val slot = select(6 + 2 * i, pts)
            assertTrue(slot > 0)
            planner.submitted(slot, pts)
        }
        val recovered = select(48, 400_007)
        assertTrue(recovered > 0)
        planner.submitted(recovered, 400_007)
        assertTrue(select(49, 408_340) > 0)
    }
}
