//十字键
package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color
import android.graphics.RectF
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.TextView

import com.limelight.R
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.binding.input.advance_setting.superpage.ElementEditText
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout

class DigitalPad(attributesMap: Map<String, Any>,
                 controller: ElementController,
                 pageDeviceController: PageDeviceController,
                 context: Context) : Element(attributesMap, controller, context) {
    companion object {
        const val DIGITAL_PAD_DIRECTION_NO_DIRECTION = 0
        const val DIGITAL_PAD_DIRECTION_LEFT = 1
        const val DIGITAL_PAD_DIRECTION_UP = 2
        const val DIGITAL_PAD_DIRECTION_RIGHT = 4
        const val DIGITAL_PAD_DIRECTION_DOWN = 8
        private const val DPAD_MARGIN = 5
        private val DIRECTION_ORDER = intArrayOf(
            DIGITAL_PAD_DIRECTION_LEFT, DIGITAL_PAD_DIRECTION_RIGHT,
            DIGITAL_PAD_DIRECTION_UP, DIGITAL_PAD_DIRECTION_DOWN
        )

        @JvmStatic
        fun getInitialInfo(): ContentValues {
            val contentValues = ContentValues()
            contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_DIGITAL_PAD)
            contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, "k51")
            contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, "k47")
            contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, "k29")
            contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, "k32")
            contentValues.put(COLUMN_INT_ELEMENT_WIDTH, 300)
            contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, 300)
            contentValues.put(COLUMN_INT_ELEMENT_LAYER, 50)
            contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, 100)
            contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, 100)
            contentValues.put(COLUMN_INT_ELEMENT_THICK, 3)
            contentValues.put(COLUMN_INT_ELEMENT_NORMAL_COLOR, CrownMaterialTheme.FROSTED_GLASS.defaultNormalColor)
            contentValues.put(COLUMN_INT_ELEMENT_PRESSED_COLOR, CrownMaterialTheme.FROSTED_GLASS.defaultPressedColor)
            contentValues.put(COLUMN_INT_ELEMENT_BACKGROUND_COLOR, CrownMaterialTheme.FROSTED_GLASS.defaultBackgroundColor)
            return contentValues
        }
    }

    var direction = DIGITAL_PAD_DIRECTION_NO_DIRECTION
    private var listener: DigitalPadListener? = null

    private var superConfigDatabaseHelper: SuperConfigDatabaseHelper? = null
    private var pageDeviceController: PageDeviceController? = null
    private var digitalPad: DigitalPad? = null

    private var upValueSenderHandler: ElementController.SendEventHandler? = null
    private var downValueSenderHandler: ElementController.SendEventHandler? = null
    private var leftValueSenderHandler: ElementController.SendEventHandler? = null
    private var rightValueSenderHandler: ElementController.SendEventHandler? = null
    private var upValue: String?
    private var downValue: String?
    private var leftValue: String?
    private var rightValue: String?
    private var thick: Int
    private var normalColor: Int
    private var pressedColor: Int
    private var backgroundColor: Int

    private var digitalPadPage: SuperPageLayout? = null
    private var centralXNumberSeekbar: NumberSeekbar? = null
    private var centralYNumberSeekbar: NumberSeekbar? = null

    //加上这个防止一些无用的按键多次触发，发送大量数据，导致卡顿
    private var lastDirection = 0
    private val pressedHandlers = LinkedHashMap<Int, ElementController.SendEventHandler>()
    private var transitionGeneration = 0
    private val paintBorder = Paint()
    private val paintBackground = Paint()
    private val pathBackground = Path()
    private val paintText = Paint()
    private val paintEdit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        this.pageDeviceController = pageDeviceController
        this.digitalPad = this

        val displayMetrics = controlDisplayMetrics()
        centralXMax = displayMetrics.widthPixels
        centralXMin = 0
        centralYMax = displayMetrics.heightPixels
        centralYMin = 0
        widthMax = displayMetrics.widthPixels / 2
        widthMin = 150
        heightMax = displayMetrics.heightPixels / 2
        heightMin = 150

        paintText.textAlign = Paint.Align.CENTER
        paintBorder.style = Paint.Style.STROKE
        paintBackground.style = Paint.Style.FILL
        paintEdit.style = Paint.Style.STROKE
        paintEdit.strokeWidth = 3f
        paintEdit.pathEffect = DashPathEffect(floatArrayOf(10f, 16f), 0f)

        thick = (attributesMap.get(COLUMN_INT_ELEMENT_THICK) as Long).toInt()
        normalColor = (attributesMap.get(COLUMN_INT_ELEMENT_NORMAL_COLOR) as Long).toInt()
        pressedColor = (attributesMap.get(COLUMN_INT_ELEMENT_PRESSED_COLOR) as Long).toInt()
        backgroundColor = (attributesMap.get(COLUMN_INT_ELEMENT_BACKGROUND_COLOR) as Long).toInt()
        upValue = attributesMap.get(COLUMN_STRING_ELEMENT_UP_VALUE) as String?
        downValue = attributesMap.get(COLUMN_STRING_ELEMENT_DOWN_VALUE) as String?
        leftValue = attributesMap.get(COLUMN_STRING_ELEMENT_LEFT_VALUE) as String?
        rightValue = attributesMap.get(COLUMN_STRING_ELEMENT_RIGHT_VALUE) as String?

        upValueSenderHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_UP_VALUE, upValue
        )
        downValueSenderHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue
        )
        leftValueSenderHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue
        )
        rightValueSenderHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue
        )
        listener = object : DigitalPadListener {
            override fun onDirectionChange(direction: Int) {
                applyDirection(direction)
            }
        }
    }

    override fun onElementDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()

        surfaceRenderer.drawModernDpad(
            canvas, w, h, thick.toFloat(), density,
            if (isInspectorPreviewDrawing) {
                if (getPressVisualProgress() > 0.05f) DIGITAL_PAD_DIRECTION_UP else DIGITAL_PAD_DIRECTION_NO_DIRECTION
            } else direction,
            DIGITAL_PAD_DIRECTION_LEFT,
            DIGITAL_PAD_DIRECTION_UP,
            DIGITAL_PAD_DIRECTION_RIGHT,
            DIGITAL_PAD_DIRECTION_DOWN,
            normalColor, pressedColor, backgroundColor, currentMaterialTheme,
            pressProgress = getPressVisualProgress(), material = getMaterialParams()
        )

        val mode = drawMode()
        if (mode === ElementController.Mode.Select ||
            (mode === ElementController.Mode.Edit &&
                !elementController.isSelectedElement(this) &&
                !elementController.isInMultiSelection(this))) {
            val inset = 1.5f * density
            rect.set(inset, inset, w - inset, h - inset)
            paintEdit.color = if (mode === ElementController.Mode.Edit) 0x55FFFFFF else editColor
            canvas.drawRoundRect(rect, 18f * density, 18f * density, paintEdit)
        }
    }

    override fun releaseLatchedInput() {
        transitionGeneration++
        val releases = ArrayList<ElementController.SendEventHandler>(pressedHandlers.size)
        for (bit in DIRECTION_ORDER) {
            pressedHandlers.remove(bit)?.let { releases.add(it) }
        }
        pressedHandlers.clear()
        direction = DIGITAL_PAD_DIRECTION_NO_DIRECTION
        lastDirection = DIGITAL_PAD_DIRECTION_NO_DIRECTION
        invalidate()
        for (handler in releases) handler.sendEvent(false)
    }

    private fun handlerForDirection(bit: Int): ElementController.SendEventHandler? = when (bit) {
        DIGITAL_PAD_DIRECTION_LEFT -> leftValueSenderHandler
        DIGITAL_PAD_DIRECTION_RIGHT -> rightValueSenderHandler
        DIGITAL_PAD_DIRECTION_UP -> upValueSenderHandler
        DIGITAL_PAD_DIRECTION_DOWN -> downValueSenderHandler
        else -> null
    }

    private fun applyDirection(next: Int) {
        val changed = lastDirection xor next
        if (changed == 0) return
        transitionGeneration++
        val token = transitionGeneration
        val epoch = elementController.contextEpoch
        for (bit in DIRECTION_ORDER) {
            if (changed and bit == 0) continue
            // A reentrant release or layer switch ends the remaining transitions.
            if (token != transitionGeneration || epoch != elementController.contextEpoch) return
            if (next and bit != 0) {
                lastDirection = lastDirection or bit
                val handler = handlerForDirection(bit)
                if (handler != null) pressedHandlers[bit] = handler
                handler?.sendEvent(true)
            } else {
                val handler = pressedHandlers.remove(bit)
                lastDirection = lastDirection and bit.inv()
                handler?.sendEvent(false)
            }
        }
    }

    private fun newDirectionCallback(direction: Int) {
        // notify listeners
        listener!!.onDirectionChange(direction)
    }

    interface DigitalPadListener {
        fun onDirectionChange(direction: Int)
    }

    override fun getCrownInspectorTitle(): String {
        return context.getString(R.string.layout_page_digital_pad_text_3c1b5)
    }

    override fun getInfoPage(): SuperPageLayout {
        if (digitalPadPage == null) {
            digitalPadPage = LayoutInflater.from(context).inflate(R.layout.page_digital_pad_clean, null) as SuperPageLayout
            centralXNumberSeekbar = digitalPadPage!!.findViewById(R.id.page_digital_pad_central_x)
            centralYNumberSeekbar = digitalPadPage!!.findViewById(R.id.page_digital_pad_central_y)
        }

        val digitalPadPage = digitalPadPage!!
        val widthNumberSeekbar = digitalPadPage.findViewById<NumberSeekbar>(R.id.page_digital_pad_width)
        val heightNumberSeekbar = digitalPadPage.findViewById<NumberSeekbar>(R.id.page_digital_pad_height)
        val upValueTextView = digitalPadPage.findViewById<TextView>(R.id.page_digital_pad_up_value)
        val downValueTextView = digitalPadPage.findViewById<TextView>(R.id.page_digital_pad_down_value)
        val leftValueTextView = digitalPadPage.findViewById<TextView>(R.id.page_digital_pad_left_value)
        val rightValueTextView = digitalPadPage.findViewById<TextView>(R.id.page_digital_pad_right_value)
        val thickNumberSeekbar = digitalPadPage.findViewById<NumberSeekbar>(R.id.page_digital_pad_thick)
        val layerNumberSeekbar = digitalPadPage.findViewById<NumberSeekbar>(R.id.page_digital_pad_layer)
        val normalColorElementEditText = digitalPadPage.findViewById<ElementEditText>(R.id.page_digital_pad_normal_color)
        val pressedColorElementEditText = digitalPadPage.findViewById<ElementEditText>(R.id.page_digital_pad_pressed_color)
        val backgroundColorElementEditText = digitalPadPage.findViewById<ElementEditText>(R.id.page_digital_pad_background_color)
        val copyButton = digitalPadPage.findViewById<Button>(R.id.page_digital_pad_copy)
        val deleteButton = digitalPadPage.findViewById<Button>(R.id.page_digital_pad_delete)

        upValueTextView.text = pageDeviceController!!.getKeyNameByValue(upValue)
        upValueTextView.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                    // page页设置值文本
                    (v as TextView).text = key.text
                    setElementUpValue(key.tag.toString())
                    save()
                }
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE, upValue)
            }
        })

        downValueTextView.text = pageDeviceController!!.getKeyNameByValue(downValue)
        downValueTextView.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                    setElementDownValue(key.tag.toString())
                    // page页设置值文本
                    (v as TextView).text = key.text
                    save()
                }
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE, downValue)
            }
        })

        leftValueTextView.text = pageDeviceController!!.getKeyNameByValue(leftValue)
        leftValueTextView.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                    setElementLeftValue(key.tag.toString())
                    // page页设置值文本
                    (v as TextView).text = key.text
                    save()
                }
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE, leftValue)
            }
        })

        rightValueTextView.text = pageDeviceController!!.getKeyNameByValue(rightValue)
        rightValueTextView.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                    setElementRightValue(key.tag.toString())
                    // page页设置值文本
                    (v as TextView).text = key.text
                    save()
                }
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE, rightValue)
            }
        })

        centralXNumberSeekbar!!.setProgressMin(centralXMin)
        centralXNumberSeekbar!!.setProgressMax(centralXMax)
        centralXNumberSeekbar!!.setValueWithNoCallBack(getElementCentralX())
        CrownInspectorSeekbarBinder.bind(centralXNumberSeekbar!!, { progress ->
            setElementCentralX(progress)
        }, { save() })
        centralYNumberSeekbar!!.setProgressMin(centralYMin)
        centralYNumberSeekbar!!.setProgressMax(centralYMax)
        centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        CrownInspectorSeekbarBinder.bind(centralYNumberSeekbar!!, { progress ->
            setElementCentralY(progress)
        }, { save() })

        widthNumberSeekbar.setProgressMax(widthMax)
        widthNumberSeekbar.setProgressMin(widthMin)
        widthNumberSeekbar.setValueWithNoCallBack(getElementWidth())
        CrownInspectorSeekbarBinder.bind(widthNumberSeekbar, { progress ->
            setElementWidth(progress)
        }, { save() })

        heightNumberSeekbar.setProgressMax(heightMax)
        heightNumberSeekbar.setProgressMin(heightMin)
        heightNumberSeekbar.setValueWithNoCallBack(getElementHeight())
        CrownInspectorSeekbarBinder.bind(heightNumberSeekbar, { progress ->
            setElementHeight(progress)
        }, { save() })

        thickNumberSeekbar.setValueWithNoCallBack(thick)
        CrownInspectorSeekbarBinder.bind(thickNumberSeekbar, { progress ->
            setElementThick(progress)
        }, { save() })

        layerNumberSeekbar.setValueWithNoCallBack(layer)
        CrownInspectorSeekbarBinder.bind(layerNumberSeekbar, { }, {
            setElementLayer(layerNumberSeekbar.value)
            save()
        })

        CrownColorPickerBinder.bind(this, normalColorElementEditText, { this.normalColor }, this::setElementNormalColor)
        CrownColorPickerBinder.bind(this, pressedColorElementEditText, { this.pressedColor }, this::setElementPressedColor)
        CrownColorPickerBinder.bind(this, backgroundColorElementEditText, { this.backgroundColor }, this::setElementBackgroundColor)

        copyButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val contentValues = ContentValues()
                contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_DIGITAL_PAD)
                contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, upValue)
                contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue)
                contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue)
                contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue)
                contentValues.put(COLUMN_INT_ELEMENT_WIDTH, getElementWidth())
                contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, getElementHeight())
                contentValues.put(COLUMN_INT_ELEMENT_LAYER, layer)
                contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, Math.max(Math.min(getElementCentralX() + getElementWidth(), centralXMax), centralXMin))
                contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, getElementCentralY())
                contentValues.put(COLUMN_INT_ELEMENT_THICK, thick)
                contentValues.put(COLUMN_INT_ELEMENT_NORMAL_COLOR, normalColor)
                contentValues.put(COLUMN_INT_ELEMENT_PRESSED_COLOR, pressedColor)
                contentValues.put(COLUMN_INT_ELEMENT_BACKGROUND_COLOR, backgroundColor)
                elementController.addElement(contentValues)
            }
        })

        deleteButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                elementController.toggleInfoPage(digitalPadPage)
                elementController.deleteElement(digitalPad!!)
            }
        })

        return digitalPadPage
    }

    override fun save() {
        val contentValues = ContentValues()
        contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, upValue)
        contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue)
        contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue)
        contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue)
        contentValues.put(COLUMN_INT_ELEMENT_WIDTH, getElementWidth())
        contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, getElementHeight())
        contentValues.put(COLUMN_INT_ELEMENT_LAYER, layer)
        contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, getElementCentralX())
        contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, getElementCentralY())
        contentValues.put(COLUMN_INT_ELEMENT_THICK, thick)
        contentValues.put(COLUMN_INT_ELEMENT_NORMAL_COLOR, normalColor)
        contentValues.put(COLUMN_INT_ELEMENT_PRESSED_COLOR, pressedColor)
        contentValues.put(COLUMN_INT_ELEMENT_BACKGROUND_COLOR, backgroundColor)
        elementController.updateElement(elementId!!, contentValues)
    }

    override fun updatePage() {
        if (digitalPadPage != null) {
            centralXNumberSeekbar!!.setValueWithNoCallBack(getElementCentralX())
            centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        }
    }

    fun setElementUpValue(upValue: String?) {
        this.upValue = upValue
        upValueSenderHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_UP_VALUE, upValue
        )
    }

    fun setElementDownValue(downValue: String?) {
        this.downValue = downValue
        downValueSenderHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue
        )
    }

    fun setElementLeftValue(leftValue: String?) {
        this.leftValue = leftValue
        leftValueSenderHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue
        )
    }

    fun setElementRightValue(rightValue: String?) {
        this.rightValue = rightValue
        rightValueSenderHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue
        )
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

    override fun getCrownStyle(): CrownElementStyle {
        return CrownElementStyle(
            normalColor = normalColor,
            pressedColor = pressedColor,
            backgroundColor = backgroundColor,
            normalTextColor = null,
            pressedTextColor = null,
            radius = null,
            thick = thick,
            textSizePercent = null
        )
    }

    override fun applyCrownStyle(style: CrownElementStyle) {
        normalColor = style.normalColor
        pressedColor = style.pressedColor
        backgroundColor = style.backgroundColor
        style.thick?.let { thick = it }
        invalidate()
        updatePage()
    }

    override fun getOverallOpacityPercent(): Int {
        return ((Color.alpha(normalColor) * 100 + 127) / 255).coerceIn(10, 100)
    }

    override fun setOverallOpacityPercent(percent: Int) {
        val p = percent.coerceIn(10, 100)
        val borderAlpha = (p * 255f / 100f).toInt().coerceIn(25, 255)
        val pressedAlpha = maxOf(borderAlpha, (borderAlpha * 1.15f).toInt().coerceAtMost(255))
        val bgAlpha = if (Color.alpha(backgroundColor) == 0) 0 else (0x48 * p / 100f).toInt().coerceIn(8, 220)
        normalColor = (normalColor and 0x00FFFFFF) or (borderAlpha shl 24)
        pressedColor = (pressedColor and 0x00FFFFFF) or (pressedAlpha shl 24)
        backgroundColor = (backgroundColor and 0x00FFFFFF) or (bgAlpha shl 24)
        invalidate()
        updatePage()
    }

    override fun onElementTouchEvent(event: MotionEvent): Boolean {
        // get masked (not specific to a pointer) action
        when (event.actionMasked) {
            // ACTION_DOWN 在 Java 源实现中不带 break，落入 ACTION_MOVE 逻辑，这里保持等价行为
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    elementController.buttonVibrator()
                }
                var next = 0
                if (event.x < getPercent(width.toFloat(), 33f)) {
                    next = next or DIGITAL_PAD_DIRECTION_LEFT
                }
                if (event.x > getPercent(width.toFloat(), 66f)) {
                    next = next or DIGITAL_PAD_DIRECTION_RIGHT
                }
                if (event.y > getPercent(height.toFloat(), 66f)) {
                    next = next or DIGITAL_PAD_DIRECTION_DOWN
                }
                if (event.y < getPercent(height.toFloat(), 33f)) {
                    next = next or DIGITAL_PAD_DIRECTION_UP
                }
                direction = next
                newDirectionCallback(next)
                invalidate()

                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                direction = DIGITAL_PAD_DIRECTION_NO_DIRECTION
                newDirectionCallback(DIGITAL_PAD_DIRECTION_NO_DIRECTION)
                invalidate()

                return true
            }
            else -> {
            }
        }

        return true
    }
}
