//手柄摇杆
package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat

import com.limelight.R
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.binding.input.advance_setting.superpage.ElementEditText
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout

class AnalogStick(attributesMap: Map<String, Any>,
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

        private const val MIDDLE_PULSE_MS = 180L
        private const val MIDDLE_PULSE_DEPTH = 0.10f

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
            contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_ANALOG_STICK)
            contentValues.put(COLUMN_STRING_ELEMENT_VALUE, "LS")
            contentValues.put(COLUMN_STRING_ELEMENT_MIDDLE_VALUE, "g64")
            contentValues.put(COLUMN_INT_ELEMENT_DEAD_ZONE_RADIUS, 30)
            contentValues.put(COLUMN_INT_ELEMENT_WIDTH, 200)
            contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, 200)
            contentValues.put(COLUMN_INT_ELEMENT_LAYER, 50)
            contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, 400)
            contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, 400)
            contentValues.put(COLUMN_INT_ELEMENT_RADIUS, 100)
            contentValues.put(COLUMN_INT_ELEMENT_THICK, 3)
            contentValues.put(COLUMN_INT_ELEMENT_NORMAL_COLOR, CrownMaterialTheme.FROSTED_GLASS.defaultNormalColor)
            contentValues.put(COLUMN_INT_ELEMENT_PRESSED_COLOR, CrownMaterialTheme.FROSTED_GLASS.defaultPressedColor)
            contentValues.put(COLUMN_INT_ELEMENT_BACKGROUND_COLOR, CrownMaterialTheme.FROSTED_GLASS.defaultBackgroundColor)
            contentValues.put(COLUMN_INT_ELEMENT_MODE, 0)
            return contentValues
        }
    }

    /**
     * Listener interface to update registered observers.
     */
    interface AnalogStickListener {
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

    private var moveMode = 0 // 0: 绝对位置模式, 1: 相对移动模式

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

    private var isFirstTouch = true
    private var FirstTouchX = 0f
    private var FirstTouchY = 0f

    private var superConfigDatabaseHelper: SuperConfigDatabaseHelper? = null
    private var pageDeviceController: PageDeviceController? = null
    private var analogStick: AnalogStick? = null

    private var middleValueSendHandler: ElementController.SendEventHandler? = null
    private var valueSendHandler: ElementController.SendEventHandler? = null
    private var middleValue: String? = null
    private var value: String? = null
    private var text: String? = null
    private var radius = 0
    private var deadZoneRadius = 0 //dead zone radius
    private var thick = 0
    private var normalColor = 0
    private var pressedColor = 0
    private var backgroundColor = 0

    private var analogStickPage: SuperPageLayout? = null
    private var centralXNumberSeekbar: NumberSeekbar? = null
    private var centralYNumberSeekbar: NumberSeekbar? = null

    private val paintStick = Paint()
    private val paintBackground = Paint()
    private val paintEdit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var stick_state = AnalogStick.STICK_STATE.NO_MOVEMENT

    private var listener: AnalogStickListener? = null
    private val tapTracker = CrownStickTapTracker()
    private var middleHeld = false
    private var middlePulseStartedAt = 0L
    private var middlePressHandler: ElementController.SendEventHandler? = null
    private var axisOutputHandler: ElementController.SendEventHandler? = null

    init {
        // reset stick position
        position_stick_x = (width / 2).toFloat()
        position_stick_y = (height / 2).toFloat()

        this.pageDeviceController = pageDeviceController
        this.analogStick = this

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
        try {
            radius = (attributesMap.get(COLUMN_INT_ELEMENT_RADIUS) as Long).toInt()
            deadZoneRadius = (attributesMap.get(COLUMN_INT_ELEMENT_DEAD_ZONE_RADIUS) as Long).toInt()
            thick = (attributesMap.get(COLUMN_INT_ELEMENT_THICK) as Long).toInt()
            normalColor = (attributesMap.get(COLUMN_INT_ELEMENT_NORMAL_COLOR) as Long).toInt()
            pressedColor = (attributesMap.get(COLUMN_INT_ELEMENT_PRESSED_COLOR) as Long).toInt()
            backgroundColor = (attributesMap.get(COLUMN_INT_ELEMENT_BACKGROUND_COLOR) as Long).toInt()
            middleValue = attributesMap.get(COLUMN_STRING_ELEMENT_MIDDLE_VALUE) as String?
            value = attributesMap.get(COLUMN_STRING_ELEMENT_VALUE) as String?
            text = attributesMap.get(COLUMN_STRING_ELEMENT_TEXT) as String?
            moveMode = (attributesMap.get(COLUMN_INT_ELEMENT_MODE) as Long).toInt()
        } catch (e: Exception) {
            if (radius == 0) radius = 100
            if (deadZoneRadius == 0) deadZoneRadius = 30
            if (thick == 0) thick = 5
            if (normalColor == 0) normalColor = 0xF0888888.toInt()
            if (pressedColor == 0) pressedColor = 0xF00000FF.toInt()
            if (backgroundColor == 0) backgroundColor = 0x00FFFFFF
            if (middleValue == null) middleValue = "g64"
            if (value == null) value = "LS"
            if (moveMode == 0) moveMode = 0
            println("加载按摇杆时发生错误，已应用默认值: " + e.message)
        }
        middleValueSendHandler = controller.contextHandler(
            this, Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE, middleValue
        )
        updateStickGeometry()

        valueSendHandler = controller.getSendEventHandler(value)

        listener = object : AnalogStickListener {
            override fun onMovement(x: Float, y: Float) {
                val handler = axisOutputHandler ?: valueSendHandler ?: return
                axisOutputHandler = handler
                handler.sendEvent((x * 0x7FFE).toInt(), (y * 0x7FFE).toInt())
            }

            override fun onClick() {
                elementController.buttonVibrator()
            }

            override fun onDoubleClick() {
                val handler = middleValueSendHandler
                if (handler != null) {
                    middlePressHandler = handler
                    middleHeld = true
                    middlePulseStartedAt = SystemClock.uptimeMillis()
                    invalidate()
                    handler.sendEvent(true)
                }
                elementController.buttonVibrator()
            }

            override fun onRevoke() {
                val handler = middlePressHandler ?: return
                middlePressHandler = null
                if (middleHeld) {
                    middleHeld = false
                    invalidate()
                }
                handler.sendEvent(false)
            }
        }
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

    override fun onElementDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        val outerR = radius_complete.coerceAtLeast(10f)
        val isMoving = stick_state === AnalogStick.STICK_STATE.MOVED_IN_DEAD_ZONE ||
            stick_state === AnalogStick.STICK_STATE.MOVED_ACTIVE
        val knobX = if (isMoving) position_stick_x else cx
        val knobY = if (isMoving) position_stick_y else cy
        val activeProgress = if (isInspectorPreviewDrawing) getPressVisualProgress() else maxOf(
            getPressVisualProgress(),
            if (isMoving) 0.88f else if (isPressed) 0.55f else 0f
        )
        val showDeadZone = !isInspectorPreviewDrawing && elementController.getMode() === ElementController.Mode.Edit

        surfaceRenderer.drawStickBase(
            canvas, cx, cy, outerR, radius_dead_zone, thick.toFloat(), density,
            normalColor, pressedColor, backgroundColor, activeProgress,
            showDeadZone, knobX - cx, knobY - cy, currentMaterialTheme
        )
        val plainText = currentMaterialTheme == CrownMaterialTheme.PLAIN_TEXT
        val pulseT = if (plainText) -1f else middlePulseProgress()
        if (!plainText && pulseT >= 0f) {
            surfaceRenderer.drawStickMiddlePulse(canvas, cx, cy, outerR, density, pressedColor, pulseT)
        }
        if (!plainText && middleHeld) {
            surfaceRenderer.drawStickMiddleHeldRing(canvas, cx, cy, outerR, density, pressedColor)
        }
        val baseCapRadius = maxOf(radius_analog_stick, outerR * 0.27f)
        val capRadius = if (pulseT >= 0f) {
            baseCapRadius * (1f - MIDDLE_PULSE_DEPTH * Math.sin(pulseT * Math.PI).toFloat())
        } else {
            baseCapRadius
        }
        surfaceRenderer.drawStickCap(
            canvas, knobX, knobY, capRadius,
            thick.toFloat(), density, normalColor, pressedColor, activeProgress, currentMaterialTheme
        )
        if (plainText) {
            surfaceRenderer.drawStickPlainTextContent(
                canvas, knobX, knobY, capRadius, density,
                text?.takeIf { it.isNotEmpty() } ?: (value ?: ""), 38,
                normalColor, pressedColor,
                resolvePressVisualProgress(if (isPressed) 1f else 0f)
            )
        } else {
            val material = getMaterialParams()
            surfaceRenderer.drawStickKnobContent(
                canvas, knobX, knobY, capRadius, density,
                text?.takeIf { it.isNotEmpty() } ?: (value ?: ""), crownIconId(), crownContentMode(), 38,
                0xF2FFFFFF.toInt(), activeProgress,
                pressScale = material.pressScale,
                pressSinkDp = material.pressSinkDp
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
            canvas.drawRoundRect(rect, outerR, outerR, paintEdit)
        }
    }

    private fun middlePulseProgress(): Float {
        if (middlePulseStartedAt <= 0L) return -1f
        val t = (SystemClock.uptimeMillis() - middlePulseStartedAt) / MIDDLE_PULSE_MS.toFloat()
        if (t >= 1f) return -1f
        postInvalidateOnAnimation()
        return t
    }

    private fun updatePosition(eventTime: Long) {
        // get 100% way
        val complete = radius_complete - radius_analog_stick

        // calculate relative way
        val correlated_y = (Math.sin(Math.PI / 2 - movement_angle) * movement_radius).toFloat()
        val correlated_x = (Math.cos(Math.PI / 2 - movement_angle) * movement_radius).toFloat()

        // update positions
        position_stick_x = width * 0.5f - correlated_x
        position_stick_y = height * 0.5f - correlated_y

        // Stay active even if we're back in the deadzone because we know the user is actively
        // giving analog stick input and we don't want to snap back into the deadzone.
        // We also release the deadzone if the user keeps the stick pressed for a bit to allow
        // them to make precise movements.
        stick_state = if (stick_state === AnalogStick.STICK_STATE.MOVED_ACTIVE ||
            movement_radius > radius_dead_zone
        ) AnalogStick.STICK_STATE.MOVED_ACTIVE else AnalogStick.STICK_STATE.MOVED_IN_DEAD_ZONE

        //  trigger move event if state active
        if (stick_state === AnalogStick.STICK_STATE.MOVED_ACTIVE) {
            notifyOnMovement(-correlated_x / complete, correlated_y / complete)
        }
    }

    override fun releaseLatchedInput() {
        releaseGesture(resetTapTracker = true)
    }

    private fun releaseGesture(resetTapTracker: Boolean) {
        val axisHandler = axisOutputHandler
        axisOutputHandler = null
        isPressed = false
        isFirstTouch = true
        FirstTouchX = 0f
        FirstTouchY = 0f
        middleHeld = false
        middlePulseStartedAt = 0L
        if (resetTapTracker) tapTracker.reset()
        stick_state = STICK_STATE.NO_MOVEMENT
        listener!!.onRevoke()
        axisHandler?.sendEvent(0, 0)
        invalidate()
    }

    override fun onElementTouchEvent(event: MotionEvent): Boolean {
        if (!isPressed && event.actionMasked != MotionEvent.ACTION_DOWN) return true

        if (isFirstTouch) {
            isFirstTouch = false
            FirstTouchX = event.x
            FirstTouchY = event.y
        }

        // get absolute way for each axis
        if (moveMode == 1) {
            relative_x = event.x - FirstTouchX
            relative_y = event.y - FirstTouchY
        } else {
            relative_x = event.x - width * 0.5f
            relative_y = event.y - height * 0.5f
        }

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
                stick_state = AnalogStick.STICK_STATE.MOVED_IN_DEAD_ZONE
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

    override fun getCrownInspectorTitle(): String {
        return context.getString(R.string.layout_page_analog_stick_text_dedb8)
    }

    override fun getInfoPage(): SuperPageLayout {
        if (analogStickPage == null) {
            analogStickPage = LayoutInflater.from(context).inflate(R.layout.page_analog_stick_clean, null) as SuperPageLayout
            centralXNumberSeekbar = analogStickPage!!.findViewById(R.id.page_analog_stick_central_x)
            centralYNumberSeekbar = analogStickPage!!.findViewById(R.id.page_analog_stick_central_y)
        }

        val analogStickPage = analogStickPage!!
        val radiusNumberSeekbar = analogStickPage.findViewById<NumberSeekbar>(R.id.page_analog_stick_radius)
        val middleValueTextView = analogStickPage.findViewById<TextView>(R.id.page_analog_stick_middle_value)
        val modeRadioGroup = analogStickPage.findViewById<RadioGroup>(R.id.page_analog_stick_value)
        val moveModeSwitch = analogStickPage.findViewById<SwitchCompat>(R.id.page_analog_stick_move_mode)
        val deadZoneRadiusNumberSeekbar = analogStickPage.findViewById<NumberSeekbar>(R.id.page_analog_stick_sense)
        val thickNumberSeekbar = analogStickPage.findViewById<NumberSeekbar>(R.id.page_analog_stick_thick)
        val layerNumberSeekbar = analogStickPage.findViewById<NumberSeekbar>(R.id.page_analog_stick_layer)
        val normalColorEditText = analogStickPage.findViewById<ElementEditText>(R.id.page_analog_stick_normal_color)
        val pressedColorEditText = analogStickPage.findViewById<ElementEditText>(R.id.page_analog_stick_pressed_color)
        val backgroundColorEditText = analogStickPage.findViewById<ElementEditText>(R.id.page_analog_stick_background_color)
        val copyButton = analogStickPage.findViewById<Button>(R.id.page_analog_stick_copy)
        val deleteButton = analogStickPage.findViewById<Button>(R.id.page_analog_stick_delete)
        val textElementEditText = analogStickPage.findViewById<ElementEditText>(R.id.page_analog_stick_text)

        textElementEditText.hint = value ?: ""
        textElementEditText.setTextWithNoTextChangedCallBack(text ?: "")
        textElementEditText.setOnTextChangedListener { newText ->
            setElementText(newText)
            save()
        }

        val radioButton = modeRadioGroup.findViewWithTag<RadioButton>(value)
        radioButton.isChecked = true
        modeRadioGroup.setOnCheckedChangeListener(object : RadioGroup.OnCheckedChangeListener {
            override fun onCheckedChanged(group: RadioGroup, checkedId: Int) {
                setElementValue(group.findViewById<View>(checkedId).tag.toString())
                save()
            }
        })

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
        moveModeSwitch.isChecked = moveMode == 1
        moveModeSwitch.setOnCheckedChangeListener(object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
                moveMode = if (isChecked) 1 else 0
                save()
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

        deadZoneRadiusNumberSeekbar.setValueWithNoCallBack(deadZoneRadius)
        CrownInspectorSeekbarBinder.bind(
            deadZoneRadiusNumberSeekbar,
            { progress -> setElementDeadZoneRadius(progress) },
            { save() }
        )

        radiusNumberSeekbar.setProgressMax(if (widthMax < heightMax) widthMax / 2 else heightMax / 2)
        radiusNumberSeekbar.setProgressMin(widthMin / 2)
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
                contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_ANALOG_STICK)
                contentValues.put(COLUMN_STRING_ELEMENT_VALUE, value)
                contentValues.put(COLUMN_STRING_ELEMENT_MIDDLE_VALUE, middleValue)
                contentValues.put(COLUMN_STRING_ELEMENT_TEXT, text)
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
                contentValues.put(COLUMN_INT_ELEMENT_MODE, moveMode)
                elementController.addElement(contentValues)
            }
        })

        deleteButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                elementController.toggleInfoPage(analogStickPage)
                elementController.deleteElement(analogStick!!)
            }
        })

        return analogStickPage
    }

    override fun save() {
        val contentValues = ContentValues()
        contentValues.put(COLUMN_STRING_ELEMENT_VALUE, value)
        contentValues.put(COLUMN_STRING_ELEMENT_MIDDLE_VALUE, middleValue)
        contentValues.put(COLUMN_STRING_ELEMENT_TEXT, text)
        contentValues.put(COLUMN_INT_ELEMENT_DEAD_ZONE_RADIUS, deadZoneRadius)
        contentValues.put(COLUMN_INT_ELEMENT_WIDTH, getElementWidth())
        contentValues.put(COLUMN_INT_ELEMENT_HEIGHT, getElementHeight())
        contentValues.put(COLUMN_INT_ELEMENT_LAYER, layer)
        contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_X, getElementCentralX())
        contentValues.put(COLUMN_INT_ELEMENT_CENTRAL_Y, getElementCentralY())
        contentValues.put(COLUMN_INT_ELEMENT_RADIUS, radius)
        contentValues.put(COLUMN_INT_ELEMENT_THICK, thick)
        contentValues.put(COLUMN_INT_ELEMENT_NORMAL_COLOR, normalColor)
        contentValues.put(COLUMN_INT_ELEMENT_PRESSED_COLOR, pressedColor)
        contentValues.put(COLUMN_INT_ELEMENT_BACKGROUND_COLOR, backgroundColor)
        contentValues.put(COLUMN_INT_ELEMENT_MODE, moveMode)
        elementController.updateElement(elementId!!, contentValues)
    }

    override fun updatePage() {
        if (analogStickPage != null) {
            centralXNumberSeekbar!!.setValueWithNoCallBack(getElementCentralX())
            centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        }
    }

    fun setElementValue(value: String?) {
        this.value = value
        valueSendHandler = elementController.getSendEventHandler(value)
    }

    fun setElementText(text: String) {
        this.text = text
        invalidate()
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
        this.radius = radius
        updateStickGeometry()
        setElementWidth(this.radius * 2)
        setElementHeight(this.radius * 2)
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
        radius = minOf(newWidth, newHeight) / 2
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
        val bgAlpha = if (Color.alpha(backgroundColor) == 0) 0 else (0x48 * p / 100f).toInt().coerceIn(8, 220)
        normalColor = (normalColor and 0x00FFFFFF) or (borderAlpha shl 24)
        pressedColor = (pressedColor and 0x00FFFFFF) or (pressedAlpha shl 24)
        backgroundColor = (backgroundColor and 0x00FFFFFF) or (bgAlpha shl 24)
        invalidate()
        updatePage()
    }
}
