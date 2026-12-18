package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Test

class PreciseSyncWakeTest {
    private val period = 16_666_666L
    private val lastSubmit = 100_000_000L

    private fun due(deltaUs: Long, target: Long = lastSubmit) =
        PreciseSyncWake.due(0L, deltaUs, target, lastSubmit, period)

    @Test fun requiresRecent60HzConfirmationAnd60FpsStream() {
        fun eligible(fps: Int, sample: Long) =
            PreciseSyncWake.eligible(fps, lastSubmit, sample, period)

        assertEquals(true, eligible(60, lastSubmit - 3 * period))
        assertEquals(false, eligible(60, lastSubmit - 3 * period - 1))
        assertEquals(false, eligible(60, 0L))
        assertEquals(false, eligible(60, lastSubmit + 1))
        assertEquals(false, eligible(120, lastSubmit))
    }

    @Test fun respectsHostTargetAndMinimumSpacing() {
        assertEquals(lastSubmit + period / 2, due(12_000))
        assertEquals(lastSubmit + period, due(21_000, lastSubmit + period))
    }

    @Test fun ignoresDiscontinuousPtsAndHighRateInput() {
        for (delta in listOf(-1L, 0L, 8_333L, 11_999L, 21_001L, 33_333L)) {
            assertEquals(Long.MAX_VALUE, due(delta))
        }
    }

    @Test fun requiresPreviousFrameAndMappedTarget() {
        assertEquals(Long.MAX_VALUE, due(16_667, 0L))
        assertEquals(Long.MAX_VALUE, PreciseSyncWake.due(-1L, 16_666L, lastSubmit, lastSubmit, period))
    }
}
