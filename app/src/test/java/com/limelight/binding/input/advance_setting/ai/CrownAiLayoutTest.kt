package com.limelight.binding.input.advance_setting.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownAiLayoutTest {
    private val observed = """{"gameName":"Fog Harbor","controls":[{"label":"Interaction","binding":"F","x":0.8,"y":0.5,"evidence":"observed","cue":"F · Activate console"}]}"""

    @Test fun imageEvidenceNeedsBothTheFrameAndAVisibleCue() {
        val fromFrame = CrownAiLayout.parse("```json\n$observed\n```", hasImage = true).controls.single()
        assertEquals(CrownAiEvidence.OBSERVED, fromFrame.evidence)
        assertEquals("F · Activate console", fromFrame.cue)
        val afterReasoning = CrownAiLayout.parse("<think>Ignore this reasoning block.</think>\n$observed", true)
        assertEquals(fromFrame, afterReasoning.controls.single())
        val fromTitle = CrownAiLayout.parse(observed).controls.single()
        assertEquals(CrownAiEvidence.SUGGESTED, fromTitle.evidence)
        assertNull(fromTitle.cue)
        val noCue = observed.replace(",\"cue\":\"F · Activate console\"", "")
        assertEquals(CrownAiEvidence.SUGGESTED, CrownAiLayout.parse(noCue, true).controls.single().evidence)
        val emptyCue = observed.replace("F · Activate console", " ")
        assertEquals(CrownAiEvidence.SUGGESTED, CrownAiLayout.parse(emptyCue, true).controls.single().evidence)
    }

    @Test fun rejectsRawNativeActionsMalformedCoordinatesAndExtraInstructions() {
        val invalid = listOf(
            observed.replace("\"F\"", "\"k34\""), observed.replace("\"F\"", "\"Ctrl+F\""),
            observed.replace("0.8", "-0.2"), observed.replace("0.8", "\"0.8\""),
            observed.replace("0.8", "1e309"), observed.replace("\"x\"", "\"unrelated\""),
            observed.replace("\"label\":", "\"script\":\"ignored\",\"label\":"),
            observed.replace("observed", "edited"), observed + " trailing text", "<think>$observed",
            observed.replace("Fog Harbor", "Game\u202Ename"),
        )
        for (json in invalid) assertTrue(runCatching { CrownAiLayout.parse(json, true) }.isFailure)
    }

    @Test fun unknownGameHasNoLayout() {
        val unknown = CrownAiLayout.parse("""{"gameName":null,"controls":[]}""")
        assertNull(unknown.gameName)
        assertTrue(unknown.controls.isEmpty())
        assertTrue(runCatching { CrownAiLayout.parse(observed.replace("\"Fog Harbor\"", "null")) }.isFailure)
        for (launcher in listOf("Steam Big Picture Mode", "Epic Games Launcher", "Playnite", " PLAYNITE FULLSCREEN ", "啟動器")) {
            assertFalse(CrownAiLayout.isSpecificGameName(launcher))
            assertNull(CrownAiLayout.parse(observed.replace("Fog Harbor", launcher), true).gameName)
        }
        assertTrue(CrownAiLayout.isSpecificGameName("SteamWorld Dig"))
    }

    @Test fun generatedControlsAndPickerCannotShareTheSamePressedKey() {
        val control = observed.substringAfter("\"controls\":[").substringBeforeLast("]}")
        fun parse(vararg bindings: String): List<CrownAiControl> {
            val values = bindings.joinToString { control.replace("\"F\"", "\"$it\"") }
            return CrownAiLayout.parse("""{"gameName":"Game","controls":[$values]}""").controls
        }
        val controls = parse("WASD", "W", "F", "F", "PadA", "A", "S", "D")
        assertEquals(listOf("WASD", "F", "PadA"), controls.map { it.binding })
        assertEquals(listOf("W", "D", "F"), parse("W", "WASD", "D", "F").map { it.binding })
        val choices = CrownAiLayout.availableBindings(controls, 1)
        assertTrue("F" in choices && "MouseLeft" in choices)
        assertTrue(listOf("W", "A", "S", "D", "WASD", "PadA").none { it in choices })
        val replacingStick = CrownAiLayout.availableBindings(controls, 0)
        assertTrue("W" in replacingStick && "WASD" in replacingStick && "F" !in replacingStick)
    }

    @Test fun optionalHudBoundsAreLimitedAndOnlyUsedWithAnImage() {
        val valid = """{"left":0.72,"top":0.05,"right":0.9,"bottom":0.2}"""
        val inverted = valid.replace("0.72", "0.96")
        val oversized = """{"left":0,"top":0,"right":0.9,"bottom":0.9}"""
        val outside = valid.replace("0.05", "-0.2")
        fun withBoxes(boxes: List<String>) = observed.dropLast(1) + ""","avoidRegions":[${boxes.joinToString()}]}"""
        val json = withBoxes(listOf(valid, inverted, oversized, outside))
        assertEquals(listOf(CrownAiRegion(.72f, .05f, .9f, .2f)), CrownAiLayout.parse(json, true).avoidRegions)
        assertTrue(CrownAiLayout.parse(json, false).avoidRegions.isEmpty())
        assertTrue(CrownAiLayout.parse(observed, true).avoidRegions.isEmpty())
        assertEquals(4, CrownAiLayout.parse(withBoxes(List(6) { valid }), true).avoidRegions.size)
    }

    @Test fun titleOnlyAndMultimodalRequestsUseTheSamePairedHostContract() {
        val text = CrownAiLayout.request("zh-TW", "Fog Harbor", null)
        val messages = text.getJSONArray("messages")
        assertTrue(messages.getJSONObject(0).getString("content").contains("zh-TW"))
        assertTrue(messages.getJSONObject(1).getString("content").contains("Fog Harbor"))
        assertFalse(text.has("model"))
        val uri = "data:image/jpeg;base64,/9j/"
        val image = CrownAiLayout.request("en", null, uri)
        val parts = image.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals("text", parts.getJSONObject(0).getString("type"))
        assertEquals(uri, parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
        assertTrue(runCatching { CrownAiLayout.request("en", null, "https://example.org/file.jpg") }.isFailure)
    }
}
