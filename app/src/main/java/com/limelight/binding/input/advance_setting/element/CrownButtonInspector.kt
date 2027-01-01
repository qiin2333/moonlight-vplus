package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar

/**
 * Shared geometry seekbar binding and common persistence fields for the four
 * digital button inspector panels. Keeps per-control unique fields, callback
 * timing and limits at the call sites.
 */
internal object CrownButtonInspector {

    class GeometryBars(
        val centralX: NumberSeekbar,
        val centralY: NumberSeekbar,
        val width: NumberSeekbar,
        val height: NumberSeekbar,
        val radius: NumberSeekbar,
        val layer: NumberSeekbar
    )

    class GeometryLimits(
        val widthMin: Int,
        val widthMax: Int,
        val heightMin: Int,
        val heightMax: Int
    )

    class ButtonProperties(
        val text: String?,
        val radius: Int,
        val thick: Int,
        val normalColor: Int,
        val pressedColor: Int,
        val backgroundColor: Int,
        val normalTextColor: Int,
        val pressedTextColor: Int,
        val textSizePercent: Int
    )

    fun bindGeometry(
        element: Element,
        bars: GeometryBars,
        initialRadius: Int,
        limits: GeometryLimits,
        setRadius: (Int) -> Unit
    ) {
        bars.centralX.setProgressMin(element.centralXMin)
        bars.centralX.setProgressMax(element.centralXMax)
        CrownInspectorSeekbarBinder.bind(
            bars.centralX,
            element.getElementCentralX(),
            element::setElementCentralX,
            element::save
        )

        bars.centralY.setProgressMin(element.centralYMin)
        bars.centralY.setProgressMax(element.centralYMax)
        CrownInspectorSeekbarBinder.bind(
            bars.centralY,
            element.getElementCentralY(),
            element::setElementCentralY,
            element::save
        )

        val saveWithRadiusLimit: () -> Unit = {
            bars.radius.setProgressMax(Math.min(element.getElementWidth(), element.getElementHeight()) / 2)
            element.save()
        }

        bars.width.setProgressMax(limits.widthMax)
        bars.width.setProgressMin(limits.widthMin)
        CrownInspectorSeekbarBinder.bind(
            bars.width,
            element.getElementWidth(),
            element::setElementWidth,
            saveWithRadiusLimit
        )

        bars.height.setProgressMax(limits.heightMax)
        bars.height.setProgressMin(limits.heightMin)
        CrownInspectorSeekbarBinder.bind(
            bars.height,
            element.getElementHeight(),
            element::setElementHeight,
            saveWithRadiusLimit
        )

        bars.radius.setProgressMax(Math.min(element.getElementWidth(), element.getElementHeight()) / 2)
        CrownInspectorSeekbarBinder.bind(
            bars.radius,
            initialRadius,
            setRadius,
            element::save
        )

        CrownInspectorSeekbarBinder.bind(
            bars.layer,
            element.layer,
            { },
            {
                element.setElementLayer(bars.layer.value)
                element.save()
            }
        )
    }

    fun values(
        element: Element,
        properties: ButtonProperties,
        centralX: Int? = null
    ): ContentValues {
        val contentValues = ContentValues()
        contentValues.put(Element.COLUMN_STRING_ELEMENT_TEXT, properties.text)
        contentValues.put(Element.COLUMN_INT_ELEMENT_WIDTH, element.getElementWidth())
        contentValues.put(Element.COLUMN_INT_ELEMENT_HEIGHT, element.getElementHeight())
        contentValues.put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, centralX ?: element.getElementCentralX())
        contentValues.put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, element.getElementCentralY())
        contentValues.put(Element.COLUMN_INT_ELEMENT_RADIUS, properties.radius)
        contentValues.put(Element.COLUMN_INT_ELEMENT_THICK, properties.thick)
        contentValues.put(Element.COLUMN_INT_ELEMENT_LAYER, element.layer)
        contentValues.put(Element.COLUMN_INT_ELEMENT_NORMAL_COLOR, properties.normalColor)
        contentValues.put(Element.COLUMN_INT_ELEMENT_PRESSED_COLOR, properties.pressedColor)
        contentValues.put(Element.COLUMN_INT_ELEMENT_BACKGROUND_COLOR, properties.backgroundColor)
        contentValues.put(Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR, properties.normalTextColor)
        contentValues.put(Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR, properties.pressedTextColor)
        contentValues.put(Element.COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT, properties.textSizePercent)
        return contentValues
    }
}
