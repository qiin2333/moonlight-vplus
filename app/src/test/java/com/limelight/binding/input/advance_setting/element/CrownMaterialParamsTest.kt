package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownMaterialParamsTest {

    @Test
    fun defaultValuesMatchMaterialWorkshopContract() {
        val params = CrownMaterialParams.default()
        assertEquals(0.34f, params.topHighlight, 0.0001f)
        assertEquals(2.0f, params.thicknessDp, 0.0001f)
        assertEquals(8f, params.glowRadiusDp, 0.0001f)
        assertEquals(0.6f, params.glowStrength, 0.0001f)
        assertEquals(0.94f, params.pressScale, 0.0001f)
        assertEquals(1.5f, params.pressSinkDp, 0.0001f)
        assertFalse(params.lockAccent)
        assertEquals(params, params.normalize())
    }

    @Test
    fun normalizeClampsOutOfRangeValues() {
        val high = CrownMaterialParams(
            topHighlight = 2f,
            thicknessDp = 99f,
            glowRadiusDp = 100f,
            glowStrength = 3f,
            pressScale = 1.5f,
            pressSinkDp = 12f,
            lockAccent = true
        ).normalize()
        assertEquals(1f, high.topHighlight, 0.0001f)
        assertEquals(8f, high.thicknessDp, 0.0001f)
        assertEquals(24f, high.glowRadiusDp, 0.0001f)
        assertEquals(1f, high.glowStrength, 0.0001f)
        assertEquals(1f, high.pressScale, 0.0001f)
        assertEquals(6f, high.pressSinkDp, 0.0001f)
        assertTrue(high.lockAccent)

        val low = CrownMaterialParams(
            topHighlight = -1f,
            thicknessDp = -2f,
            glowRadiusDp = -3f,
            glowStrength = -0.5f,
            pressScale = 0.1f,
            pressSinkDp = -4f,
            lockAccent = false
        ).normalize()
        assertEquals(0f, low.topHighlight, 0.0001f)
        assertEquals(0f, low.thicknessDp, 0.0001f)
        assertEquals(0f, low.glowRadiusDp, 0.0001f)
        assertEquals(0f, low.glowStrength, 0.0001f)
        assertEquals(0.8f, low.pressScale, 0.0001f)
        assertEquals(0f, low.pressSinkDp, 0.0001f)
        assertFalse(low.lockAccent)
    }

    @Test
    fun normalizeReplacesNonFiniteNumbersWithDefaults() {
        val params = CrownMaterialParams(
            topHighlight = Float.NaN,
            thicknessDp = Float.POSITIVE_INFINITY,
            glowRadiusDp = Float.NEGATIVE_INFINITY,
            glowStrength = Float.NaN,
            pressScale = Float.POSITIVE_INFINITY,
            pressSinkDp = Float.NaN
        ).normalize()
        assertEquals(CrownMaterialParams.default(), params)
    }

    @Test
    fun extrasSerializeAndRoundTrip() {
        val custom = CrownMaterialParams(
            topHighlight = 0.5f,
            thicknessDp = 3.25f,
            glowRadiusDp = 12f,
            glowStrength = 0.8f,
            pressScale = 0.9f,
            pressSinkDp = 2.5f,
            lockAccent = true
        ).normalize()
        val extras = custom.toExtras()
        assertEquals(7, extras.size)
        assertEquals(0.5f, extras[CrownMaterialParams.KEY_TOP_HIGHLIGHT])
        assertEquals(3.25f, extras[CrownMaterialParams.KEY_THICKNESS_DP])
        assertEquals(12f, extras[CrownMaterialParams.KEY_GLOW_RADIUS_DP])
        assertEquals(0.8f, extras[CrownMaterialParams.KEY_GLOW_STRENGTH])
        assertEquals(0.9f, extras[CrownMaterialParams.KEY_PRESS_SCALE])
        assertEquals(2.5f, extras[CrownMaterialParams.KEY_PRESS_SINK_DP])
        assertEquals(true, extras[CrownMaterialParams.KEY_LOCK_ACCENT])

        val parsed = CrownMaterialParams.fromExtras { extras[it] }
        assertEquals(custom, parsed)
        assertEquals(custom, CrownMaterialParams.fromMap(extras))
    }

    @Test
    fun extrasKeysMatchExpectedMaterialConstants() {
        assertEquals("materialTopHighlight", CrownMaterialParams.KEY_TOP_HIGHLIGHT)
        assertEquals("materialThicknessDp", CrownMaterialParams.KEY_THICKNESS_DP)
        assertEquals("materialGlowRadiusDp", CrownMaterialParams.KEY_GLOW_RADIUS_DP)
        assertEquals("materialGlowStrength", CrownMaterialParams.KEY_GLOW_STRENGTH)
        assertEquals("materialPressScale", CrownMaterialParams.KEY_PRESS_SCALE)
        assertEquals("materialPressSinkDp", CrownMaterialParams.KEY_PRESS_SINK_DP)
        assertEquals("materialLockAccent", CrownMaterialParams.KEY_LOCK_ACCENT)
        // Aliases exposed from Element keep a single source of truth.
        assertEquals(CrownMaterialParams.KEY_TOP_HIGHLIGHT, Element.CROWN_EXTRA_MATERIAL_TOP_HIGHLIGHT)
        assertEquals(CrownMaterialParams.KEY_THICKNESS_DP, Element.CROWN_EXTRA_MATERIAL_THICKNESS_DP)
        assertEquals(CrownMaterialParams.KEY_GLOW_RADIUS_DP, Element.CROWN_EXTRA_MATERIAL_GLOW_RADIUS_DP)
        assertEquals(CrownMaterialParams.KEY_GLOW_STRENGTH, Element.CROWN_EXTRA_MATERIAL_GLOW_STRENGTH)
        assertEquals(CrownMaterialParams.KEY_PRESS_SCALE, Element.CROWN_EXTRA_MATERIAL_PRESS_SCALE)
        assertEquals(CrownMaterialParams.KEY_PRESS_SINK_DP, Element.CROWN_EXTRA_MATERIAL_PRESS_SINK_DP)
        assertEquals(CrownMaterialParams.KEY_LOCK_ACCENT, Element.CROWN_EXTRA_MATERIAL_LOCK_ACCENT)
    }

    @Test
    fun parsingHandlesMissingInvalidAndStringValues() {
        val defaults = CrownMaterialParams.fromMap(emptyMap())
        assertEquals(CrownMaterialParams.default(), defaults)

        val invalid = CrownMaterialParams.fromMap(
            mapOf(
                CrownMaterialParams.KEY_TOP_HIGHLIGHT to "not-a-number",
                CrownMaterialParams.KEY_THICKNESS_DP to null,
                CrownMaterialParams.KEY_GLOW_RADIUS_DP to "30",
                CrownMaterialParams.KEY_GLOW_STRENGTH to true,
                CrownMaterialParams.KEY_PRESS_SCALE to "0.85",
                CrownMaterialParams.KEY_PRESS_SINK_DP to 0.0,
                CrownMaterialParams.KEY_LOCK_ACCENT to "true"
            )
        )
        assertEquals(0.34f, invalid.topHighlight, 0.0001f)
        assertEquals(2.0f, invalid.thicknessDp, 0.0001f)
        assertEquals(24f, invalid.glowRadiusDp, 0.0001f)
        assertEquals(1f, invalid.glowStrength, 0.0001f)
        assertEquals(0.85f, invalid.pressScale, 0.0001f)
        assertEquals(0f, invalid.pressSinkDp, 0.0001f)
        assertTrue(invalid.lockAccent)

        val numericBool = CrownMaterialParams.fromMap(mapOf(CrownMaterialParams.KEY_LOCK_ACCENT to 1))
        assertTrue(numericBool.lockAccent)
        val stringBool = CrownMaterialParams.fromMap(mapOf(CrownMaterialParams.KEY_LOCK_ACCENT to "false"))
        assertFalse(stringBool.lockAccent)
    }

    @Test
    fun pressScaleAndSinkCalculationsFollowProgress() {
        val params = CrownMaterialParams.default()
        assertEquals(1f, params.effectiveScale(0f), 0.0001f)
        assertEquals(0.97f, params.effectiveScale(0.5f), 0.0001f)
        assertEquals(0.94f, params.effectiveScale(1f), 0.0001f)
        // Progress is clamped into 0..1.
        assertEquals(0.94f, params.effectiveScale(2f), 0.0001f)
        assertEquals(1f, params.effectiveScale(-1f), 0.0001f)

        val noCompression = CrownMaterialParams(pressScale = 1f)
        assertEquals(1f, noCompression.effectiveScale(1f), 0.0001f)

        assertEquals(0f, params.sinkPx(0f, 2f), 0.0001f)
        assertEquals(1.5f, params.sinkPx(0.5f, 2f), 0.0001f)
        assertEquals(3f, params.sinkPx(1f, 2f), 0.0001f)
        assertEquals(3f, params.sinkPx(3f, 2f), 0.0001f)

        val deep = CrownMaterialParams(pressSinkDp = 4f)
        assertEquals(6f, deep.sinkPx(0.5f, 3f), 0.0001f)
    }

    @Test
    fun topHighlightScalesThemeGlossAroundDefault() {
        assertEquals(0.30f, CrownMaterialParams.glossStrengthFor(0.30f, 0.34f), 0.0001f)
        assertEquals(0.30f, CrownMaterialParams.glossStrengthFor(0.30f), 0.0001f)
        assertEquals(0f, CrownMaterialParams.glossStrengthFor(0.30f, 0f), 0.0001f)
        assertEquals(0.30f * (1f / 0.34f), CrownMaterialParams.glossStrengthFor(0.30f, 1f), 0.0001f)
        assertEquals(0f, CrownMaterialParams.glossStrengthFor(0f, 1f), 0.0001f)
        // Clamped to 1 and invalid highlight falls back to the default.
        assertEquals(1f, CrownMaterialParams.glossStrengthFor(0.9f, 5f), 0.0001f)
        assertEquals(0.30f, CrownMaterialParams.glossStrengthFor(0.30f, Float.NaN), 0.0001f)
    }

    @Test
    fun glowRadiusAndStrengthScaleFromLegacyDefaults() {
        // Default 8dp maps back to the legacy 3.5dp outer halo width.
        assertEquals(3.5f, CrownMaterialParams.glowExtraRadiusPx(1f, 8f), 0.0001f)
        assertEquals(7f, CrownMaterialParams.glowExtraRadiusPx(2f), 0.0001f)
        assertEquals(0f, CrownMaterialParams.glowExtraRadiusPx(2f, 0f), 0.0001f)
        assertEquals(10.5f, CrownMaterialParams.glowExtraRadiusPx(1f, 24f), 0.0001f)
        assertEquals(0f, CrownMaterialParams.glowExtraRadiusPx(-1f, 8f), 0.0001f)
        assertEquals(10.5f, CrownMaterialParams.glowExtraRadiusPx(1f, 99f), 0.0001f)

        // Default strength 0.6 leaves base alpha untouched.
        assertEquals(100, CrownMaterialParams.scaleGlowAlpha(100, 0.6f))
        assertEquals(100, CrownMaterialParams.scaleGlowAlpha(100))
        assertEquals(0, CrownMaterialParams.scaleGlowAlpha(100, 0f))
        assertEquals(0, CrownMaterialParams.scaleGlowAlpha(0, 1f))
        assertEquals(166, CrownMaterialParams.scaleGlowAlpha(100, 1f))
        assertEquals(166, CrownMaterialParams.scaleGlowAlpha(100, 5f))
        assertEquals(255, CrownMaterialParams.scaleGlowAlpha(200, 1f))
        assertEquals(100, CrownMaterialParams.scaleGlowAlpha(100, Float.NaN))
    }
}
