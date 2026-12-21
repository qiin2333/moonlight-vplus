package com.limelight.binding.input.advance_setting.element

internal class CrownLayerEditPolicy<T>(
    private val isInheritedElement: (T) -> Boolean,
    private val isOwnedByOtherLayer: (T) -> Boolean
) {
    constructor(isInheritedElement: (T) -> Boolean) : this(isInheritedElement, { false })
    enum class DeleteAction {
        DELETE,
        HIDE_IN_LAYER,
        SKIP_OTHER_LAYER
    }

    data class DeletePartition<T>(
        val toHide: List<T>,
        val toDelete: List<T>,
        val skipped: List<T> = emptyList()
    )

    fun isInherited(item: T): Boolean = isInheritedElement(item)

    fun canEditGeometry(item: T): Boolean = !isInheritedElement(item)

    fun canEditAppearance(item: T): Boolean = !isInheritedElement(item)

    fun canDuplicate(item: T): Boolean = !isInheritedElement(item)

    fun usesLayerBindingOverride(item: T): Boolean = isInheritedElement(item)

    fun deleteAction(item: T): DeleteAction = when {
        isInheritedElement(item) -> DeleteAction.HIDE_IN_LAYER
        isOwnedByOtherLayer(item) -> DeleteAction.SKIP_OTHER_LAYER
        else -> DeleteAction.DELETE
    }

    fun filterGeometryEditable(items: Iterable<T>): List<T> = items.filter(::canEditGeometry)

    fun filterAppearanceEditable(items: Iterable<T>): List<T> = items.filter(::canEditAppearance)

    fun partitionForDelete(items: Iterable<T>): DeletePartition<T> {
        val toHide = ArrayList<T>()
        val toDelete = ArrayList<T>()
        val skipped = ArrayList<T>()
        for (item in items) {
            when (deleteAction(item)) {
                DeleteAction.HIDE_IN_LAYER -> toHide.add(item)
                DeleteAction.SKIP_OTHER_LAYER -> skipped.add(item)
                DeleteAction.DELETE -> toDelete.add(item)
            }
        }
        return DeletePartition(toHide = toHide, toDelete = toDelete, skipped = skipped)
    }
}
