package com.limelight.binding.input.advance_setting.element

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.limelight.R

internal data class CrownLayerRuntimeRow(
    val statusView: TextView,
    val lockButton: TextView,
    val exclusiveButton: TextView
)

internal data class CrownLayerListSectionResult(
    val view: LinearLayout,
    val baseExclusiveButton: TextView,
    val layerRows: Map<String, CrownLayerRuntimeRow>
)

private data class CrownBaseRowBuild(
    val row: LinearLayout,
    val exclusiveButton: TextView
)

private data class CrownCustomRowBuild(
    val row: LinearLayout,
    val runtime: CrownLayerRuntimeRow
)

private fun crownMatchWrap(topMargin: Int = 0): LinearLayout.LayoutParams {
    return LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        if (topMargin != 0) this.topMargin = topMargin
    }
}

internal fun buildLayerListSection(
    context: Context,
    controller: ElementController,
    currentSet: CrownSet?,
    editingLayerId: String,
    isAlive: () -> Boolean,
    bindHoldButton: (TextView, String) -> Unit,
    resolveLayerName: (String) -> String,
    onPopupChanged: (Dialog?) -> Unit,
    onBanner: (String, Boolean) -> Unit,
    onEditingLayerChanged: (String) -> Unit,
    onExclusiveSwitch: (String) -> Unit,
    onToggleLayer: (String) -> Unit,
    onDialogResult: (String) -> Unit
): CrownLayerListSectionResult {
    val palette = CrownContextPanelUi.palette(context)
    val accentColor = CrownContextPanelUi.accent(context)
    val layers = currentSet?.layers.orEmpty()
    val rows = LinkedHashMap<String, CrownLayerRuntimeRow>()
    val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    root.addView(buildLayerHeader(context, layers, palette), crownMatchWrap())
    root.addView(
        buildLayerActions(
            context = context,
            controller = controller,
            currentSet = currentSet,
            editingLayerId = editingLayerId,
            isAlive = isAlive,
            onPopupChanged = onPopupChanged,
            onBanner = onBanner,
            onDialogResult = onDialogResult
        ),
        crownMatchWrap(CrownContextPanelUi.dp(context, 6))
    )
    root.addView(View(context), LinearLayout.LayoutParams(1, CrownContextPanelUi.dp(context, 10)))

    val base = buildBaseLayerRow(
        context = context,
        controller = controller,
        baseEditing = editingLayerId.isEmpty(),
        isAlive = isAlive,
        palette = palette,
        accentColor = accentColor,
        onEditingLayerChanged = onEditingLayerChanged,
        onExclusiveSwitch = onExclusiveSwitch
    )
    root.addView(base.row, crownMatchWrap(CrownContextPanelUi.dp(context, 6)))

    if (layers.isEmpty()) {
        val empty = CrownContextPanelUi.text(
            context,
            context.getString(R.string.crown_ctx_panel_empty_hint),
            10.5f,
            palette.textMuted
        )
        empty.setLineSpacing(0f, 1.12f)
        root.addView(empty, crownMatchWrap(CrownContextPanelUi.dp(context, 6)))
    } else {
        for (layer in layers) {
            val built = buildCustomLayerRow(
                context = context,
                controller = controller,
                layer = layer,
                editing = editingLayerId == layer.id,
                isAlive = isAlive,
                palette = palette,
                accentColor = accentColor,
                bindHoldButton = bindHoldButton,
                resolveLayerName = resolveLayerName,
                onEditingLayerChanged = onEditingLayerChanged,
                onToggleLayer = onToggleLayer,
                onExclusiveSwitch = onExclusiveSwitch
            )
            rows[layer.id] = built.runtime
            root.addView(built.row, crownMatchWrap(CrownContextPanelUi.dp(context, 4)))
        }
    }

    return CrownLayerListSectionResult(
        view = root,
        baseExclusiveButton = base.exclusiveButton,
        layerRows = rows
    )
}

private fun buildLayerHeader(
    context: Context,
    layers: List<CrownLayer>,
    palette: CrownContextPanelPalette
): LinearLayout {
    val layerHeader = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    layerHeader.addView(
        CrownContextPanelUi.text(context, context.getString(R.string.crown_ctx_panel_title), 13.5f, palette.textPrimary, true),
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    )
    layerHeader.addView(
        CrownContextPanelUi.text(
            context,
            "${layers.size}/${CrownContexts.MAX_LAYERS}",
            10.5f,
            palette.textMuted
        )
    )
    return layerHeader
}

private fun buildLayerActions(
    context: Context,
    controller: ElementController,
    currentSet: CrownSet?,
    editingLayerId: String,
    isAlive: () -> Boolean,
    onPopupChanged: (Dialog?) -> Unit,
    onBanner: (String, Boolean) -> Unit,
    onDialogResult: (String) -> Unit
): LinearLayout {
    fun dp(value: Int): Int = CrownContextPanelUi.dp(context, value)
    fun editingTarget(): CrownLayer? {
        val liveEditingId = controller.contexts.editingLayerId
        if (liveEditingId.isEmpty()) return null
        return currentSet?.layers?.firstOrNull { it.id == liveEditingId }
    }

    val layerActions = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val addLayer = CrownContextPanelUi.button(
        context,
        context.getString(R.string.crown_ctx_panel_new_layer),
        CrownContextPanelUi.ButtonStyle.OUTLINE,
        context.getString(R.string.crown_ctx_panel_new_layer_desc),
        38,
        11f,
        2
    )
    addLayer.setOnClickListener {
        if (!isAlive()) return@setOnClickListener
        showAddLayerDialog(
            context = context,
            controller = controller,
            currentSet = currentSet,
            isAlive = isAlive,
            onResult = onDialogResult
        )?.let { onPopupChanged(it) }
    }
    val renameLayer = CrownContextPanelUi.button(
        context,
        context.getString(R.string.crown_ctx_panel_rename),
        CrownContextPanelUi.ButtonStyle.NORMAL,
        context.getString(R.string.crown_ctx_panel_rename_desc),
        38,
        11f,
        2
    )
    if (editingLayerId.isEmpty()) renameLayer.alpha = 0.45f
    renameLayer.setOnClickListener {
        if (!isAlive()) return@setOnClickListener
        val target = editingTarget()
        if (target == null) {
            onBanner(context.getString(R.string.crown_ctx_panel_rename_base_blocked), true)
            return@setOnClickListener
        }
        onPopupChanged(
            showRenameLayerDialog(
                context = context,
                controller = controller,
                currentSet = currentSet,
                layer = target,
                isAlive = isAlive,
                onResult = onDialogResult
            )
        )
    }
    val deleteLayer = CrownContextPanelUi.button(
        context,
        context.getString(R.string.crown_ctx_panel_delete),
        CrownContextPanelUi.ButtonStyle.DANGER,
        context.getString(R.string.crown_ctx_panel_delete_desc),
        38,
        11f,
        2
    )
    if (editingLayerId.isEmpty()) deleteLayer.alpha = 0.45f
    deleteLayer.setOnClickListener {
        if (!isAlive()) return@setOnClickListener
        val target = editingTarget()
        if (target == null) {
            onBanner(context.getString(R.string.crown_ctx_panel_delete_base_blocked), true)
            return@setOnClickListener
        }
        onPopupChanged(
            showDeleteLayerDialog(
                context = context,
                controller = controller,
                layer = target,
                isAlive = isAlive,
                onPopupChanged = { onPopupChanged(it) },
                onResult = onDialogResult
            )
        )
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
    return layerActions
}

private fun buildBaseLayerRow(
    context: Context,
    controller: ElementController,
    baseEditing: Boolean,
    isAlive: () -> Boolean,
    palette: CrownContextPanelPalette,
    accentColor: Int,
    onEditingLayerChanged: (String) -> Unit,
    onExclusiveSwitch: (String) -> Unit
): CrownBaseRowBuild {
    fun dp(value: Int): Int = CrownContextPanelUi.dp(context, value)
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
        contentDescription = context.getString(R.string.crown_ctx_panel_edit_base_desc)
        setOnClickListener {
            if (!isAlive()) return@setOnClickListener
            if (controller.contexts.editingLayerId.isNotEmpty()) {
                onEditingLayerChanged("")
            }
        }
    }
    val baseColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    baseColumn.addView(
        CrownContextPanelUi.text(context, context.getString(R.string.crown_ctx_base_layer), 12.5f, palette.textPrimary, true)
    )
    baseColumn.addView(
        CrownContextPanelUi.text(context, context.getString(R.string.crown_ctx_panel_base_subtitle), 10.5f, palette.textSecondary),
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
            CrownContextPanelUi.text(context, context.getString(R.string.crown_ctx_panel_editing_badge), 10f, accentColor, true),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
        )
    }
    val baseExclusive = CrownContextPanelUi.button(
        context,
        context.getString(R.string.crown_ctx_panel_exclusive),
        CrownContextPanelUi.ButtonStyle.NORMAL,
        context.getString(R.string.crown_ctx_panel_exclusive_base_desc),
        34,
        10.5f,
        4
    )
    baseExclusive.setOnClickListener {
        if (!isAlive()) return@setOnClickListener
        onExclusiveSwitch("")
    }
    baseRow.addView(
        baseExclusive,
        LinearLayout.LayoutParams(dp(42), dp(34)).apply { marginStart = dp(4) }
    )
    return CrownBaseRowBuild(baseRow, baseExclusive)
}

private fun buildCustomLayerRow(
    context: Context,
    controller: ElementController,
    layer: CrownLayer,
    editing: Boolean,
    isAlive: () -> Boolean,
    palette: CrownContextPanelPalette,
    accentColor: Int,
    bindHoldButton: (TextView, String) -> Unit,
    resolveLayerName: (String) -> String,
    onEditingLayerChanged: (String) -> Unit,
    onToggleLayer: (String) -> Unit,
    onExclusiveSwitch: (String) -> Unit
): CrownCustomRowBuild {
    fun dp(value: Int): Int = CrownContextPanelUi.dp(context, value)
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
            palette.layerNamePressed,
            null,
            10,
            accentColor
        )
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.crown_ctx_panel_edit_layer_desc_fmt, layer.name)
        setOnClickListener {
            if (!isAlive()) return@setOnClickListener
            if (controller.contexts.editingLayerId != layer.id) {
                onEditingLayerChanged(layer.id)
            }
        }
    }
    val nameLine = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val nameView = CrownContextPanelUi.text(context, layer.name, 12.5f, palette.textPrimary, true)
    nameView.maxLines = 1
    nameView.ellipsize = TextUtils.TruncateAt.END
    nameLine.addView(
        nameView,
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    )
    if (editing) {
        nameLine.addView(
            CrownContextPanelUi.text(context, context.getString(R.string.crown_ctx_panel_editing_badge), 9.5f, accentColor, true),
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
    if (layer.parentLayerId.isNotEmpty()) {
        val inherits = CrownContextPanelUi.text(
            context,
            context.getString(
                R.string.crown_ctx_panel_inherits_fmt,
                resolveLayerName(layer.parentLayerId)
            ),
            10f,
            palette.textSecondary
        )
        inherits.maxLines = 1
        inherits.ellipsize = TextUtils.TruncateAt.END
        nameArea.addView(
            inherits,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        )
    }
    val status = CrownContextPanelUi.text(
        context,
        context.getString(R.string.crown_ctx_panel_state_inactive),
        10.5f,
        palette.textMuted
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
        context.getString(R.string.crown_ctx_panel_hold),
        CrownContextPanelUi.ButtonStyle.NORMAL,
        context.getString(R.string.crown_ctx_panel_hold_desc_fmt, layer.name),
        34,
        10.5f,
        2
    )
    val lockButton = CrownContextPanelUi.button(
        context,
        context.getString(R.string.crown_ctx_panel_toggle),
        CrownContextPanelUi.ButtonStyle.NORMAL,
        context.getString(R.string.crown_ctx_panel_toggle_desc_fmt, layer.name),
        34,
        10.5f,
        2
    )
    val exclusiveButton = CrownContextPanelUi.button(
        context,
        context.getString(R.string.crown_ctx_panel_exclusive),
        CrownContextPanelUi.ButtonStyle.NORMAL,
        context.getString(R.string.crown_ctx_panel_exclusive_layer_desc_fmt, layer.name),
        34,
        10.5f,
        2
    )
    bindHoldButton(holdButton, layer.id)
    lockButton.setOnClickListener {
        if (!isAlive()) return@setOnClickListener
        onToggleLayer(layer.id)
    }
    exclusiveButton.setOnClickListener {
        if (!isAlive()) return@setOnClickListener
        onExclusiveSwitch(layer.id)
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
    return CrownCustomRowBuild(
        row = row,
        runtime = CrownLayerRuntimeRow(status, lockButton, exclusiveButton)
    )
}
