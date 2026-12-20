package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownSlideContactsTest {

    /**
     * Minimal JVM model mirroring DigitalCommonButton's source ownership and
     * outgoing slide routes without Android MotionEvent/View dependencies.
     */
    private class ButtonHarness(val name: String) {
        val contacts = CrownSlideContacts()
        val targets = CrownSlideTracker<ButtonHarness>()
        val events = mutableListOf<String>()
        private val directKey = Any()

        fun isDirectHeld(): Boolean = contacts.isHeldBy(directKey)
        fun isHeld(): Boolean = contacts.isHeld

        private fun label(source: Any): String =
            if (source === directKey) "direct" else (source as ButtonHarness).name

        private fun press(source: Any) {
            if (!contacts.press(source)) return
            events += "$name:${label(source)}:down"
        }

        private fun release(source: Any) {
            if (!contacts.release(source)) return
            events += "$name:${label(source)}:up"
        }

        fun down() {
            clearOutgoing()
            if (isDirectHeld()) {
                release(directKey)
            }
            press(directKey)
        }

        fun moveTo(vararg insideTargets: ButtonHarness) {
            if (!isDirectHeld()) {
                clearOutgoing()
                return
            }
            val delta = targets.update(insideTargets.toList())
            for (target in delta.left) {
                target.slideFrom(this, false)
                if (!isDirectHeld()) {
                    clearOutgoing()
                    return
                }
            }
            for (target in delta.entered) {
                target.slideFrom(this, true)
                if (!isDirectHeld()) {
                    clearOutgoing()
                    return
                }
            }
        }

        fun up() {
            release(directKey)
            clearOutgoing()
        }

        fun cancel() {
            up()
        }

        fun slideFrom(source: ButtonHarness, active: Boolean) {
            if (active) {
                press(source)
            } else {
                release(source)
            }
        }

        fun releaseLatched() {
            val released = contacts.clear()
            val stale = targets.clear()
            for (source in released) {
                events += "$name:${label(source)}:up"
            }
            for (target in stale) {
                target.slideFrom(this, false)
            }
        }

        private fun clearOutgoing() {
            val stale = targets.clear()
            for (target in stale) {
                target.slideFrom(this, false)
            }
        }
    }

    @Test
    fun directAndSlideSourcesStackAndReleaseIndependently() {
        val a = ButtonHarness("A")
        val b = ButtonHarness("B")

        a.down()
        b.down()
        a.moveTo(b)

        assertEquals(2, b.contacts.heldCount)
        assertTrue(b.isHeld())

        a.up()
        assertFalse(a.isHeld())
        assertTrue("B's own direct finger is still held", b.isHeld())
        assertEquals(1, b.contacts.heldCount)

        b.up()
        assertFalse(b.isHeld())
        b.up()

        assertEquals(listOf("A:direct:down", "A:direct:up"), a.events)
        assertEquals(
            listOf("B:direct:down", "B:A:down", "B:A:up", "B:direct:up"),
            b.events
        )
    }

    @Test
    fun slideBackHomeClearsPreviousSlideTarget() {
        val a = ButtonHarness("A")
        val b = ButtonHarness("B")

        a.down()
        a.moveTo(b)
        assertTrue(b.contacts.isHeldBy(a))

        // Moving back onto A removes all other-button targets (A itself is excluded).
        a.moveTo()
        assertFalse("B must not stay latched after A slides back", b.isHeld())
        assertTrue(a.isDirectHeld())

        a.up()
        assertFalse(a.isHeld())
        assertEquals(listOf("B:A:down", "B:A:up"), b.events)
        assertEquals(listOf("A:direct:down", "A:direct:up"), a.events)
    }

    @Test
    fun movingOutIntoEmptySpaceClearsOnlyOwnSlide() {
        val a = ButtonHarness("A")
        val b = ButtonHarness("B")

        a.down()
        a.moveTo(b)
        assertEquals(listOf("B:A:down"), b.events)

        a.moveTo()
        assertEquals(listOf("B:A:down", "B:A:up"), b.events)
        assertTrue("Original button stays held until finger lifts", a.isDirectHeld())
        assertFalse(b.isHeld())

        a.up()
    }

    @Test
    fun liftingSlidingFingerDoesNotReleaseOtherFingerOnTarget() {
        val a = ButtonHarness("A")
        val b = ButtonHarness("B")

        a.down()
        b.down()
        a.moveTo(b)
        b.up()

        assertTrue("B still held by A's slide source", b.isHeld())
        assertEquals(listOf("B:direct:down", "B:A:down", "B:direct:up"), b.events)

        a.moveTo()
        assertFalse(b.isHeld())
        assertEquals(
            listOf("B:direct:down", "B:A:down", "B:direct:up", "B:A:up"),
            b.events
        )
        a.up()
    }

    @Test
    fun cancelClearsOwnDirectAndOutgoingSlides() {
        val a = ButtonHarness("A")
        val b = ButtonHarness("B")

        a.down()
        a.moveTo(b)
        a.cancel()

        assertFalse(a.isHeld())
        assertFalse(b.isHeld())
        assertEquals(listOf("A:direct:down", "A:direct:up"), a.events)
        assertEquals(listOf("B:A:down", "B:A:up"), b.events)

        a.cancel()
        assertEquals(listOf("A:direct:down", "A:direct:up"), a.events)
        assertEquals(listOf("B:A:down", "B:A:up"), b.events)
    }

    @Test
    fun releaseLatchedInputClearsIncomingAndOutgoingSlidesAndDuplicatesAreSafe() {
        val a = ButtonHarness("A")
        val b = ButtonHarness("B")
        val c = ButtonHarness("C")

        a.down()
        a.moveTo(b)
        c.down()
        c.moveTo(a)

        assertEquals(2, a.contacts.heldCount)
        assertTrue(b.contacts.isHeldBy(a))

        a.releaseLatched()
        assertFalse(a.isHeld())
        assertEquals(listOf("A:direct:down", "A:C:down", "A:C:up", "A:direct:up"), a.events)
        assertEquals(listOf("B:A:down", "B:A:up"), b.events)

        val aEventCount = a.events.size
        val bEventCount = b.events.size
        a.releaseLatched()
        assertEquals(aEventCount, a.events.size)
        assertEquals(bEventCount, b.events.size)

        c.moveTo()
        c.up()
    }

    @Test
    fun stationarySlideSkipsReorderedHitsButDetectsSameSizeTargetChanges() {
        val tracker = CrownSlideTracker<String>()
        assertTrue(tracker.matchesDistinct(emptyList()))
        tracker.update(listOf("A", "B"))
        assertTrue(tracker.matchesDistinct(listOf("B", "A")))
        assertFalse(tracker.matchesDistinct(listOf("A", "C")))
        assertFalse(tracker.matchesDistinct(listOf("A")))
        assertEquals(listOf("A", "B"), tracker.clear())
        assertFalse(tracker.matchesDistinct(listOf("A", "B")))
    }

    @Test
    fun slideTrackerReportsLeftThenEnteredTargetsAndClearOnce() {
        val tracker = CrownSlideTracker<String>()
        val first = tracker.update(listOf("A", "B"))
        assertEquals(listOf("A", "B"), first.entered)
        assertTrue(first.left.isEmpty())

        val second = tracker.update(listOf("B", "C"))
        assertEquals(listOf("C"), second.entered)
        assertEquals(listOf("A"), second.left)
        assertEquals(listOf("B", "C"), tracker.activeTargets)

        assertEquals(listOf("B", "C"), tracker.clear())
        assertTrue(tracker.activeTargets.isEmpty())
        assertTrue(tracker.clear().isEmpty())
    }

    @Test
    fun combinePressesOnlyAvailableSlotsInOrderAndReleasesReverse() {
        val slots = CrownCombineSlots()
        val events = mutableListOf<String>()

        slots.pressInOrder(
            slots = listOf(0, 1, 2, 3, 4),
            hasHandler = { it != 1 && it != 3 },
            send = { slot, down -> events += "$slot:${if (down) "D" else "U"}" }
        )
        assertTrue(slots.isHolding)
        assertEquals(listOf(0, 2, 4), slots.activeSlots())

        slots.releaseAll { slot, down -> events += "$slot:${if (down) "D" else "U"}" }
        assertFalse(slots.isHolding)
        slots.releaseAll { slot, down -> events += "$slot:${if (down) "D" else "U"}" }

        assertEquals(
            listOf("0:D", "2:D", "4:D", "4:U", "2:U", "0:U"),
            events
        )
    }

    @Test
    fun synchronousResetDuringSlotDownReleasesPressedSlotsAndStopsRemaining() {
        val slots = CrownCombineSlots()
        val events = mutableListOf<String>()

        slots.pressInOrder(
            slots = listOf(0, 1, 2, 3, 4),
            send = { slot, down ->
                events += "$slot:${if (down) "D" else "U"}"
                if (slot == 1 && down) {
                    // Mirrors ElementController cancelActiveInput -> releaseLatchedInput during EMS.
                    slots.releaseAll { s, d -> events += "$s:${if (d) "D" else "U"}" }
                }
            }
        )

        assertFalse(slots.isHolding)
        assertEquals(listOf("0:D", "1:D", "1:U", "0:U"), events)
    }

    @Test
    fun leavingNormalModeStopsRemainingSlotsAndLaterReleaseCleansHeldSlot() {
        val slots = CrownCombineSlots()
        val events = mutableListOf<String>()
        var normal = true

        slots.pressInOrder(
            slots = listOf(0, 1, 2, 3, 4),
            canContinue = { normal },
            send = { slot, down ->
                events += "$slot:${if (down) "D" else "U"}"
                if (slot == 0 && down) {
                    normal = false
                }
            }
        )
        assertEquals(listOf("0:D"), events)
        assertEquals(listOf(0), slots.activeSlots())

        normal = true
        slots.releaseAll { slot, down -> events += "$slot:${if (down) "D" else "U"}" }
        assertEquals(listOf("0:D", "0:U"), events)
        assertFalse(slots.isHolding)
    }

    @Test
    fun reentrantReleaseDoesNotDoubleReleaseSlots() {
        val slots = CrownCombineSlots()
        val events = mutableListOf<String>()

        slots.pressInOrder(
            slots = listOf(0, 1, 2),
            send = { slot, down -> events += "$slot:${if (down) "D" else "U"}" }
        )
        slots.releaseAll { slot, down ->
            events += "$slot:${if (down) "D" else "U"}"
            if (!down && slot == 2) {
                slots.releaseAll { s, d -> events += "$s:${if (d) "D" else "U"}" }
            }
        }

        assertEquals(
            listOf("0:D", "1:D", "2:D", "2:U", "1:U", "0:U"),
            events
        )
    }

    @Test
    fun switchLatchTogglesAndClearsSynchronously() {
        val latch = CrownSwitchLatch()
        assertFalse(latch.isLatched)
        assertFalse(latch.clear())

        assertTrue(latch.toggle())
        assertTrue(latch.isLatched)

        assertFalse(latch.toggle())
        assertFalse(latch.isLatched)

        assertTrue(latch.toggle())
        assertTrue(latch.clear())
        assertFalse(latch.isLatched)
        assertFalse(latch.clear())
    }
}
