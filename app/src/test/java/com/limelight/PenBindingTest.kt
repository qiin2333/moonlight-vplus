package com.limelight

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
