package com.limelight.binding.input.touchpad

import android.view.InputDevice
import com.limelight.binding.input.touchpad.TouchpadRole.CONTROLLER
import com.limelight.binding.input.touchpad.TouchpadRole.NONE
import com.limelight.binding.input.touchpad.TouchpadRole.TABLET
import com.limelight.binding.input.touchpad.TouchpadRole.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadRoutingTest {
    private val pad = InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_TOUCHPAD
    private val composite = pad or InputDevice.SOURCE_KEYBOARD or
        InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_JOYSTICK

    private fun classify(
        sources: Int,
        keyboard: Int = InputDevice.KEYBOARD_TYPE_NONE,
        stick: Boolean = false,
        playStation: Boolean = false
    ) = TouchpadRole.classify(sources, keyboard, stick, playStation)

    @Test
    fun compositeKeyboardCanTriggerCaptureAndForwardContacts() {
        for (type in listOf(InputDevice.KEYBOARD_TYPE_ALPHABETIC, InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC)) {
            val role = classify(composite, type)
            assertEquals(TABLET, role)
            assertTrue(TouchpadRole.isCompositePad(composite, role))
        }
    }

    @Test
    fun keyboardWithoutTouchscreenCanAlsoHaveExtraJoystickSource() {
        val sources = pad or InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_JOYSTICK
        assertEquals(TABLET, classify(sources, InputDevice.KEYBOARD_TYPE_ALPHABETIC))
        assertEquals(UNKNOWN, classify(sources, InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC))
    }

    @Test
    fun touchscreenAndOrdinaryMouseDoNotBecomeTouchpads() {
        val screenMouse = InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_MOUSE
        assertEquals(NONE, classify(screenMouse))
        assertFalse(TouchpadRole.isCompositePad(screenMouse, NONE))
        assertEquals(NONE, classify(InputDevice.SOURCE_MOUSE))
        assertEquals(TABLET, classify(pad))
    }

    @Test
    fun realControllerSignalsWinOverKeyboardBits() {
        val keys = InputDevice.KEYBOARD_TYPE_ALPHABETIC
        assertEquals(CONTROLLER, classify(composite, keys, stick = true))
        assertEquals(CONTROLLER, classify(composite or InputDevice.SOURCE_GAMEPAD, keys))
        assertEquals(CONTROLLER, classify(composite, keys, playStation = true))
        assertEquals(CONTROLLER, classify(pad, playStation = true))
        val standalone = InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_MOUSE
        assertEquals(CONTROLLER, classify(standalone, playStation = true))
        assertEquals(NONE, classify(standalone))
        assertEquals(UNKNOWN, classify(pad or InputDevice.SOURCE_JOYSTICK))
    }

    @Test
    fun gamepadWithoutTouchpadDoesNotChangeCapture() {
        val stick = classify(InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK, stick = true)
        assertEquals(NONE, stick)
        assertFalse(TouchpadRole.needsRawCapture(false, false, sequenceOf(stick, NONE)))
    }

    @Test
    fun connectingAndRemovingKeyboardReevaluatesWindowMode() {
        assertTrue(TouchpadRole.needsRawCapture(false, false, sequenceOf(NONE, CONTROLLER)))
        for (mixed in listOf(listOf(TABLET, CONTROLLER), listOf(CONTROLLER, TABLET))) {
            assertFalse(TouchpadRole.needsRawCapture(false, false, mixed.asSequence()))
            assertTrue(TouchpadRole.needsRawCapture(true, false, mixed.asSequence()))
        }
        assertTrue(TouchpadRole.needsRawCapture(false, false, sequenceOf(CONTROLLER)))
        assertFalse(TouchpadRole.needsRawCapture(false, false, sequenceOf(TABLET)))
    }

    @Test
    fun explicitControllerMouseModeDoesNotRequireRawCapture() {
        assertFalse(TouchpadRole.needsRawCapture(false, true, sequenceOf(CONTROLLER)))
        assertFalse(TouchpadRole.needsRawCapture(true, true, sequenceOf(CONTROLLER)))
        assertTrue(TouchpadRole.needsRawCapture(true, true, sequenceOf(CONTROLLER, TABLET)))
    }

    @Test
    fun unhandledControllerContactsFallBackButRelativeTapsCannotPressTheClickpad() {
        var forwarded = 0
        fun forward(handled: Boolean): Boolean {
            forwarded++
            return handled
        }
        assertTrue(CONTROLLER.routeControllerInput(asMouse = false, relativeMouse = false) { forward(true) })
        assertFalse(CONTROLLER.routeControllerInput(asMouse = false, relativeMouse = false) { forward(false) })
        assertTrue(CONTROLLER.routeControllerInput(asMouse = false, relativeMouse = true) { forward(false) })
        assertFalse(CONTROLLER.routeControllerInput(asMouse = true, relativeMouse = true) { forward(true) })
        assertFalse(TABLET.routeControllerInput(asMouse = false, relativeMouse = true) { forward(true) })
        assertFalse(NONE.routeControllerInput(asMouse = false, relativeMouse = false) { forward(true) })
        assertEquals(2, forwarded)
    }

    @Test
    fun splitPadMustHaveOneUnambiguousParent() {
        fun select(descriptor: String, vararg candidates: String) =
            selectTouchpadParent(descriptor, candidates.toList()) { it }

        assertEquals("one", select("pad", "one"))
        assertEquals("two", select("two", "one", "two"))
        assertNull(select("pad"))
        assertNull(select("pad", "one", "two"))
        assertNull(select("one", "one", "one"))
        assertNull(select("", "", "two"))
    }
}
