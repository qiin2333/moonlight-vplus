package com.limelight.binding.input.touchpad

import android.view.InputDevice
import com.limelight.binding.input.ControllerHandler
import com.limelight.nvstream.jni.MoonBridge

internal inline fun <T> selectTouchpadParent(
    descriptor: String, candidates: List<T>, descriptorOf: (T) -> String
): T? {
    if (candidates.size == 1) return candidates.single()
    if (descriptor.isBlank()) return null
    return candidates.singleOrNull { descriptorOf(it) == descriptor }
}

internal enum class TouchpadRole {
    NONE, TABLET, CONTROLLER, UNKNOWN;

    inline fun routeControllerInput(asMouse: Boolean, relativeMouse: Boolean, forward: () -> Unit): Boolean {
        if (this != CONTROLLER || asMouse) return false
        // Relative mouse buttons may be synthetic taps. Never turn these into clickpad presses.
        if (!relativeMouse) forward()
        return true
    }

    companion object {
        // Android replaces the InputDevice snapshot when its capabilities change.
        @Volatile private var lastPad: Pair<InputDevice, TouchpadRole>? = null

        fun of(device: InputDevice, rawTouchpadEvent: Boolean = false): TouchpadRole {
            val standaloneMouse = device.vendorId == 0x054C && device.supportsSource(InputDevice.SOURCE_MOUSE)
            if (!rawTouchpadEvent && !standaloneMouse && !device.supportsSource(InputDevice.SOURCE_TOUCHPAD)) return NONE
            val sources = if (rawTouchpadEvent) device.sources or InputDevice.SOURCE_TOUCHPAD else device.sources
            val cached = lastPad
            if (cached?.first === device && sources == device.sources) return cached.second
            val gamepad = device.supportsSource(InputDevice.SOURCE_GAMEPAD)
            val stick = ControllerHandler.hasJoystickAxes(device)
            val playStation = device.vendorId != 0 && (standaloneMouse || (!gamepad && !stick)) &&
                MoonBridge.guessControllerType(device.vendorId, device.productId) == MoonBridge.LI_CTYPE_PS
            val role = classify(sources, device.keyboardType, stick, playStation)
            if (sources == device.sources) lastPad = device to role
            return role
        }

        fun isCompositePad(sources: Int, role: TouchpadRole): Boolean =
            role == CONTROLLER || (role == TABLET &&
                sources and InputDevice.SOURCE_KEYBOARD == InputDevice.SOURCE_KEYBOARD &&
                sources and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE)

        fun classify(sources: Int, keyboardType: Int, hasStick: Boolean, playStation: Boolean): TouchpadRole {
            fun supports(source: Int) = sources and source == source
            if (playStation && supports(InputDevice.SOURCE_MOUSE)) return CONTROLLER
            if (!supports(InputDevice.SOURCE_TOUCHPAD)) return NONE
            if (playStation || supports(InputDevice.SOURCE_GAMEPAD) || hasStick) return CONTROLLER
            if (!supports(InputDevice.SOURCE_JOYSTICK)) return TABLET

            // Detachable keyboards can combine a touchpad and a joystick source without stick axes.
            val keyboard = supports(InputDevice.SOURCE_KEYBOARD) &&
                (keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC ||
                    (supports(InputDevice.SOURCE_MOUSE) && supports(InputDevice.SOURCE_TOUCHSCREEN)))
            return if (keyboard) TABLET else UNKNOWN
        }

        fun needsRawCapture(
            tabletEnabled: Boolean, gamepadAsMouse: Boolean, devices: Sequence<TouchpadRole>
        ): Boolean {
            // Android applies one mode to the focused window. Preserve system gestures on other pads.
            var controller = false
            for (role in devices) {
                when (role) {
                    TABLET, UNKNOWN -> return tabletEnabled
                    CONTROLLER -> controller = true
                    NONE -> Unit
                }
            }
            return if (controller) !gamepadAsMouse else tabletEnabled
        }
    }
}
