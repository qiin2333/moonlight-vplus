package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.limelight.R

internal fun crownBuildHiddenControlsCard(
    context: Context,
    elements: List<Element>,
    model: CrownContexts,
    session: CrownContextSession,
    elementLabel: (Element) -> String,
    onRestore: (Long, String) -> Unit
): LinearLayout? {
    fun dp(value: Int): Int = CrownContextPanelUi.dp(context, value)
    val palette = CrownContextPanelUi.palette(context)
    val layerId = session.editingLayerId
    if (layerId.isEmpty()) return null
    val hiddenElements = elements.filter { element ->
        val id = element.elementId ?: return@filter false
        model.isInheritedInLayer(id, session.setId, layerId) &&
            !model.resolveVisibility(id, session.setId, listOf(layerId))
    }
    if (hiddenElements.isEmpty()) return null

    val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(11), dp(10), dp(11), dp(10))
        background = CrownContextPanelUi.rounded(
            context,
            palette.cardBg,
            palette.border,
            12
        )
    }
    card.addView(
        CrownContextPanelUi.text(
            context,
            context.getString(R.string.crown_ctx_panel_hidden_header),
            11.5f,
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
    for (item in hiddenElements) {
        val itemId = item.elementId ?: continue
        val label = elementLabel(item)
        val chip = CrownContextPanelUi.button(
            context,
            label,
            CrownContextPanelUi.ButtonStyle.NORMAL,
            context.getString(R.string.crown_ctx_panel_restore_desc_fmt, label),
            34,
            10.5f,
            10
        )
        chip.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) }
        chip.setOnClickListener {
            onRestore(itemId, layerId)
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
    card.addView(
        scroll,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) }
    )
    return card
}
