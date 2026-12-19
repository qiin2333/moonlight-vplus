package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Test

class PreciseSyncStatsTest {
    private val stats = PreciseSyncStats()
    private val period = 8_333_333L

    @Test fun lateSubmissionCancelsOnlyThePendingMiss() {
        assertEquals(0f, stats.skipRate(), 0f)
        stats.emptyPoll()
        stats.finishPoll()
        stats.emptyPoll()
        stats.submitted(0L, 0L, 60)
        stats.finishPoll()
        assertEquals(1, stats.skipped)
        assertEquals(50f, stats.skipRate(), 0f)
    }

    @Test fun onlyWholeSourceIntervalsCountAtDoubleRefresh() {
        for (i in listOf(1, 3, 6, 7, 11)) stats.submitted(i * period, period, 60)
        assertEquals(1, stats.skipped)
        assertEquals(5, stats.submitted)
    }

    @Test fun timelineGapsAreNotCarriedAcrossFallbackOrReset() {
        stats.submitted(period, period, 120)
        stats.submitted(4 * period, period, 120)
        stats.submitted(0L, 0L, 120)
        stats.submitted(20 * period, period, 120)
        stats.discontinuity()
        stats.submitted(40 * period, period, 120)
        stats.emptyPoll()
        stats.discontinuity()
        stats.finishPoll()
        assertEquals(2, stats.skipped)
    }
}
