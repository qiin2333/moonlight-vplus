package com.limelight.utils

import android.app.Dialog
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** Exercises Android's input dispatcher, including its synthetic joystick-to-DPAD path. */
@RunWith(AndroidJUnit4::class)
class AppActionSheetGamepadInputTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var dialog: Dialog? = null
    private val receivedKeys = CopyOnWriteArrayList<KeyStamp>()
    private val receivedMotion = CopyOnWriteArrayList<MotionStamp>()
    private val singleSelections = mutableListOf<Int>()
    private val multiSelections = mutableListOf<Set<Int>>()
    private val drafts = mutableListOf<Set<Int>>()
    private data class HeldKey(val code: Int, val source: Int, val downTime: Long)
    private var heldInActivity: HeldKey? = null

    @After
    fun dismissDialog() {
        try {
            heldInActivity?.let {
                injectKeyEvent(it.code, KeyEvent.ACTION_UP, it.downTime,
                    flags = KeyEvent.FLAG_CANCELED, source = it.source)
            }
        } finally {
            heldInActivity = null
            compose.runOnUiThread { dialog?.dismiss() }
        }
    }

    @Test
    fun pairingWaitDoesNotDefaultToCancelAndBackDismissesIt() {
        val prompt = compose.runOnUiThread {
            android.app.AlertDialog.Builder(compose.activity)
                .setMessage("Waiting for PIN")
                .setNegativeButton(android.R.string.cancel, null)
                .show().also {
                    dialog = it
                    recordDeliveredEvents(it)
                    AppDialogStyler.focusWaitingMessage(it, it.findViewById(android.R.id.message))
                }
        }
        awaitDialogWindowFocus()
        injectKey(KeyEvent.KEYCODE_BUTTON_A)
        compose.runOnUiThread {
            assertTrue(prompt.isShowing)
            assertEquals(android.R.id.message, prompt.currentFocus?.id)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.runOnUiThread { assertEquals(prompt.getButton(android.app.AlertDialog.BUTTON_NEGATIVE), prompt.currentFocus) }
        injectKey(KeyEvent.KEYCODE_DPAD_UP)
        injectKey(KeyEvent.KEYCODE_BUTTON_B)
        compose.waitUntil(timeoutMillis = 5_000) { compose.runOnUiThread { !prompt.isShowing } }
    }

    @Test
    fun aHeldBeforeDialogOpensDoesNotConfirmOnRelease() {
        assertOpeningPressDoesNotConfirm(KeyEvent.KEYCODE_BUTTON_A, InputDevice.SOURCE_GAMEPAD,
            repeatBeforeRelease = false, singleChoice = true)
    }

    @Test
    fun aRepeatAfterDialogOpensDoesNotTurnTheOpeningPressIntoConfirmation() {
        assertOpeningPressDoesNotConfirm(KeyEvent.KEYCODE_BUTTON_A, InputDevice.SOURCE_GAMEPAD,
            repeatBeforeRelease = true, singleChoice = true)
    }

    @Test
    fun remoteCenterHeldBeforeDialogOpensDoesNotConfirmOnRelease() {
        assertOpeningPressDoesNotConfirm(KeyEvent.KEYCODE_DPAD_CENTER, InputDevice.SOURCE_DPAD,
            repeatBeforeRelease = false)
    }

    @Test
    fun remoteCenterRepeatDoesNotConfirmTheFirstActionOnRelease() {
        assertOpeningPressDoesNotConfirm(KeyEvent.KEYCODE_DPAD_CENTER, InputDevice.SOURCE_DPAD,
            repeatBeforeRelease = true)
    }

    @Test
    fun enterRepeatDoesNotConfirmTheFirstActionOnRelease() {
        assertOpeningPressDoesNotConfirm(KeyEvent.KEYCODE_ENTER, InputDevice.SOURCE_KEYBOARD,
            repeatBeforeRelease = true)
    }

    @Test
    fun gamepadSourceDpadSkipsDisabledChoicesAndAConfirmsWhileBCancels() {
        showActionSheet()
        compose.onNodeWithText("Current").assertIsFocused()

        injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Next").assertIsFocused()
        injectKey(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(2), singleSelections)
        assertFalse(dialog!!.isShowing)

        showActionSheet()
        compose.onNodeWithText("Current").assertIsFocused()
        injectKey(KeyEvent.KEYCODE_BUTTON_B)

        assertEquals(listOf(2), singleSelections)
        assertFalse(dialog!!.isShowing)
        Log.i(TAG, "PASS single choice: delivered SOURCE_GAMEPAD DPAD_DOWN/A/B; disabled row skipped, one confirmation, cancel unchanged")
    }

    @Test
    fun joystickAxesNavigateMultiChoiceAndGamepadButtonsConfirmOrDiscardItsDraft() {
        showMultiChoice()
        compose.onNodeWithText("Current").assertIsFocused().assertIsOn()

        injectJoystick(axisY = 1f)
        compose.onNodeWithText("Next").assertIsFocused()
        injectKey(KeyEvent.KEYCODE_BUTTON_A, repeatBeforeRelease = true)
        compose.onNodeWithText("Next").assertIsFocused().assertIsOn()
        assertEquals(emptyList<Set<Int>>(), multiSelections)
        assertEquals(listOf(setOf(0, 2)), drafts)

        injectJoystick(hatY = 1f)
        compose.onNodeWithText("Cancel").assertIsFocused()
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("Apply").assertIsFocused()
        injectKey(KeyEvent.KEYCODE_BUTTON_A)
        assertEquals(listOf(setOf(0, 2)), multiSelections)
        assertFalse(dialog!!.isShowing)

        showMultiChoice()
        injectJoystick(axisY = 1f)
        compose.onNodeWithText("Next").assertIsFocused()
        injectKey(KeyEvent.KEYCODE_BUTTON_A)
        injectJoystick(hatY = -1f)
        compose.onNodeWithText("Current").assertIsFocused()
        injectKey(KeyEvent.KEYCODE_BUTTON_B)

        assertEquals(listOf(setOf(0, 2)), multiSelections)
        assertFalse(dialog!!.isShowing)
        Log.i(TAG, "PASS multi choice: delivered SOURCE_JOYSTICK AXIS_Y and HAT_Y +/-1; SOURCE_GAMEPAD A confirms once and B discards draft")
    }

    private fun assertOpeningPressDoesNotConfirm(
        code: Int, source: Int, repeatBeforeRelease: Boolean, singleChoice: Boolean = false
    ) {
        holdInActivity(code, source)
        showActionSheet(singleChoice)
        compose.onNodeWithText("Current").assertIsFocused()
        assertFalse("The opening DOWN must belong to the activity, not the dialog",
            receivedKeys.any {
                it.code == code && it.action == KeyEvent.ACTION_DOWN &&
                    it.repeatCount == 0
            })

        if (repeatBeforeRelease) {
            injectHeldIntoDialog(KeyEvent.ACTION_DOWN, repeatCount = 1)
            assertEquals(emptyList<Int>(), singleSelections)
            assertTrue(dialog!!.isShowing)
        }
        injectHeldIntoDialog(KeyEvent.ACTION_UP)

        assertEquals("Releasing the opening press must not select the first action",
            emptyList<Int>(), singleSelections)
        assertTrue("The menu must remain open after the opening key is released", dialog!!.isShowing)
        compose.onNodeWithText("Current").assertIsFocused()

        injectKey(code, source = source)
        assertEquals("A fresh press in the menu must still confirm exactly once", listOf(0), singleSelections)
        assertFalse(dialog!!.isShowing)
    }

    private fun holdInActivity(keyCode: Int, source: Int) {
        val activityKeys = CopyOnWriteArrayList<KeyStamp>()
        compose.runOnUiThread {
            // Own the initial DOWN in a different Android window. The sheet is opened while
            // this press is still held, as it is when a card's long-click opens the menu.
            val card = View(compose.activity).apply {
                isFocusableInTouchMode = true
                setOnKeyListener { _, code, event ->
                    if (code == keyCode) {
                        activityKeys += event.toStamp()
                        true
                    } else {
                        false
                    }
                }
            }
            compose.activity.setContentView(card)
            assertTrue("The activity must own focus before the opening A DOWN", card.requestFocus())
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnUiThread { compose.activity.window.decorView.hasWindowFocus() }
        }
        val downTime = SystemClock.uptimeMillis()
        heldInActivity = HeldKey(keyCode, source, downTime)
        injectKeyEvent(keyCode, KeyEvent.ACTION_DOWN, downTime, source = source)
        assertTrue("The initial DOWN did not reach the activity: $activityKeys",
            activityKeys.any {
                it.source == source && it.code == keyCode && it.action == KeyEvent.ACTION_DOWN &&
                    it.repeatCount == 0 && it.downTime == downTime && !it.canceled
            })
    }

    private fun injectHeldIntoDialog(action: Int, repeatCount: Int = 0) {
        val (code, source, downTime) = requireNotNull(heldInActivity)
        val before = receivedKeys.size
        injectKeyEvent(code, action, downTime, repeatCount,
            flags = if (repeatCount > 0) KeyEvent.FLAG_LONG_PRESS else 0, source = source)
        if (action == KeyEvent.ACTION_UP) heldInActivity = null
        compose.waitForIdle()
        val delivered = receivedKeys.drop(before)
        assertTrue("The held event was not delivered to the new dialog: $delivered",
            delivered.any {
                it.source == source && it.code == code &&
                    it.action == action && it.repeatCount == repeatCount &&
                    it.downTime == downTime && !it.canceled
            })
    }

    private fun showActionSheet(singleChoice: Boolean = true) {
        compose.runOnUiThread {
            val controllerContext = ContextThemeWrapper(compose.activity, 0).apply {
                applyOverrideConfiguration(Configuration().apply { uiMode = Configuration.UI_MODE_TYPE_TELEVISION })
            }
            dialog = AppActionSheet.show(
                context = controllerContext,
                title = "Controller actions",
                actions = choices(),
                initialActionId = 0,
                singleChoice = singleChoice,
                onAction = { singleSelections += it.id }
            )
            recordDeliveredEvents(requireNotNull(dialog))
        }
        awaitDialogWindowFocus()
    }

    private fun showMultiChoice() {
        compose.runOnUiThread {
            dialog = AppActionSheet.showMultiSelect(
                context = compose.activity,
                title = "Controller multi choice",
                actions = choices(),
                confirmLabel = "Apply",
                cancelLabel = "Cancel",
                onConfirm = { multiSelections += it },
                forceInitialFocus = true,
                onSelectionChanged = { drafts += it }
            )
            recordDeliveredEvents(requireNotNull(dialog))
        }
        awaitDialogWindowFocus()
    }

    private fun awaitDialogWindowFocus() {
        // Input must reach a focused window after its initial Compose focus effect.
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnUiThread { dialog?.window?.decorView?.hasWindowFocus() == true }
        }
        compose.waitForIdle()
    }

    private fun choices() = listOf(
        AppActionSheet.Action(0, "Current", checked = true),
        AppActionSheet.Action(1, "Unavailable", enabled = false, checked = false),
        AppActionSheet.Action(2, "Next", checked = false)
    )

    private fun recordDeliveredEvents(dialog: Dialog) {
        val window = requireNotNull(dialog.window)
        val original = requireNotNull(window.callback)
        window.callback = object : Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                receivedKeys += event.toStamp()
                return original.dispatchKeyEvent(event)
            }

            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
                receivedMotion += MotionStamp(event.source, event.getAxisValue(MotionEvent.AXIS_Y),
                    event.getAxisValue(MotionEvent.AXIS_HAT_Y))
                return original.dispatchGenericMotionEvent(event)
            }
        }
    }

    private fun injectKey(code: Int, repeatBeforeRelease: Boolean = false, source: Int = InputDevice.SOURCE_GAMEPAD) {
        val before = receivedKeys.size
        val downTime = SystemClock.uptimeMillis()
        injectKeyEvent(code, KeyEvent.ACTION_DOWN, downTime, source = source)
        if (repeatBeforeRelease) {
            injectKeyEvent(code, KeyEvent.ACTION_DOWN, downTime, repeatCount = 1,
                flags = KeyEvent.FLAG_LONG_PRESS, source = source)
        }
        injectKeyEvent(code, KeyEvent.ACTION_UP, downTime, source = source)
        compose.waitForIdle()
        val delivered = receivedKeys.drop(before)
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue("Key $code/$action was accepted but not delivered with its source: $delivered",
                delivered.any { it.source == source && it.code == code && it.action == action })
        }
        if (repeatBeforeRelease) {
            assertTrue("Key $code repeat was not delivered: $delivered",
                delivered.any {
                    it.source == source && it.code == code &&
                        it.action == KeyEvent.ACTION_DOWN && it.repeatCount == 1 &&
                        it.downTime == downTime && !it.canceled
                })
        }
        Log.i(TAG, "Delivered source=$source code=$code down/up")
    }

    private fun injectKeyEvent(
        code: Int,
        action: Int,
        downTime: Long,
        repeatCount: Int = 0,
        flags: Int = 0,
        source: Int
    ) {
        val event = KeyEvent(downTime, SystemClock.uptimeMillis(), action, code, repeatCount, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, source)
        assertTrue("Platform rejected key $code/$action repeat=$repeatCount source=$source",
            InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true))
    }

    private fun injectJoystick(axisY: Float = 0f, hatY: Float = 0f) {
        val before = receivedMotion.size
        injectJoystickMotion(axisY, hatY)
        compose.waitForIdle()
        val delivered = receivedMotion.drop(before)
        assertTrue("Synthetic SOURCE_JOYSTICK was accepted but never reached the dialog: $delivered",
            delivered.any { it.source == InputDevice.SOURCE_JOYSTICK && it.axisY == axisY && it.hatY == hatY })
        injectJoystickMotion(0f, 0f)
        compose.waitForIdle()
        Log.i(TAG, "Delivered SOURCE_JOYSTICK AXIS_Y=$axisY HAT_Y=$hatY and neutral release")
    }

    private fun injectJoystickMotion(axisY: Float, hatY: Float) {
        val time = SystemClock.uptimeMillis()
        val properties = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_UNKNOWN
        })
        val coordinates = arrayOf(MotionEvent.PointerCoords().apply {
            setAxisValue(MotionEvent.AXIS_Y, axisY)
            setAxisValue(MotionEvent.AXIS_HAT_Y, hatY)
        })
        val event = MotionEvent.obtain(time, time, MotionEvent.ACTION_MOVE, 1, properties, coordinates,
            0, 0, 1f, 1f, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, InputDevice.SOURCE_JOYSTICK, 0)
        try {
            assertTrue("Platform rejected synthetic SOURCE_JOYSTICK AXIS_Y=$axisY HAT_Y=$hatY",
                InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private fun KeyEvent.toStamp() = KeyStamp(source, keyCode, action, repeatCount, downTime, isCanceled)

    private data class KeyStamp(
        val source: Int,
        val code: Int,
        val action: Int,
        val repeatCount: Int,
        val downTime: Long,
        val canceled: Boolean
    )
    private data class MotionStamp(val source: Int, val axisY: Float, val hatY: Float)

    private companion object {
        private const val TAG = "ActionSheetGamepad"
    }
}
