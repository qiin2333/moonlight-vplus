package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout

/**
 * Renders the inspector card for per-layer key-binding overrides and locks the
 * remaining inspector property controls when the editing layer forbids edits.
 *
 * Pure structural extraction from CrownInspectorAssembler (DEVELOPMENT.md §28.4 module C);
 * behavior, tags, strings, styles and callback timing are intentionally identical.
 */
internal class CrownInspectorLayerOverrideCard(
    private val context: Context,
    private val elementController: ElementController,
    private val isNightMode: () -> Boolean,
    private val dp: (Int) -> Int,
    private val refreshCombineBadge: (SuperPageLayout, Element) -> Unit,
    private val syncDetailActionBar: (SuperPageLayout, Element?) -> Unit
) {

    fun sync(page: SuperPageLayout, owner: Element?) {
        val policy = elementController.layerEditPolicy
        val usesOverride = owner != null && policy.usesLayerBindingOverride(owner)
        syncDetailActionBar(page, owner)
        val root = CrownInspectorViews.findDetailScrollView(page)?.getChildAt(0) as? ViewGroup ?: return
        root.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_LAYER_OVERRIDE_CARD)?.let { existing ->
            (existing.parent as? ViewGroup)?.removeView(existing)
        }
        if (!usesOverride) {
            setInspectorPropertyControlsLocked(root, null, false)
            if (owner != null) refreshCombineBadge(page, owner)
            return
        }
        val card = buildLayerOverrideCard(page, owner)
        root.addView(card, 0, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
        val lockProperties = !policy.canEditGeometry(owner) || !policy.canEditAppearance(owner)
        setInspectorPropertyControlsLocked(root, card, lockProperties)
    }

    private fun buildLayerOverrideCard(page: SuperPageLayout, owner: Element): LinearLayout {
        val layerName = currentEditingLayerName()
        val textPrimary = ContextCompat.getColor(context, R.color.crown_text_primary)
        val textSecondary = ContextCompat.getColor(context, R.color.crown_text_secondary)
        val accentColor = ContextCompat.getColor(context, R.color.ui_shell_accent)
        val card = LinearLayout(context).apply {
            tag = CrownInspectorTabsClassifier.TAG_LAYER_OVERRIDE_CARD
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(
                if (isNightMode()) R.drawable.crown_inspector_card_bg else R.drawable.crown_config_section_bg
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        card.addView(CrownContextPanelUi.text(
            context, context.getString(R.string.crown_ctx_inspector_title), 13f, textPrimary, true
        ))
        card.addView(
            CrownContextPanelUi.text(
                context, context.getString(R.string.crown_ctx_inspector_current_layer_fmt, layerName), 11.5f, accentColor, true
            ),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        )
        card.addView(
            CrownContextPanelUi.text(
                context,
                context.getString(R.string.crown_ctx_inspector_inherited_hint),
                11.5f,
                textSecondary
            ).apply { setLineSpacing(0f, 1.15f) },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        )

        val slots = contextSlots(owner)
        val multiSlot = slots.size > 1
        for ((slot, slotLabel) in slots) {
            val stateText = layerOverrideStateText(owner, slot)
            card.addView(
                CrownContextPanelUi.text(
                    context,
                    if (multiSlot) "$slotLabel：$stateText" else stateText,
                    11.5f,
                    textPrimary,
                    true
                ),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            )
            val actions = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val keyButton = createLayerOverrideActionButton(
                context.getString(R.string.crown_ctx_action_rebind),
                if (multiSlot) context.getString(R.string.crown_ctx_action_rebind_slot_fmt, slotLabel) else context.getString(R.string.crown_ctx_action_rebind),
                LayerOverrideButtonStyle.NORMAL
            ) {
                elementController.openQuickKeyPicker(owner, slot) {
                    sync(page, owner)
                }
            }
            val labelButton = createLayerOverrideActionButton(
                context.getString(R.string.crown_ctx_action_edit_label),
                if (multiSlot) context.getString(R.string.crown_ctx_action_edit_label_slot_fmt, slotLabel) else context.getString(R.string.crown_ctx_action_edit_label),
                LayerOverrideButtonStyle.NORMAL
            ) {
                promptLayerOverrideLabel(page, owner, slot)
            }
            val disableButton = createLayerOverrideActionButton(
                context.getString(R.string.crown_ctx_action_disable),
                if (multiSlot) context.getString(R.string.crown_ctx_action_disable_slot_fmt, slotLabel) else context.getString(R.string.crown_ctx_action_disable),
                LayerOverrideButtonStyle.DANGER
            ) {
                saveLayerOverride(page, owner, slot, CrownOverride("null", context.getString(R.string.crown_ctx_action_disable)), context.getString(R.string.crown_ctx_toast_disabled_in_layer))
            }
            val inheritButton = createLayerOverrideActionButton(
                context.getString(R.string.crown_ctx_action_restore_inherit),
                if (multiSlot) context.getString(R.string.crown_ctx_action_restore_inherit_slot_fmt, slotLabel) else context.getString(R.string.crown_ctx_action_restore_inherit),
                LayerOverrideButtonStyle.SECONDARY
            ) {
                saveLayerOverride(page, owner, slot, null, context.getString(R.string.crown_ctx_toast_restored_inherit))
            }
            actions.addView(keyButton, layerOverrideActionParams())
            actions.addView(labelButton, layerOverrideActionParams())
            actions.addView(disableButton, layerOverrideActionParams())
            actions.addView(inheritButton, layerOverrideActionParams())
            card.addView(
                actions,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            )
        }
        return card
    }

    private enum class LayerOverrideButtonStyle { NORMAL, DANGER, SECONDARY }

    private fun createLayerOverrideActionButton(
        label: String,
        description: String,
        style: LayerOverrideButtonStyle,
        onClick: () -> Unit
    ): TextView {
        val textPrimary = ContextCompat.getColor(context, R.color.crown_text_primary)
        val textSecondary = ContextCompat.getColor(context, R.color.crown_text_secondary)
        val danger = ContextCompat.getColor(context, R.color.app_action_sheet_danger)
        return TextView(context).apply {
            text = label
            contentDescription = description
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(when (style) {
                LayerOverrideButtonStyle.NORMAL -> textPrimary
                LayerOverrideButtonStyle.DANGER -> danger
                LayerOverrideButtonStyle.SECONDARY -> textSecondary
            })
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minimumHeight = dp(34)
            setPadding(dp(4), 0, dp(4), 0)
            isClickable = true
            isFocusable = true
            if (style == LayerOverrideButtonStyle.DANGER) {
                background = CrownContextPanelUi.stateful(
                    context,
                    ContextCompat.getColor(context, R.color.app_action_sheet_danger_soft),
                    CrownContextPanelUi.withAlpha(danger, 0x44),
                    ContextCompat.getColor(context, R.color.app_action_sheet_danger_border),
                    10,
                    danger
                )
            } else {
                setBackgroundResource(R.drawable.crown_chip_bg)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun layerOverrideActionParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, dp(34), 1f).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }

    private fun currentEditingLayerName(): String {
        val session = elementController.contexts
        val layerId = session.editingLayerId
        val set = session.currentSet
        return set?.layers?.firstOrNull { it.id == layerId }?.name ?: layerId
    }

    private fun layerOverrideStateText(owner: Element, slot: String): String {
        val session = elementController.contexts
        val elementId = owner.elementId
        val layerOverride = elementId?.let {
            session.model.get(it, session.setId, session.editingLayerId, slot)
        }
        val effective = session.resolveForEditingLayer(owner, slot)
        return when {
            layerOverride == null -> {
                val inheritedLabel = effective?.let { elementController.contextOverrideLabel(it) }
                if (inheritedLabel.isNullOrBlank()) {
                    context.getString(R.string.crown_ctx_status_inherit)
                } else {
                    context.getString(R.string.crown_ctx_status_inherit_fmt, inheritedLabel)
                }
            }
            layerOverride.tag == "null" -> context.getString(R.string.crown_ctx_status_disabled)
            else -> context.getString(R.string.crown_ctx_status_overridden_fmt, elementController.contextOverrideLabel(layerOverride))
        }
    }

    private fun saveLayerOverride(
        page: SuperPageLayout,
        owner: Element,
        slot: String,
        value: CrownOverride?,
        successText: String
    ) {
        val session = elementController.contexts
        val elementId = owner.elementId ?: return
        if (slot !in contextSlots(owner)) {
            Toast.makeText(context, context.getString(R.string.crown_ctx_toast_slot_changed), Toast.LENGTH_SHORT).show()
            return
        }
        if (!elementController.layerEditPolicy.usesLayerBindingOverride(owner)) {
            sync(page, owner)
            return
        }
        val layerId = session.editingLayerId
        if (layerId.isEmpty()) return
        if (value != null && value.tag != "null" && !CrownContexts.supports(value.tag)) {
            Toast.makeText(context, context.getString(R.string.crown_ctx_err_unsupported_action, value.label.ifBlank { value.tag }), Toast.LENGTH_SHORT).show()
            return
        }
        val next = try {
            session.model.bind(elementId, session.setId, layerId, slot, value)
        } catch (error: IllegalArgumentException) {
            Toast.makeText(context, formatContextError(context, error), Toast.LENGTH_SHORT).show()
            return
        }
        if (!session.save(next)) {
            Toast.makeText(context, context.getString(R.string.crown_ctx_toast_edit_mode_only), Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(context, successText, Toast.LENGTH_SHORT).show()
        sync(page, owner)
    }

    private fun promptLayerOverrideLabel(page: SuperPageLayout, owner: Element, slot: String) {
        val session = elementController.contexts
        val elementId = owner.elementId ?: return
        val setId = session.setId
        val layerId = session.editingLayerId
        if (layerId.isEmpty() || slot !in contextSlots(owner)) return
        val existing = session.model.get(elementId, setId, layerId, slot)
        val effective = session.resolveForEditingLayer(owner, slot)
        val original = try {
            session.originals()[elementId]?.get(slot)
        } catch (error: Exception) {
            LimeLog.warning(
                "CrownInspectorLayerOverrideCard: originals() failed for element=$elementId slot=$slot: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            null
        } ?: if (slot == Element.COLUMN_STRING_ELEMENT_VALUE) {
            owner.getPrimaryKeyValue()?.takeIf { it.isNotBlank() }?.let { value ->
                CrownOverride(value, runCatching { elementController.contextKeyName(value) }.getOrDefault(value))
            }
        } else {
            null
        }
        val fallback = existing ?: effective ?: original
        val tag = fallback?.tag?.takeIf { it.isNotBlank() }
        if (tag == null || !CrownContexts.supports(tag)) {
            Toast.makeText(context, context.getString(R.string.crown_ctx_toast_bind_before_label), Toast.LENGTH_SHORT).show()
            return
        }
        val initial = existing?.label?.trim()?.takeIf { it.isNotEmpty() && it != tag }
            ?: fallback?.let { elementController.contextOverrideLabel(it) }
            ?: tag
        CrownContextPanelUi.showInputDialog(
            context = context,
            title = context.getString(R.string.crown_ctx_dialog_edit_label_title),
            message = context.getString(R.string.crown_ctx_dialog_edit_label_msg),
            hint = context.getString(R.string.crown_ctx_dialog_edit_label_hint),
            initial = initial,
            maxLength = 24,
            confirmLabel = context.getString(R.string.crown_ctx_dialog_save)
        ) { raw ->
            val liveOwner = elementController.elements.firstOrNull { it.elementId == elementId }
                ?: return@showInputDialog context.getString(R.string.crown_ctx_err_control_missing)
            val liveSession = elementController.contexts
            if (liveSession.setId != setId || liveSession.editingLayerId != layerId) {
                return@showInputDialog context.getString(R.string.crown_ctx_err_layer_switched)
            }
            if (!elementController.layerEditPolicy.usesLayerBindingOverride(liveOwner) || slot !in contextSlots(liveOwner)) {
                return@showInputDialog context.getString(R.string.crown_ctx_toast_slot_changed)
            }
            val liveExisting = liveSession.model.get(elementId, setId, layerId, slot)
            val liveEffective = liveSession.resolveForEditingLayer(liveOwner, slot)
            val liveTag = liveExisting?.tag ?: liveEffective?.tag ?: tag
            if (!CrownContexts.supports(liveTag)) return@showInputDialog context.getString(R.string.crown_ctx_err_unsupported_action_generic)
            val trimmed = raw.trim()
            if (trimmed.any { it.isISOControl() }) return@showInputDialog context.getString(R.string.crown_ctx_err_label_control_chars)
            val nextLabel = trimmed.ifEmpty {
                runCatching { elementController.contextKeyName(liveTag) }
                    .getOrDefault(liveTag).ifBlank { liveTag }
            }
            val next = try {
                liveSession.model.bind(elementId, setId, layerId, slot, CrownOverride(liveTag, nextLabel))
            } catch (error: IllegalArgumentException) {
                return@showInputDialog formatContextError(context, error)
            }
            if (!liveSession.save(next)) {
                return@showInputDialog context.getString(R.string.crown_ctx_toast_edit_mode_only)
            }
            Toast.makeText(context, context.getString(R.string.crown_ctx_toast_label_updated_fmt, nextLabel), Toast.LENGTH_SHORT).show()
            sync(page, owner)
            null
        }
    }

    private fun setInspectorPropertyControlsLocked(root: ViewGroup, card: View?, locked: Boolean) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (card != null && child === card) continue
            updateInspectorPropertyControlState(child, card, locked)
        }
    }

    private fun updateInspectorPropertyControlState(view: View, card: View?, locked: Boolean) {
        if (card != null && view === card) return
        if (view.tag == CrownInspectorTabsClassifier.TAG_LAYER_OVERRIDE_CARD) return
        if (isSharedInspectorChrome(view)) return
        if (isInspectorPropertyControl(view)) {
            if (locked) {
                if (view.getTag(TAG_LAYER_LOCK_PREV_STATE) == null) {
                    view.setTag(TAG_LAYER_LOCK_PREV_STATE, Pair(view.isEnabled, view.alpha))
                }
                view.isEnabled = false
                view.alpha = 0.45f
            } else {
                val previous = view.getTag(TAG_LAYER_LOCK_PREV_STATE)
                if (previous is Pair<*, *>) {
                    view.isEnabled = previous.first as? Boolean ?: true
                    view.alpha = previous.second as? Float ?: 1f
                    view.setTag(TAG_LAYER_LOCK_PREV_STATE, null)
                }
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                updateInspectorPropertyControlState(view.getChildAt(i), card, locked)
            }
        }
    }

    private fun isSharedInspectorChrome(view: View): Boolean {
        val tag = view.tag
        if (tag == CrownInspectorTabsClassifier.TAG_HEADER ||
            tag == CrownInspectorTabsClassifier.TAG_BAR ||
            tag == CrownInspectorTabsClassifier.TAG_CLOSE ||
            tag == CrownInspectorTabsClassifier.TAG_HEADER_DELETE ||
            tag == CrownInspectorTabsClassifier.TAG_PREVIEW) {
            return true
        }
        if (view.id == R.id.crown_inspector_preview_view) return true
        return false
    }

    private fun isInspectorPropertyControl(view: View): Boolean {
        if (view is EditText || view is SeekBar || view is SwitchCompat || view is Button ||
            view is RadioButton || view is ImageButton || view is NumberSeekbar) {
            return true
        }
        return view.isClickable
    }

    companion object {
        private val TAG_LAYER_LOCK_PREV_STATE: Int = R.id.crown_layer_lock_prev_state
    }
}
