//开关按键
package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Color
import android.graphics.RectF
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt
import android.widget.Button
import android.widget.TextView

import com.limelight.R
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.binding.input.advance_setting.superpage.ElementEditText
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout

/**
 * This is a digital button on screen element. It is used to get click and double click user input.
 */
class DigitalSwitchButton(attributesMap: Map<String, Any>,
                          controller: ElementController,
                          pageDeviceController: PageDeviceController,
                          context: Context) : Element(attributesMap, controller, context) {
    /**
     * Listener interface to update registered observers.
     */
    interface DigitalSwitchButtonListener {
        /**
         * onClick event will be fired on button click.
         */
        fun onClick()

        /**
         * onLongClick event will be fired on button long click.
         */
        fun onLongClick()

        /**
         * onRelease event will be fired on button unpress.
         */
        fun onRelease()
    }

    private var superConfigDatabaseHelper: SuperConfigDatabaseHelper? = null
    private var pageDeviceController: PageDeviceController? = null
    private var digitalSwitchButton: DigitalSwitchButton? = null

    private var listener: DigitalSwitchButtonListener? = null
    private val switchLatch = CrownSwitchLatch()
    private var valueSendHandler: ElementController.SendEventHandler? = null
    private var text: String?
    private var value: String?
    private var radius: Int
    private var thick: Int
    private var normalColor: Int
    private var pressedColor: Int
    private var backgroundColor: Int

    // New member variables for text color and size
    private var normalTextColor: Int
    private var pressedTextColor: Int
    private var textSizePercent: Int

    private var digitalSwitchButtonPage: SuperPageLayout? = null
    private var centralXNumberSeekbar: NumberSeekbar? = null
    private var centralYNumberSeekbar: NumberSeekbar? = null

    private val longClickRunnable = CrownLongPress(
        elementController.getHandler(),
        3000L
    ) { onLongClickCallback() }
    private val paintBorder = Paint()
    private val paintBackground = Paint()
    private val paintText = Paint()
    private val paintEdit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        this.pageDeviceController = pageDeviceController
        this.digitalSwitchButton = this

        val displayMetrics = controlDisplayMetrics()
        centralXMax = displayMetrics.widthPixels
        centralXMin = 0
        centralYMax = displayMetrics.heightPixels
        centralYMin = 0
        widthMax = displayMetrics.widthPixels / 2
        widthMin = 50
        heightMax = displayMetrics.heightPixels / 2
        heightMin = 50

        paintEdit.style = Paint.Style.STROKE
        paintEdit.strokeWidth = 3f
        paintEdit.pathEffect = DashPathEffect(floatArrayOf(10f, 16f), 0f)
        paintText.textAlign = Paint.Align.CENTER
        paintBorder.style = Paint.Style.STROKE
        paintBackground.style = Paint.Style.FILL

        text = attributesMap.get(COLUMN_STRING_ELEMENT_TEXT) as String?
        radius = (attributesMap.get(COLUMN_INT_ELEMENT_RADIUS) as Long).toInt()
        thick = (attributesMap.get(COLUMN_INT_ELEMENT_THICK) as Long).toInt()
        normalColor = (attributesMap.get(COLUMN_INT_ELEMENT_NORMAL_COLOR) as Long).toInt()
        pressedColor = (attributesMap.get(COLUMN_INT_ELEMENT_PRESSED_COLOR) as Long).toInt()
        backgroundColor = (attributesMap.get(COLUMN_INT_ELEMENT_BACKGROUND_COLOR) as Long).toInt()
        value = attributesMap.get(COLUMN_STRING_ELEMENT_VALUE) as String?

        // Load new text properties with backward compatibility
        if (attributesMap.containsKey(COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR)) {
            normalTextColor = (attributesMap.get(COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR) as Long).toInt()
        } else {
            // Default to old behavior: use border color
            normalTextColor = normalColor
        }

        if (attributesMap.containsKey(COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR)) {
            pressedTextColor = (attributesMap.get(COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR) as Long).toInt()
        } else {
            // Default to old behavior: use border color
            pressedTextColor = pressedColor
        }

        if (attributesMap.containsKey(COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT)) {
            textSizePercent = (attributesMap.get(COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT) as Long).toInt()
        } else {
            // Default based on original hardcoded logic
            textSizePercent = 25
        }

        valueSendHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_VALUE, value
        )
        listener = object : DigitalSwitchButtonListener {
            override fun onClick() {
                valueSendHandler?.sendDigitalSwitchEvent(true, false)
            }

            override fun onLongClick() {
            }

            override fun onRelease() {
                valueSendHandler?.sendDigitalSwitchEvent(false, false)
            }
        }
    }

    override fun getPressVisualProgress(): Float = resolvePressVisualProgress(if (isPressed) 0.55f else 0f)

    override fun onElementDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val pressProgress = getPressVisualProgress()

        val material = getMaterialParams()
        surfaceRenderer.drawButtonSurface(
            canvas, w, h, radius.toFloat(), thick.toFloat(), density,
            normalColor, pressedColor, backgroundColor, pressProgress, currentMaterialTheme,
            pressScale = material.pressScale,
            pressSinkDp = material.pressSinkDp,
            topHighlight = material.topHighlight,
            glowRadiusDp = material.glowRadiusDp,
            glowStrength = material.glowStrength
        )
        drawCrownButtonContent(
            canvas, w, h, density, text, value,
            textSizePercent, normalTextColor, pressedTextColor, pressProgress
        )
        if (currentMaterialTheme != CrownMaterialTheme.PLAIN_TEXT) {
            surfaceRenderer.drawSwitchIndicator(
                canvas, w, h, density, if (isInspectorPreviewDrawing) pressProgress > 0.5f else isPressed, normalColor, pressedColor
            )
        }

        val mode = drawMode()
        if (mode === ElementController.Mode.Select ||
            (mode === ElementController.Mode.Edit &&
                !elementController.isSelectedElement(this) &&
                !elementController.isInMultiSelection(this))) {
            val inset = 1.5f * density
            rect.set(inset, inset, w - inset, h - inset)
            paintEdit.color = if (mode === ElementController.Mode.Edit) 0x55FFFFFF else editColor
            val corner = radius.toFloat().coerceIn(4f * density, minOf(w, h) * 0.5f)
            canvas.drawRoundRect(rect, corner, corner, paintEdit)
        }
    }

    private fun onClickCallback() {
        // notify listenersbuttonListener.onClick();
        println("onClickCallback")
        listener!!.onClick()
        longClickRunnable.arm(isPressed &&
            elementController.getMode() === ElementController.Mode.Normal)
    }

    private fun onLongClickCallback() {
        // notify listeners
        listener!!.onLongClick()
    }

    private fun onReleaseCallback() {
        // notify listeners
        println("onReleaseCallback")
        listener!!.onRelease()

        // We may be called for a release without a prior click
        longClickRunnable.cancel()
    }

    override fun onElementTouchEvent(event: MotionEvent): Boolean {
        // get masked (not specific to a pointer) action
        val action = event.actionMasked

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                elementController.buttonVibrator()
                if (switchLatch.toggle()) {
                    isPressed = true
                    onClickCallback()
                } else {
                    isPressed = false
                    onReleaseCallback()
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                clearLatchedState()
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                return true
            }
            else -> {
            }
        }
        return true
    }

    private fun clearLatchedState() {
        longClickRunnable.cancel()
        val wasLatched = switchLatch.clear()
        isPressed = false
        if (wasLatched) {
            valueSendHandler?.sendDigitalSwitchEvent(false, true)
        }
    }

    override fun releaseLatchedInput() {
        clearLatchedState()
        invalidate()
    }

    override fun save() {
        val contentValues = CrownButtonInspector.values(this, inspectorProperties())
        contentValues.put(COLUMN_STRING_ELEMENT_VALUE, value)
        elementController.updateElement(elementId!!, contentValues)
    }

    private fun inspectorProperties(): CrownButtonInspector.ButtonProperties =
        CrownButtonInspector.ButtonProperties(
            text = text,
            radius = radius,
            thick = thick,
            normalColor = normalColor,
            pressedColor = pressedColor,
            backgroundColor = backgroundColor,
            normalTextColor = normalTextColor,
            pressedTextColor = pressedTextColor,
            textSizePercent = textSizePercent
        )

    override fun updatePage() {
        if (digitalSwitchButtonPage != null) {
            centralXNumberSeekbar!!.setValueWithNoCallBack(getElementCentralX())
            centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        }
    }

    override fun getCrownInspectorTitle(): String {
        return context.getString(R.string.layout_page_digital_switch_button_text_a96b6)
    }

    override fun getInfoPage(): SuperPageLayout {
        if (digitalSwitchButtonPage == null) {
            digitalSwitchButtonPage = LayoutInflater.from(context).inflate(R.layout.page_digital_switch_button_clean, null) as SuperPageLayout
            centralXNumberSeekbar = digitalSwitchButtonPage!!.findViewById(R.id.page_digital_switch_button_central_x)
            centralYNumberSeekbar = digitalSwitchButtonPage!!.findViewById(R.id.page_digital_switch_button_central_y)
        }

        val digitalSwitchButtonPage = digitalSwitchButtonPage!!
        val widthNumberSeekbar = digitalSwitchButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_switch_button_width)
        val heightNumberSeekbar = digitalSwitchButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_switch_button_height)
        val radiusNumberSeekbar = digitalSwitchButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_switch_button_radius)
        val textElementEditText = digitalSwitchButtonPage.findViewById<ElementEditText>(R.id.page_digital_switch_button_text)
        val valueTextView = digitalSwitchButtonPage.findViewById<TextView>(R.id.page_digital_switch_button_value)
        val thickNumberSeekbar = digitalSwitchButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_switch_button_thick)
        val layerNumberSeekbar = digitalSwitchButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_switch_button_layer)
        val normalColorElementEditText = digitalSwitchButtonPage.findViewById<ElementEditText>(R.id.page_digital_switch_button_normal_color)
        val pressedColorElementEditText = digitalSwitchButtonPage.findViewById<ElementEditText>(R.id.page_digital_switch_button_pressed_color)
        val backgroundColorElementEditText = digitalSwitchButtonPage.findViewById<ElementEditText>(R.id.page_digital_switch_button_background_color)
        // Find new views for text properties (assuming these IDs exist in the XML layout)
        val textSizeNumberSeekbar = digitalSwitchButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_switch_button_text_size)
        val normalTextColorElementEditText = digitalSwitchButtonPage.findViewById<ElementEditText>(R.id.page_digital_switch_button_normal_text_color)
        val pressedTextColorElementEditText = digitalSwitchButtonPage.findViewById<ElementEditText>(R.id.page_digital_switch_button_pressed_text_color)
        val copyButton = digitalSwitchButtonPage.findViewById<Button>(R.id.page_digital_switch_button_copy)
        val deleteButton = digitalSwitchButtonPage.findViewById<Button>(R.id.page_digital_switch_button_delete)

        textElementEditText.setTextWithNoTextChangedCallBack(text!!)
        textElementEditText.setOnTextChangedListener(object : ElementEditText.OnTextChangedListener {
            override fun textChanged(text: String) {
                setElementText(text)
                save()
            }
        })

        valueTextView.text = pageDeviceController!!.getKeyNameByValue(value)
        valueTextView.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                    val text = key.text
                    // page页设置值文本
                    (v as TextView).text = text
                    // element text 设置文本
                    textElementEditText.setText(text)
                    setElementValue(key.tag.toString())
                    save()
                }
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE, value)
            }
        })

        CrownButtonInspector.bindGeometry(
            this,
            CrownButtonInspector.GeometryBars(
                centralX = centralXNumberSeekbar!!,
                centralY = centralYNumberSeekbar!!,
                width = widthNumberSeekbar,
                height = heightNumberSeekbar,
                radius = radiusNumberSeekbar,
                layer = layerNumberSeekbar
            ),
            radius,
            CrownButtonInspector.GeometryLimits(widthMin, widthMax, heightMin, heightMax),
            setRadius = ::setElementRadius
        )

        thickNumberSeekbar.setValueWithNoCallBack(thick)
        CrownInspectorSeekbarBinder.bind(thickNumberSeekbar, { progress ->
            setElementThick(progress)
        }, { save() })

        // Setup for new text size seekbar
        textSizeNumberSeekbar.setProgressMin(10) // 10%
        textSizeNumberSeekbar.setProgressMax(150) // 150%
        textSizeNumberSeekbar.setValueWithNoCallBack(textSizePercent)
        CrownInspectorSeekbarBinder.bind(textSizeNumberSeekbar, { progress ->
            setElementTextSizePercent(progress)
        }, { save() })

        // Refactored setup for all color pickers
        CrownColorPickerBinder.bind(this, normalColorElementEditText, { this.normalColor }, this::setElementNormalColor)
        CrownColorPickerBinder.bind(this, pressedColorElementEditText, { this.pressedColor }, this::setElementPressedColor)
        CrownColorPickerBinder.bind(this, backgroundColorElementEditText, { this.backgroundColor }, this::setElementBackgroundColor)
        CrownColorPickerBinder.bind(this, normalTextColorElementEditText, { this.normalTextColor }, this::setElementNormalTextColor)
        CrownColorPickerBinder.bind(this, pressedTextColorElementEditText, { this.pressedTextColor }, this::setElementPressedTextColor)

        copyButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val contentValues = CrownButtonInspector.values(
                    this@DigitalSwitchButton,
                    inspectorProperties(),
                    centralX = Math.max(Math.min(getElementCentralX() + getElementWidth(), centralXMax), centralXMin)
                )
                contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_DIGITAL_SWITCH_BUTTON)
                contentValues.put(COLUMN_STRING_ELEMENT_VALUE, value)
                elementController.addElement(contentValues)
            }
        })

        deleteButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                elementController.toggleInfoPage(digitalSwitchButtonPage)
                elementController.deleteElement(digitalSwitchButton!!)
            }
        })

        return digitalSwitchButtonPage
    }

    protected fun setElementText(text: String?) {
        this.text = text
        invalidate()
    }

    protected fun setElementValue(value: String?) {
        this.value = value
        valueSendHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_VALUE, value
        )
    }

    fun setElementRadius(radius: Int) {
        this.radius = radius
        invalidate()
    }

    fun setElementThick(thick: Int) {
        this.thick = thick
        invalidate()
    }

    fun setElementNormalColor(normalColor: Int) {
        this.normalColor = normalColor
        invalidate()
    }

    fun setElementPressedColor(pressedColor: Int) {
        this.pressedColor = pressedColor
        invalidate()
    }

    fun setElementBackgroundColor(backgroundColor: Int) {
        this.backgroundColor = backgroundColor
        invalidate()
    }

    fun setElementNormalTextColor(normalTextColor: Int) {
        this.normalTextColor = normalTextColor
        invalidate()
    }

    fun setElementPressedTextColor(pressedTextColor: Int) {
        this.pressedTextColor = pressedTextColor
        invalidate()
    }

    fun setElementTextSizePercent(textSizePercent: Int) {
        this.textSizePercent = textSizePercent
        invalidate()
    }

    override fun getCrownStyle(): CrownElementStyle {
        return CrownElementStyle(
            normalColor = normalColor,
            pressedColor = pressedColor,
            backgroundColor = backgroundColor,
            normalTextColor = normalTextColor,
            pressedTextColor = pressedTextColor,
            radius = radius,
            thick = thick,
            textSizePercent = textSizePercent
        )
    }

    override fun applyCrownStyle(style: CrownElementStyle) {
        normalColor = style.normalColor
        pressedColor = style.pressedColor
        backgroundColor = style.backgroundColor
        style.normalTextColor?.let { normalTextColor = it }
        style.pressedTextColor?.let { pressedTextColor = it }
        style.radius?.let { radius = it }
        style.thick?.let { thick = it }
        style.textSizePercent?.let { textSizePercent = it }
        invalidate()
    }

    override fun getOverallOpacityPercent(): Int {
        val alpha = maxOf(
            android.graphics.Color.alpha(normalColor),
            android.graphics.Color.alpha(backgroundColor)
        )
        return ((alpha * 100f) / 255f).roundToInt().coerceIn(10, 100)
    }

    override fun setOverallOpacityPercent(percent: Int) {
        val factor = percent.coerceIn(10, 100) / 100f
        normalColor = CrownMaterialTheme.FROSTED_GLASS.scaleColorAlpha(normalColor, (0xFF * factor).roundToInt())
        pressedColor = CrownMaterialTheme.FROSTED_GLASS.scaleColorAlpha(pressedColor, (0xFF * factor).toInt())
        if (android.graphics.Color.alpha(backgroundColor) != 0) {
            backgroundColor = CrownMaterialTheme.FROSTED_GLASS.scaleColorAlpha(backgroundColor, (0x48 * factor).toInt())
        }
        normalTextColor = CrownMaterialTheme.FROSTED_GLASS.scaleColorAlpha(normalTextColor, (0xF2 * factor).toInt().coerceAtLeast(0x30))
        invalidate()
    }

    override fun setRoundedPreset(preset: Int) {
        val minDim = minOf(getElementWidth(), getElementHeight())
        radius = when (preset) {
            0 -> 4
            1 -> (minDim * 0.24f).toInt().coerceAtLeast(10)
            else -> minDim / 2
        }
        invalidate()
    }

    override fun supportsPrimaryKeyBinding(): Boolean = true

    override fun bindPrimaryKey(valueTag: String, label: String) {
        setElementValue(valueTag)
        setElementText(label)
        updatePage()
        save()
    }

    override fun getPrimaryKeyValue(): String? = value

    companion object {
        @JvmStatic
        fun getInitialInfo(): ContentValues {
            val contentValues = ContentValues()
            contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_DIGITAL_SWITCH_BUTTON)
            contentValues.put(COLUMN_STRING_ELEMENT_TEXT, "A")
            contentValues.put(COLUMN_STRING_ELEMENT_VALUE, "k29")
            contentValues.put(COLUMN_INT_ELEMENT_WIDTH, 100)
            contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, 100)
            contentValues.put(COLUMN_INT_ELEMENT_LAYER, 50)
            contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, 100)
            contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, 100)
            contentValues.put(COLUMN_INT_ELEMENT_RADIUS, 24)
            contentValues.put(COLUMN_INT_ELEMENT_THICK, 3)
            CrownMaterialTheme.FROSTED_GLASS.applyColorsToContentValues(contentValues)
            contentValues.put(COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT, 28)
            return contentValues
        }
    }
}
