package com.limelight.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Drives [FloatBallTapSequencer] with the callbacks GestureDetector reports once its double-tap
 * listener is detached: onDown for every press and onSingleTapUp for every release that stayed
 * inside the tap region. A press lasts 50 ms unless stated otherwise.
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
        onSingleTap = { fired += "single" },
        onDoubleTap = { fired += "double" },
        onTripleTap = { fired += "triple" },
    ).apply { this.waitForTripleTap = waitForTripleTap }

    private fun FloatBallTapSequencer.tap(downTime: Long, x: Float = 10f) {
        onTapDown(downTime, x, 10f)
        onTapUp(downTime + 50)
    }

    /** Lets the window of everything scheduled so far close. */
    private fun closeWindows() = scheduled.toList().forEach { it.first.run() }

    @Test
    fun singleTapFiresOnceTheWindowCloses() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        assertEquals("A lone tap must wait for a possible second one", emptyList<String>(), fired)
        assertEquals(listOf(300L), scheduled.map { it.second })

        closeWindows()
        assertEquals(listOf("single"), fired)
    }

    @Test
    fun doubleTapFiresOnReleaseWhenNoTripleTapIsAssigned() {
        val sequencer = sequencer(waitForTripleTap = false)

        sequencer.tap(1_000)
        sequencer.tap(1_100)

        assertEquals(listOf("double"), fired)
        assertEquals(
            "The single-tap window of the first tap is dropped",
            scheduled.map { it.first },
            cancelled.toList(),
        )
    }

    @Test
    fun doubleTapWaitsForAThirdTapWhenAssigned() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        sequencer.tap(1_100)
        assertEquals("A double tap must wait for a possible third tap", emptyList<String>(), fired)
        assertEquals(300L, scheduled.last().second)

        closeWindows()
        assertEquals(listOf("double"), fired)
    }

    @Test
    fun tripleTapFiresOnTheThirdReleaseAndFurtherTapsOfTheRunAreDropped() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        sequencer.tap(1_100)
        val waitingDoubleTap = scheduled.last().first

        sequencer.onTapDown(1_200, 10f, 10f)
        assertEquals("The third press must not fire anything", emptyList<String>(), fired)
        sequencer.onTapUp(1_250)
        assertEquals(listOf("triple"), fired)
        assertEquals(waitingDoubleTap, cancelled.last())

        // GestureDetector used to pair the third and fourth releases into another double tap,
        // and a fifth release must not start a new run either.
        sequencer.tap(1_300)
        sequencer.tap(1_400)
        sequencer.tap(1_500)
        assertEquals(listOf("triple"), fired)
        assertEquals("Nothing may wait for a tap after the triple tap", 2, scheduled.size)
    }

    @Test
    fun tapAfterTheWindowClosedStartsANewRun() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        sequencer.tap(1_100)
        sequencer.tap(1_200)
        assertEquals(listOf("triple"), fired)

        // 1_250 + 300 = 1_550: the run is over, so this tap stands on its own.
        sequencer.tap(1_551)
        closeWindows()
        assertEquals(listOf("triple", "single"), fired)
    }

    @Test
    fun latePressClosesThePreviousRunAsADoubleTap() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        sequencer.tap(1_100)
        val waitingDoubleTap = scheduled.last().first

        // 1_150 + 300 = 1_450: too late to be the third tap, even if the timer has not run yet.
        sequencer.onTapDown(1_451, 10f, 10f)
        assertEquals(listOf("double"), fired)
        assertEquals(waitingDoubleTap, cancelled.last())

        sequencer.onTapUp(1_500)
        closeWindows()
        assertEquals(listOf("double", "single"), fired)
    }

    @Test
    fun distantPressStartsANewRun() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000, x = 10f)
        sequencer.tap(1_150, x = 200f)

        assertEquals(listOf("single"), fired)
        closeWindows()
        assertEquals("Two presses too far apart are two single taps", listOf("single", "single"), fired)
    }

    @Test
    fun pressWithinTheDoubleTapSlopIsPartOfTheRun() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000, x = 10f)
        sequencer.tap(1_150, x = 109f)
        sequencer.tap(1_250, x = 10f)

        assertEquals(listOf("triple"), fired)
    }

    @Test
    fun longPressEndsTheRun() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        // A held press: the detector reports onLongPress and, on old Android versions, a tap up.
        sequencer.onTapDown(1_100, 10f, 10f)
        sequencer.onLongPress()
        sequencer.onTapUp(1_800)
        assertEquals(emptyList<String>(), fired)

        sequencer.tap(1_850)
        closeWindows()
        assertEquals("A tap after a long press is a single tap of its own", listOf("single"), fired)
    }

    @Test
    fun heldThirdPressPreservesTheCompletedDoubleTapForTheNextPress() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        sequencer.tap(1_100)
        sequencer.onTapDown(1_200, 10f, 10f)
        sequencer.onLongPress()
        sequencer.onTapUp(1_800)

        assertEquals("A held third press does not turn into a tap action", emptyList<String>(), fired)

        sequencer.onTapDown(3_000, 10f, 10f)
        assertEquals("The completed double tap is delivered when the next run begins", listOf("double"), fired)
        sequencer.onTapUp(3_050)
        closeWindows()
        assertEquals(listOf("double", "single"), fired)
    }

    @Test
    fun secondFingerEndsTheRun() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        sequencer.tap(1_100)
        sequencer.onPointerDown()
        sequencer.onTapUp(1_160)
        closeWindows()

        assertEquals("A multi-touch gesture is not a triple tap", emptyList<String>(), fired)
    }

    @Test
    fun cancellingDropsTheWaitingTaps() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.tap(1_000)
        sequencer.tap(1_100)
        val waitingDoubleTap = scheduled.last().first
        sequencer.cancelPending()
        waitingDoubleTap.run()

        assertEquals(waitingDoubleTap, cancelled.last())
        assertEquals(emptyList<String>(), fired)
    }

    @Test
    fun releaseWithoutAPrecedingPressIsIgnored() {
        val sequencer = sequencer(waitForTripleTap = true)

        sequencer.onTapUp(1_000)

        assertEquals(emptyList<String>(), fired)
        assertEquals(emptyList<Pair<Runnable, Long>>(), scheduled)
    }
}
