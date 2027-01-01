//组按键子元素管理辅助
package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.Toast

import com.limelight.R
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import com.limelight.binding.input.advance_setting.superpage.SuperPagesController

import java.util.ArrayList
import java.util.HashMap

/**
 * 从 GroupButton 抽离的子元素管理逻辑：子元素链接/ID 解析、值字符串维护、
 * 选择模式弹窗流程与删除组按键确认流程。
 * 不持有 GroupButton 私有字段，所有可变状态通过参数与回调传回调用方。
 */
internal object CrownGroupChildManager {

    /**
     * 加载配置时统一链接所有组：只构造并清理一次关系图，再分发给各分组。
     */
    fun linkAll(groups: List<GroupButton>, allElements: List<Element>) {
        if (groups.isEmpty()) return
        val elementMap = buildElementMap(allElements)
        val rawRelations = LinkedHashMap<Long, List<Long>>()
        for (group in groups) {
            val id = group.elementId ?: continue
            rawRelations[id] = CrownGroupGraph.parseChildIds(group.rawConfiguredChildValue())
        }
        val sanitized = CrownGroupGraph.sanitizeRelationships(rawRelations, elementMap.keys)
        for (group in groups) {
            val id = group.elementId ?: continue
            group.applyLinkedChildIds(sanitized[id].orEmpty(), elementMap)
        }
    }

    /**
     * 单组链接入口（例如新增分组后）：忽略 "-1"、非法/不存在 ID、自身引用、
     * 重复 ID 以及会形成环的子项，并回写清理后的 value。
     */
    fun linkChildElements(groupButton: GroupButton, allElements: List<Element>) {
        val elementMap = buildElementMap(allElements)
        val rawRelations = LinkedHashMap<Long, List<Long>>()
        for (element in allElements) {
            if (element is GroupButton) {
                val id = element.elementId ?: continue
                rawRelations[id] = CrownGroupGraph.parseChildIds(element.rawConfiguredChildValue())
            }
        }
        val parentId = groupButton.elementId
        if (parentId != null) {
            rawRelations[parentId] = CrownGroupGraph.parseChildIds(groupButton.rawConfiguredChildValue())
        }
        val sanitized = CrownGroupGraph.sanitizeRelationships(rawRelations, elementMap.keys)
        val childIds = if (parentId != null) sanitized[parentId].orEmpty() else emptyList()
        groupButton.applyLinkedChildIds(childIds, elementMap)
    }

    private fun buildElementMap(allElements: List<Element>): HashMap<Long, Element> {
        val elementMap = HashMap<Long, Element>()
        for (element in allElements) {
            val id = element.elementId ?: continue
            elementMap[id] = element
        }
        return elementMap
    }

    /**
     * 添加子元素；仅当列表中不存在该元素（含相同 elementId）时加入并触发 onChanged。
     */
    fun addChildElement(
        childElementList: MutableList<Element>,
        newElement: Element,
        onChanged: () -> Unit
    ) {
        val newId = newElement.elementId
        val duplicate = childElementList.any { existing ->
            existing === newElement ||
                (newId != null && existing.elementId == newId)
        }
        if (!duplicate) {
            childElementList.add(newElement)
            onChanged()
        }
    }

    /**
     * 移除子元素；仅当实际移除成功时触发 onChanged。
     */
    fun deleteChildElement(
        childElementList: MutableList<Element>,
        deleteElement: Element,
        onChanged: () -> Unit
    ) {
        if (childElementList.remove(deleteElement)) {
            onChanged()
        }
    }

    /**
     * 删除指定元素的所有引用（用于元素删除后清理存活组），返回是否发生移除。
     */
    fun removeChildReference(
        childElementList: MutableList<Element>,
        element: Element
    ): Boolean = childElementList.removeAll { it === element }

    /**
     * 生成与原实现完全一致的 value 字符串："-1,id1,id2,..."。
     */
    fun buildChildValueString(childElementList: List<Element>): String {
        val newValue = StringBuilder("-1")
        for (element in childElementList) {
            newValue.append(",").append(element.elementId)
        }
        return newValue.toString()
    }

    /**
     * 同步所有子元素的可见性。
     */
    fun setElementChildVisibility(childElementList: List<Element>, childVisibility: Int) {
        for (element in childElementList) {
            element.setGroupHidden(childVisibility != View.VISIBLE)
        }
    }

    /**
     * 获取当前子元素 ID 列表。
     */
    fun getChildIds(childElementList: List<Element>): List<Long> {
        val childIds = ArrayList<Long>()
        for (child in childElementList) {
            childIds.add(child.elementId!!)
        }
        return childIds
    }

    /**
     * 将子元素选择按钮绑定到选择模式流程：
     * 进入 Select 模式、点击元素切换归属、打开空白页并在返回时恢复 Edit 模式并保存。
     */
    fun bindChildSelectButton(
        selectChildButton: View,
        context: Context,
        elementController: ElementController,
        superPagesController: SuperPagesController,
        groupButton: GroupButton,
        childElementList: MutableList<Element>,
        onSelectModeChanged: (Boolean) -> Unit,
        onChanged: () -> Unit,
        onSave: () -> Unit
    ) {
        selectChildButton.setOnClickListener {
            startChildSelection(
                context,
                elementController,
                superPagesController,
                groupButton,
                childElementList,
                onSelectModeChanged,
                onChanged,
                onSave
            )
        }
    }

    private fun buildLiveAdjacency(
        elementController: ElementController,
        groupButton: GroupButton,
        childElementList: List<Element>
    ): Map<Long, List<Long>> {
        val adjacency = HashMap<Long, List<Long>>()
        for (element in elementController.elements) {
            if (element is GroupButton) {
                val id = element.elementId ?: continue
                adjacency[id] = if (element === groupButton) {
                    childElementList.mapNotNull { it.elementId }
                } else {
                    element.getChildIds()
                }
            }
        }
        return adjacency
    }

    /**
     * 执行原 GroupButton 选择子元素按钮点击逻辑，保证调用顺序与行为不变；
     * 新增关联前以真实 elementList 为有效 ID 集，校验自引用、重复、无效 ID 与间接环。
     */
    fun startChildSelection(
        context: Context,
        elementController: ElementController,
        superPagesController: SuperPagesController,
        groupButton: GroupButton,
        childElementList: MutableList<Element>,
        onSelectModeChanged: (Boolean) -> Unit,
        onChanged: () -> Unit,
        onSave: () -> Unit
    ) {
        elementController.changeMode(ElementController.Mode.Select)
        onSelectModeChanged(true)
        val elementSelectedCallBack = Element.ElementSelectedCallBack { element ->
            // 如果点击的元素已经是子元素，则将其移除
            if (childElementList.contains(element)) {
                deleteChildElement(childElementList, element, onChanged)
                element.setEditColor(Element.EDIT_COLOR_SELECT)
            } else {
                val adjacency = buildLiveAdjacency(elementController, groupButton, childElementList)
                val validIds = elementController.elements.mapNotNull { it.elementId }.toSet()
                val parentId = groupButton.elementId
                val childId = element.elementId
                val result = when {
                    element === groupButton -> CrownGroupGraph.AddChildResult.SELF_REFERENCE
                    parentId == null || childId == null -> CrownGroupGraph.AddChildResult.INVALID_ID
                    else -> CrownGroupGraph.validateAddChild(adjacency, parentId, childId, validIds)
                }
                when (result) {
                    CrownGroupGraph.AddChildResult.OK -> {
                        addChildElement(childElementList, element, onChanged)
                        element.setEditColor(Element.EDIT_COLOR_SELECTED)
                    }
                    CrownGroupGraph.AddChildResult.SELF_REFERENCE -> Toast.makeText(
                        context, R.string.group_button_cannot_add_self, Toast.LENGTH_SHORT
                    ).show()
                    CrownGroupGraph.AddChildResult.CYCLE -> Toast.makeText(
                        context, R.string.crown_group_cannot_add_cycle, Toast.LENGTH_SHORT
                    ).show()
                    CrownGroupGraph.AddChildResult.DUPLICATE -> Toast.makeText(
                        context, R.string.crown_group_cannot_add_duplicate, Toast.LENGTH_SHORT
                    ).show()
                    CrownGroupGraph.AddChildResult.INVALID_ID -> Toast.makeText(
                        context, R.string.crown_group_cannot_add_invalid, Toast.LENGTH_SHORT
                    ).show()
                }
            }
            element.invalidate()
        }
        for (element in childElementList) element.setEditColor(Element.EDIT_COLOR_SELECTED)
        for (element in elementController.elements)
            element.setElementSelectedCallBack(elementSelectedCallBack)

        val pageNull = superPagesController.pageNull
        superPagesController.openNewPage(pageNull)
        pageNull.setPageReturnListener(object : SuperPageLayout.ReturnListener {
            override fun returnCallBack() {
                // 恢复 pageNull 默认返回行为，再沿既有 lastPage 返回分组页，
                // 避免 openNewPage 覆盖分组页的 lastPage（轮盘返回路径依赖它）。
                elementController.open()
                superPagesController.returnToPreviousPage(pageNull)
                elementController.changeMode(ElementController.Mode.Edit)
                onSelectModeChanged(false)
                onSave()
            }
        })
    }

    /**
     * 绑定删除按钮：输入 DELETE 后交由主控删除该组与直接子项。
     */
    fun bindDeleteButton(
        deleteButton: Button,
        elementController: ElementController,
        groupButton: GroupButton,
        deleteEditText: EditText
    ) {
        deleteButton.setOnClickListener {
            deleteGroupWithChildren(elementController, groupButton, deleteEditText)
        }
    }

    /**
     * 保留原 DELETE 确认流程；确认后只调用主控 ElementController.deleteGroupWithChildren，
     * 由主控完成该组与直接子项删除、单次历史记录及存活组解绑。
     */
    fun deleteGroupWithChildren(
        elementController: ElementController,
        groupButton: GroupButton,
        deleteEditText: EditText
    ) {
        if (deleteEditText.text.toString() == "DELETE") {
            elementController.deleteGroupWithChildren(groupButton)
        }
    }
}
