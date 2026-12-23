package com.limelight.binding.input.advance_setting.element

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.math.BigDecimal

private const val MAX_JSON_LENGTH = 1_048_576
private const val MAX_JSON_DEPTH = 16
private const val CROWN_CONTEXTS_VERSION = 1
private val GSON = Gson()

internal data class CrownContextMergeResult(
    val encodedByElementId: Map<Long, String>,
    val remappedLayerIds: Map<String, String>
)

private data class RawOverride(
    val setId: String,
    val layerId: String,
    val slot: String,
    val tag: String,
    val label: String
)

private data class ParsedPayload(
    val sets: List<CrownSet>,
    val overrides: List<RawOverride>,
    val ownerLayer: String = "",
    val hiddenLayers: Set<String> = emptySet(),
    val shownLayers: Set<String> = emptySet()
)

internal fun encodeCrownContexts(
    contexts: CrownContexts,
    elementId: Long,
    version: Int
): String {
    if (contexts.sets.size != 1) {
        throw CrownContextValidationException(
            CrownContextValidationException.Code.SET_NOT_FOUND,
            message = "基础层配置不存在"
        )
    }
    val root = JsonObject()
    root.addProperty("version", version)
    val setsJson = JsonArray()
    for (set in contexts.sets) {
        val setJson = JsonObject()
        setJson.addProperty("id", set.id)
        setJson.addProperty("name", set.name)
        val layersJson = JsonArray()
        for (layer in set.layers) {
            val layerJson = JsonObject()
            layerJson.addProperty("id", layer.id)
            layerJson.addProperty("name", layer.name)
            if (layer.parentLayerId.isNotEmpty() && set.layers.any { it.id == layer.parentLayerId }) {
                layerJson.addProperty("parentLayerId", layer.parentLayerId)
            }
            layersJson.add(layerJson)
        }
        setJson.add("layers", layersJson)
        setsJson.add(setJson)
    }
    root.add("sets", setsJson)
    val overridesJson = JsonArray()
    val elementOverrides = contexts.overrides[elementId].orEmpty()
    for (key in elementOverrides.keys.sorted()) {
        val parts = crownSplitKey(key) ?: continue
        val value = elementOverrides[key] ?: continue
        if (!CrownContexts.isSupportedSlot(parts.third) || !CrownContexts.supports(value.tag)) continue
        val overrideJson = JsonObject()
        overrideJson.addProperty("setId", parts.first)
        overrideJson.addProperty("layerId", parts.second)
        overrideJson.addProperty("slot", parts.third)
        overrideJson.addProperty("tag", value.tag)
        overrideJson.addProperty("label", value.label)
        overridesJson.add(overrideJson)
    }
    root.add("overrides", overridesJson)
    val meta = contexts.elementMeta[elementId]
    if (meta != null) {
        val validLayerIds = contexts.sets.asSequence()
            .flatMap { it.layers.asSequence() }
            .mapTo(HashSet()) { it.id }
        if (meta.ownerLayer.isNotEmpty() && meta.ownerLayer in validLayerIds) {
            root.addProperty("ownerLayer", meta.ownerLayer)
        }
        val hiddenLayers = meta.hiddenLayers.filter { it in validLayerIds }.sorted()
        if (hiddenLayers.isNotEmpty()) {
            val hiddenJson = JsonArray()
            for (layerId in hiddenLayers) hiddenJson.add(layerId)
            root.add("hiddenLayers", hiddenJson)
        }
        val shownLayers = meta.shownLayers.filter { it in validLayerIds }.sorted()
        if (shownLayers.isNotEmpty()) {
            val shownJson = JsonArray()
            for (layerId in shownLayers) shownJson.add(layerId)
            root.add("shownLayers", shownJson)
        }
    }
    return GSON.toJson(root).also {
        if (it.length > MAX_JSON_LENGTH) {
            throw CrownContextValidationException(
                CrownContextValidationException.Code.JSON_TOO_LONG,
                message = "此控件的按键层数据过大"
            )
        }
    }
}

internal fun decodeCrownContexts(rows: Map<Long, String>): CrownContexts {
    if (rows.isEmpty()) return CrownContexts()
    val parsedRows = rows.entries.sortedBy { it.key }.mapNotNull { entry ->
        val payload = parsePayload(entry.value) ?: return@mapNotNull null
        val normalizedSets = payload.sets.map { set ->
            set.copy(layers = sanitizeLayerParents(set.layers))
        }
        entry.key to payload.copy(sets = normalizedSets)
    }
    if (parsedRows.isEmpty()) return CrownContexts()
    val chosenSets = parsedRows
        .groupBy({ it.second.sets }, { it.first })
        .map { (sets, elementIds) -> Triple(sets, elementIds.size, elementIds.minOf { it }) }
        .sortedWith(
            compareByDescending<Triple<List<CrownSet>, Int, Long>> { it.second }
                .thenByDescending { it.first.size }
                .thenByDescending { candidate -> candidate.first.sumOf { set -> set.layers.size } }
                .thenBy { it.third }
        )
        .firstOrNull()?.first ?: return CrownContexts()
    val setById = chosenSets.associateBy { it.id }
    val knownLayerIds = HashSet<String>()
    for (set in chosenSets) {
        for (layer in set.layers) knownLayerIds.add(layer.id)
    }
    val decodedOverrides = LinkedHashMap<Long, Map<String, CrownOverride>>()
    val decodedMeta = LinkedHashMap<Long, CrownElementLayerMeta>()
    for ((elementId, payload) in parsedRows) {
        val entries = LinkedHashMap<String, CrownOverride>()
        for (raw in payload.overrides) {
            val set = setById[raw.setId] ?: continue
            if (raw.layerId.isNotEmpty() && set.layers.none { it.id == raw.layerId }) continue
            if (!CrownContexts.isSupportedSlot(raw.slot) || !CrownContexts.supports(raw.tag)) continue
            if (!crownSupportsTagReferences(raw.tag, raw.setId, setById)) continue
            entries[crownKeyOf(raw.setId, raw.layerId, raw.slot)] = CrownOverride(raw.tag, raw.label)
        }
        if (entries.isNotEmpty()) decodedOverrides[elementId] = entries
        val owner = if (payload.ownerLayer in knownLayerIds) payload.ownerLayer else ""
        val hidden = LinkedHashSet<String>()
        for (layerId in payload.hiddenLayers) {
            if (layerId in knownLayerIds) hidden.add(layerId)
        }
        val shown = LinkedHashSet<String>()
        for (layerId in payload.shownLayers) {
            if (layerId in knownLayerIds) shown.add(layerId)
        }
        if (owner.isNotEmpty() || hidden.isNotEmpty() || shown.isNotEmpty()) {
            decodedMeta[elementId] = CrownElementLayerMeta(owner, hidden, shown)
        }
    }
    return CrownContexts(chosenSets, decodedOverrides, decodedMeta)
}

private fun sanitizeLayerParents(layers: List<CrownLayer>): List<CrownLayer> {
    if (layers.isEmpty()) return layers
    val knownIds = layers.mapTo(HashSet()) { it.id }
    var current = layers.map { layer ->
        val parent = layer.parentLayerId
        if (parent.isNotEmpty() && (parent !in knownIds || parent == layer.id)) {
            layer.copy(parentLayerId = "")
        } else {
            layer
        }
    }
    var changed = true
    while (changed) {
        changed = false
        val byId = current.associateBy { it.id }
        current = current.map { layer ->
            val parent = layer.parentLayerId
            if (parent.isEmpty()) {
                layer
            } else {
                var cursor = parent
                val visited = HashSet<String>()
                var cyclic = false
                while (cursor.isNotEmpty()) {
                    if (cursor == layer.id || !visited.add(cursor)) {
                        cyclic = true
                        break
                    }
                    val parentLayer = byId[cursor]
                    if (parentLayer == null) {
                        cyclic = true
                        break
                    }
                    cursor = parentLayer.parentLayerId
                }
                if (cyclic) {
                    changed = true
                    layer.copy(parentLayerId = "")
                } else {
                    layer
                }
            }
        }
    }
    return current
}

private fun parsePayload(json: String): ParsedPayload? {
    val root = parseStrictJson(json) ?: return null
    if (!root.isJsonObject) return null
    val obj = root.asJsonObject
    if (obj.keySet().any {
            it != "version" && it != "sets" && it != "overrides" &&
                it != "ownerLayer" && it != "hiddenLayers" && it != "shownLayers"
        }
    ) {
        return null
    }
    val version = obj.get("version") ?: return null
    if (!version.isJsonPrimitive || !version.asJsonPrimitive.isNumber || version.asString != "1") {
        return null
    }
    val setsElement = obj.get("sets") ?: return null
    if (!setsElement.isJsonArray) return null
    val setsArray = setsElement.asJsonArray
    if (setsArray.size() != 1) return null
    val sets = ArrayList<CrownSet>(setsArray.size())
    val seenSetIds = HashSet<String>()
    val seenSetNames = HashSet<String>()
    for (setItem in setsArray) {
        if (!setItem.isJsonObject) return null
        val setObj = setItem.asJsonObject
        if (setObj.keySet().any { it != "id" && it != "name" && it != "layers" }) return null
        val setId = setObj.strictString("id") ?: return null
        val setNameRaw = setObj.strictString("name") ?: return null
        val setName = setNameRaw.trim()
        if (!crownIsValidId(setId) || !isValidStoredName(setName)) return null
        if (!seenSetIds.add(setId) || !seenSetNames.add(setName)) return null
        val layersElement = setObj.get("layers") ?: return null
        if (!layersElement.isJsonArray) return null
        val layersArray = layersElement.asJsonArray
        if (layersArray.size() > CrownContexts.MAX_LAYERS) return null
        val layers = ArrayList<CrownLayer>(layersArray.size())
        val seenLayerIds = HashSet<String>()
        val seenLayerNames = HashSet<String>()
        for (layerItem in layersArray) {
            if (!layerItem.isJsonObject) return null
            val layerObj = layerItem.asJsonObject
            if (layerObj.keySet().any { it != "id" && it != "name" && it != "parentLayerId" }) return null
            val layerId = layerObj.strictString("id") ?: return null
            val layerNameRaw = layerObj.strictString("name") ?: return null
            val layerName = layerNameRaw.trim()
            if (!crownIsValidId(layerId) || !isValidStoredName(layerName)) return null
            if (!seenLayerIds.add(layerId) || !seenLayerNames.add(layerName)) return null
            var parentLayerId = ""
            val parentElement = layerObj.get("parentLayerId")
            if (parentElement != null) {
                if (!parentElement.isJsonPrimitive || !parentElement.asJsonPrimitive.isString) return null
                val rawParent = parentElement.asString
                if (rawParent.isNotEmpty() && !crownIsValidId(rawParent)) return null
                parentLayerId = rawParent
            }
            layers += CrownLayer(layerId, layerName, parentLayerId)
        }
        sets += CrownSet(setId, setName, layers)
    }
    var ownerLayer = ""
    val ownerElement = obj.get("ownerLayer")
    if (ownerElement != null) {
        if (!ownerElement.isJsonPrimitive || !ownerElement.asJsonPrimitive.isString) return null
        val owner = ownerElement.asString
        if (owner.isNotEmpty() && !crownIsValidId(owner)) return null
        ownerLayer = owner
    }
    val hiddenLayers = LinkedHashSet<String>()
    obj.get("hiddenLayers")?.let { hiddenElement ->
        if (!hiddenElement.isJsonArray) return null
        for (item in hiddenElement.asJsonArray) {
            if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString) return null
            val layerId = item.asString
            if (!crownIsValidId(layerId)) return null
            hiddenLayers.add(layerId)
        }
    }
    val shownLayers = LinkedHashSet<String>()
    obj.get("shownLayers")?.let { shownElement ->
        if (!shownElement.isJsonArray) return null
        for (item in shownElement.asJsonArray) {
            if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString) return null
            val layerId = item.asString
            if (!crownIsValidId(layerId)) return null
            shownLayers.add(layerId)
        }
    }
    val overrides = ArrayList<RawOverride>()
    val overridesElement = obj.get("overrides")
    if (overridesElement != null) {
        if (!overridesElement.isJsonArray) return null
        for (overrideItem in overridesElement.asJsonArray) {
            if (!overrideItem.isJsonObject) continue
            val overrideObj = overrideItem.asJsonObject
            if (overrideObj.keySet() != setOf("setId", "layerId", "slot", "tag", "label")) continue
            val setId = overrideObj.strictString("setId") ?: continue
            val layerId = overrideObj.strictString("layerId") ?: continue
            val slot = overrideObj.strictString("slot") ?: continue
            val tag = overrideObj.strictString("tag") ?: continue
            val label = overrideObj.strictString("label") ?: continue
            if (layerId.isNotEmpty() && !crownIsValidId(layerId)) continue
            if (!CrownContexts.isSupportedSlot(slot) || !CrownContexts.supports(tag)) continue
            if (label.length > MAX_LABEL_LENGTH) continue
            overrides += RawOverride(setId, layerId, slot, tag, label)
        }
    }
    return ParsedPayload(sets, overrides, ownerLayer, hiddenLayers, shownLayers)
}

internal fun mergeCrownContextRows(
    existingRows: Map<Long, String?>,
    importedRows: Map<Long, String?>
): CrownContextMergeResult? {
    val existingParsed = crownParseMergeRows(existingRows)
    val importedParsed = crownParseMergeRows(importedRows)
    if (existingParsed.isEmpty() && importedParsed.isEmpty()) return null
    val existingSet = crownChooseMergeSet(existingParsed)
    val importedSet = crownChooseMergeSet(importedParsed)
    val existingHasLayers = existingSet?.layers?.isNotEmpty() == true
    val importedHasLayers = importedSet?.layers?.isNotEmpty() == true
    if (!existingHasLayers && !importedHasLayers) return null

    val targetSet: CrownSet
    val remappedLayerIds = LinkedHashMap<String, String>()
    if (existingSet != null) {
        val targetLayers = ArrayList<CrownLayer>(existingSet.layers)
        val usedIds = targetLayers.mapTo(HashSet()) { it.id }
        val usedNames = targetLayers.mapTo(HashSet()) { it.name }
        if (importedSet != null && importedSet.layers.isNotEmpty()) {
            val importedLayers = crownTopologicalLayers(importedSet.layers)
            if (targetLayers.size + importedLayers.size > CrownContexts.MAX_LAYERS) {
                throw CrownContextValidationException(
                    CrownContextValidationException.Code.MAX_LAYERS_EXCEEDED,
                    limit = CrownContexts.MAX_LAYERS,
                    message = "最多只能有 ${CrownContexts.MAX_LAYERS} 个按键层"
                )
            }
            for (layer in importedLayers) {
                val newId = if (layer.id !in usedIds) layer.id else crownNextLayerId(usedIds)
                val newName = crownUniqueLayerName(layer.name, usedNames)
                val newParentId = if (layer.parentLayerId.isEmpty()) {
                    ""
                } else {
                    remappedLayerIds[layer.parentLayerId] ?: ""
                }
                targetLayers.add(CrownLayer(newId, newName, newParentId))
                usedIds.add(newId)
                usedNames.add(newName)
                remappedLayerIds[layer.id] = newId
            }
        }
        targetSet = existingSet.copy(layers = targetLayers)
    } else {
        val imported = requireNotNull(importedSet)
        targetSet = imported
        for (layer in imported.layers) remappedLayerIds[layer.id] = layer.id
    }

    val validLayerIds = targetSet.layers.mapTo(HashSet()) { it.id }
    val importedLayerIds: Set<String> =
        importedSet?.layers?.mapTo(HashSet()) { it.id } ?: emptySet()
    val encodedByElementId = LinkedHashMap<Long, String>()
    val allElementIds = (existingRows.keys + importedRows.keys).toSortedSet()
    for (elementId in allElementIds) {
        val existingPayload = existingParsed[elementId]
        val importedPayload = importedParsed[elementId]
        val entries = LinkedHashMap<String, CrownOverride>()
        entries.putAll(crownExistingOverrides(existingPayload, targetSet, validLayerIds))
        val importedEntries = crownImportedOverrides(
            importedPayload, targetSet, validLayerIds, importedLayerIds, remappedLayerIds
        )
        for ((key, value) in importedEntries) {
            if (key !in entries) entries[key] = value
        }
        val meta = crownExistingMeta(existingPayload, validLayerIds)
            ?: crownImportedMeta(importedPayload, remappedLayerIds)
        val contexts = CrownContexts(
            sets = listOf(targetSet),
            overrides = if (entries.isEmpty()) emptyMap() else mapOf(elementId to entries),
            elementMeta = if (meta == null) emptyMap() else mapOf(elementId to meta)
        )
        encodedByElementId[elementId] =
            encodeCrownContexts(contexts, elementId, CROWN_CONTEXTS_VERSION)
    }
    return CrownContextMergeResult(encodedByElementId, remappedLayerIds)
}

internal fun remapLayerActionTag(
    tag: String?,
    remappedLayerIds: Map<String, String>
): String? {
    if (tag == null) return null
    val action = CrownContexts.parseLayerAction(tag) ?: return tag
    if (action.layerId.isEmpty()) return tag
    val mapped = remappedLayerIds[action.layerId] ?: return tag
    if (mapped == action.layerId) return tag
    return CrownContexts.encodeLayerAction(action.prefix, mapped, action.keyTag)
}

private fun crownParseMergeRows(rows: Map<Long, String?>): Map<Long, ParsedPayload> {
    val result = LinkedHashMap<Long, ParsedPayload>()
    for (elementId in rows.keys.sorted()) {
        val payload = rows[elementId]?.let { parsePayload(it) } ?: continue
        val normalized = payload.copy(sets = payload.sets.map { set ->
            set.copy(layers = sanitizeLayerParents(set.layers))
        })
        result[elementId] = normalized
    }
    return result
}

private fun crownChooseMergeSet(rows: Map<Long, ParsedPayload>): CrownSet? {
    if (rows.isEmpty()) return null
    return rows.entries
        .map { it.key to it.value.sets.single() }
        .groupBy({ it.second }, { it.first })
        .map { (set, ids) -> Triple(set, ids.size, ids.minOf { it }) }
        .sortedWith(
            compareByDescending<Triple<CrownSet, Int, Long>> { it.second }
                .thenByDescending { it.first.layers.size }
                .thenBy { it.third }
        )
        .firstOrNull()?.first
}

private fun crownTopologicalLayers(layers: List<CrownLayer>): List<CrownLayer> {
    val byId = layers.associateBy { it.id }
    val result = ArrayList<CrownLayer>(layers.size)
    val state = HashMap<String, Int>()
    fun visit(layer: CrownLayer) {
        if (state[layer.id] == 1 || state[layer.id] == 2) return
        state[layer.id] = 1
        val parentId = layer.parentLayerId
        if (parentId.isNotEmpty() && parentId != layer.id) {
            byId[parentId]?.let { visit(it) }
        }
        state[layer.id] = 2
        result.add(layer)
    }
    for (layer in layers) visit(layer)
    return result
}

private fun crownNextLayerId(existing: Set<String>): String {
    var max = 0L
    for (id in existing) {
        if (!id.startsWith("layer-")) continue
        val suffix = id.substring("layer-".length)
        if (suffix.isEmpty() || suffix.any { it !in '0'..'9' }) continue
        val number = suffix.toLongOrNull() ?: continue
        if (number > max) max = number
    }
    var next = if (max == Long.MAX_VALUE) 1L else max + 1
    while ("layer-$next" in existing) next++
    return "layer-$next"
}

private fun crownUniqueLayerName(name: String, usedNames: Set<String>): String {
    if (name !in usedNames) return name
    var suffixNumber = 2
    while (true) {
        val suffix = " $suffixNumber"
        val maxBase = CrownContexts.MAX_NAME_LENGTH - suffix.length
        if (maxBase <= 0) {
            suffixNumber++
            continue
        }
        val base = if (name.length <= maxBase) name else name.substring(0, maxBase).trimEnd()
        val candidate = if (base.isEmpty()) suffix.trim() else base + suffix
        if (candidate.isNotEmpty() &&
            candidate.length <= CrownContexts.MAX_NAME_LENGTH &&
            candidate !in usedNames
        ) {
            return candidate
        }
        suffixNumber++
    }
}

private fun crownExistingOverrides(
    payload: ParsedPayload?,
    targetSet: CrownSet,
    validLayerIds: Set<String>
): Map<String, CrownOverride> {
    if (payload == null) return emptyMap()
    val setById = mapOf(targetSet.id to targetSet)
    val result = LinkedHashMap<String, CrownOverride>()
    for (raw in payload.overrides) {
        if (raw.setId != targetSet.id) continue
        if (raw.layerId.isNotEmpty() && raw.layerId !in validLayerIds) continue
        if (!CrownContexts.isSupportedSlot(raw.slot) || !CrownContexts.supports(raw.tag)) continue
        if (raw.label.length > MAX_LABEL_LENGTH) continue
        if (!crownSupportsTagReferences(raw.tag, raw.setId, setById)) continue
        result[crownKeyOf(raw.setId, raw.layerId, raw.slot)] = CrownOverride(raw.tag, raw.label)
    }
    return result
}

private fun crownImportedOverrides(
    payload: ParsedPayload?,
    targetSet: CrownSet,
    validLayerIds: Set<String>,
    importedLayerIds: Set<String>,
    remappedLayerIds: Map<String, String>
): Map<String, CrownOverride> {
    if (payload == null) return emptyMap()
    val setById = mapOf(targetSet.id to targetSet)
    val result = LinkedHashMap<String, CrownOverride>()
    for (raw in payload.overrides) {
        val newLayerId = if (raw.layerId.isEmpty()) {
            ""
        } else {
            remappedLayerIds[raw.layerId] ?: continue
        }
        if (newLayerId.isNotEmpty() && newLayerId !in validLayerIds) continue
        val action = CrownContexts.parseLayerAction(raw.tag)
        val newTag: String
        if (action != null && action.layerId.isNotEmpty()) {
            if (action.layerId !in importedLayerIds) continue
            val mapped = remappedLayerIds[action.layerId] ?: continue
            newTag = CrownContexts.encodeLayerAction(action.prefix, mapped, action.keyTag)
        } else {
            newTag = raw.tag
        }
        if (!CrownContexts.isSupportedSlot(raw.slot) || !CrownContexts.supports(newTag)) continue
        if (raw.label.length > MAX_LABEL_LENGTH) continue
        if (!crownSupportsTagReferences(newTag, targetSet.id, setById)) continue
        result[crownKeyOf(targetSet.id, newLayerId, raw.slot)] = CrownOverride(newTag, raw.label)
    }
    return result
}

private fun crownExistingMeta(
    payload: ParsedPayload?,
    validLayerIds: Set<String>
): CrownElementLayerMeta? {
    if (payload == null) return null
    val owner = if (payload.ownerLayer in validLayerIds) payload.ownerLayer else ""
    val hidden = LinkedHashSet<String>()
    for (layerId in payload.hiddenLayers) {
        if (layerId in validLayerIds) hidden.add(layerId)
    }
    val shown = LinkedHashSet<String>()
    for (layerId in payload.shownLayers) {
        if (layerId in validLayerIds) shown.add(layerId)
    }
    val meta = CrownElementLayerMeta(owner, hidden, shown)
    return if (meta.isEmpty) null else meta
}

private fun crownImportedMeta(
    payload: ParsedPayload?,
    remappedLayerIds: Map<String, String>
): CrownElementLayerMeta? {
    if (payload == null) return null
    val owner = if (payload.ownerLayer.isEmpty()) {
        ""
    } else {
        remappedLayerIds[payload.ownerLayer] ?: ""
    }
    val hidden = LinkedHashSet<String>()
    for (layerId in payload.hiddenLayers) {
        remappedLayerIds[layerId]?.let { hidden.add(it) }
    }
    val shown = LinkedHashSet<String>()
    for (layerId in payload.shownLayers) {
        remappedLayerIds[layerId]?.let { shown.add(it) }
    }
    val meta = CrownElementLayerMeta(owner, hidden, shown)
    return if (meta.isEmpty) null else meta
}

private fun parseStrictJson(json: String): JsonElement? {
    if (json.isEmpty() || json.length > MAX_JSON_LENGTH) return null
    return try {
        val reader = JsonReader(StringReader(json))
        reader.strictness = Strictness.STRICT
        val value = readStrictValue(reader, 0)
        if (reader.peek() != JsonToken.END_DOCUMENT) null else value
    } catch (_: Exception) {
        null
    }
}

private fun readStrictValue(reader: JsonReader, depth: Int): JsonElement {
    if (depth > MAX_JSON_DEPTH) error("JSON too deep")
    return when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> {
            val obj = JsonObject()
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                require(!obj.has(name)) { "Duplicate field" }
                obj.add(name, readStrictValue(reader, depth + 1))
            }
            reader.endObject()
            obj
        }
        JsonToken.BEGIN_ARRAY -> {
            val array = JsonArray()
            reader.beginArray()
            while (reader.hasNext()) array.add(readStrictValue(reader, depth + 1))
            reader.endArray()
            array
        }
        JsonToken.STRING -> JsonPrimitive(reader.nextString())
        JsonToken.NUMBER -> JsonPrimitive(BigDecimal(reader.nextString()))
        JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
        JsonToken.NULL -> {
            reader.nextNull()
            JsonNull.INSTANCE
        }
        else -> error("Unexpected JSON token")
    }
}

private fun JsonObject.strictString(name: String): String? {
    val value = get(name) ?: return null
    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) return null
    return value.asString
}

private fun isValidStoredName(name: String): Boolean =
    name.isNotEmpty() && name.length <= CrownContexts.MAX_NAME_LENGTH &&
        name.none { it.isISOControl() }
