package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.limelight.Game
import com.limelight.R
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.superpage.CrownSectionTextView
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import com.limelight.binding.input.advance_setting.superpage.SuperPagesController
import com.limelight.utils.AppSwitchStyle

/**
 * Assembles the Crown inspector page: header/preview binding, legacy style
 * application, compact reflow, quick/batch style cards, footer promotion,
 * owner-avoiding positioning, inspector tabs installation and auto colors.
 *
 * Pure structural extraction from ElementController (DEVELOPMENT.md §12 phase 2);
 * behavior is intentionally identical to the original ElementController code.
 */
internal class CrownInspectorAssembler(
    private val context: Context,
    private val controllerManager: ControllerManager,
    private val elementController: ElementController,
    private val elementsLayout: FrameLayout,
    private val elementListProvider: () -> List<Element>,
    private val floatingToolbarRefresh: () -> Unit,
    private val openIconPickerFor: (Element) -> Unit,
    private val deleteInspectorElement: (SuperPageLayout) -> Unit
) {

    fun prepareInspectorPage(page: SuperPageLayout, owner: Element?) {
        if (owner != null) {
            page.setTag(R.id.crown_auto_color_owner, owner)
        }
        bindCrownInspectorHeader(page, owner)
        bindCrownInspectorPreview(page, owner)
        applyCrownDetailStyle(page)
        compactCrownInspector(page)
        positionCrownDetailPageAwayFromOwner(page)
        promoteCrownDetailActions(page)
        findCrownDetailScrollView(page)?.let { scroll ->
            val root = scroll.getChildAt(0) as? ViewGroup ?: return@let
            CrownInspectorTabs.install(root, scroll)
        }
        refreshCrownInspectorControls(page)
        normalizeInspectorValueTextColors(page)
        syncLayerOverrideLock(page, owner)
    }

    private fun normalizeInspectorValueTextColors(root: View) {
        if (root is TextView && root !is android.widget.Button && root !is androidx.appcompat.widget.SwitchCompat &&
            root.id != View.NO_ID
        ) {
            val entryName = runCatching { context.resources.getResourceEntryName(root.id) }.getOrNull()
            if (entryName != null && entryName.contains("_value")) {
                root.setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.crown_text_primary))
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                normalizeInspectorValueTextColors(root.getChildAt(i))
            }
        }
    }

    private fun syncLayerOverrideLock(page: SuperPageLayout, owner: Element?) {
        val policy = elementController.layerEditPolicy
        val usesOverride = owner != null && policy.usesLayerBindingOverride(owner)
        syncCrownDetailActionBar(page, owner)
        val root = findCrownDetailScrollView(page)?.getChildAt(0) as? ViewGroup ?: return
        root.findViewWithTag<View>(TAG_LAYER_OVERRIDE_CARD)?.let { existing ->
            (existing.parent as? ViewGroup)?.removeView(existing)
        }
        if (!usesOverride || owner == null) {
            setInspectorPropertyControlsLocked(root, null, false)
            if (owner != null) refreshCrownCombineBadgeRow(page, owner)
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
            tag = TAG_LAYER_OVERRIDE_CARD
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
                    syncLayerOverrideLock(page, owner)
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
        val set = session.model.sets.firstOrNull { it.id == session.setId }
            ?: session.model.sets.firstOrNull()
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
            syncLayerOverrideLock(page, owner)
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
        syncLayerOverrideLock(page, owner)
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
        } catch (_: Exception) {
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
            syncLayerOverrideLock(page, owner)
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
        if (view.tag == TAG_LAYER_OVERRIDE_CARD) return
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
        if (tag == "crown_inspector_header" || tag == CrownInspectorTabsClassifier.TAG_BAR ||
            tag == "crown_inspector_close" || tag == "crown_header_delete" ||
            tag == "crown_inspector_preview") {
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
                    page.pageReturn()
                    floatingToolbarRefresh()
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
        scrollView.tag = CROWN_INSPECTOR_COMPACT_TAG
    }

    private fun setupInspectorL1Tools(page: SuperPageLayout, rootContainer: ViewGroup) {
        val owner = getCrownAutoColorOwner(page) ?: elementController.getSelectedElement() ?: return
        val quickCard = LinearLayout(context).apply {
            tag = "crown_inspector_quick_style"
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
                    opacitySnapshot = elementController.captureSnapshot(owner)
                }

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val before = if (trackingOpacity) null else elementController.captureSnapshot(owner)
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
                    elementController.commitElementChange(owner, before)
                }
            })
        }
        opacityRow.addView(opacityLabel, LinearLayout.LayoutParams(dp(78), ViewGroup.LayoutParams.WRAP_CONTENT))
        opacityRow.addView(opacitySeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        quickCard.addView(opacityRow)
        addCrownThemeRow(quickCard, owner, page)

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
                    val before = elementController.captureSnapshot(owner)
                    owner.setRoundedPreset(preset)
                    owner.updatePage()
                    owner.save()
                    elementController.commitElementChange(owner, before)
                }
                radiusRow.addView(chip, LinearLayout.LayoutParams(dp(52), dp(30)).apply { marginStart = dp(4) })
            }
            quickCard.addView(radiusRow)
        }

        addCrownCombineBadgeRow(quickCard, owner, page)

        if (owner.supportsCrownIcon()) {
            val iconButton = createCrownTextActionButton(
                context.getString(R.string.crown_ctx_icon) + "…", false
            ) {
                elementController.setSelectedElement(owner)
                openIconPickerFor(owner)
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

    private fun addCrownThemeRow(quickCard: LinearLayout, owner: Element, page: SuperPageLayout) {
        if (owner.elementType !in Element.ELEMENT_TYPE_DIGITAL_COMMON_BUTTON..Element.ELEMENT_TYPE_GROUP_BUTTON) {
            return
        }
        if (quickCard.findViewWithTag<View>(TAG_CROWN_THEME_ROW) != null) return

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = TAG_CROWN_THEME_ROW
            setPadding(0, dp(4), 0, dp(4))
        }
        val label = TextView(context).apply {
            text = context.getString(R.string.crown_theme_section)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(context.resources.getColor(R.color.crown_text_secondary))
        }
        row.addView(label, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })

        val scroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            tag = TAG_CROWN_THEME_SCROLL
        }
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (theme in CrownMaterialTheme.values()) {
            val chip = TextView(context).apply {
                text = context.getString(theme.labelRes)
                tag = TAG_CROWN_THEME_CHIP_PREFIX + theme.id
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(4), dp(8), dp(4))
                minimumHeight = dp(30)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    elementController.setSelectedElement(owner)
                    elementController.applyMaterialThemeToSelected(theme)
                    refreshCrownInspectorControls(page)
                }
            }
            chipRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(30)
            ).apply { marginEnd = dp(4) })
        }
        scroller.addView(chipRow, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        row.addView(scroller, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        quickCard.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun addCrownCombineBadgeRow(quickCard: LinearLayout, owner: Element, page: SuperPageLayout) {
        if (owner.elementType != Element.ELEMENT_TYPE_DIGITAL_COMBINE_BUTTON) return
        if (quickCard.findViewWithTag<View>(TAG_CROWN_COMBINE_BADGE_ROW) != null) return

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = TAG_CROWN_COMBINE_BADGE_ROW
            setPadding(0, dp(2), 0, dp(2))
        }
        val badgeLabel = context.getString(R.string.crown_show_combine_badge)
        val label = TextView(context).apply {
            text = badgeLabel
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(context.resources.getColor(R.color.crown_text_primary))
        }
        val toggle = SwitchCompat(context).apply {
            tag = TAG_CROWN_COMBINE_BADGE_SWITCH
            contentDescription = badgeLabel
            AppSwitchStyle.apply(this)
            minimumWidth = dp(56)
            minimumHeight = dp(40)
        }
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(toggle)
        quickCard.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) })
        refreshCrownCombineBadgeRow(page, owner)
    }

    private fun refreshCrownInspectorControls(page: SuperPageLayout) {
        val owner = getCrownAutoColorOwner(page) ?: elementController.getSelectedElement() ?: return
        refreshCrownThemeRow(page, owner)
        refreshCrownCombineBadgeRow(page, owner)
        page.findViewById<View>(R.id.crown_inspector_preview_view)?.invalidate()
    }

    private fun refreshCrownThemeRow(page: SuperPageLayout, owner: Element) {
        if (page.findViewWithTag<View>(TAG_CROWN_THEME_ROW) == null) return
        val activeId = owner.crownMaterialPresetId()
        for (theme in CrownMaterialTheme.values()) {
            val chip = page.findViewWithTag<TextView>(TAG_CROWN_THEME_CHIP_PREFIX + theme.id) ?: continue
            val selected = activeId == theme.id
            chip.isSelected = selected
            chip.setBackgroundResource(
                if (selected) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
            chip.setTextColor(context.resources.getColor(
                if (selected) R.color.ui_shell_accent else R.color.crown_text_primary
            ))
        }
    }

    private fun refreshCrownCombineBadgeRow(page: SuperPageLayout, owner: Element) {
        val toggle = page.findViewWithTag<SwitchCompat>(TAG_CROWN_COMBINE_BADGE_SWITCH) ?: return
        val plainText = owner.crownMaterialPresetId() == CrownMaterialTheme.PLAIN_TEXT.id
        toggle.setOnCheckedChangeListener(null)
        toggle.isEnabled = !plainText
        toggle.alpha = if (plainText) 0.45f else 1f
        toggle.isChecked = if (plainText) false else owner.showCombineBadge()
        toggle.setOnCheckedChangeListener { _, isChecked ->
            val currentPlainText = owner.crownMaterialPresetId() == CrownMaterialTheme.PLAIN_TEXT.id
            if (!currentPlainText && owner.showCombineBadge() != isChecked) {
                val before = elementController.captureSnapshot(owner)
                owner.setShowCombineBadge(isChecked)
                elementController.commitElementChange(owner, before)
            }
            refreshCrownInspectorControls(page)
        }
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
            val owner = getCrownAutoColorOwner(page) ?: elementController.getSelectedElement() ?: return@createCrownTextActionButton
            elementController.applyStyleToAll(owner, sameTypeOnly = true)
        }
        val allBtn = createCrownTextActionButton(
            context.getString(R.string.crown_inspector_apply_all),
            false
        ) {
            val owner = getCrownAutoColorOwner(page) ?: elementController.getSelectedElement() ?: return@createCrownTextActionButton
            elementController.applyStyleToAll(owner, sameTypeOnly = false)
        }
        row.addView(sameTypeBtn, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
        row.addView(allBtn, LinearLayout.LayoutParams(0, dp(38), 1f))
        val card = LinearLayout(context).apply {
            tag = "crown_inspector_batch_style"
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
        val isGroupOwner = autoColorOwner is GroupButton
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
            ) { applyCrownAutoColors(autoColorOwner, page) }.apply {
                tag = TAG_ACTION_AUTO_COLOR
            }
            actionBar.addView(autoColorButton, createCrownIconActionParams())
        }

        val copyOwner = autoColorOwner ?: elementController.getSelectedElement()
        if (copyButton != null && copyOwner != null) {
            val copyAction = createCrownTextActionButton(
                copyButton.text ?: context.getString(R.string.crown_ctx_copy), false
            ) {
                elementController.duplicateElement(copyOwner)
                page.pageReturn()
            }.apply {
                tag = TAG_ACTION_COPY
            }
            actionBar.addView(copyAction, LinearLayout.LayoutParams(
                0, dp(42), 1f))
            actionBar.addView(View(context), LinearLayout.LayoutParams(dp(8), 1))
            copyButton.setVisibility(View.GONE)
            hideActionRowIfNeeded(copyButton)
        }

        if (deleteButton != null) {
            val hideInLayer = copyOwner != null &&
                elementController.layerEditPolicy.deleteAction(copyOwner) == CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER
            val originalDeleteLabel: CharSequence = when {
                isGroupOwner -> context.getString(R.string.crown_inspector_delete_group_only)
                else -> deleteButton.text ?: context.getString(R.string.crown_ctx_delete)
            }
            val deleteLabel = if (hideInLayer) context.getString(R.string.crown_ctx_hide_in_layer) else originalDeleteLabel
            val deleteAction = createCrownTextActionButton(deleteLabel, false) {
                deleteInspectorElement(page)
            }.apply {
                tag = TAG_ACTION_DELETE
                setTag(TAG_ACTION_ORIGINAL_LABEL, originalDeleteLabel)
            }
            (deleteAction.getChildAt(0) as? TextView)?.setTextColor(
                context.resources.getColor(R.color.app_action_sheet_danger)
            )
            actionBar.addView(deleteAction, LinearLayout.LayoutParams(
                0, dp(42), 1f))
            actionBar.addView(View(context), LinearLayout.LayoutParams(dp(8), 1))
            if (!isGroupOwner) {
                deleteButton.setVisibility(View.GONE)
                hideActionRowIfNeeded(deleteButton)
            }
        }

        val doneAction = createCrownTextActionButton(
            context.getString(R.string.crown_edit_done), true
        ) {
            page.pageReturn()
            floatingToolbarRefresh()
        }
        actionBar.addView(doneAction, LinearLayout.LayoutParams(0, dp(42), 1.2f))

        page.addView(actionBar, actionBarParams)
        val root = findCrownDetailScrollView(page)?.getChildAt(0) as? ViewGroup
        if (root != null) {
            hideEmptySectionCards(root, emptySet())
        }
    }

    private fun syncCrownDetailActionBar(page: SuperPageLayout, owner: Element?) {
        val actionBar = page.findViewWithTag<View>(CROWN_DETAIL_ACTION_BAR_TAG) as? ViewGroup ?: return
        val policy = elementController.layerEditPolicy
        val lockAppearance = owner != null && !policy.canEditAppearance(owner)
        val lockDuplicate = owner != null && !policy.canDuplicate(owner)
        val hideInLayer = owner != null &&
            policy.deleteAction(owner) == CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER
        actionBar.findViewWithTag<View>(TAG_ACTION_AUTO_COLOR)?.let { button ->
            button.visibility = if (lockAppearance) View.GONE else View.VISIBLE
            button.isEnabled = !lockAppearance
            button.alpha = if (lockAppearance) 0.45f else 1f
        }
        actionBar.findViewWithTag<View>(TAG_ACTION_COPY)?.let { action ->
            action.visibility = if (lockDuplicate) View.GONE else View.VISIBLE
            action.isEnabled = !lockDuplicate
            action.alpha = if (lockDuplicate) 0.45f else 1f
        }
        actionBar.findViewWithTag<View>(TAG_ACTION_DELETE)?.let { action ->
            val labelView = (action as? ViewGroup)?.getChildAt(0) as? TextView ?: return@let
            val originalLabel = action.getTag(TAG_ACTION_ORIGINAL_LABEL) as? CharSequence
                ?: context.getString(R.string.crown_ctx_delete)
            labelView.text = if (hideInLayer) context.getString(R.string.crown_ctx_hide_in_layer) else originalLabel
            labelView.setTextColor(ContextCompat.getColor(context, R.color.app_action_sheet_danger))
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
        val owner = getCrownAutoColorOwner(page) ?: elementController.getSelectedElement()
        val deleteDescription: CharSequence = if (owner != null &&
            elementController.layerEditPolicy.deleteAction(owner) == CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER
        ) {
            context.getString(R.string.crown_ctx_hide_in_layer)
        } else if (originalDelete.contentDescription != null) {
            originalDelete.contentDescription
        } else {
            originalDelete.text
        }
        val deleteButton = createCrownIconActionButton(
            R.drawable.phc_action_trash,
            deleteDescription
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

    fun applyCrownAutoColors(element: Element?, page: SuperPageLayout) {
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

    fun applyCrownAutoColorsToAll() {
        if (context !is Game) {
            Toast.makeText(context, R.string.crown_auto_color_no_frame, Toast.LENGTH_SHORT).show()
            return
        }

        CrownScreenColorSampler.sample(context as Game, object : CrownScreenColorSampler.Callback {
            override fun onPalette(palette: CrownAutoColorPalette) {
                var appliedCount = 0
                for (element in elementListProvider()) {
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
        } else if (view is TextView && view !is CrownSectionTextView && !isNightMode()) {
            val c = view.currentTextColor
            if (Color.red(c) >= 210 && Color.green(c) >= 210 && Color.blue(c) >= 210) {
                val targetColor = if (view.alpha < 0.9f || view.textSize <= dp(13)) {
                    R.color.crown_text_secondary
                } else {
                    R.color.crown_text_primary
                }
                view.setTextColor(ContextCompat.getColor(context, targetColor))
            }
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

    companion object {
        private const val CROWN_DETAIL_ACTION_BAR_TAG = "crown_detail_action_bar"
        private const val CROWN_INSPECTOR_COMPACT_TAG = "crown_inspector_compact"
        private const val TAG_CROWN_THEME_ROW = "crown_inspector_theme_row"
        private const val TAG_CROWN_THEME_SCROLL = "crown_inspector_theme_scroll"
        private const val TAG_CROWN_THEME_CHIP_PREFIX = "crown_inspector_theme_chip_"
        private const val TAG_CROWN_COMBINE_BADGE_ROW = "crown_inspector_combine_badge_row"
        private const val TAG_CROWN_COMBINE_BADGE_SWITCH = "crown_inspector_combine_badge_switch"
        private const val TAG_LAYER_OVERRIDE_CARD = "crown_inspector_layer_override"
        private const val TAG_ACTION_AUTO_COLOR = "crown_action_auto_color"
        private const val TAG_ACTION_COPY = "crown_action_copy"
        private const val TAG_ACTION_DELETE = "crown_action_delete"
        private val TAG_LAYER_LOCK_PREV_STATE: Int = R.id.crown_auto_color_owner
        private val TAG_ACTION_ORIGINAL_LABEL: Int = R.id.crown_inspector_preview_view
    }
}
