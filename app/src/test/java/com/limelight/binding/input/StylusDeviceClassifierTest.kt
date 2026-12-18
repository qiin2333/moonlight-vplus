package com.limelight.binding.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StylusDeviceClassifierTest {
    private val keyboardSource = 0x101 // SOURCE_KEYBOARD | SOURCE_CLASS_BUTTON

    @Test
    fun acceptsXiaomiFocusPenKeyboardFor196And197() {
        assertTrue(
            StylusDeviceClassifier.isStylusDevice(
                0, keyboardSource, "Xiaomi Focus Pen Pro Keyboard", helperConnected = false
            )
        )
        assertTrue(StylusDeviceClassifier.isStylusGestureKey(196))
        assertTrue(StylusDeviceClassifier.isStylusGestureKey(197))
        assertFalse(StylusDeviceClassifier.isStylusGestureKey(194))
        assertFalse(StylusDeviceClassifier.isStylusGestureKey(195))
    }

    @Test
    fun acceptsMouseNamedFocusPenDevice() {
        // Real device events may be named "Mouse" with deviceId 324; classification is keyword based.
        assertTrue(
            StylusDeviceClassifier.isStylusDevice(
                324, keyboardSource, "Xiaomi Focus Pen Pro Mouse", helperConnected = false
            )
        )
    }

    @Test
    fun rejectsPlainGamepadEvenWithGenericBrandName() {
        assertFalse(
            StylusDeviceClassifier.isStylusDevice(
                0, 0x401, "Xiaomi Gamepad Controller", helperConnected = false
            )
        )
        assertFalse(
            StylusDeviceClassifier.isStylusDevice(
                0, 0x100001, "Xbox Wireless Controller", helperConnected = false
            )
        )
    }

    @Test
    fun acceptsExplicitStylusSources() {
        assertTrue(
            StylusDeviceClassifier.isStylusDevice(
                0, 0x4002, "Random Touch Device", helperConnected = false
            )
        )
    }

    @Test
    fun genericKeyboardIsNotStylus() {
        assertFalse(
            StylusDeviceClassifier.isStylusDevice(
                0, keyboardSource, "USB Keyboard", helperConnected = false
            )
        )
    }
}
