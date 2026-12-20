package com.limelight.binding.input.advance_setting.element

internal class CrownLayerEditPolicy<T>(
    private val isInheritedBase: (T) -> Boolean
) {
    enum class DeleteAction {
        DELETE,
        HIDE_IN_LAYER
    }

    data class DeletePartition<T>(
        val toHide: List<T>,
        val toDelete: List<T>
    )

    fun isInherited(item: T): Boolean = isInheritedBase(item)

    fun canEditGeometry(item: T): Boolean = !isInheritedBase(item)

    fun canEditAppearance(item: T): Boolean = !isInheritedBase(item)

    fun canDuplicate(item: T): Boolean = !isInheritedBase(item)

    fun usesLayerBindingOverride(item: T): Boolean = isInheritedBase(item)

    fun deleteAction(item: T): DeleteAction =
        if (isInheritedBase(item)) DeleteAction.HIDE_IN_LAYER else DeleteAction.DELETE

    fun filterGeometryEditable(items: Iterable<T>): List<T> = items.filter(::canEditGeometry)

    fun filterAppearanceEditable(items: Iterable<T>): List<T> = items.filter(::canEditAppearance)

    fun partitionForDelete(items: Iterable<T>): DeletePartition<T> {
        val toHide = ArrayList<T>()
        val toDelete = ArrayList<T>()
        for (item in items) {
            if (deleteAction(item) == DeleteAction.HIDE_IN_LAYER) {
                toHide.add(item)
            } else {
                toDelete.add(item)
            }
        }
        return DeletePartition(toHide = toHide, toDelete = toDelete)
    }

    companion object {
        const val INHERITED_LOCK_HINT = "基础层继承按键请在基础层修改位置与外观"
    }
}
