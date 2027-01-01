package com.limelight.binding.input.advance_setting.element

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Per-element `extra_attributes` JSON store extracted from [Element].
 *
 * Keeps every historical key (material preset/params, icon/content mode, layout anchors
 * and any unknown fields from older versions) untouched when reading or rewriting the map.
 */
internal class CrownElementExtras(rawJson: String?) {
    private val map: MutableMap<String, Any> = parse(rawJson)
    // Surface and label drawing read the same immutable settings on every frame.
    private var materialParams: CrownMaterialParams? = null

    private fun parse(raw: String?): MutableMap<String, Any> {
        if (raw.isNullOrBlank()) return mutableMapOf()
        return try {
            val type = object : TypeToken<MutableMap<String, Any>>() {}.type
            Gson().fromJson<MutableMap<String, Any>>(raw, type) ?: mutableMapOf()
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    fun getString(key: String): String? =
        map[key]?.toString()?.takeIf { it.isNotEmpty() && it != "null" }

    fun getInt(key: String, defaultValue: Int = 0): Int = when (val value = map[key]) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull() ?: defaultValue
        is Boolean -> if (value) 1 else 0
        else -> defaultValue
    }

    fun getFloat(key: String): Float? = when (val value = map[key]) {
        is Number -> value.toFloat()
        is String -> value.toFloatOrNull()
        else -> null
    }

    fun getBoolean(key: String): Boolean? = when (val value = map[key]) {
        is Boolean -> value
        is String -> value.toBooleanStrictOrNull()
        is Number -> value.toInt() != 0
        else -> null
    }

    fun set(key: String, value: Any?) {
        materialParams = null
        if (value == null) map.remove(key) else map[key] = value
    }

    fun toJson(): String = Gson().toJson(map)

    fun snapshot(): MutableMap<String, Any> = HashMap(map)

    fun mergeJson(rawJson: String?) {
        if (rawJson.isNullOrBlank()) return
        map.putAll(parse(rawJson))
        materialParams = null
    }

    fun materialPresetId(): String? =
        getString(Element.CROWN_EXTRA_MATERIAL_PRESET)

    fun markMaterial(theme: CrownMaterialTheme) {
        set(Element.CROWN_EXTRA_MATERIAL_PRESET, theme.id)
    }

    fun getMaterialParams(): CrownMaterialParams =
        materialParams ?: CrownMaterialParams.fromMap(map).also { materialParams = it }

    fun setMaterialParams(params: CrownMaterialParams) {
        val normalized = params.normalize()
        for ((key, value) in normalized.toExtras()) {
            set(key, value)
        }
        materialParams = normalized
    }

    fun iconId(): String? = getString(Element.CROWN_EXTRA_ICON)

    fun setIcon(iconId: String?) {
        set(Element.CROWN_EXTRA_ICON, iconId)
    }

    fun contentMode(): Int =
        getInt(Element.CROWN_EXTRA_CONTENT_MODE, Element.CROWN_CONTENT_MODE_AUTO)

    fun setContentMode(mode: Int) {
        set(Element.CROWN_EXTRA_CONTENT_MODE, mode)
    }
}
