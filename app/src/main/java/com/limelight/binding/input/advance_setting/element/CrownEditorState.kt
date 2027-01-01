package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues

internal class CrownEditorState {
    var selectedElement: Element? = null
    val multiSelection = LinkedHashSet<Element>()
    var multiSelectMode = false
    var armedStyle: CrownElementStyle? = null
    var tapToBindMode = false
    var lastTapElement: Element? = null
    var lastTapTimeMs = 0L
    var hazardHapticElement: Element? = null
    var multiDragStartCenters: Map<Element, Pair<Int, Int>> = emptyMap()
    var multiDragBeforeSnapshot: List<ContentValues>? = null

    fun resetTools() {
        multiSelectMode = false
        multiSelection.clear()
        armedStyle = null
        tapToBindMode = false
    }

    fun resetForReload() {
        selectedElement = null
        multiSelection.clear()
        lastTapElement = null
        lastTapTimeMs = 0L
        hazardHapticElement = null
        multiDragStartCenters = emptyMap()
        multiDragBeforeSnapshot = null
    }

    fun restoreSelection(elements: List<Element>, selectedIds: Set<Long>) {
        multiSelection.clear()
        if (!multiSelectMode) return
        for (element in elements) {
            val id = element.elementId
            if (id != null && selectedIds.contains(id)) {
                multiSelection.add(element)
            }
        }
    }

    fun applyMode(elements: List<Element>, mode: ElementController.Mode) {
        val editColor = when (mode) {
            ElementController.Mode.Edit -> Element.EDIT_COLOR_EDIT
            ElementController.Mode.Select -> Element.EDIT_COLOR_SELECT
            ElementController.Mode.Normal -> null
        }
        for (element in elements) {
            element.onModeChanged(mode)
            if (editColor != null) {
                element.setEditColor(editColor)
            }
            element.invalidate()
        }
    }
}
