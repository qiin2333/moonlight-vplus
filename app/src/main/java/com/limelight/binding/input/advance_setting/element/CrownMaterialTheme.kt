package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.preference.PreferenceManager
import androidx.annotation.StringRes
import com.limelight.R

/**
 * Unified Crown button material presets and global visual preferences.
 * Combines layered glassmorphism with OEM-safe explicit banding so controls
 * read crisply across bright and dark streamed scenes without per-frame allocations.
 */
enum class CrownMaterialTheme(
    val id: String,
    @StringRes val labelRes: Int,
    val defaultNormalColor: Int,
    val defaultPressedColor: Int,
    val defaultBackgroundColor: Int,
    val defaultNormalTextColor: Int,
    val defaultPressedTextColor: Int,
    val glossStrength: Float,
    val backdropFallbackAlpha: Int,
    val innerRimAlpha: Int,
    val pressFillAlpha: Int,
    val glowAlpha: Int
) {
    FROSTED_GLASS(
        id = "frosted_glass",
        labelRes = R.string.crown_theme_frosted,
        defaultNormalColor = 0xCC9AA6B8.toInt(),
        defaultPressedColor = 0xFF64B5F6.toInt(),
        defaultBackgroundColor = 0x3C111622,
        defaultNormalTextColor = 0xF2FFFFFF.toInt(),
        defaultPressedTextColor = 0xFFFFFFFF.toInt(),
        glossStrength = 0.16f,
        backdropFallbackAlpha = 0x34,
        innerRimAlpha = 0x2E,
        pressFillAlpha = 0x48,
        glowAlpha = 0x26
    ),
    STEALTH_OUTLINE(
        id = "stealth_outline",
        labelRes = R.string.crown_theme_stealth,
        defaultNormalColor = 0x70DCE3EC.toInt(),
        defaultPressedColor = 0xEEFFFFFF.toInt(),
        defaultBackgroundColor = 0x100B0F17,
        defaultNormalTextColor = 0xC8F0F4FA.toInt(),
        defaultPressedTextColor = 0xFFFFFFFF.toInt(),
        glossStrength = 0.05f,
        backdropFallbackAlpha = 0x0E,
        innerRimAlpha = 0x14,
        pressFillAlpha = 0x38,
        glowAlpha = 0x18
    ),
    CYBER_GLOW(
        id = "cyber_glow",
        labelRes = R.string.crown_theme_cyber,
        defaultNormalColor = 0xD94CE8FF.toInt(),
        defaultPressedColor = 0xFFFF6B9D.toInt(),
        defaultBackgroundColor = 0x52090D16,
        defaultNormalTextColor = 0xF5EBF8FF.toInt(),
        defaultPressedTextColor = 0xFFFFFFFF.toInt(),
        glossStrength = 0.14f,
        backdropFallbackAlpha = 0x46,
        innerRimAlpha = 0x38,
        pressFillAlpha = 0x5C,
        glowAlpha = 0x48
    ),
    TACTILE_CAP(
        id = "tactile_cap",
        labelRes = R.string.crown_theme_tactile,
        defaultNormalColor = 0xE6CFD6E2.toInt(),
        defaultPressedColor = 0xFFFFB74D.toInt(),
        defaultBackgroundColor = 0x8A1B202C.toInt(),
        defaultNormalTextColor = 0xFFF7F8FA.toInt(),
        defaultPressedTextColor = 0xFFFFFFFF.toInt(),
        glossStrength = 0.24f,
        backdropFallbackAlpha = 0x78,
        innerRimAlpha = 0x42,
        pressFillAlpha = 0x58,
        glowAlpha = 0x22
    ),
    LIQUID_GLASS(
        id = "liquid_glass",
        labelRes = R.string.crown_theme_liquid,
        defaultNormalColor = 0xD9D8ECFF.toInt(),
        defaultPressedColor = 0xFFFF8FA3.toInt(),
        defaultBackgroundColor = 0x3A0E1420,
        defaultNormalTextColor = 0xF5FFFFFF.toInt(),
        defaultPressedTextColor = 0xFFFFFFFF.toInt(),
        glossStrength = 0.30f,
        backdropFallbackAlpha = 0x40,
        // innerRimAlpha is intentionally unused: approved visual keeps a single rim ring.
        innerRimAlpha = 0x00,
        pressFillAlpha = 0x52,
        glowAlpha = 0x2E
    ),
    CONSOLE_MATTE(
        id = "console_matte",
        labelRes = R.string.crown_theme_matte,
        defaultNormalColor = 0xCC8D939E.toInt(),
        defaultPressedColor = 0xFFB0B7C3.toInt(),
        defaultBackgroundColor = 0x8A23262D.toInt(),
        defaultNormalTextColor = 0xFFF1F2F5.toInt(),
        defaultPressedTextColor = 0xFFFFFFFF.toInt(),
        glossStrength = 0.04f,
        backdropFallbackAlpha = 0x6A,
        innerRimAlpha = 0x00,
        pressFillAlpha = 0x3C,
        glowAlpha = 0x10
    ),
    PLAIN_TEXT(
        id = "plain_text",
        labelRes = R.string.crown_theme_plain_text,
        defaultNormalColor = 0xFFFFFFFF.toInt(),
        defaultPressedColor = 0xFFFFFFFF.toInt(),
        defaultBackgroundColor = 0x00000000,
        defaultNormalTextColor = 0xFFFFFFFF.toInt(),
        defaultPressedTextColor = 0xFFFFFFFF.toInt(),
        glossStrength = 0f,
        backdropFallbackAlpha = 0x00,
        innerRimAlpha = 0x00,
        pressFillAlpha = 0x00,
        glowAlpha = 0x00
    );

    fun supports(elementType: Int): Boolean {
        if (this != PLAIN_TEXT) return true
        return isThemeableElementType(elementType)
    }

    fun applyColorsToContentValues(values: ContentValues) {
        val elementType = values.getAsInteger(Element.COLUMN_INT_ELEMENT_TYPE)
        val target = if (elementType == null || supports(elementType)) {
            this
        } else {
            CrownMaterialTheme.FROSTED_GLASS
        }
        values.put(Element.COLUMN_INT_ELEMENT_NORMAL_COLOR, target.defaultNormalColor)
        values.put(Element.COLUMN_INT_ELEMENT_PRESSED_COLOR, target.defaultPressedColor)
        values.put(Element.COLUMN_INT_ELEMENT_BACKGROUND_COLOR, target.defaultBackgroundColor)
        values.put(Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR, target.defaultNormalTextColor)
        values.put(Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR, target.defaultPressedTextColor)
    }

    fun scaleColorAlpha(color: Int, targetAlpha: Int): Int {
        return (color and 0x00FFFFFF) or (targetAlpha.coerceIn(0, 255) shl 24)
    }

    companion object {
        private const val PREF_CROWN_MATERIAL_THEME = "crown_material_theme_v2"
        private const val PREF_CROWN_IDLE_FADE_ENABLED = "crown_idle_fade_enabled"
        private const val PREF_CROWN_SAFE_AREA_ENABLED = "crown_safe_area_enabled"

        @JvmStatic
        fun isThemeableElementType(elementType: Int): Boolean =
            elementType == Element.ELEMENT_TYPE_DIGITAL_PAD ||
                elementType in Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON..Element.ELEMENT_TYPE_GROUP_BUTTON ||
                elementType in Element.ELEMENT_TYPE_ANALOG_STICK..Element.ELEMENT_TYPE_INVISIBLE_DIGITAL_STICK

        @JvmStatic
        fun fromId(id: String?): CrownMaterialTheme {
            if (id == null) return FROSTED_GLASS
            return entries.firstOrNull { it.id == id } ?: FROSTED_GLASS
        }

        @JvmStatic
        fun current(context: Context): CrownMaterialTheme {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            return fromId(prefs.getString(PREF_CROWN_MATERIAL_THEME, FROSTED_GLASS.id))
        }

        @JvmStatic
        fun setCurrent(context: Context, theme: CrownMaterialTheme) {
            PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putString(PREF_CROWN_MATERIAL_THEME, theme.id)
                .apply()
        }

        @JvmStatic
        fun isIdleFadeEnabled(context: Context): Boolean {
            return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(PREF_CROWN_IDLE_FADE_ENABLED, false)
        }

        @JvmStatic
        fun setIdleFadeEnabled(context: Context, enabled: Boolean) {
            PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(PREF_CROWN_IDLE_FADE_ENABLED, enabled)
                .apply()
        }

        @JvmStatic
        fun isSafeAreaEnabled(context: Context): Boolean {
            return PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(PREF_CROWN_SAFE_AREA_ENABLED, true)
        }

        @JvmStatic
        fun setSafeAreaEnabled(context: Context, enabled: Boolean) {
            PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(PREF_CROWN_SAFE_AREA_ENABLED, enabled)
                .apply()
        }

        @JvmStatic
        fun mixColor(startColor: Int, endColor: Int, t: Float): Int {
            val fraction = t.coerceIn(0f, 1f)
            val a = (Color.alpha(startColor) + (Color.alpha(endColor) - Color.alpha(startColor)) * fraction).toInt()
            val r = (Color.red(startColor) + (Color.red(endColor) - Color.red(startColor)) * fraction).toInt()
            val g = (Color.green(startColor) + (Color.green(endColor) - Color.green(startColor)) * fraction).toInt()
            val b = (Color.blue(startColor) + (Color.blue(endColor) - Color.blue(startColor)) * fraction).toInt()
            return Color.argb(a, r, g, b)
        }
    }
}
