package com.limelight.binding.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StylusGestureInputStateTest {

    @Test
    fun gateRequiresInitializedForegroundGrabbedAndNoOverlay() {
        assertTrue(StylusGestureGate.allowsGesture(true, true, true, false))
        assertFalse(StylusGestureGate.allowsGesture(false, true, true, false))
        assertFalse(StylusGestureGate.allowsGesture(true, false, true, false))
        assertFalse(StylusGestureGate.allowsGesture(true, true, false, false))
        assertFalse(StylusGestureGate.allowsGesture(true, true, true, true))
    }

    @Test
    fun heldGestureStillReleasesAfterHelperDisconnects() {
        val state = StylusGestureHeldState()
        // Null-device virtual events are accepted only while the helper is connected.
        assertTrue(StylusDeviceClassifier.isStylusDevice(0, null, helperConnected = true))
        assertFalse(StylusDeviceClassifier.isStylusDevice(0, null, helperConnected = false))

        state.recordDown(StylusDeviceClassifier.KEYCODE_SLIDE_UP, 0)
        assertTrue(state.isActive)
        // Even though the classifier would now reject the null-device UP/CANCEL, the held
        // gesture key is still released and consumed.
        assertTrue(state.shouldForceRelease(StylusDeviceClassifier.KEYCODE_SLIDE_UP, 0))

        state.clear()
        assertFalse(state.isActive)
        assertFalse(state.shouldForceRelease(StylusDeviceClassifier.KEYCODE_SLIDE_UP, 0))
    }

    @Test
    fun heldGestureDoesNotSwallowOtherDeviceOrKey() {
        val state = StylusGestureHeldState()
        state.recordDown(StylusDeviceClassifier.KEYCODE_SLIDE_UP, 324)

        assertFalse(state.shouldForceRelease(StylusDeviceClassifier.KEYCODE_SLIDE_UP, 7))
        assertFalse(state.shouldForceRelease(StylusDeviceClassifier.KEYCODE_SLIDE_DOWN, 324))
        assertTrue(state.shouldForceRelease(StylusDeviceClassifier.KEYCODE_SLIDE_UP, 324))
    }

    @Test
    fun plainGamepadButtonsAreNotStylusGestures() {
        assertFalse(
            StylusDeviceClassifier.isStylusDevice(
                7, 0x401, "Xiaomi Gamepad Controller", helperConnected = true
            )
        )
        assertFalse(
            StylusDeviceClassifier.isStylusDevice(
                8, 0x100001, "Xbox Wireless Controller", helperConnected = true
            )
        )
        val state = StylusGestureHeldState()
        assertFalse(state.shouldForceRelease(StylusDeviceClassifier.KEYCODE_SLIDE_UP, 7))
        assertFalse(state.shouldForceRelease(StylusDeviceClassifier.KEYCODE_SLIDE_DOWN, 8))
    }
}
