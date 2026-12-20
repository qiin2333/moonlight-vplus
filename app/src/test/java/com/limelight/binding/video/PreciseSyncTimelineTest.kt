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
        val slot = planner.choose(times(start - 2 * period), period, start + 24_000_000L,
            0L, true, start - 17_000_000L) { it }
        assertEquals(start, slot)
        planner.submitted(slot, 0L)
    }

    @Test fun fallbackRecoveryBridgesFourRefreshesThenRejoinsHostGrid() {
        submitEarlyFallback()
        val bridge = planner.choose(times(start), period, start + 41_000_000L,
            16_667L, true, start + 2_000_000L) { it }
        assertEquals(start + 4 * period, bridge)
        planner.submitted(bridge, 16_667L)
        val next = planner.choose(times(start), period, start + 57_000_000L,
            33_333L, true, start + 19_000_000L) { it }
        assertEquals(start + 7 * period, next)
    }

    @Test fun recoverySkipsExpiredCandidatesAndKeepsFeasibleHostSlot() {
        submitEarlyFallback()
        val late = times(start).also { for (i in 0..6 step 2) it[i] = start }
        val next = planner.choose(late, period, start + 41_000_000L,
            16_667L, true, start + 2_000_000L) { it }
        assertEquals(start + 5 * period, next)
    }

    @Test fun sourceGapDoesNotTriggerRecovery() {
        submitEarlyFallback()
        val next = planner.choose(times(start), period, start + 41_000_000L,
            33_333L, true, start + 2_000_000L) { it }
        assertEquals(start + 5 * period, next)
    }

    @Test fun firstFeasibleSlotNeedsNoExtraHostOffset() {
        for (fps in listOf(60, 120)) {
            val slot = PreciseSyncTimeline(fps).choose(times(start), period, start,
                0L, true, start) { it }
            assertEquals(start + 2 * period, slot)
        }
    }

    @Test fun preservesMinimumLeadAndDeadlineMarginIndependently() {
        fun choose(lead: Long, deadline: Long): Long {
            val candidates = times(start + lead - period)
            candidates[0] = start + deadline
            return PreciseSyncTimeline(120).choose(candidates, period, start, 0L, true, start) { it }
        }
        assertEquals(start + 14_000_000L, choose(14_000_000L, 2_000_000L))
        assertEquals(start + 13_999_999L + period, choose(13_999_999L, 3_000_000L))
        assertEquals(start + 14_000_000L + period, choose(14_000_000L, 1_999_999L))
    }

    @Test fun oversleepCannotReserveAnExpiredSlot() {
        val target = start + 3 * period
        val slot = planner.choose(times(start), period, target, 0L, true, start) { target }
        assertEquals(PreciseSyncTimeline.FALLBACK, slot)
        planner.submitted(start, 0L)
        assertFalse(planner.conflictsWithFallback(start + period, 0L))
        val next = planner.choose(times(start), period, start, 16_667L, true, start) { it }
        assertEquals(start + 2 * period, next)
    }

    @Test fun legacyFallbackProtectsTheSubmittedBridgeOnly() {
        submitEarlyFallback()
        val bridge = planner.choose(times(start), period, start + 41_000_000L,
            16_667L, true, start + 2_000_000L) { it }
        planner.submitted(bridge, 16_667L)
        assertTrue(planner.conflictsWithFallback(bridge - 1, 0L))
        assertFalse(planner.conflictsWithFallback(bridge + 1_000_000L, 0L))
    }

    @Test fun recoveryUsesLatestBridgeWhenHostSlotIsOutsideWindow() {
        submitEarlyFallback()
        val bridge = planner.choose(times(start), period, start + 41_000_000L,
            16_667L, true, start - 1_000_000L) { it }
        assertEquals(start + 4 * period, bridge)
    }

    @Test fun rejectStaleAndUnsupportedTimelines() {
        assertEquals(period, PreciseSyncTimeline.periodNs(times(start), start, 120))
        for (data in listOf(longArrayOf(), longArrayOf(1, 2), times(start, 16_666_667L),
            times(start, 11_111_111L), times(start - 12 * period), times(start + 12 * period))) {
            assertEquals(0L, PreciseSyncTimeline.periodNs(data, start, 120))
        }
    }

    @Test fun fasterDisplaysRequireMatchingInputAndFreshTimelines() {
        assertEquals(period, PreciseSyncTimeline.periodNs(times(start), start, 60))
        for (fps in listOf(144, 165, 240)) {
            val step = 1_000_000_000L / fps
            val frames = times(start, step)
            assertEquals(step, PreciseSyncTimeline.periodNs(frames, start, fps))
            assertEquals(0L, PreciseSyncTimeline.periodNs(frames, start, 120))
            assertEquals(0L, PreciseSyncTimeline.periodNs(frames, start, 60))
            assertEquals(0L, PreciseSyncTimeline.periodNs(times(start), start, fps))
            assertEquals(0L, PreciseSyncTimeline.periodNs(frames, start + 12 * step, fps))
        }
    }

    @Test fun matchedHighRefreshKeepsEveryIdealFrameAcrossPhasesAndDeadlines() {
        for (fps in listOf(144, 165, 240)) {
            val step = 1_000_000_000L / fps
            for (deadline in listOf(5_000_000L, 12_333_333L)) for (phase in 0 until 64) {
                val policy = PreciseSyncTimeline(fps)
                var last = 0L
                repeat(120) { frame ->
                    val now = start + frame * step
                    val pts = frame * step / 1000
                    val frames = times(now + phase * step / 64, step)
                    for (i in frames.indices step 2) frames[i] = frames[i + 1] - deadline
                    val slot = policy.choose(frames, step, now, pts, true, now) { it }
                    val earliest = now + maxOf(14_000_000L * 120 / fps,
                        deadline + PreciseSyncTimeline.SUBMIT_MARGIN_NS)
                    assertTrue(slot in earliest until earliest + step)
                    assertTrue(slot - deadline >= now + PreciseSyncTimeline.SUBMIT_MARGIN_NS)
                    if (last != 0L) assertEquals(last + step, slot)
                    policy.submitted(slot, pts)
                    last = slot
                }
            }
        }
    }

    @Test fun fastDisplayDoesNotDropForAnOpenDeadlineInsideMinimumLead() {
        val step = 1_000_000_000L / 240
        val frames = times(start, step).also { it[0] = start + 3_000_000L }
        val policy = PreciseSyncTimeline(240)
        policy.submitted(start + step, 0L)
        assertEquals(start + 2 * step,
            policy.choose(frames, step, start - 2 * step, 4_167L, true, start) { it })
    }

    @Test fun fastDisplayReturnsAReservedRefreshAndBoundsTheSubmissionWait() {
        for (fps in listOf(144, 165, 240)) {
            val step = 1_000_000_000L / fps
            val policy = PreciseSyncTimeline(fps)
            val candidates = times(start, step)
            policy.submitted(start + 3 * step, 0L)
            assertEquals(PreciseSyncTimeline.DROP,
                policy.choose(candidates, step, start, step / 1000, true, start) { it })
            var waited = 0L
            val slot = policy.choose(candidates, step, start + step, 2 * step / 1000, true, start) {
                waited = it - start
                it
            }
            assertEquals(start + 4 * step, slot)
            assertEquals(8_000_000L * 120 / fps, waited)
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

    @Test fun irregularPtsWithinPhaseWindowKeepsTwoRefreshesOnlyAt60() {
        for (fps in listOf(60, 120)) {
            val policy = PreciseSyncTimeline(fps)
            val first = policy.choose(times(start), period, start, 0L, true, start) { it }
            assertEquals(start + 2 * period, first)
            policy.submitted(first, 0L)
            // Outside the regular 12–21 ms PTS range, but inside the 60/120 phase window.
            val now = start + period
            val next = policy.choose(times(now), period, now, 25_000L, true, now) { it }
            assertEquals(first + (if (fps == 60) 2 else 1) * period, next)
        }
    }

    @Test fun normal60KeepsEverySourceFrame() {
        val slots = replay(60, 2)
        assertEquals(60, slots.size)
        assertTrue(slots.zipWithNext().all { (a, b) -> b - a == 2 * period })
    }

    private fun chooseBacklogged(
        policy: PreciseSyncTimeline,
        now: Long = start,
        lag: Long = 4 * period,
        previousDeadline: Long = now + PreciseSyncTimeline.SUBMIT_MARGIN_NS,
    ): Long {
        val pts = (now - start) / 1000
        policy.submitted(now + 3 * period, pts)
        val candidates = times(now).also { it[4] = previousDeadline }
        return policy.choose(candidates, period, now + 4 * period - lag, pts + 8_333L, true, now) { it }
    }

    @Test fun backlogDropRequiresExcessLagAndAnOpenReservedSlotAt120() {
        val threshold = period * 7 / 2
        val next = start + 4 * period
        assertEquals(next, chooseBacklogged(PreciseSyncTimeline(120), lag = threshold))
        assertEquals(PreciseSyncTimeline.DROP, chooseBacklogged(PreciseSyncTimeline(120), lag = threshold + 1))
        assertEquals(next, chooseBacklogged(PreciseSyncTimeline(120),
            previousDeadline = start + PreciseSyncTimeline.SUBMIT_MARGIN_NS - 1))
        assertEquals(next, chooseBacklogged(planner))
    }

    @Test fun backlogDropLeavesSlotFreeForNextFrame() {
        val policy = PreciseSyncTimeline(120)
        assertEquals(PreciseSyncTimeline.DROP, chooseBacklogged(policy))
        val next = policy.choose(times(start), period, start + period, 16_667L, true, start + period) { it }
        assertEquals(start + 4 * period, next)
    }

    @Test fun backlogCorrectionsAreAtLeast250msApart() {
        val policy = PreciseSyncTimeline(120)
        assertEquals(PreciseSyncTimeline.DROP, chooseBacklogged(policy))
        val before = start + 249_999_999L
        assertEquals(before + 4 * period, chooseBacklogged(policy, before))

        val atBoundary = PreciseSyncTimeline(120)
        assertEquals(PreciseSyncTimeline.DROP, chooseBacklogged(atBoundary))
        assertEquals(PreciseSyncTimeline.DROP, chooseBacklogged(atBoundary, start + 250_000_000L))
    }

    @Test fun legacyHandoffKeepsCooldownButReleasesOldReservations() {
        val cooldown = PreciseSyncTimeline.BacklogCooldown()
        val original = PreciseSyncTimeline(120, cooldown)
        assertEquals(PreciseSyncTimeline.DROP, chooseBacklogged(original))
        assertTrue(original.conflictsWithFallback(start + period, 0L))
        assertFalse(original.conflictsWithFallback(start + 5 * period, start + 6 * period))

        // A successful legacy submission discards the old planner.
        val resumed = PreciseSyncTimeline(120, cooldown)
        assertFalse(resumed.conflictsWithFallback(start + period, 0L))
        val now = start + 100_000_000L
        assertEquals(now + 4 * period, chooseBacklogged(resumed, now))

        // Another handoff must neither reset nor extend the original cooldown.
        val before = start + 249_999_999L
        assertEquals(before + 4 * period, chooseBacklogged(PreciseSyncTimeline(120, cooldown), before))
        assertEquals(PreciseSyncTimeline.DROP,
            chooseBacklogged(PreciseSyncTimeline(120, cooldown), start + 250_000_000L))
    }

    @Test fun newStreamDoesNotInheritBacklogCooldown() {
        assertEquals(PreciseSyncTimeline.DROP, chooseBacklogged(PreciseSyncTimeline(120)))
        assertEquals(PreciseSyncTimeline.DROP, chooseBacklogged(PreciseSyncTimeline(120), start + period))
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
