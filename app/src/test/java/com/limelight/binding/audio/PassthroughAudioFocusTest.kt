package com.limelight.binding.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassthroughAudioFocusTest {
    @Test
    fun transientLossPausesAndInvalidatesTheCurrentWriter() {
        val events = mutableListOf<String>()
        val focus = PassthroughAudioFocus(
            pauseAndFlush = { events += "pause" },
            resumeAtPacketBoundary = { events += "resume" }
        )

        assertTrue(focus.canWrite())

        focus.setMuted(true)

        assertFalse(focus.canWrite())
        assertFalse(focus.prepareWrite())
        assertEquals(listOf("pause"), events)
    }

    @Test
    fun regainWaitsForTheNextPacketBoundaryAndRepeatedTransitionsAreIdempotent() {
        val events = mutableListOf<String>()
        val focus = PassthroughAudioFocus(
            pauseAndFlush = { events += "pause" },
            resumeAtPacketBoundary = { events += "resume" }
        )

        focus.setMuted(true)
        focus.setMuted(true)
        focus.setMuted(false)
        focus.setMuted(false)

        // A gain creates a new writer generation. An in-flight or stale writer
        // cannot resume output until it reaches the next packet boundary.
        assertFalse(focus.canWrite())
        assertEquals(listOf("pause"), events)

        assertTrue(focus.prepareWrite())
        assertTrue(focus.canWrite())
        assertTrue(focus.prepareWrite())
        assertEquals(listOf("pause", "resume"), events)
    }
}
