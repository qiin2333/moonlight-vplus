package com.limelight.binding.input.touch

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.utils.PanZoomHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThreeFingerPanZoomGestureTest {
    private data class Contact(
        val id: Int,
        val x: Float,
        val y: Float = 200f,
        val toolType: Int = MotionEvent.TOOL_TYPE_FINGER
    )
    private val contacts = listOf(Contact(5, 200f), Contact(2, 300f), Contact(9, 400f))

    private class Harness(panZoom: (MotionEvent) -> Unit = {}) {
        val events = mutableListOf<String>()
        var keyboardCount = 0
        val gesture = ThreeFingerPanZoomGesture(
            movementThreshold = 20f,
            cancelHostTouches = { events += "cancel-host" },
            panZoom = { events += "pan-${it.actionMasked}"; panZoom(it) },
            toggleKeyboard = { keyboardCount++ }
        )
    }

    @Test
    fun onlyThirdPointerDownStartsOwnershipAndCancelsHostOnce() {
        val h = Harness()
        assertFalse(send(h, MotionEvent.ACTION_DOWN, 0, contacts.take(1)))
        assertFalse(send(h, MotionEvent.ACTION_POINTER_DOWN, 10, contacts.take(2), actionIndex = 1))
        assertFalse(send(h, MotionEvent.ACTION_MOVE, 20, contacts))
        assertTrue(start(h))
        assertEquals(listOf("cancel-host", "pan-${MotionEvent.ACTION_DOWN}",
            "pan-${MotionEvent.ACTION_POINTER_DOWN}", "pan-${MotionEvent.ACTION_POINTER_DOWN}"), h.events)
        send(h, MotionEvent.ACTION_MOVE, 110, contacts)
        assertEquals(1, h.events.count { it == "cancel-host" })
    }

    @Test
    fun startsWhenTheFirstObservedPointerDownAlreadyHasFourContacts() {
        val h = Harness()
        val fourContacts = contacts + Contact(11, 500f)
        assertTrue(send(h, MotionEvent.ACTION_POINTER_DOWN, 100, fourContacts, actionIndex = 3, tap = null))
        assertEquals(1, h.events.count { it == "cancel-host" })
        assertTrue(send(h, MotionEvent.ACTION_CANCEL, 150, fourContacts, tap = null))
        assertReleased(h)
    }

    @Test
    fun detectorDownSequencePreservesPointerIdsWhenNewContactIsNotLast() {
        val frames = mutableListOf<Pair<Int, List<Int>>>()
        val h = Harness { event ->
            frames += event.action to (0 until event.pointerCount).map(event::getPointerId)
        }
        send(h, MotionEvent.ACTION_POINTER_DOWN, 100, contacts, actionIndex = 1)
        assertEquals(listOf(5), frames[0].second)
        assertEquals(MotionEvent.ACTION_DOWN, frames[0].first)
        assertEquals(listOf(5, 9), frames[1].second)
        assertEquals(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), frames[1].first)
        assertEquals(listOf(5, 2, 9), frames[2].second)
    }

    @Test
    fun softBoundsLimitRunawayPanAndAllowFullyOffscreen() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val density = context.resources.displayMetrics.density
            val width = (800 * density).toInt()
            val height = (600 * density).toInt()
            val parent = FrameLayout(context)
            val stream = View(context)
            val cursor = View(context)
            parent.addView(stream, FrameLayout.LayoutParams(width, height))
            parent.addView(cursor, FrameLayout.LayoutParams(width, height))
            parent.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            parent.layout(0, 0, width, height)
            val panZoom = PanZoomHandler(context, stream, cursor) {}
            panZoom.handleSurfaceChange()
            val h = Harness(panZoom::handleTouchEvent)
            val baseTime = SystemClock.uptimeMillis()
            fun points(left: Float, middle: Float, right: Float) = listOf(
                Contact(5, left * density, 200 * density),
                Contact(2, middle * density, 200 * density),
                Contact(9, right * density, 200 * density)
            )
            send(h, MotionEvent.ACTION_POINTER_DOWN, 100, points(200f, 300f, 400f), actionIndex = 2, baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 150, points(100f, 300f, 500f), baseTime = baseTime)
            var time = 200L
            var offset = 0f
            repeat(6) {
                offset -= 4000f
                send(h, MotionEvent.ACTION_MOVE, time, points(offset, offset + 200f, offset + 400f), baseTime = baseTime)
                time += 50L
            }
            assertEquals("Runaway pan clamps at one viewport past the edge", -1.5f * width, stream.x, 1f)
            assertTrue("A fully off-screen stream is detected", panZoom.isContentFullyOffscreen())
            panZoom.resetTransform()
            assertFalse("Reset restores the stream to the viewport", panZoom.isContentFullyOffscreen())
            time += 100L
            offset = 0f
            repeat(4) {
                offset += 4000f
                send(h, MotionEvent.ACTION_MOVE, time, points(offset, offset + 200f, offset + 400f), baseTime = baseTime)
                time += 50L
            }
            assertEquals("Runaway pan is bounded on the opposite edge", 1.5f * width, stream.x, 1f)
            assertTrue("Content can fully leave the screen", stream.x >= width)
            assertTrue("The off-screen guard detects the opposite edge", panZoom.isContentFullyOffscreen())
            send(h, MotionEvent.ACTION_CANCEL, time, contacts, baseTime = baseTime)
        }
    }

    @Test
    fun excludedModeDoesNotCaptureOrCancelInput() {
        val h = Harness()
        assertFalse(start(h, enabled = false))
        assertTrue(h.events.isEmpty())
        assertReleased(h)
    }

    @Test
    fun fingersAndStylusCannotClaimPanZoom() {
        val h = Harness()
        for (toolType in listOf(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER)) {
            val mixed = listOf(contacts[0], contacts[1].copy(toolType = toolType), contacts[2])
            assertFalse(send(h, MotionEvent.ACTION_POINTER_DOWN, 100, mixed, actionIndex = 2))
        }
        assertTrue(h.events.isEmpty())
        assertTrue(start(h))
    }

    @Test
    fun stylusJoiningAnOwnedGestureReturnsToPenRoutingAndDrainsFingerEvents() {
        val h = Harness()
        assertTrue(start(h))
        val mixed = contacts + Contact(10, 450f, toolType = MotionEvent.TOOL_TYPE_STYLUS)
        val penDown = event(MotionEvent.ACTION_POINTER_DOWN, 120, mixed, actionIndex = 3)
        assertOwnedRouting(h, penDown, consumed = false, draining = true)
        assertEquals("pan-${MotionEvent.ACTION_CANCEL}", h.events.last())
        val delivered = h.events.toList()

        val penMove = event(MotionEvent.ACTION_MOVE, 130, mixed)
        assertOwnedRouting(h, penMove, consumed = false, draining = true)

        val fingerDownWhilePenIsContacting = event(
            MotionEvent.ACTION_POINTER_DOWN, 140, mixed + Contact(11, 470f), actionIndex = 4
        )
        assertOwnedRouting(h, fingerDownWhilePenIsContacting, consumed = false, draining = true)

        val fingerUpWhilePenIsContacting = event(
            MotionEvent.ACTION_POINTER_UP, 150, mixed + Contact(11, 470f), actionIndex = 4
        )
        assertOwnedRouting(h, fingerUpWhilePenIsContacting, consumed = false, draining = true)

        val penUp = event(MotionEvent.ACTION_POINTER_UP, 160, mixed, actionIndex = 3)
        assertOwnedRouting(h, penUp, consumed = false, draining = true)
        assertTrue(send(h, MotionEvent.ACTION_POINTER_UP, 170, contacts, actionIndex = 2))
        assertTrue(send(h, MotionEvent.ACTION_POINTER_UP, 180, contacts.take(2), actionIndex = 1))
        assertTrue(send(h, MotionEvent.ACTION_UP, 190, contacts.take(1)))
        assertEquals(delivered, h.events)
        assertEquals(0, h.keyboardCount)
        assertReleased(h)
    }

    @Test
    fun settingChangeDoesNotLeakTailAndNextGestureCanBeDisabled() {
        val h = Harness()
        start(h)
        assertTrue(send(h, MotionEvent.ACTION_POINTER_UP, 150, contacts, enabled = false))
        assertTrue(send(h, MotionEvent.ACTION_MOVE, 200, contacts.drop(1), enabled = false))
        assertTrue(send(h, MotionEvent.ACTION_UP, 410, contacts.takeLast(1), enabled = false))
        assertReleased(h)
        assertFalse(start(h, enabled = false))
        assertEquals(0, h.keyboardCount)
    }

    @Test
    fun quickTapTogglesOnceOnlyForTheConfiguredTap() {
        for (tap in listOf<IntRange?>(3..3, null, 4..4)) {
            val h = Harness()
            start(h, tap = tap)
            send(h, MotionEvent.ACTION_POINTER_UP, 150, contacts)
            send(h, MotionEvent.ACTION_POINTER_UP, 170, contacts.drop(1))
            send(h, MotionEvent.ACTION_UP, 180, contacts.takeLast(1))
            assertEquals(if (tap == 3..3) 1 else 0, h.keyboardCount)
            assertReleased(h)
        }
    }

    @Test
    fun largerConfiguredTapTogglesOnlyAfterItsLastContactLands() {
        val four = contacts + Contact(10, 450f)
        val h = Harness()
        start(h, tap = 4..4)
        send(h, MotionEvent.ACTION_POINTER_DOWN, 120, four, actionIndex = 3)
        send(h, MotionEvent.ACTION_POINTER_UP, 150, four, actionIndex = 3)
        send(h, MotionEvent.ACTION_POINTER_UP, 160, four.take(3), actionIndex = 2)
        send(h, MotionEvent.ACTION_POINTER_UP, 170, four.take(2), actionIndex = 1)
        send(h, MotionEvent.ACTION_UP, 180, four.take(1))
        assertEquals(1, h.keyboardCount)

        val tooFew = Harness()
        start(tooFew, tap = 4..4)
        send(tooFew, MotionEvent.ACTION_POINTER_UP, 150, contacts)
        send(tooFew, MotionEvent.ACTION_POINTER_UP, 170, contacts.drop(1))
        send(tooFew, MotionEvent.ACTION_UP, 180, contacts.takeLast(1))
        assertEquals(0, tooFew.keyboardCount)
    }

    @Test
    fun keyboardTapTimeoutStartsWhenConfiguredMinimumArrives() {
        val fourContacts = contacts + Contact(10, 450f)
        val h = Harness()
        start(h, tap = 4..Int.MAX_VALUE)
        send(h, MotionEvent.ACTION_POINTER_DOWN, 350, fourContacts, actionIndex = 3, tap = 4..Int.MAX_VALUE)
        send(h, MotionEvent.ACTION_POINTER_UP, 370, fourContacts, actionIndex = 3, tap = 4..Int.MAX_VALUE)
        send(h, MotionEvent.ACTION_POINTER_UP, 390, contacts, actionIndex = 2, tap = 4..Int.MAX_VALUE)
        send(h, MotionEvent.ACTION_POINTER_UP, 410, contacts.take(2), actionIndex = 1, tap = 4..Int.MAX_VALUE)
        send(h, MotionEvent.ACTION_UP, 430, contacts.take(1), tap = 4..Int.MAX_VALUE)
        assertEquals(1, h.keyboardCount)

        val expired = Harness()
        start(expired, tap = 4..Int.MAX_VALUE)
        send(expired, MotionEvent.ACTION_POINTER_DOWN, 350, fourContacts, actionIndex = 3, tap = 4..Int.MAX_VALUE)
        send(expired, MotionEvent.ACTION_POINTER_UP, 500, fourContacts, actionIndex = 3, tap = 4..Int.MAX_VALUE)
        send(expired, MotionEvent.ACTION_POINTER_UP, 520, contacts, actionIndex = 2, tap = 4..Int.MAX_VALUE)
        send(expired, MotionEvent.ACTION_POINTER_UP, 540, contacts.take(2), actionIndex = 1, tap = 4..Int.MAX_VALUE)
        send(expired, MotionEvent.ACTION_UP, 651, contacts.take(1), tap = 4..Int.MAX_VALUE)
        assertEquals(0, expired.keyboardCount)
    }

    @Test
    fun canceledDs5RouteDoesNotAllowThreeFingerClaim() {
        val h = Harness()
        assertFalse(start(h, ds5RouteCanceled = true))
        assertTrue(h.events.isEmpty())
        assertTrue(start(h, baseTime = 1_300L))
    }

    @Test
    fun openEndedTapKeepsThreeOrMoreContactsWorking() {
        val five = contacts + listOf(Contact(10, 450f), Contact(11, 470f))
        val h = Harness()
        start(h, tap = 3..Int.MAX_VALUE)
        send(h, MotionEvent.ACTION_POINTER_DOWN, 120, contacts + Contact(10, 450f), actionIndex = 3)
        send(h, MotionEvent.ACTION_POINTER_DOWN, 130, five, actionIndex = 4)
        send(h, MotionEvent.ACTION_POINTER_UP, 150, five, actionIndex = 4)
        send(h, MotionEvent.ACTION_POINTER_UP, 160, contacts + Contact(10, 450f), actionIndex = 3)
        send(h, MotionEvent.ACTION_POINTER_UP, 170, contacts, actionIndex = 2)
        send(h, MotionEvent.ACTION_POINTER_UP, 180, contacts.take(2), actionIndex = 1)
        send(h, MotionEvent.ACTION_UP, 190, contacts.take(1))
        assertEquals(1, h.keyboardCount)
    }

    @Test
    fun contactReplacingALiftedOneCancelsLargerTaps() {
        val h = Harness()
        start(h, tap = 4..4)
        send(h, MotionEvent.ACTION_POINTER_UP, 120, contacts, actionIndex = 2)
        send(h, MotionEvent.ACTION_POINTER_DOWN, 130, contacts.take(2) + Contact(10, 400f), actionIndex = 2)
        send(h, MotionEvent.ACTION_POINTER_DOWN, 140,
            contacts.take(2) + listOf(Contact(10, 400f), Contact(11, 420f)), actionIndex = 3)
        send(h, MotionEvent.ACTION_UP, 180, contacts.take(1))
        assertEquals(0, h.keyboardCount)
    }

    @Test
    fun tailMovementUsesPointerIdsAndLiftCoordinates() {
        val h = Harness()
        start(h)
        send(h, MotionEvent.ACTION_POINTER_UP, 140, contacts, actionIndex = 0)
        send(h, MotionEvent.ACTION_POINTER_UP, 160, contacts.drop(1).reversed(), actionIndex = 1)
        send(h, MotionEvent.ACTION_UP, 180, listOf(Contact(9, 450f)))
        assertEquals(0, h.keyboardCount)
    }

    @Test
    fun historicalMovementCannotBeHiddenByReturningToStart() {
        val h = Harness()
        start(h)
        val move = event(MotionEvent.ACTION_MOVE, 150, contacts.map { it.copy(x = it.x + 50) })
        try {
            move.addBatch(1_180, coordinates(contacts), 0)
            assertTrue(h.gesture.handleOwnedEvent(move))
        } finally {
            move.recycle()
        }
        send(h, MotionEvent.ACTION_UP, 200, contacts.takeLast(1))
        assertEquals(0, h.keyboardCount)
    }

    @Test
    fun additionalOrReplacementContactCannotToggleKeyboard() {
        for (extraContacts in listOf(contacts + Contact(10, 500f), contacts.take(2) + Contact(10, 400f))) {
            val h = Harness()
            start(h)
            send(h, MotionEvent.ACTION_POINTER_DOWN, 150, extraContacts, actionIndex = extraContacts.lastIndex)
            send(h, MotionEvent.ACTION_UP, 200, contacts.takeLast(1))
            assertEquals(0, h.keyboardCount)
        }
    }

    @Test
    fun systemCancelReleasesOwnershipWithoutKeyboard() {
        val h = Harness()
        start(h)
        assertTrue(send(h, MotionEvent.ACTION_CANCEL, 150, contacts))
        assertReleased(h)
        assertEquals(1, h.events.count { it == "pan-${MotionEvent.ACTION_CANCEL}" })
        assertEquals(0, h.keyboardCount)
    }

    @Test
    fun captureLossConsumesOldContactsUntilTheLastFingerLifts() {
        val h = Harness()
        assertTrue(start(h))
        h.gesture.cancel()
        h.gesture.cancel()
        assertEquals(1, h.events.count { it == "pan-${MotionEvent.ACTION_CANCEL}" })
        val delivered = h.events.toList()
        val remaining = contacts.take(1)
        val replacement = remaining + Contact(10, 450f)
        assertFalse(send(h, MotionEvent.ACTION_DOWN, 130, remaining, deviceId = 1))
        assertTrue(send(h, MotionEvent.ACTION_POINTER_UP, 140, contacts, actionIndex = 2))
        assertTrue(send(h, MotionEvent.ACTION_POINTER_UP, 150, contacts.take(2), actionIndex = 1))
        assertTrue(send(h, MotionEvent.ACTION_POINTER_DOWN, 160, replacement, actionIndex = 1))
        assertTrue(send(h, MotionEvent.ACTION_POINTER_UP, 170, replacement, actionIndex = 1))
        assertTrue(send(h, MotionEvent.ACTION_UP, 180, remaining))
        assertEquals(delivered, h.events)
        assertEquals(0, h.keyboardCount)
        assertReleased(h)
    }

    @Test
    fun canceledLiftDoesNotToggleKeyboard() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        val h = Harness()
        start(h)
        send(h, MotionEvent.ACTION_POINTER_UP, 150, contacts, flags = MotionEvent.FLAG_CANCELED)
        send(h, MotionEvent.ACTION_UP, 180, contacts.takeLast(1))
        assertEquals(0, h.keyboardCount)
    }

    @Test
    fun newDownResetsGestureWithMissingTerminalEvent() {
        for (captureLost in listOf(false, true)) {
            val h = Harness()
            assertTrue(start(h))
            if (captureLost) h.gesture.cancel()
            assertFalse(send(h, MotionEvent.ACTION_DOWN, 0, contacts.take(1), baseTime = 1_300L))
            assertReleased(h)
            assertEquals(1, h.events.count { it == "pan-${MotionEvent.ACTION_CANCEL}" })
            assertTrue(start(h, baseTime = 1_300L))
        }
    }

    @Test
    fun realAndroidDetectorsScaleAndPanStreamAndCursorTogether() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val density = context.resources.displayMetrics.density
            val width = (800 * density).toInt()
            val height = (600 * density).toInt()
            val parent = FrameLayout(context)
            val stream = View(context)
            val cursor = View(context)
            parent.addView(stream, FrameLayout.LayoutParams(width, height))
            parent.addView(cursor, FrameLayout.LayoutParams(width, height))
            parent.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            parent.layout(0, 0, width, height)
            val panZoom = PanZoomHandler(context, stream, cursor) {}
            panZoom.handleSurfaceChange()
            val h = Harness(panZoom::handleTouchEvent)
            val baseTime = SystemClock.uptimeMillis()
            fun points(left: Float, middle: Float, right: Float) = listOf(
                Contact(5, left * density, 200 * density),
                Contact(2, middle * density, 200 * density),
                Contact(9, right * density, 200 * density)
            )
            send(h, MotionEvent.ACTION_POINTER_DOWN, 100, points(200f, 300f, 400f), actionIndex = 2, baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 200, points(100f, 300f, 500f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 250, points(0f, 300f, 600f), baseTime = baseTime)
            assertTrue("Pinch changes scale", stream.scaleX > 1f)
            val oldX = stream.x
            send(h, MotionEvent.ACTION_MOVE, 280, points(-100f, 300f, 700f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 310, points(-140f, 260f, 660f), baseTime = baseTime)
            assertTrue("Translation follows the three-finger movement", stream.x < oldX)
            assertEquals(stream.scaleX, cursor.scaleX, 0f)
            assertEquals(stream.x, cursor.x, 0f)
            assertEquals(stream.y, cursor.y, 0f)
            send(h, MotionEvent.ACTION_CANCEL, 330, contacts, baseTime = baseTime)
        }
    }

    @Test
    fun realAndroidDetectorCanReachMinimumZoomAboveMinimumSpan() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val density = context.resources.displayMetrics.density
            val width = (1200 * density).toInt()
            val height = (800 * density).toInt()
            val parent = FrameLayout(context)
            val stream = View(context)
            val cursor = View(context)
            parent.addView(stream, FrameLayout.LayoutParams(width, height))
            parent.addView(cursor, FrameLayout.LayoutParams(width, height))
            parent.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            parent.layout(0, 0, width, height)
            val panZoom = PanZoomHandler(context, stream, cursor) {}
            panZoom.handleSurfaceChange()
            val h = Harness(panZoom::handleTouchEvent)
            val baseTime = SystemClock.uptimeMillis()
            fun points(left: Float, middle: Float, right: Float) = listOf(
                Contact(5, left * density, 300 * density),
                Contact(2, middle * density, 300 * density),
                Contact(9, right * density, 300 * density)
            )
            send(h, MotionEvent.ACTION_POINTER_DOWN, 100, points(-900f, 300f, 1500f), actionIndex = 2, baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 150, points(-800f, 300f, 1400f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 200, points(-700f, 300f, 1300f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 250, points(-600f, 300f, 1200f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 300, points(-500f, 300f, 1100f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 350, points(-400f, 300f, 1000f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 400, points(-300f, 300f, 900f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 450, points(-200f, 300f, 800f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 500, points(-100f, 300f, 700f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 550, points(0f, 300f, 600f), baseTime = baseTime)
            send(h, MotionEvent.ACTION_MOVE, 600, points(75f, 300f, 525f), baseTime = baseTime)
            assertEquals("The configured minimum zoom remains reachable", 0.25f, stream.scaleX, 0.01f)
            assertEquals(stream.scaleX, cursor.scaleX, 0f)
            send(h, MotionEvent.ACTION_CANCEL, 650, points(75f, 300f, 525f), baseTime = baseTime)
        }
    }

    private fun assertReleased(h: Harness) {
        assertFalse(send(h, MotionEvent.ACTION_MOVE, 500, contacts, enabled = false))
    }

    private fun assertOwnedRouting(
        h: Harness,
        event: MotionEvent,
        consumed: Boolean,
        draining: Boolean
    ) {
        try {
            assertEquals(consumed, h.gesture.handleOwnedEvent(event))
            assertEquals(draining, h.gesture.isDrainingSequence(event))
        } finally {
            event.recycle()
        }
    }

    private fun start(
        h: Harness,
        enabled: Boolean = true,
        tap: IntRange? = 3..3,
        baseTime: Long = 1_000L,
        ds5RouteCanceled: Boolean = false
    ) = send(
        h, MotionEvent.ACTION_POINTER_DOWN, 100, contacts, actionIndex = 2,
        enabled = enabled, tap = tap, baseTime = baseTime,
        ds5RouteCanceled = ds5RouteCanceled
    )

    private fun send(
        h: Harness,
        action: Int,
        time: Long,
        points: List<Contact>,
        actionIndex: Int = 0,
        enabled: Boolean = true,
        tap: IntRange? = 3..3,
        flags: Int = 0,
        baseTime: Long = 1_000L,
        deviceId: Int = 0,
        ds5RouteCanceled: Boolean = false
    ): Boolean {
        val event = event(action, time, points, actionIndex, flags, baseTime, deviceId)
        return try {
            h.gesture.handleOwnedEvent(event) ||
                (enabled && h.gesture.tryStart(event, tap, ds5RouteCanceled))
        } finally {
            event.recycle()
        }
    }

    private fun coordinates(points: List<Contact>) = points.map {
        MotionEvent.PointerCoords().apply { x = it.x; y = it.y; pressure = 1f; size = 0.1f }
    }.toTypedArray()

    private fun event(
        action: Int,
        time: Long,
        points: List<Contact>,
        actionIndex: Int = 0,
        flags: Int = 0,
        baseTime: Long = 1_000L,
        deviceId: Int = 0
    ) = MotionEvent.obtain(
        baseTime, baseTime + time, action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), points.size,
        points.map { MotionEvent.PointerProperties().apply { id = it.id; toolType = it.toolType } }.toTypedArray(),
        coordinates(points), 0, 0, 1f, 1f, deviceId, 0, InputDevice.SOURCE_TOUCHSCREEN, flags
    )
}
