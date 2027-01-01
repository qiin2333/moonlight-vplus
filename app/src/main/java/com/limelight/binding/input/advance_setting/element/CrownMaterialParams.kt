package com.limelight.binding.input.advance_setting.element

/**
 * Pure-Kotlin per-control material parameters for the Crown material workshop (S6).
 *
 * Intentionally free of any android.* dependency so parsing, clamping and visual
 * calculations can be covered by plain JVM unit tests.
 *
 * Note: there is deliberately no innerRim / second inner highlight ring field.
 * Approved visual contract keeps a single primary rim border.
 */
data class CrownMaterialParams(
    val topHighlight: Float = DEFAULT_TOP_HIGHLIGHT,
    val thicknessDp: Float = DEFAULT_THICKNESS_DP,
    val glowRadiusDp: Float = DEFAULT_GLOW_RADIUS_DP,
    val glowStrength: Float = DEFAULT_GLOW_STRENGTH,
    val pressScale: Float = DEFAULT_PRESS_SCALE,
    val pressSinkDp: Float = DEFAULT_PRESS_SINK_DP,
    val lockAccent: Boolean = DEFAULT_LOCK_ACCENT
) {
    /** Returns a copy with every numeric parameter clamped into its legal range. */
    fun normalize(): CrownMaterialParams = CrownMaterialParams(
        topHighlight = clampFinite(topHighlight, DEFAULT_TOP_HIGHLIGHT, MIN_TOP_HIGHLIGHT, MAX_TOP_HIGHLIGHT),
        thicknessDp = clampFinite(thicknessDp, DEFAULT_THICKNESS_DP, MIN_THICKNESS_DP, MAX_THICKNESS_DP),
        glowRadiusDp = clampFinite(glowRadiusDp, DEFAULT_GLOW_RADIUS_DP, MIN_GLOW_RADIUS_DP, MAX_GLOW_RADIUS_DP),
        glowStrength = clampFinite(glowStrength, DEFAULT_GLOW_STRENGTH, MIN_GLOW_STRENGTH, MAX_GLOW_STRENGTH),
        pressScale = clampFinite(pressScale, DEFAULT_PRESS_SCALE, MIN_PRESS_SCALE, MAX_PRESS_SCALE),
        pressSinkDp = clampFinite(pressSinkDp, DEFAULT_PRESS_SINK_DP, MIN_PRESS_SINK_DP, MAX_PRESS_SINK_DP),
        lockAccent = lockAccent
    )

    /** Serializes this parameter set to flat extra key/value pairs. */
    fun toExtras(): Map<String, Any> = linkedMapOf(
        KEY_TOP_HIGHLIGHT to topHighlight,
        KEY_THICKNESS_DP to thicknessDp,
        KEY_GLOW_RADIUS_DP to glowRadiusDp,
        KEY_GLOW_STRENGTH to glowStrength,
        KEY_PRESS_SCALE to pressScale,
        KEY_PRESS_SINK_DP to pressSinkDp,
        KEY_LOCK_ACCENT to lockAccent
    )

    fun effectiveScale(pressProgress: Float): Float = scaleFor(pressProgress, pressScale)

    fun sinkPx(pressProgress: Float, density: Float): Float = sinkFor(pressProgress, pressSinkDp, density)

    fun effectiveGloss(themeGlossStrength: Float): Float =
        glossStrengthFor(themeGlossStrength, topHighlight)

    fun glowExtraRadiusPx(density: Float): Float = glowExtraRadiusPx(density, glowRadiusDp)

    fun scaleGlowAlpha(baseGlowAlpha: Int): Int = scaleGlowAlpha(baseGlowAlpha, glowStrength)

    companion object {
        const val DEFAULT_TOP_HIGHLIGHT = 0.34f
        const val MIN_TOP_HIGHLIGHT = 0f
        const val MAX_TOP_HIGHLIGHT = 1f

        const val DEFAULT_THICKNESS_DP = 2.0f
        const val MIN_THICKNESS_DP = 0f
        const val MAX_THICKNESS_DP = 8f

        const val DEFAULT_GLOW_RADIUS_DP = 8f
        const val MIN_GLOW_RADIUS_DP = 0f
        const val MAX_GLOW_RADIUS_DP = 24f

        const val DEFAULT_GLOW_STRENGTH = 0.6f
        const val MIN_GLOW_STRENGTH = 0f
        const val MAX_GLOW_STRENGTH = 1f

        const val DEFAULT_PRESS_SCALE = 0.94f
        const val MIN_PRESS_SCALE = 0.8f
        const val MAX_PRESS_SCALE = 1.0f

        const val DEFAULT_PRESS_SINK_DP = 1.5f
        const val MIN_PRESS_SINK_DP = 0f
        const val MAX_PRESS_SINK_DP = 6f

        const val DEFAULT_LOCK_ACCENT = false

        // Flat extra keys shared with Element.CROWN_EXTRA_MATERIAL_*.
        const val KEY_TOP_HIGHLIGHT = "materialTopHighlight"
        const val KEY_THICKNESS_DP = "materialThicknessDp"
        const val KEY_GLOW_RADIUS_DP = "materialGlowRadiusDp"
        const val KEY_GLOW_STRENGTH = "materialGlowStrength"
        const val KEY_PRESS_SCALE = "materialPressScale"
        const val KEY_PRESS_SINK_DP = "materialPressSinkDp"
        const val KEY_LOCK_ACCENT = "materialLockAccent"

        /**
         * Legacy renderer used a fixed 3.5dp outer glow stroke. The workshop exposes a
         * 0..24dp slider with an 8dp default; mapping linear through 3.5dp at the default
         * keeps existing visuals unchanged while still scaling with the slider.
         */
        const val LEGACY_GLOW_EXTRA_DP = 3.5f

        @JvmStatic
        fun default(): CrownMaterialParams = CrownMaterialParams()

        /** Parses parameters from flat extras; missing/invalid entries fall back to defaults. */
        @JvmStatic
        fun fromExtras(get: (String) -> Any?): CrownMaterialParams = CrownMaterialParams(
            topHighlight = readFloat(get(KEY_TOP_HIGHLIGHT), DEFAULT_TOP_HIGHLIGHT),
            thicknessDp = readFloat(get(KEY_THICKNESS_DP), DEFAULT_THICKNESS_DP),
            glowRadiusDp = readFloat(get(KEY_GLOW_RADIUS_DP), DEFAULT_GLOW_RADIUS_DP),
            glowStrength = readFloat(get(KEY_GLOW_STRENGTH), DEFAULT_GLOW_STRENGTH),
            pressScale = readFloat(get(KEY_PRESS_SCALE), DEFAULT_PRESS_SCALE),
            pressSinkDp = readFloat(get(KEY_PRESS_SINK_DP), DEFAULT_PRESS_SINK_DP),
            lockAccent = readBoolean(get(KEY_LOCK_ACCENT), DEFAULT_LOCK_ACCENT)
        ).normalize()

        @JvmStatic
        fun fromMap(map: Map<String, Any?>): CrownMaterialParams = fromExtras { map[it] }

        /** scale = 1 - (1 - pressScale) * pressProgress, progress clamped to 0..1. */
        @JvmStatic
        fun scaleFor(pressProgress: Float, pressScale: Float = DEFAULT_PRESS_SCALE): Float {
            val progress = clampProgress(pressProgress)
            val scale = clampFinite(pressScale, DEFAULT_PRESS_SCALE, MIN_PRESS_SCALE, MAX_PRESS_SCALE)
            return 1f - (1f - scale) * progress
        }

        /** Downward sink in pixels: pressSinkDp * density * pressProgress. */
        @JvmStatic
        fun sinkFor(
            pressProgress: Float,
            pressSinkDp: Float = DEFAULT_PRESS_SINK_DP,
            density: Float = 1f
        ): Float {
            val progress = clampProgress(pressProgress)
            val sinkDp = clampFinite(pressSinkDp, DEFAULT_PRESS_SINK_DP, MIN_PRESS_SINK_DP, MAX_PRESS_SINK_DP)
            val safeDensity = if (density.isFinite() && density > 0f) density else 0f
            return sinkDp * safeDensity * progress
        }

        /**
         * Effective top gloss strength: theme gloss scaled so the default topHighlight
         * (0.34) reproduces the pre-workshop theme gloss exactly.
         */
        @JvmStatic
        fun glossStrengthFor(
            themeGlossStrength: Float,
            topHighlight: Float = DEFAULT_TOP_HIGHLIGHT
        ): Float {
            val base = if (themeGlossStrength.isFinite() && themeGlossStrength > 0f) themeGlossStrength else 0f
            val highlight = clampFinite(topHighlight, DEFAULT_TOP_HIGHLIGHT, MIN_TOP_HIGHLIGHT, MAX_TOP_HIGHLIGHT)
            return (base * (highlight / DEFAULT_TOP_HIGHLIGHT)).coerceIn(0f, 1f)
        }

        /**
         * Extra outer glow stroke radius in px. Maps the default 8dp parameter to the
         * legacy 3.5dp visual, so default behavior matches the existing renderer.
         */
        @JvmStatic
        fun glowExtraRadiusPx(
            density: Float,
            glowRadiusDp: Float = DEFAULT_GLOW_RADIUS_DP
        ): Float {
            val safeDensity = if (density.isFinite() && density > 0f) density else 0f
            val radiusDp = clampFinite(glowRadiusDp, DEFAULT_GLOW_RADIUS_DP, MIN_GLOW_RADIUS_DP, MAX_GLOW_RADIUS_DP)
            return radiusDp * safeDensity * (LEGACY_GLOW_EXTRA_DP / DEFAULT_GLOW_RADIUS_DP)
        }

        /** Scales an existing glow alpha; default glowStrength (0.6) leaves it unchanged. */
        @JvmStatic
        fun scaleGlowAlpha(
            baseGlowAlpha: Int,
            glowStrength: Float = DEFAULT_GLOW_STRENGTH
        ): Int {
            if (baseGlowAlpha <= 0) return 0
            val strength = clampFinite(glowStrength, DEFAULT_GLOW_STRENGTH, MIN_GLOW_STRENGTH, MAX_GLOW_STRENGTH)
            if (strength <= 0f) return 0
            val factor = strength / DEFAULT_GLOW_STRENGTH
            return (baseGlowAlpha * factor).toInt().coerceIn(0, 255)
        }

        private fun clampProgress(pressProgress: Float): Float {
            if (!pressProgress.isFinite()) return 0f
            return pressProgress.coerceIn(0f, 1f)
        }

        private fun clampFinite(value: Float, fallback: Float, min: Float, max: Float): Float {
            if (!value.isFinite()) return fallback
            return value.coerceIn(min, max)
        }

        private fun readFloat(value: Any?, fallback: Float): Float = when (value) {
            is Number -> value.toFloat()
            is String -> value.trim().toFloatOrNull() ?: fallback
            is Boolean -> if (value) 1f else 0f
            else -> fallback
        }

        private fun readBoolean(value: Any?, fallback: Boolean): Boolean = when (value) {
            is Boolean -> value
            is Number -> value.toDouble() != 0.0
            is String -> when (value.trim().lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> fallback
            }
            else -> fallback
        }
    }
}
