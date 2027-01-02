package com.limelight.binding.input

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StylusPointerSplitTest {
    @Test
    fun fingerAddedFirstAfterStylusBecomesFingerActionDown() {
        // pointers: [stylus, finger]; action POINTER_DOWN at index 1
        val action = computeFingerOnlyAction(StylusMotionActions.POINTER_DOWN, 1, 2) { it == 0 }
        assertEquals(FingerOnlyAction(StylusMotionActions.DOWN, 0), action)
    }

    @Test
    fun secondFingerAfterStylusBecomesFingerPointerDown() {
        // pointers: [stylus, finger1, finger2]; action POINTER_DOWN at index 2
        val action = computeFingerOnlyAction(StylusMotionActions.POINTER_DOWN, 2, 3) { it == 0 }
        assertEquals(FingerOnlyAction(StylusMotionActions.POINTER_DOWN, 1), action)
    }

    @Test
    fun stylusAddedWhileFingerDownProducesNoFingerAction() {
        // pointers: [finger, stylus]; action POINTER_DOWN at index 1 (stylus)
        val action = computeFingerOnlyAction(StylusMotionActions.POINTER_DOWN, 1, 2) { it == 1 }
        assertNull(action)
    }

    @Test
    fun lastFingerLiftingWhileStylusRemainsBecomesActionUp() {
        // pointers: [finger, stylus]; finger lifts -> pointer up at index 0
        val first = computeFingerOnlyAction(StylusMotionActions.POINTER_UP, 0, 2) { it == 1 }
        assertEquals(FingerOnlyAction(StylusMotionActions.UP, 0), first)

        // pointers: [stylus, finger]; finger lifts -> pointer up at index 1
        val second = computeFingerOnlyAction(StylusMotionActions.POINTER_UP, 1, 2) { it == 0 }
        assertEquals(FingerOnlyAction(StylusMotionActions.UP, 0), second)
    }

    @Test
    fun fingerUpWithAnotherFingerRemainingStaysPointerUpWithAdjustedIndex() {
        // pointers: [finger1, finger2, stylus]; finger1 up -> finger index among fingers = 0
        val first = computeFingerOnlyAction(StylusMotionActions.POINTER_UP, 0, 3) { it == 2 }
        assertEquals(FingerOnlyAction(StylusMotionActions.POINTER_UP, 0), first)

        // finger2 up (index 1) -> adjusted finger index 1
        val second = computeFingerOnlyAction(StylusMotionActions.POINTER_UP, 1, 3) { it == 2 }
        assertEquals(FingerOnlyAction(StylusMotionActions.POINTER_UP, 1), second)
    }

    @Test
    fun stylusLiftingWhileFingerRemainsProducesNoFingerAction() {
        // pointers: [finger, stylus]; stylus lifts at index 1
        val action = computeFingerOnlyAction(StylusMotionActions.POINTER_UP, 1, 2) { it == 1 }
        assertNull(action)
    }

    @Test
    fun pureStylusEventsAreNotForwardedToFingers() {
        assertNull(computeFingerOnlyAction(StylusMotionActions.DOWN, 0, 1) { it == 0 })
        assertNull(computeFingerOnlyAction(StylusMotionActions.UP, 0, 1) { it == 0 })
        assertNull(computeFingerOnlyAction(StylusMotionActions.MOVE, 0, 1) { it == 0 })
        assertNull(computeFingerOnlyAction(StylusMotionActions.CANCEL, 0, 1) { it == 0 })
    }

    @Test
    fun moveAndCancelForwardWhenFingersRemain() {
        // pointers: [stylus, finger]; move
        val move = computeFingerOnlyAction(StylusMotionActions.MOVE, 0, 2) { it == 0 }
        assertEquals(FingerOnlyAction(StylusMotionActions.MOVE, 0), move)

        val cancel = computeFingerOnlyAction(StylusMotionActions.CANCEL, 0, 2) { it == 0 }
        assertEquals(FingerOnlyAction(StylusMotionActions.CANCEL, 0), cancel)
    }

    @Test
    fun pointerIdAllocatorUsesNonNegativeNonFingerIdsAndRecyclesMap() {
        val allocator = StylusPointerIdAllocator()
        val first = allocator.acquire(0)
        val second = allocator.acquire(1)
        assertTrue(first >= StylusPointerIdAllocator.STYLUS_HOST_POINTER_BASE)
        assertTrue(second >= StylusPointerIdAllocator.STYLUS_HOST_POINTER_BASE)
        assertNotEquals(first, second)
        assertEquals(first, allocator.acquire(0))

        assertEquals(first, allocator.release(0))
        assertNull(allocator.activeFor(0))
        assertEquals(listOf(second), allocator.activeIds())

        val cleared = allocator.clear()
        assertEquals(listOf(second), cleared)
        assertTrue(allocator.activeIds().isEmpty())

        allocator.reset()
        assertEquals(StylusPointerIdAllocator.STYLUS_HOST_POINTER_BASE, allocator.acquire(5))
    }

    @Test
    fun normalizedPixelConversionClampsToValidRange() {
        assertArrayEquals(intArrayOf(0, 0), normalizedToStreamPixel(floatArrayOf(0f, 0f), 100, 50))
        assertArrayEquals(intArrayOf(99, 49), normalizedToStreamPixel(floatArrayOf(1f, 1f), 100, 50))
        assertArrayEquals(intArrayOf(0, 0), normalizedToStreamPixel(floatArrayOf(-2f, -3f), 100, 50))
        assertArrayEquals(intArrayOf(99, 49), normalizedToStreamPixel(floatArrayOf(4f, 7f), 100, 50))
        assertArrayEquals(intArrayOf(0, 0), normalizedToStreamPixel(floatArrayOf(0.5f, 0.5f), 0, 50))
        assertArrayEquals(intArrayOf(0, 0), normalizedToStreamPixel(floatArrayOf(0.5f, 0.5f), 100, 0))
    }
}
