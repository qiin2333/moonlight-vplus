package com.limelight.binding.input

import com.limelight.nvstream.input.ControllerPacket
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenGamepadStateTest {
    @Test
    fun clearingScreenGamepadPreservesCrownButtonsAndAxes() {
        val crown = ScreenGamepadState(buttons = ControllerPacket.A_FLAG, rightStickY = -9000)
        val osc = ScreenGamepadState(buttons = ControllerPacket.B_FLAG, leftStickX = 12000)

        assertEquals(
            ScreenGamepadState(
                buttons = ControllerPacket.A_FLAG or ControllerPacket.B_FLAG,
                leftStickX = 12000,
                rightStickY = -9000
            ),
            osc.merge(crown)
        )
        assertEquals(crown, ScreenGamepadState().merge(crown))
        assertEquals(osc, osc.merge(ScreenGamepadState()))
    }

    @Test
    fun sharedControlsKeepTheStrongestInput() {
        val crown = ScreenGamepadState(buttons = ControllerPacket.A_FLAG, leftTrigger = 128.toByte())
        val osc = ScreenGamepadState(
            buttons = ControllerPacket.A_FLAG, leftTrigger = 255.toByte(), rightStickX = -32768
        )
        assertEquals(osc, osc.merge(crown.copy(rightStickX = 32767)))
    }
}
