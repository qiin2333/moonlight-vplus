package com.limelight.binding.input

import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import com.limelight.KeyboardTestScenario
import com.limelight.nvstream.input.ControllerPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerFocusLossTest {
    @Test fun focusLossRestoresScreenInputHeldBeforeDeviceZeroStart() =
        checkStartCancellation(retransmit = false)

    @Test fun screenRetransmissionDoesNotKeepDeviceZeroStartAlive() =
        checkStartCancellation(retransmit = true)

    private fun checkStartCancellation(retransmit: Boolean) {
        KeyboardTestScenario.launch().use { scenario ->
            scenario.onActivity { game ->
                game.prefConfig.enableStartKeyMenu = true
                val handler = game.controllerHandler
                val pad = handler.defaultContext
                handler.onControllerWindowFocusChanged(focused = true, overlayVisible = false)
                handler.reportOscState(ControllerPacket.RB_FLAG, 10100, 0, 0, 12000, 0, 110)

                val now = SystemClock.uptimeMillis()
                val start = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_START,
                    0, 0, 0, 0, 0, InputDevice.SOURCE_GAMEPAD)
                assertTrue(handler.handleButtonDown(start))
                if (retransmit) {
                    // A full screen report replaces controls, even while a system gesture is pending.
                    handler.reportOscState(ControllerPacket.LB_FLAG, 10200, 0, 0, 13000, 0, 120)
                }
                handler.onControllerWindowFocusChanged(focused = true, overlayVisible = true)
                assertEquals(StartGestureReducer.State.START_HELD, pad.startGesture.state())

                handler.onControllerWindowFocusChanged(focused = false, overlayVisible = true)
                if (Build.VERSION.SDK_INT >= 29) {
                    assertFalse(handler.mainThreadHandler.hasCallbacks(pad.startLongPressRunnable))
                }
                handler.onControllerWindowFocusChanged(focused = true, overlayVisible = false)
                assertEquals(StartGestureReducer.State.IDLE, pad.startGesture.state())
                assertEquals(if (retransmit) ControllerPacket.LB_FLAG else ControllerPacket.RB_FLAG, pad.inputMap)
                assertEquals(if (retransmit) 10200 else 10100, pad.leftStickX.toInt())
                assertEquals(if (retransmit) 13000 else 12000, pad.rightStick.physicalY.toInt())
                assertEquals(if (retransmit) 120 else 110, pad.rightTrigger.toInt())
            }
        }
    }
}
