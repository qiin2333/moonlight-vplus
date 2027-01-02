package com.limelight

import android.view.MotionEvent
import com.limelight.binding.input.advance_setting.element.CrownChord
import com.limelight.binding.input.advance_setting.element.WheelPadGeometry
import org.junit.Assert.*
import org.junit.Test

class PenBindingTest {
    private val events = mutableListOf<String>()
    private val pen = PenButtons { device, side, binding, edge ->
        if (binding.type != PenType.NATIVE) events += "$device/$side/${binding.payload}/$edge"
    }
    private val ctrlZ = PenBinding(PenType.CHORD, "k113+k54")
    private val space = PenBinding(PenType.KEY, "k62")

    @Test fun defaultsAndInvalidPreferencesAreNative() {
        listOf(null, "", "unknown:k1", "mouse:m8", "key:m1", "chord:k113+gb8", "key:k99999",
            "chord:k113+k113", "wheel:k1").forEach { assertEquals(PenBinding(), PenBinding.decode(it)) }
        assertEquals(3, pen.motion(1, 3))
        assertTrue(events.isEmpty())
    }

    @Test fun settingsAreIndependentOfCrownProfiles() {
        val wheel = PenBinding.wheel(listOf("k113+k54", "null", "m3", "k62", "k45", "m5", "k29", "null"))
        for (binding in listOf(PenBinding(), space, ctrlZ, PenBinding(PenType.MOUSE, "m5"), wheel)) {
            assertEquals(binding, PenBinding.decode(binding.encode()))
        }
        assertEquals("k113+k54", wheel.sectors()[0])
        assertEquals("m3", wheel.sectors()[2])
    }

    @Test fun comboUsesCrownOrderForDownAndReverseForUp() {
        val order = mutableListOf<String>()
        val keys = CrownChord.split("k113+k59+m3")
        for (down in listOf(true, false)) CrownChord.dispatch(keys, down) { order += it }
        assertEquals(listOf("k113","k59","m3","m3","k59","k113"), order)
    }

    @Test fun bothReportsShareOnePressAndKeepBindingUntilUp() {
        pen.bindings = listOf(ctrlZ, PenBinding())
        assertTrue(pen.key(4, 0, true))
        repeat(8) { assertEquals(2, pen.motion(4, 3)) }
        pen.bindings = listOf(space, PenBinding())
        pen.key(4, 0, true, repeat = true)
        pen.key(4, 0, false)
        pen.motion(4, 0)
        assertEquals(listOf("4/0/k113+k54/DOWN", "4/0/k113+k54/UP"), events)
    }

    @Test fun keyOnlyHoldSurvivesHoverAndCancellationWaitsForNeutral() {
        pen.bindings = listOf(ctrlZ, space)
        pen.key(2, 1, true)
        pen.motion(2, 0)
        pen.motion(2, 2)
        pen.cancel()
        pen.motion(2, 2)
        pen.key(2, 1, false)
        pen.motion(2, 0)
        pen.motion(2, 2)
        assertEquals(listOf("2/1/k62/DOWN", "2/1/k62/CANCEL", "2/1/k62/DOWN"), events)
    }

    @Test fun deviceRemovalAndBlockedPressDoNotTriggerActions() {
        pen.bindings = listOf(space, space)
        pen.motion(1, 1, enabled = false)
        pen.motion(1, 1)
        pen.motion(2, 1)
        pen.cancel(1)
        pen.cancel(2)
        assertEquals(listOf("2/0/k62/DOWN", "2/0/k62/CANCEL"), events)
    }

    @Test fun physicalNumbersNeverDependOnWhichButtonWasSeenFirst() {
        pen.bindings = listOf(PenBinding(), space)
        assertEquals(0, pen.motion(4, 2))
        assertFalse(pen.pressed(0))
        assertTrue(pen.pressed(1))
        assertEquals(1, pen.motion(4, 3))
        pen.motion(4, 0)
        assertFalse(pen.pressed(1))
        assertEquals(listOf("4/1/k62/DOWN", "4/1/k62/UP"), events)
    }

    @Test fun cancellationNeverConfirmsAWheelSelection() {
        val wheel = PenBinding.wheel(List(8) { "k62" })
        pen.bindings = listOf(wheel, space)
        pen.motion(1, 1)
        pen.key(1, 0, true)
        pen.cancel()
        pen.key(1, 0, false)
        pen.motion(1, 0)
        assertEquals(listOf("DOWN", "CANCEL"), events.map { it.substringAfterLast('/') })
    }

    @Test fun switchingToNativeStillDrainsTheOldBindingAndRearmsAfterRelease() {
        pen.bindings = listOf(space, PenBinding())
        pen.motion(7, 1)
        pen.bindings = List(2) { PenBinding() }
        assertTrue(pen.tracking(7))
        assertEquals(0, pen.motion(7, 1))
        pen.motion(7, 0)
        assertFalse(pen.tracking(7))
        assertEquals(1, pen.motion(7, 1))
        assertEquals(listOf("7/0/k62/DOWN", "7/0/k62/UP"), events)
    }

    @Test fun cancelledKeyOnlySideKeepsItsAliasBlockedUntilPhysicalRelease() {
        pen.bindings = listOf(space, PenBinding())
        pen.key(1, 0, true)
        pen.cancel()
        pen.bindings = listOf(PenBinding(), space)
        pen.cancel()
        pen.motion(1, 0)
        assertNull(pen.held(1, 0))
        assertTrue(pen.mapped(1, 0))
        assertTrue(pen.key(1, 0, false))
        assertFalse(pen.mapped(1, 0))
        assertEquals(listOf("1/0/k62/DOWN", "1/0/k62/CANCEL"), events)
    }

    @Test fun cancelledNativeSideStaysNativeUntilRelease() {
        pen.motion(2, 2)
        pen.cancel()
        pen.bindings = listOf(space, space)
        assertEquals(2, pen.motion(2, 2))
        pen.motion(2, 0)
        assertEquals(0, pen.motion(2, 2))
    }

    @Test fun cancelledDualReportedNativeKeyCanBeReboundAfterRelease() {
        pen.bindings = listOf(PenBinding(), space)
        assertFalse(pen.shouldTrackKey(1, 0))
        assertEquals(1, pen.motion(1, 1))
        assertTrue(pen.shouldTrackKey(1, 0))
        assertFalse(pen.key(1, 0, true))
        pen.cancel()
        pen.motion(1, 0)
        assertFalse(pen.shouldTrackKey(2, 0))
        assertTrue(pen.shouldTrackKey(1, 0))
        assertFalse(pen.key(1, 0, false))
        assertFalse(pen.tracking(1))

        pen.bindings = listOf(ctrlZ, space)
        assertEquals(0, pen.motion(1, 1))
        pen.motion(1, 0)
        assertEquals(listOf("1/0/k113+k54/DOWN", "1/0/k113+k54/UP"), events)
    }

    @Test fun secondPenClaimDuringWheelActivationConsumesTheEntireContact() {
        val tips = PenContacts()
        tips.begin(1)
        assertTrue(tips.consume(1, owned = true))
        tips.begin(2)
        val ownedBefore = tips.draining(2)
        assertFalse(ownedBefore)
        tips.claimAll(2) {} // The second pen cannot acquire the already open wheel.
        assertTrue(tips.consume(2, ownedBefore)) // DOWN
        assertTrue(tips.consume(2, owned = false)) // MOVE
        assertTrue(tips.consume(2, owned = false)) // UP
        tips.end(2)
        assertTrue(tips.draining(1))
        tips.begin(2)
        assertFalse(tips.consume(2, owned = false))
    }

    @Test fun hoveringPenCancelsEveryActiveTipUntilLiftOrFreshDown() {
        val tips = PenContacts()
        val released = mutableListOf<Int>()
        tips.begin(1)
        tips.begin(2)
        assertFalse(tips.consume(1, owned = false))
        assertFalse(tips.consume(2, owned = false))

        tips.claimAll(3) { released.add(it) }
        assertEquals(listOf(1, 2, 3), released.sorted())
        assertFalse(tips.draining(3))
        assertTrue(tips.consume(1, owned = false)) // MOVE after host cancellation
        assertTrue(tips.consume(1, owned = false)) // UP
        tips.end(1)
        assertFalse(tips.draining(1))
        assertTrue(tips.draining(2))
        tips.begin(2) // Fresh DOWN replaces a cancelled contact whose UP was lost.
        assertFalse(tips.consume(2, owned = false))
    }

    @Test fun globalCancelReleasesOnlyPenPointersAndDoesNotDuplicateTheTrigger() {
        val tips = PenContacts()
        val clicks = mutableListOf<Boolean>()
        val button = PointerButton { clicks.add(it) }
        for (id in 1..3) button.updatePointer(id, held = true)
        tips.begin(1)
        tips.begin(2)
        val released = mutableListOf<Int>()
        tips.claimAll(2) { id ->
            released.add(id)
            button.updatePointer(id, held = false, tip = false)
        }
        assertEquals(listOf(1, 2), released.sorted())
        assertEquals(listOf(true), clicks) // A separate physical mouse is still down.
        button.updatePointer(3, held = false)
        assertEquals(listOf(true, false), clicks)
    }

    @Test fun localContactDrainsAfterLiveCancelButNewDownStartsFresh() {
        val tips = PenContacts()
        tips.begin(1)
        tips.begin(2)
        tips.claim(1)
        tips.cancel(null, offline = false)
        assertTrue(tips.draining(1))
        assertFalse(tips.draining(2))
        tips.end(1)
        assertFalse(tips.draining(1))
        tips.begin(1)
        tips.claim(1)
        tips.cancel(null, offline = false)
        tips.begin(1)
        assertFalse(tips.draining(1))
    }

    @Test fun disconnectAndRemovalForgetOnlyTheAffectedContacts() {
        val tips = PenContacts()
        for (id in 1..2) {
            tips.begin(id)
            tips.claim(id)
        }
        tips.cancel(1, offline = false)
        assertFalse(tips.draining(1))
        assertTrue(tips.draining(2))
        tips.cancel(null, offline = true)
        assertFalse(tips.draining(2))
    }

    @Test fun mixedFingerTransitionsUseOnlyRemainingFingerIndices() {
        assertEquals(MotionEvent.ACTION_UP, fingerAction(MotionEvent.ACTION_POINTER_UP, 0, 1, false))
        assertEquals(MotionEvent.ACTION_DOWN, fingerAction(MotionEvent.ACTION_POINTER_DOWN, 0, 1, false))
        assertEquals(MotionEvent.ACTION_CANCEL, fingerAction(MotionEvent.ACTION_POINTER_UP, 0, 1, true))
        assertEquals(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            fingerAction(MotionEvent.ACTION_POINTER_UP, 1, 2, false))
        assertNull(fingerAction(MotionEvent.ACTION_POINTER_UP, -1, 2, false))
        assertNull(fingerAction(MotionEvent.ACTION_MOVE, -1, 0, false))
    }

    @Test fun lateRepeatAfterFocusRecoveryDoesNotPress() {
        pen.bindings = listOf(ctrlZ, space)
        pen.key(3, 1, true, repeat = true)
        pen.key(3, 1, false)
        assertTrue(events.isEmpty())
    }

    @Test fun wheelUsesClockwiseCrownGeometryAndCenterCancels() {
        assertEquals(-1, penSector(2f, 3f, 10f))
        assertEquals(0, penSector(0f, -12f, 10f))
        assertEquals(2, penSector(12f, 0f, 10f))
        assertEquals(WheelPadGeometry.segmentIndexForVector(-22f, 1f, 8, false), penSector(-22f, 1f, 10f))
    }
}
