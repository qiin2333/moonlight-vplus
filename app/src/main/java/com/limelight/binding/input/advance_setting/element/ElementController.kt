package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import kotlin.math.roundToInt
import android.preference.PreferenceManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.SeekBar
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
import com.limelight.binding.input.advance_setting.DirectConfigTransfer
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import com.limelight.binding.input.advance_setting.superpage.SuperPagesController

import java.util.ArrayList
import java.util.HashMap

class ElementController(private val controllerManager: ControllerManager, layout: FrameLayout, context: Context) {

    // 空按键
    private val context: Context = context
    internal val appContext: Context get() = context
    private val game: Game? = context as? Game
    private val handler: Handler = Handler(Looper.getMainLooper())
    private var currentToast: Toast? = null
    private val pageDeviceController: PageDeviceController = controllerManager.pageDeviceController!!

    private val elementList = ArrayList<Element>()

    val elements: List<Element>
        get() = elementList
    private val elementsLayout: FrameLayout = layout
    private var mode: Mode = Mode.Normal
    private var returnToGameMenuAfterEdit: (() -> Unit)? = null
    private var pageEdit: SuperPageLayout
    private val bottomViewAmount: Int
    private var editGridView: EditGridView
    private val elementLoader: CrownElementLoader
    private lateinit var resizeOverlay: CrownResizeOverlayView
    private var editGridWidth = 1
    private var currentConfigId: Long = 0
    private val state = CrownEditorState()
    private var gameVibrator = false
    private var buttonVibrator = false
    private var alignmentSnapEnabled = true

    // 拖动编辑开关变量（默认直接拖动）
    private var dragEditEnabled = false

    val surfaceRenderer = CrownSurfaceRenderer()
    var materialTheme: CrownMaterialTheme = CrownMaterialTheme.current(context)
    private val historyManager = CrownEditHistoryManager()
    private val floatingToolbarController = CrownFloatingToolbarController(context, this)
    private var playtestActive = false
    internal var contextEpoch = 0L
        private set
    internal val contexts: CrownContextSession = CrownContextSession(
        this, { controllerManager.superConfigDatabaseHelper }, { currentConfigId }, historyManager,
        refresh = { floatingToolbarController.refreshContexts() }
    )
    internal val layerEditPolicy: CrownLayerEditPolicy<Element> =
        CrownLayerEditPolicy(
            isInheritedElement = { contexts.isInheritedElementInEditingLayer(it) },
            isOwnedByOtherLayer = { contexts.isOtherLayerElementInEditingLayer(it) }
        )

    internal fun isContextEditing() = (mode === Mode.Edit || mode === Mode.Select) && !playtestActive
    internal fun contextButtonNames(): Map<Long, String> = controllerManager.superConfigDatabaseHelper
        ?.snapshotElements(currentConfigId).orEmpty().mapNotNull { row ->
            val id = row.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) ?: return@mapNotNull null
            val title = row.getAsString(Element.COLUMN_STRING_ELEMENT_TEXT)?.trim().orEmpty()
            if (title.isBlank() || title == "null") null else id to title
        }.toMap()

    internal fun contextKeyName(tag: String) = pageDeviceController.getKeyNameByValue(tag)

    private val actionRouter: CrownActionRouter by lazy {
        CrownActionRouter(
            context = context,
            controllerManager = controllerManager,
            handler = handler,
            isPlaytestMode = { playtestActive },
            isNormalMode = { mode === Mode.Normal },
            enterEditModeFromAction = {
                if (playtestActive) {
                    exitPlaytest()
                } else {
                    buttonVibrator()
                    game?.toggleBackKeyMenuType()
                    enterEditMode()
                }
            },
            showToast = { showToast(it) },
            currentConfigId = { currentConfigId },
            findElementById = { findElementById(it) },
            isElementsAttachedToWindow = { elementsLayout.isAttachedToWindow }
        )
    }

    private val inspectorAssembler: CrownInspectorAssembler by lazy {
        CrownInspectorAssembler(
            context = context,
            controllerManager = controllerManager,
            elementController = this,
            elementsLayout = elementsLayout,
            elementListProvider = { elementList },
            floatingToolbarRefresh = { floatingToolbarController.refresh() },
            openIconPickerFor = { floatingToolbarController.showIconPicker() },
            deleteInspectorElement = { deleteInspectorElement(it) }
        )
    }

    private val multiSelectOps: CrownMultiSelectOps by lazy {
        CrownMultiSelectOps(
            context = context,
            controllerManager = controllerManager,
            elementController = this,
            elementsLayout = elementsLayout,
            historyManager = historyManager,
            currentConfigIdProvider = { currentConfigId },
            multiSelectionProvider = { state.multiSelection },
            selectedElementProvider = { state.selectedElement },
            setSelectedElement = { state.selectedElement = it },
            applySmartBindIcon = { el, tag, label -> applySmartBindIcon(el, tag, label) },
            refreshToolbar = { floatingToolbarController.refresh() }
        )
    }
    private val activeEditorGestures = mutableSetOf<String>()
    private var pagesAlphaBeforeGesture = 1f

    fun setEditorGestureActive(source: String, active: Boolean) {
        if (mode !== Mode.Edit) return
        val wasActive = activeEditorGestures.isNotEmpty()
        if (active) activeEditorGestures.add(source) else activeEditorGestures.remove(source)
        val nowActive = activeEditorGestures.isNotEmpty()
        if (!wasActive && nowActive) {
            controllerManager.superPagesController?.let { pagesAlphaBeforeGesture = it.chromeAlpha }
            controllerManager.superPagesController?.chromeAlpha = 0f
            floatingToolbarController.onElementDragStarted()
        } else if (wasActive && !nowActive) {
            controllerManager.superPagesController?.chromeAlpha = pagesAlphaBeforeGesture
            floatingToolbarController.onElementDragFinished()
        }
    }

    private var safeAreaEnabled: Boolean = CrownMaterialTheme.isSafeAreaEnabled(context)
    private var idleFadeEnabled: Boolean = CrownMaterialTheme.isIdleFadeEnabled(context)
    private var lastGeneratedElementId = 0L

    private var gridSnapVisible = true
    private var anchorSizeListenerAttached = false

    private val idleFadeRunnable = Runnable {
        if (mode === Mode.Normal && idleFadeEnabled) {
            applyIdleFadeToElements(true)
        }
    }

    init {
        this.pageEdit = LayoutInflater.from(context).inflate(R.layout.page_edit, null) as SuperPageLayout
        this.pageEdit.edgeDocked = true
        this.pageEdit.preferLeftEdge = true
        this.pageEdit.fillWidth = false
        this.pageEdit.edgeTopInsetDp = 0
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
        this.editGridView.setMarqueeActivityListener { active -> setEditorGestureActive("marquee", active) }
        this.bottomViewAmount = elementsLayout.childCount
        this.elementLoader = CrownElementLoader(
            controllerManager = controllerManager,
            context = context,
            elementController = this,
            pageDeviceController = pageDeviceController,
            elementsLayout = elementsLayout,
            elementList = elementList,
            editGridView = editGridView,
            bottomViewAmount = bottomViewAmount
        )
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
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

        private val PREF_CROWN_ALIGNMENT_SNAP_ENABLED = "crown_alignment_snap_enabled"
        private const val ALIGNMENT_SNAP_THRESHOLD_DP = 8
        private const val IDLE_FADE_TIMEOUT_MS = 3000L
        private const val IDLE_FADE_ALPHA = 0.32f

        private const val MOUSE_SCROLL_INITIAL_DELAY = 150 // 初始延迟（毫秒）
        private var MOUSE_SCROLL_REPEAT_INTERVAL = 100 // 重复间隔（毫秒）

        @JvmStatic
        fun setMouseScrollRepeatInterval(interval: Int) {
            MOUSE_SCROLL_REPEAT_INTERVAL = interval
            CrownActionRouter.setMouseScrollRepeatInterval(interval)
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
        if (state.selectedElement === element) return
        val previous = state.selectedElement
        state.selectedElement = element
        if (previous != null) previous.invalidate()
        if (element != null) element.invalidate()
        if (mode === Mode.Edit) {
            floatingToolbarController.refresh()
        }
    }

    fun getSelectedElement(): Element? = state.selectedElement

    internal fun clearContextSelection() {
        val previous = state.multiSelection.toList()
        val hadMulti = previous.isNotEmpty()
        state.multiSelection.clear()
        if (hadMulti) previous.forEach { it.invalidate() }
        if (state.selectedElement != null) {
            setSelectedElement(null)
        } else if (hadMulti && mode === Mode.Edit) {
            floatingToolbarController.refresh()
        }
    }

    internal fun pruneHiddenContextSelection() {
        if (state.multiSelection.isEmpty()) return
        val hidden = state.multiSelection.filter { it.visibility != View.VISIBLE }
        if (hidden.isEmpty()) return
        state.multiSelection.removeAll(hidden.toSet())
        hidden.forEach { it.invalidate() }
        if (mode === Mode.Edit) floatingToolbarController.refresh()
    }

    fun isSelectedElement(element: Element): Boolean {
        return state.selectedElement === element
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
            if (fade && el.crownMaterialPresetId() != CrownMaterialTheme.PLAIN_TEXT.id) {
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
                inspectorAssembler.applyCrownAutoColorsToAll()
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

        CrownAddDrawer(
            page = pageEdit,
            canvas = elementsLayout,
            controller = this,
            onAdd = ::createElementFromTemplate,
            onBundle = ::applyTemplateBundle
        ).bind()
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
    }

    private fun createElementFromTemplate(template: ContentValues, dropCenter: Pair<Int, Int>?) {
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
        mergedExtras[Element.CROWN_EXTRA_MATERIAL_PRESET] = themeForNewElement(elType).id
        cv.put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, Gson().toJson(mergedExtras))
        val w = cv.getAsInteger(Element.COLUMN_INT_ELEMENT_WIDTH) ?: dp(56)
        val h = cv.getAsInteger(Element.COLUMN_INT_ELEMENT_HEIGHT) ?: dp(56)
        val (spawnX, spawnY) = if (dropCenter != null) {
            val canvasW = elementsLayout.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
            val canvasH = elementsLayout.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
            val halfW = w / 2
            val halfH = h / 2
            val x = dropCenter.first.coerceIn(halfW, (canvasW - halfW).coerceAtLeast(halfW))
            val y = dropCenter.second.coerceIn(halfH, (canvasH - halfH).coerceAtLeast(halfH))
            Pair(x, y)
        } else {
            findSmartSpawnCenter(w, h)
        }
        cv.put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, spawnX)
        cv.put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, spawnY)
        val created = addElement(cv)
        val after = historyManager.captureConfigSnapshot(dbHelper, currentConfigId)
        historyManager.commitFullConfig(before, after, created.elementId)
        setSelectedElement(created)
        if (dropCenter == null) controllerManager.superPagesController?.let { pages ->
            pages.openNewPage(pages.pageNull)
        }
        floatingToolbarController.refresh()
    }

    private fun themeForNewElement(type: Int): CrownMaterialTheme =
        if (materialTheme.supports(type)) materialTheme else CrownMaterialTheme.FROSTED_GLASS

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
            element.setCrownExtra(Element.CROWN_EXTRA_MATERIAL_PRESET, themeForNewElement(element.elementType).id)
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
        showToast(context.getString(R.string.crown_bundle_added, label))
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
        floatingToolbarController.dismissContexts()
        cancelActiveInput()
        handler.removeCallbacksAndMessages(null)
        elementLoader.releaseAll()
    }

    fun getHandler(): Handler {
        return handler
    }

    fun beginElementEvent(element: Element, event: MotionEvent): Boolean =
        actionRouter.beginElementEvent(element, event)

    fun endElementEvent(element: Element, action: Int) = actionRouter.endElementEvent(element, action)

    internal fun runForActiveTouch(element: Element, press: () -> Unit) = actionRouter.runForActiveTouch(element, press)

    fun cancelDirectConfigSwitch() = actionRouter.cancelDirectConfigSwitch()

    fun finishStreamTouch(action: Int) = actionRouter.finishStreamTouch(action)

    fun loadAllElement(configId: Long) {
        floatingToolbarController.dismissContexts()
        cancelActiveInput()
        actionRouter.cancelDirectConfigSwitch()
        val profileChanged = currentConfigId != configId
        if (profileChanged) {
            historyManager.clear()
            state.resetTools()
            editGridView.setMarqueeEnabled(false)
            floatingToolbarController.dismissPopovers()
            if (mode === Mode.Edit) {
                controllerManager.superPagesController?.let { pages ->
                    if (pages.pageNow !== pageEdit) pages.openNewPage(pages.pageNull)
                }
            }
        }
        state.resetForReload()
        clearAlignmentGuides()
        currentConfigId = configId
        elementLoader.loadAll(configId)
        contexts.load(keepSelection = !profileChanged)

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
        contexts.prepareNew(contentValues)
        controllerManager.superConfigDatabaseHelper!!.insertElement(contentValues)

        val element = elementLoader.load(configId, elementId)
        if (element.crownExtraString(CrownContexts.EXTRA) != null) contexts.load(keepSelection = true)
        if (element is GroupButton) element.linkChildElements(elementList)
        element.persistCrownLayoutExtras()
        return element
    }

    fun updateElement(elementId: Long, contentValues: ContentValues) {
        if (playtestActive) return
        controllerManager.superConfigDatabaseHelper!!.updateElement(currentConfigId, elementId, contentValues)
    }

    fun deleteElement(element: Element) {
        deleteElementInternal(element, reloadContexts = true)
    }

    /** Used inside a caller-owned DB edit transaction; the caller persists or reloads contexts. */
    internal fun deleteElementInTransaction(element: Element) {
        deleteElementInternal(element, reloadContexts = false)
    }

    private fun deleteElementInternal(element: Element, reloadContexts: Boolean) {
        if (playtestActive) return
        if (element !in elementList) return
        val elementId = element.elementId ?: return
        val releasedGroupChildren = if (element is GroupButton) {
            element.getChildIds().mapNotNull(::findElementById)
        } else {
            emptyList()
        }
        controllerManager.superConfigDatabaseHelper!!.deleteElement(currentConfigId, elementId)
        elementLoader.detach(element)
        elementList.remove(element)
        state.multiSelection.remove(element)
        if (state.selectedElement === element) setSelectedElement(null)
        if (reloadContexts && element.crownExtraString(CrownContexts.EXTRA) != null) {
            contexts.load(keepSelection = true)
        }
        elementList.filterIsInstance<GroupButton>().forEach { it.forgetChild(element) }
        if (releasedGroupChildren.isNotEmpty()) {
            val remainingHiddenChildSets = elementList
                .filterIsInstance<GroupButton>()
                .filter { it.areChildrenHidden() }
                .map { it.getChildIds() }
            val restoreIds = CrownGroupGraph.childrenToRestoreOnGroupDelete(
                deletedGroupId = elementId,
                directChildIds = releasedGroupChildren.mapNotNull { it.elementId },
                remainingHiddenGroupChildSets = remainingHiddenChildSets
            )
            releasedGroupChildren.forEach { child ->
                if (child in elementList && child.elementId in restoreIds) {
                    child.setGroupHidden(false)
                }
            }
        }
    }

    fun adjustLayer(element: Element) {
        elementLoader.adjustLayer(element)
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

    internal fun openWheelGroupInspector(group: GroupButton) {
        if (group !in elementList || mode != Mode.Edit) return
        val pages = superPagesController
        val wheel = state.selectedElement as? WheelPad
        val previous = pages.pageNow
        setSelectedElement(group)
        val page = group.getInfoPage()
        toggleInfoPage(page)
        if (wheel == null || previous.getTag(R.id.crown_auto_color_owner) !== wheel) return
        page.setPageReturnListener(object : SuperPageLayout.ReturnListener {
            override fun returnCallBack() {
                if (pages.pageNow !== page) return
                if (wheel in elementList && page.lastPage === previous) {
                    pages.returnToPreviousPage(page)
                    setSelectedElement(wheel)
                    wheel.updatePage()
                } else {
                    pages.openNewPage(pages.pageNull)
                }
                floatingToolbarController.refresh()
            }
        })
    }

    fun toggleInfoPage(elementSettingPage: SuperPageLayout) {
        if (elementSettingPage === controllerManager.superPagesController!!.pageNow) {
            elementSettingPage.pageReturn()
        } else {
            // Keep the approved 320dp width; only fill the safe vertical viewport.
            elementSettingPage.edgeDocked = true
            elementSettingPage.preferLeftEdge = false
            elementSettingPage.fillWidth = false
            elementSettingPage.edgeTopInsetDp = 0
            floatingToolbarController.dismissPopovers()
            inspectorAssembler.prepareInspectorPage(elementSettingPage, state.selectedElement)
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

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).roundToInt()
    }

    val currentEditingPage: SuperPageLayout
        get() = controllerManager.superPagesController!!.pageNow

    /** Starts a new edit session; reopening a detail page does not change its return destination. */
    fun enterEditMode(onReturnToGameMenu: (() -> Unit)? = null) {
        returnToGameMenuAfterEdit = onReturnToGameMenu
        historyManager.clear()
        state.resetTools()
        playtestActive = false
        changeMode(Mode.Edit)
        open()
        floatingToolbarController.onModeChanged(Mode.Edit)
    }

    fun isPlaytestMode(): Boolean = playtestActive

    fun enterPlaytest() {
        if (mode !== Mode.Edit || playtestActive) return
        floatingToolbarController.dismissPopovers()
        controllerManager.superPagesController?.let { pages ->
            if (pages.pageNow !== pages.pageNull) pages.openNewPage(pages.pageNull)
        }
        state.selectedElement = null
        state.resetTools()
        editGridView.setMarqueeEnabled(false)
        clearAlignmentGuides()
        playtestActive = true
        contexts.resetEditingLayer()
        changeMode(Mode.Normal)
    }

    fun exitPlaytest() {
        if (!playtestActive) return
        playtestActive = false
        changeMode(Mode.Edit)
        controllerManager.superPagesController?.let { pages ->
            if (pages.pageNow !== pages.pageNull) pages.openNewPage(pages.pageNull)
        }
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
        if (activeEditorGestures.isNotEmpty()) {
            activeEditorGestures.clear()
            controllerManager.superPagesController?.chromeAlpha = pagesAlphaBeforeGesture
            floatingToolbarController.onElementDragFinished()
        }
        actionRouter.cancelMacros()

        val leavingToNormal = this.mode !== Mode.Normal && mode === Mode.Normal
        if (this.mode === Mode.Normal) {
            cancelActiveInput()
        }
        this.mode = mode
        if (leavingToNormal) {
            contexts.resetEditingLayer()
        } else if (mode === Mode.Edit || mode === Mode.Select) {
            contexts.applyCanvasLayerState()
        }
        when (mode) {
            Mode.Normal -> {
                state.selectedElement = null
                state.resetTools()
                controllerManager.touchController!!.enableTouch(
                    controllerManager.pageConfigController!!.isTouchEnabled())
                clearAlignmentGuides()
                editGridView.setOnClickListener(null)
                editGridView.setMarqueeEnabled(false)
                elementsLayout.removeView(editGridView)
                elementsLayout.removeView(resizeOverlay)
                state.lastTapElement = null
                state.hazardHapticElement = null
                if (!playtestActive) {
                    applyIdleFadeToElements(false)
                    if (idleFadeEnabled) {
                        scheduleIdleFade()
                    }
                }
            }
            Mode.Edit -> {
                state.selectedElement = null
                handler.removeCallbacks(idleFadeRunnable)
                applyIdleFadeToElements(false)
                controllerManager.touchController!!.enableTouch(false)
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
                state.lastTapElement = null
                state.hazardHapticElement = null
                val host = elementsLayout.parent as? ViewGroup
                if (host != null) {
                    floatingToolbarController.attachTo(host, host.indexOfChild(elementsLayout) + 1)
                }
            }
            Mode.Select -> {
                handler.removeCallbacks(idleFadeRunnable)
                applyIdleFadeToElements(false)
                state.resetTools()
                clearAlignmentGuides()
                editGridView.setOnClickListener(null)
                editGridView.setMarqueeEnabled(false)
                elementsLayout.removeView(editGridView)
                elementsLayout.removeView(resizeOverlay)
                state.lastTapElement = null
                state.hazardHapticElement = null
            }
        }
        state.applyMode(elementList, mode)
        floatingToolbarController.onModeChanged(mode)
    }

    private fun handleEmptyCanvasTap() {
        if (floatingToolbarController.hasOpenPopovers()) {
            floatingToolbarController.dismissPopovers()
            floatingToolbarController.refresh()
            return
        }
        if (state.armedStyle != null) {
            state.armedStyle = null
            editGridView.setMarqueeEnabled(state.multiSelectMode)
            floatingToolbarController.refresh()
            showToast(context.getString(R.string.crown_brush_cancelled))
            return
        }
        val pages = controllerManager.superPagesController
        if (pages != null && pages.pageNow !== pages.pageNull) {
            pages.openNewPage(pages.pageNull)
        }
        if (!state.multiSelectMode && state.selectedElement != null) {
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

    private class NudgeSession(
        val before: List<ContentValues>?,
        val dirtyElements: LinkedHashSet<Element> = LinkedHashSet()
    )

    private var activeNudgeSession: NudgeSession? = null

    fun beginNudgeSession(): Any {
        val db = controllerManager.superConfigDatabaseHelper
        val before = db?.let { historyManager.captureConfigSnapshot(it, currentConfigId) }
        val session = NudgeSession(before)
        activeNudgeSession = session
        return session
    }

    fun endNudgeSession(token: Any?, moved: Boolean) {
        val session = token as? NudgeSession
        if (activeNudgeSession === session) {
            activeNudgeSession = null
        }
        if (!moved || session == null) return
        for (el in session.dirtyElements) {
            el.updatePage()
            el.save()
            el.persistCrownLayoutExtras()
        }
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = session.before ?: return
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, state.selectedElement?.elementId)
        if (mode === Mode.Edit) {
            floatingToolbarController.refresh()
        }
    }

    fun nudgeElement(element: Element, dx: Int, dy: Int, recordHistory: Boolean = true): Boolean {
        if (!layerEditPolicy.canEditGeometry(element) || (dx == 0 && dy == 0)) return false
        val db = controllerManager.superConfigDatabaseHelper
        val beforeFull = if (recordHistory && element is GroupButton) {
            db?.let { historyManager.captureConfigSnapshot(it, currentConfigId) }
        } else {
            null
        }
        val beforeSingle = if (recordHistory && element !is GroupButton) captureSnapshot(element) else null
        val oldX = element.getElementCentralX()
        val oldY = element.getElementCentralY()
        element.applySnappedCentralPosition(oldX + dx, oldY + dy)
        val actualDx = element.getElementCentralX() - oldX
        val actualDy = element.getElementCentralY() - oldY
        if (actualDx == 0 && actualDy == 0) return false
        val deferPersist = !recordHistory && activeNudgeSession != null
        fun persistMove(el: Element) {
            if (deferPersist) {
                activeNudgeSession?.dirtyElements?.add(el)
            } else {
                el.updatePage()
                el.save()
                el.persistCrownLayoutExtras()
            }
        }
        persistMove(element)
        val visited = HashSet<Element>()
        visited.add(element)
        fun moveFollowers(owner: Element) {
            if (owner !is GroupButton) return
            for (child in owner.positionFollowers()) {
                if (!layerEditPolicy.canEditGeometry(child)) continue
                if (!visited.add(child)) continue
                child.applySnappedCentralPosition(
                    child.getElementCentralX() + actualDx,
                    child.getElementCentralY() + actualDy
                )
                persistMove(child)
                moveFollowers(child)
            }
        }
        moveFollowers(element)
        if (recordHistory) {
            if (element is GroupButton) {
                if (db != null && beforeFull != null) {
                    val after = historyManager.captureConfigSnapshot(db, currentConfigId)
                    historyManager.commitFullConfig(beforeFull, after, state.selectedElement?.elementId)
                    if (mode === Mode.Edit) floatingToolbarController.refresh()
                }
            } else {
                commitElementChange(element, beforeSingle)
            }
        }
        return true
    }

    fun nudgeMultiSelection(dx: Int, dy: Int, recordHistory: Boolean = true): Boolean {
        val deferPersist = !recordHistory && activeNudgeSession != null
        return multiSelectOps.nudgeMultiSelection(dx, dy, recordHistory, deferPersist) { movedEl ->
            activeNudgeSession?.dirtyElements?.add(movedEl)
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

    internal fun restoreAfterRolledBackEdit(
        configId: Long,
        editingLayerId: String,
        selectedElementId: Long?,
        selectedIds: Set<Long>
    ) {
        loadAllElement(configId)
        // Reload replaces every Element instance; cached inspector listeners still
        // refer to the detached objects, just as after undo/redo.
        controllerManager.superPagesController?.let { pages ->
            if (pages.pageNow !== pages.pageNull && pages.pageNow !== pageEdit) {
                pages.openNewPage(pages.pageNull)
            }
        }
        if (contexts.editingLayerId != editingLayerId) {
            contexts.setEditingLayer(editingLayerId)
        }
        state.multiSelection.clear()
        for (element in elementList) {
            val id = element.elementId
            if (id != null && id in selectedIds) state.multiSelection.add(element)
        }
        state.selectedElement = selectedElementId?.let(::findElementById)
        state.selectedElement?.invalidate()
    }

    private fun replayHistoryResult(result: CrownEditHistoryManager.ReplayResult) {
        result.theme?.let { id ->
            materialTheme = CrownMaterialTheme.fromId(id)
            CrownMaterialTheme.setCurrent(context, materialTheme)
        }
        reloadAfterEdit(result.focusElementId)
    }

    private fun reloadAfterEdit(focusElementId: Long?) {
        val selectedIds = state.multiSelection.mapNotNullTo(mutableSetOf()) { it.elementId }
        loadAllElement(currentConfigId)
        state.applyMode(elementList, mode)
        state.restoreSelection(elementList, selectedIds)
        controllerManager.superPagesController?.let { pages ->
            if (pages.pageNow !== pages.pageNull && pages.pageNow !== pageEdit) {
                pages.openNewPage(pages.pageNull)
            }
        }
        val focus = focusElementId?.let { findElementById(it) }
        state.selectedElement = focus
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

    fun isMultiSelectMode(): Boolean = state.multiSelectMode

    fun isInMultiSelection(element: Element): Boolean = state.multiSelection.contains(element)

    fun getMultiSelectionCount(): Int = state.multiSelection.size

    fun toggleMultiSelectMode() {
        state.multiSelectMode = !state.multiSelectMode
        if (state.multiSelectMode) {
            state.tapToBindMode = false
            state.armedStyle = null
            state.multiSelection.clear()
            state.selectedElement?.let { state.multiSelection.add(it) }
        } else {
            state.multiSelection.clear()
        }
        editGridView.setMarqueeEnabled(state.multiSelectMode)
        for (el in elementList) {
            el.invalidate()
        }
        floatingToolbarController.refresh()
    }

    fun isTapToBindMode(): Boolean = state.tapToBindMode

    fun toggleTapToBindMode() {
        state.tapToBindMode = !state.tapToBindMode
        if (state.tapToBindMode) {
            state.multiSelectMode = false
            state.multiSelection.clear()
            state.armedStyle = null
            editGridView.setMarqueeEnabled(false)
        }
        floatingToolbarController.refresh()
    }

    private fun handleMarqueeFinished(left: Float, top: Float, right: Float, bottom: Float) {
        if (state.armedStyle != null) {
            applyArmedStyleInRect(left, top, right, bottom)
        } else {
            selectElementsInRect(left, top, right, bottom)
        }
    }

    private fun applyArmedStyleInRect(left: Float, top: Float, right: Float, bottom: Float) {
        val brush = state.armedStyle ?: return
        if (right - left < 8f || bottom - top < 8f) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        var count = 0
        for (el in elementList) {
            if (el.visibility != View.VISIBLE || !layerEditPolicy.canEditAppearance(el)) continue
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
        historyManager.commitFullConfig(before, after, state.selectedElement?.elementId)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_brush_applied))
    }

    private fun selectElementsInRect(left: Float, top: Float, right: Float, bottom: Float) {
        if (right - left < 8f || bottom - top < 8f) return
        for (el in elementList) {
            if (el.visibility != View.VISIBLE) continue
            val elLeft = el.getElementCentralX() - el.getElementWidth() / 2f
            val elTop = el.getElementCentralY() - el.getElementHeight() / 2f
            val elRight = elLeft + el.getElementWidth()
            val elBottom = elTop + el.getElementHeight()
            if (elLeft < right && elRight > left && elTop < bottom && elBottom > top) {
                state.multiSelection.add(el)
            }
        }
        state.multiSelection.lastOrNull()?.let { setSelectedElement(it) }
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
        if (inHazard && state.hazardHapticElement !== element) {
            element.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        state.hazardHapticElement = if (inHazard) element else null
    }

    fun isStyleBrushArmed(): Boolean = state.armedStyle != null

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
        if (state.armedStyle != null) {
            state.armedStyle = null
            editGridView.setMarqueeEnabled(state.multiSelectMode)
            floatingToolbarController.refresh()
            showToast(context.getString(R.string.crown_brush_cancelled))
            return
        }
        val style = element.getCrownStyle() ?: return
        state.armedStyle = style
        editGridView.setMarqueeEnabled(true)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_brush_armed))
    }

    fun handleElementTapInEditMode(element: Element) {
        if (floatingToolbarController.hasOpenPopovers()) {
            floatingToolbarController.dismissPopovers()
        }
        val now = SystemClock.uptimeMillis()
        val isDoubleTap = element === state.lastTapElement && now - state.lastTapTimeMs <= 320L
        state.lastTapElement = element
        state.lastTapTimeMs = now
        if (state.multiSelectMode) {
            if (!state.multiSelection.remove(element)) {
                state.multiSelection.add(element)
                setSelectedElement(element)
            } else {
                setSelectedElement(state.multiSelection.lastOrNull())
            }
            element.invalidate()
            floatingToolbarController.refresh()
            return
        }

        val brush = state.armedStyle
        if (brush != null) {
            if (element === state.selectedElement) {
                floatingToolbarController.refresh()
                showToast(context.getString(R.string.crown_brush_armed))
                return
            }
            if (!layerEditPolicy.canEditAppearance(element)) {
                showToast(context.getString(R.string.crown_ctx_inherited_lock_hint))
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
        if (!state.tapToBindMode) {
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

    fun onBeginElementDrag(element: Element) {
        val isBatch = state.multiSelectMode && element in state.multiSelection
        val moving = linkedSetOf<Element>()
        fun collect(el: Element) {
            if (!layerEditPolicy.canEditGeometry(el)) return
            if (el !in elementList || !moving.add(el)) return
            (el as? GroupButton)?.positionFollowers()?.forEach(::collect)
        }
        if (isBatch) state.multiSelection.forEach(::collect) else collect(element)
        if (isBatch || moving.size > 1) {
            val db = controllerManager.superConfigDatabaseHelper
            state.multiDragBeforeSnapshot = db?.let { historyManager.captureConfigSnapshot(it, currentConfigId) }
            state.multiDragStartCenters = moving.associateWith { Pair(it.getElementCentralX(), it.getElementCentralY()) }
        } else {
            state.multiDragBeforeSnapshot = null
            state.multiDragStartCenters = emptyMap()
        }
        setEditorGestureActive("element", true)
    }

    fun isSharedElementDrag(): Boolean = state.multiDragStartCenters.isNotEmpty()

    fun moveMultiSelectionBy(dx: Int, dy: Int) {
        if (state.multiDragStartCenters.isEmpty()) return
        val moving = state.multiDragStartCenters.filterKeys(layerEditPolicy::canEditGeometry)
        if (moving.isEmpty()) return
        var adjustedDx = editGridHandle(dx)
        var adjustedDy = editGridHandle(dy)
        var xGuide = EditGridView.NO_GUIDE
        var yGuide = EditGridView.NO_GUIDE

        if (alignmentSnapEnabled) {
            var minLeft = Int.MAX_VALUE
            var maxRight = Int.MIN_VALUE
            var minTop = Int.MAX_VALUE
            var maxBottom = Int.MIN_VALUE
            for ((el, start) in moving) {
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
                if (el in state.multiDragStartCenters || el.visibility != View.VISIBLE) {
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

        // Keep each member's offset from the others, including linked group children.
        val minDx = moving.maxOf { (el, start) -> minOf(0, el.centralXMin - start.first) }
        val maxDx = moving.minOf { (el, start) -> maxOf(0, el.centralXMax - start.first) }
        val minDy = moving.maxOf { (el, start) -> minOf(0, el.centralYMin - start.second) }
        val maxDy = moving.minOf { (el, start) -> maxOf(0, el.centralYMax - start.second) }
        val clampedDx = adjustedDx.coerceIn(minDx, maxDx)
        val clampedDy = adjustedDy.coerceIn(minDy, maxDy)
        updateAlignmentGuides(
            if (clampedDx == adjustedDx) xGuide else EditGridView.NO_GUIDE,
            if (clampedDy == adjustedDy) yGuide else EditGridView.NO_GUIDE
        )
        for ((el, start) in moving) {
            el.applySnappedCentralPosition(start.first + clampedDx, start.second + clampedDy)
            el.updatePage()
        }
    }

    fun saveMultiSelection() {
        for (el in state.multiDragStartCenters.keys) {
            if (!layerEditPolicy.canEditGeometry(el)) continue
            el.save()
            el.persistCrownLayoutExtras()
        }
        val db = controllerManager.superConfigDatabaseHelper
        val before = state.multiDragBeforeSnapshot
        if (db != null && before != null) {
            val after = historyManager.captureConfigSnapshot(db, currentConfigId)
            historyManager.commitFullConfig(before, after, state.selectedElement?.elementId)
        }
        state.multiDragBeforeSnapshot = null
        state.multiDragStartCenters = emptyMap()
        floatingToolbarController.refresh()
    }

    fun notifyElementTransformed(element: Element) {
        setEditorGestureActive("element", true)
    }

    fun notifyElementTransformFinished(element: Element) {
        setEditorGestureActive("element", false)
    }

    fun openQuickKeyPicker(
        element: Element,
        slot: String = Element.COLUMN_STRING_ELEMENT_VALUE,
        onApplied: (() -> Unit)? = null
    ) {
        val slots = contextSlots(element)
        val allowed = if (slot == Element.COLUMN_STRING_ELEMENT_VALUE) {
            element.supportsPrimaryKeyBinding() || (layerEditPolicy.usesLayerBindingOverride(element) && slot in slots)
        } else {
            slot in slots
        }
        if (!allowed) return
        val set = contexts.setId
        val callback = PageDeviceController.DeviceCallBack { key ->
            if (!isContextEditing() || contexts.setId != set) return@DeviceCallBack
            val valueTag = key.tag?.toString() ?: return@DeviceCallBack
            val label = key.text?.toString() ?: pageDeviceController.getKeyNameByValue(valueTag)
            applyQuickKey(element, valueTag, label, slot)
            onApplied?.invoke()
        }
        val initial = contexts.resolveForEditingLayer(element, slot)?.tag
            ?: if (slot == Element.COLUMN_STRING_ELEMENT_VALUE) element.getPrimaryKeyValue() else null
        pageDeviceController.open(callback, View.VISIBLE, View.VISIBLE, View.VISIBLE, initial)
    }

    fun applyQuickKeyToSelected(valueTag: String, label: String) {
        val target = state.selectedElement
        if (target == null) {
            showToast(context.getString(R.string.crown_bind_hint))
            return
        }
        applyQuickKey(target, valueTag, label)
    }

    private fun applyQuickKey(
        target: Element,
        valueTag: String,
        label: String,
        slot: String = Element.COLUMN_STRING_ELEMENT_VALUE
    ) {
        if (target !in elementList) return
        val slots = contextSlots(target)
        val allowed = if (slot == Element.COLUMN_STRING_ELEMENT_VALUE) {
            target.supportsPrimaryKeyBinding() || (layerEditPolicy.usesLayerBindingOverride(target) && slot in slots)
        } else {
            slot in slots
        }
        if (!allowed) {
            showToast(context.getString(R.string.crown_bind_unsupported))
            return
        }
        val set = contexts.setId
        val layerId = contexts.editingLayerId
        val model = contexts.model
        val id = target.elementId ?: return
        val isLayerOwned = layerId.isNotEmpty() && model.ownerLayer(id) == layerId
        val isBaseOverrideInLayer = layerId.isNotEmpty() && !isLayerOwned
        val overrideCondition = isBaseOverrideInLayer || model.get(id, set, "", slot) != null
        if (overrideCondition && slot in slots) {
            if (!CrownContexts.supports(valueTag)) {
                showToast(context.getString(R.string.crown_ctx_toast_bind_original_in_props))
                return
            }
            val storedLabel = if (CrownContexts.parseLayerAction(valueTag) != null) "" else label
            val updated = try {
                model.bind(id, set, layerId, slot, CrownOverride(valueTag, storedLabel))
            } catch (error: IllegalArgumentException) {
                showToast(formatContextError(context, error))
                return
            }
            if (contexts.save(updated)) {
                advanceTapBindSelection(target)
                showToast(context.getString(R.string.crown_bind_applied, label))
            }
            return
        }
        if (layerId.isNotEmpty() && model.get(id, set, layerId, slot) != null) {
            val cleared = try {
                model.bind(id, set, layerId, slot, null)
            } catch (error: IllegalArgumentException) {
                LimeLog.warning("ElementController: failed to clear layer slot binding: ${error.javaClass.simpleName}: ${error.message}")
                null
            }
            if (cleared != null && !contexts.save(cleared)) return
        }
        val before = captureSnapshot(target)
        if (!writeRawSlotBinding(target, slot, valueTag, label)) return
        commitElementChange(target, before)
        advanceTapBindSelection(target)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_bind_applied, label))
    }

    private fun writeRawSlotBinding(
        target: Element,
        slot: String,
        valueTag: String,
        label: String
    ): Boolean {
        if (slot == Element.COLUMN_STRING_ELEMENT_VALUE) {
            target.bindPrimaryKey(valueTag, label)
            applySmartBindIcon(target, valueTag, label)
            target.updatePage()
            target.save()
            return true
        }
        if (applyInMemorySlotBinding(target, slot, valueTag)) {
            target.updatePage()
            target.save()
            return true
        }
        val id = target.elementId ?: return false
        val values = ContentValues().apply { put(slot, valueTag) }
        updateElement(id, values)
        return true
    }

    private fun applyInMemorySlotBinding(
        target: Element,
        slot: String,
        valueTag: String
    ): Boolean {
        when (target) {
            is DigitalPad -> when (slot) {
                Element.COLUMN_STRING_ELEMENT_UP_VALUE -> target.setElementUpValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_DOWN_VALUE -> target.setElementDownValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_LEFT_VALUE -> target.setElementLeftValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE -> target.setElementRightValue(valueTag)
                else -> return false
            }
            is DigitalStick -> when (slot) {
                Element.COLUMN_STRING_ELEMENT_UP_VALUE -> target.setElementUpValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_DOWN_VALUE -> target.setElementDownValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_LEFT_VALUE -> target.setElementLeftValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE -> target.setElementRightValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE -> target.setElementMiddleValue(valueTag)
                else -> return false
            }
            is InvisibleDigitalStick -> when (slot) {
                Element.COLUMN_STRING_ELEMENT_UP_VALUE -> target.setElementUpValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_DOWN_VALUE -> target.setElementDownValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_LEFT_VALUE -> target.setElementLeftValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE -> target.setElementRightValue(valueTag)
                Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE -> target.setElementMiddleValue(valueTag)
                else -> return false
            }
            is AnalogStick -> {
                if (slot != Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE) return false
                target.setElementMiddleValue(valueTag)
            }
            is InvisibleAnalogStick -> {
                if (slot != Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE) return false
                target.setElementMiddleValue(valueTag)
            }
            is DigitalCombineButton -> return target.setSlotValue(slot, valueTag)
            else -> return false
        }
        return true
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
        if (!state.tapToBindMode) return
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

    internal fun deleteGroupWithChildren(group: GroupButton) {
        val editingLayerId = contexts.editingLayerId
        val targets = listOf<Element>(group) + group.getChildIds().mapNotNull(::findElementById)
        val partition = layerEditPolicy.partitionForDelete(targets)
        if (partition.toHide.isEmpty() && partition.toDelete.isEmpty()) {
            floatingToolbarController.refresh()
            return
        }
        if (editingLayerId.isNotEmpty() && partition.toHide.isNotEmpty()) {
            if (playtestActive) return
            val baseTargets = partition.toHide
            val owned = partition.toDelete
            var updated = contexts.model
            var hidden = 0
            for (el in baseTargets) {
                val id = el.elementId ?: continue
                updated = try {
                    updated.setHiddenInLayer(id, contexts.setId, editingLayerId, true)
                } catch (error: IllegalArgumentException) {
                    LimeLog.warning(
                        "ElementController: failed to hide element $id in layer $editingLayerId: " +
                            "${error.javaClass.simpleName}: ${error.message}"
                    )
                    continue
                }
                hidden++
            }
            val ownedIds = owned.mapNotNull { it.elementId }.toSet()
            if (ownedIds.isNotEmpty()) updated = updated.removeElements(ownedIds)
            if (controllerManager.superConfigDatabaseHelper == null) {
                floatingToolbarController.refresh()
                return
            }
            val deleted = executeContextDeleteTransaction(
                targetsToDelete = owned,
                pageTargetsToClose = targets,
                nextContexts = updated,
                saveContexts = hidden > 0 || owned.isNotEmpty(),
                failureToastResId = R.string.crown_ctx_toast_delete_failed_restored
            )
            if (!deleted) return
            floatingToolbarController.refresh()
            if (hidden > 0) showToast(context.getString(R.string.crown_ctx_toast_hidden_base_count_fmt, hidden))
            return
        }
        deleteElementsWithHistory(partition.toDelete)
    }

    fun deleteElementWithHistory(element: Element) {
        when (layerEditPolicy.deleteAction(element)) {
            CrownLayerEditPolicy.DeleteAction.SKIP_OTHER_LAYER -> return
            CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER -> {
                hideBaseElementInEditingLayer(element)
                return
            }
            CrownLayerEditPolicy.DeleteAction.DELETE -> deleteWithHistory(element, emptyList())
        }
    }

    private fun hideBaseElementInEditingLayer(element: Element): Boolean {
        if (layerEditPolicy.deleteAction(element) != CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER) return false
        val elementId = element.elementId ?: return false
        val setId = contexts.setId
        val layerId = contexts.editingLayerId
        if (layerId.isEmpty()) return false
        val updated = try {
            contexts.model.setHiddenInLayer(elementId, setId, layerId, true)
        } catch (error: IllegalArgumentException) {
            showToast(formatContextError(context, error))
            return false
        }
        if (!contexts.save(updated)) return false
        controllerManager.superPagesController?.let { pages ->
            val owner = pages.pageNow.getTag(R.id.crown_auto_color_owner)
            if (owner === element) {
                pages.openNewPage(pages.pageNull)
            }
        }
        state.multiSelection.remove(element)
        if (state.selectedElement === element) setSelectedElement(null)
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_ctx_toast_hidden_in_layer))
        return true
    }

    private fun deleteInspectorElement(page: SuperPageLayout) {
        val element = page.getTag(R.id.crown_auto_color_owner) as? Element ?: return
        deleteElementWithHistory(element)
    }

    internal fun deleteActionLayer(layerId: String): Boolean {
        if (!isContextEditing() || layerId.isEmpty()) return false
        if (controllerManager.superConfigDatabaseHelper == null) return false
        val session = contexts
        val setId = session.setId
        val model = session.model
        val ownedIds = model.elementsOwnedByLayer(layerId)
        val next = try {
            model.deleteLayer(setId, layerId).removeElements(ownedIds)
        } catch (error: IllegalArgumentException) {
            showToast(formatContextError(context, error))
            return false
        }
        val targets = elementList.filter { it.elementId in ownedIds }
        val deleted = executeContextDeleteTransaction(
            targetsToDelete = targets,
            pageTargetsToClose = targets,
            nextContexts = next,
            saveContexts = true,
            failureToastResId = R.string.crown_ctx_toast_delete_layer_failed,
            deletedLayerId = layerId
        )
        if (!deleted) return false
        if (session.editingLayerId == layerId) {
            session.resetEditingLayer()
        }
        floatingToolbarController.refresh()
        showToast(context.getString(R.string.crown_ctx_toast_layer_deleted))
        return true
    }

    private fun collectLayerBindingCleanup(
        rows: List<ContentValues>,
        deletedLayerId: String,
        targetsToDelete: List<Element>
    ): Map<Long, ContentValues> {
        val deletedIds = targetsToDelete.mapNotNull { it.elementId }.toSet()
        val updates = LinkedHashMap<Long, ContentValues>()
        for (row in rows) {
            val elementId = row.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) ?: continue
            if (elementId in deletedIds) continue
            val rowIsWheel =
                row.getAsInteger(Element.COLUMN_INT_ELEMENT_TYPE) == Element.ELEMENT_TYPE_WHEEL_PAD
            val fields = ContentValues()
            for (field in DirectConfigTransfer.FIELDS) {
                val current = row.getAsString(field) ?: continue
                val isWheel = rowIsWheel && field == Element.COLUMN_STRING_ELEMENT_VALUE
                val cleaned = WheelPadBindings.clearDeletedLayerBinding(
                    current,
                    deletedLayerId,
                    isWheel
                )
                if (cleaned == current) continue
                fields.put(field, cleaned)
            }
            if (fields.size() > 0) updates[elementId] = fields
        }
        return updates
    }

    private fun executeContextDeleteTransaction(
        targetsToDelete: List<Element>,
        pageTargetsToClose: List<Element>,
        nextContexts: CrownContexts,
        saveContexts: Boolean,
        failureToastResId: Int,
        deletedLayerId: String? = null
    ): Boolean {
        val db = controllerManager.superConfigDatabaseHelper ?: return false
        val before = try {
            historyManager.captureConfigSnapshot(db, currentConfigId)
        } catch (error: Exception) {
            LimeLog.warning(
                "ElementController: failed to snapshot before context delete: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            showToast(context.getString(failureToastResId))
            return false
        }
        if (before.isEmpty()) {
            floatingToolbarController.refresh()
            return false
        }
        val selectedElementId = state.selectedElement?.elementId
        val selectedIds = state.multiSelection.mapNotNull { it.elementId }.toSet()
        val editingLayerId = contexts.editingLayerId
        val pageToClose = controllerManager.superPagesController?.let { pages ->
            val owner = pages.pageNow.getTag(R.id.crown_auto_color_owner)
            pages.pageNow.takeIf { pageTargetsToClose.any { target -> target === owner } }
        }
        state.multiSelection.removeAll(pageTargetsToClose.toSet())
        if (state.selectedElement in pageTargetsToClose) setSelectedElement(null)
        val after = ArrayList<ContentValues>()
        var pending: PendingContextSave? = null
        var bindingUpdates: Map<Long, ContentValues> = emptyMap()
        val committed = db.runElementEditTransaction(currentConfigId) {
            for (target in targetsToDelete) {
                deleteElementInTransaction(target)
            }
            if (saveContexts) {
                pending = contexts.persistWithoutHistoryInTransaction(
                    nextContexts,
                    allowEmptyRows = elementList.isEmpty()
                ) ?: return@runElementEditTransaction false
            }
            if (deletedLayerId != null) {
                bindingUpdates = collectLayerBindingCleanup(before, deletedLayerId, targetsToDelete)
                if (bindingUpdates.isNotEmpty() &&
                    !db.updateElementFields(currentConfigId, bindingUpdates)) {
                    return@runElementEditTransaction false
                }
            }
            after.addAll(historyManager.captureConfigSnapshot(db, currentConfigId))
            true
        }
        if (!committed) {
            LimeLog.warning("ElementController: context delete rolled back; reloading elements")
            restoreAfterRolledBackEdit(currentConfigId, editingLayerId, selectedElementId, selectedIds)
            showToast(context.getString(failureToastResId))
            floatingToolbarController.refresh()
            return false
        }
        pending?.let(contexts::applyCommittedSave)
        controllerManager.superPagesController?.let { pages ->
            if (pageToClose != null && pages.pageNow === pageToClose) {
                pages.openNewPage(pages.pageNull)
            }
        }
        if (bindingUpdates.isNotEmpty()) {
            reloadAfterEdit(state.selectedElement?.elementId)
        }
        historyManager.commitFullConfig(before, after, state.selectedElement?.elementId)
        return true
    }

    private fun deleteWithHistory(element: Element, children: List<Element>) {
        deleteElementsWithHistory(listOf(element) + children)
    }

    private fun deleteElementsWithHistory(targets: List<Element>) {
        if (playtestActive) return
        val liveTargets = targets.filter { it in elementList }.distinct()
        if (liveTargets.isEmpty()) return
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val editingLayerId = contexts.editingLayerId
        val selectedElementId = state.selectedElement?.elementId
        val selectedIds = state.multiSelection.mapNotNull { it.elementId }.toSet()
        val pageToClose = controllerManager.superPagesController?.let { pages ->
            val owner = pages.pageNow.getTag(R.id.crown_auto_color_owner)
            pages.pageNow.takeIf { liveTargets.any { target -> target === owner } }
        }
        val before = try {
            historyManager.captureConfigSnapshot(db, currentConfigId)
        } catch (error: Exception) {
            LimeLog.warning(
                "ElementController: failed to snapshot before delete: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            showToast(context.getString(R.string.crown_ctx_toast_delete_failed_restored))
            floatingToolbarController.refresh()
            return
        }
        val deletedContextRow = liveTargets.any { it.crownExtraString(CrownContexts.EXTRA) != null }
        val after = ArrayList<ContentValues>()
        val committed = db.runElementEditTransaction(currentConfigId) {
            for (target in liveTargets) {
                deleteElementInTransaction(target)
            }
            after.addAll(historyManager.captureConfigSnapshot(db, currentConfigId))
            true
        }
        if (!committed) {
            LimeLog.warning("ElementController: delete rolled back; reloading elements")
            restoreAfterRolledBackEdit(currentConfigId, editingLayerId, selectedElementId, selectedIds)
            showToast(context.getString(R.string.crown_ctx_toast_delete_failed_restored))
            floatingToolbarController.refresh()
            return
        }
        controllerManager.superPagesController?.let { pages ->
            if (pageToClose != null && pages.pageNow === pageToClose) {
                pages.openNewPage(pages.pageNull)
            }
        }
        if (deletedContextRow) {
            contexts.load(keepSelection = true)
        }
        historyManager.commitFullConfig(before, after, null)
        floatingToolbarController.refresh()
    }

    internal fun showThemeFeedback(theme: CrownMaterialTheme, rows: List<ContentValues>,
                                   targets: Collection<Element>, confirm: Boolean = true) {
        if (theme == CrownMaterialTheme.PLAIN_TEXT) {
            val affected = targets.filter { theme.supports(it.elementType) }.mapNotNull { it.elementId }.toSet()
            if (rows.any { it.getAsLong("element_id") in affected &&
                    it.getAsString(Element.COLUMN_STRING_ELEMENT_TEXT).isNullOrBlank() }) {
                showToast(context.getString(R.string.crown_plain_text_empty_label))
                return
            }
        }
        if (confirm) showToast(context.getString(R.string.crown_theme_applied, context.getString(theme.labelRes)))
    }

    internal fun applyThemeToElement(el: Element, theme: CrownMaterialTheme) {
        if (!theme.supports(el.elementType)) return
        el.markCrownMaterial(theme)
        // Text-only is a rendering choice. Keep the user's text colors, size and icon settings.
        if (theme != CrownMaterialTheme.PLAIN_TEXT && el !is SimplifyPerformance) {
            el.getCrownStyle()?.let { style ->
                el.applyCrownStyle(CrownElementStyle(
                    normalColor = theme.defaultNormalColor,
                    pressedColor = theme.defaultPressedColor,
                    backgroundColor = theme.defaultBackgroundColor,
                    normalTextColor = style.normalTextColor?.let { theme.defaultNormalTextColor },
                    pressedTextColor = style.pressedTextColor?.let { theme.defaultPressedTextColor },
                    radius = style.radius, thick = style.thick, textSizePercent = style.textSizePercent
                ))
            }
            el.save()
        }
        el.invalidate()
        el.updatePage()
    }

    private fun isBatchAppearanceTarget(element: Element): Boolean =
        layerEditPolicy.canEditAppearance(element) &&
            layerEditPolicy.deleteAction(element) != CrownLayerEditPolicy.DeleteAction.SKIP_OTHER_LAYER

    fun applyMaterialThemeToAll(theme: CrownMaterialTheme) {
        val previousTheme = materialTheme
        materialTheme = theme
        CrownMaterialTheme.setCurrent(context, theme)
        val db = controllerManager.superConfigDatabaseHelper
        val before = db?.let { historyManager.captureConfigSnapshot(it, currentConfigId) }
        val targets = elementList.filter {
            isBatchAppearanceTarget(it) && theme.supports(it.elementType)
        }
        targets.forEach { applyThemeToElement(it, theme) }
        if (db != null && before != null) {
            val after = historyManager.captureConfigSnapshot(db, currentConfigId)
            historyManager.commitFullConfig(before, after, state.selectedElement?.elementId, previousTheme.id, theme.id)
        }
        floatingToolbarController.refresh()
        showThemeFeedback(theme, before.orEmpty(), targets)
    }

    fun hasClassicElements(): Boolean = elementList.any { it.crownMaterialPresetId() == null }

    fun upgradeClassicElements() {
        val db = controllerManager.superConfigDatabaseHelper ?: return
        val before = historyManager.captureConfigSnapshot(db, currentConfigId)
        val classic = elementList.filter {
            it.crownMaterialPresetId() == null &&
                materialTheme.supports(it.elementType) &&
                isBatchAppearanceTarget(it)
        }
        classic.forEach { applyThemeToElement(it, materialTheme) }
        val after = historyManager.captureConfigSnapshot(db, currentConfigId)
        historyManager.commitFullConfig(before, after, state.selectedElement?.elementId)
        floatingToolbarController.refresh()
        showThemeFeedback(materialTheme, before, classic)
    }

    fun applyCrownAutoColorsToAllFromToolbar() {
        inspectorAssembler.applyCrownAutoColorsToAll()
    }

    fun applyStyleToAll(source: Element, sameTypeOnly: Boolean) {
        val style = source.getCrownStyle() ?: return
        val db = controllerManager.superConfigDatabaseHelper
        val before = db?.let { historyManager.captureConfigSnapshot(it, currentConfigId) }
        var count = 0
        for (el in elementList) {
            if (!isBatchAppearanceTarget(el)) continue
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

    fun alignMultiSelectionLeft() = multiSelectOps.alignMultiSelectionLeft()
    fun alignMultiSelectionBottom() = multiSelectOps.alignMultiSelectionBottom()
    fun alignMultiSelectionTop() = multiSelectOps.alignMultiSelectionTop()
    fun alignMultiSelectionRight() = multiSelectOps.alignMultiSelectionRight()
    fun distributeMultiSelectionHorizontally() = multiSelectOps.distributeMultiSelectionHorizontally()
    fun distributeMultiSelectionVertically() = multiSelectOps.distributeMultiSelectionVertically()
    fun mirrorMultiSelectionHorizontally() = multiSelectOps.mirrorMultiSelectionHorizontally()
    fun unifyMultiSelectionOpacity() = multiSelectOps.unifyMultiSelectionOpacity()
    fun scaleMultiSelectionBy(factor: Float) = multiSelectOps.scaleMultiSelectionBy(factor)
    fun duplicateMultiSelection() = multiSelectOps.duplicateMultiSelection()
    fun deleteMultiSelection() = multiSelectOps.deleteMultiSelection()
    fun centerMultiSelectionHorizontally() = multiSelectOps.centerMultiSelectionHorizontally()
    fun centerMultiSelectionVertically() = multiSelectOps.centerMultiSelectionVertically()
    fun multiSelectionOpacityPercent(): Int = multiSelectOps.multiSelectionOpacityPercent()
    fun beginMultiBatch(): List<ContentValues>? = multiSelectOps.beginMultiBatch()
    fun previewMultiSelectionOpacity(percent: Int) = multiSelectOps.previewMultiSelectionOpacity(percent)
    fun commitMultiBatch(before: List<ContentValues>?) = multiSelectOps.commitMultiBatch(before)
    fun setMultiSelectionOpacity(percent: Int) = multiSelectOps.setMultiSelectionOpacity(percent)
    fun applyRadiusPresetToMultiSelection(preset: Int) = multiSelectOps.applyRadiusPresetToMultiSelection(preset)
    fun applyContentModeToMultiSelection(mode: Int) = multiSelectOps.applyContentModeToMultiSelection(mode)
    fun applyAnchorStyleToMultiSelection() = multiSelectOps.applyAnchorStyleToMultiSelection()
    fun applyMaterialThemeToSelected(theme: CrownMaterialTheme) = multiSelectOps.applyMaterialThemeToSelected(theme)
    fun applyMaterialThemeToSelection(theme: CrownMaterialTheme) = multiSelectOps.applyMaterialThemeToSelection(theme)
    fun applyQuickFillToSelection(entries: List<Pair<String, String>>) = multiSelectOps.applyQuickFillToSelection(entries)
    fun layoutMultiSelectionAsRow() = multiSelectOps.layoutMultiSelectionAsRow()
    fun layoutMultiSelectionAsColumn() = multiSelectOps.layoutMultiSelectionAsColumn()
    fun layoutMultiSelectionAsGrid() = multiSelectOps.layoutMultiSelectionAsGrid()
    fun alignMultiSelectionCenterH() = multiSelectOps.alignMultiSelectionCenterH()
    fun alignMultiSelectionCenterV() = multiSelectOps.alignMultiSelectionCenterV()
    fun unifyMultiSelectionSize() = multiSelectOps.unifyMultiSelectionSize()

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

    fun startMouseScrollHold(scrollDirection: Int) = actionRouter.startMouseScrollHold(scrollDirection)

    fun stopMouseScrollHold(scrollDirection: Int) = actionRouter.stopMouseScrollHold(scrollDirection)

    fun getSendEventHandler(key: String?): SendEventHandler? = actionRouter.getSendEventHandler(key)

    fun sendKeyEvent(buttonDown: Boolean, keyCode: Short) = actionRouter.sendKeyEvent(buttonDown, keyCode)

    fun sendMouseEvent(mouseId: Int, down: Boolean) = actionRouter.sendMouseEvent(mouseId, down)

    fun sendMouseScroll(scrollDirection: Int) = actionRouter.sendMouseScroll(scrollDirection)

    fun sendGamepadEvent() = actionRouter.sendGamepadEvent()

    fun setButtonVibrator(buttonVibrator: Boolean) {
        this.buttonVibrator = buttonVibrator
    }

    /** Releases transient virtual input before backgrounding, switching modes, or disposing. */
    fun cancelActiveInput() {
        contextEpoch++
        val target = elementWithPreservedPress
        // The gesture that must still deliver its release is the physical touch that caused the
        // switch. A slide-in switch is pressed on its target while that touch stays on its source.
        val source = if (target == null) null else elementWithPreservedSource ?: target
        actionRouter.cancelActiveInput(source)
        for (element in elementList.toList()) {
            when {
                // A direct switch press keeps its own press chain, so the same gesture still
                // delivers the release of the press the switch created.
                element === target && element === source -> Unit
                // Slide source: the router already released its old output. Keep its direct
                // contact and outgoing slide chain so this touch can release the switch press.
                element === source ->
                    if (element is DigitalCommonButton) element.retainSourcePressForSwitch()
                    else element.releaseLatchedInput()
                // Slide target: keep only the contact from the source, so no other touch on this
                // button can hold it or end the new press.
                element === target && source != null && element is DigitalCommonButton ->
                    element.retainSlidePressForSwitch(source)
                else -> element.releaseLatchedInput()
            }
        }
        contexts.clearLayers()
    }

    /**
     * Runs [block] while keeping the press state of [element] during a nested
     * [cancelActiveInput]. Used by @switch so the same gesture still delivers its release.
     * [source] is the physical touch that triggered the action when it is not [element] itself,
     * so a slide source keeps its press through the synchronous layer visibility refresh.
     */
    internal fun <T> preserveElementPressDuringCancel(
        element: Element,
        source: Element? = null,
        block: () -> T
    ): T {
        val previous = elementWithPreservedPress
        val previousSource = elementWithPreservedSource
        elementWithPreservedPress = element
        elementWithPreservedSource = source
        try {
            return block()
        } finally {
            elementWithPreservedPress = previous
            elementWithPreservedSource = previousSource
        }
    }

    internal fun isPreservedDuringLayerVisibility(element: Element): Boolean =
        element === elementWithPreservedPress || element === elementWithPreservedSource

    /**
     * The physical touch sliding onto [element] right now, if any. Only a button that really
     * holds a slide contact from that touch counts, so an unrelated dispatch can never keep
     * another element's press alive.
     */
    internal fun dispatchSourceOf(element: Element): Element? {
        val source = actionRouter.currentDispatchElement() ?: return null
        if (source === element) return null
        val button = element as? DigitalCommonButton ?: return null
        return source.takeIf { button.holdsContactFrom(it) }
    }

    private var elementWithPreservedPress: Element? = null
    private var elementWithPreservedSource: Element? = null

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
