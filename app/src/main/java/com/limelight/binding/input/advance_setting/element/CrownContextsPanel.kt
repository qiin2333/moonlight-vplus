package com.limelight.binding.input.advance_setting.element

import android.app.Dialog
import android.content.Context
import com.limelight.R
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.limelight.ui.UiDismissKeyHandler

/**
 * §22.3 Compact single-column key layer manager.
 *
 * A standalone dark dialog owned by the edit toolbar. All model mutations go through
 * [ElementController.contexts] and save immediately; runtime state is only touched by
 * the explicit layer hold / lock / exclusive switch controls.
 */
internal class CrownContextsPanel(
    private val context: Context,
    private val controller: ElementController
) {
    private var dialog: Dialog? = null
    private var popup: Dialog? = null
    private var rootHost: FrameLayout? = null
    private var alive = false

    private var message: String? = null
    private var messageIsError = false

    private var savedSingleScroll = 0
    private var singleScroll: ScrollView? = null
    private var headerSubtitle: TextView? = null
    private var baseExclusiveButton: TextView? = null
    private val layerRows = LinkedHashMap<String, CrownLayerRuntimeRow>()
    private val holdOwners = LinkedHashMap<Any, String>()
    private var buttonNames: Map<Long, String> = emptyMap()

    // --- Public lifecycle -------------------------------------------------------

    fun show() {
        if (dialog?.isShowing == true) {
            render()
            return
        }
        if (!controller.isContextEditing()) {
            controller.showToast(context.getString(R.string.crown_ctx_panel_enter_edit_first))
            return
        }
        alive = true
        message = null
        messageIsError = false
        savedSingleScroll = 0
        holdOwners.clear()
        layerRows.clear()

        buttonNames = controller.contextButtonNames()

        val palette = CrownContextPanelUi.palette(context)
        val host = FrameLayout(context).apply {
            background = CrownContextPanelUi.rounded(
                context,
                palette.panelBg,
                palette.borderStrong,
                18
            )
            isClickable = true
        }
        rootHost = host

        val panel = Dialog(context)
        panel.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        panel.setContentView(host)
        panel.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        panel.window?.setDimAmount(0.62f)
        panel.setCancelable(true)
        panel.setCanceledOnTouchOutside(true)
        panel.setOnKeyListener { _, keyCode, event ->
            UiDismissKeyHandler.handle(event.action, keyCode) { dismiss() }
        }
        panel.setOnDismissListener { handleDialogDismissed(panel) }
        dialog = panel
        panel.show()
        applyWindowSize(panel)
        render()
    }

    fun dismiss() {
        val panel = dialog ?: return
        if (panel.isShowing) {
            cleanup()
            try {
                panel.dismiss()
            } catch (_: IllegalArgumentException) {
                // Window already detached by the activity while leaving edit mode.
            }
        } else {
            cleanup()
        }
    }

    fun isShowing(): Boolean = alive && dialog?.isShowing == true

    private fun setPopup(next: Dialog?) {
        val previous = popup
        if (previous === next) return
        popup = next
        if (next is CrownContextDialog) {
            next.addOnDismissListener {
                if (popup === next) popup = null
            }
        }
    }

    private fun handleDialogDismissed(which: Dialog) {
        if (dialog === which) cleanup()
    }

    private fun cleanup() {
        alive = false
        val activePopup = popup
        popup = null
        activePopup?.dismiss()
        val pending = holdOwners.entries.toList()
        holdOwners.clear()
        for ((owner, layerId) in pending) {
            controller.contexts.hold(layerId, owner, false)
        }
        controller.contexts.clearPreview()
        dialog = null
        rootHost = null
        singleScroll = null
        headerSubtitle = null
        baseExclusiveButton = null
        layerRows.clear()
    }

    private fun applyWindowSize(panel: Dialog) {
        val metrics = context.resources.displayMetrics
        val maxWidth = minOf(dp(420), (metrics.widthPixels - dp(16)).coerceAtLeast(dp(240)))
        val maxHeight = minOf(dp(660), (metrics.heightPixels - dp(16)).coerceAtLeast(dp(240)))
        val window = panel.window ?: return
        window.setGravity(Gravity.CENTER)
        window.setLayout(maxWidth, maxHeight)
    }

    // --- State helpers ----------------------------------------------------------

    private fun dp(value: Int): Int = CrownContextPanelUi.dp(context, value)

    private fun accent(): Int = CrownContextPanelUi.accent(context)

    private fun elementLabel(element: Element, elements: List<Element>): String {
        val title = when (element) {
            is DigitalCommonButton -> context.getString(R.string.crown_ctx_type_common_button)
            is DigitalCombineButton -> context.getString(R.string.crown_ctx_type_combine_button)
            is DigitalSwitchButton -> context.getString(R.string.crown_ctx_type_switch_button)
            is DigitalMovableButton -> context.getString(R.string.crown_ctx_type_movable_button)
            is DigitalPad -> context.getString(R.string.crown_ctx_type_dpad)
            is DigitalStick -> context.getString(R.string.crown_ctx_type_digital_stick)
            is AnalogStick -> context.getString(R.string.crown_ctx_type_analog_stick)
            is InvisibleAnalogStick -> context.getString(R.string.crown_ctx_type_invisible_analog_stick)
            is InvisibleDigitalStick -> context.getString(R.string.crown_ctx_type_invisible_digital_stick)
            is WheelPad -> context.getString(R.string.crown_ctx_type_wheel_pad)
            is GroupButton -> context.getString(R.string.crown_ctx_type_group_button)
            is SimplifyPerformance -> context.getString(R.string.crown_ctx_type_performance)
            else -> element.getCrownInspectorTitle().trim().ifBlank { context.getString(R.string.crown_ctx_type_generic) }
        }
        val name = buttonNames[element.elementId] ?: title
        val number = elements.indexOf(element) + 1
        return "$number · $name"
    }

    private fun layerName(set: CrownSet?, layerId: String): String {
        if (layerId.isEmpty()) return context.getString(R.string.crown_ctx_base_layer)
        return set?.layers?.firstOrNull { it.id == layerId }?.name ?: context.getString(R.string.crown_ctx_deleted_layer)
    }

    // --- Rendering --------------------------------------------------------------

    private fun render() {
        val panel = dialog ?: return
        val host = rootHost ?: return
        if (!alive) return
        singleScroll?.let { savedSingleScroll = it.scrollY }
        if (panel.isShowing) applyWindowSize(panel)

        host.removeAllViews()
        layerRows.clear()
        headerSubtitle = null
        baseExclusiveButton = null
        singleScroll = null

        val session = controller.contexts
        val elements = controller.elements
        val currentSet = session.currentSet
        val editingLayerId = session.editingLayerId
        val palette = CrownContextPanelUi.palette(context)

        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        outer.addView(buildHeader(session, currentSet, palette), matchWrap())
        message?.let { bannerText ->
            outer.addView(buildMessageBanner(bannerText, messageIsError, palette), matchWrap(dp(6)))
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isFillViewport = true
        }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val layerSection = buildLayerListSection(
            context = context,
            controller = controller,
            currentSet = currentSet,
            editingLayerId = editingLayerId,
            isAlive = { alive },
            bindHoldButton = ::bindHoldButton,
            resolveLayerName = { layerId -> layerName(currentSet, layerId) },
            onPopupChanged = ::setPopup,
            onBanner = ::showBanner,
            onEditingLayerChanged = { layerId ->
                controller.contexts.setEditingLayer(layerId)
                message = null
                render()
            },
            onExclusiveSwitch = { layerId ->
                holdOwners.clear()
                controller.contexts.switchLayerExclusive(layerId)
                refreshRuntimeIndicators()
            },
            onToggleLayer = { layerId ->
                controller.contexts.toggle(layerId)
                refreshRuntimeIndicators()
            },
            onDialogResult = ::applyLayerDialogResult
        )
        baseExclusiveButton = layerSection.baseExclusiveButton
        layerRows.putAll(layerSection.layerRows)
        column.addView(layerSection.view, matchWrap())
        crownBuildHiddenControlsCard(
            context = context,
            elements = elements,
            model = session.model,
            session = session,
            elementLabel = { item -> elementLabel(item, elements) }
        ) { itemId, layerId ->
            if (!alive) return@crownBuildHiddenControlsCard
            val live = controller.elements.firstOrNull { it.elementId == itemId }
                ?: return@crownBuildHiddenControlsCard
            setBaseElementHiddenInLayer(live, layerId, false)
        }?.let { card ->
            column.addView(card, matchWrap(dp(10)))
        }
        column.addView(buildHint(palette), matchWrap(dp(10)))
        scroll.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        outer.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(8)
            }
        )
        singleScroll = scroll

        host.addView(
            outer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        refreshRuntimeIndicators(palette)
        host.post {
            if (!alive) return@post
            singleScroll?.scrollTo(0, savedSingleScroll)
        }
    }

    private fun matchWrap(topMargin: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            if (topMargin != 0) this.topMargin = topMargin
        }
    }

    private fun buildHeader(session: CrownContextSession, currentSet: CrownSet?, palette: CrownContextPanelPalette): LinearLayout {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        column.addView(CrownContextPanelUi.text(context, context.getString(R.string.crown_ctx_panel_title), 16.5f, palette.textPrimary, true))
        val subtitle = CrownContextPanelUi.text(context, headerStatusText(session, currentSet), 10.5f, palette.textSecondary)
        subtitle.maxLines = 1
        subtitle.ellipsize = TextUtils.TruncateAt.END
        headerSubtitle = subtitle
        column.addView(
            subtitle,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        )
        header.addView(
            column,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val close = CrownContextPanelUi.button(
            context,
            context.getString(R.string.crown_ctx_panel_close),
            CrownContextPanelUi.ButtonStyle.OUTLINE,
            context.getString(R.string.crown_ctx_panel_close_desc),
            38,
            12f
        )
        close.setOnClickListener {
            if (alive) dismiss()
        }
        header.addView(
            close,
            LinearLayout.LayoutParams(dp(62), dp(38)).apply { marginStart = dp(10) }
        )
        return header
    }

    private fun headerStatusText(session: CrownContextSession, currentSet: CrownSet?): String {
        val activeNames = session.activeLayers.mapNotNull { id ->
            currentSet?.layers?.firstOrNull { it.id == id }?.name
        }
        val activeText = if (activeNames.isEmpty()) context.getString(R.string.crown_ctx_base_layer) else activeNames.joinToString(" + ")
        val statusLabel = if (session.isPreviewing) context.getString(R.string.crown_ctx_panel_status_preview) else context.getString(R.string.crown_ctx_panel_status_active)
        return context.getString(R.string.crown_ctx_panel_summary_fmt, layerName(currentSet, session.editingLayerId), statusLabel, activeText)
    }

    private fun buildMessageBanner(value: String, error: Boolean, palette: CrownContextPanelPalette): TextView {
        return TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (error) palette.danger else palette.textPrimary)
            includeFontPadding = false
            setLineSpacing(0f, 1.1f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = CrownContextPanelUi.rounded(
                context,
                if (error) palette.dangerSoft else CrownContextPanelUi.accentSoft(context),
                if (error) {
                    CrownContextPanelUi.withAlpha(palette.danger, 0x80)
                } else {
                    CrownContextPanelUi.accentBorder(context)
                },
                10
            )
            contentDescription = value
        }
    }

    private fun buildHint(palette: CrownContextPanelPalette): TextView {
        return CrownContextPanelUi.text(
            context,
            context.getString(R.string.crown_ctx_panel_footer_tip),
            10.5f,
            palette.textMuted
        ).apply {
            setLineSpacing(0f, 1.12f)
        }
    }

    private fun setBaseElementHiddenInLayer(
        element: Element,
        layerId: String,
        hidden: Boolean
    ) {
        if (!alive) return
        val session = controller.contexts
        val elementId = element.elementId ?: return
        if (layerId.isEmpty() || session.editingLayerId != layerId) return
        if (!session.model.isInheritedInLayer(elementId, session.setId, layerId)) return
        val next = try {
            session.model.setHiddenInLayer(elementId, session.setId, layerId, hidden)
        } catch (error: IllegalArgumentException) {
            showBanner(formatContextError(context, error), true)
            return
        }
        if (!session.save(next)) {
            showBanner(context.getString(R.string.crown_ctx_toast_edit_mode_only), true)
            return
        }
        val currentSet = session.currentSet
        val targetLayerName = layerName(currentSet, layerId)
        val elementName = elementLabel(element, controller.elements)
        message = if (hidden) {
            context.getString(R.string.crown_ctx_panel_hidden_fmt, targetLayerName, elementName)
        } else {
            context.getString(R.string.crown_ctx_panel_restored_fmt, targetLayerName, elementName)
        }
        messageIsError = false
        render()
    }

    // --- Runtime state refresh (hold / toggle without rebuilding rows) -----------

    private fun refreshRuntimeIndicators(
        palette: CrownContextPanelPalette = CrownContextPanelUi.palette(context)
    ) {
        val session = controller.contexts
        val currentSet = session.currentSet
        val activeSet = session.activeLayers.toSet()
        val previewing = session.isPreviewing
        headerSubtitle?.text = headerStatusText(session, currentSet)
        val accentColor = accent()
        fun normalButtonBackground() = CrownContextPanelUi.stateful(
            context,
            palette.cardBgAlt,
            palette.cardPressed,
            palette.border,
            11,
            null
        )
        baseExclusiveButton?.let { button ->
            val highlighted = previewing && activeSet.isEmpty()
            button.isSelected = highlighted
            button.background = if (highlighted) {
                CrownContextPanelUi.selectedBackground(context)
            } else {
                normalButtonBackground()
            }
            button.setTextColor(
                if (highlighted) accentColor else palette.textPrimary
            )
            button.alpha = 1f
        }
        for ((layerId, row) in layerRows) {
            val active = layerId in activeSet
            val exclusivePreview = previewing && activeSet == setOf(layerId)
            row.statusView.text = when {
                exclusivePreview -> context.getString(R.string.crown_ctx_panel_state_exclusive_preview)
                active && previewing -> context.getString(R.string.crown_ctx_panel_state_previewing)
                active -> context.getString(R.string.crown_ctx_panel_state_active)
                else -> context.getString(R.string.crown_ctx_panel_state_inactive)
            }
            row.statusView.setTextColor(
                if (active) accentColor else palette.textMuted
            )
            row.statusView.setTypeface(
                row.statusView.typeface,
                if (active) Typeface.BOLD else Typeface.NORMAL
            )
            row.lockButton.isSelected = active
            row.lockButton.background = if (active) {
                CrownContextPanelUi.selectedBackground(context)
            } else {
                normalButtonBackground()
            }
            row.lockButton.setTextColor(palette.textPrimary)
            row.lockButton.alpha = 1f
            row.exclusiveButton.isSelected = exclusivePreview
            row.exclusiveButton.background = if (exclusivePreview) {
                CrownContextPanelUi.selectedBackground(context)
            } else {
                normalButtonBackground()
            }
            row.exclusiveButton.setTextColor(
                if (exclusivePreview) accentColor else palette.textPrimary
            )
            row.exclusiveButton.alpha = 1f
        }
    }

    private fun bindHoldButton(button: TextView, layerId: String) {
        var pressOwner: Any? = null
        var suppressClick = false
        button.setOnTouchListener { view, event ->
            if (!alive) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (pressOwner == null) {
                        val owner = Any()
                        pressOwner = owner
                        holdOwners[owner] = layerId
                        view.isPressed = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                        controller.contexts.hold(layerId, owner, true)
                        refreshRuntimeIndicators()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    pressOwner?.let { owner ->
                        pressOwner = null
                        releaseHold(owner)
                    }
                    view.isPressed = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    suppressClick = true
                    view.performClick()
                    suppressClick = false
                    if (alive) refreshRuntimeIndicators()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressOwner?.let { owner ->
                        pressOwner = null
                        releaseHold(owner)
                    }
                    view.isPressed = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (alive) refreshRuntimeIndicators()
                    true
                }
                else -> true
            }
        }
        button.setOnClickListener {
            if (suppressClick || !alive) return@setOnClickListener
            // Accessibility click without a held touch: pulse the hold briefly.
            val owner = Any()
            holdOwners[owner] = layerId
            controller.contexts.hold(layerId, owner, true)
            refreshRuntimeIndicators()
            button.postDelayed({
                if (holdOwners.containsKey(owner)) {
                    releaseHold(owner)
                    if (alive) refreshRuntimeIndicators()
                }
            }, 200L)
        }
    }

    private fun releaseHold(owner: Any) {
        val layerId = holdOwners.remove(owner) ?: return
        controller.contexts.hold(layerId, owner, false)
    }

    // --- Operations -------------------------------------------------------------

    private fun showBanner(value: String, error: Boolean) {
        message = value
        messageIsError = error
        if (alive) render()
    }

    private fun applyLayerDialogResult(value: String) {
        message = value
        messageIsError = false
        if (alive) render()
    }
}
