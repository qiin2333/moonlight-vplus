package com.limelight.binding.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StylusMouseGestureTest {
    private class FakeScheduler : StylusTimerScheduler {
        private data class Entry(val token: String, val dueAt: Long, val action: () -> Unit)
        private val entries = mutableListOf<Entry>()
        var now = 0L
            private set

        override fun schedule(token: String, delayMs: Long, action: () -> Unit) {
            cancel(token)
            entries.add(Entry(token, now + delayMs, action))
        }

        override fun cancel(token: String) {
            entries.removeAll { it.token == token }
        }

        fun advanceBy(ms: Long) {
            val target = now + ms
            while (true) {
                val next = entries.filter { it.dueAt <= target }.minByOrNull { it.dueAt } ?: break
                entries.remove(next)
                now = next.dueAt
                next.action()
            }
            now = target
        }

        fun hasPending(token: String): Boolean = entries.any { it.token == token }
    }

    private class RecordingSink : StylusMouseSink {
        val events = mutableListOf<String>()
        override fun moveMouse(x: Int, y: Int) {
            events += "move($x,$y)"
        }

        override fun setButton(button: StylusMouseButton, down: Boolean) {
            val name = if (button == StylusMouseButton.PRIMARY) "L" else "R"
            events += name + if (down) "down" else "up"
        }

        override fun hapticFeedback() {
            events += "haptic"
        }
    }

    private fun newGesture(sink: RecordingSink, scheduler: FakeScheduler): StylusMouseGesture =
        StylusMouseGesture(sink = sink, scheduler = scheduler, touchSlopPx = 10f)

    @Test
    fun tapSendsPositionThen35msLeftClickPulse() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        gesture.onUp(100, 100)

        assertEquals(listOf("move(100,100)", "move(100,100)", "Ldown"), sink.events)
        assertTrue(gesture.isLeftDown)
        assertTrue(scheduler.hasPending("left_up"))

        scheduler.advanceBy(34)
        assertEquals(listOf("move(100,100)", "move(100,100)", "Ldown"), sink.events)

        scheduler.advanceBy(1)
        assertEquals(listOf("move(100,100)", "move(100,100)", "Ldown", "Lup"), sink.events)
        assertFalse(gesture.isLeftDown)

        scheduler.advanceBy(200)
        assertEquals(4, sink.events.size)
    }

    @Test
    fun newDownPreemptsPendingLeftPulseBeforeMoving() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        gesture.onUp(100, 100)
        scheduler.advanceBy(10)
        gesture.onDown(300, 300)

        assertEquals(
            listOf("move(100,100)", "move(100,100)", "Ldown", "Lup", "move(300,300)"),
            sink.events
        )
        assertFalse(gesture.isLeftDown)
        assertFalse(scheduler.hasPending("left_up"))

        scheduler.advanceBy(100)
        assertEquals(5, sink.events.size)

        gesture.onUp(300, 300)
        assertEquals(
            listOf(
                "move(100,100)", "move(100,100)", "Ldown", "Lup",
                "move(300,300)", "move(300,300)", "Ldown"
            ),
            sink.events
        )
    }

    @Test
    fun tapThenImmediateDragPreemptsPulseAndStartsDrag() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        gesture.onUp(100, 100)
        scheduler.advanceBy(10)
        gesture.onDown(200, 200)
        gesture.onMove(225, 200)

        assertEquals(
            listOf(
                "move(100,100)", "move(100,100)", "Ldown", "Lup",
                "move(200,200)", "move(200,200)", "Ldown", "move(225,200)"
            ),
            sink.events
        )
        assertTrue(gesture.isLeftDown)
        assertFalse(scheduler.hasPending("left_up"))
        assertFalse(scheduler.hasPending("long_press"))

        scheduler.advanceBy(1000)
        assertEquals(8, sink.events.size)
    }

    @Test
    fun moveWithinSlopStaysPendingAndLongPressTriggersRightPulse() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        gesture.onMove(106, 106) // distance ~8.49 <= 10
        scheduler.advanceBy(449)
        assertEquals(listOf("move(100,100)"), sink.events)

        scheduler.advanceBy(1)
        assertEquals(listOf("move(100,100)", "haptic", "Rdown"), sink.events)
        assertTrue(gesture.isRightDown)
        assertTrue(scheduler.hasPending("right_up"))

        scheduler.advanceBy(39)
        assertEquals(3, sink.events.size)
        scheduler.advanceBy(1)
        assertEquals(listOf("move(100,100)", "haptic", "Rdown", "Rup"), sink.events)
        assertFalse(gesture.isRightDown)

        // Movement after right trigger is ignored; pen up must not click left.
        gesture.onMove(300, 300)
        gesture.onUp(300, 300)
        assertEquals(4, sink.events.size)
        assertEquals(StylusMouseGesture.Phase.IDLE, gesture.phase)
    }

    @Test
    fun penUpDuringRightPulseReleasesRightImmediately() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        scheduler.advanceBy(450)
        assertEquals(listOf("move(100,100)", "haptic", "Rdown"), sink.events)

        scheduler.advanceBy(10)
        gesture.onUp(100, 100)

        assertEquals(listOf("move(100,100)", "haptic", "Rdown", "Rup"), sink.events)
        assertFalse(scheduler.hasPending("right_up"))
        scheduler.advanceBy(100)
        assertEquals(4, sink.events.size)
    }

    @Test
    fun dragBeforeLongPressCancelsTimerAndReleasesOnUp() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        gesture.onMove(120, 100)
        assertTrue(gesture.isLeftDown)
        assertEquals(StylusMouseGesture.Phase.DRAG, gesture.phase)

        scheduler.advanceBy(600)
        assertEquals(listOf("move(100,100)", "move(100,100)", "Ldown", "move(120,100)"), sink.events)

        gesture.onMove(160, 120)
        gesture.onUp(170, 120)
        assertEquals(
            listOf(
                "move(100,100)", "move(100,100)", "Ldown", "move(120,100)",
                "move(160,120)", "move(170,120)", "Lup"
            ),
            sink.events
        )
        assertFalse(gesture.isLeftDown)
        assertEquals(StylusMouseGesture.Phase.IDLE, gesture.phase)
    }

    @Test
    fun releaseAllFlushesPendingLeftPulseImmediately() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        gesture.onUp(100, 100)
        scheduler.advanceBy(5)
        gesture.releaseAll("test")

        assertEquals(listOf("move(100,100)", "move(100,100)", "Ldown", "Lup"), sink.events)
        assertFalse(scheduler.hasPending("left_up"))
        scheduler.advanceBy(200)
        assertEquals(4, sink.events.size)
    }

    @Test
    fun releaseAllFlushesPendingRightPulseImmediately() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        scheduler.advanceBy(450)
        scheduler.advanceBy(5)
        gesture.releaseAll("pause")

        assertEquals(listOf("move(100,100)", "haptic", "Rdown", "Rup"), sink.events)
        assertFalse(scheduler.hasPending("right_up"))
        scheduler.advanceBy(200)
        assertEquals(4, sink.events.size)
    }

    @Test
    fun cancelAndStaleDownNeverLeaveButtonsHeld() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        gesture.onMove(130, 100)
        assertTrue(gesture.isLeftDown)

        gesture.onCancel()
        assertFalse(gesture.isLeftDown)
        assertEquals("Lup", sink.events.last())

        // Stale down without up from a previous gesture releases the held left button first.
        sink.events.clear()
        gesture.onDown(50, 50)
        gesture.onMove(90, 50)
        gesture.onDown(200, 200)
        assertEquals(
            listOf("move(50,50)", "move(50,50)", "Ldown", "move(90,50)", "Lup", "move(200,200)"),
            sink.events
        )
    }

    @Test
    fun hoverOnlyMovesMouseWhenIdle() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onHover(10, 20)
        gesture.onHover(30, 40)
        assertEquals(listOf("move(10,20)", "move(30,40)"), sink.events)

        gesture.onDown(30, 40)
        gesture.onMove(100, 40)
        val beforeHover = sink.events.size
        gesture.onHover(200, 200)
        assertEquals(beforeHover, sink.events.size)
    }

    @Test
    fun hoverDuringPendingTapPulseReleasesButtonBeforeMoving() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(100, 100)
        gesture.onUp(100, 100)
        scheduler.advanceBy(10)
        assertTrue(gesture.isLeftDown)
        assertTrue(scheduler.hasPending("left_up"))

        gesture.onHover(140, 150)
        assertEquals(
            listOf("move(100,100)", "move(100,100)", "Ldown", "Lup", "move(140,150)"),
            sink.events
        )
        assertFalse(gesture.isLeftDown)
        assertFalse(scheduler.hasPending("left_up"))
        scheduler.advanceBy(200)
        assertEquals(5, sink.events.size)
    }

    @Test
    fun dragStartPressesAtDownPointBeforeMovingToCurrentPosition() {
        val sink = RecordingSink()
        val scheduler = FakeScheduler()
        val gesture = newGesture(sink, scheduler)

        gesture.onDown(10, 20)
        gesture.onMove(80, 90)

        assertEquals(
            listOf("move(10,20)", "move(10,20)", "Ldown", "move(80,90)"),
            sink.events
        )
        assertTrue(gesture.isLeftDown)
    }
}
