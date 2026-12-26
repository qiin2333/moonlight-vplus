package com.limelight.binding.input.advance_setting.element

import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.limelight.R

private fun crownBuildParentPicker(
    context: Context,
    options: List<Pair<String, String>>,
    initialParentId: String
): Pair<View, () -> String> {
    fun dp(value: Int): Int = CrownContextPanelUi.dp(context, value)
    fun accent(): Int = CrownContextPanelUi.accent(context)
    val palette = CrownContextPanelUi.palette(context)
    var selectedId = initialParentId
    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    root.addView(
        CrownContextPanelUi.text(
            context,
            context.getString(R.string.crown_ctx_dialog_parent_label),
            10.5f,
            palette.textSecondary,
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
    val buttons = ArrayList<Pair<String, TextView>>()
    fun applySelection(button: TextView, selected: Boolean) {
        button.isSelected = selected
        button.background = if (selected) {
            CrownContextPanelUi.stateful(
                context,
                CrownContextPanelUi.accentSoft(context),
                CrownContextPanelUi.withAlpha(accent(), 0x58),
                CrownContextPanelUi.accentBorder(context),
                11,
                accent()
            )
        } else {
            CrownContextPanelUi.stateful(
                context,
                palette.cardBgAlt,
                palette.cardPressed,
                palette.border,
                11,
                null
            )
        }
    }
    for ((id, label) in options) {
        val button = CrownContextPanelUi.button(
            context,
            label,
            if (id == selectedId) {
                CrownContextPanelUi.ButtonStyle.OUTLINE
            } else {
                CrownContextPanelUi.ButtonStyle.NORMAL
            },
            context.getString(R.string.crown_ctx_dialog_parent_desc_fmt, label),
            34,
            10.5f,
            10
        )
        button.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) }
        applySelection(button, id == selectedId)
        button.setOnClickListener {
            selectedId = id
            for ((buttonId, optionButton) in buttons) {
                applySelection(optionButton, buttonId == selectedId)
            }
        }
        buttons.add(id to button)
        row.addView(button)
    }
    scroll.addView(
        row,
        FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )
    root.addView(
        scroll,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) }
    )
    return root to { selectedId }
}

internal fun showAddLayerDialog(
    context: Context,
    controller: ElementController,
    currentSet: CrownSet?,
    isAlive: () -> Boolean,
    onResult: (String) -> Unit
): Dialog? {
    if (currentSet == null) return null
    val options = ArrayList<Pair<String, String>>()
    options.add("" to context.getString(R.string.crown_ctx_base_layer))
    for (layer in currentSet.layers) options.add(layer.id to layer.name)
    val (pickerView, selectedParentId) = crownBuildParentPicker(context, options, "")
    return CrownContextPanelUi.showInputDialog(
        context = context,
        title = context.getString(R.string.crown_ctx_dialog_new_title),
        message = context.getString(R.string.crown_ctx_dialog_new_msg),
        hint = context.getString(R.string.crown_ctx_dialog_name_hint),
        initial = "",
        maxLength = 16,
        confirmLabel = context.getString(R.string.crown_ctx_dialog_create),
        extraView = pickerView
    ) { raw ->
        if (!isAlive()) return@showInputDialog context.getString(R.string.crown_ctx_err_panel_closed)
        val session = controller.contexts
        val setId = session.setId
        val model = session.model
        val set = session.currentSet
            ?: return@showInputDialog context.getString(R.string.crown_ctx_err_set_missing)
        val beforeIds = set.layers.map { it.id }.toSet()
        val next = try {
            model.addLayer(setId, raw, selectedParentId())
        } catch (error: IllegalArgumentException) {
            return@showInputDialog formatContextError(context, error)
        }
        val created = next.primarySet
            ?.layers?.firstOrNull { it.id !in beforeIds }
        if (!session.save(next, setId)) return@showInputDialog context.getString(R.string.crown_ctx_err_save_edit_mode)
        if (created != null) session.setEditingLayer(created.id)
        onResult(context.getString(R.string.crown_ctx_banner_created_fmt, raw.trim()))
        null
    }
}

internal fun showRenameLayerDialog(
    context: Context,
    controller: ElementController,
    currentSet: CrownSet?,
    layer: CrownLayer,
    isAlive: () -> Boolean,
    onResult: (String) -> Unit
): Dialog {
    val setIdSnapshot = controller.contexts.setId
    val modelSnapshot = controller.contexts.model
    val options = ArrayList<Pair<String, String>>()
    options.add("" to context.getString(R.string.crown_ctx_base_layer))
    for (candidate in currentSet?.layers.orEmpty()) {
        if (layer.id in modelSnapshot.ancestryChain(setIdSnapshot, candidate.id)) continue
        options.add(candidate.id to candidate.name)
    }
    val (pickerView, selectedParentId) = crownBuildParentPicker(context, options, layer.parentLayerId)
    return CrownContextPanelUi.showInputDialog(
        context = context,
        title = context.getString(R.string.crown_ctx_dialog_rename_title),
        message = context.getString(R.string.crown_ctx_dialog_rename_msg),
        hint = context.getString(R.string.crown_ctx_dialog_name_hint),
        initial = layer.name,
        maxLength = 16,
        confirmLabel = context.getString(R.string.crown_ctx_dialog_save),
        extraView = pickerView
    ) { raw ->
        if (!isAlive()) return@showInputDialog context.getString(R.string.crown_ctx_err_panel_closed)
        val session = controller.contexts
        val setId = session.setId
        val model = session.model
        val next = try {
            var updated = model
            if (raw.trim() != layer.name) {
                updated = updated.renameLayer(setId, layer.id, raw)
            }
            val parentId = selectedParentId()
            if (parentId != layer.parentLayerId) {
                updated = updated.setLayerParent(setId, layer.id, parentId)
            }
            updated
        } catch (error: IllegalArgumentException) {
            return@showInputDialog formatContextError(context, error)
        }
        if (!session.save(next, setId)) return@showInputDialog context.getString(R.string.crown_ctx_err_save_edit_mode)
        val renamed = next.primarySet
            ?.layers?.firstOrNull { it.id == layer.id }?.name ?: raw.trim()
        onResult(context.getString(R.string.crown_ctx_banner_renamed_fmt, renamed))
        null
    }
}

internal fun showDeleteLayerDialog(
    context: Context,
    controller: ElementController,
    layer: CrownLayer,
    isAlive: () -> Boolean,
    onPopupChanged: (Dialog) -> Unit,
    onResult: (String) -> Unit
): Dialog {
    return CrownContextPanelUi.showConfirmDialog(
        context = context,
        title = context.getString(R.string.crown_ctx_dialog_delete_title),
        message = context.getString(R.string.crown_ctx_dialog_delete_msg_fmt, layer.name),
        confirmLabel = context.getString(R.string.crown_ctx_dialog_delete_confirm),
        danger = true
    ) {
        if (!isAlive()) return@showConfirmDialog
        val deleted = controller.deleteActionLayer(layer.id)
        if (!deleted) {
            onPopupChanged(
                CrownContextPanelUi.showMessageDialog(
                    context,
                    context.getString(R.string.crown_ctx_err_delete_failed),
                    context.getString(R.string.crown_ctx_err_delete_edit_mode)
                )
            )
            return@showConfirmDialog
        }
        onResult(context.getString(R.string.crown_ctx_banner_deleted_fmt, layer.name))
    }
}
