//按键摇杆
package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView

import com.limelight.Game
import com.limelight.R
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.binding.input.advance_setting.superpage.ElementEditText
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout

class DigitalStick(attributesMap: Map<String, Any>,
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
        const val timeoutDoubleClick = 350L

        /**
         * touch down time until the deadzone is lifted to allow precise movements with the analog sticks
         */
        const val timeoutDeadzone = 150L

        private const val MIDDLE_PULSE_MS = 180L
        private const val MIDDLE_PULSE_DEPTH = 0.10f

        @JvmStatic
        fun getInitialInfo(): ContentValues {
            val contentValues = ContentValues()
            contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_DIGITAL_STICK)
            contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, "k51")
            contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, "k47")
            contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, "k29")
            contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, "k32")
            contentValues.put(COLUMN_STRING_ELEMENT_MIDDLE_VALUE, "k59")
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
            return contentValues
        }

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
    }

    /**
     * Listener interface to update registered observers.
     */
    interface DigitalStickListener {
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
     * Click type states.
     */
    private enum class CLICK_STATE {
        SINGLE,
        DOUBLE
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

    private var superConfigDatabaseHelper: SuperConfigDatabaseHelper? = null
    private var pageDeviceController: PageDeviceController? = null
    private var digitalStick: DigitalStick? = null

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
    private var text: String? = null
    private var radius = 0
    private var deadZoneRadius = 0 //dead zone radius
    private var thick = 0
    private var normalColor = 0
    private var pressedColor = 0
    private var backgroundColor = 0

    private var digitalStickPage: SuperPageLayout? = null
    private var centralXNumberSeekbar: NumberSeekbar? = null
    private var centralYNumberSeekbar: NumberSeekbar? = null

    private val paintStick = Paint()
    private val paintBackground = Paint()
    private val paintEdit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var stick_state = DigitalStick.STICK_STATE.NO_MOVEMENT
    private var click_state = DigitalStick.CLICK_STATE.SINGLE

    private var listener: DigitalStickListener? = null
    private var timeLastClick: Long = 0
    private var middleHeld = false
    private var middlePulseStartedAt = 0L
    private var upIsPressed = false
    private var downIsPressed = false
    private var leftIsPressed = false
    private var rightIsPressed = false

    init {
        // reset stick position
        position_stick_x = (width / 2).toFloat()
        position_stick_y = (height / 2).toFloat()

        this.pageDeviceController = pageDeviceController
        this.digitalStick = this

        val displayMetrics = DisplayMetrics()
        (context as Game).windowManager.defaultDisplay.getRealMetrics(displayMetrics)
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
        deadZoneRadius = (attributesMap.get(COLUMN_INT_ELEMENT_SENSE) as Long).toInt()
        thick = (attributesMap.get(COLUMN_INT_ELEMENT_THICK) as Long).toInt()
        normalColor = (attributesMap.get(COLUMN_INT_ELEMENT_NORMAL_COLOR) as Long).toInt()
        pressedColor = (attributesMap.get(COLUMN_INT_ELEMENT_PRESSED_COLOR) as Long).toInt()
        backgroundColor = (attributesMap.get(COLUMN_INT_ELEMENT_BACKGROUND_COLOR) as Long).toInt()
        middleValue = attributesMap.get(COLUMN_STRING_ELEMENT_MIDDLE_VALUE) as String?
        upValue = attributesMap.get(COLUMN_STRING_ELEMENT_UP_VALUE) as String?
        downValue = attributesMap.get(COLUMN_STRING_ELEMENT_DOWN_VALUE) as String?
        leftValue = attributesMap.get(COLUMN_STRING_ELEMENT_LEFT_VALUE) as String?
        rightValue = attributesMap.get(COLUMN_STRING_ELEMENT_RIGHT_VALUE) as String?
        text = attributesMap.get(COLUMN_STRING_ELEMENT_TEXT) as String?
        middleValueSendHandler = controller.getSendEventHandler(middleValue)
        upValueSendHandler = controller.getSendEventHandler(upValue)
        downValueSendHandler = controller.getSendEventHandler(downValue)
        leftValueSendHandler = controller.getSendEventHandler(leftValue)
        rightValueSendHandler = controller.getSendEventHandler(rightValue)

        updateStickGeometry()

        listener = object : DigitalStickListener {
            override fun onMovement(x: Float, y: Float) {
                if (x < -deadZoneRadius * 0.01 && !leftIsPressed) {
                    leftValueSendHandler!!.sendEvent(true)
                    leftIsPressed = true
                } else if (x > -deadZoneRadius * 0.01 && leftIsPressed) {
                    leftValueSendHandler!!.sendEvent(false)
                    leftIsPressed = false
                }
                if (x > deadZoneRadius * 0.01 && !rightIsPressed) {
                    rightValueSendHandler!!.sendEvent(true)
                    rightIsPressed = true
                } else if (x < deadZoneRadius * 0.01 && rightIsPressed) {
                    rightValueSendHandler!!.sendEvent(false)
                    rightIsPressed = false
                }
                if (y < -deadZoneRadius * 0.01 && !downIsPressed) {
                    downValueSendHandler!!.sendEvent(true)
                    downIsPressed = true
                } else if (y > -deadZoneRadius * 0.01 && downIsPressed) {
                    downValueSendHandler!!.sendEvent(false)
                    downIsPressed = false
                }
                if (y > deadZoneRadius * 0.01 && !upIsPressed) {
                    upValueSendHandler!!.sendEvent(true)
                    upIsPressed = true
                } else if (y < deadZoneRadius * 0.01 && upIsPressed) {
                    upValueSendHandler!!.sendEvent(false)
                    upIsPressed = false
                }
            }

            override fun onClick() {
                elementController.buttonVibrator()
            }

            override fun onDoubleClick() {
                middleValueSendHandler!!.sendEvent(true)
                elementController.buttonVibrator()
                middleHeld = true
                middlePulseStartedAt = SystemClock.uptimeMillis()
                invalidate()
            }

            override fun onRevoke() {
                middleValueSendHandler!!.sendEvent(false)
                if (middleHeld) {
                    middleHeld = false
                    invalidate()
                }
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

    private fun notifyOnRevoke() {
        // notify listeners
        listener!!.onRevoke()
    }

    override fun onElementDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        val outerR = radius_complete.coerceAtLeast(10f)
        val isMoving = stick_state === DigitalStick.STICK_STATE.MOVED_IN_DEAD_ZONE ||
            stick_state === DigitalStick.STICK_STATE.MOVED_ACTIVE
        val knobX = if (isMoving) position_stick_x else cx
        val knobY = if (isMoving) position_stick_y else cy
        val activeProgress = maxOf(
            getPressVisualProgress(),
            if (isMoving) 0.88f else if (isPressed) 0.55f else 0f
        )
        val showDeadZone = elementController.getMode() === ElementController.Mode.Edit

        surfaceRenderer.drawStickBase(
            canvas, cx, cy, outerR, radius_dead_zone, thick.toFloat(), density,
            normalColor, pressedColor, backgroundColor, activeProgress,
            showDeadZone, knobX - cx, knobY - cy, currentMaterialTheme
        )
        val pulseT = middlePulseProgress()
        if (pulseT >= 0f) {
            surfaceRenderer.drawStickMiddlePulse(canvas, cx, cy, outerR, density, pressedColor, pulseT)
        }
        if (middleHeld) {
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
        surfaceRenderer.drawStickKnobContent(
            canvas, knobX, knobY, capRadius, density,
            text?.takeIf { it.isNotEmpty() }, crownIconId(), crownContentMode(), 38,
            0xF2FFFFFF.toInt(), activeProgress
        )

        val mode = elementController.getMode()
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
        stick_state = if (stick_state === DigitalStick.STICK_STATE.MOVED_ACTIVE ||
            movement_radius > radius_dead_zone
        ) DigitalStick.STICK_STATE.MOVED_ACTIVE else DigitalStick.STICK_STATE.MOVED_IN_DEAD_ZONE

        //  trigger move event if state active
        if (stick_state === DigitalStick.STICK_STATE.MOVED_ACTIVE) {
            notifyOnMovement(-correlated_x / complete, correlated_y / complete)
        }
    }

    override fun onElementTouchEvent(event: MotionEvent): Boolean {
        // save last click state
        val lastClickState = click_state

        // get absolute way for each axis
        relative_x = event.x - width * 0.5f
        relative_y = event.y - height * 0.5f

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
                // set to dead zoned, will be corrected in update position if necessary
                stick_state = DigitalStick.STICK_STATE.MOVED_IN_DEAD_ZONE
                // check for double click
                if (lastClickState === DigitalStick.CLICK_STATE.SINGLE &&
                    event.eventTime - timeLastClick <= timeoutDoubleClick
                ) {
                    click_state = DigitalStick.CLICK_STATE.DOUBLE
                    notifyOnDoubleClick()
                } else {
                    click_state = DigitalStick.CLICK_STATE.SINGLE
                    notifyOnClick()
                }
                // reset last click timestamp
                timeLastClick = event.eventTime
                // set item pressed and update
                isPressed = true
            }
            // up event (revoke touch)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                isPressed = false
            }
        }

        if (isPressed) {
            // when is pressed calculate new positions (will trigger movement if necessary)
            updatePosition(event.eventTime)
        } else {
            stick_state = DigitalStick.STICK_STATE.NO_MOVEMENT
            notifyOnRevoke()

            // not longer pressed reset analog stick
            notifyOnMovement(0f, 0f)
        }
        // refresh view
        invalidate()
        // accept the touch event
        return true
    }

    override fun getCrownInspectorTitle(): String {
        return context.getString(R.string.layout_page_digital_stick_text_23611)
    }

    override fun getInfoPage(): SuperPageLayout {
        if (digitalStickPage == null) {
            digitalStickPage = LayoutInflater.from(context).inflate(R.layout.page_digital_stick_clean, null) as SuperPageLayout
            centralXNumberSeekbar = digitalStickPage!!.findViewById(R.id.page_digital_stick_central_x)
            centralYNumberSeekbar = digitalStickPage!!.findViewById(R.id.page_digital_stick_central_y)
        }

        val digitalStickPage = digitalStickPage!!
        val radiusNumberSeekbar = digitalStickPage.findViewById<NumberSeekbar>(R.id.page_digital_stick_radius)
        val middleValueTextView = digitalStickPage.findViewById<TextView>(R.id.page_digital_stick_middle_value)
        val upValueTextView = digitalStickPage.findViewById<TextView>(R.id.page_digital_stick_up_value)
        val downValueTextView = digitalStickPage.findViewById<TextView>(R.id.page_digital_stick_down_value)
        val leftValueTextView = digitalStickPage.findViewById<TextView>(R.id.page_digital_stick_left_value)
        val rightValueTextView = digitalStickPage.findViewById<TextView>(R.id.page_digital_stick_right_value)
        val deadZoneRadiusNumberSeekbar = digitalStickPage.findViewById<NumberSeekbar>(R.id.page_digital_stick_sense)
        val thickNumberSeekbar = digitalStickPage.findViewById<NumberSeekbar>(R.id.page_digital_stick_thick)
        val layerNumberSeekbar = digitalStickPage.findViewById<NumberSeekbar>(R.id.page_digital_stick_layer)
        val normalColorEditText = digitalStickPage.findViewById<ElementEditText>(R.id.page_digital_stick_normal_color)
        val pressedColorEditText = digitalStickPage.findViewById<ElementEditText>(R.id.page_digital_stick_pressed_color)
        val backgroundColorEditText = digitalStickPage.findViewById<ElementEditText>(R.id.page_digital_stick_background_color)
        val copyButton = digitalStickPage.findViewById<Button>(R.id.page_digital_stick_copy)
        val deleteButton = digitalStickPage.findViewById<Button>(R.id.page_digital_stick_delete)
        val textElementEditText = digitalStickPage.findViewById<ElementEditText>(R.id.page_digital_stick_text)

        textElementEditText.setTextWithNoTextChangedCallBack(text ?: "")
        textElementEditText.setOnTextChangedListener { newText ->
            setElementText(newText)
            save()
        }

        middleValueTextView.text = pageDeviceController!!.getKeyNameByValue(middleValue)
        middleValueTextView.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                    // page页设置值文本
                    (v as TextView).text = key.text
                    setElementMiddleValue(key.tag.toString())
                    save()
                }
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE)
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
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE)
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
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE)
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
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE)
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
                pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE)
            }
        })

        centralXNumberSeekbar!!.setProgressMin(centralXMin)
        centralXNumberSeekbar!!.setProgressMax(centralXMax)
        centralXNumberSeekbar!!.setValueWithNoCallBack(getElementCentralX())
        centralXNumberSeekbar!!.setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                setElementCentralX(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                save()
            }
        })

        centralYNumberSeekbar!!.setProgressMin(centralYMin)
        centralYNumberSeekbar!!.setProgressMax(centralYMax)
        centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        centralYNumberSeekbar!!.setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                setElementCentralY(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                save()
            }
        })

        deadZoneRadiusNumberSeekbar.setValueWithNoCallBack(deadZoneRadius)
        deadZoneRadiusNumberSeekbar.setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                setElementDeadZoneRadius(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                save()
            }
        })

        radiusNumberSeekbar.setProgressMax(if (widthMax < heightMax) widthMax / 2 else heightMax / 2)
        radiusNumberSeekbar.setProgressMin(widthMin / 2)
        radiusNumberSeekbar.setValueWithNoCallBack(radius)
        radiusNumberSeekbar.setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                setElementRadius(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                save()
            }
        })

        thickNumberSeekbar.setValueWithNoCallBack(thick)
        thickNumberSeekbar.setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                setElementThick(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                save()
            }
        })

        layerNumberSeekbar.setValueWithNoCallBack(layer)
        layerNumberSeekbar.setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                setElementLayer(layerNumberSeekbar.value)
                save()
            }
        })

        CrownColorPickerBinder.bind(this, normalColorEditText, { this.normalColor }, this::setElementNormalColor)
        CrownColorPickerBinder.bind(this, pressedColorEditText, { this.pressedColor }, this::setElementPressedColor)
        CrownColorPickerBinder.bind(this, backgroundColorEditText, { this.backgroundColor }, this::setElementBackgroundColor)

        copyButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                val contentValues = ContentValues()
                contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_DIGITAL_STICK)
                contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, upValue)
                contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue)
                contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue)
                contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue)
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
                elementController.addElement(contentValues)
            }
        })

        deleteButton.setOnClickListener(object : OnClickListener {
            override fun onClick(v: View) {
                elementController.toggleInfoPage(digitalStickPage)
                elementController.deleteElement(digitalStick!!)
            }
        })

        return digitalStickPage
    }

    override fun save() {
        val contentValues = ContentValues()
        contentValues.put(COLUMN_STRING_ELEMENT_UP_VALUE, upValue)
        contentValues.put(COLUMN_STRING_ELEMENT_DOWN_VALUE, downValue)
        contentValues.put(COLUMN_STRING_ELEMENT_LEFT_VALUE, leftValue)
        contentValues.put(COLUMN_STRING_ELEMENT_RIGHT_VALUE, rightValue)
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
        elementController.updateElement(elementId!!, contentValues)
    }

    override fun updatePage() {
        if (digitalStickPage != null) {
            centralXNumberSeekbar!!.setValueWithNoCallBack(getElementCentralX())
            centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        }
    }

    fun setElementMiddleValue(middleValue: String?) {
        this.middleValue = middleValue
        middleValueSendHandler = elementController.getSendEventHandler(middleValue)
    }

    fun setElementUpValue(upValue: String?) {
        this.upValue = upValue
        upValueSendHandler = elementController.getSendEventHandler(upValue)
    }

    fun setElementDownValue(downValue: String?) {
        this.downValue = downValue
        downValueSendHandler = elementController.getSendEventHandler(downValue)
    }

    fun setElementLeftValue(leftValue: String?) {
        this.leftValue = leftValue
        leftValueSendHandler = elementController.getSendEventHandler(leftValue)
    }

    fun setElementRightValue(rightValue: String?) {
        this.rightValue = rightValue
        rightValueSendHandler = elementController.getSendEventHandler(rightValue)
    }

    fun setElementText(text: String) {
        this.text = text
        invalidate()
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
