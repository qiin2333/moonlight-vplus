package com.limelight.binding.video

import kotlin.math.abs

/** One pacing thread owns the plan. All times except sender PTS are monotonic nanoseconds. */
internal class PreciseSyncTimeline(private val fps: Int) {
    companion object {
        const val DROP = -1L
        const val FALLBACK = 0L
        const val SUBMIT_MARGIN_NS = 2_000_000L
        // Bound how far ahead the pacing thread can reserve a slot.
        private const val WINDOW_NS = 40_000_000L
        private const val DROP_COOLDOWN_NS = 250_000_000L

        fun supported(period: Long) = period in 7_500_000L..9_000_000L

        // Snapshots contain alternating deadline / expected presentation pairs.
        fun periodNs(times: LongArray, now: Long): Long {
            if (times.size < 4 || times.size % 2 != 0) return 0
            val period = times[3] - times[1]
            // Only use the validated 120 Hz range. Reject stale UI callbacks and mode switches.
            if (!supported(period) || abs(now - times[1]) >= period * 10) return 0
            return period
        }
    }

    private val sampler = SourceSampler()
    private var plannedSlot = 0L
    private var lastSubmittedSlot = 0L
    private var lastBacklogDrop = -DROP_COOLDOWN_NS
    // Preserve the host grid while the displayed slots catch up after an early fallback.
    private var recovering = false
    private var pendingSlot = 0L
    private var capped = false
    private var lastPeriod = 0L

    // A positive result is the intended display slot, before the codec submission margin.
    fun choose(
        times: LongArray, period: Long, host: Long, ptsUs: Long, alone: Boolean,
        now: Long, waitUntil: (Long) -> Long,
    ): Long {
        lastPeriod = period
        val dual = fps == 60
        capped = dual && sampler.observe(now, ptsUs)
        if (!sampler.accepts(ptsUs, capped)) return DROP
        val recoveryLimit = prepare(times[1], period, host, ptsUs, dual)
        // A lone 60 fps frame may spend part of the same 8 ms budget entering the window.
        val enter = goal - WINDOW_NS
        val checkAt = if (paired && alone && enter - now in 1L..5_000_000L &&
            times.indices.step(2).any { abs(times[it + 1] - goal) < period / 3 }
        ) waitUntil(enter) else now

        val index = select(times, period, checkAt, recoveryLimit)
        if (index < 0) return FALLBACK
        val slot = times[index + 1]
        // At 120/120 a late frame can leave every subsequent frame one refresh behind.
        // Give back one slot above 3.5 refreshes only when the preceding deadline is
        // still open but the slot is reserved. Space corrections out during bursts.
        if (fps == 120 && index >= 2 && slot - host > period * 7 / 2 &&
            slot - lastSubmittedSlot < period * 3 / 2 &&
            times[index - 2] >= now + SUBMIT_MARGIN_NS &&
            now - lastBacklogDrop >= DROP_COOLDOWN_NS
        ) {
            pendingSlot = 0L
            lastBacklogDrop = now
            return DROP
        }
        val sendAt = minOf(times[index] - 3_000_000L, slot - 18_000_000L, now + 8_000_000L)
        if (sendAt > checkAt && waitUntil(sendAt) > times[index] - SUBMIT_MARGIN_NS) {
            pendingSlot = 0L
            return FALLBACK
        }
        return slot
    }

    // Keep the reservation across a missing snapshot until it is safe to resume legacy pacing.
    fun conflictsWithFallback(now: Long, target: Long): Boolean =
        lastSubmittedSlot > 0L && (now < lastSubmittedSlot + (if (capped) lastPeriod * 3 / 2 else 0L) ||
            (target > 0L && target <= lastSubmittedSlot + lastPeriod / 2))

    fun submitted(slot: Long, ptsUs: Long) {
        // A bridge advances the host plan farther than the slot actually sent to MediaCodec.
        lastSubmittedSlot = slot
        plannedSlot = if (pendingSlot != 0L) pendingSlot else slot
        recovering = fps == 60 && !capped && pendingSlot != 0L &&
            (slot < pendingSlot || slot < goal - lastPeriod / 3)
        pendingSlot = 0L
        if (capped) sampler.submitted(ptsUs)
    }

    private var previousHost = 0L
    private var previousPts = -1L
    private var plan = 0L
    private var goal = 0L
    private var paired = false
    private var minimum = 0L

    private fun prepare(anchor: Long, period: Long, host: Long, pts: Long, dual: Boolean): Long {
        fun snap(t: Long) = anchor + Math.floorDiv(t - anchor + period / 2, period) * period
        val stride = if (dual) 2L else 1L
        // Re-anchor to mapped host time if the regular grid drifts by nearly one refresh.
        val regular = snap(plan) + stride * period
        plan = if (plan > 0 && host - previousHost in 1L..100_000_000L &&
            abs(regular - host) < period * 85 / 100) regular else snap(host)
        previousHost = host

        val delta = pts - previousPts
        previousPts = pts
        val keep = snap(plannedSlot) + stride * period
        val phase = keep - host
        val strict = capped && plannedSlot > 0L
        val continuous = plannedSlot > 0L && delta in 1L..99_999L
        val regularPair = dual && continuous && delta in 12_000L..21_000L
        paired = strict || (regularPair && phase in 14_000_000L..38_000_000L)
        minimum = if (strict) keep else plannedSlot + period
        goal = when {
            strict -> minimum
            paired || (continuous && phase in 16_000_000L..36_000_000L) -> keep
            else -> plan
        }
        // Allow two source intervals (four refreshes) per step, with the usual slot tolerance.
        return if (regularPair && !capped && recovering)
            snap(lastSubmittedSlot) + 4 * period + period / 3 else 0L
    }

    // Scan once. A fallback must pass every feasibility check of a preferred slot.
    private fun select(ts: LongArray, period: Long, now: Long, recoveryLimit: Long): Int {
        var fallback = -1
        var bridge = -1
        pendingSlot = 0L
        for (i in ts.indices step 2) {
            val slot = ts[i + 1]
            val lead = if (paired && abs(slot - goal) < period / 3)
                10_000_000L else 14_000_000L
            if (slot <= minimum - period / 2 || slot < now + lead ||
                slot > now + WINDOW_NS || ts[i] < now + SUBMIT_MARGIN_NS) continue
            if (slot >= goal - period / 3) {
                pendingSlot = slot
                // Use the latest feasible intermediate slot. Never drop a frame to enforce the limit.
                return if (bridge >= 0 && slot > recoveryLimit) bridge else i
            }
            if (slot <= recoveryLimit) bridge = i
            if (fallback < 0) fallback = i
        }
        if (bridge >= 0) fallback = bridge
        if (fallback >= 0) pendingSlot = ts[fallback + 1]
        return fallback
    }

    // Source time in microseconds. Only advance after successful submission.
    private class SourceSampler {
        private var lastUs = -1L
        private var score = 0
        private var untilNs = 0L
        private var dueUs = -1L

        fun observe(now: Long, pts: Long): Boolean {
            if (pts >= 0L) {
                val delta = pts - lastUs
                if (lastUs < 0L || delta !in 1L..250_000L) {
                    score = 0
                    untilNs = 0L
                    dueUs = -1L
                } else {
                    score = (score + if (delta < 12_000L) 1 else -1).coerceIn(0, 4)
                    if (score >= 3) untilNs = now + 250_000_000L
                }
                lastUs = pts
            }
            return now < untilNs
        }

        fun accepts(pts: Long, capped: Boolean): Boolean {
            if (!capped) dueUs = -1L
            return dueUs < 0L || pts >= dueUs - 4_167L
        }

        fun submitted(pts: Long) {
            val base = if (dueUs < 0L || pts > dueUs + 4_167L) pts else dueUs
            dueUs = base + 16_667L
        }
    }
}
