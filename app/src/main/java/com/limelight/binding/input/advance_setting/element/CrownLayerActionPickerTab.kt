package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.limelight.R
import com.limelight.binding.input.advance_setting.element.CrownUnifiedActionPickerData.Tab
import kotlin.math.roundToInt

/**
 * §28.1 Module A: owns the key-layer picker tab state and its view construction.
 */
internal class CrownLayerActionPickerTab(
    private val context: Context,
    initialTag: String?,
    private val availableTabs: List<Tab>,
    private val keyLayers: List<Pair<String, String>>,
    private val resolveKeyLabel: (String) -> String,
    private val submitSelection: (tag: String, label: String) -> Unit,
    private val onRefreshContent: () -> Unit,
    private val onAttachPickingStarted: (Tab) -> Unit,
    private val onAttachPickingExited: () -> Unit
) {
    private val density = context.resources.displayMetrics.density

    private var layerModePrefix: String = when {
        initialTag?.trim()?.startsWith("@toggle:") == true -> "@toggle:"
        initialTag?.trim()?.startsWith("@switch:") == true -> "@switch:"
        else -> "@hold:"
    }
    private val initialLayerAction = initialTag?.trim()?.let { CrownContexts.parseLayerAction(it) }
    private var selectedLayerId: String? = initialLayerAction?.layerId
    private var attachedKeyTag: String? = initialLayerAction?.keyTag
    private var attachedKeyLabel: String? = initialLayerAction?.keyTag?.let { resolveKeyLabel(it) }
    private var pickingAttachedKey: Boolean = false

    val isPickingAttachedKey: Boolean
        get() = pickingAttachedKey

    fun buildAttachBanner(): LinearLayout {
        val attachBanner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setBackgroundResource(R.drawable.crown_picker_row_normal_bg)
            setPadding(dp(10), dp(4), dp(6), dp(4))
            minimumHeight = dp(38)
        }
        attachBanner.addView(
            TextView(context).apply {
                text = context.getString(R.string.crown_ctx_layer_attach_picking_hint)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(color(R.color.crown_text_secondary))
                includeFontPadding = false
                maxLines = 2
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        attachBanner.addView(
            TextView(context).apply {
                tag = "crown_layer_attach_back"
                text = context.getString(R.string.crown_ctx_layer_attach_back)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(R.color.crown_text_primary))
                setBackgroundResource(R.drawable.crown_picker_segment_bg)
                minimumHeight = dp(30)
                setPadding(dp(10), 0, dp(10), 0)
                isSingleLine = true
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (exitAttachPicking()) onAttachPickingExited()
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply {
                marginStart = dp(8)
            }
        )
        return attachBanner
    }

    fun buildLayerPage(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(
            buildModeRow(),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val layerVerb = when (layerModePrefix) {
            "@hold:" -> context.getString(R.string.crown_ctx_action_hold)
            "@toggle:" -> context.getString(R.string.crown_ctx_action_toggle)
            "@switch:" -> context.getString(R.string.crown_ctx_action_switch_verb)
            else -> context.getString(R.string.crown_ctx_layer_kind)
        }
        val validSelectedLayerId: String? = selectedLayerId?.takeIf { candidate ->
            if (candidate.isEmpty()) layerModePrefix == "@switch:"
            else keyLayers.any { it.first == candidate }
        }
        root.addView(
            buildAttachRow(validSelectedLayerId, layerVerb),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        )
        root.addView(
            buildLayerList(validSelectedLayerId, layerVerb),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return root
    }

    private fun buildModeRow(): LinearLayout {
        val modes = listOf(
            "@hold:" to context.getString(R.string.crown_ctx_action_hold),
            "@toggle:" to context.getString(R.string.crown_ctx_action_toggle),
            "@switch:" to context.getString(R.string.crown_ctx_action_switch_exclusive)
        )
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modes.forEachIndexed { index, (prefix, label) ->
            val active = prefix == layerModePrefix
            val chip = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(typeface, Typeface.BOLD)
                setBackgroundResource(R.drawable.crown_picker_segment_bg)
                setTextColor(color(if (active) R.color.ui_shell_accent else R.color.crown_text_secondary))
                isSelected = active
                minimumHeight = dp(34)
                setPadding(dp(4), 0, dp(4), 0)
                isSingleLine = true
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (layerModePrefix != prefix) {
                        layerModePrefix = prefix
                        onRefreshContent()
                    }
                }
            }
            modeRow.addView(
                chip,
                LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                    if (index < modes.lastIndex) marginEnd = dp(4)
                }
            )
        }
        return modeRow
    }

    private fun callbackLabelFor(rowLayerId: String, layerVerb: String): String {
        if (rowLayerId.isEmpty()) {
            return context.getString(R.string.crown_ctx_action_switch_base_label)
        }
        val name = keyLayers.firstOrNull { it.first == rowLayerId }?.second ?: rowLayerId
        return context.getString(R.string.crown_ctx_action_layer_label_fmt, layerVerb, name)
    }

    private fun commitLayerAction(rowLayerId: String, baseCallbackLabel: String) {
        val keyTag = attachedKeyTag
        val finalTag = CrownContexts.encodeLayerAction(layerModePrefix, rowLayerId, keyTag)
        val finalLabel = if (keyTag != null) {
            "$baseCallbackLabel + ${attachedKeyLabel ?: keyTag}"
        } else {
            baseCallbackLabel
        }
        submitSelection(finalTag, finalLabel)
    }

    private fun buildAttachRow(validSelectedLayerId: String?, layerVerb: String): LinearLayout {
        val attachRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(38)
            setPadding(dp(10), dp(4), dp(6), dp(4))
            setBackgroundResource(
                if (attachedKeyTag != null) R.drawable.crown_picker_row_selected_bg
                else R.drawable.crown_picker_row_normal_bg
            )
        }
        attachRow.addView(
            TextView(context).apply {
                text = if (attachedKeyTag == null) {
                    context.getString(R.string.crown_ctx_layer_attach_none)
                } else {
                    context.getString(
                        R.string.crown_ctx_layer_attach_fmt,
                        attachedKeyLabel ?: attachedKeyTag.orEmpty()
                    )
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(color(R.color.crown_text_primary))
                includeFontPadding = false
                isSingleLine = true
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        addAttachButton(
            attachRow,
            context.getString(
                if (attachedKeyTag == null) R.string.crown_ctx_layer_attach_pick
                else R.string.crown_ctx_layer_attach_change
            ),
            "crown_layer_attach_pick"
        ) {
            val target = beginAttachPicking()
            if (target != null) onAttachPickingStarted(target)
        }
        if (attachedKeyTag != null) {
            addAttachButton(
                attachRow,
                context.getString(R.string.crown_ctx_layer_attach_clear),
                "crown_layer_attach_clear"
            ) {
                attachedKeyTag = null
                attachedKeyLabel = null
                onRefreshContent()
            }
        }
        if (validSelectedLayerId != null) {
            addAttachButton(
                attachRow,
                context.getString(R.string.crown_ctx_dialog_save),
                "crown_layer_confirm",
                primary = true
            ) {
                commitLayerAction(validSelectedLayerId, callbackLabelFor(validSelectedLayerId, layerVerb))
            }
        }
        return attachRow
    }

    private fun addAttachButton(
        attachRow: LinearLayout,
        text: String,
        tag: String,
        primary: Boolean = false,
        onClick: () -> Unit
    ) {
        attachRow.addView(
            TextView(context).apply {
                this.tag = tag
                this.text = text
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(
                    color(if (primary) R.color.crown_on_accent else R.color.crown_text_primary)
                )
                setBackgroundResource(
                    if (primary) R.drawable.crown_picker_primary_button_bg
                    else R.drawable.crown_picker_segment_bg
                )
                minimumHeight = dp(30)
                setPadding(dp(8), 0, dp(8), 0)
                isSingleLine = true
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply {
                marginStart = dp(6)
            }
        )
    }

    private fun buildLayerList(validSelectedLayerId: String?, layerVerb: String): LinearLayout {
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (layerModePrefix == "@switch:") {
            list.addView(
                buildLayerRow(
                    context.getString(R.string.crown_ctx_action_switch_base_row),
                    context.getString(R.string.crown_ctx_action_switch_base_label),
                    "",
                    validSelectedLayerId == ""
                ),
                layerRowParams()
            )
        }
        for ((id, name) in keyLayers) {
            list.addView(
                buildLayerRow(
                    name,
                    context.getString(R.string.crown_ctx_action_layer_label_fmt, layerVerb, name),
                    id,
                    validSelectedLayerId == id
                ),
                layerRowParams()
            )
        }
        return list
    }

    private fun buildLayerRow(
        label: String,
        baseCallbackLabel: String,
        rowLayerId: String,
        selected: Boolean
    ): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER_VERTICAL
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(color(if (selected) R.color.ui_shell_accent else R.color.crown_text_primary))
        setBackgroundResource(
            if (selected) R.drawable.crown_picker_row_selected_bg
            else R.drawable.crown_picker_row_normal_bg
        )
        isSelected = selected
        minimumHeight = dp(42)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        isSingleLine = true
        isClickable = true
        isFocusable = true
        setOnClickListener {
            selectedLayerId = rowLayerId
            commitLayerAction(rowLayerId, baseCallbackLabel)
        }
    }

    private fun layerRowParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) }

    fun beginAttachPicking(): Tab? {
        val target = listOf(Tab.KEYBOARD, Tab.MOUSE, Tab.GAMEPAD, Tab.MACRO)
            .firstOrNull { it in availableTabs } ?: return null
        pickingAttachedKey = true
        return target
    }

    fun exitAttachPicking(): Boolean {
        if (!pickingAttachedKey) return false
        pickingAttachedKey = false
        return true
    }

    fun handleAttachedKeyPick(tag: String, label: String): Boolean {
        if (!pickingAttachedKey) return false
        if (!CrownContexts.supports(tag) || tag == "null" || tag.startsWith("@")) {
            Toast.makeText(
                context,
                R.string.crown_ctx_err_unsupported_action_generic,
                Toast.LENGTH_SHORT
            ).show()
            return true
        }
        attachedKeyTag = tag
        attachedKeyLabel = label.takeIf { it.isNotBlank() } ?: resolveKeyLabel(tag)
        pickingAttachedKey = false
        onAttachPickingExited()
        return true
    }

    fun activeSelectedTag(fallback: String?): String? =
        if (pickingAttachedKey) attachedKeyTag else fallback

    fun macroInitialTag(fallback: String?): String? =
        if (pickingAttachedKey) {
            attachedKeyTag?.takeIf { it.startsWith(CrownBindingActions.MACRO_PREFIX) }
        } else {
            fallback
        }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun color(resId: Int): Int = ContextCompat.getColor(context, resId)
}
