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
import java.util.Collections
import java.util.IdentityHashMap

internal class CrownContextValidationException(
    val code: Code,
    val arg: String? = null,
    val limit: Int? = null,
    message: String
) : IllegalArgumentException(message) {
    enum class Code {
        LAYER_NOT_FOUND, LAYER_CYCLE, UNSUPPORTED_SLOT, UNSUPPORTED_ACTION, LABEL_TOO_LONG,
        REF_LAYER_NOT_FOUND, MAX_LAYERS_EXCEEDED, LAYER_NAME_EXISTS, JSON_TOO_LONG,
        SET_NOT_FOUND, NAME_EMPTY, NAME_TOO_LONG, NAME_CONTROL_CHARS
    }
}

internal data class CrownLayer(val id: String, val name: String, val parentLayerId: String = "")

/**
 * LEGACY COMPATIBILITY BOUNDARY:
 * 单配置内的按键层容器（仅包含默认基础容器及其 `layers`）。
 */
internal data class CrownSet(
    val id: String,
    val name: String,
    val layers: List<CrownLayer> = emptyList()
)

internal data class CrownOverride(val tag: String, val label: String) {
    companion object {
        /** Kept alongside [CrownContexts.supports] so callers holding an override can validate its tag. */
        fun supports(tag: String): Boolean = CrownContexts.supports(tag)
    }
}

internal data class CrownElementLayerMeta(
    val ownerLayer: String = "",
    val hiddenLayers: Set<String> = emptySet(),
    val shownLayers: Set<String> = emptySet()
) {
    val isEmpty: Boolean
        get() = ownerLayer.isEmpty() && hiddenLayers.isEmpty() && shownLayers.isEmpty()
}

internal data class CrownLayerAction(val prefix: String, val layerId: String, val keyTag: String?)

internal data class CrownContexts(
    val sets: List<CrownSet> = listOf(CrownSet("base", "默认")),
    val overrides: Map<Long, Map<String, CrownOverride>> = emptyMap(),
    val elementMeta: Map<Long, CrownElementLayerMeta> = emptyMap()
) {
    fun get(elementId: Long, setId: String, layerId: String, slot: String): CrownOverride? {
        if (!isSupportedSlot(slot)) return null
        return overrides[elementId]?.get(keyOf(setId, layerId, slot))
    }

    /**
     * Last active layer wins, then the set base, then null (inherit the element's original slot).
     * A stored ["null", "禁用"] override is returned as an explicit blocking value.
     */
    fun resolve(elementId: Long, setId: String, active: List<String>, slot: String): CrownOverride? {
        if (!isSupportedSlot(slot)) return null
        val set = sets.firstOrNull { it.id == setId } ?: return null
        val elementOverrides = overrides[elementId] ?: return null
        for (index in active.indices.reversed()) {
            val layerId = active[index]
            if (layerId.isEmpty() || set.layers.none { it.id == layerId }) continue
            for (candidate in ancestryChain(setId, layerId).reversed()) {
                val found = elementOverrides[keyOf(setId, candidate, slot)]
                if (found != null) return found
            }
        }
        return elementOverrides[keyOf(setId, "", slot)]
    }

    fun ancestryChain(setId: String, layerId: String): List<String> {
        if (layerId.isEmpty()) return emptyList()
        val set = sets.firstOrNull { it.id == setId } ?: return emptyList()
        val byId = set.layers.associateBy { it.id }
        if (layerId !in byId) return emptyList()
        val chain = ArrayList<String>()
        val visited = HashSet<String>()
        var current = layerId
        while (current.isNotEmpty()) {
            if (!visited.add(current)) break
            val layer = byId[current] ?: break
            chain.add(current)
            current = layer.parentLayerId
        }
        chain.reverse()
        return chain
    }

    fun ancestorsOf(setId: String, layerId: String): Set<String> =
        ancestryChain(setId, layerId).dropLast(1).toSet()

    fun descendantsOf(setId: String, layerId: String): Set<String> {
        if (layerId.isEmpty()) return emptySet()
        val set = sets.firstOrNull { it.id == setId } ?: return emptySet()
        val result = LinkedHashSet<String>()
        for (layer in set.layers) {
            if (layer.id != layerId && layerId in ancestorsOf(setId, layer.id)) {
                result.add(layer.id)
            }
        }
        return result
    }

    fun isInheritedInLayer(elementId: Long, setId: String, layerId: String): Boolean {
        if (layerId.isEmpty()) return false
        val owner = ownerLayer(elementId)
        return owner.isEmpty() || owner in ancestorsOf(setId, layerId)
    }

    fun ownerLayer(elementId: Long): String = elementMeta[elementId]?.ownerLayer ?: ""

    fun setOwnerLayer(elementId: Long, setId: String, layerId: String): CrownContexts {
        val set = requireSet(setId)
        if (layerId.isNotEmpty() && set.layers.none { it.id == layerId }) {
            throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NOT_FOUND, message = "按键层不存在")
        }
        return updateMeta(elementId) { it.copy(ownerLayer = layerId) }
    }

    fun isHiddenInLayer(elementId: Long, layerId: String): Boolean =
        layerId.isNotEmpty() && elementMeta[elementId]?.hiddenLayers?.contains(layerId) == true

    fun setHiddenInLayer(
        elementId: Long,
        setId: String,
        layerId: String,
        hidden: Boolean
    ): CrownContexts {
        val set = requireSet(setId)
        if (layerId.isEmpty() || set.layers.none { it.id == layerId }) {
            throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NOT_FOUND, message = "按键层不存在")
        }
        if (hidden) {
            return updateMeta(elementId) { meta ->
                meta.copy(
                    hiddenLayers = meta.hiddenLayers + layerId,
                    shownLayers = meta.shownLayers - layerId
                )
            }
        }
        return updateMeta(elementId) { meta ->
            val cleared = meta.copy(
                hiddenLayers = meta.hiddenLayers - layerId,
                shownLayers = meta.shownLayers - layerId
            )
            val probe = copy(elementMeta = elementMeta + (elementId to cleared))
            if (!probe.resolveVisibility(elementId, setId, listOf(layerId)) &&
                probe.isInheritedInLayer(elementId, setId, layerId)
            ) {
                cleared.copy(shownLayers = cleared.shownLayers + layerId)
            } else {
                cleared
            }
        }
    }

    fun resolveVisibility(elementId: Long, setId: String, active: List<String>): Boolean {
        val meta = elementMeta[elementId] ?: return true
        val set = sets.firstOrNull { it.id == setId }
        if (meta.ownerLayer.isEmpty()) {
            if (set == null) return true
            for (index in active.indices.reversed()) {
                val layerId = active[index]
                if (layerId.isEmpty() || set.layers.none { it.id == layerId }) continue
                for (ancestorId in ancestryChain(setId, layerId).reversed()) {
                    if (ancestorId in meta.shownLayers) return true
                    if (ancestorId in meta.hiddenLayers) return false
                }
            }
            return true
        }
        if (set == null) return false
        var hasMatchingActive = false
        for (index in active.indices.reversed()) {
            val layerId = active[index]
            if (layerId.isEmpty() || set.layers.none { it.id == layerId }) continue
            val chain = ancestryChain(setId, layerId)
            val ownerIndex = chain.indexOf(meta.ownerLayer)
            if (ownerIndex < 0) continue
            hasMatchingActive = true
            for (chainIndex in chain.lastIndex downTo ownerIndex) {
                val ancestorId = chain[chainIndex]
                if (ancestorId in meta.shownLayers) return true
                if (ancestorId in meta.hiddenLayers) return false
            }
        }
        return hasMatchingActive
    }

    fun elementsOwnedByLayer(layerId: String): Set<Long> {
        if (layerId.isEmpty()) return emptySet()
        val result = LinkedHashSet<Long>()
        for ((elementId, meta) in elementMeta) {
            if (meta.ownerLayer == layerId) result.add(elementId)
        }
        return result
    }

    fun removeElements(elementIds: Set<Long>): CrownContexts {
        if (elementIds.isEmpty()) return this
        val updatedOverrides = LinkedHashMap<Long, Map<String, CrownOverride>>()
        for ((elementId, entries) in overrides) {
            if (elementId !in elementIds) updatedOverrides[elementId] = entries
        }
        val updatedMeta = LinkedHashMap<Long, CrownElementLayerMeta>()
        for ((elementId, meta) in elementMeta) {
            if (elementId !in elementIds) updatedMeta[elementId] = meta
        }
        if (updatedOverrides.size == overrides.size && updatedMeta.size == elementMeta.size) return this
        return copy(overrides = updatedOverrides, elementMeta = updatedMeta)
    }

    fun bind(
        elementId: Long,
        setId: String,
        layerId: String,
        slot: String,
        value: CrownOverride?
    ): CrownContexts {
        val set = requireSet(setId)
        if (layerId.isNotEmpty() && set.layers.none { it.id == layerId }) {
            throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NOT_FOUND, message = "按键层不存在")
        }
        if (!isSupportedSlot(slot)) throw CrownContextValidationException(CrownContextValidationException.Code.UNSUPPORTED_SLOT, message = "不支持的按键槽位")
        if (value != null) {
            if (!supports(value.tag)) throw CrownContextValidationException(CrownContextValidationException.Code.UNSUPPORTED_ACTION, arg = value.tag, message = "不支持的动作：${value.tag}")
            if (value.label.length > MAX_LABEL_LENGTH) {
                throw CrownContextValidationException(CrownContextValidationException.Code.LABEL_TOO_LONG, limit = MAX_LABEL_LENGTH, message = "动作标签不能超过 $MAX_LABEL_LENGTH 个字符")
            }
            val setById = sets.associateBy { it.id }
            if (!supportsTagReferences(value.tag, setId, setById)) {
                throw CrownContextValidationException(CrownContextValidationException.Code.REF_LAYER_NOT_FOUND, message = "引用的按键层不存在")
            }
        }
        val existingElement = overrides[elementId].orEmpty()
        val updatedElement = LinkedHashMap(existingElement)
        val key = keyOf(setId, layerId, slot)
        if (value == null) updatedElement.remove(key) else updatedElement[key] = value
        val updatedOverrides = LinkedHashMap(overrides)
        if (updatedElement.isEmpty()) updatedOverrides.remove(elementId)
        else updatedOverrides[elementId] = updatedElement
        return copy(overrides = updatedOverrides)
    }

    fun addLayer(setId: String, name: String, parentLayerId: String = ""): CrownContexts {
        val set = requireSet(setId)
        if (parentLayerId.isNotEmpty() && set.layers.none { it.id == parentLayerId }) {
            throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NOT_FOUND, message = "按键层不存在")
        }
        val normalizedName = validateName(name, "按键层")
        if (set.layers.size >= MAX_LAYERS) {
            throw CrownContextValidationException(CrownContextValidationException.Code.MAX_LAYERS_EXCEEDED, limit = MAX_LAYERS, message = "最多只能有 $MAX_LAYERS 个按键层")
        }
        if (set.layers.any { it.name == normalizedName }) throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NAME_EXISTS, message = "按键层名称已存在")
        val id = nextId("layer-", set.layers.map { it.id }.toSet())
        val layer = CrownLayer(id, normalizedName, parentLayerId)
        return copy(sets = sets.map {
            if (it.id == setId) it.copy(layers = it.layers + layer) else it
        })
    }

    fun setLayerParent(setId: String, id: String, parentLayerId: String): CrownContexts {
        val set = requireSet(setId)
        if (set.layers.none { it.id == id }) {
            throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NOT_FOUND, message = "按键层不存在")
        }
        if (parentLayerId.isNotEmpty() && set.layers.none { it.id == parentLayerId }) {
            throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NOT_FOUND, message = "按键层不存在")
        }
        if (parentLayerId == id || (parentLayerId.isNotEmpty() && id in ancestryChain(setId, parentLayerId))) {
            throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_CYCLE, message = "不能循环继承按键层")
        }
        return copy(sets = sets.map { candidate ->
            if (candidate.id != setId) candidate
            else candidate.copy(layers = candidate.layers.map { layer ->
                if (layer.id == id) layer.copy(parentLayerId = parentLayerId) else layer
            })
        })
    }

    fun renameLayer(setId: String, id: String, name: String): CrownContexts {
        val set = requireSet(setId)
        if (set.layers.none { it.id == id }) throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NOT_FOUND, message = "按键层不存在")
        val normalizedName = validateName(name, "按键层")
        if (set.layers.any { it.id != id && it.name == normalizedName }) {
            throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NAME_EXISTS, message = "按键层名称已存在")
        }
        return copy(sets = sets.map { candidate ->
            if (candidate.id != setId) candidate
            else candidate.copy(layers = candidate.layers.map {
                if (it.id == id) it.copy(name = normalizedName) else it
            })
        })
    }

    fun deleteLayer(setId: String, id: String): CrownContexts {
        val set = requireSet(setId)
        val deletedLayer = set.layers.firstOrNull { it.id == id }
            ?: throw CrownContextValidationException(CrownContextValidationException.Code.LAYER_NOT_FOUND, message = "按键层不存在")
        val deletedParentId = deletedLayer.parentLayerId
        val updatedSets = sets.map { candidate ->
            if (candidate.id != setId) candidate
            else candidate.copy(layers = candidate.layers.filterNot { layer -> layer.id == id }.map { layer ->
                if (layer.parentLayerId == id) layer.copy(parentLayerId = deletedParentId) else layer
            })
        }
        val setById = updatedSets.associateBy { it.id }
        val updatedOverrides = cleanOverrides(setById) { parts, value ->
            if (parts.first == setId) {
                parts.second != id && parseLayerAction(value.tag)?.layerId != id
            } else {
                true
            }
        }
        val updatedMeta = LinkedHashMap<Long, CrownElementLayerMeta>()
        for ((elementId, meta) in elementMeta) {
            val next = meta.copy(
                ownerLayer = if (meta.ownerLayer == id) "" else meta.ownerLayer,
                hiddenLayers = if (id in meta.hiddenLayers) meta.hiddenLayers - id else meta.hiddenLayers,
                shownLayers = if (id in meta.shownLayers) meta.shownLayers - id else meta.shownLayers
            )
            if (!next.isEmpty) updatedMeta[elementId] = next
        }
        return CrownContexts(updatedSets, updatedOverrides, updatedMeta)
    }

    /** Serializes the set catalog and only [elementId]'s overrides into an extras JSON string. */
    fun encode(elementId: Long): String {
        val root = JsonObject()
        root.addProperty("version", VERSION)
        val setsJson = JsonArray()
        for (set in sets) {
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
        val elementOverrides = overrides[elementId].orEmpty()
        for (key in elementOverrides.keys.sorted()) {
            val parts = splitKey(key) ?: continue
            val value = elementOverrides[key] ?: continue
            if (!isSupportedSlot(parts.third) || !supports(value.tag)) continue
            val overrideJson = JsonObject()
            overrideJson.addProperty("setId", parts.first)
            overrideJson.addProperty("layerId", parts.second)
            overrideJson.addProperty("slot", parts.third)
            overrideJson.addProperty("tag", value.tag)
            overrideJson.addProperty("label", value.label)
            overridesJson.add(overrideJson)
        }
        root.add("overrides", overridesJson)
        val meta = elementMeta[elementId]
        if (meta != null) {
            val validLayerIds = sets.asSequence()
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
        return GSON.toJson(root).also { if (it.length > MAX_JSON_LENGTH) throw CrownContextValidationException(CrownContextValidationException.Code.JSON_TOO_LONG, message = "此控件的按键层数据过大") }
    }

    companion object {
        const val EXTRA = "crownContextsV1"
        const val MAX_LAYERS = 12
        const val MAX_NAME_LENGTH = 16

        val SUPPORTED_SLOTS: List<String> = listOf(
            "element_value",
            "element_up_value",
            "element_down_value",
            "element_left_value",
            "element_right_value",
            "element_middle_value"
        )

        private const val VERSION = 1
        private const val MAX_TAG_LENGTH = 32_768
        private val GSON = Gson()

        fun isSupportedSlot(slot: String): Boolean = slot in SUPPORTED_SLOTS

        /** Portable override actions: keys, mouse, wheel, gamepad numeric codes, macros and context actions. */
        fun supports(tag: String): Boolean {
            if (tag.isEmpty() || tag.length > MAX_TAG_LENGTH) return false
            if (tag == "null" || tag == "SU" || tag == "SD" || tag == "lt" || tag == "rt") return true
            if (tag.startsWith(CrownBindingActions.MACRO_PREFIX)) {
                return CrownBindingActions.parseMacro(tag).isValid
            }
            return when {
                tag.startsWith("@hold:") || tag.startsWith("@toggle:") || tag.startsWith("@switch:") ->
                    parseLayerAction(tag) != null
                hasNumericSuffix(tag, 'k') -> boundedNumber(tag, 'k') in 1..32_767
                hasNumericSuffix(tag, 'm') -> boundedNumber(tag, 'm') in 1..5
                hasNumericSuffix(tag, 'g') -> boundedNumber(tag, 'g') in 1..65_535
                else -> false
            }
        }

        fun parseLayerAction(tag: String): CrownLayerAction? {
            if (tag.isEmpty() || tag.length > MAX_TAG_LENGTH) return null
            val prefix = when {
                tag.startsWith("@hold:") -> "@hold:"
                tag.startsWith("@toggle:") -> "@toggle:"
                tag.startsWith("@switch:") -> "@switch:"
                else -> return null
            }
            val body = tag.removePrefix(prefix)
            val separator = body.indexOf('|')
            val layerId = if (separator >= 0) body.substring(0, separator) else body
            val keyTag = if (separator >= 0) body.substring(separator + 1) else null
            if (prefix == "@switch:") {
                if (layerId.isNotEmpty() && !isValidId(layerId)) return null
            } else {
                if (!isValidId(layerId)) return null
            }
            if (keyTag != null) {
                if (keyTag.isEmpty() || keyTag == "null" || keyTag.startsWith("@")) return null
                if (!supports(keyTag)) return null
            }
            return CrownLayerAction(prefix, layerId, keyTag)
        }

        fun encodeLayerAction(prefix: String, layerId: String, keyTag: String? = null): String =
            if (keyTag == null) prefix + layerId else "$prefix$layerId|$keyTag"

        /** Decodes rows keyed by the caller's element row IDs; bad rows/entries safely fall back. */
        fun decode(rows: Map<Long, String>): CrownContexts {
            if (rows.isEmpty()) return CrownContexts()
            val parsedRows = rows.entries.sortedBy { it.key }.mapNotNull { entry ->
                val payload = parsePayload(entry.value) ?: return@mapNotNull null
                entry.key to payload
            }
            if (parsedRows.isEmpty()) return CrownContexts()
            val chosenSets = parsedRows.maxWithOrNull(
                compareBy<Pair<Long, ParsedPayload>> { it.second.sets.size }
                    .thenBy { it.second.sets.sumOf { set -> set.layers.size } }
            )?.second?.sets?.map { set ->
                set.copy(layers = sanitizeLayerParents(set.layers))
            } ?: return CrownContexts()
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
                    if (!isSupportedSlot(raw.slot) || !supports(raw.tag)) continue
                    if (!supportsTagReferences(raw.tag, raw.setId, setById)) continue
                    entries[keyOf(raw.setId, raw.layerId, raw.slot)] = CrownOverride(raw.tag, raw.label)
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
    }

    private fun updateMeta(
        elementId: Long,
        transform: (CrownElementLayerMeta) -> CrownElementLayerMeta
    ): CrownContexts {
        val next = transform(elementMeta[elementId] ?: CrownElementLayerMeta())
        val updated = LinkedHashMap(elementMeta)
        if (next.isEmpty) updated.remove(elementId) else updated[elementId] = next
        return copy(elementMeta = updated)
    }

    private fun requireSet(id: String): CrownSet =
        sets.firstOrNull { it.id == id } ?: throw CrownContextValidationException(CrownContextValidationException.Code.SET_NOT_FOUND, message = "基础层配置不存在")

    private fun cleanOverrides(
        setById: Map<String, CrownSet>,
        keep: (Triple<String, String, String>, CrownOverride) -> Boolean
    ): Map<Long, Map<String, CrownOverride>> {
        val result = LinkedHashMap<Long, Map<String, CrownOverride>>()
        for ((elementId, elementOverrides) in overrides) {
            val kept = LinkedHashMap<String, CrownOverride>()
            for ((key, value) in elementOverrides) {
                val parts = splitKey(key) ?: continue
                if (!isSupportedSlot(parts.third) || !supports(value.tag)) continue
                val ownerSet = setById[parts.first] ?: continue
                if (parts.second.isNotEmpty() && ownerSet.layers.none { it.id == parts.second }) continue
                if (!supportsTagReferences(value.tag, parts.first, setById)) continue
                if (!keep(parts, value)) continue
                kept[key] = value
            }
            if (kept.isNotEmpty()) result[elementId] = kept
        }
        return result
    }
}

/**
 * Independent ordered layer activation state. Layers are listed in activation order,
 * so the last entry takes priority. Holds are keyed by owner identity.
 */
internal class CrownLayerStack {
    private val order = ArrayList<String>()
    private val activeView: List<String> = Collections.unmodifiableList(order)
    private val owners = HashMap<String, IdentityHashMap<Any, Boolean>>()
    private val locked = HashSet<String>()

    val active: List<String>
        get() = activeView

    fun hold(id: String, owner: Any, down: Boolean) {
        if (id.isEmpty()) return
        if (down) {
            val set = owners.getOrPut(id) { IdentityHashMap<Any, Boolean>() }
            set[owner] = true
            if (id !in order) order.add(id)
        } else {
            val set = owners[id] ?: return
            if (set.remove(owner) == null) return
            if (set.isEmpty()) {
                owners.remove(id)
                if (id !in locked) order.remove(id)
            }
        }
    }

    fun toggle(id: String, descendants: Set<String> = emptySet()) {
        if (id.isEmpty()) return
        val activeDescendants = descendants.filter { it in locked }
        if (id in locked || activeDescendants.isNotEmpty()) {
            locked.remove(id)
            if (id !in owners) order.remove(id)
            for (childId in activeDescendants) {
                locked.remove(childId)
                if (childId !in owners) order.remove(childId)
            }
        } else {
            locked.add(id)
            if (id !in order) order.add(id)
        }
    }

    fun retain(validIds: Set<String>) {
        order.retainAll(validIds)
        owners.keys.retainAll(validIds)
        locked.retainAll(validIds)
    }

    fun switchExclusive(id: String) {
        order.clear()
        owners.clear()
        locked.clear()
        if (id.isNotEmpty()) {
            locked.add(id)
            order.add(id)
        }
    }

    fun clear() {
        order.clear()
        owners.clear()
        locked.clear()
    }
}

const val MAX_LABEL_LENGTH = 256
private const val MAX_JSON_LENGTH = 1_048_576
private const val MAX_JSON_DEPTH = 16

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

private fun keyOf(setId: String, layerId: String, slot: String): String = "$setId/$layerId/$slot"

private fun splitKey(key: String): Triple<String, String, String>? {
    val first = key.indexOf('/')
    if (first <= 0) return null
    val second = key.indexOf('/', first + 1)
    if (second < first + 1) return null
    if (key.indexOf('/', second + 1) >= 0) return null
    val setId = key.substring(0, first)
    val layerId = key.substring(first + 1, second)
    val slot = key.substring(second + 1)
    if (setId.isEmpty() || slot.isEmpty()) return null
    return Triple(setId, layerId, slot)
}

private fun validateName(raw: String, kind: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) throw CrownContextValidationException(CrownContextValidationException.Code.NAME_EMPTY, arg = kind, message = "${kind}名称不能为空")
    if (trimmed.length > CrownContexts.MAX_NAME_LENGTH) {
        throw CrownContextValidationException(CrownContextValidationException.Code.NAME_TOO_LONG, arg = kind, limit = CrownContexts.MAX_NAME_LENGTH, message = "${kind}名称不能超过 ${CrownContexts.MAX_NAME_LENGTH} 个字符")
    }
    if (trimmed.any { it.isISOControl() }) {
        throw CrownContextValidationException(CrownContextValidationException.Code.NAME_CONTROL_CHARS, arg = kind, message = "${kind}名称不能包含控制字符")
    }
    return trimmed
}

private fun nextId(prefix: String, existing: Set<String>): String {
    var max = 0L
    for (id in existing) {
        if (!id.startsWith(prefix)) continue
        val suffix = id.substring(prefix.length)
        if (suffix.isEmpty() || suffix.any { it !in '0'..'9' }) continue
        val number = suffix.toLongOrNull() ?: continue
        if (number > max) max = number
    }
    var next = if (max == Long.MAX_VALUE) 1L else max + 1
    while ("$prefix$next" in existing) next++
    return "$prefix$next"
}

private fun isPortableValue(
    value: CrownOverride,
    setId: String,
    setById: Map<String, CrownSet>
): Boolean = CrownContexts.supports(value.tag) &&
    supportsTagReferences(value.tag, setId, setById)

private fun supportsTagReferences(
    tag: String,
    setId: String,
    setById: Map<String, CrownSet>
): Boolean = when {
    tag.startsWith("@hold:") || tag.startsWith("@toggle:") || tag.startsWith("@switch:") -> {
        val action = CrownContexts.parseLayerAction(tag) ?: return false
        action.layerId.isEmpty() ||
            setById[setId]?.layers?.any { it.id == action.layerId } == true
    }
    else -> true
}

private fun isValidId(id: String): Boolean =
    id.isNotEmpty() && id.length <= 64 &&
        id.none { it == '/' || it.isWhitespace() || it.isISOControl() }

private fun isValidStoredName(name: String): Boolean =
    name.isNotEmpty() && name.length <= CrownContexts.MAX_NAME_LENGTH &&
        name.none { it.isISOControl() }

private fun hasNumericSuffix(tag: String, prefix: Char): Boolean =
    tag.length > 1 && tag[0] == prefix && (1 until tag.length).all { tag[it] in '0'..'9' }

private fun boundedNumber(tag: String, prefix: Char): Int? {
    if (!hasNumericSuffix(tag, prefix)) return null
    return tag.substring(1).toIntOrNull()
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
        if (!isValidId(setId) || !isValidStoredName(setName)) return null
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
            if (!isValidId(layerId) || !isValidStoredName(layerName)) return null
            if (!seenLayerIds.add(layerId) || !seenLayerNames.add(layerName)) return null
            var parentLayerId = ""
            val parentElement = layerObj.get("parentLayerId")
            if (parentElement != null) {
                if (!parentElement.isJsonPrimitive || !parentElement.asJsonPrimitive.isString) return null
                val rawParent = parentElement.asString
                if (rawParent.isNotEmpty() && !isValidId(rawParent)) return null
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
        if (owner.isNotEmpty() && !isValidId(owner)) return null
        ownerLayer = owner
    }
    val hiddenLayers = LinkedHashSet<String>()
    obj.get("hiddenLayers")?.let { hiddenElement ->
        if (!hiddenElement.isJsonArray) return null
        for (item in hiddenElement.asJsonArray) {
            if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString) return null
            val layerId = item.asString
            if (!isValidId(layerId)) return null
            hiddenLayers.add(layerId)
        }
    }
    val shownLayers = LinkedHashSet<String>()
    obj.get("shownLayers")?.let { shownElement ->
        if (!shownElement.isJsonArray) return null
        for (item in shownElement.asJsonArray) {
            if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString) return null
            val layerId = item.asString
            if (!isValidId(layerId)) return null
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
            if (layerId.isNotEmpty() && !isValidId(layerId)) continue
            if (!CrownContexts.isSupportedSlot(slot) || !CrownContexts.supports(tag)) continue
            if (label.length > MAX_LABEL_LENGTH) continue
            overrides += RawOverride(setId, layerId, slot, tag, label)
        }
    }
    return ParsedPayload(sets, overrides, ownerLayer, hiddenLayers, shownLayers)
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
