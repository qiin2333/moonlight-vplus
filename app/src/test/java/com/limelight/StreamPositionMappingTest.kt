package com.limelight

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

    @Test fun offscreenAbsoluteTouchIsSuppressedButTrackpadInputIsPreserved() {
        assertTrue(shouldSuppressAbsoluteTouchForOffscreenStream(true, false, true, false))
        assertFalse(shouldSuppressAbsoluteTouchForOffscreenStream(false, false, true, false))
        assertFalse(shouldSuppressAbsoluteTouchForOffscreenStream(true, true, true, false))
        assertFalse(shouldSuppressAbsoluteTouchForOffscreenStream(true, false, true, true))
        assertFalse(shouldSuppressAbsoluteTouchForOffscreenStream(true, false, false, false))
    }

    @Test fun localGestureGetsFirstChanceBeforeOffscreenTouchSuppression() {
        val calls = mutableListOf<String>()
        assertTrue(routeLocalGestureBeforeOffscreenSuppression(
            shouldSuppressOffscreenTouch = true,
            tryStartLocalGesture = { calls += "gesture"; true },
            suppressOffscreenTouch = { calls += "suppress" }
        ))
        assertEquals(listOf("gesture"), calls)

        calls.clear()
        assertTrue(routeLocalGestureBeforeOffscreenSuppression(
            shouldSuppressOffscreenTouch = true,
            tryStartLocalGesture = { calls += "gesture"; false },
            suppressOffscreenTouch = { calls += "suppress" }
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
