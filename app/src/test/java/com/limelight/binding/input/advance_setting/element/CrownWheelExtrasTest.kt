package com.limelight.binding.input.advance_setting.element

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownWheelExtrasTest {
    private val gson = Gson()
    private val mapType = object : TypeToken<Map<String, Any>>() {}.type

    private fun parseMap(json: String): Map<String, Any> = gson.fromJson(json, mapType)

    private fun historicalExtras(): MutableMap<String, Any> = linkedMapOf(
        "materialPreset" to "frosted_glass",
        "materialTopHighlight" to 0.48,
        "materialThicknessDp" to 2.4,
        "materialGlowRadiusDp" to 10.0,
        "materialGlowStrength" to 0.72,
        "materialPressScale" to 0.91,
        "materialPressSinkDp" to 1.8,
        "materialLockAccent" to true,
        "aspectLock" to true,
        "refW" to 1080,
        "refH" to 2400,
        "anchorX" to 0.42,
        "anchorY" to 0.73,
        "relW" to 0.12,
        "relH" to 0.12,
        "crownActionSetId" to 17,
        "crownOutlineHidden" to true,
        "crownOutlineLocked" to false,
        "unknownFutureField" to "keep-me",
        "unknownNested" to linkedMapOf("a" to 1, "b" to listOf(true, "x")),
        "normalTextColor" to 1,
        "pressedTextColor" to 2,
        "wheelDiameter" to 999,
        "segmentNames" to listOf("old-1", "old-2")
    )

    private fun currentWheelFields(): MutableMap<String, Any> = linkedMapOf(
        "normalTextColor" to -1,
        "pressedTextColor" to -2,
        "centerTextColor" to -3,
        "textSizePercent" to 55,
        "centerTextSizePercent" to 70,
        "triggerTextSizePercent" to 45,
        "previewGroupChildren" to false,
        "segmentAlignment" to "edge",
        "wheelDiameter" to 420,
        "triggerDiameter" to 140,
        "segmentNames" to JsonArray().apply {
            add("Up")
            add("Down")
        }
    )

    @Test
    fun historicalExtrasSurviveWhileCurrentWheelFieldsWin() {
        val merged = CrownWheelExtras.merge(historicalExtras(), currentWheelFields())
        val roundTripped = parseMap(gson.toJson(merged))

        assertEquals("frosted_glass", roundTripped["materialPreset"])
        assertEquals(0.48, (roundTripped["materialTopHighlight"] as Number).toDouble(), 0.0)
        assertEquals(2.4, (roundTripped["materialThicknessDp"] as Number).toDouble(), 0.0)
        assertEquals(10.0, (roundTripped["materialGlowRadiusDp"] as Number).toDouble(), 0.0)
        assertEquals(0.72, (roundTripped["materialGlowStrength"] as Number).toDouble(), 0.0)
        assertEquals(0.91, (roundTripped["materialPressScale"] as Number).toDouble(), 0.0)
        assertEquals(1.8, (roundTripped["materialPressSinkDp"] as Number).toDouble(), 0.0)
        assertEquals(true, roundTripped["materialLockAccent"])
        assertEquals(true, roundTripped["aspectLock"])
        assertEquals(1080.0, (roundTripped["refW"] as Number).toDouble(), 0.0)
        assertEquals(2400.0, (roundTripped["refH"] as Number).toDouble(), 0.0)
        assertEquals(0.42, (roundTripped["anchorX"] as Number).toDouble(), 0.0)
        assertEquals(0.73, (roundTripped["anchorY"] as Number).toDouble(), 0.0)
        assertEquals(0.12, (roundTripped["relW"] as Number).toDouble(), 0.0)
        assertEquals(0.12, (roundTripped["relH"] as Number).toDouble(), 0.0)
        assertEquals(17.0, (roundTripped["crownActionSetId"] as Number).toDouble(), 0.0)
        assertEquals(true, roundTripped["crownOutlineHidden"])
        assertEquals(false, roundTripped["crownOutlineLocked"])
        assertEquals("keep-me", roundTripped["unknownFutureField"])
        val nested = roundTripped["unknownNested"] as Map<*, *>
        assertEquals(1.0, (nested["a"] as Number).toDouble(), 0.0)
        assertEquals(listOf(true, "x"), nested["b"])

        assertEquals(-1.0, (roundTripped["normalTextColor"] as Number).toDouble(), 0.0)
        assertEquals(-2.0, (roundTripped["pressedTextColor"] as Number).toDouble(), 0.0)
        assertEquals(-3.0, (roundTripped["centerTextColor"] as Number).toDouble(), 0.0)
        assertEquals(55.0, (roundTripped["textSizePercent"] as Number).toDouble(), 0.0)
        assertEquals(70.0, (roundTripped["centerTextSizePercent"] as Number).toDouble(), 0.0)
        assertEquals(45.0, (roundTripped["triggerTextSizePercent"] as Number).toDouble(), 0.0)
        assertEquals(false, roundTripped["previewGroupChildren"])
        assertEquals("edge", roundTripped["segmentAlignment"])
        assertEquals(420.0, (roundTripped["wheelDiameter"] as Number).toDouble(), 0.0)
        assertEquals(140.0, (roundTripped["triggerDiameter"] as Number).toDouble(), 0.0)
        assertEquals(listOf("Up", "Down"), roundTripped["segmentNames"])
    }

    @Test
    fun consecutiveSavesKeepExtrasAndLatestWheelValues() {
        val firstMerge = CrownWheelExtras.merge(parseMap(gson.toJson(historicalExtras())), currentWheelFields())
        val afterFirstSave = parseMap(gson.toJson(firstMerge))

        val secondWheel = currentWheelFields()
        secondWheel["normalTextColor"] = -9
        secondWheel["wheelDiameter"] = 480
        secondWheel["segmentNames"] = JsonArray().apply {
            add("First")
            add("Second")
            add("Third")
        }
        // Simulate a layout persist between saves updating only the anchor fields.
        val liveSnapshot = LinkedHashMap(afterFirstSave)
        liveSnapshot["anchorX"] = 0.51
        liveSnapshot["anchorY"] = 0.62

        val afterSecondSave = parseMap(gson.toJson(CrownWheelExtras.merge(liveSnapshot, secondWheel)))

        assertEquals("frosted_glass", afterSecondSave["materialPreset"])
        assertEquals(17.0, (afterSecondSave["crownActionSetId"] as Number).toDouble(), 0.0)
        assertEquals(true, afterSecondSave["crownOutlineHidden"])
        assertEquals(false, afterSecondSave["crownOutlineLocked"])
        assertEquals("keep-me", afterSecondSave["unknownFutureField"])
        assertEquals(0.51, (afterSecondSave["anchorX"] as Number).toDouble(), 0.0)
        assertEquals(0.62, (afterSecondSave["anchorY"] as Number).toDouble(), 0.0)
        assertEquals(-9.0, (afterSecondSave["normalTextColor"] as Number).toDouble(), 0.0)
        assertEquals(480.0, (afterSecondSave["wheelDiameter"] as Number).toDouble(), 0.0)
        assertEquals(listOf("First", "Second", "Third"), afterSecondSave["segmentNames"])

        // Re-merging the same round-tripped snapshots is deterministic and idempotent.
        val stableBase = parseMap(gson.toJson(afterSecondSave))
        val stableWheel = parseMap(gson.toJson(secondWheel))
        val once = gson.toJson(CrownWheelExtras.merge(stableBase, stableWheel))
        val twice = gson.toJson(CrownWheelExtras.merge(parseMap(once), stableWheel))
        assertEquals(once, twice)
    }

    @Test
    fun inputsAndNestedJsonAreNotMutated() {
        val base = historicalExtras()
        val wheel = currentWheelFields()
        val baseBefore = gson.toJson(base)
        val wheelBefore = gson.toJson(wheel)

        val merged = CrownWheelExtras.merge(base, wheel)
        assertEquals(baseBefore, gson.toJson(base))
        assertEquals(wheelBefore, gson.toJson(wheel))

        // Editing the merged tree must not leak back into either input map or nested values.
        merged.getAsJsonObject("unknownNested").addProperty("a", 99)
        merged.getAsJsonArray("segmentNames").add("Injected")
        val baseNested = base["unknownNested"] as Map<*, *>
        assertEquals(1, baseNested["a"])
        assertEquals(2, (wheel["segmentNames"] as JsonArray).size())
        assertEquals(baseBefore, gson.toJson(base))
        assertEquals(wheelBefore, gson.toJson(wheel))

        val emptyMerge = CrownWheelExtras.merge(emptyMap(), wheel)
        assertTrue(emptyMerge.has("wheelDiameter"))
        assertFalse(emptyMerge.has("unknownFutureField"))
    }

    @Test
    fun nullInBaseIsPreservedWithoutTouchingInputs() {
        val base = linkedMapOf<String, Any?>("legacyField" to null, "keep" to "value")
        val wheel = linkedMapOf<String, Any?>("wheelDiameter" to 400)
        val merged = CrownWheelExtras.merge(base, wheel)
        assertTrue(merged.has("legacyField"))
        assertTrue(merged.get("legacyField").isJsonNull)
        assertEquals("value", merged.get("keep").asString)
        assertEquals(400, merged.get("wheelDiameter").asInt)
        assertFalse(base.containsKey("wheelDiameter"))
        assertEquals(setOf("legacyField", "keep"), base.keys)
    }
}
