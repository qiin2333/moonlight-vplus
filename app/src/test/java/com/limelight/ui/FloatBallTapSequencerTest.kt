package com.limelight.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatBallTapSequencerTest {
    private val scheduled = mutableListOf<Pair<Runnable, Long>>()
    private val cancelled = mutableListOf<Runnable>()
    private val fired = mutableListOf<String>()

    private fun sequencer(waitForTripleTap: Boolean) = FloatBallTapSequencer(
        doubleTapTimeoutMs = 300L,
        postDelayed = { runnable, delay -> scheduled += runnable to delay },
        cancel = { runnable -> cancelled += runnable },
        onDoubleTap = { fired += "double" },
        onTripleTap = { fired += "triple" },
    ).apply { this.waitForTripleTap = waitForTripleTap }

    @Test
    fun doubleTapFiresImmediatelyWhenNoTripleTapIsAssigned() {
        val sequencer = sequencer(waitForTripleTap = false)

        sequencer.onDoubleTapDown()
        assertEquals("Double tap must not fire before the second tap is released", emptyList<String>(), fired)
        sequencer.onDoubleTapUp()

        assertEquals(listOf("double"), fired)
        assertTrue("No timeout should be scheduled", scheduled.isEmpty())
    }

    @Test
    fun thirdTapPromotesThePendingDoubleTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.onDoubleTapDown()
        sequencer.onDoubleTapUp()
        assertEquals("Double tap must wait for a possible third tap", emptyList<String>(), fired)
        assertEquals(listOf(300L), scheduled.map { it.second })

        sequencer.onDoubleTapDown()
        sequencer.onDoubleTapUp()

        assertEquals(listOf("triple"), fired)
        assertEquals(listOf(scheduled.single().first), cancelled)
    }

    @Test
    fun doubleTapFiresWhenTheWindowClosesWithoutAThirdTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.onDoubleTapDown()
        sequencer.onDoubleTapUp()
        scheduled.single().first.run()

        assertEquals(listOf("double"), fired)
    }

    @Test
    fun cancellingDropsThePendingDoubleTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.onDoubleTapDown()
        sequencer.onDoubleTapUp()
        val pending = scheduled.single().first
        sequencer.cancelPending()
        pending.run()

        assertEquals(listOf(pending), cancelled)
        assertEquals(emptyList<String>(), fired)
    }

    @Test
    fun releaseWithoutAPrecedingDownIsIgnored() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.onDoubleTapUp()

        assertEquals(emptyList<String>(), fired)
        assertTrue(scheduled.isEmpty())
    }
}
