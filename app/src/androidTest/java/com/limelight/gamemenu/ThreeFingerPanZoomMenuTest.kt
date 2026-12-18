package com.limelight.gamemenu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.focusable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ThreeFingerPanZoomMenuTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rowAndSwitchToggleAndResetButtonFollowsCheckedState() {
        var enabled by mutableStateOf(true)
        var calls = 0
        var resets = 0
        val action = Runnable { enabled = !enabled; calls++ }
        val reset = Runnable { resets++ }
        composeRule.setContent {
            MenuOptionColumn(
                options = listOf(threeFingerPanZoomOption(
                    "Three-finger pan/zoom", enabled, action, reset, "Reset pan and zoom"
                )),
                iconForOption = { 0 },
                onOptionClick = { it.runnable!!.run() },
                onInlineToggle = { it.toggleAction!!.run() },
                onSegmentClick = {}
            )
        }
        composeRule.onAllNodesWithTag("panZoomResetButton").assertCountEquals(1)
        composeRule.onNode(isToggleable(), useUnmergedTree = true).assertIsOn()
        composeRule.onNodeWithTag("panZoomEntryAction").performClick()
        composeRule.onNode(isToggleable(), useUnmergedTree = true).assertIsOff()
        composeRule.onAllNodesWithTag("panZoomResetButton").assertCountEquals(0)
        composeRule.runOnIdle { assertEquals(1, calls); assertEquals(0, resets) }
        composeRule.onNode(isToggleable(), useUnmergedTree = true).performClick().assertIsOn()
        composeRule.onAllNodesWithTag("panZoomResetButton").assertCountEquals(1)
        composeRule.onAllNodesWithTag("panZoomResetButton")[0].performClick()
        composeRule.runOnIdle { assertEquals(2, calls); assertEquals(1, resets) }
    }

    @Test
    fun resetButtonHasAnExplicitControllerFocusPath() {
        var enabled by mutableStateOf(true)
        var resets = 0
        lateinit var toggleFocusRequester: FocusRequester
        lateinit var previousFocusRequester: FocusRequester
        lateinit var inputModeManager: InputModeManager
        val toggleAction = Runnable { enabled = !enabled }
        val reset = Runnable { resets++ }
        composeRule.setContent {
            toggleFocusRequester = remember { FocusRequester() }
            previousFocusRequester = remember { FocusRequester() }
            inputModeManager = LocalInputModeManager.current
            Column {
                Box(
                    Modifier
                        .size(40.dp)
                        .focusRequester(previousFocusRequester)
                        .focusProperties { down = toggleFocusRequester }
                        .focusable()
                        .testTag("precedingMenuOption")
                )
                MenuOptionColumn(
                    options = listOf(threeFingerPanZoomOption(
                        "Three-finger pan/zoom", enabled, toggleAction, reset, "Reset pan and zoom"
                    )),
                    iconForOption = { 0 },
                    onOptionClick = { it.runnable!!.run() },
                    onInlineToggle = { it.toggleAction!!.run() },
                    onSegmentClick = {},
                    initialFocusRequester = toggleFocusRequester
                )
            }
        }

        composeRule.runOnIdle {
            inputModeManager.requestInputMode(InputMode.Keyboard)
            assertTrue(previousFocusRequester.requestFocus())
        }
        composeRule.onNodeWithTag("precedingMenuOption")
            .performKeyInput { pressKey(Key.DirectionDown) }
        val toggle = composeRule.onNodeWithTag("panZoomToggle")
        toggle.assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        val resetButton = composeRule.onNodeWithTag("panZoomResetButton")
        resetButton.assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, resets) }
        resetButton.performKeyInput { pressKey(Key.DirectionRight) }
        toggle.assertIsFocused()
    }
}
