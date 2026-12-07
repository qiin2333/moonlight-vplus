package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreciseSyncBurstQueueTest {
    private val queue = requireNotNull(PreciseSyncBurstQueue.forSetting(0, preciseSync = true))
    private var nowNs = 0L
    private var ptsUs = 0L

    private fun offer(ms: Long, queued: Int, ptsAvailable: Boolean = true): Int {
        nowNs += ms * 1_000_000
        ptsUs += 10_000
        return queue.limitForOffer(nowNs, 10_000_000, queued, if (ptsAvailable) ptsUs else -1)
    }

    private fun burst(ptsAvailable: Boolean = true): Int {
        queue.onEmptyPoll(nowNs + 10_000_000)
        offer(20, 0, ptsAvailable)
        offer(1, 1, ptsAvailable)
        return offer(1, 2, ptsAvailable)
    }

    private fun expand() {
        repeat(5) { offer(10, 0) }
        assertEquals(2, burst())
        offer(15, 1)
        assertEquals(2, offer(1, 2)) // Another collision, but no new empty poll.
        assertEquals(3, burst())
    }

    @Test fun fixedLimitsAndOtherPacingModesNeverExpand() {
        assertNull(PreciseSyncBurstQueue.forSetting(0, preciseSync = false))
        for (limit in 1..5) {
            assertNull(PreciseSyncBurstQueue.forSetting(limit, preciseSync = true))
            assertEquals(limit, PreciseSyncBurstQueue.baseLimit(limit))
        }
    }

    @Test fun missingTimestampReclaimsOutstandingFrameOnce() {
        expand()
        assertEquals(1, offer(10, 1, ptsAvailable = false))
        assertEquals(2, offer(10, 1, ptsAvailable = false))
        repeat(3) { assertEquals(2, burst(ptsAvailable = false)) }
    }

    @Test fun timeoutPreservesFramesAfterNaturalDrain() {
        expand()
        offer(10, 0) // The last frame was consumed, without a subsequent empty poll.
        assertEquals(2, offer(2_001, 1))
    }
}
