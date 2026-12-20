package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownStickTapTrackerTest {
    @Test
    fun firstDownIsNotDoubleAndRecordsTime() {
        val tracker = CrownStickTapTracker()
        assertEquals(0L, tracker.lastDownTime)
        assertFalse(tracker.onDown(1_000L))
        assertEquals(1_000L, tracker.lastDownTime)
    }

    @Test
    fun secondDownWithinTimeoutIsDoubleIncludingBoundary() {
        val tracker = CrownStickTapTracker()
        assertFalse(tracker.onDown(1_000L))
        assertTrue(tracker.onDown(1_000L + 350L))
        assertEquals(1_350L, tracker.lastDownTime)
    }

    @Test
    fun secondDownAfterTimeoutIsSingleAgain() {
        val tracker = CrownStickTapTracker()
        assertFalse(tracker.onDown(1_000L))
        assertFalse(tracker.onDown(1_000L + 351L))
        assertEquals(1_351L, tracker.lastDownTime)
    }

    @Test
    fun tripleTapDoesNotRepeatDoubleUntilNextSingle() {
        val tracker = CrownStickTapTracker()
        assertFalse(tracker.onDown(1_000L))
        assertTrue(tracker.onDown(1_100L))
        assertFalse(tracker.onDown(1_200L))
        assertTrue(tracker.onDown(1_550L))
        assertEquals(1_550L, tracker.lastDownTime)
    }

    @Test
    fun resetClearsTimeAndDoubleState() {
        val tracker = CrownStickTapTracker()
        assertFalse(tracker.onDown(1_000L))
        assertTrue(tracker.onDown(1_100L))
        tracker.reset()
        assertEquals(0L, tracker.lastDownTime)
        assertFalse(tracker.onDown(1_200L))
        assertEquals(1_200L, tracker.lastDownTime)
    }

    @Test
    fun resetAfterSingleClearsDoubleRecord() {
        val tracker = CrownStickTapTracker()
        assertFalse(tracker.onDown(1_000L))
        tracker.reset()
        assertEquals(0L, tracker.lastDownTime)
        assertFalse(tracker.onDown(1_050L))
    }

    @Test
    fun zeroTimestampIsTreatedAsNoPreviousDown() {
        val tracker = CrownStickTapTracker()
        assertFalse(tracker.onDown(0L))
        assertEquals(0L, tracker.lastDownTime)
        assertFalse(tracker.onDown(100L))
        assertEquals(100L, tracker.lastDownTime)
    }

    @Test
    fun instancesAreIndependent() {
        val first = CrownStickTapTracker()
        val second = CrownStickTapTracker()
        assertFalse(first.onDown(1_000L))
        assertFalse(second.onDown(1_050L))
        assertEquals(1_000L, first.lastDownTime)
        assertEquals(1_050L, second.lastDownTime)
        assertTrue(first.onDown(1_200L))
        assertTrue(second.onDown(1_300L))
        first.reset()
        assertEquals(0L, first.lastDownTime)
        assertEquals(1_300L, second.lastDownTime)
    }

    @Test
    fun longPressStillRecordsTimeForDeadZone() {
        val tracker = CrownStickTapTracker()
        assertFalse(tracker.onDown(1_000L))
        assertFalse(tracker.onDown(2_000L))
        assertEquals(2_000L, tracker.lastDownTime)
    }
}
