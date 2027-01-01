package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.InputFilter
import android.text.Spanned
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.limelight.R
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

data class CrownElementStyle(
    val normalColor: Int,
    val pressedColor: Int,
    val backgroundColor: Int,
    val normalTextColor: Int?,
    val pressedTextColor: Int?,
    val radius: Int?,
    val thick: Int?,
    val textSizePercent: Int?
)

abstract class Element(attributesMap: Map<String, Any>, elementController: ElementController, context: Context) : View(context) {
    companion object {
        const val COLUMN_LONG_CONFIG_ID = "config_id"
        const val COLUMN_LONG_ELEMENT_ID = "element_id"
        const val COLUMN_INT_ELEMENT_TYPE = "element_type"
        const val COLUMN_STRING_ELEMENT_VALUE = "element_value"
        const val COLUMN_STRING_ELEMENT_MIDDLE_VALUE = "element_middle_value"
        const val COLUMN_STRING_ELEMENT_UP_VALUE = "element_up_value"
        const val COLUMN_STRING_ELEMENT_DOWN_VALUE = "element_down_value"
        const val COLUMN_STRING_ELEMENT_LEFT_VALUE = "element_left_value"
        const val COLUMN_STRING_ELEMENT_RIGHT_VALUE = "element_right_value"
        const val COLUMN_STRING_ELEMENT_TEXT = "element_text"
        const val COLUMN_INT_ELEMENT_WIDTH = "element_width"
        const val COLUMN_INT_ELEMENT_HEIGHT = "element_height"
        const val COLUMN_INT_ELEMENT_LAYER = "element_layer"
        const val COLUMN_INT_ELEMENT_MODE = "element_mode"
        const val COLUMN_INT_ELEMENT_SENSE = "element_sense"
        const val COLUMN_INT_ELEMENT_CENTRAL_X = "element_central_x"
        const val COLUMN_INT_ELEMENT_CENTRAL_Y = "element_central_y"
        const val COLUMN_INT_ELEMENT_RADIUS = "element_radius"
        const val COLUMN_INT_ELEMENT_OPACITY = "element_opacity"
        const val COLUMN_INT_ELEMENT_THICK = "element_thick"
        const val COLUMN_INT_ELEMENT_NORMAL_COLOR = "element_color"
        const val COLUMN_INT_ELEMENT_PRESSED_COLOR = "element_pressed_color"
        const val COLUMN_INT_ELEMENT_BACKGROUND_COLOR = "element_background_color"
        const val COLUMN_INT_ELEMENT_FLAG1 = "element_flag1"
        const val COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR = "normalTextColor"
        const val COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR = "pressedTextColor"
        const val COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT = "textSizePercent"
        const val COLUMN_STRING_EXTRA_ATTRIBUTES = "extra_attributes"
        const val ELEMENT_TYPE_DIGITAL_COMMON_BUTTON = 0
        const val ELEMENT_TYPE_DIGITAL_SWITCH_BUTTON = 1
        const val ELEMENT_TYPE_DIGITAL_MOVABLE_BUTTON = 2
        const val ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON = 3
        const val ELEMENT_TYPE_GROUP_BUTTON = 4
        const val ELEMENT_TYPE_DIGITAL_PAD = 20
        const val ELEMENT_TYPE_ANALOG_STICK = 30
        const val ELEMENT_TYPE_DIGITAL_STICK = 31
        const val ELEMENT_TYPE_INVISIBLE_ANALOG_STICK = 32
        const val ELEMENT_TYPE_INVISIBLE_DIGITAL_STICK = 33
        const val ELEMENT_TYPE_SIMPLIFY_PERFORMANCE = 50
        const val EDIT_COLOR_EDIT = 0xf0dc143c.toInt()
        const val EDIT_COLOR_SELECT = 0xfffe9900.toInt()
        const val EDIT_COLOR_SELECTED = 0xff0112ff.toInt()
        const val ELEMENT_TYPE_WHEEL_PAD = 54

        private const val DRAG_EDIT_LONG_PRESS_TIMEOUT = 250L
        private const val PRESS_IN_DURATION_MS = 45f
        private const val PRESS_OUT_DURATION_MS = 110f

        private const val CORNER_NONE = 0
        private const val CORNER_TOP_LEFT = 1
        private const val CORNER_TOP_RIGHT = 2
        private const val CORNER_BOTTOM_LEFT = 3
        private const val CORNER_BOTTOM_RIGHT = 4

        const val CROWN_EXTRA_MATERIAL_PRESET = "materialPreset"
        const val CROWN_EXTRA_MATERIAL_TOP_HIGHLIGHT = CrownMaterialParams.KEY_TOP_HIGHLIGHT
        const val CROWN_EXTRA_MATERIAL_THICKNESS_DP = CrownMaterialParams.KEY_THICKNESS_DP
        const val CROWN_EXTRA_MATERIAL_GLOW_RADIUS_DP = CrownMaterialParams.KEY_GLOW_RADIUS_DP
        const val CROWN_EXTRA_MATERIAL_GLOW_STRENGTH = CrownMaterialParams.KEY_GLOW_STRENGTH
        const val CROWN_EXTRA_MATERIAL_PRESS_SCALE = CrownMaterialParams.KEY_PRESS_SCALE
        const val CROWN_EXTRA_MATERIAL_PRESS_SINK_DP = CrownMaterialParams.KEY_PRESS_SINK_DP
        const val CROWN_EXTRA_MATERIAL_LOCK_ACCENT = CrownMaterialParams.KEY_LOCK_ACCENT
        const val CROWN_EXTRA_ICON = "iconId"
        const val CROWN_EXTRA_CONTENT_MODE = "contentMode"
        const val CROWN_EXTRA_SHOW_COMBINE_BADGE = "crownShowCombineBadge"
        const val CROWN_EXTRA_ASPECT_LOCK = "aspectLock"
        const val CROWN_EXTRA_REF_WIDTH = "refW"
        const val CROWN_EXTRA_REF_HEIGHT = "refH"
        const val CROWN_EXTRA_ANCHOR_X = "anchorX"
        const val CROWN_EXTRA_ANCHOR_Y = "anchorY"
        const val CROWN_EXTRA_REL_WIDTH = "relW"
        const val CROWN_EXTRA_REL_HEIGHT = "relH"

        const val CROWN_CONTENT_MODE_AUTO = -1
        const val CROWN_CONTENT_MODE_TEXT = 0
        const val CROWN_CONTENT_MODE_ICON = 1
        const val CROWN_CONTENT_MODE_ICON_TEXT = 2
    }

    private var longPressDetected = false
    private val longPressRunnable: Runnable = Runnable {
        longPressDetected = true
        editColor = 0xff00f91a.toInt()
        invalidate()
    }

    fun interface ElementSelectedCallBack {
        fun elementSelected(element: Element)
    }

    protected inner class HexInputFilter : InputFilter {
        override fun filter(source: CharSequence, start: Int, end: Int, dest: Spanned, dstart: Int, dend: Int): CharSequence? {
            for (i in start until end) {
                if (!Character.isDigit(source[i]) && (source[i] < 'A' || source[i] > 'F')) {
                    return ""
                }
            }
            return null
        }
    }

    @JvmField
    val elementId: Long? = attributesMap.get(Element.COLUMN_LONG_ELEMENT_ID) as Long?

    @JvmField
    val configId: Long? = attributesMap.get(Element.COLUMN_LONG_CONFIG_ID) as Long?

    @JvmField
    val elementType: Int = (attributesMap.get(Element.COLUMN_INT_ELEMENT_TYPE) as Long).toInt()

    @JvmField
    var layer: Int = (attributesMap.get(COLUMN_INT_ELEMENT_LAYER) as Long).toInt()

    private var baselineCentralX: Int =
        (attributesMap[COLUMN_INT_ELEMENT_CENTRAL_X] as? Number)?.toInt() ?: 0
    private var baselineCentralY: Int =
        (attributesMap[COLUMN_INT_ELEMENT_CENTRAL_Y] as? Number)?.toInt() ?: 0
    private var baselineWidth: Int =
        (attributesMap[COLUMN_INT_ELEMENT_WIDTH] as? Number)?.toInt() ?: 0
    private var baselineHeight: Int =
        (attributesMap[COLUMN_INT_ELEMENT_HEIGHT] as? Number)?.toInt() ?: 0

    private fun updateCrownBaseline() {
        baselineCentralX = getElementCentralX()
        baselineCentralY = getElementCentralY()
        baselineWidth = getElementWidth()
        baselineHeight = getElementHeight()
    }

    @JvmField
    protected val elementController: ElementController = elementController

    private val crownExtras = CrownElementExtras(attributesMap[COLUMN_STRING_EXTRA_ATTRIBUTES] as? String)

    protected val surfaceRenderer: CrownSurfaceRenderer
        get() = elementController.surfaceRenderer

    protected val currentMaterialTheme: CrownMaterialTheme?
        get() = crownMaterialPresetId()?.let(CrownMaterialTheme::fromId)

    fun crownExtraString(key: String): String? = crownExtras.getString(key)

    fun crownExtraInt(key: String, defaultValue: Int = 0): Int = crownExtras.getInt(key, defaultValue)

    fun crownExtraFloat(key: String): Float? = crownExtras.getFloat(key)

    fun crownExtraBoolean(key: String): Boolean? = crownExtras.getBoolean(key)

    fun setCrownExtra(key: String, value: Any?) = crownExtras.set(key, value)

    fun crownExtrasJson(): String = crownExtras.toJson()

    fun crownExtrasSnapshot(): MutableMap<String, Any> = crownExtras.snapshot()

    fun persistCrownExtras() {
        val id = elementId ?: return
        val cv = ContentValues()
        cv.put(COLUMN_STRING_EXTRA_ATTRIBUTES, crownExtrasJson())
        elementController.updateElement(id, cv)
    }

    fun crownMaterialPresetId(): String? = crownExtras.materialPresetId()

    fun markCrownMaterial(theme: CrownMaterialTheme) {
        crownExtras.markMaterial(theme)
        persistCrownExtras()
    }

    fun getMaterialParams(): CrownMaterialParams = crownExtras.getMaterialParams()

    fun setMaterialParams(params: CrownMaterialParams) {
        crownExtras.setMaterialParams(params)
        persistCrownExtras()
        invalidate()
    }

    fun crownIconId(): String? = crownExtras.iconId()

    fun setCrownIcon(iconId: String?) {
        crownExtras.setIcon(iconId)
        persistCrownExtras()
        invalidate()
    }

    fun crownContentMode(): Int = crownExtras.contentMode()

    fun setCrownContentMode(mode: Int) {
        crownExtras.setContentMode(mode)
        persistCrownExtras()
        invalidate()
    }

    internal fun showCombineBadge(): Boolean =
        crownExtraBoolean(CROWN_EXTRA_SHOW_COMBINE_BADGE) ?: true

    internal fun setShowCombineBadge(show: Boolean) {
        setCrownExtra(CROWN_EXTRA_SHOW_COMBINE_BADGE, show)
        persistCrownExtras()
        invalidate()
    }

    fun supportsCrownIcon(): Boolean = when (elementType) {
        ELEMENT_TYPE_DIGITAL_COMMON_BUTTON,
        ELEMENT_TYPE_DIGITAL_SWITCH_BUTTON,
        ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON,
        ELEMENT_TYPE_DIGITAL_MOVABLE_BUTTON,
        ELEMENT_TYPE_GROUP_BUTTON,
        ELEMENT_TYPE_ANALOG_STICK,
        ELEMENT_TYPE_DIGITAL_STICK -> true
        else -> false
    }

    fun persistCrownLayoutExtras() {
        val parentView = parent as? View ?: return
        val canvasW = parentView.width
        val canvasH = parentView.height
        if (canvasW <= 0 || canvasH <= 0) return
        updateCrownBaseline()
        recordCrownLayout(canvasW, canvasH, getElementCentralX(), getElementCentralY(), getElementWidth(), getElementHeight())
        persistCrownExtras()
    }

    internal fun writeCrownLayoutExtras(values: ContentValues) {
        val x = values.getAsInteger(COLUMN_INT_ELEMENT_CENTRAL_X) ?: return
        val y = values.getAsInteger(COLUMN_INT_ELEMENT_CENTRAL_Y) ?: return
        val width = values.getAsInteger(COLUMN_INT_ELEMENT_WIDTH) ?: return
        val height = values.getAsInteger(COLUMN_INT_ELEMENT_HEIGHT) ?: return
        val extraAttributes = values.getAsString(COLUMN_STRING_EXTRA_ATTRIBUTES)
        if (extraAttributes != null) crownExtras.mergeJson(extraAttributes)
        val parentView = parent as? View
        if (parentView != null && parentView.width > 0 && parentView.height > 0) {
            recordCrownLayout(parentView.width, parentView.height, x, y, width, height)
        } else if (extraAttributes == null) {
            return
        }
        values.put(COLUMN_STRING_EXTRA_ATTRIBUTES, crownExtrasJson())
    }

    private fun recordCrownLayout(canvasW: Int, canvasH: Int, x: Int, y: Int, width: Int, height: Int) {
        val shortSide = minOf(canvasW, canvasH).toFloat()
        setCrownExtra(CROWN_EXTRA_REF_WIDTH, canvasW)
        setCrownExtra(CROWN_EXTRA_REF_HEIGHT, canvasH)
        setCrownExtra(CROWN_EXTRA_ANCHOR_X, x.toFloat() / canvasW)
        setCrownExtra(CROWN_EXTRA_ANCHOR_Y, y.toFloat() / canvasH)
        setCrownExtra(CROWN_EXTRA_REL_WIDTH, width / shortSide)
        setCrownExtra(CROWN_EXTRA_REL_HEIGHT, height / shortSide)
    }

    fun applyStoredCrownAnchor(canvasW: Int, canvasH: Int) {
        if (canvasW <= 0 || canvasH <= 0 || getElementWidth() <= 0 || getElementHeight() <= 0) return
        val refW = crownExtraInt(CROWN_EXTRA_REF_WIDTH)
        val refH = crownExtraInt(CROWN_EXTRA_REF_HEIGHT)
        if (refW <= 0 || refH <= 0) return
        if (refW == canvasW && refH == canvasH) {
            // Same canvas as the baseline (including a resize back to it): restore the
            // stored geometry instead of skipping, since runtime may have been scaled.
            restoreCrownBaselineGeometry(canvasW, canvasH)
            return
        }

        val relW = crownExtraFloat(CROWN_EXTRA_REL_WIDTH)
        val relH = crownExtraFloat(CROWN_EXTRA_REL_HEIGHT)
        if (relW != null && relH != null && relW.isFinite() && relH.isFinite() && relW > 0f && relH > 0f) {
            val shortNew = minOf(canvasW, canvasH).toFloat()
            val width = (relW * shortNew).roundToInt()
            val height = (relH * shortNew).roundToInt()
            // Group members restore their own anchors independently.
            if (this is GroupButton) {
                setLayoutWidth(width)
                setLayoutHeight(height)
            } else {
                resizeTo(width, height)
            }
        }

        val anchorX = crownExtraFloat(CROWN_EXTRA_ANCHOR_X)
        val anchorY = crownExtraFloat(CROWN_EXTRA_ANCHOR_Y)
        if (anchorX != null && anchorY != null && anchorX.isFinite() && anchorY.isFinite()) {
            val shortOld = minOf(refW, refH).toFloat().coerceAtLeast(1f)
            val scale = minOf(canvasW, canvasH).toFloat() / shortOld
            fun resolve(value: Float, oldSize: Int, newSize: Int): Int {
                val cell = (value * 3f).toInt().coerceIn(0, 2)
                return when (cell) {
                    0 -> (value * newSize).roundToInt()
                    2 -> (newSize - (1f - value) * newSize).roundToInt()
                    else -> (newSize / 2f + (value - 0.5f) * oldSize * scale).roundToInt()
                }
            }
            applySnappedCentralPosition(resolve(anchorX, refW, canvasW), resolve(anchorY, refH, canvasH))
        }
        // Restoring is runtime-only: never persist the derived geometry, otherwise a
        // transient canvas could overwrite the stored basis. User edits persist later.
        updatePage()
    }

    private fun restoreCrownBaselineGeometry(canvasW: Int, canvasH: Int) {
        if (baselineWidth <= 0 || baselineHeight <= 0) return
        if (this is GroupButton) {
            setLayoutWidth(baselineWidth)
            setLayoutHeight(baselineHeight)
        } else {
            resizeTo(baselineWidth, baselineHeight)
        }
        applySnappedCentralPosition(baselineCentralX, baselineCentralY)
        // Keep in-memory anchors aligned with the restored geometry for later rescales.
        recordCrownLayout(
            canvasW, canvasH, baselineCentralX, baselineCentralY,
            baselineWidth, baselineHeight
        )
        updatePage()
    }

    protected fun drawCrownButtonContent(
        canvas: Canvas,
        width: Float,
        height: Float,
        density: Float,
        text: String?,
        valueTag: String?,
        textSizePercent: Int,
        normalTextColor: Int,
        pressedTextColor: Int,
        pressProgress: Float
    ) {
        val session = elementController.contexts
        val binding = if (session.model.overrides.isEmpty()) null else session.resolve(this, COLUMN_STRING_ELEMENT_VALUE)
        val caption = binding?.let { elementController.contextOverrideLabel(it) } ?: text
        if (currentMaterialTheme == CrownMaterialTheme.PLAIN_TEXT) {
            surfaceRenderer.drawPlainTextContent(
                canvas, width, height, density, caption,
                textSizePercent, normalTextColor, pressedTextColor,
                resolvePressVisualProgress(if (isPressed) 1f else 0f)
            )
            return
        }
        val material = getMaterialParams()
        surfaceRenderer.drawButtonContent(
            canvas, width, height, density, caption, binding?.tag ?: valueTag, crownIconId(),
            textSizePercent, normalTextColor, pressedTextColor, pressProgress, crownContentMode(),
            pressScale = material.pressScale,
            pressSinkDp = material.pressSinkDp
        )
    }

    private val paint = Paint()
    private val rect = RectF()
    private val editSelectionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastLabelWidth = -1
    private var lastLabelHeight = -1
    private var sizeLabel = ""

    @JvmField
    var centralXMax = 0
    @JvmField
    var centralXMin = 0
    @JvmField
    var centralYMax = 0
    @JvmField
    var centralYMin = 0
    @JvmField
    protected var widthMax = 0
    @JvmField
    protected var widthMin = 0
    @JvmField
    protected var heightMax = 0
    @JvmField
    protected var heightMin = 0

    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragStartCentralX = 0
    private var dragStartCentralY = 0
    private var activeResizeCorner = CORNER_NONE
    private var resizeStartWidth = 0
    private var resizeStartHeight = 0
    private var resizeStartCentralX = 0
    private var resizeStartCentralY = 0
    private var editSnapshotBeforeGesture: android.content.ContentValues? = null
    private var tapCandidate = false
    private var editTransformStarted = false
    private var aspectLockedOverride: Boolean? = crownExtraBoolean(CROWN_EXTRA_ASPECT_LOCK)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat().coerceAtLeast(4f)

    // Smooth press compression & rebound animation state
    private var pressVisualProgress = 0f
    private var pressAnimStartValue = 0f
    private var pressAnimStartTimeMs = 0L
    private var lastVisualPressed = false

    // Rendering-only override: never changes the live control's press animation or input state.
    private var inspectorPreviewPressProgress: Float? = null

    @JvmField
    var editColor = EDIT_COLOR_EDIT
    private var elementSelectedCallBack: ElementSelectedCallBack? = null

    /** Keep control bounds aligned with the full-screen stream and editor displays. */
    @Suppress("DEPRECATION")
    protected fun controlDisplayMetrics(): android.util.DisplayMetrics {
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        return android.util.DisplayMetrics().also { manager.defaultDisplay.getRealMetrics(it) }
    }

    fun getElementCentralX(): Int {
        val layoutParams = layoutParams as FrameLayout.LayoutParams
        return layoutParams.leftMargin + layoutParams.width / 2
    }

    fun getElementCentralY(): Int {
        val layoutParams = layoutParams as FrameLayout.LayoutParams
        return layoutParams.topMargin + layoutParams.height / 2
    }

    fun getElementWidth(): Int {
        val layoutParams = layoutParams as FrameLayout.LayoutParams
        return layoutParams.width
    }

    fun getElementHeight(): Int {
        val layoutParams = layoutParams as FrameLayout.LayoutParams
        return layoutParams.height
    }

    open fun setElementCentralX(centralX: Int) {
        var centralX = centralX
        centralX = elementController.editGridHandle(centralX)
        if (centralX > centralXMax) {
            centralX = elementController.editGridHandle(centralXMax)
        }
        innerSetElementCentralX(centralX)
    }

    open fun setElementCentralY(centralY: Int) {
        var centralY = centralY
        centralY = elementController.editGridHandle(centralY)
        if (centralY > centralYMax) {
            centralY = elementController.editGridHandle(centralYMax)
        }
        innerSetElementCentralY(centralY)
    }

    fun applySnappedCentralPosition(centralX: Int, centralY: Int) {
        innerSetElementCentralX(centralX)
        innerSetElementCentralY(centralY)
    }

    private fun innerSetElementCentralX(centralX: Int) {
        val layoutParams = layoutParams as FrameLayout.LayoutParams
        if (centralX > centralXMax) {
            layoutParams.leftMargin = centralXMax - layoutParams.width / 2
        } else if (centralX < centralXMin) {
            layoutParams.leftMargin = centralXMin - layoutParams.width / 2
        } else {
            layoutParams.leftMargin = centralX - layoutParams.width / 2
        }
        requestLayout()
    }

    private fun innerSetElementCentralY(centralY: Int) {
        val layoutParams = layoutParams as FrameLayout.LayoutParams
        if (centralY > centralYMax) {
            layoutParams.topMargin = centralYMax - layoutParams.height / 2
        } else if (centralY < centralYMin) {
            layoutParams.topMargin = centralYMin - layoutParams.height / 2
        } else {
            layoutParams.topMargin = centralY - layoutParams.height / 2
        }
        requestLayout()
    }

    open fun setElementWidth(width: Int) {
        setLayoutWidth(width)
    }

    private fun setLayoutWidth(width: Int) {
        val centralPosX = getElementCentralX()
        val layoutParams = layoutParams as FrameLayout.LayoutParams
        if (width > widthMax) {
            layoutParams.width = widthMax
        } else if (width < widthMin) {
            layoutParams.width = widthMin
        } else {
            layoutParams.width = width
        }
        innerSetElementCentralX(centralPosX)
    }

    open fun setElementHeight(height: Int) {
        setLayoutHeight(height)
    }

    private fun setLayoutHeight(height: Int) {
        val centralPosY = getElementCentralY()
        val layoutParams = layoutParams as FrameLayout.LayoutParams
        if (height > heightMax) {
            layoutParams.height = heightMax
        } else if (height < heightMin) {
            layoutParams.height = heightMin
        } else {
            layoutParams.height = height
        }
        innerSetElementCentralY(centralPosY)
    }

    open fun setElementLayer(layer: Int) {
        this.layer = layer
        elementController.adjustLayer(this)
    }

    fun setEditColor(editColor: Int) {
        this.editColor = editColor
    }

    fun setElementSelectedCallBack(elementSelectedCallBack: ElementSelectedCallBack?) {
        this.elementSelectedCallBack = elementSelectedCallBack
    }

    protected val isInspectorPreviewDrawing: Boolean
        get() = inspectorPreviewPressProgress != null

    protected fun drawMode(): ElementController.Mode =
        if (isInspectorPreviewDrawing) ElementController.Mode.Normal else elementController.getMode()

    protected fun resolvePressVisualProgress(runtimeProgress: Float): Float =
        inspectorPreviewPressProgress ?: runtimeProgress

    protected open fun getPressVisualProgress(): Float = resolvePressVisualProgress(pressVisualProgress)

    /**
     * Draw only the real control content, without View.draw(), edit selection handles,
     * runtime animation updates or touch/input dispatch. The Inspector owns the animation.
     */
    fun drawInspectorPreview(canvas: Canvas, pressing: Boolean) {
        drawInspectorPreview(canvas, if (pressing) 1f else 0f)
    }

    fun drawInspectorPreview(canvas: Canvas, pressProgress: Float) {
        val previousProgress = inspectorPreviewPressProgress
        val checkpoint = canvas.save()
        inspectorPreviewPressProgress = if (pressProgress.isFinite()) pressProgress.coerceIn(0f, 1f) else 0f
        try {
            onElementDraw(canvas)
        } finally {
            inspectorPreviewPressProgress = previousProgress
            canvas.restoreToCount(checkpoint)
        }
    }

    private fun updatePressAnimation() {
        val now = SystemClock.uptimeMillis()
        val targetPressed = isPressed && elementController.getMode() == ElementController.Mode.Normal
        if (targetPressed != lastVisualPressed) {
            lastVisualPressed = targetPressed
            pressAnimStartValue = pressVisualProgress
            pressAnimStartTimeMs = now
        }
        val targetValue = if (targetPressed) 1f else 0f
        if (abs(pressVisualProgress - targetValue) > 0.005f) {
            val duration = if (targetPressed) PRESS_IN_DURATION_MS else PRESS_OUT_DURATION_MS
            val rawT = ((now - pressAnimStartTimeMs) / duration).coerceIn(0f, 1f)
            val easedT = 1f - (1f - rawT) * (1f - rawT)
            pressVisualProgress = pressAnimStartValue + (targetValue - pressAnimStartValue) * easedT
            if (rawT < 1f) {
                postInvalidateOnAnimation()
            } else {
                pressVisualProgress = targetValue
            }
        } else {
            pressVisualProgress = targetValue
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (currentMaterialTheme != CrownMaterialTheme.PLAIN_TEXT) updatePressAnimation()
        onElementDraw(canvas)
        val mode = elementController.getMode()
        if (mode === ElementController.Mode.Edit) {
            val isPrimary = elementController.isSelectedElement(this)
            val isMultiSelected = elementController.isInMultiSelection(this)
            if (isPrimary || isMultiSelected) {
                drawEditSelection(canvas, isPrimary)
            }
        }
        super.onDraw(canvas)
    }

    private fun resizeFrameExpand(): Float = 0f

    fun hitTestResizeCornerGlobal(globalX: Float, globalY: Float): Int {
        if (!elementController.layerEditPolicy.canEditGeometry(this)) {
            return CORNER_NONE
        }
        if (!elementController.isSelectedElement(this) || elementController.isMultiSelectMode() ||
            elementController.isStyleBrushArmed() || elementController.isTapToBindMode()) {
            return CORNER_NONE
        }
        val left = getElementCentralX() - width / 2f
        val top = getElementCentralY() - height / 2f
        val x = globalX - left
        val y = globalY - top
        val density = resources.displayMetrics.density
        val minSide = minOf(width, height).toFloat()
        val centerProtect = minOf(16f * density, minSide * 0.24f)
        if (hypot((x - width / 2f).toDouble(), (y - height / 2f).toDouble()) <= centerProtect) {
            return CORNER_NONE
        }
        val expand = resizeFrameExpand()
        val hitRadius = 26f * density
        if (hypot((x - width - expand).toDouble(), (y - height - expand).toDouble()) <= hitRadius) return CORNER_BOTTOM_RIGHT
        return CORNER_NONE
    }

    private var overlayRawStartX = 0f
    private var overlayRawStartY = 0f

    fun beginOverlayResize(corner: Int, rawX: Float, rawY: Float) {
        activeResizeCorner = corner
        editTransformStarted = false
        overlayRawStartX = rawX
        overlayRawStartY = rawY
        resizeStartWidth = getElementWidth()
        resizeStartHeight = getElementHeight()
        resizeStartCentralX = getElementCentralX()
        resizeStartCentralY = getElementCentralY()
        editSnapshotBeforeGesture = elementController.captureSnapshot(this)
        editColor = 0xff00f91a.toInt()
        elementController.notifyElementTransformed(this)
        invalidate()
    }

    fun updateOverlayResize(rawX: Float, rawY: Float) {
        if (activeResizeCorner == CORNER_NONE) return
        val dx = rawX - overlayRawStartX
        val dy = rawY - overlayRawStartY
        if (!editTransformStarted && hypot(dx, dy) < touchSlop) return
        editTransformStarted = true
        applyCornerResize(dx, dy)
        updatePage()
        elementController.notifySafeHazard(this)
        elementController.notifyElementTransformed(this)
        invalidate()
    }

    fun finishOverlayResize() {
        if (activeResizeCorner == CORNER_NONE) return
        if (editTransformStarted) {
            save()
            elementController.commitElementChange(this, editSnapshotBeforeGesture)
        }
        editSnapshotBeforeGesture = null
        editTransformStarted = false
        activeResizeCorner = CORNER_NONE
        editColor = EDIT_COLOR_EDIT
        elementController.notifyElementTransformFinished(this)
        invalidate()
    }

    private fun drawEditSelection(canvas: Canvas, isPrimary: Boolean) {
        val density = resources.displayMetrics.density
        val expand = resizeFrameExpand()
        val inHazard = elementController.isElementInSafeHazard(this)
        val accent = when {
            inHazard -> 0xFFFF5252.toInt()
            isPrimary -> resources.getColor(R.color.ui_shell_accent)
            else -> 0xFF64B5F6.toInt()
        }
        val selection = editSelectionPaint
        selection.reset()
        selection.isAntiAlias = true
        selection.style = Paint.Style.STROKE
        selection.strokeWidth = 1.4f * density
        selection.color = accent
        rect.set(-expand, -expand, width + expand, height + expand)
        canvas.drawRoundRect(rect, 8f * density, 8f * density, selection)

        if (isPrimary && !elementController.isMultiSelectMode() &&
            elementController.layerEditPolicy.canEditGeometry(this)) {
            val handleRadius = 5f * density
            val glowRadius = 9f * density
            val x = rect.right
            val y = rect.bottom
            selection.style = Paint.Style.FILL
            selection.color = (accent and 0x00FFFFFF) or 0x2A000000
            canvas.drawCircle(x, y, glowRadius, selection)
            selection.color = 0xF00B0F17.toInt()
            canvas.drawCircle(x, y, handleRadius, selection)
            selection.style = Paint.Style.STROKE
            selection.strokeWidth = 1.8f * density
            selection.color = 0xFFF2F6FF.toInt()
            canvas.drawCircle(x, y, handleRadius, selection)
        }

        if (isPrimary && activeResizeCorner != CORNER_NONE) {
            selection.reset()
            selection.isAntiAlias = true
            selection.style = Paint.Style.FILL
            selection.textSize = 10f * density
            selection.textAlign = Paint.Align.CENTER
            if (lastLabelWidth != width || lastLabelHeight != height) {
                lastLabelWidth = width
                lastLabelHeight = height
                sizeLabel = "$width × $height"
            }
            val badgeH = 16f * density
            val topY = getElementCentralY() - height / 2f
            val centerY = if (topY >= 40f * density) {
                -badgeH / 2f - 6f * density
            } else {
                height + badgeH / 2f + 6f * density
            }
            val textWidth = selection.measureText(sizeLabel)
            selection.color = 0xD90B0F17.toInt()
            canvas.drawRoundRect(
                width / 2f - textWidth / 2f - 6f * density,
                centerY - badgeH / 2f,
                width / 2f + textWidth / 2f + 6f * density,
                centerY + badgeH / 2f,
                6f * density,
                6f * density,
                selection
            )
            selection.color = 0xFFF2F6FF.toInt()
            val baseline = centerY - (selection.ascent() + selection.descent()) / 2f
            canvas.drawText(sizeLabel, width / 2f, baseline, selection)
        }
    }

    private fun hitTestResizeCorner(x: Float, y: Float): Int {
        if (!elementController.layerEditPolicy.canEditGeometry(this)) {
            return CORNER_NONE
        }
        if (!elementController.isSelectedElement(this) || elementController.isMultiSelectMode()) {
            return CORNER_NONE
        }
        val density = resources.displayMetrics.density
        val minSide = minOf(width, height).toFloat()
        val centerProtect = maxOf(14f * density, minSide * 0.28f)
        if (hypot((x - width / 2f).toDouble(), (y - height / 2f).toDouble()) <= centerProtect) {
            return CORNER_NONE
        }
        val expand = resizeFrameExpand()
        val out = 4f * density
        val hitRadius = 22f * density
        val right = width + expand + out
        val bottom = height + expand + out
        if (hypot((x - right).toDouble(), (y - bottom).toDouble()) <= hitRadius) return CORNER_BOTTOM_RIGHT
        return CORNER_NONE
    }

    open fun isAspectRatioLockedDefault(): Boolean {
        return elementType == ELEMENT_TYPE_ANALOG_STICK ||
            elementType == ELEMENT_TYPE_DIGITAL_STICK ||
            elementType == ELEMENT_TYPE_DIGITAL_PAD ||
            elementType == ELEMENT_TYPE_INVISIBLE_ANALOG_STICK ||
            elementType == ELEMENT_TYPE_INVISIBLE_DIGITAL_STICK ||
            elementType == ELEMENT_TYPE_WHEEL_PAD
    }

    fun isAspectRatioLocked(): Boolean {
        return aspectLockedOverride ?: isAspectRatioLockedDefault()
    }

    fun setAspectRatioLocked(locked: Boolean) {
        aspectLockedOverride = locked
        setCrownExtra(CROWN_EXTRA_ASPECT_LOCK, locked)
        persistCrownExtras()
    }

    open fun onModeChanged(newMode: ElementController.Mode) {
        tapCandidate = false
        elementController.getHandler().removeCallbacks(longPressRunnable)
        if (newMode != ElementController.Mode.Normal && isPressed) {
            isPressed = false
            pressVisualProgress = 0f
        }
    }

    open fun releaseLatchedInput() {
    }

    @set:JvmName("setGroupHiddenFlag")
    internal var groupHidden: Boolean = false
    @set:JvmName("setLayerHiddenFlag")
    internal var layerHidden: Boolean = false

    internal fun setGroupHidden(hidden: Boolean) {
        groupHidden = hidden
        refreshEffectiveVisibility()
    }

    internal fun setLayerHidden(hidden: Boolean) {
        layerHidden = hidden
        refreshEffectiveVisibility()
    }

    protected open fun isSelfHidden(): Boolean = false

    internal fun refreshEffectiveVisibility() {
        fun targetVisibility(): Int =
            if (groupHidden || layerHidden || isSelfHidden()) View.INVISIBLE else View.VISIBLE
        val target = targetVisibility()
        var finalTarget = target
        if (visibility == View.VISIBLE && target == View.INVISIBLE &&
            !elementController.isPreservedDuringLayerVisibility(this)) {
            releaseLatchedInput()
            finalTarget = targetVisibility()
        }
        if (visibility != finalTarget) visibility = finalTarget
    }

    private fun beginTap(event: MotionEvent) {
        lastRawX = event.rawX
        lastRawY = event.rawY
        tapCandidate = true
    }

    private fun updateTap(dx: Float, dy: Float) {
        if (tapCandidate && hypot(dx, dy) >= touchSlop) {
            tapCandidate = false
            elementController.getHandler().removeCallbacks(longPressRunnable)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (elementController.getMode() !== ElementController.Mode.Normal &&
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            tapCandidate = false
            elementController.getHandler().removeCallbacks(longPressRunnable)
            return true
        }
        if (event.actionIndex != 0) {
            return true
        }
        if (elementController == null) {
            return true
        }

        when (elementController.getMode()) {
            ElementController.Mode.Normal -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    elementController.notifyElementUserActivity()
                }
                if (!elementController.beginElementEvent(this, event)) return true
                var handled = false
                try {
                    handled = onElementTouchEvent(event)
                    return handled
                } finally {
                    // A rejected DOWN (e.g. outside a popup wheel) has no matching UP.
                    val rejectedDown = !handled && event.actionMasked == MotionEvent.ACTION_DOWN
                    elementController.endElementEvent(this, if (rejectedDown) MotionEvent.ACTION_CANCEL else event.actionMasked)
                }
            }
            ElementController.Mode.Edit -> {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        beginTap(event)
                        dragStartCentralX = getElementCentralX()
                        dragStartCentralY = getElementCentralY()
                        resizeStartWidth = getElementWidth()
                        resizeStartHeight = getElementHeight()
                        resizeStartCentralX = dragStartCentralX
                        resizeStartCentralY = dragStartCentralY
                        editTransformStarted = false
                        longPressDetected = false
                        activeResizeCorner = if (elementController.isStyleBrushArmed() ||
                            elementController.isMultiSelectMode() ||
                            elementController.isTapToBindMode()) {
                            CORNER_NONE
                        } else {
                            hitTestResizeCorner(event.x, event.y)
                        }
                        editSnapshotBeforeGesture = elementController.captureSnapshot(this)
                        if (activeResizeCorner != CORNER_NONE) {
                            elementController.notifyElementTransformed(this)
                        }
                        if (activeResizeCorner != CORNER_NONE || !elementController.isDragEditEnabled()) {
                            editColor = 0xff00f91a.toInt()
                        } else {
                            editColor = 0xffdc143c.toInt()
                            elementController.getHandler().removeCallbacks(longPressRunnable)
                            elementController.getHandler().postDelayed(longPressRunnable, DRAG_EDIT_LONG_PRESS_TIMEOUT)
                        }
                        elementController.clearAlignmentGuides()
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val rawDx = event.rawX - lastRawX
                        val rawDy = event.rawY - lastRawY
                        updateTap(rawDx, rawDy)
                        if (!elementController.layerEditPolicy.canEditGeometry(this)) {
                            return true
                        }
                        if (!editTransformStarted && hypot(rawDx, rawDy) < touchSlop) return true
                        if (activeResizeCorner != CORNER_NONE) {
                            editTransformStarted = true
                            applyCornerResize(rawDx, rawDy)
                            updatePage()
                            elementController.notifySafeHazard(this)
                            elementController.notifyElementTransformed(this)
                            return true
                        }
                        if (!elementController.isDragEditEnabled() || longPressDetected) {
                            if (!editTransformStarted) {
                                editTransformStarted = true
                                elementController.onBeginElementDrag(this)
                            }
                            if (elementController.isSharedElementDrag()) {
                                elementController.moveMultiSelectionBy(rawDx.roundToInt(), rawDy.roundToInt())
                            } else {
                                val snapResult = elementController.snapElementPosition(
                                    this,
                                    dragStartCentralX + rawDx.roundToInt(),
                                    dragStartCentralY + rawDy.roundToInt()
                                )
                                applySnappedCentralPosition(snapResult.centralX, snapResult.centralY)
                                updatePage()
                                elementController.notifySafeHazard(this)
                                elementController.notifyElementTransformed(this)
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            updateTap(event.rawX - lastRawX, event.rawY - lastRawY)
                        }
                        elementController.getHandler().removeCallbacks(longPressRunnable)
                        elementController.clearAlignmentGuides()
                        editColor = EDIT_COLOR_EDIT
                        invalidate()
                        if (editTransformStarted) {
                            if (elementController.isSharedElementDrag()) {
                                elementController.saveMultiSelection()
                            } else {
                                save()
                                // Keep the anchor baseline in sync with the edited geometry.
                                persistCrownLayoutExtras()
                                elementController.commitElementChange(this, editSnapshotBeforeGesture)
                            }
                            elementController.notifyElementTransformFinished(this)
                        } else if (activeResizeCorner != CORNER_NONE) {
                            elementController.notifyElementTransformFinished(this)
                        } else if (event.actionMasked == MotionEvent.ACTION_UP && tapCandidate) {
                            elementController.handleElementTapInEditMode(this)
                        }
                        tapCandidate = false
                        editTransformStarted = false
                        activeResizeCorner = CORNER_NONE
                        editSnapshotBeforeGesture = null
                        return true
                    }
                }
                return true
            }
            ElementController.Mode.Select -> {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> beginTap(event)
                    MotionEvent.ACTION_MOVE -> updateTap(event.rawX - lastRawX, event.rawY - lastRawY)
                    MotionEvent.ACTION_CANCEL -> tapCandidate = false
                    MotionEvent.ACTION_UP -> {
                        updateTap(event.rawX - lastRawX, event.rawY - lastRawY)
                        val tapped = tapCandidate
                        tapCandidate = false
                        if (tapped) elementSelectedCallBack?.elementSelected(this)
                    }
                }
                return true
            }
        }
    }

    private fun applyCornerResize(rawDx: Float, rawDy: Float) {
        val signX = if (activeResizeCorner == CORNER_TOP_LEFT || activeResizeCorner == CORNER_BOTTOM_LEFT) -1 else 1
        val signY = if (activeResizeCorner == CORNER_TOP_LEFT || activeResizeCorner == CORNER_TOP_RIGHT) -1 else 1
        val deltaW = (rawDx * signX).roundToInt()
        val deltaH = (rawDy * signY).roundToInt()
        val density = resources.displayMetrics.density
        val minSide = (36f * density).roundToInt()
        val minW = maxOf(widthMin, minSide).coerceAtMost(widthMax)
        val minH = maxOf(heightMin, minSide).coerceAtMost(heightMax)
        val maxW = if (elementType == ELEMENT_TYPE_WHEEL_PAD) widthMax
        else minOf(widthMax, (260f * density).roundToInt()).coerceAtLeast(minW)
        val maxH = if (elementType == ELEMENT_TYPE_WHEEL_PAD) heightMax
        else minOf(heightMax, (260f * density).roundToInt()).coerceAtLeast(minH)

        var targetW = (resizeStartWidth + deltaW).coerceIn(minW, maxW)
        var targetH = (resizeStartHeight + deltaH).coerceIn(minH, maxH)
        if (isAspectRatioLocked() && resizeStartWidth > 0 && resizeStartHeight > 0) {
            val ratio = resizeStartHeight.toFloat() / resizeStartWidth.toFloat()
            if (abs(deltaW) >= abs(deltaH)) {
                targetH = (targetW * ratio).roundToInt().coerceIn(minH, maxH)
                targetW = (targetH / ratio).roundToInt().coerceIn(minW, maxW)
            } else {
                targetW = (targetH / ratio).roundToInt().coerceIn(minW, maxW)
                targetH = (targetW * ratio).roundToInt().coerceIn(minH, maxH)
            }
        } else if (abs(targetW - targetH) <= (4f * density).roundToInt()) {
            val side = (targetW + targetH) / 2
            targetW = side.coerceIn(minW, maxW)
            targetH = side.coerceIn(minH, maxH)
        }

        setElementWidth(targetW)
        setElementHeight(targetH)
        onCornerResized(getElementWidth(), getElementHeight())

        val width = getElementWidth()
        val height = getElementHeight()
        val left = resizeStartCentralX - resizeStartWidth / 2
        val top = resizeStartCentralY - resizeStartHeight / 2
        val newLeft = if (signX < 0) left + resizeStartWidth - width else left
        val newTop = if (signY < 0) top + resizeStartHeight - height else top
        applySnappedCentralPosition(newLeft + width / 2, newTop + height / 2)
    }

    fun getMaxWidthLimit(): Int = widthMax

    fun getSliderWidthLimit(startWidth: Int, startHeight: Int): Int {
        if (!isAspectRatioLocked() || startWidth <= 0 || startHeight <= 0) return widthMax
        return minOf(widthMax, (heightMax.toLong() * startWidth / startHeight).toInt())
    }

    fun resizeFromWidth(targetWidth: Int, startWidth: Int, startHeight: Int) {
        if (!isAspectRatioLocked() || startWidth <= 0 || startHeight <= 0) {
            resizeTo(targetWidth, startHeight)
            return
        }
        val ratio = startHeight.toDouble() / startWidth
        val maxWidth = getSliderWidthLimit(startWidth, startHeight)
        val minWidth = maxOf(widthMin, 36, kotlin.math.ceil(maxOf(heightMin, 36) / ratio).toInt())
        if (maxWidth < minWidth) return
        val width = targetWidth.coerceIn(minWidth, maxWidth)
        resizeTo(width, (width * ratio).roundToInt())
    }

    fun resizeTo(targetWidth: Int, targetHeight: Int) {
        val maxW = widthMax.coerceAtLeast(widthMin.coerceAtLeast(36))
        val maxH = heightMax.coerceAtLeast(heightMin.coerceAtLeast(36))
        val clampedW = targetWidth.coerceIn(widthMin.coerceAtLeast(36), maxW)
        val clampedH = targetHeight.coerceIn(heightMin.coerceAtLeast(36), maxH)
        setElementWidth(clampedW)
        setElementHeight(clampedH)
        onCornerResized(getElementWidth(), getElementHeight())
        updatePage()
    }

    protected open fun onCornerResized(newWidth: Int, newHeight: Int) {
    }

    open fun getCrownStyle(): CrownElementStyle? = null

    open fun applyCrownStyle(style: CrownElementStyle) {}

    open fun getOverallOpacityPercent(): Int? = null

    open fun setOverallOpacityPercent(percent: Int) {}

    open fun setRoundedPreset(preset: Int) {
        // 0 = sharp, 1 = soft pill/rounded, 2 = full round
    }

    open fun bindPrimaryKey(valueTag: String, label: String) {}

    open fun supportsPrimaryKeyBinding(): Boolean = false

    open fun getPrimaryKeyValue(): String? = null

    abstract fun getInfoPage(): SuperPageLayout

    open fun getCrownInspectorTitle(): String {
        return ""
    }

    abstract fun updatePage()

    abstract fun save()

    fun supportsCrownAutoColors(): Boolean {
        return CrownAutoColorApplier.supports(this)
    }

    fun applyCrownAutoColors(palette: CrownAutoColorPalette, page: SuperPageLayout?): Boolean {
        return CrownAutoColorApplier.apply(this, palette, page)
    }

    abstract fun onElementDraw(canvas: Canvas)

    abstract fun onElementTouchEvent(event: MotionEvent): Boolean

    protected fun getPercent(value: Float, percent: Float): Float {
        return value / 100 * percent
    }
}
