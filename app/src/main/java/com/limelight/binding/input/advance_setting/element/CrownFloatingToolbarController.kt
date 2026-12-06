package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.limelight.R
import com.limelight.utils.AppSwitchStyle
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Plan B floating toolbar layer for Crown Edit Mode:
 * 1) Top mini bar (+ Add, Multi, Quick Bind, Theme, Undo, Redo, Done)
 * 2) Contextual capsule floating near the selected element (Key, Size, Brush, Copy, Delete, More)
 * 3) Compact Size / Aspect / Corner / Opacity popover
 * 4) Multi-select alignment / distribute / mirror / scale bar
 * 5) Material theme & canvas visuals popover (4 themes, Auto-Color, Idle Fade, Safe Area)
 * 6) Bottom tap-to-bind keyboard/mouse/gamepad key strip
 */
class CrownFloatingToolbarController(
    private val context: Context,
    private val elementController: ElementController
) {
    private data class QuickKeyChip(val label: String, val tag: String)

    private val overlayRoot = FrameLayout(context).apply {
        visibility = View.GONE
        isClickable = false
        isFocusable = false
    }

    // Top mini bar views
    private lateinit var topMiniBar: LinearLayout
    private lateinit var addChip: LinearLayout
    private lateinit var multiChip: TextView
    private lateinit var tapBindChip: TextView
    private lateinit var themeChip: LinearLayout
    private lateinit var gridChip: TextView
    private lateinit var undoButton: ImageView
    private lateinit var redoButton: ImageView

    // Contextual capsule views
    private lateinit var contextualBar: LinearLayout
    private lateinit var ctxKeyBtn: TextView
    private lateinit var ctxSizeBtn: TextView
    private lateinit var ctxIconBtn: TextView
    private lateinit var ctxBrushBtn: TextView
    private lateinit var ctxCopyBtn: TextView
    private lateinit var ctxDeleteBtn: TextView
    private lateinit var ctxMoreBtn: TextView

    // Compact Size / Corner / Opacity popover
    private lateinit var sizePopover: LinearLayout
    private lateinit var sizeValueLabel: TextView
    private lateinit var sizeSeekBar: SeekBar
    private lateinit var aspectLockBtn: TextView
    private lateinit var cornerRow: LinearLayout
    private lateinit var opacityValueLabel: TextView
    private lateinit var opacitySeekBar: SeekBar
    private var sizePopoverVisible = false
    private var popoverSnapshot: ContentValues? = null

    // Theme & Visuals popover
    private lateinit var themePopover: LinearLayout
    private lateinit var themePopoverScroll: ScrollView
    private val themeChipMap = LinkedHashMap<CrownMaterialTheme, TextView>()
    private lateinit var idleFadeSwitch: SwitchCompat
    private lateinit var safeAreaSwitch: SwitchCompat
    private lateinit var upgradeClassicChip: TextView
    private var themePopoverVisible = false

    // Icon & content mode popover
    private lateinit var iconPopover: LinearLayout
    private val iconModeChips = LinkedHashMap<Int, TextView>()
    private var iconPopoverVisible = false

    // Multi-select batch bar
    private lateinit var multiSelectBar: LinearLayout
    private lateinit var multiCountChip: TextView
    private lateinit var multiOpacitySeek: SeekBar
    private lateinit var multiOpacityLabel: TextView
    private lateinit var multiAlignPopup: LinearLayout
    private lateinit var multiSizePopup: LinearLayout
    private lateinit var multiAppearancePopup: LinearLayout
    private lateinit var multiFillPopup: LinearLayout

    // Bottom tap-to-bind bar
    private lateinit var tapBindBar: LinearLayout
    private val quickKeyChips = listOf(
        QuickKeyChip("W", "k${KeyEvent.KEYCODE_W}"),
        QuickKeyChip("A", "k${KeyEvent.KEYCODE_A}"),
        QuickKeyChip("S", "k${KeyEvent.KEYCODE_S}"),
        QuickKeyChip("D", "k${KeyEvent.KEYCODE_D}"),
        QuickKeyChip("Space", "k${KeyEvent.KEYCODE_SPACE}"),
        QuickKeyChip("Shift", "k${KeyEvent.KEYCODE_SHIFT_LEFT}"),
        QuickKeyChip("Ctrl", "k${KeyEvent.KEYCODE_CTRL_LEFT}"),
        QuickKeyChip("Alt", "k${KeyEvent.KEYCODE_ALT_LEFT}"),
        QuickKeyChip("E", "k${KeyEvent.KEYCODE_E}"),
        QuickKeyChip("F", "k${KeyEvent.KEYCODE_F}"),
        QuickKeyChip("R", "k${KeyEvent.KEYCODE_R}"),
        QuickKeyChip("Q", "k${KeyEvent.KEYCODE_Q}"),
        QuickKeyChip("C", "k${KeyEvent.KEYCODE_C}"),
        QuickKeyChip("Tab", "k${KeyEvent.KEYCODE_TAB}"),
        QuickKeyChip("Esc", "k${KeyEvent.KEYCODE_ESCAPE}"),
        QuickKeyChip("LMB", "m1"),
        QuickKeyChip("RMB", "m3"),
        QuickKeyChip("MMB", "m2"),
        QuickKeyChip("Wheel↑", "SU"),
        QuickKeyChip("Wheel↓", "SD"),
        QuickKeyChip("GP A", "g4096"),
        QuickKeyChip("GP B", "g8192"),
        QuickKeyChip("GP X", "g16384"),
        QuickKeyChip("GP Y", "g32768"),
        QuickKeyChip("LB", "g256"),
        QuickKeyChip("RB", "g512"),
        QuickKeyChip("LT", "lt"),
        QuickKeyChip("RT", "rt"),
        QuickKeyChip("↑", "g1"),
        QuickKeyChip("↓", "g2"),
        QuickKeyChip("←", "g4"),
        QuickKeyChip("→", "g8"),
        QuickKeyChip("Start", "g16"),
        QuickKeyChip("Back", "g32"),
        QuickKeyChip("LS", "g64"),
        QuickKeyChip("RS", "g128"),
        QuickKeyChip("KB", "PKS")
    )

    private var isDraggingElement = false
    private var updatingSliderProgrammatically = false
    private var contextualOffsetX = 0f
    private var contextualOffsetY = 0f
    private var tapBindBottomDp = 12f
    private lateinit var tapBindParams: FrameLayout.LayoutParams
    private lateinit var topBarScroller: HorizontalScrollView
    private lateinit var topDoneButton: TextView
    private var topBarCollapsed = false
    private var topBarOffsetX = 0f
    private var topBarOffsetY = 0f

    init {
        buildTopMiniBar()
        buildContextualBar()
        buildSizePopover()
        buildThemePopover()
        buildIconPopover()
        buildMultiSelectBarV2()
        buildTapBindBar()
    }

    fun attachTo(hostContainer: ViewGroup, insertIndex: Int) {
        val currentParent = overlayRoot.parent as? ViewGroup
        if (currentParent === hostContainer) return
        currentParent?.removeView(overlayRoot)
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        val safeIndex = insertIndex.coerceIn(0, hostContainer.childCount)
        hostContainer.addView(overlayRoot, safeIndex, params)
    }

    fun onModeChanged(mode: ElementController.Mode) {
        if (mode == ElementController.Mode.Edit) {
            overlayRoot.visibility = View.VISIBLE
            isDraggingElement = false
            contextualOffsetX = 0f
            contextualOffsetY = 0f
            tapBindBottomDp = 12f
            topBarOffsetX = 0f
            topBarOffsetY = 0f
            if (::topBarScroller.isInitialized) {
                topBarScroller.translationX = 0f
                topBarScroller.translationY = 0f
            }
            if (::tapBindParams.isInitialized) {
                tapBindParams.bottomMargin = dp(12)
                tapBindBar.layoutParams = tapBindParams
            }
            setTopBarCollapsed(false)
            refresh()
        } else {
            dismissPopovers()
            setTopBarCollapsed(false)
            overlayRoot.visibility = View.GONE
        }
    }

    fun onElementDragStarted() {
        if (isDraggingElement) return
        isDraggingElement = true
        dismissPopovers()
        contextualBar.animate().cancel()
        contextualBar.alpha = 1f
        contextualBar.visibility = View.GONE
        fadeOutForDrag(multiSelectBar)
        fadeOutForDrag(tapBindBar)
    }

    private fun fadeOutForDrag(view: View) {
        if (view.visibility != View.VISIBLE) return
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(120).withEndAction {
            if (isDraggingElement) {
                view.visibility = View.GONE
                view.alpha = 1f
            }
        }.start()
    }

    fun onElementDragFinished() {
        isDraggingElement = false
        refresh()
    }

    fun dismissPopovers() {
        var changed = false
        if (sizePopoverVisible) {
            sizePopoverVisible = false
            sizePopover.visibility = View.GONE
            changed = true
        }
        if (themePopoverVisible) {
            themePopoverVisible = false
            themePopoverScroll.visibility = View.GONE
            changed = true
        }
        if (iconPopoverVisible) {
            iconPopoverVisible = false
            iconPopover.visibility = View.GONE
            changed = true
        }
        if (::multiAlignPopup.isInitialized && isAnyMultiPopupVisible()) {
            hideMultiPopups()
            changed = true
        }
        if (changed) {
            updateTopBarStates()
        }
    }

    fun hasOpenPopovers(): Boolean = sizePopoverVisible || themePopoverVisible || iconPopoverVisible ||
        (::multiAlignPopup.isInitialized && isAnyMultiPopupVisible())

    fun refresh() {
        if (elementController.getMode() != ElementController.Mode.Edit) return
        val inspectorOpen = elementController.isInfoPageVisible()
        if (::topBarScroller.isInitialized) {
            topBarScroller.visibility = if (inspectorOpen) View.GONE else View.VISIBLE
        }
        contextualBar.animate().cancel()
        multiSelectBar.animate().cancel()
        tapBindBar.animate().cancel()
        contextualBar.alpha = 1f
        multiSelectBar.alpha = 1f
        tapBindBar.alpha = 1f
        updateTopBarStates()

        val multi = elementController.isMultiSelectMode()
        val tapBind = elementController.isTapToBindMode()
        val selected = elementController.getSelectedElement()

        multiSelectBar.visibility = if (multi) View.VISIBLE else View.GONE
        if (multi) {
            val count = elementController.getMultiSelectionCount()
            multiCountChip.text = context.getString(R.string.crown_multi_count, count)
        } else {
            hideMultiPopups()
        }

        tapBindBar.visibility = if (tapBind && !multi) View.VISIBLE else View.GONE

        if (selected != null && !multi && !tapBind && !isDraggingElement && !inspectorOpen &&
            !sizePopoverVisible && !iconPopoverVisible) {
            bindContextualActions(selected)
            contextualBar.visibility = View.VISIBLE
            overlayRoot.post {
                repositionContextualBar()
                if (sizePopoverVisible) {
                    repositionSizePopover()
                }
                if (iconPopoverVisible) {
                    repositionIconPopover()
                }
            }
        } else {
            contextualBar.visibility = View.GONE
            if (sizePopoverVisible && (selected == null || multi || tapBind)) {
                sizePopoverVisible = false
                sizePopover.visibility = View.GONE
            }
            if (iconPopoverVisible && (selected == null || multi || tapBind ||
                    !selected.supportsCrownIcon())) {
                iconPopoverVisible = false
                iconPopover.visibility = View.GONE
            }
        }

        if (themePopoverVisible) {
            syncThemePopover()
        }
    }

    private fun updateTopBarStates() {
        multiChip.setBackgroundResource(
            if (elementController.isMultiSelectMode()) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
        )
        tapBindChip.setBackgroundResource(
            if (elementController.isTapToBindMode()) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
        )
        themeChip.setBackgroundResource(
            if (themePopoverVisible) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
        )
        gridChip.setBackgroundResource(
            if (elementController.isGridSnapVisible()) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
        )
        val canUndo = elementController.canUndo()
        val canRedo = elementController.canRedo()
        undoButton.isEnabled = canUndo
        undoButton.alpha = if (canUndo) 1f else 0.35f
        redoButton.isEnabled = canRedo
        redoButton.alpha = if (canRedo) 1f else 0.35f
    }

    private fun bindContextualActions(element: Element) {
        val hasPrimaryKey = element.getPrimaryKeyValue() != null ||
            element is DigitalCommonButton ||
            element is DigitalSwitchButton ||
            element is DigitalCombineButton ||
            element is DigitalMovableButton
        ctxKeyBtn.visibility = if (hasPrimaryKey) View.VISIBLE else View.GONE
        ctxIconBtn.visibility = if (element.supportsCrownIcon()) View.VISIBLE else View.GONE
        ctxBrushBtn.setBackgroundResource(
            if (elementController.isStyleBrushArmed()) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
        )
    }

    fun repositionContextualBar() {
        val selected = elementController.getSelectedElement() ?: return
        if (contextualBar.visibility != View.VISIBLE) return
        val hostW = overlayRoot.width
        val hostH = overlayRoot.height
        if (hostW <= 0 || hostH <= 0) return

        contextualBar.measure(
            View.MeasureSpec.makeMeasureSpec(hostW - dp(24), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(hostH, View.MeasureSpec.AT_MOST)
        )
        val barW = contextualBar.measuredWidth
        val barH = contextualBar.measuredHeight
        val gap = dp(10)
        val topSafe = topMiniBar.height.coerceAtLeast(dp(44)) + dp(16)
        val bottomReserve = if (tapBindBar.visibility == View.VISIBLE || multiSelectBar.visibility == View.VISIBLE) {
            dp(86)
        } else {
            dp(14)
        }

        val elLeft = selected.x
        val elTop = selected.y
        val elRight = elLeft + selected.width
        val elBottom = elTop + selected.height
        val elCenterX = (elLeft + elRight) * 0.5f

        val targetLeft = (elCenterX - barW * 0.5f + contextualOffsetX)
            .roundToInt()
            .coerceIn(dp(12), (hostW - barW - dp(12)).coerceAtLeast(dp(12)))

        val aboveY = (elTop - barH - gap + contextualOffsetY).roundToInt()
        val belowY = (elBottom + gap + contextualOffsetY).roundToInt()
        val targetTop = when {
            aboveY >= topSafe -> aboveY
            belowY + barH <= hostH - bottomReserve -> belowY
            else -> (hostH - bottomReserve - barH).coerceAtLeast(topSafe)
        }

        val lp = contextualBar.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = targetLeft
        lp.topMargin = targetTop
        contextualBar.layoutParams = lp
    }

    private fun repositionSizePopover() {
        val selected = elementController.getSelectedElement() ?: return
        val hostW = overlayRoot.width
        val hostH = overlayRoot.height
        if (hostW <= 0 || hostH <= 0) return

        sizePopover.measure(
            View.MeasureSpec.makeMeasureSpec(dp(264), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(hostH, View.MeasureSpec.AT_MOST)
        )
        val popW = sizePopover.measuredWidth
        val popH = sizePopover.measuredHeight
        val topSafe = topMiniBar.height.coerceAtLeast(dp(44)) + dp(14)

        val elCenterX = selected.x + selected.width * 0.5f
        val preferredLeft = if (elCenterX > hostW * 0.5f) {
            (selected.x - popW - dp(12)).roundToInt()
        } else {
            (selected.x + selected.width + dp(12)).roundToInt()
        }
        val left = preferredLeft.coerceIn(dp(12), (hostW - popW - dp(12)).coerceAtLeast(dp(12)))
        val top = (selected.y + selected.height * 0.5f - popH * 0.5f)
            .roundToInt()
            .coerceIn(topSafe, (hostH - popH - dp(14)).coerceAtLeast(topSafe))

        val lp = sizePopover.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = left
        lp.topMargin = top
        sizePopover.layoutParams = lp
    }

    // --- UI Builders ---

    private fun buildTopMiniBar() {
        topMiniBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            elevation = dp(8).toFloat()
        }

        addChip = createIconTextChip(R.drawable.phc_action_plus, context.getString(R.string.crown_toolbar_add), true) {
            dismissPopovers()
            elementController.toggleAddDrawer()
        }
        multiChip = createTextChip(context.getString(R.string.crown_toolbar_multiselect)) {
            dismissPopovers()
            elementController.toggleMultiSelectMode()
        }
        tapBindChip = createTextChip(context.getString(R.string.crown_toolbar_tap_bind)) {
            dismissPopovers()
            elementController.toggleTapToBindMode()
        }
        gridChip = createTextChip(context.getString(R.string.crown_toolbar_grid)) {
            dismissPopovers()
            elementController.toggleGridSnap()
        }
        themeChip = createIconTextChip(R.drawable.phc_palette, context.getString(R.string.crown_toolbar_theme), false) {
            toggleThemePopover()
        }
        undoButton = createSquareIconButton(R.drawable.phc_action_reset, context.getString(R.string.crown_toolbar_undo)) {
            dismissPopovers()
            elementController.undo()
        }
        redoButton = createSquareIconButton(R.drawable.phc_action_reset, context.getString(R.string.crown_toolbar_redo)) {
            dismissPopovers()
            elementController.redo()
        }.apply {
            scaleX = -1f
        }

        topDoneButton = TextView(context).apply {
            text = context.getString(R.string.crown_toolbar_done)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_on_accent))
            setBackgroundResource(R.drawable.crown_primary_button_bg)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener {
                dismissPopovers()
                elementController.finishEditModeFromToolbar()
            }
        }

        topMiniBar.addView(createDragHandle(), chipMarginParams())
        topMiniBar.addView(addChip, chipMarginParams())
        topMiniBar.addView(multiChip, chipMarginParams())
        topMiniBar.addView(tapBindChip, chipMarginParams())
        topMiniBar.addView(gridChip, chipMarginParams())
        topMiniBar.addView(themeChip, chipMarginParams())
        topMiniBar.addView(undoButton, iconBtnParams())
        topMiniBar.addView(redoButton, iconBtnParams())
        topMiniBar.addView(topDoneButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(4) })

        topBarScroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(topMiniBar)
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(10)
            leftMargin = dp(10)
            rightMargin = dp(10)
        }
        overlayRoot.addView(topBarScroller, params)
        attachBarDrag(
            topMiniBar.getChildAt(0),
            onTap = { setTopBarCollapsed(!topBarCollapsed) }
        ) { dx, dy ->
            topBarOffsetX = (topBarOffsetX + dx).coerceIn(-dp(160).toFloat(), dp(160).toFloat())
            topBarOffsetY = (topBarOffsetY + dy).coerceIn(-dp(24).toFloat(), dp(120).toFloat())
            topBarScroller.translationX = topBarOffsetX
            topBarScroller.translationY = topBarOffsetY
        }
    }

    private fun buildContextualBar() {
        contextualBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            elevation = dp(10).toFloat()
            visibility = View.GONE
        }

        ctxKeyBtn = createTextChip(context.getString(R.string.crown_ctx_bind)) {
            val selected = elementController.getSelectedElement() ?: return@createTextChip
            dismissPopovers()
            elementController.openQuickKeyPicker(selected)
        }
        ctxSizeBtn = createTextChip(context.getString(R.string.crown_ctx_size)) {
            toggleSizePopover()
        }
        ctxIconBtn = createTextChip(context.getString(R.string.crown_ctx_icon)) {
            toggleIconPopover()
        }
        ctxBrushBtn = createTextChip(context.getString(R.string.crown_ctx_brush)) {
            val selected = elementController.getSelectedElement() ?: return@createTextChip
            dismissPopovers()
            elementController.toggleStyleBrushFrom(selected)
        }
        ctxCopyBtn = createTextChip(context.getString(R.string.crown_ctx_copy)) {
            val selected = elementController.getSelectedElement() ?: return@createTextChip
            dismissPopovers()
            elementController.duplicateElement(selected)
        }
        ctxDeleteBtn = createTextChip(context.getString(R.string.crown_ctx_delete)) {
            val selected = elementController.getSelectedElement() ?: return@createTextChip
            dismissPopovers()
            elementController.deleteElementWithHistory(selected)
        }.apply {
            setTextColor(color(R.color.app_action_sheet_danger))
        }
        ctxMoreBtn = createTextChip(context.getString(R.string.crown_ctx_more)) {
            val selected = elementController.getSelectedElement() ?: return@createTextChip
            dismissPopovers()
            elementController.toggleInfoPage(selected.getInfoPage())
        }

        val contextDragHandle = createDragHandle()
        attachBarDrag(contextDragHandle) { dx, dy ->
            contextualOffsetX += dx
            contextualOffsetY += dy
            repositionContextualBar()
        }
        contextualBar.addView(contextDragHandle, chipMarginParams())
        contextualBar.addView(ctxKeyBtn, chipMarginParams())
        contextualBar.addView(ctxSizeBtn, chipMarginParams())
        contextualBar.addView(ctxIconBtn, chipMarginParams())
        contextualBar.addView(ctxBrushBtn, chipMarginParams())
        contextualBar.addView(ctxCopyBtn, chipMarginParams())
        contextualBar.addView(ctxDeleteBtn, chipMarginParams())
        contextualBar.addView(ctxMoreBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        )
        overlayRoot.addView(contextualBar, params)
    }

    private fun buildSizePopover() {
        sizePopover = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(12).toFloat()
            visibility = View.GONE
            isClickable = true
        }
        sizePopover.addView(createTextChip(context.getString(R.string.crown_back)) {
            dismissPopovers()
            refresh()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        // Row 1: Size header + aspect lock toggle
        val sizeHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sizeValueLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.crown_text_primary))
            setTypeface(typeface, Typeface.BOLD)
        }
        aspectLockBtn = createTextChip(context.getString(R.string.crown_popover_aspect_lock)) {
            val selected = elementController.getSelectedElement() ?: return@createTextChip
            val next = !selected.isAspectRatioLocked()
            selected.setAspectRatioLocked(next)
            aspectLockBtn.setBackgroundResource(
                if (next) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
        }
        sizeHeader.addView(sizeValueLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sizeHeader.addView(aspectLockBtn)
        sizePopover.addView(sizeHeader)

        sizeSeekBar = SeekBar(context).apply {
            max = 360
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                var startW = 100
                var startH = 100

                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    val selected = elementController.getSelectedElement() ?: return
                    startW = selected.getElementWidth().coerceAtLeast(40)
                    startH = selected.getElementHeight().coerceAtLeast(40)
                    popoverSnapshot = elementController.captureSnapshot(selected)
                }

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingSliderProgrammatically) return
                    val selected = elementController.getSelectedElement() ?: return
                    val targetW = (progress + 40).coerceAtLeast(40)
                    val targetH = if (selected.isAspectRatioLocked() && startW > 0) {
                        (targetW * (startH.toFloat() / startW.toFloat())).roundToInt().coerceAtLeast(40)
                    } else {
                        startH
                    }
                    selected.resizeTo(targetW, targetH)
                    sizeValueLabel.text = "${context.getString(R.string.crown_popover_size)}: ${selected.getElementWidth()}×${selected.getElementHeight()}"
                    repositionContextualBar()
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    val selected = elementController.getSelectedElement() ?: return
                    selected.save()
                    elementController.commitElementChange(selected, popoverSnapshot)
                    popoverSnapshot = null
                    updateTopBarStates()
                }
            })
        }
        sizePopover.addView(sizeSeekBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4); bottomMargin = dp(8) })

        // Row 2: Corner presets (Sharp / Soft / Round)
        cornerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cornerLabel = TextView(context).apply {
            text = context.getString(R.string.crown_popover_radius)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.crown_text_secondary))
        }
        cornerRow.addView(cornerLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val presets = listOf(
            0 to R.string.crown_radius_sharp,
            1 to R.string.crown_radius_pill,
            2 to R.string.crown_radius_round
        )
        for ((presetId, resId) in presets) {
            val chip = createTextChip(context.getString(resId)) {
                val selected = elementController.getSelectedElement() ?: return@createTextChip
                val before = elementController.captureSnapshot(selected)
                selected.setRoundedPreset(presetId)
                selected.save()
                elementController.commitElementChange(selected, before)
                updateTopBarStates()
            }
            cornerRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) })
        }
        sizePopover.addView(cornerRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        // Row 3: Opacity
        opacityValueLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.crown_text_primary))
            setTypeface(typeface, Typeface.BOLD)
        }
        sizePopover.addView(opacityValueLabel)

        opacitySeekBar = SeekBar(context).apply {
            max = 90
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    val selected = elementController.getSelectedElement() ?: return
                    popoverSnapshot = elementController.captureSnapshot(selected)
                }

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingSliderProgrammatically) return
                    val selected = elementController.getSelectedElement() ?: return
                    val percent = (progress + 10).coerceIn(10, 100)
                    selected.setOverallOpacityPercent(percent)
                    opacityValueLabel.text = "${context.getString(R.string.crown_popover_opacity)}: $percent%"
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    val selected = elementController.getSelectedElement() ?: return
                    selected.save()
                    elementController.commitElementChange(selected, popoverSnapshot)
                    popoverSnapshot = null
                    updateTopBarStates()
                }
            })
        }
        sizePopover.addView(opacitySeekBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        val params = FrameLayout.LayoutParams(
            dp(264),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        )
        overlayRoot.addView(sizePopover, params)
    }

    private fun toggleSizePopover() {
        val selected = elementController.getSelectedElement() ?: return
        if (themePopoverVisible) {
            themePopoverVisible = false
            themePopoverScroll.visibility = View.GONE
        }
        sizePopoverVisible = !sizePopoverVisible
        if (sizePopoverVisible) {
            updatingSliderProgrammatically = true
            val w = selected.getElementWidth()
            val h = selected.getElementHeight()
            val maxW = selected.getMaxWidthLimit().coerceAtLeast(400)
            sizeSeekBar.max = (maxW - 40).coerceAtLeast(360)
            sizeValueLabel.text = "${context.getString(R.string.crown_popover_size)}: ${w}×${h}"
            sizeSeekBar.progress = (w - 40).coerceIn(0, sizeSeekBar.max)
            aspectLockBtn.setBackgroundResource(
                if (selected.isAspectRatioLocked()) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
            cornerRow.visibility = if (selected.getCrownStyle()?.radius != null) View.VISIBLE else View.GONE
            val opacity = selected.getOverallOpacityPercent() ?: 85
            opacityValueLabel.text = "${context.getString(R.string.crown_popover_opacity)}: $opacity%"
            opacitySeekBar.progress = (opacity - 10).coerceIn(0, opacitySeekBar.max)
            updatingSliderProgrammatically = false

            sizePopover.visibility = View.VISIBLE
            contextualBar.visibility = View.GONE
            overlayRoot.post { repositionSizePopover() }
        } else {
            sizePopover.visibility = View.GONE
            refresh()
        }
        updateTopBarStates()
    }

    private fun buildThemePopover() {
        themePopover = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(12).toFloat()
            isClickable = true
        }

        val header = TextView(context).apply {
            text = context.getString(R.string.crown_theme_section)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
        }
        themePopover.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        // 2x2 grid of 4 material theme chips
        val themes = CrownMaterialTheme.values()
        for (rowIdx in 0 until 2) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (colIdx in 0 until 2) {
                val idx = rowIdx * 2 + colIdx
                val theme = themes[idx]
                val chip = createTextChip(context.getString(theme.labelRes)) {
                    elementController.applyMaterialThemeToAll(theme)
                    syncThemePopover()
                }.apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                themeChipMap[theme] = chip
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (colIdx == 0) marginEnd = dp(4) else marginStart = dp(4)
                }
                row.addView(chip, lp)
            }
            themePopover.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }

        // Screen auto-color button
        val autoColorBtn = createIconTextChip(
            R.drawable.phc_action_auto_color,
            context.getString(R.string.crown_auto_color_all_action),
            false
        ) {
            dismissPopovers()
            elementController.applyCrownAutoColorsToAllFromToolbar()
        }
        themePopover.addView(autoColorBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        upgradeClassicChip = createTextChip(context.getString(R.string.crown_theme_upgrade_classic)) {
            dismissPopovers()
            elementController.upgradeClassicElements()
        }
        themePopover.addView(upgradeClassicChip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        // Idle fade toggle row
        idleFadeSwitch = SwitchCompat(context).apply {
            AppSwitchStyle.apply(this)
            setOnCheckedChangeListener { _, isChecked ->
                elementController.setIdleFadeEnabled(isChecked)
            }
        }
        themePopover.addView(
            createToggleRow(context.getString(R.string.crown_idle_fade_switch), idleFadeSwitch),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(4) }
        )

        // Safe area toggle row
        safeAreaSwitch = SwitchCompat(context).apply {
            AppSwitchStyle.apply(this)
            setOnCheckedChangeListener { _, isChecked ->
                elementController.setSafeAreaEnabled(isChecked)
            }
        }
        themePopover.addView(
            createToggleRow(context.getString(R.string.crown_safe_area_switch), safeAreaSwitch),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        themePopoverScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            addView(themePopover)
        }
        val availableHeight = context.resources.displayMetrics.heightPixels - dp(90)
        val popoverHeight = maxOf(dp(200), minOf(availableHeight, dp(380)))
        val params = FrameLayout.LayoutParams(
            dp(268),
            popoverHeight,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(62)
        }
        overlayRoot.addView(themePopoverScroll, params)
    }

    private fun buildIconPopover() {
        iconPopover = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(12).toFloat()
            visibility = View.GONE
            isClickable = true
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(createTextChip(context.getString(R.string.crown_back)) {
            dismissPopovers()
            refresh()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })
        headerRow.addView(TextView(context).apply {
            text = context.getString(R.string.crown_icon_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
        })
        iconPopover.addView(headerRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val modes = listOf(
            Element.CROWN_CONTENT_MODE_TEXT to R.string.crown_content_mode_text,
            Element.CROWN_CONTENT_MODE_ICON to R.string.crown_content_mode_icon,
            Element.CROWN_CONTENT_MODE_ICON_TEXT to R.string.crown_content_mode_icon_text
        )
        for ((mode, labelRes) in modes) {
            val chip = createTextChip(context.getString(labelRes)) {
                val selected = elementController.getSelectedElement() ?: return@createTextChip
                selected.setCrownContentMode(mode)
                syncIconPopover()
            }
            iconModeChips[mode] = chip
            modeRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(4) })
        }
        iconPopover.addView(modeRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (rowIcons in CrownSurfaceRenderer.ALL_ICONS.chunked(6)) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (icon in rowIcons) {
                row.addView(IconChipView(icon), LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                    marginEnd = dp(4)
                    bottomMargin = dp(4)
                })
            }
            grid.addView(row)
        }
        val scroller = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(grid)
        }
        iconPopover.addView(scroller, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(152)
        ))

        val params = FrameLayout.LayoutParams(
            dp(300),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        )
        overlayRoot.addView(iconPopover, params)
    }

    private fun repositionIconPopover() {
        val selected = elementController.getSelectedElement() ?: return
        val hostW = overlayRoot.width
        val hostH = overlayRoot.height
        if (hostW <= 0 || hostH <= 0) return
        iconPopover.measure(
            View.MeasureSpec.makeMeasureSpec(dp(300), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(hostH, View.MeasureSpec.AT_MOST)
        )
        val popW = iconPopover.measuredWidth
        val popH = iconPopover.measuredHeight
        val topSafe = topMiniBar.height.coerceAtLeast(dp(44)) + dp(16)
        val elCenterX = selected.x + selected.width * 0.5f
        val preferredLeft = if (elCenterX > hostW * 0.5f) {
            (selected.x - popW - dp(12)).roundToInt()
        } else {
            (selected.x + selected.width + dp(12)).roundToInt()
        }
        val left = preferredLeft.coerceIn(dp(12), (hostW - popW - dp(12)).coerceAtLeast(dp(12)))
        val top = (selected.y + selected.height * 0.5f - popH * 0.5f)
            .roundToInt()
            .coerceIn(topSafe, (hostH - popH - dp(14)).coerceAtLeast(topSafe))
        val lp = iconPopover.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = left
        lp.topMargin = top
        iconPopover.layoutParams = lp
    }

    fun showIconPicker() {
        if (elementController.getMode() != ElementController.Mode.Edit) return
        if (elementController.getSelectedElement()?.supportsCrownIcon() != true) return
        if (!iconPopoverVisible) {
            toggleIconPopover()
        } else {
            syncIconPopover()
        }
    }

    private fun toggleIconPopover() {
        if (sizePopoverVisible) {
            sizePopoverVisible = false
            sizePopover.visibility = View.GONE
        }
        if (themePopoverVisible) {
            themePopoverVisible = false
            themePopoverScroll.visibility = View.GONE
        }
        iconPopoverVisible = !iconPopoverVisible
        if (iconPopoverVisible) {
            syncIconPopover()
            iconPopover.visibility = View.VISIBLE
            contextualBar.visibility = View.GONE
            overlayRoot.post { repositionIconPopover() }
        } else {
            iconPopover.visibility = View.GONE
            refresh()
        }
        updateTopBarStates()
    }

    private fun syncIconPopover() {
        val selected = elementController.getSelectedElement() ?: return
        val mode = selected.crownContentMode()
        for ((chipMode, chip) in iconModeChips) {
            val active = chipMode == mode ||
                (mode == Element.CROWN_CONTENT_MODE_AUTO && chipMode == Element.CROWN_CONTENT_MODE_ICON_TEXT)
            chip.setBackgroundResource(
                if (active) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
        }
    }

    private inner class IconChipView(private val icon: String) : View(context) {
        init {
            setBackgroundResource(R.drawable.crown_chip_bg)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val selected = elementController.getSelectedElement() ?: return@setOnClickListener
                selected.setCrownIcon(icon)
                if (selected.crownContentMode() == Element.CROWN_CONTENT_MODE_AUTO) {
                    selected.setCrownContentMode(Element.CROWN_CONTENT_MODE_ICON_TEXT)
                }
                syncIconPopover()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val density = resources.displayMetrics.density
            elementController.surfaceRenderer.drawIcon(
                canvas, icon, width / 2f, height / 2f,
                minOf(width, height).toFloat(), density, color(R.color.crown_text_primary)
            )
        }
    }

    private fun toggleThemePopover() {
        if (sizePopoverVisible) {
            sizePopoverVisible = false
            sizePopover.visibility = View.GONE
        }
        themePopoverVisible = !themePopoverVisible
        if (themePopoverVisible) {
            syncThemePopover()
            themePopoverScroll.visibility = View.VISIBLE
        } else {
            themePopoverScroll.visibility = View.GONE
        }
        updateTopBarStates()
    }

    private fun syncThemePopover() {
        val activeTheme = elementController.materialTheme
        for ((theme, chip) in themeChipMap) {
            chip.setBackgroundResource(
                if (theme == activeTheme) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
        }
        idleFadeSwitch.setOnCheckedChangeListener(null)
        idleFadeSwitch.isChecked = CrownMaterialTheme.isIdleFadeEnabled(context)
        idleFadeSwitch.setOnCheckedChangeListener { _, isChecked ->
            elementController.setIdleFadeEnabled(isChecked)
        }
        safeAreaSwitch.setOnCheckedChangeListener(null)
        safeAreaSwitch.isChecked = CrownMaterialTheme.isSafeAreaEnabled(context)
        safeAreaSwitch.setOnCheckedChangeListener { _, isChecked ->
            elementController.setSafeAreaEnabled(isChecked)
        }
        upgradeClassicChip.visibility = if (elementController.hasClassicElements()) View.VISIBLE else View.GONE
    }

    private fun buildMultiSelectBar() {
        multiCountChip = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.ui_shell_accent))
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }

        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val fineRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val fillRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }

        row1.addView(multiCountChip)
        row1.addView(createTextChip(context.getString(R.string.crown_multi_layout_row)) {
            elementController.layoutMultiSelectionAsRow()
        }, chipMarginParams())
        row1.addView(createTextChip(context.getString(R.string.crown_multi_layout_col)) {
            elementController.layoutMultiSelectionAsColumn()
        }, chipMarginParams())
        row1.addView(createTextChip(context.getString(R.string.crown_multi_layout_grid)) {
            elementController.layoutMultiSelectionAsGrid()
        }, chipMarginParams())
        row1.addView(createTextChip(context.getString(R.string.crown_multi_fine_align) + " ▾") {
            fineRow.visibility = if (fineRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }, chipMarginParams())
        row1.addView(createTextChip(context.getString(R.string.crown_multi_same_size)) {
            elementController.unifyMultiSelectionSize()
        }, chipMarginParams())
        row1.addView(createTextChip(context.getString(R.string.crown_multi_scale_down)) {
            elementController.scaleMultiSelectionBy(0.90f)
        }, chipMarginParams())
        row1.addView(createTextChip(context.getString(R.string.crown_multi_scale_up)) {
            elementController.scaleMultiSelectionBy(1.10f)
        }, chipMarginParams())
        row1.addView(createTextChip(context.getString(R.string.crown_multi_mirror)) {
            elementController.mirrorMultiSelectionHorizontally()
        }, chipMarginParams())

        fineRow.addView(createTextChip(context.getString(R.string.crown_multi_align_left)) {
            elementController.alignMultiSelectionLeft()
        }, chipMarginParams())
        fineRow.addView(createTextChip(context.getString(R.string.crown_multi_align_right)) {
            elementController.alignMultiSelectionRight()
        }, chipMarginParams())
        fineRow.addView(createTextChip(context.getString(R.string.crown_multi_align_top)) {
            elementController.alignMultiSelectionTop()
        }, chipMarginParams())
        fineRow.addView(createTextChip(context.getString(R.string.crown_multi_align_bottom)) {
            elementController.alignMultiSelectionBottom()
        }, chipMarginParams())
        fineRow.addView(createTextChip(context.getString(R.string.crown_multi_distribute_h)) {
            elementController.distributeMultiSelectionHorizontally()
        }, chipMarginParams())
        fineRow.addView(createTextChip(context.getString(R.string.crown_multi_distribute_v)) {
            elementController.distributeMultiSelectionVertically()
        }, chipMarginParams())

        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (percent in intArrayOf(40, 75, 100)) {
            row2.addView(createTextChip("$percent%") {
                elementController.setMultiSelectionOpacity(percent)
            }, chipMarginParams())
        }
        row2.addView(createTextChip(context.getString(R.string.crown_radius_sharp)) {
            elementController.applyRadiusPresetToMultiSelection(0)
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_radius_pill)) {
            elementController.applyRadiusPresetToMultiSelection(1)
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_radius_round)) {
            elementController.applyRadiusPresetToMultiSelection(2)
        }, chipMarginParams())
        for (theme in CrownMaterialTheme.values()) {
            row2.addView(createTextChip(context.getString(theme.labelRes)) {
                elementController.applyMaterialThemeToSelection(theme)
            }, chipMarginParams())
        }
        row2.addView(createTextChip(context.getString(R.string.crown_multi_sync_style)) {
            elementController.applyMaterialThemeToSelection(elementController.materialTheme)
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_content_mode_text)) {
            elementController.applyContentModeToMultiSelection(Element.CROWN_CONTENT_MODE_TEXT)
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_content_mode_icon)) {
            elementController.applyContentModeToMultiSelection(Element.CROWN_CONTENT_MODE_ICON)
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_content_mode_icon_text)) {
            elementController.applyContentModeToMultiSelection(Element.CROWN_CONTENT_MODE_ICON_TEXT)
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_multi_quick_fill) + " ▾") {
            fillRow.visibility = if (fillRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_multi_copy)) {
            elementController.duplicateMultiSelection()
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_multi_delete)) {
            elementController.deleteMultiSelection()
        }, chipMarginParams())
        row2.addView(createTextChip(context.getString(R.string.crown_multi_exit)) {
            elementController.toggleMultiSelectMode()
        }, chipMarginParams())

        val sequences = listOf(
            context.getString(R.string.crown_fill_1234) to listOf(
                "k8" to "1", "k9" to "2", "k10" to "3", "k11" to "4"
            ),
            context.getString(R.string.crown_fill_qwer) to listOf(
                "k45" to "Q", "k51" to "W", "k33" to "E", "k46" to "R"
            ),
            context.getString(R.string.crown_fill_f1f4) to listOf(
                "k131" to "F1", "k132" to "F2", "k133" to "F3", "k134" to "F4"
            ),
            context.getString(R.string.crown_fill_abxy) to listOf(
                "g4096" to "A", "g8192" to "B", "g16384" to "X", "g32768" to "Y"
            )
        )
        for ((label, entries) in sequences) {
            fillRow.addView(createTextChip(label) {
                elementController.applyQuickFillToSelection(entries)
            }, chipMarginParams())
        }

        multiSelectBar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            elevation = dp(10).toFloat()
            visibility = View.GONE
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(row1)
            })
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(fineRow)
            })
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(row2)
            })
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(fillRow)
            })
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = dp(12)
            leftMargin = dp(10)
            rightMargin = dp(10)
        }
        overlayRoot.addView(multiSelectBar, params)
    }

    private fun buildMultiSelectBarV2() {
        multiCountChip = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(color(R.color.ui_shell_accent))
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }

        multiSelectBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            elevation = dp(10).toFloat()
            visibility = View.GONE
        }
        multiSelectBar.addView(multiCountChip)
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_layout_row)) {
            elementController.layoutMultiSelectionAsRow()
        }, chipMarginParams())
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_layout_col)) {
            elementController.layoutMultiSelectionAsColumn()
        }, chipMarginParams())
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_layout_grid)) {
            elementController.layoutMultiSelectionAsGrid()
        }, chipMarginParams())

        multiAlignPopup = createMultiPopup()
        multiSizePopup = createMultiPopup()
        multiAppearancePopup = createMultiPopup()
        multiFillPopup = createMultiPopup()

        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_popup_align) + " ▴") {
            toggleMultiPopup(multiAlignPopup)
        }, chipMarginParams())
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_popup_size) + " ▴") {
            toggleMultiPopup(multiSizePopup)
        }, chipMarginParams())
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_popup_appearance) + " ▴") {
            toggleMultiPopup(multiAppearancePopup)
        }, chipMarginParams())
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_fill_short) + " ▴") {
            toggleMultiPopup(multiFillPopup)
        }, chipMarginParams())
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_copy)) {
            elementController.duplicateMultiSelection()
        }, chipMarginParams())
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_delete)) {
            elementController.deleteMultiSelection()
        }, chipMarginParams())
        multiSelectBar.addView(createTextChip(context.getString(R.string.crown_multi_exit)) {
            hideMultiPopups()
            elementController.toggleMultiSelectMode()
        }, chipMarginParams())

        buildAlignPopup()
        buildSizePopup()
        buildAppearancePopup()
        buildFillPopup()

        val barParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(4) }
        overlayRoot.addView(multiSelectBar, barParams)

        val popupParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(52) }
        overlayRoot.addView(multiAlignPopup, popupParams)
        overlayRoot.addView(multiSizePopup, FrameLayout.LayoutParams(popupParams))
        overlayRoot.addView(multiAppearancePopup, FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(52) })
        overlayRoot.addView(multiFillPopup, FrameLayout.LayoutParams(dp(180), ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(52) })
    }

    private fun createMultiPopup(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            elevation = dp(14).toFloat()
            visibility = View.GONE
            isClickable = true
        }
    }

    private fun isAnyMultiPopupVisible(): Boolean {
        return multiAlignPopup.visibility == View.VISIBLE ||
            multiSizePopup.visibility == View.VISIBLE ||
            multiAppearancePopup.visibility == View.VISIBLE ||
            multiFillPopup.visibility == View.VISIBLE
    }

    private fun hideMultiPopups() {
        if (!::multiAlignPopup.isInitialized) return
        multiAlignPopup.visibility = View.GONE
        multiSizePopup.visibility = View.GONE
        multiAppearancePopup.visibility = View.GONE
        multiFillPopup.visibility = View.GONE
    }

    private fun toggleMultiPopup(target: LinearLayout) {
        val show = target.visibility != View.VISIBLE
        hideMultiPopups()
        if (show) {
            if (target === multiAppearancePopup) {
                val percent = elementController.multiSelectionOpacityPercent()
                multiOpacitySeek.progress = (percent - 10).coerceIn(0, multiOpacitySeek.max)
                multiOpacityLabel.text = context.getString(R.string.crown_popover_opacity) + ": $percent%"
            }
            target.visibility = View.VISIBLE
        }
    }

    private fun addPopupRow(parent: LinearLayout, chips: List<View>) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (chip in chips) row.addView(chip, chipMarginParams())
        parent.addView(row)
    }

    private fun buildAlignPopup() {
        val left = createTextChip(context.getString(R.string.crown_multi_align_left)) {
            hideMultiPopups(); elementController.alignMultiSelectionLeft()
        }
        val top = createTextChip(context.getString(R.string.crown_multi_align_top)) {
            hideMultiPopups(); elementController.alignMultiSelectionTop()
        }
        val centerH = createTextChip(context.getString(R.string.crown_multi_center_h)) {
            hideMultiPopups(); elementController.alignMultiSelectionCenterH()
        }
        val centerV = createTextChip(context.getString(R.string.crown_multi_center_v)) {
            hideMultiPopups(); elementController.alignMultiSelectionCenterV()
        }
        val right = createTextChip(context.getString(R.string.crown_multi_align_right)) {
            hideMultiPopups(); elementController.alignMultiSelectionRight()
        }
        val bottom = createTextChip(context.getString(R.string.crown_multi_align_bottom)) {
            hideMultiPopups(); elementController.alignMultiSelectionBottom()
        }
        val distH = createTextChip(context.getString(R.string.crown_multi_distribute_h)) {
            hideMultiPopups(); elementController.distributeMultiSelectionHorizontally()
        }
        val distV = createTextChip(context.getString(R.string.crown_multi_distribute_v)) {
            hideMultiPopups(); elementController.distributeMultiSelectionVertically()
        }
        addPopupRow(multiAlignPopup, listOf(left, top, centerH, centerV))
        addPopupRow(multiAlignPopup, listOf(right, bottom, distH, distV))
    }

    private fun buildSizePopup() {
        val sameSize = createTextChip(context.getString(R.string.crown_multi_same_size)) {
            hideMultiPopups(); elementController.unifyMultiSelectionSize()
        }
        val mirror = createTextChip(context.getString(R.string.crown_multi_mirror)) {
            hideMultiPopups(); elementController.mirrorMultiSelectionHorizontally()
        }
        val shrink = createTextChip(context.getString(R.string.crown_multi_scale_down)) {
            hideMultiPopups(); elementController.scaleMultiSelectionBy(0.90f)
        }
        val grow = createTextChip(context.getString(R.string.crown_multi_scale_up)) {
            hideMultiPopups(); elementController.scaleMultiSelectionBy(1.10f)
        }
        addPopupRow(multiSizePopup, listOf(sameSize, mirror))
        addPopupRow(multiSizePopup, listOf(shrink, grow))
    }

    private fun buildAppearancePopup() {
        multiOpacityLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.crown_text_primary))
        }
        var opacityBefore: List<ContentValues>? = null
        multiOpacitySeek = SeekBar(context).apply {
            max = 90
            progress = 75
            multiOpacityLabel.text = context.getString(R.string.crown_popover_opacity)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    opacityBefore = elementController.beginMultiBatch()
                }

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val percent = (progress + 10).coerceIn(10, 100)
                    elementController.previewMultiSelectionOpacity(percent)
                    multiOpacityLabel.text = context.getString(R.string.crown_popover_opacity) + ": $percent%"
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    elementController.commitMultiBatch(opacityBefore)
                    opacityBefore = null
                }
            })
        }
        multiAppearancePopup.addView(multiOpacityLabel)
        multiAppearancePopup.addView(multiOpacitySeek, LinearLayout.LayoutParams(dp(240), ViewGroup.LayoutParams.WRAP_CONTENT))

        val radiusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        radiusRow.addView(createTextChip(context.getString(R.string.crown_radius_sharp)) {
            elementController.applyRadiusPresetToMultiSelection(0)
        }, chipMarginParams())
        radiusRow.addView(createTextChip(context.getString(R.string.crown_radius_pill)) {
            elementController.applyRadiusPresetToMultiSelection(1)
        }, chipMarginParams())
        radiusRow.addView(createTextChip(context.getString(R.string.crown_radius_round)) {
            elementController.applyRadiusPresetToMultiSelection(2)
        }, chipMarginParams())
        multiAppearancePopup.addView(radiusRow)

        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modeRow.addView(createTextChip(context.getString(R.string.crown_content_mode_text)) {
            elementController.applyContentModeToMultiSelection(Element.CROWN_CONTENT_MODE_TEXT)
        }, chipMarginParams())
        modeRow.addView(createTextChip(context.getString(R.string.crown_content_mode_icon)) {
            elementController.applyContentModeToMultiSelection(Element.CROWN_CONTENT_MODE_ICON)
        }, chipMarginParams())
        modeRow.addView(createTextChip(context.getString(R.string.crown_content_mode_icon_text)) {
            elementController.applyContentModeToMultiSelection(Element.CROWN_CONTENT_MODE_ICON_TEXT)
        }, chipMarginParams())
        multiAppearancePopup.addView(modeRow)

        val materialRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        materialRow.addView(createTextChip(context.getString(R.string.crown_multi_sync_style)) {
            hideMultiPopups()
            elementController.applyAnchorStyleToMultiSelection()
        }, chipMarginParams())
        for (theme in CrownMaterialTheme.values()) {
            materialRow.addView(createTextChip(context.getString(theme.labelRes)) {
                hideMultiPopups()
                elementController.applyMaterialThemeToSelection(theme)
            }, chipMarginParams())
        }
        multiAppearancePopup.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(materialRow)
        })
    }

    private fun buildFillPopup() {
        val sequences = listOf(
            "1-6" to listOf("k8" to "1", "k9" to "2", "k10" to "3", "k11" to "4", "k12" to "5", "k13" to "6"),
            context.getString(R.string.crown_fill_qwer) to listOf(
                "k45" to "Q", "k51" to "W", "k33" to "E", "k46" to "R"
            ),
            context.getString(R.string.crown_fill_f1f4) to listOf(
                "k131" to "F1", "k132" to "F2", "k133" to "F3", "k134" to "F4"
            ),
            context.getString(R.string.crown_fill_abxy) to listOf(
                "g4096" to "A", "g8192" to "B", "g16384" to "X", "g32768" to "Y"
            ),
            "Z-X-C-V" to listOf("k54" to "Z", "k52" to "X", "k31" to "C", "k50" to "V")
        )
        for ((label, entries) in sequences) {
            multiFillPopup.addView(createTextChip(label) {
                hideMultiPopups()
                elementController.applyQuickFillToSelection(entries)
            })
        }
    }

    private fun buildTapBindBar() {
        tapBindBar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(10), dp(6), dp(10), dp(8))
            elevation = dp(10).toFloat()
            visibility = View.GONE
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bindDragHandle = createDragHandle()
        attachBarDrag(bindDragHandle) { _, dy ->
            tapBindBottomDp = (tapBindBottomDp - dy / context.resources.displayMetrics.density)
                .coerceIn(4f, 320f)
            tapBindParams.bottomMargin = dp(tapBindBottomDp.roundToInt())
            tapBindBar.layoutParams = tapBindParams
        }
        topRow.addView(bindDragHandle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val hint = TextView(context).apply {
            text = context.getString(R.string.crown_bind_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(color(R.color.crown_text_secondary))
        }
        val allKeysChip = createTextChip(context.getString(R.string.crown_bind_full_keyboard)) {
            val target = elementController.getSelectedElement()
            if (target != null) {
                elementController.openQuickKeyPicker(target)
            } else {
                elementController.showToast(context.getString(R.string.crown_bind_hint))
            }
        }
        topRow.addView(hint, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(allKeysChip)
        tapBindBar.addView(topRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        val keyStrip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (chipSpec in quickKeyChips) {
            val chip = createTextChip(chipSpec.label) {
                elementController.applyQuickKeyToSelected(chipSpec.tag, chipSpec.label)
            }
            keyStrip.addView(chip, chipMarginParams())
        }
        val scroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(keyStrip)
        }
        tapBindBar.addView(scroller, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        tapBindParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = dp(12)
            leftMargin = dp(16)
            rightMargin = dp(16)
        }
        overlayRoot.addView(tapBindBar, tapBindParams)
    }

    private fun createDragHandle(): TextView {
        return TextView(context).apply {
            text = "⋮⋮"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(color(R.color.crown_text_secondary))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minimumWidth = dp(44)
            minimumHeight = dp(40)
            isClickable = true
        }
    }

    private fun attachBarDrag(
        handle: View,
        onTap: (() -> Unit)? = null,
        onDelta: (Float, Float) -> Unit
    ) {
        var lastRawX = 0f
        var lastRawY = 0f
        var downX = 0f
        var downY = 0f
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    downX = event.rawX
                    downY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastRawX
                    val dy = event.rawY - lastRawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    onDelta(dx, dy)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = hypot((event.rawX - downX).toDouble(), (event.rawY - downY).toDouble())
                    if (moved <= slop) onTap?.invoke()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun setTopBarCollapsed(collapsed: Boolean) {
        topBarCollapsed = collapsed
        if (!::topMiniBar.isInitialized || !::topDoneButton.isInitialized) return
        for (i in 0 until topMiniBar.childCount) {
            val child = topMiniBar.getChildAt(i)
            val keep = i == 0 || child === topDoneButton
            child.visibility = if (collapsed && !keep) View.GONE else View.VISIBLE
        }
    }

    // --- Small view factory helpers ---

    private fun createTextChip(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
            setBackgroundResource(R.drawable.crown_chip_bg)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            maxLines = 1
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun createIconTextChip(iconRes: Int, label: String, accentBg: Boolean, onClick: () -> Unit): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundResource(if (accentBg) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            isClickable = true
            isFocusable = true
            val icon = ImageView(context).apply {
                setImageResource(iconRes)
                setColorFilter(color(R.color.crown_text_primary))
            }
            val tv = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(R.color.crown_text_primary))
                maxLines = 1
            }
            addView(icon, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(4) })
            addView(tv)
            setOnClickListener { onClick() }
        }
    }

    private fun createSquareIconButton(iconRes: Int, desc: String, onClick: () -> Unit): ImageView {
        return ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(color(R.color.crown_text_primary))
            setBackgroundResource(R.drawable.crown_chip_bg)
            setPadding(dp(7), dp(7), dp(7), dp(7))
            contentDescription = desc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun createToggleRow(label: String, toggle: SwitchCompat): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener { toggle.isChecked = !toggle.isChecked }
            val tv = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(color(R.color.crown_text_primary))
            }
            toggle.minimumWidth = dp(56)
            toggle.minimumHeight = dp(40)
            addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(toggle)
        }
    }

    private fun chipMarginParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(5) }
    }

    private fun iconBtnParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(5) }
    }

    private fun color(resId: Int): Int {
        return context.resources.getColor(resId)
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).roundToInt()
    }
}
