package com.limelight.gamemenu

import android.widget.FrameLayout
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.KeyboardTestScenario
import com.limelight.R
import com.limelight.binding.input.ScreenGamepadState
import com.limelight.binding.input.virtual_controller.VirtualController
import com.limelight.nvstream.input.ControllerPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class OverlayCenterNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun headerBackReturnsFromModuleThenClosesDirectlyOpenedCenter() {
        KeyboardTestScenario.launch().use { scenario ->
            lateinit var centerTitle: String
            lateinit var ballTitle: String
            lateinit var backLabel: String
            scenario.onActivity { game ->
                centerTitle = game.getString(R.string.overlay_center_title)
                ballTitle = game.getString(R.string.title_float_ball_settings)
                backLabel = game.getString(R.string.addpc_back)
                assertTrue(game.showOverlayControlCenter())
            }

            waitForTitle(centerTitle, visible = true)
            compose.onNodeWithText(ballTitle).performClick()
            waitForTitle(centerTitle, visible = false)

            compose.onNodeWithContentDescription(backLabel).performClick()
            waitForTitle(centerTitle, visible = true)
            compose.onNodeWithContentDescription(backLabel).performClick()
            waitForTitle(centerTitle, visible = false)
        }
    }

    @Test
    fun hidingScreenGamepadForKeyboardOnlyReleasesItsInputs() {
        KeyboardTestScenario.launch().use { scenario ->
            scenario.onActivity { game ->
                val handler = game.controllerHandler
                val gamepad = VirtualController(handler, FrameLayout(game), game)
                try {
                    val crownButtons = ControllerPacket.A_FLAG
                    val crownStickX = 8000.toShort()
                    handler.reportCrownGamepadState(
                        ScreenGamepadState(buttons = crownButtons, leftStickX = crownStickX)
                    )
                    gamepad.setKeyboardSuppressed(true)
                    assertEquals(crownButtons, handler.defaultContext.inputMap)

                    gamepad.setKeyboardSuppressed(false)
                    gamepad.setButtonState(gamepad, ControllerPacket.B_FLAG, true)
                    assertEquals(crownButtons or ControllerPacket.B_FLAG, handler.defaultContext.inputMap)

                    gamepad.setKeyboardSuppressed(true)
                    assertEquals(crownButtons, handler.defaultContext.inputMap)
                    assertEquals(crownStickX, handler.defaultContext.leftStickX)
                } finally {
                    gamepad.cleanup()
                }
            }
        }
    }

    private fun waitForTitle(title: String, visible: Boolean) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(title)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty() == visible
        }
    }
}
