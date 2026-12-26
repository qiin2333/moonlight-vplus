package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.widget.FrameLayout
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.PageDeviceController

internal class CrownElementLoader(
    private val controllerManager: ControllerManager,
    private val context: Context,
    private val elementController: ElementController,
    private val pageDeviceController: PageDeviceController,
    private val elementsLayout: FrameLayout,
    private val elementList: MutableList<Element>,
    private val editGridView: EditGridView,
    private val bottomViewAmount: Int
) {

    fun loadAll(configId: Long) {
        releaseAll()
        val groupButtonsToLink = ArrayList<GroupButton>()
        for (elementId in controllerManager.superConfigDatabaseHelper!!.queryAllElementIds(configId)) {
            val newElement = load(configId, elementId)
            if (newElement is GroupButton) groupButtonsToLink.add(newElement)
        }
        // Child IDs can reference controls created later in the same profile.
        CrownGroupChildManager.linkAll(groupButtonsToLink, elementList)
    }

    fun load(configId: Long, elementId: Long): Element {
        val attributesMap = controllerManager.superConfigDatabaseHelper!!.queryAllElementAttributes(configId, elementId)
        val type = (attributesMap.get(Element.COLUMN_INT_ELEMENT_TYPE) as Long).toInt()
        val element: Element = when (type) {
            Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON -> DigitalCommonButton(attributesMap,
                elementController,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_DIGITAL_SWITCH_BUTTON -> DigitalSwitchButton(attributesMap,
                elementController,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_DIGITAL_MOVABLE_BUTTON -> DigitalMovableButton(attributesMap,
                elementController,
                controllerManager.touchController!!,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_GROUP_BUTTON -> GroupButton(attributesMap,
                elementController,
                pageDeviceController,
                controllerManager.superPagesController!!,
                context)
            Element.ELEMENT_TYPE_DIGITAL_PAD -> DigitalPad(attributesMap,
                elementController,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_ANALOG_STICK -> AnalogStick(attributesMap,
                elementController,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_DIGITAL_STICK -> DigitalStick(attributesMap,
                elementController,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_INVISIBLE_ANALOG_STICK -> InvisibleAnalogStick(attributesMap,
                elementController,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_INVISIBLE_DIGITAL_STICK -> InvisibleDigitalStick(attributesMap,
                elementController,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_SIMPLIFY_PERFORMANCE -> SimplifyPerformance(attributesMap,
                elementController,
                context)
            Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON -> DigitalCombineButton(attributesMap,
                elementController,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_WHEEL_PAD -> WheelPad(attributesMap,
                elementController,
                pageDeviceController,
                context)
            else -> DigitalCommonButton(attributesMap,
                elementController,
                pageDeviceController,
                context)
        }
        val elementWidth = (attributesMap.get(Element.COLUMN_INT_ELEMENT_WIDTH) as Long).toInt()
        val elementHeight = (attributesMap.get(Element.COLUMN_INT_ELEMENT_HEIGHT) as Long).toInt()
        val elementCentralX = (attributesMap.get(Element.COLUMN_INT_ELEMENT_CENTRAL_X) as Long).toInt()
        val elementCentralY = (attributesMap.get(Element.COLUMN_INT_ELEMENT_CENTRAL_Y) as Long).toInt()
        val layoutParams = FrameLayout.LayoutParams(elementWidth, elementHeight)
        layoutParams.leftMargin = elementCentralX - elementWidth / 2
        layoutParams.topMargin = elementCentralY - elementHeight / 2

        insertOrdered(element, layoutParams)

        //限制element的位置范围
        element.setElementHeight(element.getElementHeight())
        element.setElementWidth(element.getElementWidth())

        return element
    }

    fun adjustLayer(element: Element) {
        val elementWidth = element.getElementWidth()
        val elementHeight = element.getElementHeight()
        val elementCentralX = element.getElementCentralX()
        val elementCentralY = element.getElementCentralY()

        elementsLayout.removeView(element)
        elementList.remove(element)

        val layoutParams = FrameLayout.LayoutParams(elementWidth, elementHeight)
        layoutParams.leftMargin = elementCentralX - elementWidth / 2
        layoutParams.topMargin = elementCentralY - elementHeight / 2

        insertOrdered(element, layoutParams)
    }

    fun detach(element: Element) {
        element.releaseLatchedInput()
        elementsLayout.removeView(element)
    }

    fun releaseAll() {
        for (element in elementList) detach(element)
        elementList.clear()
    }

    private fun drawingOrder(element: Element) = element.elementId!! + (element.layer.toLong() shl 48)

    private fun insertOrdered(element: Element, layoutParams: FrameLayout.LayoutParams) {
        // Insert after ties to keep the canvas and model in the same stable order.
        val key = drawingOrder(element)
        var low = 0
        var high = elementList.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (drawingOrder(elementList[mid]) <= key) low = mid + 1 else high = mid
        }
        val gridOffset = if (editGridView.parent === elementsLayout) 1 else 0
        elementList.add(low, element)
        elementsLayout.addView(element, low + bottomViewAmount + gridOffset, layoutParams)
    }
}
