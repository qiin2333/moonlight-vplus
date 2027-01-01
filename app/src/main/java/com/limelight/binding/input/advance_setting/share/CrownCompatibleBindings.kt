package com.limelight.binding.input.advance_setting.share

import com.limelight.utils.MathUtils
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Projects unsupported binding actions into safe bindings for old clients while
 * storing the original values inside the payload for new clients to restore.
 */
internal object CrownCompatibleBindings {
    const val EXTENSION_KEY = "crownBindingsV1"

    private const val NULL_BINDING = "null"
    private const val ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON = 3
    private const val ELEMENT_TYPE_WHEEL_PAD = 54
    private const val ENTRY_ROW = "row"
    private const val ENTRY_FIELD = "field"
    private const val ENTRY_VALUE = "value"

    private val BINDING_FIELDS = listOf(
        "element_value",
        "element_middle_value",
        "element_up_value",
        "element_down_value",
        "element_left_value",
        "element_right_value"
    )
    private val UNSUPPORTED_PREFIXES = listOf("CMAC:", "CLYR:", "CHLD:", "@hold:", "@toggle:", "@switch:")

    fun mayNeedProjection(databaseExport: String): Boolean =
        UNSUPPORTED_PREFIXES.any { databaseExport.contains(it) }

    private data class BindingChange(
        val row: Int,
        val field: String,
        val originalValue: String?
    )

    fun encode(payload: String): String {
        try {
            return encodeInternal(payload)
        } catch (e: CrownProfileShareManager.CrownProfileShareException) {
            throw e
        } catch (_: JSONException) {
            throw CrownProfileShareManager.CrownProfileShareException(
                "Crown compatibility bindings are invalid"
            )
        }
    }

    fun decode(payload: String): String {
        try {
            return decodeInternal(payload)
        } catch (e: CrownProfileShareManager.CrownProfileShareException) {
            throw e
        } catch (_: JSONException) {
            throw CrownProfileShareManager.CrownProfileShareException(
                "Crown compatibility bindings are invalid"
            )
        }
    }

    fun affectedLabels(payload: String): List<String> {
        try {
            CrownProfileShareManager.validatePayload(payload)
            val root = JSONObject(payload)
            val elements = parseElements(root)
            val labels = LinkedHashSet<String>()

            for (row in 0 until elements.length()) {
                val element = elements.optJSONObject(row) ?: continue
                val elementType = element.optInt("element_type", -1)
                when (elementType) {
                    ELEMENT_TYPE_WHEEL_PAD -> {
                        val raw = readBinding(element, "element_value")
                        if (raw != null) {
                            val names = wheelSegmentNames(element)
                            val segments = splitPreservingEmpty(raw, ',')
                            for (index in segments.indices) {
                                val segment = segments[index]
                                if (wheelSegmentHasUnsupportedAction(segment)) {
                                    labels.add(wheelSegmentLabel(element, segment, index, names))
                                }
                            }
                        }
                        for (field in BINDING_FIELDS) {
                            if (field == "element_value") continue
                            val raw = readBinding(element, field) ?: continue
                            if (fieldHasUnsupportedAction(raw)) {
                                labels.add(elementLabel(element, row))
                                break
                            }
                        }
                    }
                    else -> {
                        val affected = BINDING_FIELDS.any { field ->
                            val raw = readBinding(element, field)
                            raw != null && fieldHasUnsupportedAction(raw)
                        }
                        if (affected) {
                            labels.add(elementLabel(element, row))
                        }
                    }
                }
            }
            return labels.toList()
        } catch (e: CrownProfileShareManager.CrownProfileShareException) {
            throw e
        } catch (_: JSONException) {
            throw CrownProfileShareManager.CrownProfileShareException(
                "Crown compatibility bindings are invalid"
            )
        }
    }

    private fun encodeInternal(payload: String): String {
        CrownProfileShareManager.validatePayload(payload)
        val root = JSONObject(payload)
        if (root.has(EXTENSION_KEY)) {
            fail("Crown payload already contains compatibility bindings")
        }
        val elements = parseElements(root)
        val changes = ArrayList<BindingChange>()
        var changed = false

        for (row in 0 until elements.length()) {
            val element = elements.optJSONObject(row) ?: continue
            val elementType = element.optInt("element_type", -1)
            when (elementType) {
                ELEMENT_TYPE_WHEEL_PAD -> {
                    val raw = readBinding(element, "element_value")
                    if (raw != null) {
                        val segments = splitPreservingEmpty(raw, ',')
                        val projected = ArrayList<String>(segments.size)
                        var fieldChanged = false
                        for (segment in segments) {
                            if (wheelSegmentHasUnsupportedAction(segment)) {
                                fieldChanged = true
                                val separator = segment.indexOf('|')
                                val labelSuffix = if (separator >= 0) segment.substring(separator) else ""
                                projected.add(NULL_BINDING + labelSuffix)
                            } else {
                                projected.add(segment)
                            }
                        }
                        if (fieldChanged) {
                            changes.add(BindingChange(row, "element_value", raw))
                            element.put("element_value", projected.joinToString(","))
                            changed = true
                        }
                    }
                    for (field in BINDING_FIELDS) {
                        if (field == "element_value") continue
                        val raw = readBinding(element, field) ?: continue
                        if (fieldHasUnsupportedAction(raw)) {
                            changes.add(BindingChange(row, field, raw))
                            element.put(field, NULL_BINDING)
                            changed = true
                        }
                    }
                }
                ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON -> {
                    var affected = false
                    for (field in BINDING_FIELDS) {
                        val raw = readBinding(element, field) ?: continue
                        if (fieldHasUnsupportedAction(raw)) {
                            affected = true
                            break
                        }
                    }
                    if (affected) {
                        for (field in BINDING_FIELDS) {
                            val raw = readBinding(element, field)
                            // The five-slot combination has no middle action. Do not invent one.
                            if (field == "element_middle_value" && raw == null) continue
                            if (raw == NULL_BINDING) continue
                            changes.add(BindingChange(row, field, raw))
                            element.put(field, NULL_BINDING)
                            changed = true
                        }
                    }
                }
                else -> {
                    for (field in BINDING_FIELDS) {
                        val raw = readBinding(element, field) ?: continue
                        if (fieldHasUnsupportedAction(raw)) {
                            changes.add(BindingChange(row, field, raw))
                            element.put(field, NULL_BINDING)
                            changed = true
                        }
                    }
                }
            }
        }

        if (!changed) {
            return payload
        }

        val extension = JSONArray()
        for (change in changes) {
            val entry = JSONObject()
                .put(ENTRY_ROW, change.row)
                .put(ENTRY_FIELD, change.field)
            if (change.originalValue == null) {
                entry.put(ENTRY_VALUE, JSONObject.NULL)
            } else {
                entry.put(ENTRY_VALUE, change.originalValue)
            }
            extension.put(entry)
        }
        root.put(EXTENSION_KEY, extension)
        root.put("elements", elements.toString())
        recomputeChecksum(root)
        val encoded = root.toString()
        CrownProfileShareManager.validatePayload(encoded)
        return encoded
    }

    private fun decodeInternal(payload: String): String {
        CrownProfileShareManager.validatePayload(payload)
        val root = JSONObject(payload)
        if (!root.has(EXTENSION_KEY)) {
            return payload
        }
        val extension = root.opt(EXTENSION_KEY) as? JSONArray
            ?: fail("Crown compatibility bindings are invalid")

        val elements = parseElements(root)
        val restoredElements = JSONArray(elements.toString())
        val seen = HashSet<Pair<Int, String>>()
        val entries = ArrayList<Triple<Int, String, String?>>()

        for (index in 0 until extension.length()) {
            val entry = extension.optJSONObject(index)
                ?: fail("Crown compatibility bindings are invalid")
            if (entry.length() != 3 ||
                !entry.has(ENTRY_ROW) ||
                !entry.has(ENTRY_FIELD) ||
                !entry.has(ENTRY_VALUE)
            ) {
                fail("Crown compatibility bindings are invalid")
            }

            val rowValue = entry.opt(ENTRY_ROW)
            val rowNumber = rowValue as? Number
                ?: fail("Crown compatibility bindings are invalid")
            val row = rowNumber.toInt()
            if (row < 0 || rowNumber.toDouble() != row.toDouble() || row >= elements.length()) {
                fail("Crown compatibility bindings are invalid")
            }

            val field = entry.opt(ENTRY_FIELD) as? String
                ?: fail("Crown compatibility bindings are invalid")
            if (field !in BINDING_FIELDS) {
                fail("Crown compatibility bindings are invalid")
            }

            val rawValue = entry.opt(ENTRY_VALUE)
            val originalValue = when (rawValue) {
                JSONObject.NULL -> null
                is String -> rawValue
                else -> fail("Crown compatibility bindings are invalid")
            }

            val target = restoredElements.optJSONObject(row)
                ?: fail("Crown compatibility bindings are invalid")
            readBinding(target, field)

            if (!seen.add(row to field)) {
                fail("Crown compatibility bindings are invalid")
            }
            entries.add(Triple(row, field, originalValue))
        }

        val restoredRoot = JSONObject(payload)
        restoredRoot.remove(EXTENSION_KEY)
        for ((row, field, originalValue) in entries) {
            val target = restoredElements.getJSONObject(row)
            if (originalValue == null) {
                target.remove(field)
            } else {
                target.put(field, originalValue)
            }
        }
        restoredRoot.put("elements", restoredElements.toString())
        recomputeChecksum(restoredRoot)
        val restored = restoredRoot.toString()
        CrownProfileShareManager.validatePayload(restored)

        // Android and desktop JSON writers can order fields and escape slashes differently.
        val projection = JSONObject(encodeInternal(restored))
        if (!jsonEquals(extension, projection.optJSONArray(EXTENSION_KEY)) ||
            !jsonEquals(elements, parseElements(projection))) {
            fail("Crown compatibility bindings do not match the shared profile")
        }
        return restored
    }

    private fun parseElements(root: JSONObject): JSONArray {
        val elementsText = root.optString("elements", "")
        return try {
            JSONArray(elementsText)
        } catch (_: JSONException) {
            throw CrownProfileShareManager.CrownProfileShareException(
                "Crown payload elements are invalid"
            )
        }
    }

    private fun recomputeChecksum(root: JSONObject) {
        val version = root.optInt("version", -1)
        val settings = root.optString("settings", "")
        val elements = root.optString("elements", "")
        root.put("md5", MathUtils.computeMD5("$version$settings$elements"))
    }

    private fun readBinding(element: JSONObject, field: String): String? {
        if (!element.has(field) || element.isNull(field)) return null
        return element.opt(field) as? String
            ?: fail("Crown payload bindings are invalid")
    }

    private fun fieldHasUnsupportedAction(value: String): Boolean {
        val actionPart = value.substringBefore('|')
        return splitPreservingEmpty(actionPart, ',').any { segment ->
            segment.split('+').any(::isUnsupportedToken)
        }
    }

    private fun wheelSegmentHasUnsupportedAction(segment: String): Boolean {
        val actionPart = segment.substringBefore('|')
        return actionPart.split('+').any(::isUnsupportedToken)
    }

    private fun isUnsupportedToken(token: String): Boolean {
        val trimmed = token.trim()
        return UNSUPPORTED_PREFIXES.any { trimmed.startsWith(it) }
    }

    private fun splitPreservingEmpty(value: String, delimiter: Char): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        for (index in value.indices) {
            if (value[index] == delimiter) {
                parts.add(value.substring(start, index))
                start = index + 1
            }
        }
        parts.add(value.substring(start))
        return parts
    }

    private fun elementLabel(element: JSONObject, row: Int): String {
        val text = jsonString(element, "element_text")?.trim().orEmpty()
        if (text.isNotBlank()) return text
        return "#${row + 1}"
    }

    private fun wheelSegmentLabel(
        element: JSONObject,
        segment: String,
        index: Int,
        segmentNames: List<String>?
    ): String {
        val inline = segment.substringAfter('|', "").trim()
        val named = segmentNames?.getOrNull(index)?.trim().orEmpty()
        val segmentLabel = named.ifBlank { inline }
        if (segmentLabel.isNotBlank()) return segmentLabel
        val text = jsonString(element, "element_text")?.trim().orEmpty()
        if (text.isNotBlank()) return text
        return "◉ ${index + 1}"
    }

    private fun wheelSegmentNames(element: JSONObject): List<String>? {
        val extraText = jsonString(element, "extra_attributes")?.trim().orEmpty()
        if (extraText.isEmpty()) return null
        val extra = runCatching { JSONObject(extraText) }.getOrNull() ?: return null
        val names = extra.optJSONArray("segmentNames") ?: return null
        val result = ArrayList<String>(names.length())
        for (index in 0 until names.length()) {
            result.add(jsonArrayString(names, index).orEmpty())
        }
        return result
    }

    private fun jsonString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key) as? String
    }

    private fun jsonArrayString(array: JSONArray, index: Int): String? {
        if (index < 0 || index >= array.length() || array.isNull(index)) return null
        return array.opt(index) as? String
    }

    private fun jsonEquals(left: Any?, right: Any?): Boolean {
        val leftNull = left == null || left == JSONObject.NULL
        val rightNull = right == null || right == JSONObject.NULL
        if (leftNull || rightNull) return leftNull && rightNull
        if (left is JSONObject && right is JSONObject) {
            if (left.length() != right.length()) return false
            val keys = left.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!right.has(key) || !jsonEquals(left.opt(key), right.opt(key))) return false
            }
            return true
        }
        if (left is JSONArray && right is JSONArray) {
            if (left.length() != right.length()) return false
            for (index in 0 until left.length()) {
                if (!jsonEquals(left.opt(index), right.opt(index))) return false
            }
            return true
        }
        if (left is Number && right is Number) {
            return left.toDouble() == right.toDouble()
        }
        return left == right
    }

    private fun fail(message: String): Nothing =
        throw CrownProfileShareManager.CrownProfileShareException(message)
}
