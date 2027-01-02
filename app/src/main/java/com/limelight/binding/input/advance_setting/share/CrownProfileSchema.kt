package com.limelight.binding.input.advance_setting.share

import com.google.gson.JsonObject

/** Keys shared by the local Crown config and its exported profile payload. */
object CrownProfileSchema {
    const val CONFIG_NAME_KEY = "config_name"

    private const val POINTER_ENABLED = "crown_pointer_enabled"

    internal fun pointerPreferenceKey(id: Long) = "crown_pointer_mode_$id"

    // Store the optional override in checksummed settings. Older importers skip
    // booleans when converting settings to SQLite values. Absence means automatic.
    internal fun writePointerOverride(settings: JsonObject, mode: String?) {
        when (mode) {
            "ON" -> settings.addProperty(POINTER_ENABLED, true)
            "OFF" -> settings.addProperty(POINTER_ENABLED, false)
            else -> settings.remove(POINTER_ENABLED)
        }
    }

    internal fun takePointerOverride(settings: JsonObject): String? {
        val value = settings.remove(POINTER_ENABLED) ?: return null
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isBoolean) return null
        return if (value.asBoolean) "ON" else "OFF"
    }
}
