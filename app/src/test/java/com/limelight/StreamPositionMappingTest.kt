package com.limelight

import android.view.MotionEvent
import com.limelight.utils.isContentFullyOffscreen
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamPositionMappingTest {
    @Test fun mapsTranslatedAndScaledScreenCoordinates() {
        assertArrayEquals(floatArrayOf(0.5f, 0.5f),
            normalizeStreamPosition(300f, 100f, -100f, -100f, 2f, 2f, 400, 200), 0.00001f)
    }

    @Test fun mapsCoordinatesAlreadyRelativeToTheStream() {
        assertArrayEquals(floatArrayOf(0.25f, 0.75f),
            normalizeStreamPosition(100f, 150f, 0f, 0f, 1f, 1f, 400, 200), 0.00001f)
    }

    @Test fun clampsOutsideBoundsAndHandlesInvalidDimensions() {
        assertArrayEquals(floatArrayOf(0f, 1f),
            normalizeStreamPosition(-10f, 300f, 0f, 0f, 1f, 1f, 400, 200), 0.00001f)
        assertArrayEquals(floatArrayOf(0f, 0f),
            normalizeStreamPosition(10f, 20f, 0f, 0f, 0f, 1f, 400, 200), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f),
            normalizeStreamPosition(10f, 20f, 0f, 0f, 1f, 1f, 0, 200), 0f)
    }

    @Test fun absoluteTouchOutsideStreamIsSuppressedButTrackpadInputIsPreserved() {
        assertTrue(shouldSuppressAbsoluteTouchOutsideStream(true, false, true, false))
        assertFalse(shouldSuppressAbsoluteTouchOutsideStream(false, false, true, false))
        assertFalse(shouldSuppressAbsoluteTouchOutsideStream(true, true, true, false))
        assertFalse(shouldSuppressAbsoluteTouchOutsideStream(true, false, true, true))
        assertFalse(shouldSuppressAbsoluteTouchOutsideStream(true, false, false, false))
    }

    @Test fun detectsBlankSpaceAroundScaledAndPannedContent() {
        // A 0.5x stream occupies only this rectangle, leaving letterbox space around it.
        assertTrue(isPointInsideTransformedStream(200f, 130f, 100f, 80f, 0.5f, 0.5f, 400, 200))
        assertFalse(isPointInsideTransformedStream(99f, 130f, 100f, 80f, 0.5f, 0.5f, 400, 200))
        assertFalse(isPointInsideTransformedStream(200f, 181f, 100f, 80f, 0.5f, 0.5f, 400, 200))

        // A stream panned left still contains the visible point at x=-1; the blank area after
        // its right edge must not map to the remote edge.
        assertTrue(isPointInsideTransformedStream(-1f, 100f, -30f, 20f, 1f, 1f, 400, 200))
        assertTrue(isPointInsideTransformedStream(0f, 100f, -30f, 20f, 1f, 1f, 400, 200))
        assertFalse(isPointInsideTransformedStream(371f, 100f, -30f, 20f, 1f, 1f, 400, 200))
        assertFalse(isPointInsideTransformedStream(29f, 100f, 30f, 20f, 1f, 1f, 400, 200))
        assertTrue(isPointInsideTransformedStream(30f, 100f, 30f, 20f, 1f, 1f, 400, 200))
        assertFalse(isPointInsideTransformedStream(1f, 1f, 0f, 0f, 0f, 1f, 400, 200))
    }

    @Test fun edgeToleranceLetsCoarseTouchesNearTheStreamBorderReachTheEdge() {
        val tolerancePx = 24f
        assertTrue(isPointInsideTransformedStream(
            76f, 130f, 100f, 80f, 0.5f, 0.5f, 400, 200, tolerancePx
        ))
        assertArrayEquals(floatArrayOf(0f, 0.5f),
            normalizeStreamPosition(76f, 130f, 100f, 80f, 0.5f, 0.5f, 400, 200), 0.00001f)
        assertFalse(isPointInsideTransformedStream(
            75f, 130f, 100f, 80f, 0.5f, 0.5f, 400, 200, tolerancePx
        ))
        assertTrue(isPointInsideTransformedStream(
            312f, 130f, 100f, 80f, 0.5f, 0.5f, 400, 200, tolerancePx
        ))
        assertFalse(isPointInsideTransformedStream(
            325f, 130f, 100f, 80f, 0.5f, 0.5f, 400, 200, tolerancePx
        ))
    }

    @Test fun outsideTouchSuppressesItsWholeSequenceThenAllowsNextTap() {
        val guard = OutsideStreamTouchSequenceGuard()
        assertTrue(guard.shouldSuppress(MotionEvent.ACTION_DOWN, touchOutsideStream = true))
        assertTrue(guard.shouldSuppress(MotionEvent.ACTION_POINTER_DOWN, touchOutsideStream = false))
        assertTrue(guard.shouldSuppress(MotionEvent.ACTION_MOVE, touchOutsideStream = false))
        assertTrue(guard.shouldSuppress(MotionEvent.ACTION_POINTER_UP, touchOutsideStream = false))
        assertTrue(guard.shouldSuppress(MotionEvent.ACTION_UP, touchOutsideStream = false))
        assertFalse(guard.shouldSuppress(MotionEvent.ACTION_DOWN, touchOutsideStream = false))
        assertTrue(guard.shouldSuppress(MotionEvent.ACTION_POINTER_DOWN, touchOutsideStream = true))
        assertTrue(guard.shouldSuppress(MotionEvent.ACTION_CANCEL, touchOutsideStream = false))
        assertFalse(guard.shouldSuppress(MotionEvent.ACTION_DOWN, touchOutsideStream = false))
    }

    @Test fun touchToWheelScrollSkipsBlankSpacePointerMovesButKeepsOtherRoutes() {
        assertFalse(shouldSendTouchPositionForWheelScroll(
            usesInternalStreamTransform = true,
            touchInsideStream = false
        ))
        assertTrue(shouldSendTouchPositionForWheelScroll(
            usesInternalStreamTransform = true,
            touchInsideStream = true
        ))
        assertTrue(shouldSendTouchPositionForWheelScroll(
            usesInternalStreamTransform = false,
            touchInsideStream = false
        ))
    }

    @Test fun localGestureGetsFirstChanceBeforeOutsideStreamSuppression() {
        val calls = mutableListOf<String>()
        assertTrue(routeLocalGestureBeforeOutsideStreamSuppression(
            shouldSuppressOutsideStreamTouch = true,
            tryStartLocalGesture = { calls += "gesture"; true },
            suppressTouchSequence = { calls += "suppress" }
        ))
        assertEquals(listOf("gesture"), calls)

        calls.clear()
        assertTrue(routeLocalGestureBeforeOutsideStreamSuppression(
            shouldSuppressOutsideStreamTouch = true,
            tryStartLocalGesture = { calls += "gesture"; false },
            suppressTouchSequence = { calls += "suppress" }
        ))
        assertEquals(listOf("gesture", "suppress"), calls)
    }

    @Test fun streamVisibilityRequiresNoIntersectionWithViewport() {
        assertTrue(isContentFullyOffscreen(-400f, 10f, 300f, 200f, 300f, 200f))
        assertTrue(isContentFullyOffscreen(10f, 200f, 300f, 200f, 300f, 200f))
        assertFalse(isContentFullyOffscreen(-299f, 10f, 300f, 200f, 300f, 200f))
        assertFalse(isContentFullyOffscreen(299f, 10f, 300f, 200f, 300f, 200f))
        assertFalse(isContentFullyOffscreen(0f, 0f, 0f, 200f, 300f, 200f))
    }
}
