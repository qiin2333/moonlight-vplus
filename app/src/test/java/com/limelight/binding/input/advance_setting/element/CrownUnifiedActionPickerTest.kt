package com.limelight.binding.input.advance_setting.element

import android.view.KeyEvent
import com.limelight.R
import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Error
import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Step
import com.limelight.binding.input.advance_setting.element.CrownMacroEditorModel.InsertMode
import com.limelight.binding.input.advance_setting.element.CrownUnifiedActionPickerData.Group
import com.limelight.binding.input.advance_setting.element.CrownUnifiedActionPickerData.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownUnifiedActionPickerTest {

    @Test
    fun keycapOrderMatchesStage4Contract() {
        val expectedLabels = listOf(
            "Esc", "Tab", "`", "1", "2", "3", "4", "5",
            "Q", "W", "E", "R", "T",
            "A", "S", "D", "F", "G",
            "Z", "X", "C", "V", "B",
            "Shift", "Ctrl", "Alt", "Space", "Enter", "Backspace"
        )
        val expectedTags = listOf(
            "k111", "k61", "k68", "k8", "k9", "k10", "k11", "k12",
            "k45", "k51", "k33", "k46", "k48",
            "k29", "k47", "k32", "k34", "k35",
            "k54", "k52", "k31", "k50", "k30",
            "k59", "k113", "k57", "k62", "k66", "k67"
        )

        assertEquals(expectedLabels, CrownUnifiedActionPickerData.keycapItems.map { it.fallbackLabel })
        assertEquals(expectedTags, CrownUnifiedActionPickerData.keycapItems.map { it.tag })
        assertEquals(listOf(8, 5, 5, 5, 6), CrownUnifiedActionPickerData.keycapRows.map { it.size })
        assertEquals(
            CrownUnifiedActionPickerData.keycapRows.flatten(),
            CrownUnifiedActionPickerData.keycapItems
        )
        // Cross-check representative tags against Android KeyEvent constants.
        assertEquals("k${KeyEvent.KEYCODE_ESCAPE}", CrownUnifiedActionPickerData.keycapItems[0].tag)
        assertEquals("k${KeyEvent.KEYCODE_TAB}", CrownUnifiedActionPickerData.keycapItems[1].tag)
        assertEquals("k${KeyEvent.KEYCODE_1}", CrownUnifiedActionPickerData.keycapItems[3].tag)
        assertEquals("k${KeyEvent.KEYCODE_W}", CrownUnifiedActionPickerData.keycapItems[9].tag)
        assertEquals("k${KeyEvent.KEYCODE_A}", CrownUnifiedActionPickerData.keycapItems[13].tag)
        assertEquals("k${KeyEvent.KEYCODE_SHIFT_LEFT}", CrownUnifiedActionPickerData.keycapItems[23].tag)
        assertEquals("k${KeyEvent.KEYCODE_SPACE}", CrownUnifiedActionPickerData.keycapItems[26].tag)
        assertEquals("k${KeyEvent.KEYCODE_DEL}", CrownUnifiedActionPickerData.keycapItems[28].tag)
    }

    @Test
    fun mouseAndWheelTagsMatchExistingBindingContract() {
        assertEquals(
            listOf("m1", "m3", "m2", "m4", "m5"),
            CrownUnifiedActionPickerData.mouseItems.map { it.tag }
        )
        assertEquals(
            listOf("Left", "Right", "Middle", "Side 1", "Side 2"),
            CrownUnifiedActionPickerData.mouseItems.map { it.fallbackLabel }
        )
        assertEquals(
            listOf("SU", "SD"),
            CrownUnifiedActionPickerData.wheelItems.map { it.tag }
        )
        assertEquals("mouse_left", CrownUnifiedActionPickerData.findByTag("m1")!!.id)
        assertEquals("mouse_side2", CrownUnifiedActionPickerData.findByTag("m5")!!.id)
        assertEquals("wheel_up", CrownUnifiedActionPickerData.findByTag("SU")!!.id)
        assertEquals("wheel_down", CrownUnifiedActionPickerData.findByTag("SD")!!.id)
    }

    @Test
    fun gamepadTagsMatchExistingBindingContract() {
        val expectedTags = listOf(
            "g4096", "g8192", "g16384", "g32768",
            "g256", "g512", "lt", "rt",
            "g1", "g2", "g4", "g8",
            "g64", "g128", "g32", "g16"
        )
        val expectedLabels = listOf(
            "A", "B", "X", "Y",
            "LB", "RB", "LT", "RT",
            "↑", "↓", "←", "→",
            "LS", "RS", "View", "Menu"
        )
        assertEquals(expectedTags, CrownUnifiedActionPickerData.gamepadItems.map { it.tag })
        assertEquals(expectedLabels, CrownUnifiedActionPickerData.gamepadItems.map { it.fallbackLabel })
        assertEquals("g4096", CrownUnifiedActionPickerData.findByTag("g4096")!!.tag)
        assertEquals("g32768", CrownUnifiedActionPickerData.findByTag("g32768")!!.tag)
        assertEquals("lt", CrownUnifiedActionPickerData.findByTag("lt")!!.tag)
        assertEquals("g32", CrownUnifiedActionPickerData.findByTag("g32")!!.tag)
        assertEquals("g16", CrownUnifiedActionPickerData.findByTag("g16")!!.tag)
        assertNull(CrownUnifiedActionPickerData.findByTag("G4096"))
        assertNull(CrownUnifiedActionPickerData.findByTag(""))
        assertNull(CrownUnifiedActionPickerData.findByTag(null))
    }

    @Test
    fun allSelectableTagsAreUnique() {
        val tags = CrownUnifiedActionPickerData.keyboardMouseItems
            .plus(CrownUnifiedActionPickerData.gamepadItems)
            .map { it.tag }
        assertEquals(tags.size, tags.toSet().size)
    }

    @Test
    fun tabsAndPaginationDataFollowFiveTabContract() {
        val data = CrownUnifiedActionPickerData
        assertEquals(
            listOf(
                Tab.KEYBOARD,
                Tab.GAMEPAD,
                Tab.MACRO,
                Tab.MOUSE,
                Tab.SYSTEM
            ),
            data.allTabs
        )
        assertEquals(5, data.displayTabs().size)
        assertEquals(data.allTabs, data.displayTabs())

        assertEquals(
            data.keycapItems,
            data.itemsForTab(Tab.KEYBOARD)
        )
        assertEquals(29, data.itemsForTab(Tab.KEYBOARD).size)
        assertEquals(
            data.mouseItems + data.wheelItems,
            data.itemsForTab(Tab.MOUSE)
        )
        assertEquals(7, data.itemsForTab(Tab.MOUSE).size)
        assertTrue(data.itemsForTab(Tab.KEYBOARD).none {
            it.group == Group.MOUSE || it.group == Group.WHEEL
        })
        assertEquals(data.gamepadItems, data.itemsForTab(Tab.GAMEPAD))
        assertEquals(16, data.itemsForTab(Tab.GAMEPAD).size)
        for (dynamicTab in listOf(Tab.MACRO, Tab.SYSTEM)) {
            assertTrue(data.itemsForTab(dynamicTab).isEmpty())
        }

        assertEquals(Tab.KEYBOARD, data.tabForItem(data.keycapItems.first()))
        assertEquals(Tab.MOUSE, data.tabForItem(data.mouseItems.first()))
        assertEquals(Tab.MOUSE, data.tabForItem(data.wheelItems.first()))
        assertEquals(Tab.GAMEPAD, data.tabForItem(data.gamepadItems.first()))
    }

    @Test
    fun visibilityFlagsFilterTabsOrderAndInitialSelection() {
        val data = CrownUnifiedActionPickerData
        assertEquals(
            listOf(Tab.KEYBOARD, Tab.GAMEPAD, Tab.MOUSE, Tab.SYSTEM),
            data.displayTabs(allowMacro = false)
        )
        assertEquals(
            listOf(Tab.GAMEPAD, Tab.MACRO, Tab.MOUSE, Tab.SYSTEM),
            data.displayTabs(keyboardVisible = false)
        )
        assertEquals(
            listOf(Tab.KEYBOARD, Tab.GAMEPAD, Tab.MACRO, Tab.SYSTEM),
            data.displayTabs(mouseVisible = false)
        )
        assertEquals(
            listOf(Tab.KEYBOARD, Tab.MACRO, Tab.MOUSE, Tab.SYSTEM),
            data.displayTabs(gamepadVisible = false)
        )
        assertEquals(
            listOf(Tab.SYSTEM),
            data.displayTabs(
                allowMacro = false,
                keyboardVisible = false,
                mouseVisible = false,
                gamepadVisible = false
            )
        )
        assertEquals(
            listOf(Tab.MACRO, Tab.SYSTEM),
            data.displayTabs(
                allowMacro = true,
                keyboardVisible = false,
                mouseVisible = false,
                gamepadVisible = false
            )
        )
        assertFalse(data.isTabVisible(Tab.KEYBOARD, keyboardVisible = false))
        assertFalse(data.isTabVisible(Tab.MOUSE, mouseVisible = false))
        assertFalse(data.isTabVisible(Tab.GAMEPAD, gamepadVisible = false))
        assertFalse(data.isTabVisible(Tab.MACRO, allowMacro = false))
        assertTrue(data.isTabVisible(Tab.SYSTEM, allowMacro = false, keyboardVisible = false,
            mouseVisible = false, gamepadVisible = false))

        val default = data.resolveInitialSelection(null)
        assertEquals(Tab.KEYBOARD, default.tab)
        assertEquals("key_w", default.item.id)
        assertEquals("k51", default.item.tag)

        val unknown = data.resolveInitialSelection("unknown-tag")
        assertEquals(Tab.KEYBOARD, unknown.tab)
        assertEquals("k51", unknown.item.tag)

        val key = data.resolveInitialSelection("k111")
        assertEquals(Tab.KEYBOARD, key.tab)
        assertEquals("Esc", key.item.fallbackLabel)

        val mouse = data.resolveInitialSelection("m4")
        assertEquals(Tab.MOUSE, mouse.tab)
        assertEquals("mouse_side1", mouse.item.id)

        val wheel = data.resolveInitialSelection("SU")
        assertEquals(Tab.MOUSE, wheel.tab)
        assertEquals("wheel_up", wheel.item.id)

        val gamepad = data.resolveInitialSelection("g32768")
        assertEquals(Tab.GAMEPAD, gamepad.tab)
        assertEquals("Y", gamepad.item.fallbackLabel)
        assertEquals("gp_y", gamepad.item.id)

        // Hidden devices/macros fall back to the first visible tab's default item.
        val keyWhileKeyboardHidden = data.resolveInitialSelection("k51", keyboardVisible = false)
        assertEquals(Tab.GAMEPAD, keyWhileKeyboardHidden.tab)
        assertEquals("g4096", keyWhileKeyboardHidden.item.tag)

        val mouseWhileMouseHidden = data.resolveInitialSelection("m1", mouseVisible = false)
        assertEquals(Tab.KEYBOARD, mouseWhileMouseHidden.tab)
        assertEquals("k51", mouseWhileMouseHidden.item.tag)

        val gamepadWhileGamepadHidden = data.resolveInitialSelection("g4096", gamepadVisible = false)
        assertEquals(Tab.KEYBOARD, gamepadWhileGamepadHidden.tab)
        assertEquals("k51", gamepadWhileGamepadHidden.item.tag)

        val mouseWhileKeyboardAndMouseHidden = data.resolveInitialSelection(
            "m1", keyboardVisible = false, mouseVisible = false
        )
        assertEquals(Tab.GAMEPAD, mouseWhileKeyboardAndMouseHidden.tab)
        assertEquals("g4096", mouseWhileKeyboardAndMouseHidden.item.tag)

        val onlySystem = data.resolveInitialSelection(
            "CMAC:[{\"tag\":\"k51\",\"down\":true},{\"tag\":\"k51\",\"down\":false}]",
            allowMacro = false,
            keyboardVisible = false,
            mouseVisible = false,
            gamepadVisible = false
        )
        assertEquals(Tab.SYSTEM, onlySystem.tab)
        assertEquals("null", onlySystem.item.tag)
        assertEquals(Group.SYSTEM, onlySystem.item.group)
    }

    @Test
    fun initialSelectionResolvesMacroAndDeviceMappings() {
        val data = CrownUnifiedActionPickerData
        assertEquals(Tab.KEYBOARD, data.resolveInitialSelection("k144").tab)
        assertEquals("k144", data.resolveInitialSelection("k144").item.tag)
        assertEquals(Tab.GAMEPAD, data.resolveInitialSelection("g1024").tab)
        assertEquals(Tab.GAMEPAD, data.resolveInitialSelection("LS").tab)
        data.systemTags.forEach { assertEquals(Tab.SYSTEM, data.resolveInitialSelection(it).tab) }
        assertEquals(Tab.SYSTEM, data.resolveInitialSelection("DCS:42").tab)
        assertEquals("DCS:42", data.resolveInitialSelection("DCS:42").item.tag)
    }

    @Test
    fun restoredBindingsSelectTheirActualPageIncludingInvalidMacro() {
        val data = CrownUnifiedActionPickerData
        assertEquals(Tab.MACRO, data.resolveInitialSelection("CMAC:[bad-json]").tab)
        assertEquals(Group.MACRO, data.resolveInitialSelection("CMAC:[bad-json]").item.group)

        val legacyMacro = CrownBindingActions.encodeMacro(
            listOf(Step.Input("k51", true), Step.Input("k51", false))
        )
        assertEquals(Tab.MACRO, data.resolveInitialSelection(legacyMacro).tab)
        assertNotNull(data.findByTag(legacyMacro))
        assertNotNull(data.findByTag(legacyMacro, allowMacro = true))
        assertNull(data.findByTag(legacyMacro, allowMacro = false))
        assertNotNull(data.findByTag("m1", allowMacro = false))

        // allowMacro=false must not keep a macro initialTag on the macro tab.
        val disallowed = data.resolveInitialSelection(legacyMacro, allowMacro = false)
        assertEquals(Tab.KEYBOARD, disallowed.tab)
        assertEquals("k51", disallowed.item.tag)
        assertFalse(disallowed.tab == Tab.MACRO)
        assertFalse(disallowed.item.group == Group.MACRO)
        assertFalse(data.displayTabs(allowMacro = false).contains(Tab.MACRO))
    }

    @Test
    fun retiredLayerBindingsResolveToUnsetSystemActionRatherThanW() {
        val data = CrownUnifiedActionPickerData
        val empty = data.findByTag("null")!!
        listOf("CLYR:base", "CHLD:aim", "CLYR:missing", "CHLD:missing", "CLYR:", "CHLD: ",
            "CLYR:base:aim", "CLYR:base\n", "CHLD:" + "x".repeat(129), "  CLYR:base  ").forEach { tag ->
            val selection = data.resolveInitialSelection(tag)
            assertEquals(tag, Tab.SYSTEM, selection.tab)
            assertEquals(tag, Group.SYSTEM, selection.item.group)
            assertEquals(tag, "null", selection.item.tag)
            assertEquals(tag, empty, selection.item)
            assertEquals(tag, empty, data.findByTag(tag))
            assertEquals(tag, R.string.empty_value, selection.item.labelRes)
            assertFalse(tag, selection.item == data.defaultKeyboardItem)
        }
    }

    @Test
    fun macroDraftLoadsLegacyCmacAndRejectsMalformedData() {
        val model = CrownMacroEditorModel
        assertEquals(CrownMacroEditorModel.Draft(emptyList()), model.draftFromTag(null))
        assertEquals(CrownMacroEditorModel.Draft(emptyList()), model.draftFromTag("k51"))
        assertEquals(CrownMacroEditorModel.Draft(emptyList()), model.draftFromTag(""))

        val legacy = "CMAC:[{\"tag\":\"k51\",\"down\":true},{\"waitMs\":120}," +
            "{\"tag\":\"k51\",\"down\":false}]"
        val draft = model.draftFromTag(legacy)
        assertNull(draft.parseError)
        assertEquals(
            listOf(Step.Input("k51", true), Step.Wait(120), Step.Input("k51", false)),
            draft.steps
        )
        assertTrue(draft.validation().isValid)
        assertEquals(120, draft.validation().totalMs)
        assertEquals(legacy, model.encodeIfValid(draft.steps))

        val bad = model.draftFromTag("CMAC:[bad-json]")
        assertEquals(Error.INVALID_JSON, bad.parseError)
        assertTrue(bad.steps.isEmpty())
        assertEquals(Error.INVALID_JSON, bad.validation().error)
        assertNull(model.encodeIfValid(bad.steps))

        val emptyMacro = model.draftFromTag("CMAC:[]")
        assertNull(emptyMacro.parseError)
        assertTrue(emptyMacro.steps.isEmpty())
        assertEquals(Error.EMPTY, emptyMacro.validation().error)

        val overLimit = model.draftFromTag(
            "CMAC:[" + List(65) { "{\"waitMs\":1}" }.joinToString(",") + "]"
        )
        assertEquals(Error.TOO_MANY_STEPS, overLimit.parseError)
        assertEquals(64, overLimit.steps.size)
        assertEquals(Error.TOO_MANY_STEPS, overLimit.validation().error)

        val duplicatePress = model.draftFromTag(
            "CMAC:[{\"tag\":\"k51\",\"down\":true},{\"tag\":\"k51\",\"down\":true}," +
                "{\"tag\":\"k51\",\"down\":false}]"
        )
        assertNull(duplicatePress.parseError)
        assertEquals(3, duplicatePress.steps.size)
        assertEquals(Error.DUPLICATE_PRESS, duplicatePress.validation().error)
        assertEquals(1, duplicatePress.validation().stepIndex)
        assertNull(model.encodeIfValid(duplicatePress.steps))
    }

    @Test
    fun macroInsertionClicksPressReleaseWaitAndLimits() {
        val model = CrownMacroEditorModel
        val clicked = model.insertInput(emptyList(), "k51", InsertMode.CLICK)!!
        assertEquals(listOf(Step.Input("k51", true), Step.Input("k51", false)), clicked)
        assertTrue(CrownBindingActions.validateMacro(clicked).isValid)
        assertEquals(0, model.totalMs(clicked))

        val pressed = model.insertInput(emptyList(), "k51", InsertMode.PRESS)!!
        assertEquals(listOf(Step.Input("k51", true)), pressed)
        assertEquals(Error.DUPLICATE_PRESS, model.insertionError(pressed, "k51", InsertMode.PRESS))
        assertEquals(Error.DUPLICATE_PRESS, model.insertionError(pressed, "k51", InsertMode.CLICK))
        assertNull(model.insertionError(pressed, "k51", InsertMode.RELEASE))
        val withOtherClick = model.insertInput(pressed, "m1", InsertMode.CLICK)!!
        assertEquals(
            listOf(Step.Input("k51", true), Step.Input("m1", true),
                Step.Input("m1", false), Step.Input("k51", false)),
            model.insertInput(withOtherClick, "k51", InsertMode.RELEASE)
        )
        assertEquals(Error.RELEASE_WITHOUT_PRESS, model.insertionError(clicked, "k51", InsertMode.RELEASE))
        assertNull(model.insertInput(clicked, "k51", InsertMode.RELEASE))

        listOf("g4096", "CMAC:[]", "MMS", "LS", "m6").forEach { tag ->
            listOf(InsertMode.CLICK, InsertMode.PRESS, InsertMode.RELEASE).forEach { mode ->
                assertEquals(tag, Error.INVALID_INPUT, model.insertionError(emptyList(), tag, mode))
            }
        }

        assertEquals(Error.INVALID_WAIT, model.waitInsertionError(emptyList(), 0))
        assertEquals(Error.INVALID_WAIT, model.waitInsertionError(emptyList(), 30_001))
        assertEquals(Error.INVALID_WAIT, model.waitInsertionError(emptyList(), -1))
        assertNull(model.waitInsertionError(emptyList(), 30_000))
        val waitOnly = model.insertWait(emptyList(), 30_000)!!
        assertEquals(Error.TOO_LONG, model.waitInsertionError(waitOnly, 1))
        assertEquals(Error.TOO_MANY_STEPS, model.waitInsertionError(List(64) { Step.Wait(1) }, 1))
        assertNull(model.insertWait(emptyList(), 0))

        val sixtyTwo = List(31) { Step.Input("k51", true) to Step.Input("k51", false) }
            .flatMap { listOf(it.first, it.second) }
        assertEquals(62, sixtyTwo.size)
        assertNull(model.insertionError(sixtyTwo, "k51", InsertMode.CLICK))
        val sixtyFour = model.insertInput(sixtyTwo, "k51", InsertMode.CLICK)!!
        assertEquals(64, sixtyFour.size)
        assertEquals(Error.TOO_MANY_STEPS, model.insertionError(sixtyFour, "k51", InsertMode.CLICK))
        assertEquals(Error.TOO_MANY_STEPS, model.insertionError(sixtyFour, "k51", InsertMode.PRESS))
        assertEquals(Error.TOO_MANY_STEPS, model.waitInsertionError(sixtyFour, 10))
        assertNull(model.insertInput(sixtyFour, "k51", InsertMode.CLICK))
    }

    @Test
    fun macroTimelineWaitEditingReorderDeleteAndEncode() {
        val model = CrownMacroEditorModel
        var steps = model.insertInput(emptyList(), "k51", InsertMode.CLICK)!!
        steps = model.insertWait(steps, 100)!!
        steps = model.insertInput(steps, "m1", InsertMode.PRESS)!!
        steps = model.insertInput(steps, "k51", InsertMode.PRESS)!!
        steps = model.insertInput(steps, "k51", InsertMode.RELEASE)!!
        steps = model.insertInput(steps, "m1", InsertMode.RELEASE)!!
        assertEquals(7, steps.size)
        assertEquals(100, model.totalMs(steps))
        assertTrue(CrownBindingActions.validateMacro(steps).isValid)

        val waitIndex = steps.indexOfFirst { it is Step.Wait }
        val updated = model.updateWait(steps, waitIndex, 250)
        assertEquals(250, model.totalMs(updated))
        assertTrue(CrownBindingActions.validateMacro(updated).isValid)
        assertEquals(steps, model.updateWait(steps, 0, 250))
        assertEquals(Error.INVALID_WAIT, CrownBindingActions.validateMacro(
            model.updateWait(steps, waitIndex, 0)
        ).error)

        val moved = model.moveStep(updated, waitIndex, -2)!!
        assertEquals(Step.Wait(250), moved[0])
        assertNull(model.moveStep(updated, 0, -1))
        assertNull(model.moveStep(updated, waitIndex, 10))

        val deleted = model.deleteStep(updated, waitIndex)
        assertEquals(updated.size - 1, deleted.size)
        assertEquals(0, model.totalMs(deleted))
        assertEquals(updated, model.deleteStep(updated, 99))

        val tag = model.encodeIfValid(deleted)!!
        assertTrue(tag.startsWith(CrownBindingActions.MACRO_PREFIX))
        val parsed = CrownBindingActions.parseMacro(tag)
        assertTrue(parsed.isValid)
        assertEquals(deleted, parsed.steps)

        val broken = model.moveStep(listOf(Step.Input("k51", true), Step.Input("k51", false)), 1, -1)!!
        assertEquals(Error.RELEASE_WITHOUT_PRESS, CrownBindingActions.validateMacro(broken).error)
        assertNull(model.encodeIfValid(broken))
        assertEquals(emptyList<Step>(), model.deleteStep(emptyList(), 0))
    }
}
