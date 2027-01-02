package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Typeface
import android.util.TypedValue
import kotlin.math.roundToInt
import android.os.Build
import android.preference.PreferenceManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.limelight.utils.AppSwitchStyle

import com.limelight.Game
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.CrownConfigChoiceFactory
import com.limelight.binding.input.advance_setting.CrownConfigChoice
import com.limelight.binding.input.advance_setting.DirectConfigAction
import com.limelight.binding.input.advance_setting.DirectConfigSwitchState
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.binding.input.advance_setting.config.PageConfigController
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import com.limelight.binding.input.advance_setting.superpage.SuperPagesController

import java.util.ArrayList
import java.util.HashMap

class ElementController(private val controllerManager: ControllerManager, layout: FrameLayout, context: Context) {

    // 空按键
    private val context: Context = context
    private val game: Game? = context as? Game
    private val handler: Handler = Handler(Looper.getMainLooper())
    private var currentToast: Toast? = null
    private val directConfigSwitch = DirectConfigSwitchState()
    private var dispatchingElement: Element? = null

    private val pageDeviceController: PageDeviceController = controllerManager.pageDeviceController!!

    private var gamepadInputContext = GamepadInputContext()

    private val elementList = ArrayList<Element>()

    val elements: List<Element>
        get() = elementList
    private var elementIds: List<Long>? = null
    private var keyEventRunnableMap: MutableMap<Short, Runnable> = HashMap()
    private var mouseEventRunnableMap: MutableMap<Int, Runnable> = HashMap()
    private var elementsLayout: FrameLayout = layout
    private var mode: Mode = Mode.Normal
    private var returnToGameMenuAfterEdit: (() -> Unit)? = null
    private var pageEdit: SuperPageLayout
    private val bottomViewAmount: Int
    private var editGridView: EditGridView
    private lateinit var resizeOverlay: CrownResizeOverlayView
    private var editGridWidth = 1
    private var currentConfigId: Long = 0
    private var selectedElement: Element? = null
    private var gameVibrator = false
    private var buttonVibrator = false

    // 滚轮按住事件管理
    private var mouseScrollRunnableMap: MutableMap<Int, Runnable> = HashMap()
    private var alignmentSnapEnabled = true

    // 拖动编辑开关变量（默认直接拖动）
    private var dragEditEnabled = false

    val surfaceRenderer = CrownSurfaceRenderer()
    var materialTheme: CrownMaterialTheme = CrownMaterialTheme.current(context)
    private val historyManager = CrownEditHistoryManager()
    private val multiSelection = LinkedHashSet<Element>()
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    internal val displaySettings = CrownDisplaySettings(preferences) {
        elementList.forEach { it.invalidate() }
    }
    private val floatingToolbarController = CrownFloatingToolbarController(context, this)

    private var safeAreaEnabled: Boolean = CrownMaterialTheme.isSafeAreaEnabled(context)
    private var idleFadeEnabled: Boolean = CrownMaterialTheme.isIdleFadeEnabled(context)
    private var lastGeneratedElementId = 0L

    private var multiSelectMode = false
    private var multiDragStartCenters: Map<Element, Pair<Int, Int>> = emptyMap()
    private var multiDragBeforeSnapshot: List<ContentValues>? = null
    private var multiBatchBeforeSnapshot: List<ContentValues>? = null
    private var armedStyle: CrownElementStyle? = null
    private var tapToBindMode = false

    private var lastTapElement: Element? = null
    private var lastTapTimeMs = 0L
    private var hazardHapticElement: Element? = null
    private var gridSnapVisible = true
    private var anchorSizeListenerAttached = false

    private val idleFadeRunnable = Runnable {
        if (mode === Mode.Normal && idleFadeEnabled) {
            applyIdleFadeToElements(true)
        }
    }

    init {
        this.pageEdit = LayoutInflater.from(context).inflate(R.layout.page_edit, null) as SuperPageLayout
        (pageEdit.findViewById<View>(R.id.crown_page_title_text) as TextView)
            .setText(R.string.game_menu_edit_mode)
        (pageEdit.findViewById<View>(R.id.crown_page_subtitle) as TextView)
            .setText(R.string.crown_edit_toolbar_hint)
        pageEdit.findViewById<View>(R.id.crown_page_subtitle).setVisibility(View.VISIBLE)
        this.editGridView = EditGridView(context)
        this.resizeOverlay = CrownResizeOverlayView(context, this)
        this.editGridView.setMarqueeListener { left, top, right, bottom ->
            handleMarqueeFinished(left, top, right, bottom)
        }
        this.bottomViewAmount = elementsLayout.childCount
        this.alignmentSnapEnabled = preferences.getBoolean(PREF_CROWN_ALIGNMENT_SNAP_ENABLED, true)
        this.gridSnapVisible = alignmentSnapEnabled
        initEditPage()
    }

    interface SendEventHandler {
        fun sendEvent(down: Boolean)

        /**
         * Delivers a DigitalSwitchButton transition and identifies cleanup releases.
         * Existing handlers retain their normal press/release behavior by default.
         */
        fun sendDigitalSwitchEvent(down: Boolean, cleanup: Boolean) {
            sendEvent(down)
        }

        fun sendEvent(analog1: Int, analog2: Int)
    }

    enum class Mode {
        Normal,
        Edit,
        Select
    }

    class GamepadInputContext {
        @JvmField
        var inputMap: Short = 0x0000
        @JvmField
        var leftTrigger: Byte = 0x00
        @JvmField
        var rightTrigger: Byte = 0x00
        @JvmField
        var rightStickX: Short = 0x0000
        @JvmField
        var rightStickY: Short = 0x0000
        @JvmField
        var leftStickX: Short = 0x0000
        @JvmField
        var leftStickY: Short = 0x0000
    }

    class SnapResult(val centralX: Int, val centralY: Int)

    private class AxisSnap(center: Int) {
        private var center = center
        private var guideOffset = 0
        private var distance = Integer.MAX_VALUE
        private var matched = false

        fun consider(candidateCenter: Int, movingOffset: Int, targetGuide: Int, threshold: Int) {
            val candidateGuide = candidateCenter + movingOffset
            val candidateDistance = Math.abs(candidateGuide - targetGuide)
            if (candidateDistance > threshold || candidateDistance >= distance) {
                return
            }

            this.center = targetGuide - movingOffset
            guideOffset = movingOffset
            distance = candidateDistance
            matched = true
        }

        fun isMatched(): Boolean {
            return matched
        }

        fun getCenter(): Int {
            return center
        }

        fun getGuide(finalCenter: Int): Float {
            return if (matched) finalCenter + guideOffset.toFloat() else EditGridView.NO_GUIDE
        }
    }

    companion object {
        // 空按键
        private const val SPECIAL_KEY_NULL = "null"
        // 手柄左摇杆
        private const val SPECIAL_KEY_GAMEPAD_LEFT_STICK = "LS"
        // 手柄右摇杆
        private const val SPECIAL_KEY_GAMEPAD_RIGHT_STICK = "RS"
        // 手柄左触发器
        private const val SPECIAL_KEY_GAMEPAD_LEFT_TRIGGER = "lt"
        // 手柄右触发器
        private const val SPECIAL_KEY_GAMEPAD_RIGHT_TRIGGER = "rt"
        // 滚轮上滚
        private const val SPECIAL_KEY_MOUSE_SCROLL_UP = "SU"
        // 滚轮下滚
        private const val SPECIAL_KEY_MOUSE_SCROLL_DOWN = "SD"
        private const val SPECIAL_KEY_MOUSE_MODE_SWITCH = "MMS"
        private const val SPECIAL_KEY_CLASSIC_MOUSE_SWITCH = "CMS" // 经典鼠标
        private const val SPECIAL_KEY_TRACKPAD_MODE = "TPM"         // 触控板
        private const val SPECIAL_KEY_MULTI_TOUCH_MODE = "MTM"      // 多点触控
        private const val SPECIAL_KEY_MOUSE_ENABLE_SWITCH = "MES"
        private const val SPECIAL_KEY_PC_KEYBOARD_SWITCH = "PKS"
        private const val SPECIAL_KEY_ANDROID_KEYBOARD_SWITCH = "AKS"
        // 切换配置
        private const val SPECIAL_KEY_CONFIG_SWITCH = "CSW"
        private const val SPECIAL_KEY_PAN_ZOOM_MODE = "PZM"
        private const val SPECIAL_KEY_OPEN_GAME_MENU = "OGM"
        private const val SPECIAL_KEY_EDIT_MODE_SWITCH = "EMS" // 编辑模式
        private const val SPECIAL_KEY_MOUSE_MOVE_ONLY = "MMO" // 仅鼠标移动
        private const val SPECIAL_KEY_DS5_TOUCHPAD_CYCLE = "DSC" // DS5 触摸板 开/关

        private val CROWN_DETAIL_ACTION_BAR_TAG = "crown_detail_action_bar"
        private val CROWN_INSPECTOR_COMPACT_TAG = "crown_inspector_compact"
        private val PREF_CROWN_ALIGNMENT_SNAP_ENABLED = "crown_alignment_snap_enabled"
        private const val ALIGNMENT_SNAP_THRESHOLD_DP = 8
        private const val IDLE_FADE_TIMEOUT_MS = 3000L
        private const val IDLE_FADE_ALPHA = 0.32f

        private const val MOUSE_SCROLL_INITIAL_DELAY = 150 // 初始延迟（毫秒）
        private var MOUSE_SCROLL_REPEAT_INTERVAL = 100 // 重复间隔（毫秒）

        @JvmStatic
        fun setMouseScrollRepeatInterval(interval: Int) {
            MOUSE_SCROLL_REPEAT_INTERVAL = interval
        }
    }

    val superPagesController: SuperPagesController
        get() = controllerManager.superPagesController!!

    /**
     * 隐藏所有虚拟按键的容器。
     */
    fun hideAllElementsForTest() {
        if (elementsLayout != null) {
            elementsLayout.setVisibility(View.INVISIBLE)
        }
    }

    /**
     * 显示所有虚拟按键的容器。
     */
    fun showAllElementsForTest() {
        if (elementsLayout != null) {
            elementsLayout.setVisibility(View.VISIBLE)
        }
    }

    // 设置拖动编辑开关的方法
    fun setDragEditEnabled(enabled: Boolean) {
        this.dragEditEnabled = enabled
    }

    fun setSelectedElement(element: Element?) {
        if (selectedElement === element) return
        val previous = selectedElement
        selectedElement = element
        if (previous != null) previous.invalidate()
        if (element != null) element.invalidate()
        if (mode === Mode.Edit) {
            floatingToolbarController.refresh()
        }
    }

    fun getSelectedElement(): Element? = selectedElement

    fun isSelectedElement(element: Element): Boolean {
        return selectedElement === element
    }

    // 获取拖动编辑开关状态的方法
    fun isDragEditEnabled(): Boolean {
        return dragEditEnabled
    }

    fun setSafeAreaEnabled(enabled: Boolean) {
        safeAreaEnabled = enabled
        CrownMaterialTheme.setSafeAreaEnabled(context, enabled)
        editGridView.setSafeAreaEnabled(enabled)
        pageEdit.findViewById<SwitchCompat?>(R.id.page_edit_safe_area_switch)?.let { sw ->
            if (sw.isChecked != enabled) sw.isChecked = enabled
        }
        if (mode === Mode.Edit) {
            floatingToolbarController.refresh()
        }
    }

    fun setIdleFadeEnabled(enabled: Boolean) {
        idleFadeEnabled = enabled
        CrownMaterialTheme.setIdleFadeEnabled(context, enabled)
        handler.removeCallbacks(idleFadeRunnable)
        applyIdleFadeToElements(false)
        if (enabled && mode === Mode.Normal) {
            scheduleIdleFade()
        }
        pageEdit.findViewById<SwitchCompat?>(R.id.page_edit_idle_fade_switch)?.let { sw ->
            if (sw.isChecked != enabled) sw.isChecked = enabled
        }
        if (mode === Mode.Edit) {
            floatingToolbarController.refresh()
        }
    }

    fun notifyElementUserActivity() {
        handler.removeCallbacks(idleFadeRunnable)
        if (mode === Mode.Normal && idleFadeEnabled) {
            applyIdleFadeToElements(false)
            scheduleIdleFade()
        }
    }

    private fun scheduleIdleFade() {
        handler.removeCallbacks(idleFadeRunnable)
        if (idleFadeEnabled && mode === Mode.Normal) {
            handler.postDelayed(idleFadeRunnable, IDLE_FADE_TIMEOUT_MS)
        }
    }

    private fun applyIdleFadeToElements(fade: Boolean) {
        for (el in elementList) {
            if (el.visibility != View.VISIBLE) continue
            el.animate().cancel()
            if (fade) {
                el.animate().alpha(IDLE_FADE_ALPHA).setDuration(240L).start()
            } else {
                if (el.alpha != 1f) {
                    el.alpha = 1f
                }
            }
        }
    }

    private fun setAlignmentSnapEnabled(enabled: Boolean) {
        alignmentSnapEnabled = enabled
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(PREF_CROWN_ALIGNMENT_SNAP_ENABLED, enabled)
            .apply()
        if (!enabled) {
            clearAlignmentGuides()
        }
    }

    fun showToast(message: String) {
        if (currentToast != null) {
            currentToast!!.cancel()
        }
        currentToast = Toast.makeText(context, message, Toast.LENGTH_SHORT)
        currentToast!!.show()
    }

    private fun initEditPage() {
        pageEdit.findViewById<View>(R.id.page_edit_exit_edit_mode).setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View) {
                exitCrownEditMode()
            }
        })
        pageEdit.findViewById<View>(R.id.page_edit_auto_color_all).setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View) {
                applyCrownAutoColorsToAll()
            }
        })
        (pageEdit.findViewById<View>(R.id.page_edit_edit_grid_width) as NumberSeekbar).setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                editGridWidth = progress
                editGridView.setEditGridWidth(editGridWidth)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
            }
        })

        bindAddElementButton(R.id.page_edit_bundle_gamepad, null, CrownTemplateBundles.BundleType.GAMEPAD)
        bindAddElementButton(R.id.page_edit_bundle_fps, null, CrownTemplateBundles.BundleType.FPS)
        bindAddElementButton(R.id.page_edit_bundle_moba, null, CrownTemplateBundles.BundleType.MOBA)
        bindAddElementButton(R.id.page_edit_bundle_desktop, null, CrownTemplateBundles.BundleType.DESKTOP)

        bindAddElementButton(R.id.page_edit_add_digital_common_button,
            DigitalCommonButton.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_digital_switch_button,
            DigitalSwitchButton.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_digital_movable_button,
            DigitalMovableButton.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_pad,
            DigitalPad.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_mouse_stick_center,
            DigitalMovableButton.mouseStickInfo(dp(112), useHandle = false))
        bindAddElementButton(R.id.page_edit_add_mouse_stick,
            DigitalMovableButton.mouseStickInfo(dp(112), useHandle = true))
        bindAddElementButton(R.id.page_edit_add_mouse_pad,
            DigitalMovableButton.mousePadInfo(dp(168), dp(100)))
        bindAddElementButton(R.id.page_edit_add_analog_stick,
            AnalogStick.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_digital_stick,
            DigitalStick.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_invisible_analog_stick,
            InvisibleAnalogStick.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_invisible_digital_stick,
            InvisibleDigitalStick.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_simplify_performance,
            SimplifyPerformance.getInitialInfo(context))
        bindAddElementButton(R.id.page_edit_add_digital_combine_button,
            DigitalCombineButton.getInitialInfo(context))
        bindAddElementButton(R.id.page_edit_add_wheel_pad,
            WheelPad.getInitialInfo())
        bindAddElementButton(R.id.page_edit_add_group_button,
            GroupButton.getInitialInfo())
        val dragEditSwitch = pageEdit.findViewById<SwitchCompat?>(R.id.page_edit_drag_edit_switch)
        if (dragEditSwitch != null) {
            AppSwitchStyle.apply(dragEditSwitch)
            dragEditSwitch.isChecked = dragEditEnabled

            dragEditSwitch.setOnCheckedChangeListener(object : CompoundButton.OnCheckedChangeListener {
                override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
                    setDragEditEnabled(isChecked)
                    val message = if (isChecked) context.getString(R.string.crown_drag_hold) else context.getString(R.string.crown_drag_direct)
                    showToast(message)
                }
            })
        }
        val alignmentSnapSwitch = pageEdit.findViewById<SwitchCompat?>(R.id.page_edit_alignment_snap_switch)
        if (alignmentSnapSwitch != null) {
            AppSwitchStyle.apply(alignmentSnapSwitch)
            alignmentSnapSwitch.isChecked = alignmentSnapEnabled
            alignmentSnapSwitch.setOnCheckedChangeListener(object : CompoundButton.OnCheckedChangeListener {
                override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
                    setAlignmentSnapEnabled(isChecked)
                    val messageResId = if (isChecked)
                        R.string.crown_alignment_snap_enabled
                    else
                        R.string.crown_alignment_snap_disabled
                    showToast(context.getString(messageResId))
                }
            })
        }
        val safeAreaSwitch = pageEdit.findViewById<SwitchCompat?>(R.id.page_edit_safe_area_switch)
        if (safeAreaSwitch != null) {
            AppSwitchStyle.apply(safeAreaSwitch)
            safeAreaSwitch.isChecked = safeAreaEnabled
            safeAreaSwitch.setOnCheckedChangeListener { _, isChecked ->
                setSafeAreaEnabled(isChecked)
            }
        }
        val idleFadeSwitch = pageEdit.findViewById<SwitchCompat?>(R.id.page_edit_idle_fade_switch)
        if (idleFadeSwitch != null) {
            AppSwitchStyle.apply(idleFadeSwitch)
            idleFadeSwitch.isChecked = idleFadeEnabled
            idleFadeSwitch.setOnCheckedChangeListener { _, isChecked ->
                setIdleFadeEnabled(isChecked)
            }
        }
        displaySettings.bind(pageEdit)
        compactEditAddRows()
    }

    private fun compactEditAddRows() {
        reflowActionRows(
            intArrayOf(
                R.id.page_edit_bundle_gamepad,
                R.id.page_edit_bundle_fps,
                R.id.page_edit_bundle_moba,
                R.id.page_edit_bundle_desktop
            )
        )
        reflowActionRows(
            intArrayOf(
                R.id.page_edit_add_digital_common_button,
                R.id.page_edit_add_digital_switch_button,
                R.id.page_edit_add_digital_movable_button,
                R.id.page_edit_add_digital_combine_button,
                R.id.page_edit_add_pad,
                R.id.page_edit_add_digital_stick,
                R.id.page_edit_add_mouse_stick_center,
                R.id.page_edit_add_mouse_stick,
                R.id.page_edit_add_mouse_pad,
                R.id.page_edit_add_analog_stick,
                R.id.page_edit_add_invisible_analog_stick,
                R.id.page_edit_add_invisible_digital_stick,
                R.id.page_edit_add_group_button,
                R.id.page_edit_add_wheel_pad,
                R.id.page_edit_add_simplify_performance
            )
        )
    }

    private fun reflowActionRows(ids: IntArray) {
        val idSet = ids.toSet()
        val firstRow = ids.toList().firstNotNullOfOrNull { pageEdit.findViewById<View>(it) } ?: return
        val parent = firstRow.parent as? ViewGroup ?: return

        val runs = ArrayList<MutableList<View>>()
        var currentRun: MutableList<View>? = null
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.id in idSet) {
                if (currentRun == null) {
                    currentRun = ArrayList()
                    runs.add(currentRun)
                }
                currentRun.add(child)
            } else {
                currentRun = null
            }
        }

        for (run in runs) {
            if (run.size < 2) continue
            val insertIndex = parent.indexOfChild(run.first())
            for (row in run) parent.removeView(row)

            val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            var gridRow: LinearLayout? = null
            for ((index, row) in run.withIndex()) {
                if (index % 2 == 0) {
                    gridRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    grid.addView(gridRow, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) })
                }
                val params = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                    if (index % 2 == 0) marginEnd = dp(4) else marginStart = dp(4)
                }
                gridRow!!.addView(row, params)
            }
            parent.addView(grid, insertIndex, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
    }

    private fun bindAddElementButton(
        viewId: Int,
        template: ContentValues?,
        bundleType: CrownTemplateBundles.BundleType? = null
    ) {
        val view = pageEdit.findViewById<View>(viewId) ?: return
        view.setOnClickListener {
            if (bundleType != null) {
                applyTemplateBundle(bundleType)
                return@setOnClickListener
            }
            if (template == null) return@setOnClickListener
            val dbHelper = controllerManager.superConfigDatabaseHelper!!
            val before = historyManager.captureConfigSnapshot(dbHelper, currentConfigId)
            val cv = ContentValues(template)
            val elType = cv.getAsInteger(Element.COLUMN_INT_ELEMENT_TYPE)
            if (elType != Element.ELEMENT_TYPE_SIMPLIFY_PERFORMANCE) {
                materialTheme.applyColorsToContentValues(cv)
                if (cv.getAsInteger(Element.COLUMN_INT_ELEMENT_RADIUS) == 24) {
                    cv.put(Element.COLUMN_INT_ELEMENT_RADIUS, dp(14))
                }
            }
            val mergedExtras = HashMap<String, Any>()
            val rawExtras = cv.getAsString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES)
            if (!rawExtras.isNullOrBlank()) {
                runCatching {
                    val type = object : TypeToken<Map<String, Any>>() {}.type
                    Gson().fromJson<Map<String, Any>>(rawExtras, type)
                }.getOrNull()?.let { mergedExtras.putAll(it) }
            }
            mergedExtras[Element.CROWN_EXTRA_MATERIAL_PRESET] = materialTheme.id
            cv.put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, Gson().toJson(mergedExtras))
            val w = cv.getAsInteger(Element.COLUMN_INT_ELEMENT_WIDTH) ?: dp(56)
            val h = cv.getAsInteger(Element.COLUMN_INT_ELEMENT_HEIGHT) ?: dp(56)
            val (spawnX, spawnY) = findSmartSpawnCenter(w, h)
            cv.put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, spawnX)
            cv.put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, spawnY)
            val created = addElement(cv)
            val after = historyManager.captureConfigSnapshot(dbHelper, currentConfigId)
            historyManager.commitFullConfig(before, after, created.elementId)
            setSelectedElement(created)
            when (viewId) {
                R.id.page_edit_add_mouse_stick_center -> showToast(context.getString(R.string.crown_mouse_center_move_hint))
                R.id.page_edit_add_mouse_stick -> showToast(context.getString(R.string.crown_mouse_move_hint))
            }
            controllerManager.superPagesController?.let { pages ->
                pages.openNewPage(pages.pageNull)
            }
            floatingToolbarController.refresh()
        }
    }

    private fun applyTemplateBundle(bundleType: CrownTemplateBundles.BundleType) {
        val dbHelper = controllerManager.superConfigDatabaseHelper!!
        val before = historyManager.captureConfigSnapshot(dbHelper, currentConfigId)
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val canvasH = elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        val created = CrownTemplateBundles.applyBundle(
            type = bundleType,
            context = context,
            screenWidth = canvasW,
            screenHeight = canvasH,
            density = context.resources.displayMetrics.density,
            theme = materialTheme
        ) { cv -> addElement(cv) }
        if (created.isEmpty()) {
            showToast(context.getString(R.string.crown_bundle_canvas_too_small))
            return
        }
        for (element in created) {
            element.setCrownExtra(Element.CROWN_EXTRA_MATERIAL_PRESET, materialTheme.id)
            element.persistCrownExtras()
            element.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(dbHelper, currentConfigId)
        historyManager.commitFullConfig(before, after, created.lastOrNull()?.elementId)
        setSelectedElement(created.lastOrNull())
        controllerManager.superPagesController?.let { pages ->
            pages.openNewPage(pages.pageNull)
        }
        floatingToolbarController.refresh()
        val label = when (bundleType) {
            CrownTemplateBundles.BundleType.GAMEPAD -> context.getString(R.string.crown_bundle_gamepad)
            CrownTemplateBundles.BundleType.FPS -> context.getString(R.string.crown_bundle_fps)
            CrownTemplateBundles.BundleType.MOBA -> context.getString(R.string.crown_bundle_moba)
            CrownTemplateBundles.BundleType.DESKTOP -> context.getString(R.string.crown_bundle_desktop)
        }
        val added = context.getString(R.string.crown_bundle_added, label)
        if (bundleType == CrownTemplateBundles.BundleType.DESKTOP) {
            showToast(added + "\n" + context.getString(R.string.crown_mouse_move_hint))
        } else {
            showToast(added)
        }
    }

    private fun findSmartSpawnCenter(targetW: Int, targetH: Int): Pair<Int, Int> {
        val canvasW = (elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels)
        val canvasH = (elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels)
        val halfW = targetW / 2
        val halfH = targetH / 2
        val startX = (canvasW / 2).coerceIn(halfW, (canvasW - halfW).coerceAtLeast(halfW))
        val startY = (canvasH / 2).coerceIn(halfH, (canvasH - halfH).coerceAtLeast(halfH))
        val pad = dp(10)
        val step = dp(36).coerceAtLeast(24)

        fun collides(cx: Int, cy: Int): Boolean {
            val l = cx - halfW - pad
            val r = cx + halfW + pad
            val t = cy - halfH - pad
            val b = cy + halfH + pad
            for (el in elementList) {
                if (el.visibility != View.VISIBLE) continue
                val elL = el.getElementCentralX() - el.getElementWidth() / 2
                val elR = el.getElementCentralX() + el.getElementWidth() / 2
                val elT = el.getElementCentralY() - el.getElementHeight() / 2
                val elB = el.getElementCentralY() + el.getElementHeight() / 2
                if (l < elR && r > elL && t < elB && b > elT) {
                    return true
                }
            }
            return false
        }

        fun snapX(x: Int) = editGridHandle(x).coerceIn(halfW, (canvasW - (targetW - halfW)).coerceAtLeast(halfW))
        fun snapY(y: Int) = editGridHandle(y).coerceIn(halfH, (canvasH - (targetH - halfH)).coerceAtLeast(halfH))
        val center = Pair(snapX(startX), snapY(startY))
        if (!collides(center.first, center.second)) return center
        for (ring in 1..6) {
            for (dxRing in -ring..ring) {
                for (dyRing in -ring..ring) {
                    if (Math.abs(dxRing) != ring && Math.abs(dyRing) != ring) continue
                    val cx = snapX(startX + dxRing * step)
                    val cy = snapY(startY + dyRing * step)
                    if (!collides(cx, cy)) {
                        return Pair(cx, cy)
                    }
                }
            }
        }
        return center
    }

    private fun exitCrownEditMode() {
        if (mode !== Mode.Edit) return
        val returnToGameMenu = returnToGameMenuAfterEdit
        returnToGameMenuAfterEdit = null
        changeMode(Mode.Normal)
        val activeGame = game
        if (activeGame != null) {
            controllerManager.pageSuperMenuController!!.open()
        }
        val pages = controllerManager.superPagesController!!
        if (returnToGameMenu != null) {
            activeGame?.setcurrentBackKeyMenu(Game.BackKeyMenuMode.GAME_MENU)
            returnToGameMenu()
            return
        }
        if (activeGame == null) return
        val returnMode = if (activeGame.getCurrentBackKeyMenuMode() === Game.BackKeyMenuMode.NO_MENU)
            Game.BackKeyMenuMode.GAME_MENU else Game.BackKeyMenuMode.CROWN_MODE
        activeGame.setcurrentBackKeyMenu(returnMode)
        if (pages.pageNow === pages.pageNull) {
            handler.post {
                if (mode === Mode.Normal && pages.pageNow === pages.pageNull &&
                    activeGame.getCurrentBackKeyMenuMode() === returnMode) pages.returnOperation()
            }
        }
    }

    fun dispose() {
        handler.removeCallbacksAndMessages(null)
        removeAllElementsOnScreen()
    }

    fun getHandler(): Handler {
        return handler
    }

    fun beginElementEvent(element: Element, action: Int) {
        dispatchingElement = element
        if (action == MotionEvent.ACTION_DOWN) directConfigSwitch.begin(element)
    }

    fun endElementEvent(element: Element, action: Int) {
        dispatchingElement = null
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            directConfigSwitch.finish(element, action == MotionEvent.ACTION_CANCEL)
        }
    }

    fun cancelDirectConfigSwitch() {
        directConfigSwitch.reset()
    }

    fun finishStreamTouch(action: Int) {
        if (action == MotionEvent.ACTION_CANCEL) {
            directConfigSwitch.reset()
        } else if (action == MotionEvent.ACTION_UP) {
            val target = directConfigSwitch.takeCompletedTarget()
            val activeGame = game
            if (target != null && activeGame != null && !activeGame.isFinishing && !activeGame.isDestroyed
                && mode === Mode.Normal && elementsLayout.isAttachedToWindow) {
                controllerManager.pageConfigController!!.switchDirectlyToConfig(target)
            }
        }
    }

    fun loadAllElement(configId: Long) {
        directConfigSwitch.reset()
        val profileChanged = currentConfigId != configId
        if (profileChanged) {
            historyManager.clear()
            multiSelectMode = false
            armedStyle = null
            tapToBindMode = false
            editGridView.setMarqueeEnabled(false)
            floatingToolbarController.dismissPopovers()
            if (mode === Mode.Edit) {
                controllerManager.superPagesController?.let { pages ->
                    if (pages.pageNow !== pageEdit) pages.openNewPage(pages.pageNull)
                }
            }
        }
        multiSelection.clear()
        selectedElement = null
        lastTapElement = null
        lastTapTimeMs = 0L
        hazardHapticElement = null
        multiDragStartCenters = emptyMap()
        multiDragBeforeSnapshot = null
        multiBatchBeforeSnapshot = null
        clearAlignmentGuides()
        currentConfigId = configId
        removeAllElementsOnScreen()
        elementIds = controllerManager.superConfigDatabaseHelper!!.queryAllElementIds(configId)

        // 用于在第二阶段链接关系的 GroupButton 列表
        val groupButtonsToLink = ArrayList<GroupButton>()

        // --- 阶段一：创建所有 Element 对象 ---
        // 遍历所有 elementId，不区分类型，统一调用 loadElement 创建对象
        for (elementId in elementIds!!) {
            val newElement = loadElement(elementId)

            // 如果创建的是一个 GroupButton，将其添加到待链接列表
            if (newElement is GroupButton) {
                groupButtonsToLink.add(newElement as GroupButton)
            }
        }

        // --- 阶段二：链接 GroupButton 的子元素 ---
        // 此时，`elementList` 列表已经包含了当前配置下的所有 Element 对象
        for (gb in groupButtonsToLink) {
            // 调用我们将在 GroupButton 类中添加的新方法
            gb.linkChildElements(elementList)
        }

        applyIdleFadeToElements(false)
        if (mode === Mode.Normal && idleFadeEnabled) {
            scheduleIdleFade()
        }
        if (!anchorSizeListenerAttached) {
            anchorSizeListenerAttached = true
            elementsLayout.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    view: View,
                    left: Int, top: Int, right: Int, bottom: Int,
                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
                ) {
                    if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                        if (mode == Mode.Normal) {
                            elementList.forEach {
                                when (it) {
                                    is GroupButton -> it.releaseLatchedInput()
                                    is DigitalMovableButton -> it.resetMouseStickPosition()
                                }
                            }
                        }
                        applyStoredAnchors()
                    }
                }
            })
        }
        elementsLayout.post { applyStoredAnchors() }
        if (mode === Mode.Edit) floatingToolbarController.onElementDragFinished()
    }

    /**
     * Re-derives runtime geometry from the stored basis. This never writes back to the
     * database: a transient canvas (e.g. before the window rotates) can only misplace
     * elements for that frame, and the next size change restores them.
     */
    private fun applyStoredAnchors() {
        val canvasW = elementsLayout.width
        val canvasH = elementsLayout.height
        if (canvasW <= 0 || canvasH <= 0) return
        for (element in elementList) {
            if (element.crownExtraInt(Element.CROWN_EXTRA_REF_WIDTH) <= 0) {
                element.persistCrownLayoutExtras()
            } else {
                element.applyStoredCrownAnchor(canvasW, canvasH)
            }
        }
    }

    private fun elementAddIndex(listIndex: Int): Int {
        val gridOffset = if (editGridView.parent === elementsLayout) 1 else 0
        return listIndex + bottomViewAmount + gridOffset
    }

    private fun nextUniqueElementId(): Long {
        val now = System.currentTimeMillis()
        lastGeneratedElementId = if (now > lastGeneratedElementId) now else lastGeneratedElementId + 1
        while (findElementById(lastGeneratedElementId) != null) {
            lastGeneratedElementId++
        }
        return lastGeneratedElementId
    }

    fun addElement(contentValues: ContentValues): Element {
        val configId = controllerManager.pageConfigController!!.currentConfigId
        val elementId = nextUniqueElementId()
        contentValues.put(Element.COLUMN_LONG_CONFIG_ID, configId)
        contentValues.put(Element.COLUMN_LONG_ELEMENT_ID, elementId)
        controllerManager.superConfigDatabaseHelper!!.insertElement(contentValues)

        val element = loadElement(elementId)
        element.persistCrownLayoutExtras()
        return element
    }

    fun updateElement(elementId: Long, contentValues: ContentValues) {
        controllerManager.superConfigDatabaseHelper!!.updateElement(currentConfigId, elementId, contentValues)
    }

    fun deleteElement(element: Element) {
        if (element !in elementList) return
        controllerManager.superConfigDatabaseHelper!!.deleteElement(currentConfigId, element.elementId!!)
        detachElement(element)
        elementList.remove(element)
    }

    private fun removeAllElementsOnScreen() {
        for (element in elementList) detachElement(element)
        elementList.clear()
    }

    private fun detachElement(element: Element) {
        element.releaseLatchedInput()
        elementsLayout.removeView(element)
    }

    private fun loadElement(elementId: Long): Element {
        val attributesMap = controllerManager.superConfigDatabaseHelper!!.queryAllElementAttributes(currentConfigId, elementId)
        val type = (attributesMap.get(Element.COLUMN_INT_ELEMENT_TYPE) as Long).toInt()
        val element: Element = when (type) {
            Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON -> DigitalCommonButton(attributesMap,
                this,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_DIGITAL_SWITCH_BUTTON -> DigitalSwitchButton(attributesMap,
                this,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_DIGITAL_MOVABLE_BUTTON -> DigitalMovableButton(attributesMap,
                this,
                controllerManager.touchController!!,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_GROUP_BUTTON -> GroupButton(attributesMap,
                this,
                pageDeviceController,
                controllerManager.superPagesController!!,
                context)
            Element.ELEMENT_TYPE_DIGITAL_PAD -> DigitalPad(attributesMap,
                this,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_ANALOG_STICK -> AnalogStick(attributesMap,
                this,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_DIGITAL_STICK -> DigitalStick(attributesMap,
                this,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_INVISIBLE_ANALOG_STICK -> InvisibleAnalogStick(attributesMap,
                this,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_INVISIBLE_DIGITAL_STICK -> InvisibleDigitalStick(attributesMap,
                this,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_SIMPLIFY_PERFORMANCE -> SimplifyPerformance(attributesMap,
                this,
                context)
            Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON -> DigitalCombineButton(attributesMap,
                this,
                pageDeviceController,
                context)
            Element.ELEMENT_TYPE_WHEEL_PAD -> WheelPad(attributesMap,
                this,
                pageDeviceController,
                context)
            else -> DigitalCommonButton(attributesMap,
                this,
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

        //对element的层级进行排序
        for (i in 0..elementList.size) {
            if (i == elementList.size) {
                elementList.add(i, element)
                elementsLayout.addView(element, elementAddIndex(i), layoutParams)
                break
            }
            val elementExist = elementList[i]
            if (elementExist.elementId!! + (elementExist.layer.toLong() shl 48) > element.elementId!! + (element.layer.toLong() shl 48)) {
                elementList.add(i, element)
                elementsLayout.addView(element, elementAddIndex(i), layoutParams)
                break
            }
        }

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
        //对element的层级进行排序
        for (i in 0..elementList.size) {
            if (i == elementList.size) {
                elementList.add(i, element)
                elementsLayout.addView(element, elementAddIndex(i), layoutParams)
                break
            }
            val elementExist = elementList[i]
            if (elementExist.elementId!! + (elementExist.layer.toLong() shl 48) > element.elementId!! + (element.layer.toLong() shl 48)) {
                elementList.add(i, element)
                elementsLayout.addView(element, elementAddIndex(i), layoutParams)
                break
            }
        }
    }

    fun editGridHandle(position: Int): Int {
        return position - position % editGridWidth
    }

    fun snapElementPosition(movingElement: Element?, candidateCentralX: Int, candidateCentralY: Int): SnapResult {
        val snappedCentralX = editGridHandle(candidateCentralX)
        val snappedCentralY = editGridHandle(candidateCentralY)
        if (mode !== Mode.Edit || !alignmentSnapEnabled || movingElement == null || elementsLayout == null) {
            clearAlignmentGuides()
            return SnapResult(snappedCentralX, snappedCentralY)
        }

        val threshold = dp(ALIGNMENT_SNAP_THRESHOLD_DP)
        val xSnap = AxisSnap(snappedCentralX)
        val ySnap = AxisSnap(snappedCentralY)

        val halfWidth = movingElement.getElementWidth() / 2
        val halfHeight = movingElement.getElementHeight() / 2
        val movingXOffsets = intArrayOf(-halfWidth, 0, halfWidth)
        val movingYOffsets = intArrayOf(-halfHeight, 0, halfHeight)

        val layoutWidth = elementsLayout.width
        val layoutHeight = elementsLayout.height
        if (layoutWidth > 0) {
            considerAxisGuides(xSnap, snappedCentralX, movingXOffsets, intArrayOf(0, layoutWidth / 2, layoutWidth), threshold)
        }
        if (layoutHeight > 0) {
            considerAxisGuides(ySnap, snappedCentralY, movingYOffsets, intArrayOf(0, layoutHeight / 2, layoutHeight), threshold)
        }

        for (element in elementList) {
            if (element === movingElement || element.visibility != View.VISIBLE) {
                continue
            }

            val elementHalfWidth = element.getElementWidth() / 2
            val elementHalfHeight = element.getElementHeight() / 2
            val elementCentralX = element.getElementCentralX()
            val elementCentralY = element.getElementCentralY()
            considerAxisGuides(
                xSnap,
                snappedCentralX,
                movingXOffsets,
                intArrayOf(elementCentralX - elementHalfWidth, elementCentralX, elementCentralX + elementHalfWidth),
                threshold
            )
            considerAxisGuides(
                ySnap,
                snappedCentralY,
                movingYOffsets,
                intArrayOf(elementCentralY - elementHalfHeight, elementCentralY, elementCentralY + elementHalfHeight),
                threshold
            )
        }

        val finalCentralX = if (xSnap.isMatched()) xSnap.getCenter() else snappedCentralX
        val finalCentralY = if (ySnap.isMatched()) ySnap.getCenter() else snappedCentralY
        updateAlignmentGuides(xSnap.getGuide(finalCentralX), ySnap.getGuide(finalCentralY))
        return SnapResult(finalCentralX, finalCentralY)
    }

    fun clearAlignmentGuides() {
        editGridView.clearAlignmentGuides()
    }

    private fun considerAxisGuides(snap: AxisSnap,
                                   movingCenter: Int,
                                   movingOffsets: IntArray,
                                   targetGuides: IntArray,
                                   threshold: Int) {
        for (movingOffset in movingOffsets) {
            for (targetGuide in targetGuides) {
                snap.consider(movingCenter, movingOffset, targetGuide, threshold)
            }
        }
    }

    private fun updateAlignmentGuides(verticalGuide: Float, horizontalGuide: Float) {
        editGridView.setAlignmentGuides(verticalGuide, horizontalGuide)
    }

    fun isInfoPageVisible(): Boolean {
        val pages = controllerManager.superPagesController ?: return false
        return pages.pageNow !== pages.pageNull && pages.pageNow !== pageEdit
    }

    fun toggleInfoPage(elementSettingPage: SuperPageLayout) {
        if (elementSettingPage !== controllerManager.superPagesController!!.pageNull) {
            selectedElement?.let { owner ->
                elementSettingPage.setTag(R.id.crown_auto_color_owner, owner)
            }
        }
        if (elementSettingPage === controllerManager.superPagesController!!.pageNow) {
            controllerManager.superPagesController!!.openNewPage(
                controllerManager.superPagesController!!.pageNull)
        } else {
            bindCrownInspectorHeader(elementSettingPage, selectedElement)
            bindCrownInspectorPreview(elementSettingPage, selectedElement)
            applyCrownDetailStyle(elementSettingPage)
            compactCrownInspector(elementSettingPage)
            promoteCrownDetailActions(elementSettingPage)
            floatingToolbarController.dismissPopovers()
            positionCrownDetailPageAwayFromOwner(elementSettingPage)
            controllerManager.superPagesController!!.openNewPage(elementSettingPage)
            floatingToolbarController.refresh()
            elementSettingPage.setPageReturnListener(object : SuperPageLayout.ReturnListener {
                override fun returnCallBack() {
                    controllerManager.superPagesController!!.openNewPage(controllerManager.superPagesController!!.pageNull)
                    floatingToolbarController.refresh()
                }
            })
        }
    }

    private fun bindCrownInspectorHeader(page: SuperPageLayout, element: Element?) {
        val title = page.findViewById<TextView>(R.id.crown_page_title_text)
        if (title != null && element != null) {
            val titleText = element.getCrownInspectorTitle()
            if (!titleText.isEmpty()) {
                title.text = titleText
            }
        }
        val headerRow = title?.parent as? ViewGroup ?: return
        if (headerRow.findViewWithTag<View>("crown_inspector_close") == null) {
            val close = TextView(context).apply {
                text = "×"
                tag = "crown_inspector_close"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(context.resources.getColor(R.color.crown_text_secondary))
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = context.getString(R.string.crown_back)
                setOnClickListener {
                    controllerManager.superPagesController!!.openNewPage(controllerManager.superPagesController!!.pageNull)
                    floatingToolbarController.refresh()
                }
            }
            headerRow.addView(close, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
    }

    private fun bindCrownInspectorPreview(page: SuperPageLayout, element: Element?) {
        if (element == null) {
            return
        }
        var preview = page.findViewById<CrownInspectorPreviewView>(R.id.crown_inspector_preview_view)
        if (preview == null) {
            val scrollView = findCrownDetailScrollView(page) ?: return
            val rootContainer = scrollView.getChildAt(0) as? ViewGroup ?: return
            preview = CrownInspectorPreviewView(context)
            preview.id = R.id.crown_inspector_preview_view
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64)
            ).apply { bottomMargin = dp(8) }
            rootContainer.addView(preview, 0, params)
        }
        preview.bind(element)
    }

    /**
     * The element pages remain the source of truth for their bindings, but their
     * original XML is intentionally verbose. Reflow consecutive numeric controls
     * into compact two-column rows at runtime so every element type gets the same
     * Inspector density without duplicating 13 page layouts.
     */
    private fun compactCrownInspector(page: SuperPageLayout) {
        val scrollView = findCrownDetailScrollView(page)
        if (scrollView == null || CROWN_INSPECTOR_COMPACT_TAG == scrollView.tag
            || scrollView.getChildAt(0) !is ViewGroup) {
            return
        }

        scrollView.setClipToPadding(false)
        scrollView.setFillViewport(false)
        val night = isNightMode()
        if (night) {
            scrollView.setBackgroundResource(R.drawable.crown_inspector_panel_bg)
        }
        scrollView.setPadding(
            scrollView.paddingLeft,
            Math.max(scrollView.paddingTop, dp(8)),
            scrollView.paddingRight,
            Math.max(scrollView.paddingBottom, dp(82))
        )
        val rootContainer = scrollView.getChildAt(0) as ViewGroup
        if (night) {
            for (i in 0 until rootContainer.childCount) {
                val child = rootContainer.getChildAt(i)
                if (child.background != null && child.findViewById<View>(R.id.crown_page_title_text) == null) {
                    child.setBackgroundResource(R.drawable.crown_inspector_card_bg)
                }
            }
        }
        compactNumberSeekbars(rootContainer)
        setupInspectorBatchStyleBar(page, rootContainer)
        setupInspectorL1Tools(page, rootContainer)
        setupInspectorAdvancedDisclosure(rootContainer)
        scrollView.tag = CROWN_INSPECTOR_COMPACT_TAG
    }

    private fun setupInspectorL1Tools(page: SuperPageLayout, rootContainer: ViewGroup) {
        val owner = getCrownAutoColorOwner(page) ?: selectedElement ?: return
        val quickCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(
                if (isNightMode()) R.drawable.crown_inspector_card_bg else R.drawable.crown_config_section_bg
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        val opacityRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        val opacityLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(context.resources.getColor(R.color.crown_text_primary))
            setTypeface(typeface, Typeface.BOLD)
        }
        var opacitySnapshot: ContentValues? = null
        var trackingOpacity = false
        val opacitySeek = SeekBar(context).apply {
            max = 90
            val accent = ColorStateList.valueOf(context.resources.getColor(R.color.ui_shell_accent))
            progressTintList = accent
            thumbTintList = accent
            val current = owner.getOverallOpacityPercent() ?: 100
            progress = (current - 10).coerceIn(0, max)
            opacityLabel.text = context.getString(R.string.crown_popover_opacity) + ": $current%"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    trackingOpacity = true
                    opacitySnapshot = captureSnapshot(owner)
                }

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val before = if (trackingOpacity) null else captureSnapshot(owner)
                    val percent = (progress + 10).coerceIn(10, 100)
                    owner.setOverallOpacityPercent(percent)
                    opacityLabel.text = context.getString(R.string.crown_popover_opacity) + ": $percent%"
                    if (!trackingOpacity) saveOpacity(before)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    trackingOpacity = false
                    saveOpacity(opacitySnapshot)
                    opacitySnapshot = null
                }

                private fun saveOpacity(before: ContentValues?) {
                    owner.updatePage()
                    owner.save()
                    commitElementChange(owner, before)
                }
            })
        }
        opacityRow.addView(opacityLabel, LinearLayout.LayoutParams(dp(78), ViewGroup.LayoutParams.WRAP_CONTENT))
        opacityRow.addView(opacitySeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        quickCard.addView(opacityRow)

        if (owner.getCrownStyle()?.radius != null) {
            val radiusRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(6))
            }
            val radiusLabel = TextView(context).apply {
                text = context.getString(R.string.crown_popover_radius)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(context.resources.getColor(R.color.crown_text_secondary))
            }
            radiusRow.addView(radiusLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val presets = listOf(
                0 to R.string.crown_radius_sharp,
                1 to R.string.crown_radius_pill,
                2 to R.string.crown_radius_round
            )
            for ((preset, labelRes) in presets) {
                val chip = createCrownTextActionButton(context.getString(labelRes), false) {
                    val before = captureSnapshot(owner)
                    owner.setRoundedPreset(preset)
                    owner.updatePage()
                    owner.save()
                    commitElementChange(owner, before)
                }
                radiusRow.addView(chip, LinearLayout.LayoutParams(dp(52), dp(30)).apply { marginStart = dp(4) })
            }
            quickCard.addView(radiusRow)
        }

        if (owner.supportsCrownIcon()) {
            val iconButton = createCrownTextActionButton(
                context.getString(R.string.crown_ctx_icon) + "…", false
            ) {
                setSelectedElement(owner)
                floatingToolbarController.showIconPicker()
            }
            quickCard.addView(iconButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)
            ).apply { bottomMargin = dp(8) })
        }
        rootContainer.addView(quickCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
    }

    private fun setupInspectorBatchStyleBar(page: SuperPageLayout, rootContainer: ViewGroup) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        val sameTypeBtn = createCrownTextActionButton(
            context.getString(R.string.crown_inspector_apply_same_type),
            false
        ) {
            val owner = getCrownAutoColorOwner(page) ?: selectedElement ?: return@createCrownTextActionButton
            applyStyleToAll(owner, sameTypeOnly = true)
        }
        val allBtn = createCrownTextActionButton(
            context.getString(R.string.crown_inspector_apply_all),
            false
        ) {
            val owner = getCrownAutoColorOwner(page) ?: selectedElement ?: return@createCrownTextActionButton
            applyStyleToAll(owner, sameTypeOnly = false)
        }
        row.addView(sameTypeBtn, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
        row.addView(allBtn, LinearLayout.LayoutParams(0, dp(38), 1f))
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(
                if (isNightMode()) R.drawable.crown_inspector_card_bg else R.drawable.crown_config_section_bg
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(row)
        }
        rootContainer.addView(card, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
    }

    private fun setupInspectorAdvancedDisclosure(rootContainer: ViewGroup) {
        val advancedTargets = ArrayList<View>()
        val colorHeaderLabels = listOf(
            context.getString(R.string.page_section_color_config),
            context.getString(R.string.page_section_border_color)
        )

        for (i in 0 until rootContainer.childCount) {
            val card = rootContainer.getChildAt(i)
            val isColorCard = colorHeaderLabels.any { containsTextMatch(card, it) }
            if (isColorCard) {
                advancedTargets.add(card)
            } else {
                collectColorRowTargets(card, card, advancedTargets)
                collectSecondaryRowTargets(card, advancedTargets)
            }
        }

        if (advancedTargets.isEmpty()) return

        val advancedContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(
                if (isNightMode()) R.drawable.crown_inspector_card_bg else R.drawable.crown_config_section_bg
            )
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
        }
        var pendingRow: LinearLayout? = null
        for (target in advancedTargets.toList()) {
            val parent = target.parent as? ViewGroup ?: continue
            val isCardLike = target is ViewGroup && target.background != null
            val isPair = target is LinearLayout && target.orientation == LinearLayout.HORIZONTAL &&
                target.childCount == 2 &&
                (0 until target.childCount).all { target.getChildAt(it) is NumberSeekbar }
            parent.removeView(target)
            pruneEmptyContainers(parent, rootContainer)
            if (isCardLike) {
                target.setBackgroundColor(0x00000000)
            }
            if (isCardLike || isPair) {
                pendingRow = null
                advancedContainer.addView(target, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) })
            } else {
                var row = pendingRow
                if (row == null) {
                    row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                    }
                    advancedContainer.addView(row, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) })
                    pendingRow = row
                }
                row.addView(target, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (row.childCount == 0) marginEnd = dp(6)
                })
                if (row.childCount >= 2) pendingRow = null
            }
        }
        pendingRow = null
        if (advancedContainer.childCount == 0) return

        var expanded = false
        val toggleView = TextView(context).apply {
            text = "▸ " + context.getString(R.string.crown_inspector_advanced)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(context.resources.getColor(R.color.crown_text_secondary))
            setBackgroundResource(
                if (isNightMode()) R.drawable.crown_inspector_card_bg else R.drawable.crown_config_section_bg
            )
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                expanded = !expanded
                text = (if (expanded) "▾ " else "▸ ") + context.getString(R.string.crown_inspector_advanced)
                advancedContainer.visibility = if (expanded) View.VISIBLE else View.GONE
            }
        }
        rootContainer.addView(toggleView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        rootContainer.addView(advancedContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        hideEmptySectionCards(rootContainer, setOf(toggleView, advancedContainer))
    }

    private fun hasMeaningfulContent(view: View): Boolean {
        if (view.visibility != View.VISIBLE) return false
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasMeaningfulContent(view.getChildAt(i))) return true
            }
            return false
        }
        if (view is TextView || view is ImageView) return true
        val height = view.layoutParams?.height ?: 0
        return height > dp(2)
    }

    private fun hideEmptySectionCards(rootContainer: ViewGroup, except: Set<View>) {
        for (i in 0 until rootContainer.childCount) {
            val card = rootContainer.getChildAt(i)
            if (card in except || card.visibility != View.VISIBLE || card is TextView) continue
            if (card.findViewById<View>(R.id.crown_page_title_text) != null) continue
            if (card.findViewById<View>(R.id.crown_inspector_preview_view) != null) continue
            if (card.background == null) continue
            var content = false
            if (card is ViewGroup) {
                for (j in 0 until card.childCount) {
                    val child = card.getChildAt(j)
                    if (child is com.limelight.binding.input.advance_setting.superpage.CrownSectionTextView) {
                        continue
                    }
                    if (hasMeaningfulContent(child)) {
                        content = true
                        break
                    }
                }
            }
            card.visibility = if (content) View.VISIBLE else View.GONE
        }
    }

    private fun containsTextMatch(view: View, label: String): Boolean {
        if (view is TextView && view.text != null && view.text.toString() == label) {
            return true
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (containsTextMatch(view.getChildAt(i), label)) return true
            }
        }
        return false
    }

    private fun resourceEntryName(view: View): String {
        if (view.id == View.NO_ID) return ""
        return try {
            context.resources.getResourceEntryName(view.id)
        } catch (_: Resources.NotFoundException) {
            ""
        }
    }

    private fun isInputView(view: View): Boolean {
        return view is NumberSeekbar || view is EditText || view is Button || view is SwitchCompat
    }

    private fun inputCounts(view: View): Pair<Int, Int> {
        var total = 0
        var color = 0
        fun visit(v: View) {
            if (isInputView(v)) {
                total++
                if (resourceEntryName(v).contains("color")) color++
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) visit(v.getChildAt(i))
            }
        }
        visit(view)
        return Pair(total, color)
    }

    private fun collectColorRowTargets(view: View, card: View, out: MutableList<View>) {
        if (isInputView(view) && resourceEntryName(view).contains("color")) {
            var target: View = view
            var parent = view.parent as? ViewGroup
            while (parent != null && parent !== card) {
                val (total, color) = inputCounts(parent)
                if (total == 0 || total != color) break
                target = parent
                parent = parent.parent as? ViewGroup
            }
            if (!out.contains(target)) out.add(target)
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectColorRowTargets(view.getChildAt(i), card, out)
            }
        }
    }

    private fun isSecondarySeekbar(view: View): Boolean {
        if (view !is NumberSeekbar || view.id == View.NO_ID) return false
        val idName = try {
            context.resources.getResourceEntryName(view.id)
        } catch (_: Resources.NotFoundException) {
            ""
        }
        return idName.endsWith("_central_x") ||
            idName.endsWith("_central_y") ||
            idName.endsWith("_thick") ||
            idName.endsWith("_layer")
    }

    private fun collectSecondaryRowTargets(view: View, out: MutableList<View>) {
        if (view is NumberSeekbar) {
            if (isSecondarySeekbar(view)) {
                val parent = view.parent as? LinearLayout
                if (parent != null && parent.orientation == LinearLayout.HORIZONTAL &&
                    parent.childCount in 1..2 &&
                    (0 until parent.childCount).all { isSecondarySeekbar(parent.getChildAt(it)) }) {
                    if (!out.contains(parent)) out.add(parent)
                } else if (!out.contains(view)) {
                    out.add(view)
                }
            }
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectSecondaryRowTargets(view.getChildAt(i), out)
            }
        }
    }

    private fun pruneEmptyContainers(start: ViewGroup, root: ViewGroup) {
        var parent: ViewGroup? = start
        while (parent != null && parent !== root) {
            if (parent.childCount != 0) break
            val grand = parent.parent as? ViewGroup ?: break
            grand.removeView(parent)
            parent = grand
        }
    }

    private fun compactNumberSeekbars(parent: ViewGroup) {
        var i = 0
        while (i < parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is NumberSeekbar) {
                val start = i
                val seekbars = ArrayList<NumberSeekbar>()
                while (i < parent.childCount && parent.getChildAt(i) is NumberSeekbar) {
                    seekbars.add(parent.getChildAt(i) as NumberSeekbar)
                    i++
                }
                for (seekbar in seekbars) {
                    seekbar.setCompactMode(true)
                }

                if (seekbars.size >= 2) {
                    parent.removeViews(start, seekbars.size)
                    var insertAt = start
                    for (offset in 0 until seekbars.size step 2) {
                        val row = LinearLayout(context)
                        row.orientation = LinearLayout.HORIZONTAL
                        row.gravity = Gravity.CENTER_VERTICAL
                        val rowParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
                        if (insertAt > 0) {
                            rowParams.topMargin = dp(2)
                        }

                        val first = seekbars[offset]
                        val firstParams = LinearLayout.LayoutParams(
                            0, dp(40), 1f)
                        firstParams.marginEnd = dp(4)
                        row.addView(first, firstParams)

                        if (offset + 1 < seekbars.size) {
                            val second = seekbars[offset + 1]
                            val secondParams = LinearLayout.LayoutParams(
                                0, dp(40), 1f)
                            secondParams.marginStart = dp(4)
                            row.addView(second, secondParams)
                        }
                        parent.addView(row, (if (insertAt++ == start) start else insertAt - 1), rowParams)
                    }
                    i = start + (seekbars.size + 1) / 2
                }
                continue
            }

            if (child is ViewGroup && "crown_inspector_preview" != child.tag) {
                compactNumberSeekbars(child as ViewGroup)
            }
            i++
        }
    }

    private fun positionCrownDetailPageAwayFromOwner(page: SuperPageLayout) {
        val owner = getCrownAutoColorOwner(page) ?: return
        if (owner.width <= 0) {
            return
        }

        val location = IntArray(2)
        owner.getLocationOnScreen(location)
        val ownerCenterX = location[0] + owner.width / 2f
        val screenWidth = context.resources.displayMetrics.widthPixels
        val targetPosition = if (ownerCenterX > screenWidth / 2f)
            SuperPagesController.BoxPosition.Left
        else
            SuperPagesController.BoxPosition.Right
        controllerManager.superPagesController!!.setPosition(targetPosition)
    }

    private fun promoteCrownDetailActions(page: SuperPageLayout) {
        if (page.findViewWithTag<View>(CROWN_DETAIL_ACTION_BAR_TAG) != null) {
            return
        }

        val actionButtons = ArrayList<Button>()
        collectCrownActionButtons(page, actionButtons)
        val autoColorOwner = getCrownAutoColorOwner(page)
        val supportsAutoColor = autoColorOwner != null && autoColorOwner.supportsCrownAutoColors()
        val copyButton = findCrownActionButton(actionButtons, "_copy")
        val deleteButton = findCrownActionButton(actionButtons, "_delete")
        if (copyButton == null && deleteButton == null && !supportsAutoColor) {
            return
        }

        val actionBar = LinearLayout(context)
        actionBar.tag = CROWN_DETAIL_ACTION_BAR_TAG
        actionBar.gravity = Gravity.CENTER_VERTICAL
        actionBar.orientation = LinearLayout.HORIZONTAL
        actionBar.setPadding(dp(12), dp(10), dp(12), dp(14))
        actionBar.setBackgroundResource(
            if (isNightMode()) R.drawable.crown_inspector_footer_bg else R.drawable.crown_panel_footer_bg
        )

        val detailScroll = findCrownDetailScrollView(page)
        if (detailScroll != null) {
            detailScroll.setClipToPadding(false)
            detailScroll.setPadding(
                detailScroll.paddingLeft,
                detailScroll.paddingTop,
                detailScroll.paddingRight,
                Math.max(detailScroll.paddingBottom, dp(160))
            )
        }

        val actionBarParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        actionBar.elevation = dp(6).toFloat()

        if (supportsAutoColor) {
            val autoColorButton = createCrownIconActionButton(
                R.drawable.phc_action_auto_color,
                context.getString(R.string.crown_auto_color_action)
            ) { applyCrownAutoColors(autoColorOwner, page) }
            actionBar.addView(autoColorButton, createCrownIconActionParams())
        }

        if (copyButton != null) {
            val copyAction = createCrownTextActionButton(
                copyButton.text ?: context.getString(R.string.crown_ctx_copy), false
            ) { copyButton.performClick() }
            actionBar.addView(copyAction, LinearLayout.LayoutParams(
                0, dp(42), 1f))
            actionBar.addView(View(context), LinearLayout.LayoutParams(dp(8), 1))
            copyButton.setVisibility(View.GONE)
            hideActionRowIfNeeded(copyButton)
        }

        if (deleteButton != null) {
            val deleteAction = createCrownTextActionButton(
                deleteButton.text ?: context.getString(R.string.crown_ctx_delete), false
            ) { deleteInspectorElement(page) }
            (deleteAction.getChildAt(0) as? TextView)?.setTextColor(
                context.resources.getColor(R.color.app_action_sheet_danger)
            )
            actionBar.addView(deleteAction, LinearLayout.LayoutParams(
                0, dp(42), 1f))
            actionBar.addView(View(context), LinearLayout.LayoutParams(dp(8), 1))
            deleteButton.setVisibility(View.GONE)
            hideActionRowIfNeeded(deleteButton)
        }

        val doneAction = createCrownTextActionButton(
            context.getString(R.string.crown_edit_done), true
        ) {
            controllerManager.superPagesController!!
                .openNewPage(controllerManager.superPagesController!!.pageNull)
            floatingToolbarController.refresh()
        }
        actionBar.addView(doneAction, LinearLayout.LayoutParams(0, dp(42), 1.2f))

        page.addView(actionBar, actionBarParams)
        val root = findCrownDetailScrollView(page)?.getChildAt(0) as? ViewGroup
        if (root != null) {
            hideEmptySectionCards(root, emptySet())
        }
    }

    private fun findCrownActionButton(actionButtons: List<Button>, idSuffix: String): Button? {
        for (button in actionButtons) {
            val idName: String
            try {
                idName = context.resources.getResourceEntryName(button.id)
            } catch (e: Resources.NotFoundException) {
                continue
            }
            if (idName.endsWith(idSuffix)) {
                return button
            }
        }
        return null
    }

    private fun createCrownTextActionButton(label: CharSequence, primary: Boolean,
                                            listener: View.OnClickListener): LinearLayout {
        val actionButton = LinearLayout(context)
        actionButton.gravity = Gravity.CENTER
        actionButton.orientation = LinearLayout.HORIZONTAL
        actionButton.setBackgroundResource(if (primary)
            R.drawable.crown_primary_button_bg
        else
            R.drawable.crown_ghost_button_bg)
        actionButton.isClickable = true
        actionButton.isFocusable = true
        val text = TextView(context)
        text.text = label
        text.textSize = 13f
        if (primary) {
            text.setTypeface(text.typeface, android.graphics.Typeface.BOLD)
        }
        text.setTextColor(context.resources.getColor(if (primary)
            R.color.crown_on_accent
        else
            R.color.crown_text_secondary))
        actionButton.addView(text)
        actionButton.setOnClickListener(listener)
        return actionButton
    }

    private fun addCrownHeaderDeleteButton(page: SuperPageLayout, originalDelete: Button) {
        // Inspector pages carry their own tagged header row; fall back to the
        // shared crown_page_title structure for pages that use it.
        var header: ViewGroup? = null
        val titleText = page.findViewById<View>(R.id.crown_page_title_text)
        if (titleText != null && titleText.parent is ViewGroup) {
            header = titleText.parent as ViewGroup
        }
        if (header == null || page.findViewWithTag<View>("crown_header_delete") != null) {
            return
        }
        val deleteButton = createCrownIconActionButton(
            R.drawable.phc_action_trash,
            if (originalDelete.contentDescription != null)
                originalDelete.contentDescription
            else
                originalDelete.text
        ) { deleteInspectorElement(page) }
        deleteButton.tag = "crown_header_delete"
        deleteButton.setColorFilter(
            context.resources.getColor(R.color.app_action_sheet_danger))
        val params = LinearLayout.LayoutParams(dp(32), dp(32))
        params.marginStart = dp(8)
        header.addView(deleteButton, params)
    }

    private fun findCrownDetailScrollView(view: View): ScrollView? {
        if (view is ScrollView) {
            return view as ScrollView
        }
        if (view !is ViewGroup) {
            return null
        }
        val group = view as ViewGroup
        for (i in 0 until group.childCount) {
            val result = findCrownDetailScrollView(group.getChildAt(i))
            if (result != null) return result
        }
        return null
    }

    private fun createCrownIconActionButton(iconResId: Int, contentDescription: CharSequence, listener: View.OnClickListener): ImageButton {
        val actionButton = ImageButton(context)
        actionButton.setBackgroundResource(R.drawable.crown_action_icon_button_bg)
        actionButton.setColorFilter(context.resources.getColor(R.color.crown_text_primary))
        actionButton.contentDescription = contentDescription
        actionButton.setImageResource(iconResId)
        actionButton.setPadding(dp(12), dp(12), dp(12), dp(12))
        actionButton.scaleType = ImageView.ScaleType.CENTER_INSIDE
        actionButton.setOnClickListener(listener)
        return actionButton
    }

    private fun createCrownIconActionParams(): LinearLayout.LayoutParams {
        val buttonParams = LinearLayout.LayoutParams(
            dp(48),
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        buttonParams.marginStart = dp(4)
        return buttonParams
    }

    private fun getCrownAutoColorOwner(page: SuperPageLayout): Element? {
        val owner = page.getTag(R.id.crown_auto_color_owner)
        return owner as Element?
    }

    private fun applyCrownAutoColors(element: Element?, page: SuperPageLayout) {
        if (context !is Game) {
            Toast.makeText(context, R.string.crown_auto_color_no_frame, Toast.LENGTH_SHORT).show()
            return
        }

        CrownScreenColorSampler.sample(context as Game, object : CrownScreenColorSampler.Callback {
            override fun onPalette(palette: CrownAutoColorPalette) {
                if (element!!.applyCrownAutoColors(palette, page)) {
                    Toast.makeText(context, R.string.crown_auto_color_done, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, R.string.crown_auto_color_failed, Toast.LENGTH_SHORT).show()
                }
            }

            override fun onError(message: String) {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun applyCrownAutoColorsToAll() {
        if (context !is Game) {
            Toast.makeText(context, R.string.crown_auto_color_no_frame, Toast.LENGTH_SHORT).show()
            return
        }

        CrownScreenColorSampler.sample(context as Game, object : CrownScreenColorSampler.Callback {
            override fun onPalette(palette: CrownAutoColorPalette) {
                var appliedCount = 0
                for (element in elementList) {
                    if (!element.supportsCrownAutoColors()) {
                        continue
                    }
                    if (element.applyCrownAutoColors(palette, null)) {
                        appliedCount++
                    }
                }

                if (appliedCount > 0) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.crown_auto_color_all_done, appliedCount),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(context, R.string.crown_auto_color_no_supported_elements, Toast.LENGTH_SHORT).show()
                }
            }

            override fun onError(message: String) {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun collectCrownActionButtons(view: View, actionButtons: MutableList<Button>) {
        if (view is Button && isCrownDetailActionButton(view)) {
            actionButtons.add(view as Button)
            return
        }

        if (view is ViewGroup) {
            val viewGroup = view as ViewGroup
            for (i in 0 until viewGroup.childCount) {
                collectCrownActionButtons(viewGroup.getChildAt(i), actionButtons)
            }
        }
    }

    private fun isCrownDetailActionButton(view: View): Boolean {
        if (view.id == View.NO_ID) {
            return false
        }

        val idName: String
        try {
            idName = context.resources.getResourceEntryName(view.id)
        } catch (e: Resources.NotFoundException) {
            return false
        }
        return idName.endsWith("_copy")
            || idName.endsWith("_delete")
            || idName.endsWith("_reset")
            || idName.endsWith("_ensure")
    }

    private fun hideActionRowIfNeeded(originalButton: Button) {
        val parent = originalButton.parent
        if (parent !is ViewGroup) {
            return
        }

        val row = parent as ViewGroup
        if (containsVisibleActionButton(row)) {
            return
        }
        if (containsVisibleNonActionChild(row)) {
            return
        }

        row.setVisibility(View.GONE)
        val sectionParent = row.parent
        if (sectionParent is ViewGroup) {
            val section = sectionParent as ViewGroup
            if (hasOnlyTextAndHiddenActionRows(section)) {
                section.setVisibility(View.GONE)
            }
        }
    }

    private fun containsVisibleActionButton(viewGroup: ViewGroup): Boolean {
        for (i in 0 until viewGroup.childCount) {
            val child = viewGroup.getChildAt(i)
            if (child is Button && child.visibility == View.VISIBLE && isCrownDetailActionButton(child)) {
                return true
            }
        }
        return false
    }

    private fun containsVisibleNonActionChild(viewGroup: ViewGroup): Boolean {
        for (i in 0 until viewGroup.childCount) {
            val child = viewGroup.getChildAt(i)
            if (child.visibility != View.VISIBLE) {
                continue
            }
            if (child !is Button || !isCrownDetailActionButton(child)) {
                return true
            }
        }
        return false
    }

    private fun hasOnlyTextAndHiddenActionRows(viewGroup: ViewGroup): Boolean {
        var hasHiddenActionRow = false
        for (i in 0 until viewGroup.childCount) {
            val child = viewGroup.getChildAt(i)
            if (child.visibility == View.GONE && child is ViewGroup) {
                hasHiddenActionRow = true
                continue
            }
            if (child is TextView) {
                continue
            }
            return false
        }
        return hasHiddenActionRow
    }

    private fun dp(value: Int): Int {
        return Math.round(value * context.resources.displayMetrics.density)
    }

    private fun applyCrownDetailStyle(view: View) {
        if (view is SwitchCompat) {
            val switchView = view as SwitchCompat
            AppSwitchStyle.apply(switchView)
        } else if (view is RadioButton) {
            val radioButton = view as RadioButton
            radioButton.setTextColor(context.resources.getColor(R.color.crown_text_primary))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                radioButton.buttonTintList = getColorStateList(R.color.crown_radio_button)
            }
        } else if (view is Button) {
            val button = view as Button
            button.setBackgroundResource(R.drawable.crown_config_action_button_bg)
            button.setTextColor(context.resources.getColor(R.color.crown_text_primary))
        } else if (view is EditText) {
            val editText = view as EditText
            editText.setTextColor(context.resources.getColor(R.color.crown_text_primary))
            editText.setHintTextColor(context.resources.getColor(R.color.crown_text_secondary))
        }

        if (view is ViewGroup) {
            val viewGroup = view as ViewGroup
            for (i in 0 until viewGroup.childCount) {
                applyCrownDetailStyle(viewGroup.getChildAt(i))
            }
        }
    }

    private fun isNightMode(): Boolean {
        return (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private fun getColorStateList(colorResId: Int): ColorStateList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return context.resources.getColorStateList(colorResId, context.theme)
        }
        return context.resources.getColorStateList(colorResId)
    }

    val currentEditingPage: SuperPageLayout
        get() = controllerManager.superPagesController!!.pageNow

    /** Starts a new edit session; reopening a detail page does not change its return destination. */
    fun enterEditMode(onReturnToGameMenu: (() -> Unit)? = null) {
        returnToGameMenuAfterEdit = onReturnToGameMenu
        historyManager.clear()
        multiSelectMode = false
        multiSelection.clear()
        armedStyle = null
        tapToBindMode = false
        changeMode(Mode.Edit)
        open()
        floatingToolbarController.onModeChanged(Mode.Edit)
    }

    fun open() {
        val superPagesController = controllerManager.superPagesController!!
        val pageNull = superPagesController.pageNull
        superPagesController.openNewPage(pageNull)
        pageNull.setPageReturnListener(object : SuperPageLayout.ReturnListener {
            override fun returnCallBack() {
                superPagesController.openNewPage(pageEdit)
            }
        })
        pageEdit.setPageReturnListener(object : SuperPageLayout.ReturnListener {
            override fun returnCallBack() {
                superPagesController.openNewPage(pageNull)
            }
        })
        pageEdit.post {
            val scrollView = pageEdit.findViewById<View>(R.id.page_edit_scroll)
            if (scrollView != null) scrollView.scrollTo(0, 0)
        }
    }

    fun changeMode(mode: Mode) {
        if (this.mode === mode) {
            return
        }

        if (this.mode === Mode.Normal) {
            elementList.forEach { it.releaseLatchedInput() }
        }
        this.mode = mode
        if (mode == Mode.Normal && game != null) controllerManager.pageConfigController?.bindPointerControls()
        controllerManager.pointer?.setEditing(mode != Mode.Normal)
        when (mode) {
            Mode.Normal -> {
                selectedElement = null
                multiSelectMode = false
                multiSelection.clear()
                armedStyle = null
                tapToBindMode = false
                controllerManager.touchController!!.enableTouch(
                    controllerManager.pageConfigController!!.isTouchEnabled())
                this.mode = Mode.Normal
                clearAlignmentGuides()
                editGridView.setOnClickListener(null)
                editGridView.setMarqueeEnabled(false)
                elementsLayout.removeView(editGridView)
                elementsLayout.removeView(resizeOverlay)
                lastTapElement = null
                hazardHapticElement = null
                for (element in elementList) {
                    element.invalidate()
                }
                applyIdleFadeToElements(false)
                if (idleFadeEnabled) {
                    scheduleIdleFade()
                }
            }
            Mode.Edit -> {
                selectedElement = null
                handler.removeCallbacks(idleFadeRunnable)
                applyIdleFadeToElements(false)
                controllerManager.touchController!!.enableTouch(false)
                this.mode = Mode.Edit
                val layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                layoutParams.leftMargin = 0
                layoutParams.topMargin = 0
                editGridView.setSafeAreaEnabled(safeAreaEnabled)
                editGridView.setGridVisible(gridSnapVisible)
                editGridView.setMarqueeEnabled(false)
                editGridView.setOnClickListener {
                    handleEmptyCanvasTap()
                }
                elementsLayout.addView(editGridView, bottomViewAmount, layoutParams)
                elementsLayout.removeView(resizeOverlay)
                elementsLayout.addView(
                    resizeOverlay,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                lastTapElement = null
                hazardHapticElement = null
                val host = elementsLayout.parent as? ViewGroup
                if (host != null) {
                    floatingToolbarController.attachTo(host, host.indexOfChild(elementsLayout) + 1)
                }
                for (element in elementList) {
                    element.setEditColor(Element.EDIT_COLOR_EDIT)
                    element.invalidate()
                }
            }
            Mode.Select -> {
                handler.removeCallbacks(idleFadeRunnable)
                applyIdleFadeToElements(false)
                multiSelectMode = false
                multiSelection.clear()
                armedStyle = null
                tapToBindMode = false
                clearAlignmentGuides()
                editGridView.setOnClickListener(null)
                editGridView.setMarqueeEnabled(false)
                elementsLayout.removeView(editGridView)
                elementsLayout.removeView(resizeOverlay)
                lastTapElement = null
                hazardHapticElement = null
                this.mode = Mode.Select
                for (element in elementList) {
                    element.setEditColor(Element.EDIT_COLOR_SELECT)
                    element.invalidate()
                }
            }
        }
        // 无论切换到什么模式，都通知所有元素，并让它们重绘
        for (element in elementList) {
            element.onModeChanged(mode) // <-- 调用新方法

            // 我们仍然需要根据模式设置颜色
            if (mode === Mode.Edit) {
                element.setEditColor(Element.EDIT_COLOR_EDIT)
            } else if (mode === Mode.Select) {
                element.setEditColor(Element.EDIT_COLOR_SELECT)
            }

            element.invalidate()
        }
        floatingToolbarController.onModeChanged(mode)
    }

    private fun handleEmptyCanvasTap() {
        if (floatingToolbarController.hasOpenPopovers()) {
            floatingToolbarController.dismissPopovers()
            floatingToolbarController.refresh()
            return
        }
        if (armedStyle != null) {
            armedStyle = null
            editGridView.setMarqueeEnabled(multiSelectMode)
            floatingToolbarController.refresh()
            showToast(context.getString(R.string.crown_brush_cancelled))
            return
        }
        val pages = controllerManager.superPagesController
        if (pages != null && pages.pageNow !== pages.pageNull) {
            pages.openNewPage(pages.pageNull)
        }
        if (!multiSelectMode && selectedElement != null) {
            setSelectedElement(null)
        }
        floatingToolbarController.refresh()
    }

    // --- Plan B Edit UX, History, Multi-select & Theme Integration ---

    fun captureSnapshot(element: Element): ContentValues? {
        if (element !in elementList) return null
        val db = controllerManager.superConfigDatabaseHelper ?: return null
        return historyManager.captureElementSnapshot(db, currentConfigId, element.elementId)
    }

    fun commitElementChange(element: Element, before: ContentValues?) {
        if (element !in elementList) return
        val after = captureSnapshot(element)
        historyManager.commitSingleElement(element.elementId, before, after)
        if (mode === Mode.Edit) {
            floatingToolbarController.refresh()
        }
    }

    fun canUndo(): Boolean = historyManager.canUndo()

    fun canRedo(): Boolean = historyManager.canRedo()

    fun undo() {
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val result = historyManager.undo(db, currentConfigId) ?: return
        replayHistoryResult(result)
    }

    fun redo() {
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val result = historyManager.redo(db, currentConfigId) ?: return
        replayHistoryResult(result)
    }

    private fun replayHistoryResult(result: CrownEditHistoryManager.ReplayResult) {
        val selectedIds = multiSelection.mapNotNull { it.elementId }.toSet()
        result.theme?.let { id ->
            materialTheme = CrownMaterialTheme.fromId(id)
            CrownMaterialTheme.setCurrent(context, materialTheme)
        }
        loadAllElement(currentConfigId)
        for (el in elementList) {
            el.onModeChanged(mode)
            if (mode === Mode.Edit) {
                el.setEditColor(Element.EDIT_COLOR_EDIT)
            } else if (mode === Mode.Select) {
                el.setEditColor(Element.EDIT_COLOR_SELECT)
            }
            el.invalidate()
        }
        multiSelection.clear()
        if (multiSelectMode) {
            for (el in elementList) {
                val id = el.elementId
                if (id != null && selectedIds.contains(id)) {
                    multiSelection.add(el)
                }
            }
        }
        controllerManager.superPagesController?.let { pages ->
            if (pages.pageNow !== pages.pageNull && pages.pageNow !== pageEdit) {
                pages.openNewPage(pages.pageNull)
            }
        }
        val focus = result.focusElementId?.let { findElementById(it) }
        selectedElement = focus
        focus?.invalidate()
        floatingToolbarController.refresh()
    }

    fun toggleAddDrawer() {
        val pages = controllerManager.superPagesController ?: return
        if (pages.pageNow === pageEdit) {
            pages.openNewPage(pages.pageNull)
        } else {
            pages.openNewPage(pageEdit)
        }
    }

    fun finishEditModeFromToolbar() {
        exitCrownEditMode()
    }

    fun isMultiSelectMode(): Boolean = multiSelectMode

    fun isInMultiSelection(element: Element): Boolean = multiSelection.contains(element)

    fun getMultiSelectionCount(): Int = multiSelection.size

    fun toggleMultiSelectMode() {
        multiSelectMode = !multiSelectMode
        if (multiSelectMode) {
            tapToBindMode = false
            armedStyle = null
            multiSelection.clear()
            selectedElement?.let { multiSelection.add(it) }
        } else {
            multiSelection.clear()
        }
        editGridView.setMarqueeEnabled(multiSelectMode)
        for (el in elementList) {
            el.invalidate()
        }
        floatingToolbarController.refresh()
    }

    fun isTapToBindMode(): Boolean = tapToBindMode

    fun toggleTapToBindMode() {
        tapToBindMode = !tapToBindMode
        if (tapToBindMode) {
            multiSelectMode = false
            multiSelection.clear()
            armedStyle = null
            editGridView.setMarqueeEnabled(false)
        }
        floatingToolbarController.refresh()
    }

    private fun handleMarqueeFinished(left: Float, top: Float, right: Float, bottom: Float) {
        if (armedStyle != null) {
            applyArmedStyleInRect(left, top, right, bottom)
        } else {
            selectElementsInRect(left, top, right, bottom)
        }
    }

    private fun applyArmedStyleInRect(left: Float, top: Float, right: Float, bottom: Float) {
        val brush = armedStyle ?: return
        if (right - left < 8f || bottom - top < 8f) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        var count = 0
        for (el in elementList) {
            val elLeft = el.getElementCentralX() - el.getElementWidth() / 2f
            val elTop = el.getElementCentralY() - el.getElementHeight() / 2f
            val elRight = elLeft + el.getElementWidth()
            val elBottom = elTop + el.getElementHeight()
            if (elLeft < right && elRight > left && elTop < bottom && elBottom > top) {
                el.applyCrownStyle(brush)
                el.updatePage()
                el.save()
                count++
            }
        }
        if (count == 0) return
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_brush_applied))
    }

    private fun selectElementsInRect(left: Float, top: Float, right: Float, bottom: Float) {
        if (right - left < 8f || bottom - top < 8f) return
        for (el in elementList) {
            val elLeft = el.getElementCentralX() - el.getElementWidth() / 2f
            val elTop = el.getElementCentralY() - el.getElementHeight() / 2f
            val elRight = elLeft + el.getElementWidth()
            val elBottom = elTop + el.getElementHeight()
            if (elLeft < right && elRight > left && elTop < bottom && elBottom > top) {
                multiSelection.add(el)
            }
        }
        multiSelection.lastOrNull()?.let { setSelectedElement(it) }
        for (el in elementList) {
            el.invalidate()
        }
        floatingToolbarController.refresh()
    }

    fun isGridSnapVisible(): Boolean = gridSnapVisible

    fun toggleGridSnap(): Boolean {
        gridSnapVisible = !gridSnapVisible
        setAlignmentSnapEnabled(gridSnapVisible)
        editGridView.setGridVisible(gridSnapVisible)
        if (mode === Mode.Edit) {
            floatingToolbarController.refresh()
        }
        return gridSnapVisible
    }

    fun notifySafeHazard(element: Element) {
        val inHazard = isElementInSafeHazard(element)
        if (inHazard && hazardHapticElement !== element) {
            element.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        hazardHapticElement = if (inHazard) element else null
    }

    fun isStyleBrushArmed(): Boolean = armedStyle != null

    fun isElementInSafeHazard(element: Element): Boolean {
        if (mode !== Mode.Edit || !safeAreaEnabled) return false
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: return false
        val canvasH = elementsLayout.height.takeIf { it > 0 } ?: return false
        val insets = editGridView.computeSafeInsets()
        val left = element.getElementCentralX() - element.getElementWidth() / 2f
        val top = element.getElementCentralY() - element.getElementHeight() / 2f
        val right = left + element.getElementWidth()
        val bottom = top + element.getElementHeight()
        return left < insets.left || top < insets.top ||
            right > canvasW - insets.right || bottom > canvasH - insets.bottom
    }

    fun toggleStyleBrushFrom(element: Element) {
        if (armedStyle != null) {
            armedStyle = null
            editGridView.setMarqueeEnabled(multiSelectMode)
            floatingToolbarController.refresh()
            showToast(context.getString(R.string.crown_brush_cancelled))
            return
        }
        val style = element.getCrownStyle() ?: return
        armedStyle = style
        editGridView.setMarqueeEnabled(true)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_brush_armed))
    }

    fun handleElementTapInEditMode(element: Element) {
        if (floatingToolbarController.hasOpenPopovers()) {
            floatingToolbarController.dismissPopovers()
        }
        val now = SystemClock.uptimeMillis()
        val isDoubleTap = element === lastTapElement && now - lastTapTimeMs <= 320L
        lastTapElement = element
        lastTapTimeMs = now
        if (multiSelectMode) {
            if (!multiSelection.remove(element)) {
                multiSelection.add(element)
                setSelectedElement(element)
            } else {
                setSelectedElement(multiSelection.lastOrNull())
            }
            element.invalidate()
            floatingToolbarController.refresh()
            return
        }

        val brush = armedStyle
        if (brush != null) {
            if (element === selectedElement) {
                floatingToolbarController.refresh()
                showToast(context.getString(R.string.crown_brush_armed))
                return
            }
            val before = captureSnapshot(element)
            element.applyCrownStyle(brush)
            element.updatePage()
            element.save()
            commitElementChange(element, before)
            floatingToolbarController.refresh()
            showToast(context.getString(R.string.crown_brush_applied))
            return
        }

        setSelectedElement(element)
        if (isDoubleTap) {
            val pages = controllerManager.superPagesController
            if (pages != null && pages.pageNow !== element.getInfoPage()) {
                toggleInfoPage(element.getInfoPage())
            }
            element.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            floatingToolbarController.refresh()
            return
        }
        if (!tapToBindMode) {
            val pages = controllerManager.superPagesController
            if (pages != null && pages.pageNow !== pages.pageNull && pages.pageNow !== pageEdit) {
                val targetPage = element.getInfoPage()
                if (pages.pageNow !== targetPage) {
                    toggleInfoPage(targetPage)
                }
            }
        }
        floatingToolbarController.refresh()
    }

    internal fun dragCenters(roots: Collection<Element>): Map<Element, Pair<Int, Int>> {
        val moving = linkedSetOf<Element>()
        fun collect(el: Element) {
            if (el !in elementList || !moving.add(el)) return
            (el as? GroupButton)?.positionFollowers()?.forEach(::collect)
        }
        roots.forEach(::collect)
        return moving.associateWith { it.getElementCentralX() to it.getElementCentralY() }
    }

    fun onBeginElementDrag(element: Element) {
        val isBatch = multiSelectMode && element in multiSelection
        val centers = dragCenters(if (isBatch) multiSelection else listOf(element))
        if (isBatch || centers.size > 1) {
            val db = controllerManager.superConfigDatabaseHelper
            multiDragBeforeSnapshot = db?.let { historyManager.captureConfigSnapshot(it, currentConfigId) }
            multiDragStartCenters = centers
        } else {
            multiDragBeforeSnapshot = null
            multiDragStartCenters = emptyMap()
        }
        floatingToolbarController.onElementDragStarted()
    }

    fun isSharedElementDrag(): Boolean = multiDragStartCenters.isNotEmpty()

    fun moveMultiSelectionBy(dx: Int, dy: Int) {
        if (multiDragStartCenters.isEmpty()) return
        var adjustedDx = editGridHandle(dx)
        var adjustedDy = editGridHandle(dy)
        var xGuide = EditGridView.NO_GUIDE
        var yGuide = EditGridView.NO_GUIDE

        if (alignmentSnapEnabled && multiDragStartCenters.isNotEmpty()) {
            var minLeft = Int.MAX_VALUE
            var maxRight = Int.MIN_VALUE
            var minTop = Int.MAX_VALUE
            var maxBottom = Int.MIN_VALUE
            for ((el, start) in multiDragStartCenters) {
                minLeft = minOf(minLeft, start.first - el.getElementWidth() / 2)
                maxRight = maxOf(maxRight, start.first + el.getElementWidth() / 2)
                minTop = minOf(minTop, start.second - el.getElementHeight() / 2)
                maxBottom = maxOf(maxBottom, start.second + el.getElementHeight() / 2)
            }
            val threshold = dp(ALIGNMENT_SNAP_THRESHOLD_DP)
            val halfW = (maxRight - minLeft) / 2
            val halfH = (maxBottom - minTop) / 2
            val centerX = minLeft + halfW + dx
            val centerY = minTop + halfH + dy
            val xSnap = AxisSnap(centerX)
            val ySnap = AxisSnap(centerY)
            val xOffsets = intArrayOf(-halfW, 0, halfW)
            val yOffsets = intArrayOf(-halfH, 0, halfH)

            val layoutWidth = elementsLayout?.width ?: 0
            val layoutHeight = elementsLayout?.height ?: 0
            if (layoutWidth > 0) {
                considerAxisGuides(xSnap, centerX, xOffsets, intArrayOf(0, layoutWidth / 2, layoutWidth), threshold)
            }
            if (layoutHeight > 0) {
                considerAxisGuides(ySnap, centerY, yOffsets, intArrayOf(0, layoutHeight / 2, layoutHeight), threshold)
            }
            for (el in elementList) {
                if (el in multiDragStartCenters || el.visibility != View.VISIBLE) {
                    continue
                }
                val elementHalfWidth = el.getElementWidth() / 2
                val elementHalfHeight = el.getElementHeight() / 2
                val elementCentralX = el.getElementCentralX()
                val elementCentralY = el.getElementCentralY()
                considerAxisGuides(
                    xSnap, centerX, xOffsets,
                    intArrayOf(elementCentralX - elementHalfWidth, elementCentralX, elementCentralX + elementHalfWidth),
                    threshold
                )
                considerAxisGuides(
                    ySnap, centerY, yOffsets,
                    intArrayOf(elementCentralY - elementHalfHeight, elementCentralY, elementCentralY + elementHalfHeight),
                    threshold
                )
            }

            if (xSnap.isMatched()) {
                adjustedDx = dx + (xSnap.getCenter() - centerX)
                xGuide = xSnap.getGuide(xSnap.getCenter())
            }
            if (ySnap.isMatched()) {
                adjustedDy = dy + (ySnap.getCenter() - centerY)
                yGuide = ySnap.getGuide(ySnap.getCenter())
            }
        }

        val (clampedDx, clampedDy) = moveDragCenters(multiDragStartCenters, adjustedDx, adjustedDy)
        updateAlignmentGuides(
            if (clampedDx == adjustedDx) xGuide else EditGridView.NO_GUIDE,
            if (clampedDy == adjustedDy) yGuide else EditGridView.NO_GUIDE
        )
    }

    internal fun moveDragCenters(centers: Map<Element, Pair<Int, Int>>, dx: Int, dy: Int): Pair<Int, Int> {
        // Keep each member's offset from the others, including linked group children.
        val minDx = centers.maxOf { (el, start) -> minOf(0, el.centralXMin - start.first) }
        val maxDx = centers.minOf { (el, start) -> maxOf(0, el.centralXMax - start.first) }
        val minDy = centers.maxOf { (el, start) -> minOf(0, el.centralYMin - start.second) }
        val maxDy = centers.minOf { (el, start) -> maxOf(0, el.centralYMax - start.second) }
        val clampedDx = dx.coerceIn(minDx, maxDx)
        val clampedDy = dy.coerceIn(minDy, maxDy)
        for ((el, start) in centers) {
            el.applySnappedCentralPosition(start.first + clampedDx, start.second + clampedDy)
            el.updatePage()
        }
        return clampedDx to clampedDy
    }

    fun saveMultiSelection() {
        for (el in multiDragStartCenters.keys) {
            el.save()
            el.persistCrownLayoutExtras()
        }
        val db = controllerManager.superConfigDatabaseHelper
        val before = multiDragBeforeSnapshot
        if (db != null && before != null) {
            val after = historyManager.captureConfigSnapshot(db, currentConfigId)
            historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        }
        multiDragBeforeSnapshot = null
        multiDragStartCenters = emptyMap()
        floatingToolbarController.refresh()
    }

    fun notifyElementTransformed(element: Element) {
        floatingToolbarController.onElementDragStarted()
    }

    fun notifyElementTransformFinished(element: Element) {
        floatingToolbarController.onElementDragFinished()
    }

    fun openQuickKeyPicker(element: Element) {
        if (!element.supportsPrimaryKeyBinding()) return
        val callback = PageDeviceController.DeviceCallBack { key ->
            val valueTag = key.tag?.toString() ?: return@DeviceCallBack
            val label = key.text?.toString() ?: pageDeviceController.getKeyNameByValue(valueTag)
            applyQuickKey(element, valueTag, label)
        }
        pageDeviceController.open(callback, View.VISIBLE, View.VISIBLE, View.VISIBLE)
    }

    fun applyQuickKeyToSelected(valueTag: String, label: String) {
        val target = selectedElement
        if (target == null) {
            showToast(context.getString(R.string.crown_bind_hint))
            return
        }
        applyQuickKey(target, valueTag, label)
    }

    private fun applyQuickKey(target: Element, valueTag: String, label: String) {
        if (target !in elementList) return
        if (!target.supportsPrimaryKeyBinding()) {
            showToast(context.getString(R.string.crown_bind_unsupported))
            return
        }
        val before = captureSnapshot(target)
        target.bindPrimaryKey(valueTag, label)
        applySmartBindIcon(target, valueTag, label)
        target.updatePage()
        target.save()
        commitElementChange(target, before)
        advanceTapBindSelection(target)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_bind_applied, label))
    }

    private fun applySmartBindIcon(element: Element, valueTag: String, label: String) {
        if (element.crownIconId() != null) return
        val icon = when (valueTag) {
            "m1" -> CrownSurfaceRenderer.ICON_MOUSE_LEFT
            "m2" -> CrownSurfaceRenderer.ICON_MOUSE_MIDDLE
            "m3" -> CrownSurfaceRenderer.ICON_MOUSE_RIGHT
            "SU" -> CrownSurfaceRenderer.ICON_SCROLL_UP
            "SD" -> CrownSurfaceRenderer.ICON_SCROLL_DOWN
            "g4096" -> CrownSurfaceRenderer.ICON_BUTTON_A
            "g8192" -> CrownSurfaceRenderer.ICON_BUTTON_B
            "g16384" -> CrownSurfaceRenderer.ICON_BUTTON_X
            "g32768" -> CrownSurfaceRenderer.ICON_BUTTON_Y
            "g256" -> CrownSurfaceRenderer.ICON_BUMPER_L
            "g512" -> CrownSurfaceRenderer.ICON_BUMPER_R
            "lt" -> CrownSurfaceRenderer.ICON_TRIGGER_L
            "rt" -> CrownSurfaceRenderer.ICON_TRIGGER_R
            "PKS", "AKS" -> CrownSurfaceRenderer.ICON_KEYBOARD
            "OGM" -> CrownSurfaceRenderer.ICON_MENU
            "PZM" -> CrownSurfaceRenderer.ICON_ZOOM
            "EMS" -> CrownSurfaceRenderer.ICON_EDIT
            else -> when (label.lowercase()) {
                "space" -> CrownSurfaceRenderer.ICON_JUMP
                "shift", "shift_l", "shift_r" -> CrownSurfaceRenderer.ICON_SPRINT
                "tab" -> CrownSurfaceRenderer.ICON_BACKPACK
                "esc" -> CrownSurfaceRenderer.ICON_MENU
                "r" -> CrownSurfaceRenderer.ICON_RELOAD
                "c" -> CrownSurfaceRenderer.ICON_CROUCH
                "f" -> CrownSurfaceRenderer.ICON_INTERACT
                else -> null
            }
        } ?: return
        element.setCrownIcon(icon)
        if (element.crownContentMode() == Element.CROWN_CONTENT_MODE_AUTO) {
            element.setCrownContentMode(Element.CROWN_CONTENT_MODE_ICON_TEXT)
        }
    }

    private fun advanceTapBindSelection(current: Element) {
        if (!tapToBindMode) return
        val ordered = elementList.filter { it.visibility == View.VISIBLE && it.supportsPrimaryKeyBinding() }
            .sortedWith(compareBy({ it.getElementCentralY() }, { it.getElementCentralX() }))
        val index = ordered.indexOf(current)
        val next = ordered.getOrNull(index + 1) ?: ordered.firstOrNull()
        if (next != null && next !== current) {
            setSelectedElement(next)
            next.invalidate()
        }
    }

    fun duplicateElement(element: Element) {
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val snapshot = captureSnapshot(element) ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val elW = element.getElementWidth()
        val shift = maxOf(elW + dp(12), dp(36))
        val candidateX = if (element.getElementCentralX() + shift + elW / 2 <= canvasW) {
            element.getElementCentralX() + shift
        } else {
            element.getElementCentralX() - shift
        }
        snapshot.put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, candidateX.coerceIn(elW / 2, (canvasW - elW / 2).coerceAtLeast(elW / 2)))
        val created = addElement(snapshot)
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, created.elementId)
        setSelectedElement(created)
        floatingToolbarController.refresh()
    }

    fun deleteElementWithHistory(element: Element) {
        if (element !in elementList) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        controllerManager.superPagesController?.let { pages ->
            if (pages.pageNow === element.getInfoPage()) {
                pages.openNewPage(pages.pageNull)
            }
        }
        multiSelection.remove(element)
        if (selectedElement === element) {
            selectedElement = null
        }
        deleteElement(element)
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, null)
        floatingToolbarController.refresh()
    }

    private fun deleteInspectorElement(page: SuperPageLayout) {
        getCrownAutoColorOwner(page)?.let(::deleteElementWithHistory)
    }

    fun applyMaterialThemeToAll(theme: CrownMaterialTheme) {
        val previousTheme = materialTheme
        materialTheme = theme
        CrownMaterialTheme.setCurrent(context, theme)
        val db = controllerManager.superConfigDatabaseHelper
        val before = db?.let { historyManager.captureConfigSnapshot(it, currentConfigId) }
        for (el in elementList) {
            el.markCrownMaterial(theme)
            if (el is SimplifyPerformance) {
                el.save()
                continue
            }
            val currentStyle = el.getCrownStyle() ?: continue
            el.applyCrownStyle(
                CrownElementStyle(
                    normalColor = theme.defaultNormalColor,
                    pressedColor = theme.defaultPressedColor,
                    backgroundColor = theme.defaultBackgroundColor,
                    normalTextColor = currentStyle.normalTextColor?.let { theme.defaultNormalTextColor },
                    pressedTextColor = currentStyle.pressedTextColor?.let { theme.defaultPressedTextColor },
                    radius = currentStyle.radius,
                    thick = currentStyle.thick,
                    textSizePercent = currentStyle.textSizePercent
                )
            )
            el.updatePage()
            el.save()
        }
        if (db != null && before != null) {
            val after = historyManager.captureConfigSnapshot(db, currentConfigId)
            historyManager.commitFullConfig(before, after, selectedElement?.elementId, previousTheme.id, theme.id)
        }
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_theme_applied, context.getString(theme.labelRes)))
    }

    fun hasClassicElements(): Boolean = elementList.any { it.crownMaterialPresetId() == null }

    fun upgradeClassicElements() {
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        var count = 0
        for (el in elementList) {
            if (el.crownMaterialPresetId() != null) continue
            el.markCrownMaterial(materialTheme)
            val currentStyle = el.getCrownStyle()
            if (currentStyle != null && el !is SimplifyPerformance) {
                el.applyCrownStyle(
                    CrownElementStyle(
                        normalColor = materialTheme.defaultNormalColor,
                        pressedColor = materialTheme.defaultPressedColor,
                        backgroundColor = materialTheme.defaultBackgroundColor,
                        normalTextColor = currentStyle.normalTextColor?.let { materialTheme.defaultNormalTextColor },
                        pressedTextColor = currentStyle.pressedTextColor?.let { materialTheme.defaultPressedTextColor },
                        radius = currentStyle.radius,
                        thick = currentStyle.thick,
                        textSizePercent = currentStyle.textSizePercent
                    )
                )
            }
            el.updatePage()
            el.save()
            count++
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_theme_applied, context.getString(materialTheme.labelRes)))
    }

    fun applyCrownAutoColorsToAllFromToolbar() {
        applyCrownAutoColorsToAll()
    }

    fun applyStyleToAll(source: Element, sameTypeOnly: Boolean) {
        val style = source.getCrownStyle() ?: return
        val db = controllerManager.superConfigDatabaseHelper
        val before = db?.let { historyManager.captureConfigSnapshot(it, currentConfigId) }
        var count = 0
        for (el in elementList) {
            if (sameTypeOnly && el::class.java != source::class.java) continue
            el.applyCrownStyle(style)
            el.updatePage()
            el.save()
            count++
        }
        if (db != null && before != null) {
            val after = historyManager.captureConfigSnapshot(db, currentConfigId)
            historyManager.commitFullConfig(before, after, source.elementId)
        }
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_style_applied_count, count))
    }

    fun alignMultiSelectionLeft() {
        if (multiSelection.size < 2) return
        val left = multiSelection.minOf { it.getElementCentralX() - it.getElementWidth() / 2 }
        moveSelectedElements { el -> Pair(left + el.getElementWidth() / 2, el.getElementCentralY()) }
    }

    fun alignMultiSelectionBottom() {
        if (multiSelection.size < 2) return
        val bottom = multiSelection.maxOf { it.getElementCentralY() + (it.getElementHeight() + 1) / 2 }
        moveSelectedElements { el -> Pair(el.getElementCentralX(), bottom - (el.getElementHeight() + 1) / 2) }
    }

    fun alignMultiSelectionTop() {
        if (multiSelection.size < 2) return
        val top = multiSelection.minOf { it.getElementCentralY() - it.getElementHeight() / 2 }
        moveSelectedElements { el -> Pair(el.getElementCentralX(), top + el.getElementHeight() / 2) }
    }

    fun alignMultiSelectionRight() {
        if (multiSelection.size < 2) return
        val right = multiSelection.maxOf { it.getElementCentralX() + (it.getElementWidth() + 1) / 2 }
        moveSelectedElements { el -> Pair(right - (el.getElementWidth() + 1) / 2, el.getElementCentralY()) }
    }

    fun distributeMultiSelectionHorizontally() = distributeMultiSelection(horizontal = true)

    fun distributeMultiSelectionVertically() = distributeMultiSelection(horizontal = false)

    private fun distributeMultiSelection(horizontal: Boolean) {
        if (multiSelection.size < 3) return
        fun center(el: Element) = if (horizontal) el.getElementCentralX() else el.getElementCentralY()
        val sorted = multiSelection.sortedBy(::center)
        val start = center(sorted.first())
        val step = (center(sorted.last()) - start).toFloat() / sorted.lastIndex
        val targets = sorted.mapIndexed { index, el ->
            val target = (start + step * index).roundToInt()
            el to if (horizontal) Pair(target, el.getElementCentralY()) else Pair(el.getElementCentralX(), target)
        }.toMap()
        applyLayoutPositions(targets)
    }

    fun mirrorMultiSelectionHorizontally() {
        if (multiSelection.isEmpty()) return
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val byId = multiSelection.associateBy { it.elementId }
        val targets = CrownBatchOps.mirrorX(multiSelection.mapNotNull(::batchItem), canvasW)
        if (applyLayoutPositions(targets.mapNotNull { placement ->
                byId[placement.id]?.let { it to Pair(placement.centralX, placement.centralY) }
            }.toMap())) {
            showToast(context.getString(R.string.crown_multi_mirrored, multiSelection.size))
        }
    }

    private fun moveSelectedElements(position: (Element) -> Pair<Int, Int>) =
        applyLayoutPositions(multiSelection.associateWith(position))

    private fun batchItem(el: Element): CrownBatchOps.Item? {
        val id = el.elementId ?: return null
        return CrownBatchOps.Item(id, el.elementType, el.getElementCentralX(), el.getElementCentralY(),
            el.getElementWidth(), el.getElementHeight())
    }

    private fun applyLayoutPositions(targets: Map<Element, Pair<Int, Int>>): Boolean {
        if (targets.isEmpty()) return false
        val db = controllerManager.superConfigDatabaseHelper ?: return false
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        val visited = HashSet<Element>()
        fun move(el: Element, x: Int, y: Int) {
            if (!visited.add(el)) return
            val oldX = el.getElementCentralX()
            val oldY = el.getElementCentralY()
            el.applySnappedCentralPosition(x, y)
            val dx = el.getElementCentralX() - oldX
            val dy = el.getElementCentralY() - oldY
            if (dx == 0 && dy == 0) return
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
            (el as? GroupButton)?.positionFollowers()?.forEach { child ->
                // A selected child has its own target. Apply that target exactly once.
                if (child !in targets) move(child, child.getElementCentralX() + dx, child.getElementCentralY() + dy)
            }
        }
        for ((el, position) in targets) move(el, position.first, position.second)
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
        return true
    }

    fun unifyMultiSelectionOpacity() {
        if (multiSelection.size < 2) return
        val reference = selectedElement?.getOverallOpacityPercent()
            ?: multiSelection.firstOrNull()?.getOverallOpacityPercent()
            ?: 100
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            el.setOverallOpacityPercent(reference)
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
    }

    fun scaleMultiSelectionBy(factor: Float) {
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            val newW = (el.getElementWidth() * factor).roundToInt()
            val newH = (el.getElementHeight() * factor).roundToInt()
            el.resizeTo(newW, newH)
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
    }

    fun duplicateMultiSelection() {
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        val sources = multiSelection.toList()
        val created = ArrayList<Element>()
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val canvasH = elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        for (source in sources) {
            val snapshot = captureSnapshot(source) ?: continue
            val width = source.getElementWidth()
            val height = source.getElementHeight()
            val cx = (source.getElementCentralX() + dp(20)).coerceIn(width / 2, (canvasW - width / 2).coerceAtLeast(width / 2))
            val cy = (source.getElementCentralY() + dp(20)).coerceIn(height / 2, (canvasH - height / 2).coerceAtLeast(height / 2))
            snapshot.put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, cx)
            snapshot.put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, cy)
            created.add(addElement(snapshot))
        }
        if (created.isEmpty()) return
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, created.lastOrNull()?.elementId)
        multiSelection.clear()
        multiSelection.addAll(created)
        setSelectedElement(created.lastOrNull())
        for (el in elementList) el.invalidate()
        floatingToolbarController.refresh()
    }

    fun deleteMultiSelection() {
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        val targets = multiSelection.toList()
        multiSelection.clear()
        if (selectedElement != null && targets.contains(selectedElement)) {
            selectedElement = null
        }
        for (el in targets) {
            controllerManager.superPagesController?.let { pages ->
                if (pages.pageNow === el.getInfoPage()) {
                    pages.openNewPage(pages.pageNull)
                }
            }
            deleteElement(el)
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, null)
        floatingToolbarController.refresh()
    }

    fun centerMultiSelectionHorizontally() {
        if (multiSelection.size < 2) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val minLeft = multiSelection.minOf { it.getElementCentralX() - it.getElementWidth() / 2f }
        val maxRight = multiSelection.maxOf { it.getElementCentralX() + it.getElementWidth() / 2f }
        val delta = (canvasW / 2f - (minLeft + maxRight) / 2f).roundToInt()
        if (delta == 0) return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            el.setElementCentralX(el.getElementCentralX() + delta)
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
    }

    fun centerMultiSelectionVertically() {
        if (multiSelection.size < 2) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val canvasH = elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        val minTop = multiSelection.minOf { it.getElementCentralY() - it.getElementHeight() / 2f }
        val maxBottom = multiSelection.maxOf { it.getElementCentralY() + it.getElementHeight() / 2f }
        val delta = (canvasH / 2f - (minTop + maxBottom) / 2f).roundToInt()
        if (delta == 0) return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            el.setElementCentralY(el.getElementCentralY() + delta)
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
    }

    fun multiSelectionOpacityPercent(): Int {
        val selectedOpacity = selectedElement?.takeIf { it in multiSelection }?.getOverallOpacityPercent()
        return selectedOpacity ?: multiSelection.firstNotNullOfOrNull { it.getOverallOpacityPercent() } ?: 100
    }

    fun beginMultiBatch(): List<ContentValues>? {
        val db = controllerManager.superConfigDatabaseHelper ?: return null
        return historyManager.captureConfigSnapshot(db, currentConfigId)
    }

    fun previewMultiSelectionOpacity(percent: Int) {
        val p = percent.coerceIn(10, 100)
        for (el in multiSelection) {
            el.setOverallOpacityPercent(p)
            el.invalidate()
        }
    }

    fun commitMultiBatch(before: List<ContentValues>?) {
        if (before == null) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        for (el in multiSelection) {
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
    }

    fun setMultiSelectionOpacity(percent: Int) {
        val before = beginMultiBatch() ?: return
        previewMultiSelectionOpacity(percent)
        commitMultiBatch(before)
    }

    fun applyRadiusPresetToMultiSelection(preset: Int) {
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            if (!CrownBatchOps.radiusEligible(el.elementType)) continue
            el.setRoundedPreset(preset)
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
    }

    fun applyContentModeToMultiSelection(mode: Int) {
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            if (!CrownBatchOps.quickFillEligible(el.elementType)) continue
            if (mode != Element.CROWN_CONTENT_MODE_TEXT && el.crownIconId() == null) {
                val tag = el.getPrimaryKeyValue()
                if (tag != null) applySmartBindIcon(el, tag, "")
                if (el.crownIconId() == null) {
                    el.setCrownIcon(
                        if (tag?.startsWith("k") == true) CrownSurfaceRenderer.ICON_KEYBOARD
                        else CrownSurfaceRenderer.ICON_GAMEPAD
                    )
                }
            }
            el.setCrownContentMode(mode)
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
    }

    fun applyAnchorStyleToMultiSelection() {
        if (multiSelection.isEmpty()) return
        val anchor = selectedElement?.takeIf { multiSelection.contains(it) } ?: multiSelection.firstOrNull() ?: return
        val style = anchor.getCrownStyle() ?: return
        val preset = anchor.crownMaterialPresetId()
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            el.applyCrownStyle(style)
            if (preset != null) {
                el.setCrownExtra(Element.CROWN_EXTRA_MATERIAL_PRESET, preset)
                el.persistCrownExtras()
            }
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, anchor.elementId)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_brush_applied))
    }

    fun applyMaterialThemeToSelection(theme: CrownMaterialTheme) {
        if (multiSelection.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            el.markCrownMaterial(theme)
            if (el is SimplifyPerformance) {
                el.save()
                continue
            }
            val currentStyle = el.getCrownStyle() ?: continue
            el.applyCrownStyle(
                CrownElementStyle(
                    normalColor = theme.defaultNormalColor,
                    pressedColor = theme.defaultPressedColor,
                    backgroundColor = theme.defaultBackgroundColor,
                    normalTextColor = currentStyle.normalTextColor?.let { theme.defaultNormalTextColor },
                    pressedTextColor = currentStyle.pressedTextColor?.let { theme.defaultPressedTextColor },
                    radius = currentStyle.radius,
                    thick = currentStyle.thick,
                    textSizePercent = currentStyle.textSizePercent
                )
            )
            el.updatePage()
            el.save()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
    }

    fun applyQuickFillToSelection(entries: List<Pair<String, String>>) {
        if (multiSelection.isEmpty() || entries.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        val items = multiSelection.mapNotNull { el ->
            val id = el.elementId ?: return@mapNotNull null
            CrownBatchOps.Item(
                id, el.elementType, el.getElementCentralX(), el.getElementCentralY(),
                el.getElementWidth(), el.getElementHeight()
            )
        }
        val eligibleIds = multiSelection.filter { it.supportsPrimaryKeyBinding() }.mapNotNull { it.elementId }.toSet()
        val orderedIds = CrownBatchOps.visualOrder(items).map { it.id }.filter { it in eligibleIds }
        val byId = multiSelection.associateBy { it.elementId }
        var filled = 0
        orderedIds.forEachIndexed { index, id ->
            val el = byId[id] ?: return@forEachIndexed
            val (tag, label) = entries[index % entries.size]
            el.bindPrimaryKey(tag, label)
            applySmartBindIcon(el, tag, label)
            el.updatePage()
            el.save()
            filled++
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, selectedElement?.elementId)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_multi_fill_applied, filled))
    }

    fun layoutMultiSelectionAsRow() = layoutMultiSelection(LayoutMode.ROW)

    fun layoutMultiSelectionAsColumn() = layoutMultiSelection(LayoutMode.COLUMN)

    fun layoutMultiSelectionAsGrid() = layoutMultiSelection(LayoutMode.GRID)

    private enum class LayoutMode { ROW, COLUMN, GRID }

    private fun layoutMultiSelection(mode: LayoutMode) {
        if (multiSelection.size < 2) return
        if (mode == LayoutMode.GRID && multiSelection.size < 4) return
        val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val canvasH = elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        val gap = dp(10)
        val items = multiSelection.mapNotNull(::batchItem)
        val placements = when (mode) {
            LayoutMode.ROW -> CrownBatchOps.layoutRow(items, canvasW, canvasH, gap)
            LayoutMode.COLUMN -> CrownBatchOps.layoutColumn(items, canvasW, canvasH, gap)
            LayoutMode.GRID -> CrownBatchOps.layoutGrid(items, canvasW, canvasH, gap)
        }
        val byId = multiSelection.associateBy { it.elementId }
        applyLayoutPositions(placements.mapNotNull { placement ->
            byId[placement.id]?.let { it to Pair(placement.centralX, placement.centralY) }
        }.toMap())
    }

    fun alignMultiSelectionCenterH() {
        if (multiSelection.size < 2) return
        val center = (multiSelection.minOf { it.getElementCentralX() - it.getElementWidth() / 2 } +
            multiSelection.maxOf { it.getElementCentralX() + (it.getElementWidth() + 1) / 2 }) / 2f
        moveSelectedElements { el -> Pair(center.roundToInt(), el.getElementCentralY()) }
    }

    fun alignMultiSelectionCenterV() {
        if (multiSelection.size < 2) return
        val center = (multiSelection.minOf { it.getElementCentralY() - it.getElementHeight() / 2 } +
            multiSelection.maxOf { it.getElementCentralY() + (it.getElementHeight() + 1) / 2 }) / 2f
        moveSelectedElements { el -> Pair(el.getElementCentralX(), center.roundToInt()) }
    }

    fun unifyMultiSelectionSize() {
        if (multiSelection.size < 2) return
        val reference = selectedElement?.takeIf { multiSelection.contains(it) } ?: multiSelection.first()
        val targetW = reference.getElementWidth()
        val targetH = reference.getElementHeight()
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        for (el in multiSelection) {
            if (el === reference) continue
            if (el.isAspectRatioLocked()) {
                val side = minOf(targetW, targetH)
                el.resizeTo(side, side)
            } else {
                el.resizeTo(targetW, targetH)
            }
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, reference.elementId)
        floatingToolbarController.refresh()
    }

    fun getMode(): Mode {
        return mode
    }

    //其他辅助方法----------------------------------

    /**
     * 根据提供的元素ID查找并返回对应的 Element 对象。
     *
     * @param elementId 要查找的元素的ID。
     * @return 如果找到，则返回 Element 对象；否则返回 null。
     */
    fun findElementById(elementId: Long): Element? {
        // 直接遍历类成员 'elementList' 列表
        for (element in elementList) {
            if (element.elementId == elementId) {
                return element
            }
        }
        return null // 如果没有找到
    }

    // 添加开始滚轮按住的方法
    fun startMouseScrollHold(scrollDirection: Int) {
        val activeGame = game ?: return
        // 立即发送一次滚轮事件（按下事件）
        activeGame.mouseVScroll(scrollDirection.toByte())

        // 创建持续滚动的Runnable
        val direction = scrollDirection
        val scrollRunnable = object : Runnable {
            override fun run() {
                // 发送重复的滚轮事件（按住事件）
                activeGame.mouseVScroll(direction.toByte())
                // 继续安排下一次滚动
                handler.postDelayed(this, MOUSE_SCROLL_REPEAT_INTERVAL.toLong())
            }
        }

        // 取消之前相同方向的滚动任务
        mouseScrollRunnableMap[scrollDirection]?.let { handler.removeCallbacks(it) }

        // 存储新的滚动任务
        mouseScrollRunnableMap[scrollDirection] = scrollRunnable

        // 安排首次重复滚动（延迟执行，区分按下和按住）
        handler.postDelayed(scrollRunnable, MOUSE_SCROLL_INITIAL_DELAY.toLong())
    }

    // 添加停止滚轮按住的方法
    fun stopMouseScrollHold(scrollDirection: Int) {
        mouseScrollRunnableMap[scrollDirection]?.let { handler.removeCallbacks(it) }
        mouseScrollRunnableMap.remove(scrollDirection)
    }

    // 辅助方法，创建一个什么都不做的安全处理器
    private fun createEmptyHandler(): SendEventHandler {
        return object : SendEventHandler {
            override fun sendEvent(down: Boolean) {
            }

            override fun sendEvent(analog1: Int, analog2: Int) {
            }
        }
    }

    fun getSendEventHandler(key: String?): SendEventHandler? {
        if (key != null && key.startsWith(DirectConfigAction.PREFIX)) {
            val target = DirectConfigAction.parse(key)
            if (target == null) return createEmptyHandler()
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    // A toggle button also emits false on a click. The touch transaction,
                    // not the logical button level, confirms this one-shot action.
                    if (dispatchingElement != null && target != currentConfigId
                        && controllerManager.superConfigDatabaseHelper!!.queryAllConfigIds().contains(target)) {
                        directConfigSwitch.request(dispatchingElement!!, target)
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        }
        val key = key!!
        if (key.matches("k\\d+".toRegex())) {
            val keyCode = key.substring(1).toInt()
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    sendKeyEvent(down, keyCode.toShort())
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key.matches("m\\d+".toRegex())) {
            val mouseCode = key.substring(1).toInt()
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    sendMouseEvent(mouseCode, down)
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key.startsWith("gb")) {
            // 前缀是 "gb"，说明这一定是一个组按键的ID
            val idString = key.substring(2) // 从第3个字符开始截取 (跳过 "gb")
            try {
                val elementId = idString.toLong()
                val element = findElementById(elementId)

                if (element is GroupButton) {
                    val groupButton = element as GroupButton
                    return object : SendEventHandler {
                        override fun sendEvent(down: Boolean) {
                            if (down) {
                                // 在UI线程上执行按钮的动作
                                handler.post { groupButton.triggerAction() }
                            }
                        }

                        override fun sendEvent(analog1: Int, analog2: Int) {
                            // GroupButton 不处理模拟量事件
                        }
                    }
                } else {
                    // 找到了ID，但它不是GroupButton，或者在加载期间没找到（返回null）
                    // 这是一个无效的配置，返回一个安全的空处理器
                    LimeLog.warning("EventHandler:" + "Invalid GroupButton configuration for key: " + key)
                    return createEmptyHandler()
                }
            } catch (e: NumberFormatException) {
                // ID部分无法解析为long，无效配置
                LimeLog.warning("EventHandler:" + "Failed to parse GroupButton ID for key: " + key + e)
                return createEmptyHandler()
            }
        } else if (key.matches("g\\d+".toRegex())) {
            val padCode = key.substring(1).toInt()
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        gamepadInputContext.inputMap = (gamepadInputContext.inputMap.toInt() or padCode).toShort()
                    } else {
                        gamepadInputContext.inputMap = (gamepadInputContext.inputMap.toInt() and padCode.inv()).toShort()
                    }
                    sendGamepadEvent()
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_GAMEPAD_LEFT_STICK) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                    gamepadInputContext.leftStickX = analog1.toShort()
                    gamepadInputContext.leftStickY = analog2.toShort()
                    sendGamepadEvent()
                }
            }
        } else if (key == SPECIAL_KEY_GAMEPAD_RIGHT_STICK) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                    gamepadInputContext.rightStickX = analog1.toShort()
                    gamepadInputContext.rightStickY = analog2.toShort()
                    sendGamepadEvent()
                }
            }
        } else if (key == SPECIAL_KEY_GAMEPAD_LEFT_TRIGGER) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        gamepadInputContext.leftTrigger = 0xFF.toByte()
                    } else {
                        gamepadInputContext.leftTrigger = 0.toByte()
                    }
                    sendGamepadEvent()
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_GAMEPAD_RIGHT_TRIGGER) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        gamepadInputContext.rightTrigger = 0xFF.toByte()
                    } else {
                        gamepadInputContext.rightTrigger = 0.toByte()
                    }
                    sendGamepadEvent()
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_SCROLL_UP) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        startMouseScrollHold(1)  // 开始向上滚动按住
                    } else {
                        stopMouseScrollHold(1)   // 停止向上滚动按住
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_SCROLL_DOWN) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        startMouseScrollHold(-1) // 开始向下滚动按住
                    } else {
                        stopMouseScrollHold(-1)  // 停止向下滚动按住
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_NULL) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_MODE_SWITCH) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        // 获取当前设置
                        val touchMode = java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
                            .queryConfigAttribute(currentConfigId, PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, false.toString()) as String?)
                        val enhancedTouch = java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
                            .queryConfigAttribute(currentConfigId, PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, false.toString()) as String?)

                        // 确定当前模式并切换到下一个模式
                        // 模式1: 经典鼠标模式 (touchMode=false, enhancedTouch=false)
                        // 模式2: 多点触控模式 (touchMode=false, enhancedTouch=true)
                        // 模式3: 触控板模式 (touchMode=true, enhancedTouch=false)

                        val contentValues = ContentValues()

                        if (!touchMode && !enhancedTouch) {
                            // 当前是经典鼠标模式 -> 切换到多点触控模式
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, false.toString())
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, true.toString())
                            controllerManager.touchController!!.setTouchMode(false)
                            controllerManager.touchController!!.setEnhancedTouch(true)
                            showToast(context.getString(R.string.touch_mode_multitouch))
                        } else if (!touchMode && enhancedTouch) {
                            // 当前是多点触控模式 -> 切换到触控板模式
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, true.toString())
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, false.toString())
                            controllerManager.touchController!!.setTouchMode(true)
                            controllerManager.touchController!!.setEnhancedTouch(false)
                            showToast(context.getString(R.string.touch_mode_trackpad))
                        } else {
                            // 当前是触控板模式 -> 切换到经典鼠标模式
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, false.toString())
                            contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, false.toString())
                            controllerManager.touchController!!.setTouchMode(false)
                            controllerManager.touchController!!.setEnhancedTouch(false)
                            showToast(context.getString(R.string.touch_mode_classic_mouse))
                        }

                        // 保存到数据库中
                        controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, contentValues)
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_CLASSIC_MOUSE_SWITCH) {
            return switchMouseMode(false, false, context.getString(R.string.touch_mode_classic_mouse))
        } else if (key == SPECIAL_KEY_TRACKPAD_MODE) {
            return switchMouseMode(true, false, context.getString(R.string.touch_mode_trackpad))
        } else if (key == SPECIAL_KEY_MULTI_TOUCH_MODE) {
            return switchMouseMode(false, true, context.getString(R.string.touch_mode_multitouch))
        } else if (key == SPECIAL_KEY_DS5_TOUCHPAD_CYCLE) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        val activeGame = game ?: return
                        val enabled = activeGame.screenDs5Touchpad.toggle()
                        val toastRes = if (enabled) R.string.toast_ds5_touchpad_on
                        else R.string.toast_ds5_touchpad_off
                        showToast(context.getString(toastRes))
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_PC_KEYBOARD_SWITCH) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        game?.toggleVirtualKeyboard()
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_ANDROID_KEYBOARD_SWITCH) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        game?.toggleKeyboard()
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_CONFIG_SWITCH) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (!down) {
                        return
                    }

                    try {
                        val configController = controllerManager.pageConfigController!!
                        val currentConfigId = configController.currentConfigId
                        val allConfigIds = controllerManager.superConfigDatabaseHelper!!.queryAllConfigIds()
                        val choices = CrownConfigChoiceFactory.create(
                            controllerManager.superConfigDatabaseHelper!!, allConfigIds, currentConfigId)
                        game?.showCrownConfigPicker(choices, { choice ->
                            if (!choice.isSelectable || choice.configId == currentConfigId) {
                                return@showCrownConfigPicker
                            }
                            configController.switchDirectlyToConfig(choice.configId)
                            showToast(context.getString(
                                R.string.toast_switched_to_config, choice.name))
                        }, { })
                    } catch (e: Exception) {
                        Toast.makeText(context, R.string.toast_config_list_load_failed, Toast.LENGTH_SHORT).show()
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_PAN_ZOOM_MODE) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        val activeGame = game ?: return
                        Toast.makeText(activeGame,
                            if (activeGame.getisTouchOverrideEnabled()) R.string.toast_pan_zoom_disabled_short else R.string.toast_pan_zoom_enabled_short,
                            Toast.LENGTH_SHORT).show()
                        activeGame.setisTouchOverrideEnabled(!activeGame.getisTouchOverrideEnabled())
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_OPEN_GAME_MENU) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        game?.showGameMenu(null)
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_EDIT_MODE_SWITCH) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        buttonVibrator()
                        game?.toggleBackKeyMenuType()
                        enterEditMode()
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_ENABLE_SWITCH) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        val enabled = controllerManager.pageConfigController!!.toggleTouchEnabled()
                        if (enabled) {
                            showToast(context.getString(R.string.toast_touch_enabled_short))
                        } else {
                            showToast(context.getString(R.string.toast_touch_disabled_short))
                        }
                    }
                }

                override fun sendDigitalSwitchEvent(down: Boolean, cleanup: Boolean) {
                    if (!cleanup) {
                        sendEvent(true)
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        } else if (key == SPECIAL_KEY_MOUSE_MOVE_ONLY) {
            return object : SendEventHandler {
                override fun sendEvent(down: Boolean) {
                    if (down) {
                        val activeGame = game ?: return
                        activeGame.toggleMouseMoveOnly()
                        if (activeGame.isMouseMoveOnlyEnabled) {
                            showToast(context.getString(R.string.layout_page_device_text_mmo_true_text))
                        } else {
                            showToast(context.getString(R.string.layout_page_device_text_mmo_false_text))
                        }
                    }
                }

                override fun sendEvent(analog1: Int, analog2: Int) {
                }
            }
        }
        return null
    }

    //鼠标模式切换
    private fun switchMouseMode(touchMode: Boolean, enhancedTouch: Boolean, toastMessage: String): SendEventHandler {
        return object : SendEventHandler {
            override fun sendEvent(down: Boolean) {
                if (down) {
                    val contentValues = ContentValues()
                    contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, touchMode.toString())
                    contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, enhancedTouch.toString())
                    controllerManager.touchController!!.setTouchMode(touchMode)
                    controllerManager.touchController!!.setEnhancedTouch(enhancedTouch)
                    showToast(toastMessage)
                    controllerManager.superConfigDatabaseHelper!!
                        .updateConfig(currentConfigId, contentValues)
                }
            }

            override fun sendEvent(analog1: Int, analog2: Int) {
            }
        }
    }

    fun sendKeyEvent(buttonDown: Boolean, keyCode: Short) {
        val activeGame = game ?: return
        activeGame.keyboardEvent(buttonDown, keyCode)
        //如果map中有对应按键的runnable，则删除该按键的runnable。
        keyEventRunnableMap[keyCode]?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            activeGame.keyboardEvent(buttonDown, keyCode)
        }
        //把这个按键的runnable放到map中，以便这个按键重新发送的时候，重置runnable。
        keyEventRunnableMap[keyCode] = runnable

        handler.postDelayed(runnable, 50)
        handler.postDelayed(runnable, 75)
    }

    fun sendMouseEvent(mouseId: Int, down: Boolean) {
        val activeGame = game ?: return
        if (down) controllerManager.pointer?.syncBeforeClick()
        activeGame.mouseButtonEvent(mouseId, down)
        mouseEventRunnableMap[mouseId]?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            activeGame.mouseButtonEvent(mouseId, down)
        }
        //把这个按键的runnable放到map中，以便这个按键重新发送的时候，重置runnable。
        mouseEventRunnableMap[mouseId] = runnable

        handler.postDelayed(runnable, 50)
        handler.postDelayed(runnable, 75)
    }

    fun sendMouseScroll(scrollDirection: Int) {
        val activeGame = game ?: return
        activeGame.mouseVScroll(scrollDirection.toByte())
        val runnable = Runnable {
            activeGame.mouseVScroll(scrollDirection.toByte())
        }
        handler.postDelayed(runnable, 50)
        handler.postDelayed(runnable, 75)
    }

    fun sendGamepadEvent() {
        val activeGame = game ?: return
        activeGame.controllerHandler.reportOscState(
            gamepadInputContext.inputMap.toInt(),
            gamepadInputContext.leftStickX,
            gamepadInputContext.leftStickY,
            gamepadInputContext.rightStickX,
            gamepadInputContext.rightStickY,
            gamepadInputContext.leftTrigger,
            gamepadInputContext.rightTrigger
        )

        val runnable = Runnable {
            activeGame.controllerHandler.reportOscState(
                gamepadInputContext.inputMap.toInt(),
                gamepadInputContext.leftStickX,
                gamepadInputContext.leftStickY,
                gamepadInputContext.rightStickX,
                gamepadInputContext.rightStickY,
                gamepadInputContext.leftTrigger,
                gamepadInputContext.rightTrigger
            )
        }
        handler.postDelayed(runnable, 50)
        handler.postDelayed(runnable, 75)
    }

    fun setButtonVibrator(buttonVibrator: Boolean) {
        this.buttonVibrator = buttonVibrator
    }

    fun setGameVibrator(gameVibrator: Boolean) {
        this.gameVibrator = gameVibrator
        if (!gameVibrator) {
            game?.controllerHandler?.submitLegacyDeviceRumble(0.toShort(), 0.toShort())
        }
    }

    fun buttonVibrator() {
        if (buttonVibrator) {
            rumbleSingleVibrator(1000.toShort(), 1000.toShort(), 50)
        }
    }

    fun gameVibrator(lowFreqMotor: Short, highFreqMotor: Short) {
        if (gameVibrator) {
            game?.controllerHandler?.submitLegacyDeviceRumble(lowFreqMotor, highFreqMotor)
        }
    }

    fun rumbleSingleVibrator(lowFreqMotor: Short, highFreqMotor: Short, vibratorTime: Int) {
        game?.controllerHandler?.playDeviceTouchHaptic(lowFreqMotor, highFreqMotor, vibratorTime)
    }
}
