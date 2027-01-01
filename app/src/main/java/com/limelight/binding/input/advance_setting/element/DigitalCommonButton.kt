//普通按键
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
import com.limelight.binding.input.advance_setting.superpage.ElementEditText
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout

/**
 * This is a digital button on screen element. It is used to get click and double click user input.
 */
class DigitalCommonButton(attributesMap: Map<String, Any>,
                          controller: ElementController,
                          pageDeviceController: PageDeviceController,
                          context: Context) : Element(attributesMap, controller, context) {
    /**
     * Listener interface to update registered observers.
     */
    interface DigitalCommonButtonListener {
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

    private var pageDeviceController: PageDeviceController? = null
    private var digitalCommonButton: DigitalCommonButton? = null

    private val pressContacts = CrownSlideContacts()
    private val sourceSendHandlers = LinkedHashMap<Any, ElementController.SendEventHandler?>()
    private val slideTargets = CrownSlideTracker<DigitalCommonButton>()
    private val slideHits = ArrayList<DigitalCommonButton>()
    private var valueSendHandler: ElementController.SendEventHandler? = null
    private var text: String?
    private var value: String?
    private var radius: Int
    private var thick: Int
    private var normalColor: Int
    private var pressedColor: Int
    private var backgroundColor: Int
    // New member variables
    private var normalTextColor: Int
    private var pressedTextColor: Int
    private var textSizePercent: Int

    private var digitalButtonPage: SuperPageLayout? = null
    private var centralXNumberSeekbar: NumberSeekbar? = null
    private var centralYNumberSeekbar: NumberSeekbar? = null

    private val paintBorder = Paint()
    private val paintBackground = Paint()
    private val paintText = Paint()
    private val paintEdit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        this.pageDeviceController = pageDeviceController
        this.digitalCommonButton = this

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
    }

    fun inRange(x: Float, y: Float): Boolean {
        return (this.x < x && this.x + this.width > x) &&
                (this.y < y && this.y + this.height > y)
    }

    private fun isDirectTouchHeld(): Boolean = pressContacts.isHeldBy(DIRECT_SOURCE)

    fun checkMovement(x: Float, y: Float, movingButton: DigitalCommonButton) {
        if (movingButton === this) {
            return
        }
        val active = visibility == VISIBLE && inRange(x, y) && movingButton.isDirectTouchHeld()
        setSlideSource(movingButton, active)
    }

    private fun setSlideSource(source: DigitalCommonButton, active: Boolean) {
        if (source === this) {
            return
        }
        if (active) {
            pressSource(source)
        } else {
            releaseSource(source)
        }
    }

    private fun pressSource(source: Any) {
        if (!pressContacts.press(source)) {
            return
        }
        val handler = if (source === DIRECT_SOURCE) {
            valueSendHandler
        } else {
            elementController.contextHandler(
                this, Element.COLUMN_STRING_ELEMENT_VALUE, value
            )
        }
        sourceSendHandlers[source] = handler
        isPressed = true
        if (source === DIRECT_SOURCE) {
            elementController.buttonVibrator()
        }
        handler?.sendEvent(true)
        isPressed = pressContacts.isHeld
        invalidate()
    }

    private fun releaseSource(source: Any) {
        if (!pressContacts.release(source)) {
            return
        }
        val handler = sourceSendHandlers.remove(source)
        isPressed = pressContacts.isHeld
        handler?.sendEvent(false)
        invalidate()
    }

    private fun updateSlidesForAllButtons(x: Float, y: Float) {
        if (!isDirectTouchHeld()) {
            clearOutgoingSlides()
            return
        }
        // Hit testing is read-only. Finish it before dispatching any action that
        // could synchronously switch profiles or cancel the current gesture.
        val elements = elementController.elements
        for (index in elements.indices) {
            val element = elements[index]
            if (element !== this && element is DigitalCommonButton &&
                element.visibility == VISIBLE && element.inRange(x, y)) {
                slideHits.add(element)
            }
        }
        if (slideTargets.matchesDistinct(slideHits)) {
            slideHits.clear()
            return
        }
        val epoch = elementController.contextEpoch
        val delta = slideTargets.update(slideHits)
        slideHits.clear()
        // Release every stale slide target even if a callback ends the direct touch.
        for (target in delta.left) {
            target.setSlideSource(this, false)
        }
        if (!isDirectTouchHeld()) {
            clearOutgoingSlides()
            return
        }
        for (target in delta.entered) {
            // An exclusive layer switch during this batch ends it: the remaining overlapping
            // targets are stale and must not be pressed.
            if (elementController.contextEpoch != epoch) return
            if (!isDirectTouchHeld()) {
                clearOutgoingSlides()
                return
            }
            // Earlier slide-in presses may switch layers or hide later targets.
            if (target.visibility != VISIBLE) {
                slideTargets.update(slideTargets.activeTargets.filter { it !== target })
                continue
            }
            target.setSlideSource(this, true)
            // The press just dispatched switched layers, so this contact stays tracked: only this
            // physical touch may still deliver its release, and clearing now would drop it.
            if (elementController.contextEpoch != epoch) return
            if (!isDirectTouchHeld()) {
                clearOutgoingSlides()
                return
            }
        }
    }

    private fun clearOutgoingSlides() {
        val targets = slideTargets.clear()
        for (target in targets) {
            target.setSlideSource(this, false)
        }
    }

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

    override fun onElementTouchEvent(event: MotionEvent): Boolean {
        // get masked (not specific to a pointer) action
        val x = x + event.x
        val y = y + event.y
        val action = event.actionMasked

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                clearOutgoingSlides()
                if (isDirectTouchHeld()) {
                    releaseSource(DIRECT_SOURCE)
                }
                pressSource(DIRECT_SOURCE)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateSlidesForAllButtons(x, y)
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                releaseSource(DIRECT_SOURCE)
                clearOutgoingSlides()
                return true
            }
            else -> {
            }
        }
        return true
    }

    override fun releaseLatchedInput() {
        val releasedSources = pressContacts.clear()
        val releasedHandlers = ArrayList<ElementController.SendEventHandler>()
        for (source in releasedSources) {
            val handler = sourceSendHandlers.remove(source)
            if (handler != null) {
                releasedHandlers.add(handler)
            }
        }
        sourceSendHandlers.clear()
        isPressed = false
        val targets = slideTargets.clear()
        for (handler in releasedHandlers) {
            handler.sendEvent(false)
        }
        for (target in targets) {
            target.setSlideSource(this, false)
        }
        invalidate()
    }

    /**
     * True when this button is pressed by the slide contact of [source]. Used to confirm that a
     * currently dispatching element really is the source of a slide onto this button.
     */
    internal fun holdsContactFrom(source: Any): Boolean = pressContacts.isHeldBy(source)

    /**
     * Source-side cleanup for an exclusive layer switch, on the button holding the physical
     * touch. Its own direct contact and outgoing slide chain stay, so that touch still delivers
     * the release of the press the switch created; any other contact it held is released.
     */
    internal fun retainSourcePressForSwitch() {
        releaseContactsExcept(kept = DIRECT_SOURCE, keepOutgoingSlides = true)
    }

    /**
     * Target-side cleanup for an exclusive layer switch: only the slide contact from [source],
     * the physical touch that caused the switch, stays so that one gesture can still release the
     * new press. Every other contact - including an older direct touch on this button - and this
     * button's own outgoing slides are released, so no other touch can hold it or end the press.
     */
    internal fun retainSlidePressForSwitch(source: Any) {
        releaseContactsExcept(kept = source, keepOutgoingSlides = false)
    }

    private fun releaseContactsExcept(kept: Any?, keepOutgoingSlides: Boolean) {
        val releasedHandlers = ArrayList<ElementController.SendEventHandler>()
        for (contact in pressContacts.activeSources().asReversed()) {
            if (contact === kept) continue
            if (!pressContacts.release(contact)) continue
            sourceSendHandlers.remove(contact)?.let { releasedHandlers.add(it) }
        }
        val targets = if (keepOutgoingSlides) emptyList() else slideTargets.clear()
        isPressed = pressContacts.isHeld
        for (handler in releasedHandlers) {
            handler.sendEvent(false)
        }
        for (target in targets) {
            target.setSlideSource(this, false)
        }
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
        if (digitalButtonPage != null) {
            centralXNumberSeekbar!!.setValueWithNoCallBack(getElementCentralX())
            centralYNumberSeekbar!!.setValueWithNoCallBack(getElementCentralY())
        }
    }

    override fun getCrownInspectorTitle(): String {
        return context.getString(R.string.layout_page_digital_common_button_text_02c2a)
    }

    override fun getInfoPage(): SuperPageLayout {
        if (digitalButtonPage == null) {
            digitalButtonPage = LayoutInflater.from(context).inflate(R.layout.page_digital_common_button_clean, null) as SuperPageLayout
            centralXNumberSeekbar = digitalButtonPage!!.findViewById(R.id.page_digital_common_button_central_x)
            centralYNumberSeekbar = digitalButtonPage!!.findViewById(R.id.page_digital_common_button_central_y)
        }

        val digitalButtonPage = digitalButtonPage!!
        val widthNumberSeekbar = digitalButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_common_button_width)
        val heightNumberSeekbar = digitalButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_common_button_height)
        val radiusNumberSeekbar = digitalButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_common_button_radius)
        val layerNumberSeekbar = digitalButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_common_button_layer)
        val textElementEditText = digitalButtonPage.findViewById<ElementEditText>(R.id.page_digital_common_button_text)
        val valueTextView = digitalButtonPage.findViewById<TextView>(R.id.page_digital_common_button_value)
        val thickNumberSeekbar = digitalButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_common_button_thick)
        val normalColorElementEditText = digitalButtonPage.findViewById<ElementEditText>(R.id.page_digital_common_button_normal_color)
        val pressedColorElementEditText = digitalButtonPage.findViewById<ElementEditText>(R.id.page_digital_common_button_pressed_color)
        val backgroundColorElementEditText = digitalButtonPage.findViewById<ElementEditText>(R.id.page_digital_common_button_background_color)
        val copyButton = digitalButtonPage.findViewById<Button>(R.id.page_digital_common_button_copy)
        val deleteButton = digitalButtonPage.findViewById<Button>(R.id.page_digital_common_button_delete)

        // Find new views for text properties (assuming these IDs exist in the XML layout)
        val textSizeNumberSeekbar = digitalButtonPage.findViewById<NumberSeekbar>(R.id.page_digital_common_button_text_size)
        val normalTextColorElementEditText = digitalButtonPage.findViewById<ElementEditText>(R.id.page_digital_common_button_normal_text_color)
        val pressedTextColorElementEditText = digitalButtonPage.findViewById<ElementEditText>(R.id.page_digital_common_button_pressed_text_color)

        textElementEditText.setTextWithNoTextChangedCallBack(text!!)
        textElementEditText.setOnTextChangedListener { text ->
            setElementText(text)
            save()
        }

        valueTextView.text = pageDeviceController!!.getKeyNameByValue(value)
        valueTextView.setOnClickListener { v ->
            val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                val text = key.text
                (v as TextView).text = text
                textElementEditText.setText(text)
                setElementValue(key.tag.toString())
                save()
            }
            pageDeviceController!!.open(deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE, value)
        }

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

        // Setup for all color pickers
        CrownColorPickerBinder.bind(this, normalColorElementEditText, { this.normalColor }, this::setElementNormalColor)
        CrownColorPickerBinder.bind(this, pressedColorElementEditText, { this.pressedColor }, this::setElementPressedColor)
        CrownColorPickerBinder.bind(this, backgroundColorElementEditText, { this.backgroundColor }, this::setElementBackgroundColor)
        CrownColorPickerBinder.bind(this, normalTextColorElementEditText, { this.normalTextColor }, this::setElementNormalTextColor)
        CrownColorPickerBinder.bind(this, pressedTextColorElementEditText, { this.pressedTextColor }, this::setElementPressedTextColor)

        copyButton.setOnClickListener {
            val contentValues = CrownButtonInspector.values(
                this,
                inspectorProperties(),
                centralX = Math.max(Math.min(getElementCentralX() + getElementWidth(), centralXMax), centralXMin)
            )
            contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_DIGITAL_COMMON_BUTTON)
            contentValues.put(COLUMN_STRING_ELEMENT_VALUE, value)
            elementController.addElement(contentValues)
        }

        deleteButton.setOnClickListener {
            elementController.toggleInfoPage(digitalButtonPage)
            elementController.deleteElement(digitalCommonButton!!)
        }

        return digitalButtonPage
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

    // New setters for text properties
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
        style.radius?.let { radius = it.coerceAtMost(minOf(getElementWidth(), getElementHeight()) / 2) }
        style.thick?.let { thick = it }
        style.textSizePercent?.let { textSizePercent = it }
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
        val textAlpha = (p * 255f / 100f).toInt().coerceIn(50, 255)
        normalColor = (normalColor and 0x00FFFFFF) or (borderAlpha shl 24)
        pressedColor = (pressedColor and 0x00FFFFFF) or (pressedAlpha shl 24)
        backgroundColor = (backgroundColor and 0x00FFFFFF) or (bgAlpha shl 24)
        normalTextColor = (normalTextColor and 0x00FFFFFF) or (textAlpha shl 24)
        pressedTextColor = (pressedTextColor and 0x00FFFFFF) or (textAlpha shl 24)
        invalidate()
        updatePage()
    }

    override fun setRoundedPreset(preset: Int) {
        val maxR = minOf(getElementWidth(), getElementHeight()) / 2
        radius = when (preset) {
            0 -> 6.coerceAtMost(maxR)
            1 -> (maxR * 0.48f).toInt().coerceAtLeast(10).coerceAtMost(maxR)
            else -> maxR
        }
        invalidate()
        updatePage()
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
        private val DIRECT_SOURCE = Any()

        @JvmStatic
        fun getInitialInfo(): ContentValues {
            val contentValues = ContentValues()
            contentValues.put(COLUMN_INT_ELEMENT_TYPE, ELEMENT_TYPE_DIGITAL_COMMON_BUTTON)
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
