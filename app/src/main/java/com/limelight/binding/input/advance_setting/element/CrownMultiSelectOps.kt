package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.widget.FrameLayout
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.binding.input.advance_setting.ControllerManager
import kotlin.math.roundToInt

internal fun readCrownSnapshotOrNull(capture: () -> List<ContentValues>): List<ContentValues>? {
    return try {
        capture()
    } catch (error: Exception) {
        LimeLog.warning(
            "CrownMultiSelectOps: failed to capture config snapshot: " +
                "${error.javaClass.simpleName}: ${error.message}"
        )
        null
    }
}

internal class CrownMultiSelectOps(
    private val context: Context,
    private val controllerManager: ControllerManager,
    private val elementController: ElementController,
    private val elementsLayout: FrameLayout,
    private val historyManager: CrownEditHistoryManager,
    private val currentConfigIdProvider: () -> Long,
    private val multiSelectionProvider: () -> MutableSet<Element>,
    private val selectedElementProvider: () -> Element?,
    private val setSelectedElement: (Element?) -> Unit,
    private val applySmartBindIcon: (Element, String, String) -> Unit,
    private val refreshToolbar: () -> Unit
) {

    private fun geometryEditableSelection(notify: Boolean = true): List<Element> =
        filterEditableSelection(notify, elementController.layerEditPolicy::filterGeometryEditable)

    private fun appearanceEditableSelection(notify: Boolean = true): List<Element> =
        filterEditableSelection(notify, elementController.layerEditPolicy::filterAppearanceEditable)

    private fun filterEditableSelection(
        notify: Boolean,
        filter: (Iterable<Element>) -> List<Element>
    ): List<Element> {
        val current = multiSelectionProvider()
        if (current.isEmpty()) return emptyList()
        val filtered = filter(current)
        if (filtered.isEmpty() && notify) {
            elementController.showToast(context.getString(R.string.crown_ctx_inherited_lock_hint))
        }
        return filtered
    }

    fun alignMultiSelectionLeft() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        val left = multiSelection.minOf { it.getElementCentralX() - it.getElementWidth() / 2 }
        moveSelectedElements(multiSelection) { el -> Pair(left + el.getElementWidth() / 2, el.getElementCentralY()) }
    }

    fun alignMultiSelectionBottom() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        val bottom = multiSelection.maxOf { it.getElementCentralY() + (it.getElementHeight() + 1) / 2 }
        moveSelectedElements(multiSelection) { el -> Pair(el.getElementCentralX(), bottom - (el.getElementHeight() + 1) / 2) }
    }

    fun alignMultiSelectionTop() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        val top = multiSelection.minOf { it.getElementCentralY() - it.getElementHeight() / 2 }
        moveSelectedElements(multiSelection) { el -> Pair(el.getElementCentralX(), top + el.getElementHeight() / 2) }
    }

    fun alignMultiSelectionRight() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        val right = multiSelection.maxOf { it.getElementCentralX() + (it.getElementWidth() + 1) / 2 }
        moveSelectedElements(multiSelection) { el -> Pair(right - (el.getElementWidth() + 1) / 2, el.getElementCentralY()) }
    }

    fun distributeMultiSelectionHorizontally() = distributeMultiSelection(horizontal = true)

    fun distributeMultiSelectionVertically() = distributeMultiSelection(horizontal = false)

    private fun distributeMultiSelection(horizontal: Boolean) {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 3) return
        fun center(el: Element) = if (horizontal) el.getElementCentralX() else el.getElementCentralY()
        val sorted = multiSelection.sortedBy(::center)
        val start = center(sorted.first())
        val step = (center(sorted.last()) - start).toFloat() / sorted.lastIndex
        val targets = sorted.mapIndexed { index, el ->
            val target = (start + step * index).roundToInt()
            el to if (horizontal) Pair(target, el.getElementCentralY()) else Pair(el.getElementCentralX(), target)
        }.toMap()
        applyLayoutPositions(targets)
    }

    fun mirrorMultiSelectionHorizontally() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.isEmpty()) return
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val byId = multiSelection.associateBy { it.elementId }
        val targets = CrownBatchOps.mirrorX(multiSelection.mapNotNull(::batchItem), canvasW)
        if (applyLayoutPositions(targets.mapNotNull { placement ->
                byId[placement.id]?.let { it to Pair(placement.centralX, placement.centralY) }
            }.toMap())) {
            elementController.showToast(context.getString(R.string.crown_multi_mirrored, multiSelection.size))
        }
    }

    private fun moveSelectedElements(multiSelection: List<Element>, position: (Element) -> Pair<Int, Int>) =
        applyLayoutPositions(multiSelection.associateWith(position))

    private fun batchItem(el: Element): CrownBatchOps.Item? {
        val id = el.elementId ?: return null
        return CrownBatchOps.Item(id, el.elementType, el.getElementCentralX(), el.getElementCentralY(),
            el.getElementWidth(), el.getElementHeight())
    }

    fun nudgeMultiSelection(
        dx: Int,
        dy: Int,
        recordHistory: Boolean = true,
        deferPersist: Boolean = false,
        onMoved: ((Element) -> Unit)? = null
    ): Boolean {
        val multiSelection = geometryEditableSelection(notify = recordHistory)
        if (multiSelection.isEmpty()) return false
        if (dx == 0 && dy == 0) return false
        val targets = multiSelection.associateWith { el ->
            Pair(el.getElementCentralX() + dx, el.getElementCentralY() + dy)
        }
        return applyLayoutPositions(targets, recordHistory, deferPersist, onMoved)
    }

    private fun applyLayoutPositions(
        targets: Map<Element, Pair<Int, Int>>,
        recordHistory: Boolean = true,
        deferPersist: Boolean = false,
        onMoved: ((Element) -> Unit)? = null
    ): Boolean {
        val validTargets = targets.filterKeys(elementController.layerEditPolicy::canEditGeometry)
        if (validTargets.isEmpty()) return false
        val db = if (recordHistory) {
            controllerManager.superConfigDatabaseHelper ?: return false
        } else {
            null
        }
        val before = db?.let { historyManager.captureConfigSnapshot(it, currentConfigIdProvider()) }
        val visited = HashSet<Element>()
        var movedAny = false
        fun move(el: Element, x: Int, y: Int) {
            if (!elementController.layerEditPolicy.canEditGeometry(el)) return
            if (!visited.add(el)) return
            val oldX = el.getElementCentralX()
            val oldY = el.getElementCentralY()
            el.applySnappedCentralPosition(x, y)
            val dx = el.getElementCentralX() - oldX
            val dy = el.getElementCentralY() - oldY
            if (dx == 0 && dy == 0) return
            movedAny = true
            if (deferPersist) {
                onMoved?.invoke(el)
            } else {
                el.updatePage()
                el.save()
                el.persistCrownLayoutExtras()
            }
            (el as? GroupButton)?.positionFollowers()?.forEach { child ->
                if (!elementController.layerEditPolicy.canEditGeometry(child)) return@forEach
                // A selected child has its own target. Apply that target exactly once.
                if (child !in validTargets) move(child, child.getElementCentralX() + dx, child.getElementCentralY() + dy)
            }
        }
        for ((el, position) in validTargets) move(el, position.first, position.second)
        if (!movedAny) return false
        if (db != null && before != null) {
            val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
            historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
            refreshToolbar()
        }
        return true
    }

    fun unifyMultiSelectionOpacity() {
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.size < 2) return
        val reference = selectedElementProvider()?.takeIf { it in multiSelection }?.getOverallOpacityPercent()
            ?: multiSelection.firstOrNull()?.getOverallOpacityPercent()
            ?: 100
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        for (el in multiSelection) {
            el.setOverallOpacityPercent(reference)
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
        refreshToolbar()
    }

    fun scaleMultiSelectionBy(factor: Float) {
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        for (el in multiSelection) {
            val newW = (el.getElementWidth() * factor).roundToInt()
            val newH = (el.getElementHeight() * factor).roundToInt()
            el.resizeTo(newW, newH)
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
        refreshToolbar()
    }

    fun duplicateMultiSelection() {
        val multiSelection = multiSelectionProvider()
        if (multiSelection.isEmpty()) return
        val sources = multiSelection.filter { elementController.layerEditPolicy.canDuplicate(it) }
        if (sources.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        val created = ArrayList<Element>()
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val canvasH = elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        for (source in sources) {
            val snapshot = elementController.captureSnapshot(source) ?: continue
            val width = source.getElementWidth()
            val height = source.getElementHeight()
            val cx = (source.getElementCentralX() + dp(20)).coerceIn(width / 2, (canvasW - width / 2).coerceAtLeast(width / 2))
            val cy = (source.getElementCentralY() + dp(20)).coerceIn(height / 2, (canvasH - height / 2).coerceAtLeast(height / 2))
            snapshot.put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, cx)
            snapshot.put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, cy)
            created.add(elementController.addElement(snapshot))
        }
        if (created.isEmpty()) return
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, created.lastOrNull()?.elementId)
        multiSelection.clear()
        multiSelection.addAll(created)
        setSelectedElement(created.lastOrNull())
        for (el in elementController.elements) el.invalidate()
        refreshToolbar()
    }

    fun deleteMultiSelection() {
        val multiSelection = multiSelectionProvider()
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val session = elementController.contexts
        val configId = currentConfigIdProvider()
        val selectedElementId = selectedElementProvider()?.elementId
        val selectedIds = multiSelection.mapNotNull { it.elementId }.toSet()
        val editingLayer = session.editingLayerId
        val targets = multiSelection.filter { it.visibility == android.view.View.VISIBLE }
        multiSelection.clear()
        if (targets.isEmpty()) {
            refreshToolbar()
            return
        }
        val before = try {
            historyManager.captureConfigSnapshot(db, configId)
        } catch (error: Exception) {
            LimeLog.warning(
                "CrownMultiSelectOps: failed to snapshot before multi-delete: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            rollbackMultiDelete(configId, editingLayer, selectedElementId, selectedIds)
            return
        }
        val selected = selectedElementProvider()
        if (selected != null && targets.contains(selected)) {
            setSelectedElement(null)
        }
        var updatedModel = session.model
        var hiddenCount = 0
        val deletedIds = LinkedHashSet<Long>()
        var deletedContextRow = false
        val partition = elementController.layerEditPolicy.partitionForDelete(targets)
        val pageToClose = controllerManager.superPagesController?.let { pages ->
            val owner = pages.pageNow.getTag(R.id.crown_auto_color_owner)
            val closing = partition.toHide + partition.toDelete
            pages.pageNow.takeIf { closing.any { target -> target === owner } }
        }
        val after = ArrayList<ContentValues>()
        var pending: PendingContextSave? = null
        val committed = db.runElementEditTransaction(configId) {
            for (el in partition.toHide) {
                val id = el.elementId ?: continue
                updatedModel = updatedModel.setHiddenInLayer(id, session.setId, editingLayer, true)
                hiddenCount++
            }
            for (el in partition.toDelete) {
                if (el.crownExtraString(CrownContexts.EXTRA) != null) deletedContextRow = true
                el.elementId?.let { deletedIds.add(it) }
                elementController.deleteElementInTransaction(el)
            }
            if (deletedIds.isNotEmpty()) updatedModel = updatedModel.removeElements(deletedIds)
            if (hiddenCount > 0) {
                pending = session.persistWithoutHistoryInTransaction(updatedModel, allowEmptyRows = true)
                    ?: return@runElementEditTransaction false
            }
            after.addAll(historyManager.captureConfigSnapshot(db, configId))
            true
        }
        if (!committed) {
            LimeLog.warning("CrownMultiSelectOps: multi-delete rolled back; reloading elements")
            rollbackMultiDelete(configId, editingLayer, selectedElementId, selectedIds)
            return
        }
        pending?.let(session::applyCommittedSave)
        controllerManager.superPagesController?.let { pages ->
            if (pageToClose != null && pages.pageNow === pageToClose) {
                pages.openNewPage(pages.pageNull)
            }
        }
        if (hiddenCount == 0 && deletedContextRow) {
            session.load(keepSelection = true)
        }
        historyManager.commitFullConfig(before, after, null)
        refreshToolbar()
        if (hiddenCount > 0) {
            elementController.showToast(context.getString(R.string.crown_ctx_toast_hidden_base_count_fmt, hiddenCount))
        }
    }

    private fun rollbackMultiDelete(
        configId: Long,
        editingLayerId: String,
        selectedElementId: Long?,
        selectedIds: Set<Long>
    ) {
        elementController.restoreAfterRolledBackEdit(configId, editingLayerId, selectedElementId, selectedIds)
        elementController.showToast(context.getString(R.string.crown_ctx_toast_delete_failed_restored))
        refreshToolbar()
    }

    fun centerMultiSelectionHorizontally() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val minLeft = multiSelection.minOf { it.getElementCentralX() - it.getElementWidth() / 2f }
        val maxRight = multiSelection.maxOf { it.getElementCentralX() + it.getElementWidth() / 2f }
        val delta = (canvasW / 2f - (minLeft + maxRight) / 2f).roundToInt()
        if (delta == 0) return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        for (el in multiSelection) {
            el.setElementCentralX(el.getElementCentralX() + delta)
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
        refreshToolbar()
    }

    fun centerMultiSelectionVertically() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val canvasH = elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        val minTop = multiSelection.minOf { it.getElementCentralY() - it.getElementHeight() / 2f }
        val maxBottom = multiSelection.maxOf { it.getElementCentralY() + it.getElementHeight() / 2f }
        val delta = (canvasH / 2f - (minTop + maxBottom) / 2f).roundToInt()
        if (delta == 0) return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        for (el in multiSelection) {
            el.setElementCentralY(el.getElementCentralY() + delta)
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
        refreshToolbar()
    }

    fun multiSelectionOpacityPercent(): Int {
        val multiSelection = multiSelectionProvider()
        val selectedOpacity = selectedElementProvider()?.takeIf { it in multiSelection }?.getOverallOpacityPercent()
        return selectedOpacity ?: multiSelection.firstNotNullOfOrNull { it.getOverallOpacityPercent() } ?: 100
    }

    fun beginMultiBatch(): List<ContentValues>? {
        val db = controllerManager.superConfigDatabaseHelper ?: return null
        return historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
    }

    fun previewMultiSelectionOpacity(percent: Int) {
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.isEmpty()) return
        val p = percent.coerceIn(10, 100)
        for (el in multiSelection) {
            el.setOverallOpacityPercent(p)
            el.invalidate()
        }
    }

    fun commitMultiBatch(before: List<ContentValues>?) {
        if (before == null) return
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        for (el in multiSelection) {
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
        refreshToolbar()
    }

    fun setMultiSelectionOpacity(percent: Int) {
        if (multiSelectionProvider().isEmpty()) return
        if (appearanceEditableSelection().isEmpty()) return
        val before = beginMultiBatch() ?: return
        previewMultiSelectionOpacity(percent)
        commitMultiBatch(before)
    }

    fun applyRadiusPresetToMultiSelection(preset: Int) {
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        for (el in multiSelection) {
            if (!CrownBatchOps.radiusEligible(el.elementType)) continue
            el.setRoundedPreset(preset)
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
        refreshToolbar()
    }

    fun applyContentModeToMultiSelection(mode: Int) {
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        for (el in multiSelection) {
            if (!CrownBatchOps.quickFillEligible(el.elementType)) continue
            if (mode != Element.CROWN_CONTENT_MODE_TEXT && el.crownIconId() == null) {
                val tag = el.getPrimaryKeyValue()
                if (tag != null) applySmartBindIcon(el, tag, "")
                if (el.crownIconId() == null) {
                    el.setCrownIcon(
                        if (tag?.startsWith("k") == true) CrownSurfaceRenderer.ICON_KEYBOARD
                        else CrownSurfaceRenderer.ICON_GAMEPAD
                    )
                }
            }
            el.setCrownContentMode(mode)
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
        refreshToolbar()
    }

    fun applyAnchorStyleToMultiSelection() {
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.isEmpty()) return
        val anchor = selectedElementProvider()?.takeIf { multiSelection.contains(it) } ?: multiSelection.firstOrNull() ?: return
        val style = anchor.getCrownStyle() ?: return
        val preset = anchor.crownMaterialPresetId()
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        for (el in multiSelection) {
            el.applyCrownStyle(style)
            if (preset != null) {
                el.setCrownExtra(Element.CROWN_EXTRA_MATERIAL_PRESET, preset)
                el.persistCrownExtras()
            }
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, anchor.elementId)
        refreshToolbar()
        elementController.showToast(context.getString(R.string.crown_brush_applied))
    }

    fun applyMaterialThemeToSelected(theme: CrownMaterialTheme) {
        val el = selectedElementProvider() ?: return
        if (!elementController.layerEditPolicy.canEditAppearance(el)) {
            elementController.showToast(context.getString(R.string.crown_ctx_inherited_lock_hint))
            return
        }
        if (!theme.supports(el.elementType)) return
        val before = elementController.captureSnapshot(el)
        elementController.applyThemeToElement(el, theme)
        elementController.commitElementChange(el, before)
        refreshToolbar()
        elementController.showThemeFeedback(theme, listOfNotNull(before), listOf(el))
    }

    fun applyMaterialThemeToSelection(theme: CrownMaterialTheme) {
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        multiSelection.forEach { elementController.applyThemeToElement(it, theme) }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, selectedElementProvider()?.elementId)
        refreshToolbar()
        elementController.showThemeFeedback(theme, before, multiSelection, confirm = false)
    }

    fun applyQuickFillToSelection(entries: List<Pair<String, String>>) {
        val multiSelection = multiSelectionProvider()
        if (multiSelection.isEmpty() || entries.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val items = multiSelection.mapNotNull { el ->
            val id = el.elementId ?: return@mapNotNull null
            CrownBatchOps.Item(
                id, el.elementType, el.getElementCentralX(), el.getElementCentralY(),
                el.getElementWidth(), el.getElementHeight()
            )
        }
        val eligibleIds = multiSelection.filter { it.supportsPrimaryKeyBinding() }.mapNotNull { it.elementId }.toSet()
        val orderedIds = CrownBatchOps.visualOrder(items).map { it.id }.filter { it in eligibleIds }
        val byId = multiSelection.associateBy { it.elementId }
        val session = elementController.contexts
        val slot = Element.COLUMN_STRING_ELEMENT_VALUE
        val set = session.setId
        val layerId = session.editingLayerId
        val model = session.model
        val targets = ArrayList<Triple<Long, String, String>>()
        var assigned = 0
        for (id in orderedIds) {
            val el = byId[id] ?: continue
            if (slot !in contextSlots(el)) continue
            val (tag, label) = entries[assigned % entries.size]
            assigned++
            targets.add(Triple(id, tag, label))
        }
        if (targets.isEmpty()) return
        fun needsOverride(id: Long): Boolean {
            val isLayerOwned = layerId.isNotEmpty() && model.ownerLayer(id) == layerId
            return (layerId.isNotEmpty() && !isLayerOwned) ||
                model.get(id, set, "", slot) != null
        }
        val overrideTargets = targets.filter { needsOverride(it.first) }
        val rawTargets = targets.filterNot { needsOverride(it.first) }
        val needsContextUpdate = overrideTargets.isNotEmpty() ||
            (layerId.isNotEmpty() && rawTargets.any { model.get(it.first, set, layerId, slot) != null })
        val updated = if (needsContextUpdate) {
            var next = model
            try {
                for ((id, _, _) in rawTargets) {
                    if (layerId.isNotEmpty() && next.get(id, set, layerId, slot) != null) {
                        next = next.bind(id, set, layerId, slot, null)
                    }
                }
                for ((id, tag, label) in overrideTargets) {
                    val storedLabel = if (CrownContexts.parseLayerAction(tag) != null) "" else label
                    next = next.bind(id, set, layerId, slot, CrownOverride(tag, storedLabel))
                }
            } catch (error: IllegalArgumentException) {
                elementController.showToast(formatContextError(context, error))
                return
            }
            next
        } else {
            model
        }
        val configId = currentConfigIdProvider()
        val selectedElementId = selectedElementProvider()?.elementId
        val selectedIds = multiSelection.mapNotNull { it.elementId }.toSet()
        val before = readCrownSnapshotOrNull {
            historyManager.captureConfigSnapshot(db, configId)
        }
        if (before == null) {
            showQuickFillNotSaved()
            return
        }
        var count = 0
        var failed = false
        var saveAborted = false
        try {
            if (updated != model) {
                if (!session.saveWithoutHistory(updated)) {
                    saveAborted = true
                    return
                }
                count += overrideTargets.size
            }
            for ((id, tag, label) in rawTargets) {
                val el = byId[id] ?: continue
                el.bindPrimaryKey(tag, label)
                applySmartBindIcon(el, tag, label)
                count++
            }
        } catch (error: SQLException) {
            failed = true
            LimeLog.warning(
                "CrownMultiSelectOps: quick fill body update failed: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
        } catch (error: Exception) {
            failed = true
            throw error
        } finally {
            if (!saveAborted) {
                if (failed) {
                    try {
                        elementController.restoreAfterRolledBackEdit(
                            configId, layerId, selectedElementId, selectedIds
                        )
                    } catch (error: Exception) {
                        LimeLog.warning(
                            "CrownMultiSelectOps: failed to reload after failed quick fill: " +
                                "${error.javaClass.simpleName}: ${error.message}"
                        )
                    }
                }
                val after = readCrownSnapshotOrNull {
                    historyManager.captureConfigSnapshot(db, configId)
                }
                when {
                    after == null -> {
                        failed = true
                        elementController.showToast(
                            context.getString(R.string.crown_ctx_save_fail_unconfirmed)
                        )
                    }
                    failed -> {
                        if (historyManager.configSnapshotsEqual(before, after)) {
                            showQuickFillNotSaved()
                        } else {
                            historyManager.commitFullConfig(
                                before, after, selectedElementProvider()?.elementId
                            )
                            elementController.showToast(
                                context.getString(R.string.crown_ctx_save_fail_partial_saved)
                            )
                        }
                    }
                    else -> {
                        historyManager.commitFullConfig(
                            before, after, selectedElementProvider()?.elementId
                        )
                    }
                }
            }
            refreshToolbar()
        }
        if (failed) return
        if (count > 0) {
            elementController.showToast(context.getString(R.string.crown_multi_fill_applied, count))
        }
    }

    private fun showQuickFillNotSaved() {
        elementController.showToast(
            context.getString(
                R.string.crown_ctx_save_failed_fmt,
                context.getString(R.string.crown_ctx_save_fail_not_written)
            )
        )
    }

    fun layoutMultiSelectionAsRow() = layoutMultiSelection(LayoutMode.ROW)

    fun layoutMultiSelectionAsColumn() = layoutMultiSelection(LayoutMode.COLUMN)

    fun layoutMultiSelectionAsGrid() = layoutMultiSelection(LayoutMode.GRID)

    private enum class LayoutMode { ROW, COLUMN, GRID }

    private fun layoutMultiSelection(mode: LayoutMode) {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        if (mode == LayoutMode.GRID && multiSelection.size < 4) return
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val canvasH = elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        val gap = dp(10)
        val items = multiSelection.mapNotNull(::batchItem)
        val placements = when (mode) {
            LayoutMode.ROW -> CrownBatchOps.layoutRow(items, canvasW, canvasH, gap)
            LayoutMode.COLUMN -> CrownBatchOps.layoutColumn(items, canvasW, canvasH, gap)
            LayoutMode.GRID -> CrownBatchOps.layoutGrid(items, canvasW, canvasH, gap)
        }
        val byId = multiSelection.associateBy { it.elementId }
        applyLayoutPositions(placements.mapNotNull { placement ->
            byId[placement.id]?.let { it to Pair(placement.centralX, placement.centralY) }
        }.toMap())
    }

    fun alignMultiSelectionCenterH() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        val center = (multiSelection.minOf { it.getElementCentralX() - it.getElementWidth() / 2 } +
            multiSelection.maxOf { it.getElementCentralX() + (it.getElementWidth() + 1) / 2 }) / 2f
        moveSelectedElements(multiSelection) { el -> Pair(center.roundToInt(), el.getElementCentralY()) }
    }

    fun alignMultiSelectionCenterV() {
        val multiSelection = geometryEditableSelection()
        if (multiSelection.size < 2) return
        val center = (multiSelection.minOf { it.getElementCentralY() - it.getElementHeight() / 2 } +
            multiSelection.maxOf { it.getElementCentralY() + (it.getElementHeight() + 1) / 2 }) / 2f
        moveSelectedElements(multiSelection) { el -> Pair(el.getElementCentralX(), center.roundToInt()) }
    }

    fun unifyMultiSelectionSize() {
        val multiSelection = appearanceEditableSelection()
        if (multiSelection.size < 2) return
        val reference = selectedElementProvider()?.takeIf { multiSelection.contains(it) } ?: multiSelection.first()
        val targetW = reference.getElementWidth()
        val targetH = reference.getElementHeight()
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        for (el in multiSelection) {
            if (el === reference) continue
            if (el.isAspectRatioLocked()) {
                val side = minOf(targetW, targetH)
                el.resizeTo(side, side)
            } else {
                el.resizeTo(targetW, targetH)
            }
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigIdProvider())
        historyManager.commitFullConfig(before, after, reference.elementId)
        refreshToolbar()
    }

    private fun dp(value: Int): Int {
        return Math.round(value * context.resources.displayMetrics.density)
    }
}
