//隐藏式按键摇杆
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
import android.widget.Button
import android.widget.TextView

import com.limelight.R
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.binding.input.advance_setting.superpage.ElementEditText
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout


class InvisibleDigitalStick(attributesMap: Map<String, Any>,
                           controller: ElementController,
                           pageDeviceController: PageDeviceController,
                           context: Context) : Element(attributesMap, controller, context) {
    companion object {
        private const val COLUMN_INT_ELEMENT_DEAD_ZONE_RADIUS = Element.COLUMN_INT_ELEMENT_SENSE

        /**
         * outer radius size in percent of the ui element
         */
        const val SIZE_RADIUS_COMPLETE = 90
        /**
         * analog stick size in percent of the ui element
         */
        const val SIZE_RADIUS_ANALOG_STICK = 90
        /**
         * dead zone size in percent of the ui element
         */
        const val SIZE_RADIUS_DEADZONE = 90
        /**
         * time frame for a double click
         */
        const val timeoutDoubleClick = CrownStickTapTracker.DOUBLE_TAP_TIMEOUT_MS

        /**
         * touch down time until the deadzone is lifted to allow precise movements with the analog sticks
         */
        const val timeoutDeadzone = 150L

        private fun getMovementRadius(x: Float, y: Float): Double {
            return Math.sqrt((x * x + y * y).toDouble())
        }

        private fun getAngle(way_x: Float, way_y: Float): Double {
            // prevent divisions by zero for corner cases
            if (way_x == 0f) {
                return if (way_y < 0) 0.0 else Math.PI
            } else if (way_y == 0f) {
                if (way_x > 0) {
                    return Math.PI * 3 / 2
                } else if (way_x < 0) {
                    return Math.PI * 1 / 2
                }
            }
            // return correct calculated angle for each quadrant
            return if (way_x > 0) {
                if (way_y < 0) {
                    // first quadrant
                    3 * Math.PI / 2 + Math.atan((-way_y / way_x).toDouble())
                } else {
                    // second quadrant
                    Math.PI + Math.atan((way_x / way_y).toDouble())
                }
            } else {
                if (way_y > 0) {
                    // third quadrant
                    Math.PI / 2 + Math.atan((way_y / -way_x).toDouble())
                } else {
                    // fourth quadrant
                    0.0 + Math.atan((-way_x / -way_y).toDouble())
                }
            }
        }

        @JvmStatic
        fun getInitialInfo(): ContentValues {
            val contentValues = ContentValues()
            contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_INVISIBLE_DIGITAL_STICK)
            contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, "k51")
            contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, "k47")
            contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, "k29")
            contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, "k32")
            contentValues.put(COLUMN_STRING_ELEMENT_MIDDLE_VALUE, "k59")
            contentValues.put(COLUMN_INT_ELEMENT_DEAD_ZONE_RADIUS, 30)
            contentValues.put(COLUMN_INT_ELEMENT_WIDTH, 400)
            contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, 400)
            contentValues.put(COLUMN_INT_ELEMENT_LAYER, 45)
            contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, 400)
            contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, 400)
            contentValues.put(COLUMN_INT_ELEMENT_RADIUS, 100)
            contentValues.put(COLUMN_INT_ELEMENT_THICK, 3)
            contentValues.put(COLUMN_INT_ELEMENT_NORMAL_COLOR, CrownMaterialTheme.FROSTED_GLASS.defaultNormalColor)
            contentValues.put(COLUMN_INT_ELEMENT_PRESSED_COLOR, CrownMaterialTheme.FROSTED_GLASS.defaultPressedColor)
            contentValues.put(COLUMN_INT_ELEMENT_BACKGROUND_COLOR, 0x00FFFFFF)
            return contentValues
        }
    }

    /**
     * Listener interface to update registered observers.
     */
    interface InvisibleDigitalStickListener {
        /**
         * onMovement event will be fired on real analog stick movement (outside of the deadzone).
         *
         * @param x horizontal position, value from -1.0 ... 0 .. 1.0
         * @param y vertical position, value from -1.0 ... 0 .. 1.0
         */
        fun onMovement(x: Float, y: Float)

        /**
         * onClick event will be fired on click on the analog stick
         */
        fun onClick()

        /**
         * onDoubleClick event will be fired on a double click in a short time frame on the analog
         * stick.
         */
        fun onDoubleClick()

        /**
         * onRevoke event will be fired on unpress of the analog stick.
         */
        fun onRevoke()
    }

    /**
     * Movement states of the analog sick.
     */
    private enum class STICK_STATE {
        NO_MOVEMENT,
        MOVED_IN_DEAD_ZONE,
        MOVED_ACTIVE
    }

    /**
     * configuration if the analog stick should be displayed as circle or square
     */
    private val circle_stick = true // TODO: implement square sick for simulations

    /**
     * outer radius, this size will be automatically updated on resize
     */
    private var radius_complete = 0f
    /**
     * analog stick radius, this size will be automatically updated on resize
     */
    private var radius_analog_stick = 0f
    /**
     * dead zone radius, this size will be automatically updated on resize
     */
    private var radius_dead_zone = 0f

    /**
     * horizontal position in relation to the center of the element
     */
    private var relative_x = 0f
    /**
     * vertical position in relation to the center of the element
     */
    private var relative_y = 0f

    private var movement_radius = 0.0
    private var movement_angle = 0.0

    private var position_stick_x = 0f
    private var position_stick_y = 0f
    private var circleCenterX = 0f
    private var circleCenterY = 0f

    private var superConfigDatabaseHelper: SuperConfigDatabaseHelper? = null
    private var pageDeviceController: PageDeviceController? = null
    private var invisibleDigitalStick: InvisibleDigitalStick? = null

    private var middleValueSendHandler: ElementController.SendEventHandler? = null
    private var upValueSendHandler: ElementController.SendEventHandler? = null
    private var downValueSendHandler: ElementController.SendEventHandler? = null
    private var leftValueSendHandler: ElementController.SendEventHandler? = null
    private var rightValueSendHandler: ElementController.SendEventHandler? = null
    private var middleValue: String? = null
    private var upValue: String? = null
    private var downValue: String? = null
    private var leftValue: String? = null
    private var rightValue: String? = null
    private var radius = 0
    private var deadZoneRadius = 0 //dead zone radius
    private var thick = 0
    private var normalColor = 0
    private var pressedColor = 0
    private var backgroundColor = 0

    private var invisibleDigitalStickPage: SuperPageLayout? = null
    private var centralXNumberSeekbar: NumberSeekbar? = null
    private var centralYNumberSeekbar: NumberSeekbar? = null

    private val paintStick = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintBackground = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintEdit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private var stick_state = InvisibleDigitalStick.STICK_STATE.NO_MOVEMENT

    private var listener: InvisibleDigitalStickListener? = null
    private val tapTracker = CrownStickTapTracker()
    private var middlePressHandler: ElementController.SendEventHandler? = null
    private val directions = CrownStickDirections()

    init {
        // reset stick position
        circleCenterX = (width / 2).toFloat()
        circleCenterY = (height / 2).toFloat()
        position_stick_x = circleCenterX
        position_stick_y = circleCenterY

        this.pageDeviceController = pageDeviceController
        this.invisibleDigitalStick = this

        val displayMetrics = controlDisplayMetrics()
        centralXMax = displayMetrics.widthPixels
        centralXMin = 0
        centralYMax = displayMetrics.heightPixels
        centralYMin = 0
        widthMax = displayMetrics.widthPixels
        widthMin = 100
        heightMax = displayMetrics.heightPixels
        heightMin = 100

        paintBackground.style = Paint.Style.FILL
        paintStick.style = Paint.Style.STROKE
        paintEdit.style = Paint.Style.STROKE
        paintEdit.strokeWidth = 3f
        paintEdit.pathEffect = DashPathEffect(floatArrayOf(10f, 16f), 0f)

        radius = (attributesMap.get(COLUMN_INT_ELEMENT_RADIUS) as Long).toInt()
        deadZoneRadius = (attributesMap.get(COLUMN_INT_ELEMENT_DEAD_ZONE_RADIUS) as Long).toInt()
        thick = (attributesMap.get(COLUMN_INT_ELEMENT_THICK) as Long).toInt()
        normalColor = (attributesMap.get(COLUMN_INT_ELEMENT_NORMAL_COLOR) as Long).toInt()
        pressedColor = (attributesMap.get(COLUMN_INT_ELEMENT_PRESSED_COLOR) as Long).toInt()
        backgroundColor = (attributesMap.get(COLUMN_INT_ELEMENT_BACKGROUND_COLOR) as Long).toInt()
        middleValue = attributesMap.get(COLUMN_STRING_ELEMENT_MIDDLE_VALUE) as String?
        upValue = attributesMap.get(COLUMN_STRING_ELEMENT_UP_VALUE) as String?
        downValue = attributesMap.get(COLUMN_STRING_ELEMENT_DOWN_VALUE) as String?
        leftValue = attributesMap.get(COLUMN_STRING_ELEMENT_LEFT_VALUE) as String?
        rightValue = attributesMap.get(COLUMN_STRING_ELEMENT_RIGHT_VALUE) as String?
        middleValueSendHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE, middleValue
        )
        upValueSendHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_UP_VALUE, upValue
        )
        downValueSendHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue
        )
        leftValueSendHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue
        )
        rightValueSendHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue
        )

        listener = object : InvisibleDigitalStickListener {
            override fun onMovement(x: Float, y: Float) {
                directions.update(elementController, x, y, deadZoneRadius,
                    leftValueSendHandler, rightValueSendHandler,
                    downValueSendHandler, upValueSendHandler) { elementController.buttonVibrator() }
            }

            override fun onClick() {
                elementController.buttonVibrator()
            }

            override fun onDoubleClick() {
                val handler = middleValueSendHandler
                if (handler != null) {
                    middlePressHandler = handler
                    invalidate()
                    handler.sendEvent(true)
                }
                elementController.buttonVibrator()
            }

            override fun onRevoke() {
                val handler = middlePressHandler ?: return
                middlePressHandler = null
                invalidate()
                handler.sendEvent(false)
            }
        }

        updateStickGeometry()
    }

    override fun releaseLatchedInput() {
        releaseGesture(resetTapTracker = true)
    }

    private fun releaseGesture(resetTapTracker: Boolean) {
        isPressed = false
        if (resetTapTracker) tapTracker.reset()
        stick_state = STICK_STATE.NO_MOVEMENT
        listener!!.onRevoke()
        directions.reset()
        invalidate()
    }

    private fun notifyOnMovement(x: Float, y: Float) {
        // notify listeners
        listener!!.onMovement(x, y)
    }

    private fun notifyOnClick() {
        // notify listeners
        listener!!.onClick()
    }

    private fun notifyOnDoubleClick() {
        // notify listeners
        listener!!.onDoubleClick()
    }

    override fun getCrownInspectorTitle(): String {
        return context.getString(R.string.layout_page_invisible_digital_stick_text_e60ec)
    }

    override fun getInfoPage(): SuperPageLayout {
        if (invisibleDigitalStickPage == null) {
            invisibleDigitalStickPage = LayoutInflater.from(context).inflate(R.layout.page_invisible_digital_stick_clean, null) as SuperPageLayout
            centralXNumberSeekbar = invisibleDigitalStickPage!!.findViewById(R.id.page_invisible_digital_stick_central_x)
            centralYNumberSeekbar = invisibleDigitalStickPage!!.findViewById(R.id.page_invisible_digital_stick_central_y)
        }

        val invisibleDigitalStickPage = invisibleDigitalStickPage!!
        val widthNumberSeekbar = invisibleDigitalStickPage.findViewById<NumberSeekbar>(R.id.page_invisible_digital_stick_width)
        val heightNumberSeekbar = invisibleDigitalStickPage.findViewById<NumberSeekbar>(R.id.page_invisible_digital_stick_height)
        val radiusNumberSeekbar = invisibleDigitalStickPage.findViewById<NumberSeekbar>(R.id.page_invisible_digital_stick_radius)
        val middleValueTextView = invisibleDigitalStickPage.findViewById<TextView>(R.id.page_invisible_digital_stick_middle_value)
        val upValueTextView = invisibleDigitalStickPage.findViewById<TextView>(R.id.page_invisible_digital_stick_up_value)
        val downValueTextView = invisibleDigitalStickPage.findViewById<TextView>(R.id.page_invisible_digital_stick_down_value)
        val leftValueTextView = invisibleDigitalStickPage.findViewById<TextView>(R.id.page_invisible_digital_stick_left_value)
        val rightValueTextView = invisibleDigitalStickPage.findViewById<TextView>(R.id.page_invisible_digital_stick_right_value)
        val senseNumberSeekbar = invisibleDigitalStickPage.findViewById<NumberSeekbar>(R.id.page_invisible_digital_stick_sense)
        val thickNumberSeekbar = invisibleDigitalStickPage.findViewById<NumberSeekbar>(R.id.page_invisible_digital_stick_thick)
        val layerNumberSeekbar = invisibleDigitalStickPage.findViewById<NumberSeekbar>(R.id.page_invisible_digital_stick_layer)
        val normalColorEditText = invisibleDigitalStickPage.findViewById<ElementEditText>(R.id.page_invisible_digital_stick_normal_color)
        val pressedColorEditText = invisibleDigitalStickPage.findViewById<ElementEditText>(R.id.page_invisible_digital_stick_pressed_color)
        val backgroundColorEditText = invisibleDigitalStickPage.findViewById<ElementEditText>(R.id.page_invisible_digital_stick_background_color)
        val copyButton = invisibleDigitalStickPage.findViewById<Button>(R.id.page_invisible_digital_stick_copy)
        val deleteButton = invisibleDigitalStickPage.findViewById<Button>(R.id.page_invisible_digital_stick_delete)

        middleValueTextView.text = pageDeviceController!!.getKeyNameByValue(middleValue)
        middleValueTextView.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                    // page页设置值文本
                    (v as TextView).text = key.text
                    setElementMiddleValue(key.tag.toString())
                    save()
                }
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE, middleValue)
            }
        })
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
                    // page页设置值文本
                    (v as TextView).text = key.text
                    setElementDownValue(key.tag.toString())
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
        CrownInspectorSeekbarBinder.bind(
            centralXNumberSeekbar!!,
            { progress -> setElementCentralX(progress) },
            { save() }
        )

        centralYNumberSeekbar!!.setProgressMin(centralYMin)
        centralYNumberSeekbar!!.setProgressMax(centralYMax)
        centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        CrownInspectorSeekbarBinder.bind(
            centralYNumberSeekbar!!,
            { progress -> setElementCentralY(progress) },
            { save() }
        )

        widthNumberSeekbar.setProgressMax(widthMax)
        widthNumberSeekbar.setProgressMin(widthMin)
        widthNumberSeekbar.setValueWithNoCallBack(getElementWidth())
        CrownInspectorSeekbarBinder.bind(
            widthNumberSeekbar,
            { progress -> setElementWidth(progress) },
            {
                radiusNumberSeekbar.setProgressMax(Math.min(getElementWidth(), getElementHeight()) / 2)
                save()
            }
        )

        heightNumberSeekbar.setProgressMax(heightMax)
        heightNumberSeekbar.setProgressMin(heightMin)
        heightNumberSeekbar.setValueWithNoCallBack(getElementHeight())
        CrownInspectorSeekbarBinder.bind(
            heightNumberSeekbar,
            { progress -> setElementHeight(progress) },
            {
                radiusNumberSeekbar.setProgressMax(Math.min(getElementWidth(), getElementHeight()) / 2)
                save()
            }
        )

        senseNumberSeekbar.setValueWithNoCallBack(deadZoneRadius)
        CrownInspectorSeekbarBinder.bind(
            senseNumberSeekbar,
            { progress -> setElementDeadZoneRadius(progress) },
            { save() }
        )

        radiusNumberSeekbar.setProgressMax(Math.min(getElementWidth(), getElementHeight()) / 2)
        radiusNumberSeekbar.setProgressMin(10)
        radiusNumberSeekbar.setValueWithNoCallBack(radius)
        CrownInspectorSeekbarBinder.bind(
            radiusNumberSeekbar,
            { progress -> setElementRadius(progress) },
            { save() }
        )

        thickNumberSeekbar.setValueWithNoCallBack(thick)
        CrownInspectorSeekbarBinder.bind(
            thickNumberSeekbar,
            { progress -> setElementThick(progress) },
            { save() }
        )

        layerNumberSeekbar.setValueWithNoCallBack(layer)
        CrownInspectorSeekbarBinder.bind(
            layerNumberSeekbar,
            { },
            {
                setElementLayer(layerNumberSeekbar.value)
                save()
            }
        )

        CrownColorPickerBinder.bind(this, normalColorEditText, { this.normalColor }, this::setElementNormalColor)
        CrownColorPickerBinder.bind(this, pressedColorEditText, { this.pressedColor }, this::setElementPressedColor)
        CrownColorPickerBinder.bind(this, backgroundColorEditText, { this.backgroundColor }, this::setElementBackgroundColor)

        copyButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val contentValues = ContentValues()
                contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_INVISIBLE_DIGITAL_STICK)
                contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, upValue)
                contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue)
                contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue)
                contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue)
                contentValues.put(COLUMN_STRING_ELEMENT_MIDDLE_VALUE, middleValue)
                contentValues.put(COLUMN_INT_ELEMENT_DEAD_ZONE_RADIUS, deadZoneRadius)
                contentValues.put(COLUMN_INT_ELEMENT_WIDTH, getElementWidth())
                contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, getElementHeight())
                contentValues.put(COLUMN_INT_ELEMENT_LAYER, layer)
                contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, Math.max(Math.min(getElementCentralX() + getElementWidth(), centralXMax), centralXMin))
                contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, getElementCentralY())
                contentValues.put(COLUMN_INT_ELEMENT_RADIUS, radius)
                contentValues.put(COLUMN_INT_ELEMENT_THICK, thick)
                contentValues.put(COLUMN_INT_ELEMENT_NORMAL_COLOR, normalColor)
                contentValues.put(COLUMN_INT_ELEMENT_PRESSED_COLOR, pressedColor)
                contentValues.put(COLUMN_INT_ELEMENT_BACKGROUND_COLOR, backgroundColor)
                elementController.addElement(contentValues)
            }
        })

        deleteButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                elementController.toggleInfoPage(invisibleDigitalStickPage)
                elementController.deleteElement(invisibleDigitalStick!!)
            }
        })

        return invisibleDigitalStickPage
    }

    override fun save() {
        val contentValues = ContentValues()
        contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, upValue)
        contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue)
        contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue)
        contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue)
        contentValues.put(COLUMN_STRING_ELEMENT_MIDDLE_VALUE, middleValue)
        contentValues.put(COLUMN_INT_ELEMENT_DEAD_ZONE_RADIUS, deadZoneRadius)
        contentValues.put(COLUMN_INT_ELEMENT_WIDTH, getElementWidth())
        contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, getElementHeight())
        contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, getElementCentralX())
        contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, getElementCentralY())
        contentValues.put(COLUMN_INT_ELEMENT_RADIUS, radius)
        contentValues.put(COLUMN_INT_ELEMENT_THICK, thick)
        contentValues.put(COLUMN_INT_ELEMENT_LAYER, layer)
        contentValues.put(COLUMN_INT_ELEMENT_NORMAL_COLOR, normalColor)
        contentValues.put(COLUMN_INT_ELEMENT_PRESSED_COLOR, pressedColor)
        contentValues.put(COLUMN_INT_ELEMENT_BACKGROUND_COLOR, backgroundColor)
        elementController.updateElement(elementId!!, contentValues)
    }

    override fun updatePage() {
        if (invisibleDigitalStickPage != null) {
            centralXNumberSeekbar!!.setValueWithNoCallBack(getElementCentralX())
            centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        }
    }

    override fun onElementDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val outerR = radius_complete.coerceAtLeast(10f)
        if (isInspectorPreviewDrawing) {
            val progress = getPressVisualProgress()
            surfaceRenderer.drawStickBase(canvas, w * .5f, h * .5f, outerR, radius_dead_zone,
                thick.toFloat(), density, normalColor, pressedColor, backgroundColor, progress,
                false, 0f, 0f, currentMaterialTheme)
            surfaceRenderer.drawStickCap(canvas, w * .5f, h * .5f, maxOf(radius_analog_stick, outerR * .27f),
                thick.toFloat(), density, normalColor, pressedColor, progress, currentMaterialTheme)
            return
        }

        if (Color.alpha(backgroundColor) > 0) {
            paintBackground.color = backgroundColor
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, 16f * density, 16f * density, paintBackground)
        }

        val mode = elementController.getMode()
        if (mode === ElementController.Mode.Edit || mode === ElementController.Mode.Select) {
            if (mode === ElementController.Mode.Select ||
                (!elementController.isSelectedElement(this) &&
                    !elementController.isInMultiSelection(this))) {
                val inset = 1.5f * density
                rect.set(inset, inset, w - inset, h - inset)
                paintEdit.color = if (mode === ElementController.Mode.Edit) 0x55FFFFFF else editColor
                canvas.drawRoundRect(rect, 16f * density, 16f * density, paintEdit)
            }
            val cx = w * 0.5f
            val cy = h * 0.5f
            surfaceRenderer.drawStickBase(
                canvas, cx, cy, outerR, radius_dead_zone, thick.toFloat(), density,
                normalColor, pressedColor, backgroundColor, 0f,
                true, 0f, 0f, currentMaterialTheme
            )
            surfaceRenderer.drawStickCap(
                canvas, cx, cy, maxOf(radius_analog_stick, outerR * 0.27f),
                thick.toFloat(), density, normalColor, pressedColor, 0f, currentMaterialTheme
            )
        }

        if (!isPressed) return

        val isMoving = stick_state === InvisibleDigitalStick.STICK_STATE.MOVED_IN_DEAD_ZONE ||
            stick_state === InvisibleDigitalStick.STICK_STATE.MOVED_ACTIVE
        val knobX = if (isMoving) position_stick_x else circleCenterX
        val knobY = if (isMoving) position_stick_y else circleCenterY
        val activeProgress = if (isMoving) 0.88f else 0.55f
        surfaceRenderer.drawStickBase(
            canvas, circleCenterX, circleCenterY, outerR, radius_dead_zone, thick.toFloat(), density,
            normalColor, pressedColor, backgroundColor, activeProgress,
            false, knobX - circleCenterX, knobY - circleCenterY, currentMaterialTheme
        )
        surfaceRenderer.drawStickCap(
            canvas, knobX, knobY, maxOf(radius_analog_stick, outerR * 0.27f),
            thick.toFloat(), density, normalColor, pressedColor, activeProgress, currentMaterialTheme
        )
    }

    private fun updatePosition(eventTime: Long) {
        // get 100% way
        val complete = radius_complete - radius_analog_stick

        // calculate relative way
        val correlated_y = (Math.sin(Math.PI / 2 - movement_angle) * movement_radius).toFloat()
        val correlated_x = (Math.cos(Math.PI / 2 - movement_angle) * movement_radius).toFloat()

        // update positions
        position_stick_x = circleCenterX - correlated_x
        position_stick_y = circleCenterY - correlated_y

        // Stay active even if we're back in the deadzone because we know the user is actively
        // giving analog stick input and we don't want to snap back into the deadzone.
        // We also release the deadzone if the user keeps the stick pressed for a bit to allow
        // them to make precise movements.
        stick_state = if (stick_state === InvisibleDigitalStick.STICK_STATE.MOVED_ACTIVE ||
            eventTime - tapTracker.lastDownTime > timeoutDeadzone ||
            movement_radius > radius_dead_zone
        ) InvisibleDigitalStick.STICK_STATE.MOVED_ACTIVE else InvisibleDigitalStick.STICK_STATE.MOVED_IN_DEAD_ZONE

        //  trigger move event if state active
        if (stick_state === InvisibleDigitalStick.STICK_STATE.MOVED_ACTIVE) {
            notifyOnMovement(-correlated_x / complete, correlated_y / complete)
        }
    }

    override fun onElementTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            //点击后扩大view，防止摇杆显示不全
            circleCenterX = event.x
            circleCenterY = event.y
            invalidate()
        }

        // get absolute way for each axis
        relative_x = -(circleCenterX - event.x)
        relative_y = -(circleCenterY - event.y)

        // get radius and angel of movement from center
        movement_radius = getMovementRadius(relative_x, relative_y)
        movement_angle = getAngle(relative_x, relative_y)

        // pass touch event to parent if out of outer circle
        if (movement_radius > radius_complete && !isPressed) return false

        // chop radius if out of outer circle or near the edge
        if (movement_radius > radius_complete - radius_analog_stick) {
            movement_radius = (radius_complete - radius_analog_stick).toDouble()
        }

        // handle event depending on action
        when (event.actionMasked) {
            // down event (touch event)
            MotionEvent.ACTION_DOWN -> {
                val epoch = elementController.contextEpoch
                // set to dead zoned, will be corrected in update position if necessary
                stick_state = InvisibleDigitalStick.STICK_STATE.MOVED_IN_DEAD_ZONE
                // check for double click
                if (tapTracker.onDown(event.eventTime)) {
                    notifyOnDoubleClick()
                } else {
                    notifyOnClick()
                }
                // reset last click timestamp
                if (elementController.getMode() !== ElementController.Mode.Normal ||
                    elementController.contextEpoch != epoch) {
                    releaseLatchedInput()
                    return true
                }
                // set item pressed and update
                isPressed = true
            }
            // up event (revoke touch)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                releaseGesture(resetTapTracker = event.actionMasked == MotionEvent.ACTION_CANCEL)
                return true
            }
        }

        if (isPressed) {
            // when is pressed calculate new positions (will trigger movement if necessary)
            updatePosition(event.eventTime)
        }
        // refresh view
        invalidate()
        // accept the touch event
        return true
    }

    fun setElementUpValue(upValue: String?) {
        this.upValue = upValue
        upValueSendHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_UP_VALUE, upValue
        )
    }

    fun setElementDownValue(downValue: String?) {
        this.downValue = downValue
        downValueSendHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue
        )
    }

    fun setElementLeftValue(leftValue: String?) {
        this.leftValue = leftValue
        leftValueSendHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue
        )
    }

    fun setElementRightValue(rightValue: String?) {
        this.rightValue = rightValue
        rightValueSendHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue
        )
    }

    fun setElementMiddleValue(middleValue: String?) {
        this.middleValue = middleValue
        middleValueSendHandler = elementController.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE, middleValue
        )
    }

    private fun updateStickGeometry() {
        radius = radius.coerceAtLeast(1)
        radius_analog_stick = getPercent(radius.toFloat(), 20f)
        // Reserve travel beyond the cap even at the largest supported thickness.
        val maxThick = ((radius - radius_analog_stick - 1f) / 2f).toInt().coerceAtLeast(0)
        thick = thick.coerceIn(0, maxThick)
        radius_complete = radius.toFloat() - 2 * thick
        val travel = radius_complete - radius_analog_stick
        radius_dead_zone = getPercent(radius.toFloat(), deadZoneRadius.toFloat())
            .coerceIn(0f, (travel - 1f).coerceAtLeast(0f))
    }

    fun setElementRadius(radius: Int) {
        this.radius = radius.coerceAtMost(minOf(getElementWidth(), getElementHeight()) / 2)
        updateStickGeometry()
        invalidate()
    }

    fun setElementDeadZoneRadius(deadZoneRadius: Int) {
        this.deadZoneRadius = deadZoneRadius
        updateStickGeometry()
        invalidate()
    }

    fun setElementThick(thick: Int) {
        this.thick = thick
        updateStickGeometry()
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

    override fun onCornerResized(newWidth: Int, newHeight: Int) {
        radius = radius.coerceAtMost(minOf(newWidth, newHeight) / 2)
        updateStickGeometry()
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
        updateStickGeometry()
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
        val bgAlpha = if (Color.alpha(backgroundColor) == 0) 0 else (0x36 * p / 100f).toInt().coerceIn(6, 180)
        normalColor = (normalColor and 0x00FFFFFF) or (borderAlpha shl 24)
        pressedColor = (pressedColor and 0x00FFFFFF) or (pressedAlpha shl 24)
        backgroundColor = (backgroundColor and 0x00FFFFFF) or (bgAlpha shl 24)
        invalidate()
        updatePage()
    }
}
