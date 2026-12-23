package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameIntervalTrackerTest {
    private val tracker = FrameIntervalTracker()
    private var now = 1_000_000_000L

    private fun targets(n: Int) = repeat(n) {
        now += 10_000_000L
        tracker.recordTarget(now + 20_000_000L, now)
    }

    private fun callbacks(n: Int) = repeat(n) {
        targets(1)
        tracker.recordRendered(now + 15_000_000L, now)
    }

    private fun low(expected: Float) = assertEquals(expected, tracker.getOnePercentLowFps(), 0.01f)

    @Test fun missingCallbackInsideWindowCountsAsLongInterval() {
        callbacks(15)
        low(100f)
        targets(1)
        callbacks(1)
        low(50f)
    }

    @Test fun timeoutKeepsWarmTargetUntilFeedbackWindowIsFull() {
        val small = FrameIntervalTracker(12)
        fun submit(feedback: Boolean) {
            now += 10_000_000L
            small.recordTarget(now, now)
            if (feedback) small.recordRendered(now, now)
        }
        repeat(14) { submit(true) }
        repeat(30) { submit(false) }
        repeat(6) { submit(true) }
        submit(false)
        repeat(6) { submit(true) }
        assertEquals(100f, small.getOnePercentLowFps(), 0.01f)
        submit(true)
        assertEquals(50f, small.getOnePercentLowFps(), 0.01f)
    }

    @Test fun badFeedbackFallsBackWithoutBlanking() {
        for (offset in longArrayOf(0L, -300_000_000L, 300_000_000L, 15_000_000L)) {
            tracker.clear()
            callbacks(15)
            targets(1)
            callbacks(1)
            low(50f)
            tracker.recordRendered(now + offset, now)
            low(100f)
        }
    }

    @Test fun clearDropsOldCodecAndSupportsTargetOnly() {
        callbacks(20)
        tracker.clear()
        low(0f)
        targets(11)
        low(100f)
    }

    @Test fun nanosecondResolutionAndRollingPercentile() {
        repeat(601) {
            now += if (it in 1..6) 16_666_666L else 8_333_333L
            tracker.recordTarget(now, now)
        }
        low(60f)
        now += 8_333_333L
        tracker.recordTarget(now, now)
        low(120f)
    }
}
