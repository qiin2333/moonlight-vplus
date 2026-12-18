package com.limelight.binding.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTimelinesTest {
    private val frames = longArrayOf(1L, 10_000_000L, 2L, 18_333_333L, 3L, 26_666_666L)

    @Test
    fun publishedAndInFlightCopiesAreIndependent() {
        val timelines = FrameTimelines()
        val scratch = frames.copyOf()
        timelines.publish(scratch, 3, 1L)
        scratch[0] = 99L
        val inFlight = timelines.snapshot()
        assertArrayEquals(frames, inFlight)
        timelines.publish(scratch, 3, 2L)
        assertArrayEquals(frames, inFlight)
        assertSame(inFlight, timelines.snapshot())
        assertArrayEquals(scratch, inFlight)
    }

    @Test
    fun onlyCurrentCandidatesSurviveListAndRefreshRateChanges() {
        val timelines = FrameTimelines()
        timelines.publish(frames, 3, 1L)
        timelines.publish(frames, 2, 2L)
        assertArrayEquals(frames.copyOf(4), timelines.snapshot())
        assertTrue(timelines.available)
        timelines.publish(longArrayOf(0L, 1L, 0L, 16_666_667L), 2, 3L)
        assertEquals(3L, timelines.last60HzNs)
        assertFalse(timelines.available)
        assertTrue(timelines.snapshot().isEmpty())
        timelines.publish(frames, 1, 4L)
        assertEquals(0L, timelines.last60HzNs)
        assertFalse(timelines.available)
        timelines.publish(frames, 3, 5L)
        timelines.clear()
        assertTrue(timelines.snapshot().isEmpty())
    }

    @Test
    fun missingJniFallsBackOnce() {
        var calls = 0
        NativeVsync({ false }, FrameTimelines()) { calls++ }.observe()
        assertEquals(1, calls)
    }
}
