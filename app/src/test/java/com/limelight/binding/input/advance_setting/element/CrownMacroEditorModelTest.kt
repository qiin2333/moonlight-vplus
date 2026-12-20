package com.limelight.binding.input.advance_setting.element

import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Error
import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Step
import org.junit.Assert.*
import org.junit.Test

class CrownMacroEditorModelTest {
    @Test fun holdDraftRoundTripsAndReportsNothingHeld() {
        val model = CrownMacroEditorModel
        val steps = listOf(
            Step.Input("m1", true),
            Step.Wait(120),
            Step.Input("k51", true),
            Step.Input("k51", false)
        )
        val tag = model.encodeIfValid(steps, hold = true)
        assertNotNull(tag)
        assertTrue(tag!!.startsWith("CMAC:{\"hold\":true,\"steps\":["))

        val draft = model.draftFromTag(tag)
        assertNull(draft.parseError)
        assertTrue(draft.hold)
        assertFalse(draft.repeat)
        assertEquals(steps, draft.steps)
        assertTrue(draft.validation().isValid)
        assertEquals(120, draft.validation().totalMs)
        assertEquals(tag, model.encodeIfValid(draft.steps, repeat = draft.repeat, hold = draft.hold))

        val balanced = "CMAC:{\"hold\":true,\"steps\":[" +
            "{\"tag\":\"k51\",\"down\":true},{\"tag\":\"k51\",\"down\":false}]}"
        val emptyHold = model.draftFromTag(balanced)
        assertNull(emptyHold.parseError)
        assertTrue(emptyHold.hold)
        assertEquals(2, emptyHold.steps.size)
        assertEquals(Error.NOTHING_HELD, emptyHold.validation().error)
        assertNull(model.encodeIfValid(emptyHold.steps, hold = true))
    }

    @Test fun holdDraftCanBeEditedSavedAndReopened() {
        val model = CrownMacroEditorModel
        val legacy = "CMAC:[{\"tag\":\"k51\",\"down\":true},{\"tag\":\"k51\",\"down\":false}]"
        val draft = model.draftFromTag(legacy)
        assertFalse(draft.hold)
        assertTrue(draft.validation().isValid)
        assertNull(model.encodeIfValid(draft.steps, hold = true))

        val holding = model.insertInput(draft.steps, "k51", CrownMacroEditorModel.InsertMode.PRESS)!!
        assertTrue(CrownBindingActions.validateMacro(holding, hold = true).isValid)
        val holdTag = model.encodeIfValid(holding, hold = true)
        assertNotNull(holdTag)

        val reopened = model.draftFromTag(holdTag)
        assertTrue(reopened.hold)
        assertEquals(holding, reopened.steps)
        assertTrue(reopened.validation().isValid)
        assertEquals(holdTag, model.encodeIfValid(reopened.steps, hold = reopened.hold))
    }

    @Test fun holdDraftPreservesTooManyStepsAndRejectsRepeatCombination() {
        val model = CrownMacroEditorModel
        val overLimit = model.draftFromTag(
            "CMAC:{\"hold\":true,\"steps\":[" + List(65) { "{\"waitMs\":1}" }.joinToString(",") + "]}"
        )
        assertEquals(Error.TOO_MANY_STEPS, overLimit.parseError)
        assertTrue(overLimit.hold)
        assertEquals(64, overLimit.steps.size)
        assertEquals(Error.TOO_MANY_STEPS, overLimit.validation().error)

        val holdStep = listOf(Step.Input("k51", true))
        assertNull(model.encodeIfValid(holdStep, repeat = true, hold = true))
        val conflict = model.draftFromTag(
            "CMAC:{\"repeat\":true,\"hold\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true}]}"
        )
        assertEquals(Error.INVALID_JSON, conflict.parseError)
        assertTrue(conflict.steps.isEmpty())
        assertFalse(conflict.hold)
    }

    @Test fun holdMacroSurvivesWheelSerializationEscaping() {
        val steps = listOf(
            Step.Input("k51", true),
            Step.Wait(45),
            Step.Input("m1", true)
        )
        val hold = CrownBindingActions.encodeMacro(steps, hold = true)
        val sectors = listOf("k59+$hold", "gb42", hold, "")
        val stored = WheelPadBindings.serialize(sectors)
        assertEquals(sectors.size - 1, stored.count { it == ',' })
        val loaded = WheelPadBindings.load(stored, null, sectors.size)
        assertEquals(sectors, loaded.values)
        assertEquals(stored, WheelPadBindings.serialize(loaded.values))

        val parsed = CrownBindingActions.parseMacro(loaded.values[2])
        assertTrue(parsed.isValid)
        assertTrue(parsed.hold)
        assertEquals(steps, parsed.steps)
        assertNull(WheelPadBindings.popupAction("k59+$hold"))
    }
}
