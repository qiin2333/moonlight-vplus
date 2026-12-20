package com.limelight.binding.input.advance_setting.element

import android.app.Dialog
import android.content.Context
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
import android.widget.HorizontalScrollView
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
    private data class LayerRuntimeRow(
        val statusView: TextView,
        val lockButton: TextView,
        val exclusiveButton: TextView
    )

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
    private val layerRows = LinkedHashMap<String, LayerRuntimeRow>()
    private val holdOwners = LinkedHashMap<Any, String>()
    private var supportedElements: List<Element> = emptyList()
    private var buttonNames: Map<Long, String> = emptyMap()

    // --- Public lifecycle -------------------------------------------------------

    fun show() {
        if (dialog?.isShowing == true) {
            render()
            return
        }
        if (!controller.isContextEditing()) {
            controller.showToast("请先进入编辑模式再管理按键层")
            return
        }
        alive = true
        message = null
        messageIsError = false
        savedSingleScroll = 0
        holdOwners.clear()
        layerRows.clear()

        supportedElements = editableElements()
        buttonNames = controller.contextButtonNames()

        val host = FrameLayout(context).apply {
            background = CrownContextPanelUi.rounded(
                context,
                CrownContextPanelUi.PANEL_BG,
                CrownContextPanelUi.BORDER_STRONG,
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

    private fun handleDialogDismissed(which: Dialog) {
        if (dialog === which) cleanup()
    }

    private fun cleanup() {
        alive = false
        popup?.dismiss()
        popup = null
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

    private fun editableElements(): List<Element> =
        controller.elements.filter { it.elementId != null && contextSlots(it).isNotEmpty() }

    private fun elementLabel(element: Element): String {
        val title = when (element) {
            is DigitalCommonButton -> "普通按键"
            is DigitalCombineButton -> "组合键"
            is DigitalSwitchButton -> "开关按键"
            is DigitalMovableButton -> "移动按键"
            is DigitalPad -> "方向键"
            is DigitalStick -> "数字摇杆"
            is AnalogStick -> "模拟摇杆"
            is InvisibleAnalogStick -> "隐形模拟摇杆"
            is InvisibleDigitalStick -> "隐形数字摇杆"
            is WheelPad -> "轮盘"
            is GroupButton -> "分组"
            is SimplifyPerformance -> "性能简化键"
            else -> element.getCrownInspectorTitle().trim().ifBlank { "控件" }
        }
        val name = buttonNames[element.elementId] ?: title
        val number = controller.elements.indexOf(element) + 1
        return "$number · $name"
    }

    private fun layerName(set: CrownSet?, layerId: String): String {
        if (layerId.isEmpty()) return "基础层"
        return set?.layers?.firstOrNull { it.id == layerId }?.name ?: "已删除层"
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
        val model = session.model
        supportedElements = editableElements()
        val currentSet = model.sets.firstOrNull { it.id == session.setId } ?: model.sets.firstOrNull()

        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        outer.addView(buildHeader(session, currentSet), matchWrap())
        message?.let { bannerText ->
            outer.addView(buildMessageBanner(bannerText, messageIsError), matchWrap(dp(6)))
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isFillViewport = true
        }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(buildLayerSection(session, model, currentSet), matchWrap())
        buildHiddenBaseCard(session, model)?.let { card ->
            column.addView(card, matchWrap(dp(10)))
        }
        column.addView(buildHint(), matchWrap(dp(10)))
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
        refreshRuntimeIndicators()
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

    private fun buildHeader(session: CrownContextSession, currentSet: CrownSet?): LinearLayout {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        column.addView(CrownContextPanelUi.text(context, "按键层", 16.5f, CrownContextPanelUi.TEXT_PRIMARY, true))
        val subtitle = CrownContextPanelUi.text(context, headerStatusText(session, currentSet), 10.5f, CrownContextPanelUi.TEXT_SECONDARY)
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
            "关闭",
            CrownContextPanelUi.ButtonStyle.OUTLINE,
            "关闭按键层面板",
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
        val activeText = if (activeNames.isEmpty()) "基础层" else activeNames.joinToString(" + ")
        val statusLabel = if (session.isPreviewing) "预览" else "激活"
        return "编辑：${layerName(currentSet, session.editingLayerId)} · $statusLabel：$activeText"
    }

    private fun buildMessageBanner(value: String, error: Boolean): TextView {
        return TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (error) CrownContextPanelUi.DANGER else CrownContextPanelUi.TEXT_PRIMARY)
            includeFontPadding = false
            setLineSpacing(0f, 1.1f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = CrownContextPanelUi.rounded(
                context,
                if (error) CrownContextPanelUi.DANGER_SOFT else CrownContextPanelUi.accentSoft(context),
                if (error) {
                    CrownContextPanelUi.withAlpha(CrownContextPanelUi.DANGER, 0x80)
                } else {
                    CrownContextPanelUi.accentBorder(context)
                },
                10
            )
            contentDescription = value
        }
    }

    // --- Key layer manager ------------------------------------------------------

    private fun buildLayerSection(
        session: CrownContextSession,
        model: CrownContexts,
        currentSet: CrownSet?
    ): LinearLayout {
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val accentColor = accent()
        val editingLayerId = session.editingLayerId
        val layers = currentSet?.layers.orEmpty()

        val layerHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        layerHeader.addView(
            CrownContextPanelUi.text(context, "按键层", 13.5f, CrownContextPanelUi.TEXT_PRIMARY, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        layerHeader.addView(
            CrownContextPanelUi.text(
                context,
                "${layers.size}/${CrownContexts.MAX_LAYERS}",
                10.5f,
                CrownContextPanelUi.TEXT_MUTED
            )
        )
        root.addView(layerHeader, matchWrap())

        val layerActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val addLayer = CrownContextPanelUi.button(
            context,
            "+ 新建层",
            CrownContextPanelUi.ButtonStyle.OUTLINE,
            "新建按键层",
            38,
            11f,
            2
        )
        addLayer.setOnClickListener {
            if (!alive) return@setOnClickListener
            promptAddLayer(currentSet)
        }
        val renameLayer = CrownContextPanelUi.button(
            context,
            "重命名",
            CrownContextPanelUi.ButtonStyle.NORMAL,
            "重命名按键层",
            38,
            11f,
            2
        )
        if (editingLayerId.isEmpty()) renameLayer.alpha = 0.45f
        renameLayer.setOnClickListener {
            if (!alive) return@setOnClickListener
            val target = currentLayer(currentSet)
            if (target == null) {
                showBanner("请先选择自定义按键层（基础层不可重命名）", true)
                return@setOnClickListener
            }
            promptRenameLayer(currentSet, target)
        }
        val deleteLayer = CrownContextPanelUi.button(
            context,
            "删除层",
            CrownContextPanelUi.ButtonStyle.DANGER,
            "删除按键层",
            38,
            11f,
            2
        )
        if (editingLayerId.isEmpty()) deleteLayer.alpha = 0.45f
        deleteLayer.setOnClickListener {
            if (!alive) return@setOnClickListener
            val target = currentLayer(currentSet)
            if (target == null) {
                showBanner("请先选择自定义按键层（基础层不可删除）", true)
                return@setOnClickListener
            }
            promptDeleteLayer(target)
        }
        layerActions.addView(
            addLayer,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f)
        )
        layerActions.addView(
            renameLayer,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
            }
        )
        layerActions.addView(
            deleteLayer,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
            }
        )
        root.addView(layerActions, matchWrap(dp(6)))
        root.addView(View(context), LinearLayout.LayoutParams(1, dp(10)))

        val baseEditing = editingLayerId.isEmpty()
        val baseRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46)
            setPadding(dp(10), dp(6), dp(4), dp(6))
            background = if (baseEditing) {
                CrownContextPanelUi.selectedBackground(context)
            } else {
                CrownContextPanelUi.normalBackground(context)
            }
            isClickable = true
            isFocusable = true
            contentDescription = "编辑基础层"
            setOnClickListener {
                if (!alive) return@setOnClickListener
                if (controller.contexts.editingLayerId.isNotEmpty()) {
                    controller.contexts.setEditingLayer("")
                    message = null
                    render()
                }
            }
        }
        val baseColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        baseColumn.addView(
            CrownContextPanelUi.text(context, "基础层", 12.5f, CrownContextPanelUi.TEXT_PRIMARY, true)
        )
        baseColumn.addView(
            CrownContextPanelUi.text(context, "常驻 · 原绑定始终生效", 10.5f, CrownContextPanelUi.TEXT_SECONDARY),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        )
        baseRow.addView(
            baseColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        if (baseEditing) {
            baseRow.addView(
                CrownContextPanelUi.text(context, "编辑中", 10f, accentColor, true),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(4) }
            )
        }
        val baseExclusive = CrownContextPanelUi.button(
            context,
            "独占",
            CrownContextPanelUi.ButtonStyle.NORMAL,
            "独占切换基础层（清空所有激活层）",
            34,
            10.5f,
            4
        )
        baseExclusiveButton = baseExclusive
        baseExclusive.setOnClickListener {
            if (!alive) return@setOnClickListener
            holdOwners.clear()
            controller.contexts.switchLayerExclusive("")
            refreshRuntimeIndicators()
        }
        baseRow.addView(
            baseExclusive,
            LinearLayout.LayoutParams(dp(42), dp(34)).apply { marginStart = dp(4) }
        )
        root.addView(baseRow, matchWrap(dp(6)))

        if (layers.isEmpty()) {
            val empty = CrownContextPanelUi.text(
                context,
                "点「+ 新建层」创建按键层，为部分按键设置不同用途。",
                10.5f,
                CrownContextPanelUi.TEXT_MUTED
            )
            empty.setLineSpacing(0f, 1.12f)
            root.addView(empty, matchWrap(dp(6)))
        } else {
            for (layer in layers) {
                val editing = editingLayerId == layer.id
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(50)
                    setPadding(dp(4), dp(2), dp(4), dp(2))
                    background = if (editing) {
                        CrownContextPanelUi.selectedBackground(context)
                    } else {
                        CrownContextPanelUi.normalBackground(context)
                    }
                }
                val nameArea = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(42)
                    setPadding(dp(6), 0, dp(4), 0)
                    background = CrownContextPanelUi.stateful(
                        context,
                        Color.TRANSPARENT,
                        Color.parseColor("#22FFFFFF"),
                        null,
                        10,
                        accentColor
                    )
                    isClickable = true
                    isFocusable = true
                    contentDescription = "编辑按键层 ${layer.name}"
                    setOnClickListener {
                        if (!alive) return@setOnClickListener
                        if (controller.contexts.editingLayerId != layer.id) {
                            controller.contexts.setEditingLayer(layer.id)
                            message = null
                            render()
                        }
                    }
                }
                val nameLine = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val nameView = CrownContextPanelUi.text(context, layer.name, 12.5f, CrownContextPanelUi.TEXT_PRIMARY, true)
                nameView.maxLines = 1
                nameView.ellipsize = TextUtils.TruncateAt.END
                nameLine.addView(
                    nameView,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                if (editing) {
                    nameLine.addView(
                        CrownContextPanelUi.text(context, "编辑中", 9.5f, accentColor, true),
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = dp(3) }
                    )
                }
                nameArea.addView(
                    nameLine,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                val status = CrownContextPanelUi.text(
                    context,
                    "未激活",
                    10.5f,
                    CrownContextPanelUi.TEXT_MUTED
                )
                nameArea.addView(
                    status,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(2) }
                )
                row.addView(
                    nameArea,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                val holdButton = CrownContextPanelUi.button(
                    context,
                    "按住",
                    CrownContextPanelUi.ButtonStyle.NORMAL,
                    "按住按键层 ${layer.name}",
                    34,
                    10.5f,
                    2
                )
                val lockButton = CrownContextPanelUi.button(
                    context,
                    "锁定",
                    CrownContextPanelUi.ButtonStyle.NORMAL,
                    "锁定按键层 ${layer.name}",
                    34,
                    10.5f,
                    2
                )
                val exclusiveButton = CrownContextPanelUi.button(
                    context,
                    "独占",
                    CrownContextPanelUi.ButtonStyle.NORMAL,
                    "独占切换按键层 ${layer.name}",
                    34,
                    10.5f,
                    2
                )
                bindHoldButton(holdButton, layer.id)
                lockButton.setOnClickListener {
                    if (!alive) return@setOnClickListener
                    controller.contexts.toggle(layer.id)
                    refreshRuntimeIndicators()
                }
                exclusiveButton.setOnClickListener {
                    if (!alive) return@setOnClickListener
                    holdOwners.clear()
                    controller.contexts.switchLayerExclusive(layer.id)
                    refreshRuntimeIndicators()
                }
                row.addView(
                    holdButton,
                    LinearLayout.LayoutParams(dp(40), dp(34)).apply { marginStart = dp(3) }
                )
                row.addView(
                    lockButton,
                    LinearLayout.LayoutParams(dp(40), dp(34)).apply { marginStart = dp(3) }
                )
                row.addView(
                    exclusiveButton,
                    LinearLayout.LayoutParams(dp(40), dp(34)).apply { marginStart = dp(3) }
                )
                layerRows[layer.id] = LayerRuntimeRow(status, lockButton, exclusiveButton)
                root.addView(row, matchWrap(dp(4)))
            }
        }

        return root
    }

    private fun currentLayer(set: CrownSet?): CrownLayer? {
        val editingId = controller.contexts.editingLayerId
        if (editingId.isEmpty()) return null
        return set?.layers?.firstOrNull { it.id == editingId }
    }

    private fun buildHiddenBaseCard(
        session: CrownContextSession,
        model: CrownContexts
    ): LinearLayout? {
        val layerId = session.editingLayerId
        if (layerId.isEmpty()) return null
        val hiddenElements = controller.elements.filter { element ->
            val id = element.elementId ?: return@filter false
            model.ownerLayer(id).isEmpty() && model.isHiddenInLayer(id, layerId)
        }
        if (hiddenElements.isEmpty()) return null

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(10), dp(11), dp(10))
            background = CrownContextPanelUi.rounded(
                context,
                CrownContextPanelUi.CARD_BG,
                CrownContextPanelUi.BORDER,
                12
            )
        }
        card.addView(
            CrownContextPanelUi.text(
                context,
                "已隐藏的基础按键（点击恢复）",
                11.5f,
                CrownContextPanelUi.TEXT_SECONDARY,
                true
            )
        )
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (item in hiddenElements) {
            val itemId = item.elementId ?: continue
            val label = elementLabel(item)
            val chip = CrownContextPanelUi.button(
                context,
                label,
                CrownContextPanelUi.ButtonStyle.NORMAL,
                "恢复显示 $label",
                34,
                10.5f,
                10
            )
            chip.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            chip.setOnClickListener {
                if (!alive) return@setOnClickListener
                val live = controller.elements.firstOrNull { it.elementId == itemId }
                    ?: return@setOnClickListener
                setBaseElementHiddenInLayer(live, layerId, false)
            }
            row.addView(chip)
        }
        scroll.addView(
            row,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(scroll, matchWrap(dp(6)))
        return card
    }

    private fun buildHint(): TextView {
        return CrownContextPanelUi.text(
            context,
            "切层后直接在画布改键、隐藏或添加本层专属按键；切层动作可在改键弹窗的「按键层」页签绑定。",
            10.5f,
            CrownContextPanelUi.TEXT_MUTED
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
        if (session.model.ownerLayer(elementId).isNotEmpty()) return
        val next = try {
            session.model.setHiddenInLayer(elementId, session.setId, layerId, hidden)
        } catch (error: IllegalArgumentException) {
            showBanner(error.message ?: "无法修改按键层显隐", true)
            return
        }
        if (!session.save(next)) {
            showBanner("保存失败：仅编辑模式可修改按键层", true)
            return
        }
        val currentSet = session.model.sets.firstOrNull { it.id == session.setId }
            ?: session.model.sets.firstOrNull()
        val targetLayerName = layerName(currentSet, layerId)
        message = if (hidden) {
            "已在按键层「$targetLayerName」隐藏「${elementLabel(element)}」"
        } else {
            "已在按键层「$targetLayerName」恢复显示「${elementLabel(element)}」"
        }
        messageIsError = false
        render()
    }

    // --- Runtime state refresh (hold / toggle without rebuilding rows) -----------

    private fun refreshRuntimeIndicators() {
        val session = controller.contexts
        val model = session.model
        val currentSet = model.sets.firstOrNull { it.id == session.setId } ?: model.sets.firstOrNull()
        val activeSet = session.activeLayers.toSet()
        val previewing = session.isPreviewing
        headerSubtitle?.text = headerStatusText(session, currentSet)
        val accentColor = accent()
        fun normalButtonBackground() = CrownContextPanelUi.stateful(
            context,
            CrownContextPanelUi.CARD_BG_ALT,
            CrownContextPanelUi.CARD_PRESSED,
            CrownContextPanelUi.BORDER,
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
                if (highlighted) accentColor else CrownContextPanelUi.TEXT_PRIMARY
            )
            button.alpha = 1f
        }
        for ((layerId, row) in layerRows) {
            val active = layerId in activeSet
            val exclusivePreview = previewing && activeSet == setOf(layerId)
            row.statusView.text = when {
                exclusivePreview -> "独占预览中"
                active && previewing -> "预览中"
                active -> "激活中"
                else -> "未激活"
            }
            row.statusView.setTextColor(
                if (active) accentColor else CrownContextPanelUi.TEXT_MUTED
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
            row.lockButton.setTextColor(CrownContextPanelUi.TEXT_PRIMARY)
            row.lockButton.alpha = 1f
            row.exclusiveButton.isSelected = exclusivePreview
            row.exclusiveButton.background = if (exclusivePreview) {
                CrownContextPanelUi.selectedBackground(context)
            } else {
                normalButtonBackground()
            }
            row.exclusiveButton.setTextColor(
                if (exclusivePreview) accentColor else CrownContextPanelUi.TEXT_PRIMARY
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

    private fun promptAddLayer(currentSet: CrownSet?) {
        if (currentSet == null) return
        popup = CrownContextPanelUi.showInputDialog(
            context = context,
            title = "新建按键层",
            message = "添加按键层（最多 12 层）；新建后自动选为编辑目标。",
            hint = "按键层名称（1–16 字）",
            initial = "",
            maxLength = 16,
            confirmLabel = "新建"
        ) { raw ->
            if (!alive) return@showInputDialog "面板已关闭"
            val session = controller.contexts
            val setId = session.setId
            val model = session.model
            val set = model.sets.firstOrNull { it.id == setId }
                ?: return@showInputDialog "当前按键层配置已不存在"
            val beforeIds = set.layers.map { it.id }.toSet()
            val next = try {
                model.addLayer(setId, raw)
            } catch (error: IllegalArgumentException) {
                return@showInputDialog error.message ?: "无法新建按键层"
            }
            val created = next.sets.firstOrNull { it.id == setId }
                ?.layers?.firstOrNull { it.id !in beforeIds }
            if (!session.save(next, setId)) return@showInputDialog "保存失败，请确认当前处于编辑模式"
            if (created != null) session.setEditingLayer(created.id)
            message = "已新建按键层「${raw.trim()}」"
            messageIsError = false
            if (alive) render()
            null
        }
    }

    private fun promptRenameLayer(currentSet: CrownSet?, layer: CrownLayer) {
        popup = CrownContextPanelUi.showInputDialog(
            context = context,
            title = "重命名按键层",
            message = "重命名后，已有按键仍会控制这个按键层。",
            hint = "按键层名称（1–16 字）",
            initial = layer.name,
            maxLength = 16,
            confirmLabel = "保存"
        ) { raw ->
            if (!alive) return@showInputDialog "面板已关闭"
            val session = controller.contexts
            val setId = session.setId
            val model = session.model
            val next = try {
                model.renameLayer(setId, layer.id, raw)
            } catch (error: IllegalArgumentException) {
                return@showInputDialog error.message ?: "按键层名称无效"
            }
            if (!session.save(next, setId)) return@showInputDialog "保存失败，请确认当前处于编辑模式"
            val renamed = next.sets.firstOrNull { it.id == setId }
                ?.layers?.firstOrNull { it.id == layer.id }?.name ?: raw.trim()
            message = "已重命名按键层为「$renamed」"
            messageIsError = false
            if (alive) render()
            null
        }
    }

    private fun promptDeleteLayer(layer: CrownLayer) {
        popup = CrownContextPanelUi.showConfirmDialog(
            context = context,
            title = "删除按键层",
            message = "删除按键层「${layer.name}」将一并删除该层专属按键，并清理本层覆盖、显隐记录与切层引用。是否继续？",
            confirmLabel = "删除",
            danger = true
        ) {
            if (!alive) return@showConfirmDialog
            val deleted = controller.deleteActionLayer(layer.id)
            if (!deleted) {
                popup = CrownContextPanelUi.showMessageDialog(
                    context,
                    "无法删除按键层",
                    "删除失败，请确认当前处于编辑模式。"
                )
                return@showConfirmDialog
            }
            message = "已删除按键层「${layer.name}」及其专属按键"
            messageIsError = false
            if (alive) render()
        }
    }
}
