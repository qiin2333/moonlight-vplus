package com.limelight.ui

import org.junit.Assert.*
import org.junit.Test

class WorkshopTimelineTest {
    @Test fun frameClockDoesNotDriftOrReplayMissedFrames() {
        val timeline = WorkshopTimeline()
        var now = 0L
        repeat(240) { now += timeline.nextDelay(now) }
        assertEquals(10_000L, now)
        assertEquals(42L, timeline.nextDelay(15_000L))
    }

    @Test fun unknownSizeAndPauseNeverInventProgress() {
        val timeline = WorkshopTimeline()
        timeline.download(null, true)
        repeat(50) { timeline.advance(42) }
        assertEquals(0f, timeline.assembly, 0f)
        timeline.download(65, true)
        repeat(50) { timeline.advance(42) }
        assertEquals(.65f, timeline.assembly, .0001f)
        timeline.download(null, false)
        val elapsed = timeline.elapsed
        timeline.advance(42)
        assertEquals(elapsed, timeline.elapsed, 0f)
        timeline.download(5, true)
        assertEquals(.05f, timeline.assembly, 0f)
    }

    @Test fun disablingMotionSnapsToRealProgressAndOnlySealsAfterVerification() {
        val timeline = WorkshopTimeline()
        timeline.download(60, true)
        timeline.advance(42)
        timeline.snap()
        assertEquals(.6f, timeline.assembly, .0001f)

        timeline.download(100, true)
        timeline.snap()
        assertEquals(1f, timeline.assembly, 0f)
        assertFalse(timeline.finished)

        timeline.inspect(true)
        timeline.advance(42)
        timeline.snap()
        assertTrue(timeline.finished)
    }

    @Test fun fullDownloadNeedsInspectionBeforeSeal() {
        val timeline = WorkshopTimeline()
        timeline.download(100, true)
        repeat(100) { timeline.advance(42) }
        assertEquals(1f, timeline.assembly, 0f)
        assertEquals(0f, timeline.outro, 0f)
        timeline.inspect(true)
        repeat(25) { timeline.advance(42) }
        assertTrue(timeline.finished)
    }

    @Test fun quickDownloadAndStaticPreviewBothReachFinalPose() {
        val timeline = WorkshopTimeline()
        timeline.inspect(true)
        repeat(30) { timeline.advance(42) }
        assertTrue(timeline.finished)
        val preview = WorkshopTimeline()
        preview.inspect(false)
        assertTrue(preview.finished)
        assertFalse(preview.active)
    }
}
