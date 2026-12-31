package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelPadBindingsTest {
    @Test fun popupCommitsOneFullLoopAndNeverPartiallyExecutesAHoldChord() {
        val press = CrownBindingActions.Step.Input("k51", true)
        val steps = listOf(CrownBindingActions.Step.Wait(100), press, press.copy(down = false))
        val loop = CrownBindingActions.encodeMacro(steps, repeat = true)
        val hold = CrownBindingActions.encodeMacro(listOf(press), hold = true)
        assertEquals("k59+${CrownBindingActions.encodeMacro(steps)}", WheelPadBindings.popupAction("k59+$loop"))
        assertEquals(null, WheelPadBindings.popupAction("k59+$hold"))
        assertEquals("gb42", WheelPadBindings.popupAction("gb42"))
        assertEquals("k59+$hold", WheelPadBindings.load(WheelPadBindings.serialize(listOf("k59+$hold", "m1")), null, 2).values[0])
    }

    @Test fun macroCommasNeverSplitNeighbouringSectorsOrChangeChordKeys() {
        val macro = CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k51", true), CrownBindingActions.Step.Wait(45),
            CrownBindingActions.Step.Input("k51", false)
        ))
        val sectors = listOf("gb42", "k59+$macro+m1", "", macro, "k32", "")
        val stored = WheelPadBindings.serialize(sectors)
        assertEquals(sectors.size - 1, stored.count { it == ',' })
        val loaded = WheelPadBindings.load(stored, null, sectors.size)
        assertEquals(sectors, loaded.values)
        assertEquals(stored, WheelPadBindings.serialize(loaded.values))
    }

    @Test
    fun emptyAndTrailingSlotsRetainTheirBindings() {
        val loaded = WheelPadBindings.load("k51,,k47,", null, 4)
        assertEquals(listOf("k51", "", "k47", ""), loaded.values)
        assertEquals(listOf("", "", "", ""), loaded.names)
    }

    @Test
    fun legacyInlineNamesKeepTheirSectorAndPipeCharacters() {
        val loaded = WheelPadBindings.load("k51|Up,gb42|Group|extra,,k47", null, 4)
        assertEquals(listOf("k51", "gb42", "", "k47"), loaded.values)
        assertEquals(listOf("Up", "Group|extra", "", ""), loaded.names)
    }

    @Test
    fun separateNamesPreserveCommasAndOverrideLegacyNames() {
        val loaded = WheelPadBindings.load("k51|Old,,gb42", listOf("Up,", "", "Group|one,two"), 3)
        assertEquals(listOf("k51", "", "gb42"), loaded.values)
        assertEquals(listOf("Up,", "", "Group|one,two"), loaded.names)
    }

    @Test
    fun missingValuesAndShortNameArraysArePaddedIndependently() {
        val loaded = WheelPadBindings.load("k51", listOf("First", "Second"), 4)
        assertEquals(listOf("k51", "null", "null", "null"), loaded.values)
        assertEquals(listOf("First", "Second", "", ""), loaded.names)
        assertEquals(listOf("null", "null"), WheelPadBindings.load(null, null, 2).values)
    }

    @Test
    fun excessSavedSlotsCannotBreakCountReductionOrReappearOnExpansion() {
        val loaded = WheelPadBindings.load("k51|Up,k32|Right,k47|Down,k29|Left,k30,k31,k32", null, 4)
        assertEquals(listOf("k51", "k32", "k47", "k29"), loaded.values)
        assertEquals(listOf("Up", "Right", "Down", "Left"), loaded.names)
        WheelPadBindings.resize(loaded.values, loaded.names, 2)
        assertEquals(listOf("k51", "k32"), loaded.values)
        assertEquals(listOf("Up", "Right"), loaded.names)
        WheelPadBindings.resize(loaded.values, loaded.names, 3)
        assertEquals(listOf("k51", "k32", "null"), loaded.values)
        assertEquals(listOf("Up", "Right", ""), loaded.names)
    }

    @Test
    fun resizingUnequalListsPreservesExistingSlotsWithoutUnderflow() {
        val values = mutableListOf("k51", "k32", "k47", "k29", "k30")
        val names = mutableListOf("First")
        WheelPadBindings.resize(values, names, 2)
        assertEquals(listOf("k51", "k32"), values)
        assertEquals(listOf("First", ""), names)
    }

    @Test
    fun layerActionsEscapeAttachmentPipesAndMacroCommasPerSectorAndChord() {
        val macro = CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(45),
            CrownBindingActions.Step.Input("k51", false)
        ))
        val sectors = listOf(
            "@toggle:L|k51",
            "@hold:layer-2|$macro",
            "k59+@switch:L|m1+k32",
            "",
            "@toggle:layer-9",
            "gb42"
        )
        val stored = WheelPadBindings.serialize(sectors)
        assertEquals("@toggle:L/k51,", WheelPadBindings.serialize(listOf("@toggle:L|k51", "")))
        assertTrue(stored.startsWith("@toggle:L/k51,@hold:layer-2/CMAC:"))
        assertEquals(sectors.size - 1, stored.count { it == ',' })
        assertTrue(stored.contains("%2C"))
        val loaded = WheelPadBindings.load(stored, null, sectors.size)
        assertEquals(sectors, loaded.values)
        assertEquals(stored, WheelPadBindings.serialize(loaded.values))
    }

    @Test
    fun legacyLayerAttachmentsAndInlineNamesRemainRecognizable() {
        val loaded = WheelPadBindings.load(
            "@toggle:L|k51,@hold:L|k32|Up,@switch:L|Name,k59+@toggle:L|k51|held,k47",
            null,
            5
        )
        assertEquals(listOf(
            "@toggle:L|k51", "@hold:L|k32", "@switch:L", "k59+@toggle:L|k51", "k47"
        ), loaded.values)
        assertEquals(listOf("", "Up", "Name", "held", ""), loaded.names)
    }

    @Test
    fun separateNamesOverrideLegacyLayerAttachmentNames() {
        val loaded = WheelPadBindings.load(
            "@toggle:L|k51,@hold:L|k32|Legacy",
            listOf("Toggle", "Hold"),
            2
        )
        assertEquals(listOf("@toggle:L|k51", "@hold:L|k32"), loaded.values)
        assertEquals(listOf("Toggle", "Hold"), loaded.names)
    }

    @Test
    fun plainKeyNamesAndLayerIdsAreNotGloballyDecoded() {
        val plain = WheelPadBindings.load("k51%2C,k51%7C", null, 2)
        assertEquals(listOf("k51%2C", "k51%7C"), plain.values)
        assertEquals("k51%2C,k51%7C", WheelPadBindings.serialize(plain.values))

        val action = "@toggle:L%2Cx|k51"
        val stored = WheelPadBindings.serialize(listOf(action, ""))
        assertEquals("@toggle:L%2Cx/k51,", stored)
        assertEquals(action, WheelPadBindings.load(stored, null, 2).values[0])

        val literalPercentLayerId = "@toggle:L%7Ck51"
        val storedLiteral = WheelPadBindings.serialize(listOf(literalPercentLayerId, ""))
        assertEquals("$literalPercentLayerId,", storedLiteral)
        assertEquals(literalPercentLayerId, WheelPadBindings.load(storedLiteral, null, 2).values[0])
        assertEquals(literalPercentLayerId, WheelPadBindings.load(literalPercentLayerId, null, 2).values[0])

        val attachedToPercentLayerId = "$literalPercentLayerId|k32"
        val storedAttached = WheelPadBindings.serialize(listOf(attachedToPercentLayerId, ""))
        assertEquals("$literalPercentLayerId/k32,", storedAttached)
        assertEquals(attachedToPercentLayerId, WheelPadBindings.load(storedAttached, null, 2).values[0])

        val rawPercentMacro = "CMAC:%2C"
        val storedMacro = WheelPadBindings.serialize(listOf(rawPercentMacro, ""))
        assertEquals("CMAC:%252C,", storedMacro)
        assertEquals(rawPercentMacro, WheelPadBindings.load(storedMacro, null, 2).values[0])
    }

    @Test
    fun popupRejectsHoldsAndNormalizesRepeatedAttachedOrDirectMacrosOnce() {
        val press = CrownBindingActions.Step.Input("k51", true)
        val steps = listOf(press, press.copy(down = false))
        val once = CrownBindingActions.encodeMacro(steps)
        val repeated = CrownBindingActions.encodeMacro(steps, repeat = true)
        val held = CrownBindingActions.encodeMacro(listOf(press), hold = true)

        assertEquals("@toggle:L|$once", WheelPadBindings.popupAction("@toggle:L|$repeated"))
        assertNull(WheelPadBindings.popupAction("@toggle:L|$held"))
        assertNull(WheelPadBindings.popupAction("@toggle:L|CMAC:not-json"))
        assertNull(WheelPadBindings.popupAction("CMAC:not-json"))
        assertNull(WheelPadBindings.popupAction("k59+$held"))
        assertEquals("k59+$once", WheelPadBindings.popupAction("k59+$repeated"))
        assertEquals(
            "@toggle:L|$once+k59",
            WheelPadBindings.popupAction("@toggle:L|$repeated+k59")
        )
        assertEquals(
            "k59+$once+@hold:L|m1",
            WheelPadBindings.popupAction("k59+$repeated+@hold:L|m1")
        )
        assertEquals("@toggle:L|k51", WheelPadBindings.popupAction("@toggle:L|k51"))
    }

    @Test
    fun mapStoredActionsMapsOnlyExecutableItemsAndPreservesNamesAndSeparators() {
        val legacyName = "@hold:layer-1|k65|旧名+layer-1"
        val newName = "@toggle:layer-1/k51|新名+@hold:layer-1"
        val actionLikeLabel = "k51|@hold:layer-1+layer-1"
        val invalidLegacyName = "@switch:layer-1|仅名称"
        val sectors = listOf(
            legacyName,
            newName,
            "",
            "k59+@switch:layer-1|k48",
            actionLikeLabel,
            invalidLegacyName,
            ""
        )
        val expected = listOf(
            "@hold:layer-2|k65|旧名+layer-1",
            "@toggle:layer-2/k51|新名+@hold:layer-1",
            "",
            "k59+@switch:layer-2|k48",
            actionLikeLabel,
            "@switch:layer-2|仅名称",
            ""
        )
        assertEquals(expected.joinToString(","),
            WheelPadBindings.mapStoredActions(sectors.joinToString(",")) { action ->
                action.replace("layer-1", "layer-2")
            })
    }

    @Test
    fun mapStoredActionsPassesEachRawActionOnceWithoutTouchingNamesOrEmptyItems() {
        val sectorOne = "k51+@hold:L|k65|显示+名"
        val sectorTwo = "@toggle:L/k51|名称+@hold:L"
        val sectorThree = "k32|动作@hold:L+文本"
        val sectorFive = "k47+"
        val stored = listOf(sectorOne, sectorTwo, sectorThree, "", sectorFive).joinToString(",")
        val calls = mutableListOf<String>()
        val mapped = WheelPadBindings.mapStoredActions(stored) { action ->
            calls.add(action)
            action.replace("L", "M")
        }
        assertEquals(listOf("k51", "@hold:L|k65", "@toggle:L/k51", "k32", "k47"), calls)
        assertEquals(listOf(
            "k51+@hold:M|k65|显示+名",
            "@toggle:M/k51|名称+@hold:L",
            "k32|动作@hold:L+文本",
            "",
            "k47+"
        ).joinToString(","), mapped)
    }

    @Test
    fun mapStoredActionsKeepsMacroEscapingOldAttachmentsAndUnchangedItemsByteIdentical() {
        val macro = CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(45),
            CrownBindingActions.Step.Input("k51", false)
        ))
        val storedMacro = WheelPadBindings.serialize(listOf(macro))
        val stored = "$storedMacro," +
            "@hold:L|k65,@toggle:L/k51|名称+保留," +
            "@hold:L%2C层|k65," +
            "k51%2C普通+," +
            ""
        assertEquals(stored, WheelPadBindings.mapStoredActions(stored) { it })
        val legacy = "@hold:L|k65|旧+名,@toggle:L/k51|新+名,k51|普通|文本,,"
        assertEquals(legacy, WheelPadBindings.mapStoredActions(legacy) { it })
        assertEquals(
            "@hold:M|k65|旧+名,@toggle:M/k51|新+名,k51|普通|文本,,",
            WheelPadBindings.mapStoredActions(legacy) { action ->
                when (action) {
                    "@hold:L|k65" -> "@hold:M|k65"
                    "@toggle:L/k51" -> "@toggle:M/k51"
                    else -> action
                }
            }
        )
        val loaded = WheelPadBindings.load(legacy, null, 4)
        assertEquals(listOf("@hold:L|k65", "@toggle:L|k51", "k51", ""), loaded.values)
        assertEquals(listOf("旧+名", "新+名", "普通|文本", ""), loaded.names)
        assertEquals(listOf(macro, ""), WheelPadBindings.load("$storedMacro,", null, 2).values)
    }

    @Test
    fun removeStoredLayerActionsDropsOnlyExactLayerItemsWithoutStraySeparators() {
        assertEquals("", WheelPadBindings.removeStoredLayerActions("@switch:layer-2|k48", "layer-2"))
        assertEquals("k59+k51",
            WheelPadBindings.removeStoredLayerActions("k59+@switch:layer-2|k48+k51", "layer-2"))
        assertEquals("k51+k59",
            WheelPadBindings.removeStoredLayerActions("@switch:layer-2|k48+k51+k59", "layer-2"))
        assertEquals("k59",
            WheelPadBindings.removeStoredLayerActions("k59+@switch:layer-2|k48", "layer-2"))
        assertEquals("k51",
            WheelPadBindings.removeStoredLayerActions(
                "@hold:layer-2|k61+k51+@toggle:layer-2|k62", "layer-2"))
        assertEquals("@switch:layer-2|k48",
            WheelPadBindings.removeStoredLayerActions("@switch:layer-2|k48", "layer-1"))
        assertEquals("@switch:layer-20|k48",
            WheelPadBindings.removeStoredLayerActions("@switch:layer-20|k48", "layer-2"))
        assertEquals("k59+@hold:layer-1|k61",
            WheelPadBindings.removeStoredLayerActions("k59+@hold:layer-1|k61", "layer-2"))
        assertEquals("", WheelPadBindings.removeStoredLayerActions("", "layer-2"))
        val unchanged = "@hold:layer-1|k61,k51|名称,,"
        assertEquals(unchanged, WheelPadBindings.removeStoredLayerActions(unchanged, ""))
        assertEquals(unchanged, WheelPadBindings.removeStoredLayerActions(unchanged, "layer-2"))
    }

    @Test
    fun removeStoredLayerActionsPreservesWheelSectorsLegacyNamesAndEmptySlots() {
        val stored = "@hold:layer-1/k61+@switch:layer-2/k48+k51," +
            "@toggle:layer-2|k45,," +
            "k52|快捷名," +
            "@hold:layer-2|k65|旧名+layer-2," +
            "@switch:layer-2|仅名称"
        val cleaned = WheelPadBindings.removeStoredLayerActions(stored, "layer-2")
        assertEquals(
            "@hold:layer-1/k61+k51,,,k52|快捷名,|旧名+layer-2,|仅名称",
            cleaned
        )
        val loaded = WheelPadBindings.load(cleaned, null, 6)
        assertEquals(listOf("@hold:layer-1|k61", "k51"), loaded.values[0].split('+'))
        assertEquals("", loaded.values[1])
        assertEquals("", loaded.values[2])
        assertEquals("k52", loaded.values[3])
        assertEquals("快捷名", loaded.names[3])
        assertEquals("", loaded.values[4])
        assertEquals("旧名+layer-2", loaded.names[4])
        assertEquals("", loaded.values[5])
        assertEquals("仅名称", loaded.names[5])
    }

    @Test
    fun removeStoredLayerActionsKeepsMacrosAndEscapedUnrelatedItemsIntact() {
        val macro = CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(45),
            CrownBindingActions.Step.Input("k51", false)
        ))
        val attached = "@hold:layer-2|$macro"
        val stored = WheelPadBindings.serialize(listOf(attached, macro))
        val expected = "," + WheelPadBindings.serialize(listOf(macro))
        assertEquals(expected, WheelPadBindings.removeStoredLayerActions(stored, "layer-2"))
        assertEquals(
            "k51+k32",
            WheelPadBindings.removeStoredLayerActions("k51+@hold:L|k61+k32", "L")
        )
        assertEquals(
            "k51++k32",
            WheelPadBindings.mapStoredActions("k51+@hold:L|k61+k32") { action ->
                if (action.startsWith("@hold:L")) "" else action
            }
        )
        assertEquals(
            "@hold:layer-1/k61+k51|名称",
            WheelPadBindings.removeStoredLayerActions(
                "@hold:layer-1/k61+@switch:layer-2/k48+k51|名称", "layer-2"))
    }

    @Test
    fun clearDeletedLayerBindingClearsOnlyMatchingOrdinaryFields() {
        val macro = CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(45),
            CrownBindingActions.Step.Input("k51", false)
        ))
        assertEquals("null",
            WheelPadBindings.clearDeletedLayerBinding("@hold:layer-2|k48", "layer-2", false))
        assertEquals("null",
            WheelPadBindings.clearDeletedLayerBinding("  @toggle:layer-2|$macro  ", "layer-2", false))
        assertEquals("null",
            WheelPadBindings.clearDeletedLayerBinding("@switch:layer-2", "layer-2", false))
        assertEquals("@hold:layer-1|k48",
            WheelPadBindings.clearDeletedLayerBinding("@hold:layer-1|k48", "layer-2", false))
        assertEquals("@hold:layer-20|$macro",
            WheelPadBindings.clearDeletedLayerBinding("@hold:layer-20|$macro", "layer-2", false))
        assertEquals(macro,
            WheelPadBindings.clearDeletedLayerBinding(macro, "layer-2", false))
        assertEquals("@hold:layer-2|CMAC:not-json",
            WheelPadBindings.clearDeletedLayerBinding("@hold:layer-2|CMAC:not-json", "layer-2", false))
        assertEquals("@hold:layer-2|@toggle:layer-1",
            WheelPadBindings.clearDeletedLayerBinding("@hold:layer-2|@toggle:layer-1", "layer-2", false))
        assertEquals("null",
            WheelPadBindings.clearDeletedLayerBinding("null", "layer-2", false))
        assertEquals("k51",
            WheelPadBindings.clearDeletedLayerBinding("k51", "layer-2", false))
        assertEquals("",
            WheelPadBindings.clearDeletedLayerBinding("", "layer-2", false))
        assertEquals("@switch:layer-2|k48",
            WheelPadBindings.clearDeletedLayerBinding("@switch:layer-2|k48", "", false))
    }

    @Test
    fun clearDeletedLayerBindingDelegatesWheelFieldsToLayerActionCleanup() {
        val macro = CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(45),
            CrownBindingActions.Step.Input("k51", false)
        ))
        assertEquals("",
            WheelPadBindings.clearDeletedLayerBinding("@hold:layer-2|k48", "layer-2", true))
        assertEquals("k59+@hold:layer-1|k61",
            WheelPadBindings.clearDeletedLayerBinding("k59+@hold:layer-1|k61", "layer-2", true))
        assertEquals("",
            WheelPadBindings.clearDeletedLayerBinding(
                WheelPadBindings.serialize(listOf("@hold:layer-2|$macro")), "layer-2", true))
        assertEquals("null",
            WheelPadBindings.clearDeletedLayerBinding("null", "layer-2", true))
    }

    @Test
    fun removeStoredLayerActionsDecodesLegacyEscapedMacrosAndKeepsInvalidActions() {
        val macro = CrownBindingActions.encodeMacro(listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(45),
            CrownBindingActions.Step.Input("k51", false)
        ))
        val escapedMacro = macro.replace(",", "%2C")
        assertEquals("",
            WheelPadBindings.removeStoredLayerActions("@hold:layer-2|$escapedMacro", "layer-2"))
        assertEquals("@hold:layer-2/CMAC:not-json",
            WheelPadBindings.removeStoredLayerActions("@hold:layer-2/CMAC:not-json", "layer-2"))
        assertEquals("@toggle:layer-2/not-a-key",
            WheelPadBindings.removeStoredLayerActions("@toggle:layer-2/not-a-key", "layer-2"))
        assertEquals("@hold:layer-2/",
            WheelPadBindings.removeStoredLayerActions("@hold:layer-2/", "layer-2"))
        assertEquals("k51+@hold:layer-2/CMAC:not-json",
            WheelPadBindings.removeStoredLayerActions("k51+@hold:layer-2/CMAC:not-json", "layer-2"))
    }
}
