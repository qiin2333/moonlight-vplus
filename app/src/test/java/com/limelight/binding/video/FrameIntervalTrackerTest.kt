package com.limelight.binding.video

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameIntervalTrackerTest {
    private val tracker = FrameIntervalTracker(12)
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
        callbacks(14)
        targets(30)
        callbacks(6)
        targets(1)
        callbacks(6)
        low(100f)
        callbacks(1)
        low(50f)
    }

    @Test fun badFeedbackFallsBackWithoutBlanking() {
        for (offset in longArrayOf(0L, -300_000_000L, 300_000_000L, 15_000_000L)) {
            callbacks(15)
            targets(1)
            callbacks(1)
            low(50f)
            tracker.recordRendered(now + offset, now)
            low(100f)
        }
    }

    @Test fun sameMillisecondSubmissionsStillCountTowardTheWindow() {
        repeat(11) { tracker.recordFrame(100L + it / 2 * 10) }
        low(100f)
    }

    @Test fun nanosecondResolutionAndRollingPercentile() {
        val full = FrameIntervalTracker()
        repeat(601) {
            now += if (it in 1..6) 16_666_666L else 8_333_333L
            full.recordTarget(now, now)
        }
        assertEquals(60f, full.getOnePercentLowFps(), 0.01f)
        now += 8_333_333L
        full.recordTarget(now, now)
        assertEquals(120f, full.getOnePercentLowFps(), 0.01f)
    }
}
