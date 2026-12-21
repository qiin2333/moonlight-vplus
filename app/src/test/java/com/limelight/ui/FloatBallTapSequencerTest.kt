package com.limelight.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drives [FloatBallTapSequencer] with the exact callback order GestureDetector emits, taken from
 * its ACTION_DOWN/ACTION_UP handling: the second tap reports onDoubleTap, onDoubleTapEvent(DOWN),
 * onDown; the third tap only reports onDown and later onSingleTapConfirmed with that down event.
 */
class FloatBallTapSequencerTest {
    private val scheduled = mutableListOf<Pair<Runnable, Long>>()
    private val cancelled = mutableListOf<Runnable>()
    private val fired = mutableListOf<String>()

    private fun sequencer(waitForTripleTap: Boolean) = FloatBallTapSequencer(
        doubleTapTimeoutMs = 300L,
        doubleTapSlopPx = 100f,
        postDelayed = { runnable, delay -> scheduled += runnable to delay },
        cancel = { runnable -> cancelled += runnable },
        onDoubleTap = { fired += "double" },
        onTripleTap = { fired += "triple" },
    ).apply { this.waitForTripleTap = waitForTripleTap }

    private fun FloatBallTapSequencer.tapDown(time: Long, x: Float = 10f) = onTapDown(time, x, 10f)

    private fun FloatBallTapSequencer.doubleTapDown(time: Long) {
        onDoubleTapDown()
        tapDown(time)
    }

    private fun FloatBallTapSequencer.doubleTapUp(time: Long) = onDoubleTapUp(time, 10f, 10f)

    @Test
    fun doubleTapFiresImmediatelyWhenNoTripleTapIsAssigned() {
        val sequencer = sequencer(waitForTripleTap = false)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        assertEquals("Double tap must not fire before the second tap is released", emptyList<String>(), fired)
        sequencer.doubleTapUp(1_150)

        assertEquals(listOf("double"), fired)
        assertTrue("No timeout should be scheduled", scheduled.isEmpty())
    }

    @Test
    fun thirdTapPromotesThePendingDoubleTapAndSwallowsItsSingleTapConfirmation() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        sequencer.doubleTapUp(1_150)
        assertEquals("Double tap must wait for a possible third tap", emptyList<String>(), fired)
        assertEquals(listOf(300L), scheduled.map { it.second })

        sequencer.tapDown(1_250)

        assertEquals(listOf("triple"), fired)
        assertEquals(listOf(scheduled.single().first), cancelled)
        assertFalse(
            "GestureDetector confirms the third press as a single tap once its window closes",
            sequencer.onSingleTapConfirmed(1_250),
        )
    }

    @Test
    fun doubleTapFiresWhenTheWindowClosesWithoutAThirdTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        sequencer.doubleTapUp(1_150)
        scheduled.single().first.run()

        assertEquals(listOf("double"), fired)
    }

    @Test
    fun heldThirdPressKeepsTheTripleTapWithoutALeakingSingleTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        sequencer.doubleTapUp(1_150)
        sequencer.tapDown(1_250)
        assertEquals(listOf("triple"), fired)

        // GestureDetector defers the confirmation to the release and passes the UP event.
        assertFalse(sequencer.onSingleTapConfirmed(downTime = 1_250))
        assertEquals(listOf("triple"), fired)
    }

    @Test
    fun hidingTheBallAfterATripleTapKeepsTheSwallowedPress() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        sequencer.doubleTapUp(1_150)
        sequencer.tapDown(1_250)
        sequencer.cancelPending()

        assertFalse(sequencer.onSingleTapConfirmed(downTime = 1_250))
        assertTrue("A later press must still be delivered", sequencer.onSingleTapConfirmed(downTime = 5_000))
    }

    @Test
    fun thirdTapOutsideTheWindowDoesNotPromoteTheDoubleTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        sequencer.doubleTapUp(1_150)
        sequencer.tapDown(1_451)
        scheduled.single().first.run()

        assertEquals(listOf("double"), fired)
        assertTrue(cancelled.isEmpty())
    }

    @Test
    fun cancellingDropsThePendingDoubleTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        sequencer.doubleTapUp(1_150)
        val pending = scheduled.single().first
        sequencer.cancelPending()
        pending.run()

        assertEquals(listOf(pending), cancelled)
        assertEquals(emptyList<String>(), fired)
    }

    @Test
    fun releaseWithoutAPrecedingDownIsIgnored() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.doubleTapUp(1_000)

        assertEquals(emptyList<String>(), fired)
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun singleTapsAfterATripleTapAreDelivered() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        sequencer.doubleTapUp(1_150)
        sequencer.tapDown(1_250)
        assertEquals(listOf("triple"), fired)

        sequencer.tapDown(5_000)
        assertTrue("A later single tap must still be delivered", sequencer.onSingleTapConfirmed(5_000))
        assertEquals(listOf("triple"), fired)
    }

    @Test
    fun aFourthTapReArmsTheDoubleTapAfterATripleTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tapDown(1_000)
        sequencer.doubleTapDown(1_100)
        sequencer.doubleTapUp(1_150)
        sequencer.tapDown(1_250)
        sequencer.doubleTapDown(1_350)
        sequencer.doubleTapUp(1_400)
        scheduled.last().first.run()

        assertEquals(listOf("triple", "double"), fired)
        assertTrue(
            "The swallowed confirmation must be forgotten once GestureDetector pairs a new double tap",
            sequencer.onSingleTapConfirmed(1_350),
        )
    }
}
