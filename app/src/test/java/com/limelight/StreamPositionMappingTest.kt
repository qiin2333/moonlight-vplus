package com.limelight

import android.view.MotionEvent
import com.limelight.binding.input.touch.TouchpadScrollScaler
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

    @Test fun scalesPhoneCoordinatesToAnExternalStreamViewport() {
        assertArrayEquals(
            floatArrayOf(1920f, 1080f),
            scalePositionBetweenViewports(960f, 540f, 1920, 1080, 3840, 2160),
            0.00001f
        )
        assertArrayEquals(
            floatArrayOf(0f, 0f),
            scalePositionBetweenViewports(10f, 20f, 0, 1080, 3840, 2160),
            0f
        )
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
        val outsideDown = guard.evaluate(
            MotionEvent.ACTION_DOWN, boundsCheckEnabled = true, touchOutsideStream = true
        )
        assertTrue(outsideDown.shouldSuppress)
        assertTrue(outsideDown.suppressionStarted)
        val secondPointer = guard.evaluate(
            MotionEvent.ACTION_POINTER_DOWN, boundsCheckEnabled = true, touchOutsideStream = false
        )
        assertTrue(secondPointer.shouldSuppress)
        assertFalse(secondPointer.suppressionStarted)
        assertTrue(guard.evaluate(
            MotionEvent.ACTION_MOVE, boundsCheckEnabled = true, touchOutsideStream = false
        ).shouldSuppress)
        assertTrue(guard.evaluate(
            MotionEvent.ACTION_POINTER_UP, boundsCheckEnabled = true, touchOutsideStream = false
        ).shouldSuppress)
        assertTrue(guard.evaluate(
            MotionEvent.ACTION_UP, boundsCheckEnabled = true, touchOutsideStream = false
        ).shouldSuppress)
        assertFalse(guard.evaluate(
            MotionEvent.ACTION_DOWN, boundsCheckEnabled = true, touchOutsideStream = false
        ).shouldSuppress)
        assertTrue(guard.evaluate(
            MotionEvent.ACTION_POINTER_DOWN, boundsCheckEnabled = true, touchOutsideStream = true
        ).shouldSuppress)
        assertTrue(guard.evaluate(
            MotionEvent.ACTION_CANCEL, boundsCheckEnabled = true, touchOutsideStream = false
        ).shouldSuppress)
        assertFalse(guard.evaluate(
            MotionEvent.ACTION_DOWN, boundsCheckEnabled = true, touchOutsideStream = false
        ).shouldSuppress)
    }

    @Test fun suppressedSequenceEndsEvenWhenItsFinalEventUsesAnExemptInputRoute() {
        val guard = OutsideStreamTouchSequenceGuard()
        assertTrue(guard.evaluate(
            MotionEvent.ACTION_DOWN, boundsCheckEnabled = true, touchOutsideStream = true
        ).shouldSuppress)

        // The route can change to local pan/zoom or trackpad mode before ACTION_UP.
        assertTrue(guard.evaluate(
            MotionEvent.ACTION_UP, boundsCheckEnabled = false, touchOutsideStream = false
        ).shouldSuppress)
        assertFalse(guard.evaluate(
            MotionEvent.ACTION_DOWN, boundsCheckEnabled = false, touchOutsideStream = true
        ).shouldSuppress)
        assertFalse(guard.evaluate(
            MotionEvent.ACTION_MOVE, boundsCheckEnabled = true, touchOutsideStream = false
        ).shouldSuppress)
    }

    @Test fun boundsCheckFindsOutsideHistoricalSamplesInBatchedMotionEvents() {
        val samplesByPointer = listOf(
            listOf(130f, 90f, 90f),
            listOf(90f, 90f, 90f)
        )
        fun isOutside(pointer: Int, sample: Int) =
            samplesByPointer[pointer][if (sample == CURRENT_MOTION_SAMPLE) 2 else sample] > 120f

        assertTrue(hasOutsideMotionEventSample(
            historySize = 2, pointerCount = 2, isOutside = ::isOutside
        ))
        val insideSamplesByPointer = List(2) { List(3) { 90f } }
        assertFalse(hasOutsideMotionEventSample(historySize = 2, pointerCount = 2) { pointer, sample ->
            insideSamplesByPointer[pointer][if (sample == CURRENT_MOTION_SAMPLE) 2 else sample] > 120f
        })
    }

    @Test fun secondaryTouchScrollPreservesBatchedDeltasAndCanTrackWithoutEmitting() {
        val tracker = SecondaryTouchScrollTracker()
        val sentScroll = mutableListOf<Float>()
        tracker.begin(100f)
        tracker.move(
            historySize = 2,
            historicalY = { index -> listOf(90f, 75f)[index] },
            currentY = 60f,
            emitScroll = true,
            sendScroll = sentScroll::add
        )
        assertEquals(listOf(-10f, -15f, -15f), sentScroll)

        sentScroll.clear()
        tracker.move(
            historySize = 1,
            historicalY = { 45f },
            currentY = 30f,
            emitScroll = false,
            sendScroll = sentScroll::add
        )
        assertTrue(sentScroll.isEmpty())
        tracker.move(
            historySize = 0,
            historicalY = { error("No history expected") },
            currentY = 20f,
            emitScroll = true,
            sendScroll = sentScroll::add
        )
        assertEquals(listOf(-10f), sentScroll)
    }

    @Test fun fractionalOutsideScrollDeltasAccumulateUntilAWholeWheelUnitIsReady() {
        val tracker = SecondaryTouchScrollTracker()
        val scaler = TouchpadScrollScaler()
        val sentScroll = mutableListOf<Short>()
        tracker.begin(100f)

        repeat(4) { step ->
            tracker.move(
                historySize = 0,
                historicalY = { error("No history expected") },
                currentY = 100f - (step + 1) * 0.25f,
                emitScroll = true
            ) { deltaY ->
                scaler.sendWheelUnits(deltaY.toDouble() * 3) { sentScroll += it }
            }
        }

        assertEquals(-3, sentScroll.sumOf { it.toInt() })
    }

    @Test fun resettingOutsideScrollAfterManualPanZoomDropsTheOldBaselineAndRemainder() {
        val tracker = SecondaryTouchScrollTracker()
        val scaler = TouchpadScrollScaler()
        val sentScroll = mutableListOf<Short>()
        tracker.begin(100f)
        scaler.sendWheelUnits(0.75) { sentScroll += it }

        tracker.reset()
        scaler.reset()
        tracker.move(
            historySize = 0,
            historicalY = { error("No history expected") },
            currentY = 10f,
            emitScroll = true
        ) { deltaY -> scaler.sendWheelUnits(deltaY.toDouble() * 3) { sentScroll += it } }
        assertTrue(sentScroll.isEmpty())

        tracker.move(
            historySize = 0,
            historicalY = { error("No history expected") },
            currentY = 9f,
            emitScroll = true
        ) { deltaY -> scaler.sendWheelUnits(deltaY.toDouble() * 3) { sentScroll += it } }
        assertEquals(listOf<Short>(-3), sentScroll)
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
