package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import com.limelight.LimeLog
import com.limelight.R
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper

private const val DEFAULT_SET_ID = "base"
private const val TRACKPAD_MODE_EXTRA = "isTrackpadMode"
private val CONTEXTS_EXTRAS_GSON = Gson()
private val DEFAULT_CONTEXTS = CrownContexts()

private val COMMON_BUTTON_CONTEXT_SLOTS: Map<String, Int> = mapOf(
    Element.COLUMN_STRING_ELEMENT_VALUE to R.string.crown_ctx_slot_button
)
private val COMBINE_BUTTON_CONTEXT_SLOTS: Map<String, Int> = mapOf(
    Element.COLUMN_STRING_ELEMENT_VALUE to R.string.crown_ctx_slot_key_1,
    Element.COLUMN_STRING_ELEMENT_UP_VALUE to R.string.crown_ctx_slot_key_2,
    Element.COLUMN_STRING_ELEMENT_DOWN_VALUE to R.string.crown_ctx_slot_key_3,
    Element.COLUMN_STRING_ELEMENT_LEFT_VALUE to R.string.crown_ctx_slot_key_4,
    Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE to R.string.crown_ctx_slot_key_5
)
private val DIGITAL_PAD_CONTEXT_SLOTS: Map<String, Int> = mapOf(
    Element.COLUMN_STRING_ELEMENT_UP_VALUE to R.string.crown_ctx_slot_up,
    Element.COLUMN_STRING_ELEMENT_DOWN_VALUE to R.string.crown_ctx_slot_down,
    Element.COLUMN_STRING_ELEMENT_LEFT_VALUE to R.string.crown_ctx_slot_left,
    Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE to R.string.crown_ctx_slot_right
)
private val DIGITAL_STICK_CONTEXT_SLOTS: Map<String, Int> = mapOf(
    Element.COLUMN_STRING_ELEMENT_UP_VALUE to R.string.crown_ctx_slot_up,
    Element.COLUMN_STRING_ELEMENT_DOWN_VALUE to R.string.crown_ctx_slot_down,
    Element.COLUMN_STRING_ELEMENT_LEFT_VALUE to R.string.crown_ctx_slot_left,
    Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE to R.string.crown_ctx_slot_right,
    Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE to R.string.crown_ctx_slot_middle
)
private val ANALOG_STICK_CONTEXT_SLOTS: Map<String, Int> = mapOf(
    Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE to R.string.crown_ctx_slot_middle
)

internal class PendingContextSave(
    val next: CrownContexts,
    val targetSetId: String,
    val encodedRows: Map<Long, String>,
    val updated: Boolean
)

/**
 * Edit-session model for action sets and layers. Persists only the [CrownContexts.EXTRA]
 * entry inside each element's `extra_attributes` and never writes during runtime/playtest.
 */
internal class CrownContextSession(
    private val controller: ElementController,
    private val db: () -> SuperConfigDatabaseHelper?,
    private val configId: () -> Long,
    private val history: CrownEditHistoryManager,
    private val refresh: () -> Unit
) {
    private var currentModel = CrownContexts()
    private var currentSetId = currentModel.sets.firstOrNull()?.id ?: DEFAULT_SET_ID
    private val layerStack = CrownLayerStack()
    private var currentEditingLayerId: String = ""
    private var previewingInEditMode = false

    val model: CrownContexts
        get() = currentModel

    val currentSet: CrownSet?
        get() = model.primarySet

    val isPreviewing: Boolean
        get() = previewingInEditMode

    val setId: String
        get() = currentSetId

    val activeLayers: List<String>
        get() = layerStack.active

    val editingLayerId: String
        get() = currentEditingLayerId

    fun load(keepSelection: Boolean) {
        val encodedRows = LinkedHashMap<Long, String>()
        for (element in controller.elements) {
            val elementId = element.elementId ?: continue
            val encoded = element.crownExtraString(CrownContexts.EXTRA) ?: continue
            if (encoded.isNotEmpty()) encodedRows[elementId] = encoded
        }
        val decoded = if (encodedRows.isEmpty()) {
            CrownContexts()
        } else {
            try {
                CrownContexts.decode(encodedRows)
            } catch (error: Exception) {
                LimeLog.warning(
                    "CrownContextSession: failed to decode context extras, falling back to defaults: " +
                        "${error.javaClass.simpleName}: ${error.message}"
                )
                CrownContexts()
            }
        }
        val previousSetId = currentSetId
        currentModel = decoded
        previewingInEditMode = false
        currentSetId = if (keepSelection && decoded.sets.any { it.id == previousSetId }) {
            previousSetId
        } else {
            decoded.sets.firstOrNull()?.id ?: DEFAULT_SET_ID
        }
        if (!keepSelection || currentSetId != previousSetId) {
            layerStack.clear()
        } else {
            pruneActiveLayers()
        }
        if (!keepSelection || (currentEditingLayerId.isNotEmpty() && !isCurrentLayer(currentEditingLayerId))) {
            currentEditingLayerId = ""
        }
        updateCanvas()
        refresh()
    }

    fun clearLayers() {
        if (layerStack.active.isEmpty()) return
        layerStack.clear()
        updateCanvas()
        refresh()
    }

    fun hold(id: String, owner: Any, down: Boolean) {
        if (!isCurrentLayer(id)) return
        val wasPreviewing = previewingInEditMode
        if (controller.isContextEditing()) previewingInEditMode = true
        val wasActive = id in layerStack.active
        val beforeSize = layerStack.active.size
        layerStack.hold(id, owner, down)
        val nowActive = layerStack.active
        if (!wasPreviewing || nowActive.size != beforeSize || (id in nowActive) != wasActive) {
            updateCanvas()
            refresh()
        }
    }

    fun toggle(id: String) {
        if (!isCurrentLayer(id)) return
        val wasPreviewing = previewingInEditMode
        if (controller.isContextEditing()) previewingInEditMode = true
        val beforeActive = layerStack.active.toList()
        layerStack.toggle(id, currentModel.descendantsOf(currentSetId, id))
        if (!wasPreviewing || layerStack.active != beforeActive) {
            updateCanvas()
            refresh()
        }
    }

    /** Clears an existing toggle lock for switch cleanup without opening a closed layer. */
    fun releaseToggle(id: String) {
        if (!isCurrentLayer(id)) return
        val wasPreviewing = previewingInEditMode
        if (controller.isContextEditing()) previewingInEditMode = true
        val beforeActive = layerStack.active.toList()
        layerStack.unlock(id, currentModel.descendantsOf(currentSetId, id))
        if (!wasPreviewing || layerStack.active != beforeActive) {
            updateCanvas()
            refresh()
        }
    }

    fun clearPreview() {
        val wasPreviewing = previewingInEditMode
        previewingInEditMode = false
        val hadLayers = layerStack.active.isNotEmpty()
        layerStack.clear()
        if (wasPreviewing || hadLayers) {
            updateCanvas()
            refresh()
        }
    }

    fun resolve(element: Element, slot: String): CrownOverride? {
        val elementId = element.elementId ?: return null
        if (slot !in contextSlots(element)) return null
        return currentModel.resolve(elementId, currentSetId, effectiveLayersForCanvas(), slot)
    }

    fun resolveForEditingLayer(element: Element, slot: String): CrownOverride? {
        val elementId = element.elementId ?: return null
        if (slot !in contextSlots(element)) return null
        val layers = if (currentEditingLayerId.isEmpty()) emptyList() else listOf(currentEditingLayerId)
        return currentModel.resolve(elementId, currentSetId, layers, slot)
    }

    fun setEditingLayer(layerId: String) {
        if (layerId.isNotEmpty() && !isCurrentLayer(layerId)) return
        currentEditingLayerId = layerId
        previewingInEditMode = false
        layerStack.clear()
        controller.clearContextSelection()
        applyCanvasLayerState()
        refresh()
    }

    fun resetEditingLayer() {
        currentEditingLayerId = ""
        previewingInEditMode = false
        layerStack.clear()
        applyCanvasLayerState()
        refresh()
    }

    fun effectiveLayersForCanvas(): List<String> {
        if (controller.isContextEditing()) {
            if (previewingInEditMode) return layerStack.active
            return if (currentEditingLayerId.isEmpty()) emptyList() else listOf(currentEditingLayerId)
        }
        return layerStack.active
    }

    fun isInheritedElementInEditingLayer(element: Element): Boolean {
        if (!controller.isContextEditing() || currentEditingLayerId.isEmpty()) return false
        val elementId = element.elementId ?: return false
        return currentModel.isInheritedInLayer(elementId, currentSetId, currentEditingLayerId)
    }

    fun isOtherLayerElementInEditingLayer(element: Element): Boolean {
        if (!controller.isContextEditing()) return false
        val elementId = element.elementId ?: return false
        return currentModel.isOtherLayerElementInLayer(elementId, currentSetId, currentEditingLayerId)
    }

    fun switchLayerExclusive(layerId: String) {
        if (layerId.isNotEmpty() && !isCurrentLayer(layerId)) return
        controller.cancelActiveInput()
        if (controller.isContextEditing()) previewingInEditMode = true
        layerStack.switchExclusive(layerId)
        updateCanvas()
        refresh()
    }

    fun applyCanvasLayerState() {
        val layers = effectiveLayersForCanvas()
        for (element in controller.elements) {
            val id = element.elementId
            val visible = id == null || currentModel.resolveVisibility(id, currentSetId, layers)
            element.setLayerHidden(!visible)
            element.invalidate()
        }
        if (controller.isContextEditing() && controller.getSelectedElement()?.visibility != android.view.View.VISIBLE) {
            controller.clearContextSelection()
        }
        controller.pruneHiddenContextSelection()
    }

    fun originals(): Map<Long, Map<String, CrownOverride>> {
        val rows = try {
            db()?.snapshotElements(configId()).orEmpty()
        } catch (error: Exception) {
            LimeLog.warning(
                "CrownContextSession: failed to snapshot elements for originals: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            return emptyMap()
        }
        val result = LinkedHashMap<Long, Map<String, CrownOverride>>()
        for (row in rows) {
            val elementId = row.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) ?: continue
            val slots = contextSlotsForRow(row)
            if (slots.isEmpty()) continue
            val values = LinkedHashMap<String, CrownOverride>()
            for (slot in slots.keys) {
                val tag = row.getAsString(slot) ?: continue
                if (tag.isEmpty()) continue
                values[slot] = CrownOverride(tag, controller.contextKeyName(tag))
            }
            if (values.isNotEmpty()) result[elementId] = values
        }
        return result
    }

    fun save(next: CrownContexts, selectedId: String = currentSetId): Boolean =
        saveInternal(next, selectedId, recordHistory = true)

    internal fun saveWithoutHistory(
        next: CrownContexts,
        selectedId: String = currentSetId,
        allowEmptyRows: Boolean = false
    ): Boolean = saveInternal(next, selectedId, recordHistory = false, allowEmptyRows = allowEmptyRows)

    internal fun persistWithoutHistoryInTransaction(
        next: CrownContexts,
        selectedId: String = currentSetId,
        allowEmptyRows: Boolean = false
    ): PendingContextSave? {
        val prepared = prepareContextSave(next, selectedId, allowEmptyRows, showFailure = false) ?: return null
        if (!prepared.modelChanged) {
            return PendingContextSave(next, prepared.targetSetId, emptyMap(), updated = false)
        }
        val persisted = writeContextRows(prepared, recordHistory = false, showFailure = false) ?: return null
        return PendingContextSave(next, prepared.targetSetId, persisted.encodedRows, updated = true)
    }

    internal fun applyCommittedSave(pending: PendingContextSave) {
        if (!pending.updated) {
            applyNoModelChange(pending.targetSetId)
            return
        }
        publishModelChange(pending.next, pending.targetSetId, pending.encodedRows)
    }

    private fun saveInternal(
        next: CrownContexts,
        selectedId: String,
        recordHistory: Boolean,
        allowEmptyRows: Boolean = false
    ): Boolean {
        val prepared = prepareContextSave(next, selectedId, allowEmptyRows, showFailure = true) ?: return false
        if (!prepared.modelChanged && !recordHistory) {
            applyNoModelChange(prepared.targetSetId)
            return true
        }
        val persisted = writeContextRows(prepared, recordHistory, showFailure = true) ?: return false
        val rowsToCommit = persisted.historyAfterRows
        if (rowsToCommit != null) {
            try {
                history.commitFullConfig(prepared.beforeRows, rowsToCommit, controller.getSelectedElement()?.elementId)
            } catch (error: Exception) {
                LimeLog.warning(
                    "CrownContextSession: failed to record context edit history: " +
                        "${error.javaClass.simpleName}: ${error.message}"
                )
            }
        }
        if (!prepared.modelChanged) {
            if (persisted.extrasUpdated) syncElementCrownExtras(persisted.encodedRows)
            applyNoModelChange(prepared.targetSetId)
            return true
        }
        publishModelChange(prepared.next, prepared.targetSetId, persisted.encodedRows)
        return true
    }

    private fun prepareContextSave(
        next: CrownContexts,
        selectedId: String,
        allowEmptyRows: Boolean,
        showFailure: Boolean
    ): PreparedContextSave? {
        if (!controller.isContextEditing()) return null
        if (next.sets.size != 1) {
            if (showFailure) showSaveFailure(controller.appContext.getString(R.string.crown_ctx_save_fail_invalid_config))
            return null
        }
        val targetSetId = when {
            next.sets.any { it.id == selectedId } -> selectedId
            next.sets.any { it.id == currentSetId } -> currentSetId
            else -> next.sets.first().id
        }
        val helper = db()
        if (helper == null) {
            if (showFailure) showSaveFailure(controller.appContext.getString(R.string.crown_ctx_save_fail_db_unavailable))
            return null
        }
        val cfg = configId()
        val beforeRows = try {
            helper.snapshotElements(cfg)
        } catch (error: Exception) {
            LimeLog.warning(
                "CrownContextSession: failed to snapshot elements before save: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            if (showFailure) showSaveFailure()
            return null
        }
        if (beforeRows.isEmpty() && !allowEmptyRows) {
            if (showFailure) showSaveFailure(controller.appContext.getString(R.string.crown_ctx_save_fail_no_controls))
            return null
        }
        return PreparedContextSave(
            next = next,
            targetSetId = targetSetId,
            helper = helper,
            configId = cfg,
            beforeRows = beforeRows,
            modelChanged = next != currentModel
        )
    }

    private fun writeContextRows(
        prepared: PreparedContextSave,
        recordHistory: Boolean,
        showFailure: Boolean
    ): PersistedContextRows? {
        val encodedRows = HashMap<Long, String>()
        val updates = LinkedHashMap<Long, String>()
        var afterRows: List<ContentValues>? = null
        try {
            for (row in prepared.beforeRows) {
                val elementId = row.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) ?: continue
                val rawExtras = row.getAsString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES)
                val encoded = prepared.next.encode(elementId)
                encodedRows[elementId] = encoded
                if (contextExtraFromRaw(rawExtras) == encoded) continue
                updates[elementId] = mergeContextExtra(rawExtras, encoded)
            }
            if (updates.isNotEmpty() && recordHistory && prepared.modelChanged) {
                afterRows = prepared.beforeRows.map { row ->
                    val extras = updates[row.getAsLong(Element.COLUMN_LONG_ELEMENT_ID)] ?: return@map row
                    ContentValues(row).apply { put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extras) }
                }
            }
            if (updates.isNotEmpty() && !prepared.helper.updateElementExtraAttributes(prepared.configId, updates)) {
                if (showFailure) showSaveFailure()
                return null
            }
        } catch (error: Exception) {
            LimeLog.warning(
                "CrownContextSession: failed to persist context extras: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            if (showFailure) showSaveFailure()
            return null
        }
        return PersistedContextRows(encodedRows, updates.isNotEmpty(), afterRows)
    }

    private fun applyNoModelChange(targetSetId: String) {
        if (targetSetId != currentSetId) {
            applySetSelection(targetSetId)
            updateCanvas()
            refresh()
        } else {
            applyCanvasLayerState()
        }
    }

    private fun publishModelChange(
        next: CrownContexts,
        targetSetId: String,
        encodedRows: Map<Long, String>
    ) {
        val selectionChanged = targetSetId != currentSetId
        currentModel = next
        if (selectionChanged) {
            applySetSelection(targetSetId)
        } else {
            if (currentEditingLayerId.isNotEmpty() && !isCurrentLayer(currentEditingLayerId)) {
                currentEditingLayerId = ""
                previewingInEditMode = false
            }
            pruneActiveLayers()
        }
        syncElementCrownExtras(encodedRows)
        updateCanvas()
        refresh()
    }

    private fun applySetSelection(targetSetId: String) {
        currentSetId = targetSetId
        currentEditingLayerId = ""
        previewingInEditMode = false
        layerStack.clear()
    }

    private fun syncElementCrownExtras(encodedRows: Map<Long, String>) {
        for (element in controller.elements) {
            val encoded = encodedRows[element.elementId] ?: continue
            element.setCrownExtra(CrownContexts.EXTRA, encoded)
        }
    }

    private class PreparedContextSave(
        val next: CrownContexts,
        val targetSetId: String,
        val helper: SuperConfigDatabaseHelper,
        val configId: Long,
        val beforeRows: List<ContentValues>,
        val modelChanged: Boolean
    )

    private class PersistedContextRows(
        val encodedRows: Map<Long, String>,
        val extrasUpdated: Boolean,
        val historyAfterRows: List<ContentValues>?
    )

    /**
     * Keeps the current set catalog for a new element and carries a duplicated element's
     * overrides over to its new row ID. Legacy/default profiles get no redundant EXTRA.
     */
    fun prepareNew(values: ContentValues) {
        val rawExtras = values.getAsString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES)
        val existingEncoded = contextExtraFromRaw(rawExtras)
        val editingLayer = currentEditingLayerId.takeIf { controller.isContextEditing() && it.isNotEmpty() }
        if (existingEncoded == null && currentModel == DEFAULT_CONTEXTS && editingLayer == null) return
        val elementId = values.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) ?: return
        var prepared = currentModel
        if (existingEncoded != null) {
            val source = try {
                CrownContexts.decode(mapOf(elementId to existingEncoded))
            } catch (error: Exception) {
                LimeLog.warning(
                    "CrownContextSession: failed to decode copied element context extras: " +
                        "${error.javaClass.simpleName}: ${error.message}"
                )
                null
            }
            if (source != null) {
                for (sourceSet in source.sets) {
                    val targetSet = prepared.sets.firstOrNull { it.id == sourceSet.id } ?: continue
                    val layerIds = ArrayList<String>(targetSet.layers.size + 1)
                    layerIds.add("")
                    targetSet.layers.forEach { layerIds.add(it.id) }
                    for (layerId in layerIds) {
                        for (slot in CrownContexts.SUPPORTED_SLOTS) {
                            val override = source.get(elementId, sourceSet.id, layerId, slot) ?: continue
                            prepared = try {
                                prepared.bind(elementId, sourceSet.id, layerId, slot, override)
                            } catch (error: IllegalArgumentException) {
                                LimeLog.warning(
                                    "CrownContextSession: failed to copy override for element $elementId: " +
                                        "${error.javaClass.simpleName}: ${error.message}"
                                )
                                prepared
                            }
                        }
                    }
                }
                val sourceMeta = source.elementMeta[elementId]
                if (sourceMeta != null && source.ownerLayer(elementId).isEmpty() &&
                    (sourceMeta.hiddenLayers.isNotEmpty() || sourceMeta.shownLayers.isNotEmpty())) {
                    val validLayerIds = HashSet<String>()
                    for (set in prepared.sets) {
                        for (layer in set.layers) validLayerIds.add(layer.id)
                    }
                    for (layerId in sourceMeta.hiddenLayers) {
                        if (layerId !in validLayerIds) continue
                        val targetSet = prepared.sets.firstOrNull { set ->
                            set.layers.any { it.id == layerId }
                        } ?: continue
                        prepared = try {
                            prepared.setHiddenInLayer(elementId, targetSet.id, layerId, true)
                        } catch (error: IllegalArgumentException) {
                            LimeLog.warning(
                                "CrownContextSession: failed to copy hidden-layer state for element $elementId: " +
                                    "${error.javaClass.simpleName}: ${error.message}"
                            )
                            prepared
                        }
                    }
                    for (layerId in sourceMeta.shownLayers) {
                        if (layerId !in validLayerIds) continue
                        val targetSet = prepared.sets.firstOrNull { set ->
                            set.layers.any { it.id == layerId }
                        } ?: continue
                        prepared = try {
                            prepared.setHiddenInLayer(elementId, targetSet.id, layerId, false)
                        } catch (error: IllegalArgumentException) {
                            LimeLog.warning(
                                "CrownContextSession: failed to copy shown-layer state for element $elementId: " +
                                    "${error.javaClass.simpleName}: ${error.message}"
                            )
                            prepared
                        }
                    }
                }
            }
        }
        if (editingLayer != null) {
            prepared = try {
                prepared.setOwnerLayer(elementId, currentSetId, editingLayer)
            } catch (error: IllegalArgumentException) {
                LimeLog.warning(
                    "CrownContextSession: failed to assign owner layer for element $elementId: " +
                        "${error.javaClass.simpleName}: ${error.message}"
                )
                prepared
            }
        }
        values.put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, mergeContextExtra(rawExtras, prepared.encode(elementId)))
    }

    private fun isCurrentLayer(id: String): Boolean {
        val set = currentModel.sets.firstOrNull { it.id == currentSetId } ?: return false
        return set.layers.any { it.id == id }
    }

    private fun pruneActiveLayers() {
        val set = currentModel.sets.firstOrNull { it.id == currentSetId }
        val validIds: Set<String> = set?.layers?.mapTo(HashSet()) { it.id } ?: emptySet()
        layerStack.retain(validIds)
    }

    private fun updateCanvas() {
        applyCanvasLayerState()
    }

    private fun showSaveFailure(reason: String = controller.appContext.getString(R.string.crown_ctx_save_fail_not_written)) {
        controller.showToast(controller.appContext.getString(R.string.crown_ctx_save_failed_fmt, reason))
    }
}

/**
 * Column names of the bindings that can be overridden per action set/layer, in display order,
 * mapped to short Chinese labels. Unsupported controls (wheel pad, group, performance panel)
 * and touchpad-mode movable keys expose no slots.
 */
internal fun contextSlots(element: Element): Map<String, String> {
    if (element.elementType == Element.ELEMENT_TYPE_DIGITAL_MOVABLE_BUTTON &&
        element.crownExtraBoolean(TRACKPAD_MODE_EXTRA) == true) {
        return emptyMap()
    }
    return contextSlotsForType(element.elementType).mapValues { element.context.getString(it.value) }
}

private fun contextSlotsForRow(row: ContentValues): Map<String, Int> {
    val type = row.getAsLong(Element.COLUMN_INT_ELEMENT_TYPE)?.toInt() ?: return emptyMap()
    if (type == Element.ELEMENT_TYPE_DIGITAL_MOVABLE_BUTTON) {
        val extras = CrownElementExtras(row.getAsString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES))
        if (extras.getBoolean(TRACKPAD_MODE_EXTRA) == true) return emptyMap()
    }
    return contextSlotsForType(type)
}

private fun contextSlotsForType(type: Int): Map<String, Int> = when (type) {
    Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON,
    Element.ELEMENT_TYPE_DIGITAL_SWITCH_BUTTON,
    Element.ELEMENT_TYPE_DIGITAL_MOVABLE_BUTTON -> COMMON_BUTTON_CONTEXT_SLOTS
    Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON -> COMBINE_BUTTON_CONTEXT_SLOTS
    Element.ELEMENT_TYPE_DIGITAL_PAD -> DIGITAL_PAD_CONTEXT_SLOTS
    Element.ELEMENT_TYPE_DIGITAL_STICK,
    Element.ELEMENT_TYPE_INVISIBLE_DIGITAL_STICK -> DIGITAL_STICK_CONTEXT_SLOTS
    Element.ELEMENT_TYPE_ANALOG_STICK,
    Element.ELEMENT_TYPE_INVISIBLE_ANALOG_STICK -> ANALOG_STICK_CONTEXT_SLOTS
    else -> emptyMap()
}

private fun parseExtrasObject(raw: String?): JsonObject? {
    if (raw.isNullOrBlank()) return null
    return try {
        val parsed = JsonParser.parseString(raw)
        if (parsed.isJsonObject) parsed.asJsonObject else null
    } catch (error: Exception) {
        LimeLog.warning(
            "CrownContextSession: failed to parse extra attributes JSON: " +
                "${error.javaClass.simpleName}: ${error.message}"
        )
        null
    }
}

private fun contextExtraFromRaw(raw: String?): String? {
    val root = parseExtrasObject(raw) ?: return null
    val encoded = root.get(CrownContexts.EXTRA) ?: return null
    if (!encoded.isJsonPrimitive || !encoded.asJsonPrimitive.isString) return null
    return encoded.asString.takeIf { it.isNotEmpty() && it != "null" }
}

private fun mergeContextExtra(raw: String?, encoded: String): String {
    val root = parseExtrasObject(raw) ?: JsonObject()
    root.addProperty(CrownContexts.EXTRA, encoded)
    return CONTEXTS_EXTRAS_GSON.toJson(root)
}

internal fun formatContextError(context: Context, error: Throwable): String {
    if (error is CrownContextValidationException) {
        val kind = context.getString(R.string.crown_ctx_layer_kind)
        return when (error.code) {
            CrownContextValidationException.Code.LAYER_NOT_FOUND -> context.getString(R.string.crown_ctx_err_layer_not_found)
            CrownContextValidationException.Code.LAYER_CYCLE -> context.getString(R.string.crown_ctx_err_layer_cycle)
            CrownContextValidationException.Code.UNSUPPORTED_SLOT -> context.getString(R.string.crown_ctx_err_unsupported_slot)
            CrownContextValidationException.Code.UNSUPPORTED_ACTION -> context.getString(R.string.crown_ctx_err_unsupported_action, error.arg.orEmpty())
            CrownContextValidationException.Code.LABEL_TOO_LONG -> context.getString(R.string.crown_ctx_err_label_too_long, error.limit ?: 256)
            CrownContextValidationException.Code.REF_LAYER_NOT_FOUND -> context.getString(R.string.crown_ctx_err_ref_layer_not_found)
            CrownContextValidationException.Code.MAX_LAYERS_EXCEEDED -> context.getString(R.string.crown_ctx_err_max_layers, error.limit ?: CrownContexts.MAX_LAYERS)
            CrownContextValidationException.Code.LAYER_NAME_EXISTS -> context.getString(R.string.crown_ctx_err_layer_name_exists)
            CrownContextValidationException.Code.JSON_TOO_LONG -> context.getString(R.string.crown_ctx_err_json_too_long)
            CrownContextValidationException.Code.SET_NOT_FOUND -> context.getString(R.string.crown_ctx_err_set_not_found)
            CrownContextValidationException.Code.NAME_EMPTY -> context.getString(R.string.crown_ctx_err_name_empty, kind)
            CrownContextValidationException.Code.NAME_TOO_LONG -> context.getString(R.string.crown_ctx_err_name_too_long, kind, error.limit ?: CrownContexts.MAX_NAME_LENGTH)
            CrownContextValidationException.Code.NAME_CONTROL_CHARS -> context.getString(R.string.crown_ctx_err_name_control_chars, kind)
        }
    }
    return error.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.crown_ctx_err_unknown)
}
