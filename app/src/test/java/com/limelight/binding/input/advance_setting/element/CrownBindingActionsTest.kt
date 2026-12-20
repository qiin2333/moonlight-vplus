package com.limelight.binding.input.advance_setting.element

import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Error
import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Step
import org.junit.Assert.*
import org.junit.Test

class CrownBindingActionsTest {
    private val chord = listOf(
        Step.Input("k113", true), Step.Input("k51", true), Step.Wait(120),
        Step.Input("k51", false), Step.Input("k113", false),
        Step.Input("m1", true), Step.Wait(80), Step.Input("m1", false)
    )

    @Test fun roundTripKeepsChordOrderAndWaits() {
        val tag = CrownBindingActions.encodeMacro(chord)
        val parsed = CrownBindingActions.parseMacro(tag)
        assertTrue(parsed.isValid)
        assertEquals(chord, parsed.steps)
        assertEquals(200, parsed.validation.totalMs)
        assertTrue(tag.startsWith("CMAC:[{\"tag\":\"k113\",\"down\":true},"))
    }

    @Test fun releaseOrderNeedNotBeStackOrderButMustBalanceEachInput() {
        val crossed = listOf(Step.Input("k29", true), Step.Input("m1", true),
            Step.Input("k29", false), Step.Input("m1", false))
        assertTrue(CrownBindingActions.validateMacro(crossed).isValid)
        val reordered = crossed.toMutableList().apply { add(0, removeAt(2)) }
        val invalid = CrownBindingActions.validateMacro(reordered)
        assertEquals(Error.RELEASE_WITHOUT_PRESS, invalid.error)
        assertEquals(0, invalid.stepIndex)
    }

    @Test fun rejectsDuplicatePressAndDanglingPress() {
        assertEquals(Error.DUPLICATE_PRESS, CrownBindingActions.validateMacro(
            listOf(Step.Input("m1", true), Step.Input("m1", true), Step.Input("m1", false))).error)
        assertEquals(Error.UNRELEASED_INPUT, CrownBindingActions.validateMacro(listOf(Step.Input("k51", true))).error)
    }

    @Test fun rejectsEmptyWaitOnlyAndRecursiveOrNonDigitalActions() {
        assertEquals(Error.EMPTY, CrownBindingActions.parseMacro("CMAC:[]").validation.error)
        assertEquals(Error.NO_INPUT, CrownBindingActions.validateMacro(listOf(Step.Wait(20))).error)
        listOf("CMAC:[]", "CLYR:base", "CHLD:aim", "DCS:42", "MMS", "g4096", "LS", "k999999999999", "m6").forEach {
            assertEquals(it, Error.INVALID_INPUT, CrownBindingActions.validateMacro(
                listOf(Step.Input(it, true), Step.Input(it, false))).error)
        }
    }

    @Test fun acceptsExactLimitsRejectsOverflowAndInvalidWait() {
        val exact = listOf(Step.Input("SU", true), Step.Wait(30_000), Step.Input("SU", false))
        assertTrue(CrownBindingActions.validateMacro(exact).isValid)
        assertEquals(Error.TOO_LONG, CrownBindingActions.validateMacro(exact + Step.Wait(1)).error)
        listOf(-1, 0, 30_001, Int.MAX_VALUE).forEach {
            assertEquals(Error.INVALID_WAIT, CrownBindingActions.validateMacro(chord + Step.Wait(it)).error)
        }
        val sixtyFour = List(32) { listOf(Step.Input("m1", true), Step.Input("m1", false)) }.flatten()
        assertTrue(CrownBindingActions.parseMacro(CrownBindingActions.encodeMacro(sixtyFour)).isValid)
        assertEquals(Error.TOO_MANY_STEPS, CrownBindingActions.validateMacro(sixtyFour + Step.Wait(1)).error)
        val raw = "CMAC:" + (sixtyFour + Step.Wait(1)).joinToString(prefix = "[", postfix = "]") {
            when (it) {
                is Step.Input -> "{\"tag\":\"${it.tag}\",\"down\":${it.down}}"
                is Step.Wait -> "{\"waitMs\":${it.waitMs}}"
            }
        }
        assertEquals(Error.TOO_MANY_STEPS, CrownBindingActions.parseMacro(raw).validation.error)
    }

    @Test fun rejectsMalformedJsonCoercionsMixedFieldsDuplicatesAndTrailingData() {
        listOf(
            "", "[]", "CMAC:null", "CMAC:{}", "CMAC:[", "CMAC:[null]", "CMAC:[{}]",
            "CMAC:[{tag:'k51',down:true}]", "CMAC:[{\"waitMs\":\"20\"}]",
            "CMAC:[{\"waitMs\":1.5}]", "CMAC:[{\"waitMs\":1e2}]", "CMAC:[{\"waitMs\":2147483648}]",
            "CMAC:[{\"tag\":4,\"down\":true}]", "CMAC:[{\"tag\":\"k51\",\"down\":\"true\"}]",
            "CMAC:[{\"tag\":\"k51\",\"down\":null}]", "CMAC:[{\"tag\":\"k51\"}]",
            "CMAC:[{\"waitMs\":2,\"tag\":\"k51\",\"down\":true}]", "CMAC:[{\"waitMs\":2,\"extra\":0}]",
            "CMAC:[{\"waitMs\":2,\"waitMs\":3}]", "CMAC:[] []", "CMAC:[] trailing", "CMAC:[{\"waitMs\":2},]"
        ).forEach { assertEquals(it, Error.INVALID_JSON, CrownBindingActions.parseMacro(it).validation.error) }
        assertEquals(Error.INVALID_JSON, CrownBindingActions.parseMacro(null).validation.error)
    }

    @Test fun parsesStrictJsonInAnyObjectFieldOrder() {
        val parsed = CrownBindingActions.parseMacro("CMAC: [ {\"down\":true,\"tag\":\"k51\"}, {\"tag\":\"k51\",\"down\":false} ]")
        assertTrue(parsed.isValid)
        assertEquals(listOf(Step.Input("k51", true), Step.Input("k51", false)), parsed.steps)
    }

    @Test fun retiredLayerTagsAreRecognizedEvenWithMissingOrMalformedIds() {
        listOf("CLYR:base", "CHLD:aim", "CLYR:missing", "CHLD:custom-42", "CLYR:", "CHLD: ",
            "CLYR:base:aim", "CLYR:base\n", "CLYR:" + "x".repeat(129)).forEach {
            assertTrue(it, CrownBindingActions.isRetiredLayerTag(it))
        }
        listOf(null, "", "null", "DCS:42", "CMAC:[]", "k51", "MMS", "CLYR", "CHLD",
            "clyr:base", "chld:aim", "prefixCLYR:base", " CLYR:base").forEach {
            assertFalse(it, CrownBindingActions.isRetiredLayerTag(it))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun encoderRefusesInvalidSequence() {
        CrownBindingActions.encodeMacro(listOf(Step.Input("k51", true)))
    }

    @Test fun holdMacroUsesWrapperAndKeepsHeldInput() {
        val steps = listOf(
            Step.Input("m1", true), Step.Wait(150),
            Step.Input("k1", true), Step.Input("k1", false)
        )
        val tag = CrownBindingActions.encodeMacro(steps, hold = true)
        assertTrue(tag.startsWith("CMAC:{\"hold\":true,\"steps\":["))
        val parsed = CrownBindingActions.parseMacro(tag)
        assertTrue(parsed.isValid)
        assertTrue(parsed.hold)
        assertFalse(parsed.repeat)
        assertEquals(steps, parsed.steps)
        assertEquals(150, parsed.validation.totalMs)
        assertEquals(tag, CrownBindingActions.encodeMacro(parsed.steps, hold = parsed.hold))

        // Legacy formats keep their exact shape when hold is not enabled.
        val click = listOf(Step.Input("k51", true), Step.Input("k51", false))
        val legacy = CrownBindingActions.encodeMacro(click)
        assertTrue(legacy.startsWith("CMAC:["))
        assertFalse(CrownBindingActions.parseMacro(legacy).hold)
        assertEquals(
            "CMAC:{\"repeat\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true},{\"tag\":\"k51\",\"down\":false}]}",
            CrownBindingActions.encodeMacro(click, repeat = true)
        )
    }

    @Test fun holdValidationRequiresFinalHeldInputAndKeepsOriginalErrors() {
        val click = listOf(Step.Input("k51", true), Step.Input("k51", false))
        assertEquals(Error.NOTHING_HELD, CrownBindingActions.validateMacro(click, hold = true).error)
        assertTrue(CrownBindingActions.validateMacro(listOf(Step.Input("k51", true)), hold = true).isValid)
        assertEquals(
            Error.UNRELEASED_INPUT,
            CrownBindingActions.validateMacro(listOf(Step.Input("k51", true)), hold = false).error
        )
        assertEquals(Error.NO_INPUT, CrownBindingActions.validateMacro(listOf(Step.Wait(20)), hold = true).error)
        assertEquals(
            Error.DUPLICATE_PRESS,
            CrownBindingActions.validateMacro(
                listOf(Step.Input("m1", true), Step.Input("m1", true)), hold = true
            ).error
        )
        assertEquals(
            Error.RELEASE_WITHOUT_PRESS,
            CrownBindingActions.validateMacro(
                listOf(Step.Input("m1", false)), hold = true
            ).error
        )
        assertEquals(
            Error.INVALID_INPUT,
            CrownBindingActions.validateMacro(
                listOf(Step.Input("W", true)), hold = true
            ).error
        )
        val tooLong = listOf(Step.Input("m1", true), Step.Wait(30_000), Step.Wait(1))
        assertEquals(Error.TOO_LONG, CrownBindingActions.validateMacro(tooLong, hold = true).error)
        val tooMany = List(65) { Step.Input("m1", true) }
        assertEquals(Error.TOO_MANY_STEPS, CrownBindingActions.validateMacro(tooMany, hold = true).error)
    }

    @Test fun repeatAndHoldCannotBothBeEnabled() {
        val holdSteps = listOf(Step.Input("k51", true))
        try {
            CrownBindingActions.encodeMacro(holdSteps, repeat = true, hold = true)
            fail("repeat+hold must be rejected")
        } catch (_: IllegalArgumentException) {
        }
        val raw = "CMAC:{\"repeat\":true,\"hold\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true}]}"
        assertEquals(Error.INVALID_JSON, CrownBindingActions.parseMacro(raw).validation.error)
        val rawReversed = "CMAC:{\"hold\":true,\"repeat\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true}]}"
        assertEquals(Error.INVALID_JSON, CrownBindingActions.parseMacro(rawReversed).validation.error)
    }

    @Test fun parsesHoldWrapperStrictlyAndAnyFieldOrderWithEscapedStrings() {
        val raw = "CMAC:{\"steps\":[{\"tag\":\"\\u006b51\",\"down\":true}],\"hold\":true}"
        val parsed = CrownBindingActions.parseMacro(raw)
        assertTrue(parsed.isValid)
        assertTrue(parsed.hold)
        assertFalse(parsed.repeat)
        assertEquals(listOf(Step.Input("k51", true)), parsed.steps)
        assertEquals(
            "CMAC:{\"hold\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true}]}",
            CrownBindingActions.encodeMacro(parsed.steps, hold = parsed.hold)
        )

        val balancedHold = "CMAC:{\"hold\":true,\"steps\":[" +
            "{\"tag\":\"k51\",\"down\":true},{\"tag\":\"k51\",\"down\":false}]}"
        val nothingHeld = CrownBindingActions.parseMacro(balancedHold)
        assertFalse(nothingHeld.isValid)
        assertTrue(nothingHeld.hold)
        assertEquals(Error.NOTHING_HELD, nothingHeld.validation.error)
        assertEquals(2, nothingHeld.steps.size)

        val holdFalse = CrownBindingActions.parseMacro(
            "CMAC:{\"hold\":false,\"steps\":[{\"tag\":\"k51\",\"down\":true},{\"tag\":\"k51\",\"down\":false}]}"
        )
        assertTrue(holdFalse.isValid)
        assertFalse(holdFalse.hold)

        listOf(
            "CMAC:{\"hold\":\"true\",\"steps\":[{\"tag\":\"k51\",\"down\":true}]}",
            "CMAC:{\"hold\":true,\"hold\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true}]}",
            "CMAC:{\"hold\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true}],\"extra\":0}",
            "CMAC:{\"hold\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true}]} trailing",
            "CMAC:{\"hold\":true}",
            "CMAC:{\"hold\":true,\"steps\":[{\"tag\":\"k51\",\"down\":true}],}"
        ).forEach { assertEquals(it, Error.INVALID_JSON, CrownBindingActions.parseMacro(it).validation.error) }
    }
}
