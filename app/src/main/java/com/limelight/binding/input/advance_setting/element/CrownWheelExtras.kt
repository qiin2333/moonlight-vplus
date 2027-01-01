package com.limelight.binding.input.advance_setting.element

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject

/**
 * Pure-JSON merge for WheelPad extra_attributes.
 *
 * Keeps the historical extras snapshot (material params, layout anchors, retired layer
 * ownership fields and any unknown keys) while letting the wheel's current fields win.
 * Inputs are never mutated; nested JSON values are deep-copied into the result.
 */
object CrownWheelExtras {
    private val gson = Gson()

    fun merge(baseExtras: Map<String, Any?>, wheelFields: Map<String, Any?>): JsonObject {
        val merged = JsonObject()
        for ((key, value) in baseExtras) {
            merged.add(key, toJsonElement(value))
        }
        for ((key, value) in wheelFields) {
            merged.add(key, toJsonElement(value))
        }
        return merged
    }

    private fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull.INSTANCE
        is JsonElement -> value.deepCopy()
        else -> gson.toJsonTree(value)
    }
}
