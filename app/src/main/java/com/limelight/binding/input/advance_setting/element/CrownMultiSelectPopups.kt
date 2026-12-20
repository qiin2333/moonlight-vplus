package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.limelight.R
import kotlin.math.roundToInt

/**
 * Multi-select toolbar and its alignment / size / appearance / quick-fill popups,
 * extracted from [CrownFloatingToolbarController] without behavior changes.
 */
internal class CrownMultiSelectPopups(
    private val context: Context,
    private val elementController: ElementController,
    private val overlayRoot: FrameLayout,
    private val onFocusPopover: (ViewGroup, View?) -> Unit,
    private val onClearPopoverFocus: () -> View?,
    private val onRestorePopoverFocus: (View?) -> Unit,
    private val onToggleNudge: (View?) -> Unit,
    private val createTextChip: (String, () -> Unit) -> TextView,
    @Suppress("unused")
    private val createIconTextChip: (Int, String, Boolean, () -> Unit) -> LinearLayout,
    private val chipMarginParams: () -> LinearLayout.LayoutParams
) {
    private var built = false
    private var scroller: HorizontalScrollView? = null
    private var countChip: TextView? = null
    private lateinit var multiMoveChip: TextView

    private lateinit var multiOpacitySeek: SeekBar
    private lateinit var multiOpacityLabel: TextView
    private lateinit var multiAlignPopup: LinearLayout
    private lateinit var multiSizePopup: LinearLayout
    private lateinit var multiAppearancePopup: LinearLayout
    private lateinit var multiFillPopup: LinearLayout

    val multiSelectScroller: HorizontalScrollView
        get() = scroller ?: error("CrownMultiSelectPopups.build() has not been called")
    val multiCountChip: TextView
        get() = countChip ?: error("CrownMultiSelectPopups.build() has not been called")
    val isBuilt: Boolean
        get() = built

    fun build() {
        if (built) return
        built = true

        val count = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(color(R.color.ui_shell_accent))
            setBackgroundResource(R.drawable.crown_chip_selected_bg)
            setPadding(dp(9), dp(5), dp(9), dp(5))
        }
        countChip = count

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.crown_multi_bar_bg)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            elevation = dp(10).toFloat()
            minimumHeight = dp(40)
        }
        bar.addView(count, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(5) })
        bar.addView(createTextChip(context.getString(R.string.crown_multi_layout_row)) {
            elementController.layoutMultiSelectionAsRow()
        }, chipMarginParams())
        bar.addView(createTextChip(context.getString(R.string.crown_multi_layout_col)) {
            elementController.layoutMultiSelectionAsColumn()
        }, chipMarginParams())
        bar.addView(createTextChip(context.getString(R.string.crown_multi_layout_grid)) {
            elementController.layoutMultiSelectionAsGrid()
        }, chipMarginParams())

        multiAlignPopup = createMultiPopup()
        multiSizePopup = createMultiPopup()
        multiAppearancePopup = createMultiPopup()
        multiFillPopup = createMultiPopup()

        bar.addView(createTextChip(context.getString(R.string.crown_multi_popup_align) + " ▴") {
            toggleMultiPopup(multiAlignPopup, bar.findFocus())
        }, chipMarginParams())
        multiMoveChip = createTextChip(context.getString(R.string.crown_ctx_nudge)) {
            onToggleNudge(bar.findFocus())
        }
        bar.addView(multiMoveChip, chipMarginParams())
        bar.addView(createTextChip(context.getString(R.string.crown_multi_popup_size) + " ▴") {
            toggleMultiPopup(multiSizePopup, bar.findFocus())
        }, chipMarginParams())
        bar.addView(createTextChip(context.getString(R.string.crown_multi_popup_appearance) + " ▴") {
            toggleMultiPopup(multiAppearancePopup, bar.findFocus())
        }, chipMarginParams())
        bar.addView(createTextChip(context.getString(R.string.crown_multi_fill_short) + " ▴") {
            toggleMultiPopup(multiFillPopup, bar.findFocus())
        }, chipMarginParams())
        bar.addView(createTextChip(context.getString(R.string.crown_multi_copy)) {
            elementController.duplicateMultiSelection()
        }, chipMarginParams())
        bar.addView(createTextChip(context.getString(R.string.crown_multi_delete)) {
            elementController.deleteMultiSelection()
        }, chipMarginParams())
        bar.addView(createTextChip(context.getString(R.string.crown_multi_exit)) {
            hideAll()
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
        ).apply {
            bottomMargin = dp(4)
            marginStart = dp(8)
            marginEnd = dp(8)
        }
        val builtScroller = HorizontalScrollView(context).apply {
            visibility = View.GONE
            isHorizontalScrollBarEnabled = false
            addView(bar)
        }
        scroller = builtScroller
        overlayRoot.addView(builtScroller, barParams)

        val popupParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(56) }
        overlayRoot.addView(multiAlignPopup, popupParams)
        overlayRoot.addView(multiSizePopup, FrameLayout.LayoutParams(popupParams))
        overlayRoot.addView(multiAppearancePopup, FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(56) })
        overlayRoot.addView(multiFillPopup, FrameLayout.LayoutParams(dp(180), ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(56) })
    }

    fun isAnyVisible(): Boolean {
        if (!built) return false
        return multiAlignPopup.visibility == View.VISIBLE ||
            multiSizePopup.visibility == View.VISIBLE ||
            multiAppearancePopup.visibility == View.VISIBLE ||
            multiFillPopup.visibility == View.VISIBLE
    }

    fun setMoveActive(active: Boolean) {
        if (!built || !::multiMoveChip.isInitialized) return
        multiMoveChip.setBackgroundResource(
            if (active) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
        )
    }

    fun hideAll() {
        if (!built || !isAnyVisible()) return
        val restore = onClearPopoverFocus()
        multiAlignPopup.visibility = View.GONE
        multiSizePopup.visibility = View.GONE
        multiAppearancePopup.visibility = View.GONE
        multiFillPopup.visibility = View.GONE
        onRestorePopoverFocus(restore)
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

    private fun toggleMultiPopup(target: LinearLayout, opener: View?) {
        val show = target.visibility != View.VISIBLE
        if (show) {
            // Close any open multi popup before opening the requested one.
            hideAll()
            if (target === multiAppearancePopup) {
                val percent = elementController.multiSelectionOpacityPercent()
                multiOpacitySeek.progress = (percent - 10).coerceIn(0, multiOpacitySeek.max)
                multiOpacityLabel.text = context.getString(R.string.crown_popover_opacity) + ": $percent%"
            }
            target.visibility = View.VISIBLE
            onFocusPopover(target, opener)
        } else {
            hideAll()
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
            hideAll(); elementController.alignMultiSelectionLeft()
        }
        val top = createTextChip(context.getString(R.string.crown_multi_align_top)) {
            hideAll(); elementController.alignMultiSelectionTop()
        }
        val centerH = createTextChip(context.getString(R.string.crown_multi_center_h)) {
            hideAll(); elementController.alignMultiSelectionCenterH()
        }
        val centerV = createTextChip(context.getString(R.string.crown_multi_center_v)) {
            hideAll(); elementController.alignMultiSelectionCenterV()
        }
        val right = createTextChip(context.getString(R.string.crown_multi_align_right)) {
            hideAll(); elementController.alignMultiSelectionRight()
        }
        val bottom = createTextChip(context.getString(R.string.crown_multi_align_bottom)) {
            hideAll(); elementController.alignMultiSelectionBottom()
        }
        val distH = createTextChip(context.getString(R.string.crown_multi_distribute_h)) {
            hideAll(); elementController.distributeMultiSelectionHorizontally()
        }
        val distV = createTextChip(context.getString(R.string.crown_multi_distribute_v)) {
            hideAll(); elementController.distributeMultiSelectionVertically()
        }
        addPopupRow(multiAlignPopup, listOf(left, top, centerH, centerV))
        addPopupRow(multiAlignPopup, listOf(right, bottom, distH, distV))
    }

    private fun buildSizePopup() {
        val sameSize = createTextChip(context.getString(R.string.crown_multi_same_size)) {
            hideAll(); elementController.unifyMultiSelectionSize()
        }
        val mirror = createTextChip(context.getString(R.string.crown_multi_mirror)) {
            hideAll(); elementController.mirrorMultiSelectionHorizontally()
        }
        val shrink = createTextChip(context.getString(R.string.crown_multi_scale_down)) {
            hideAll(); elementController.scaleMultiSelectionBy(0.90f)
        }
        val grow = createTextChip(context.getString(R.string.crown_multi_scale_up)) {
            hideAll(); elementController.scaleMultiSelectionBy(1.10f)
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
                    val immediate = opacityBefore == null
                    val before = if (immediate) elementController.beginMultiBatch() else null
                    val percent = (progress + 10).coerceIn(10, 100)
                    elementController.previewMultiSelectionOpacity(percent)
                    multiOpacityLabel.text = context.getString(R.string.crown_popover_opacity) + ": $percent%"
                    if (immediate) elementController.commitMultiBatch(before)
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
            hideAll()
            elementController.applyAnchorStyleToMultiSelection()
        }, chipMarginParams())
        for (theme in CrownMaterialTheme.values()) {
            materialRow.addView(createTextChip(context.getString(theme.labelRes)) {
                hideAll()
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
                hideAll()
                elementController.applyQuickFillToSelection(entries)
            })
        }
    }

    private fun color(resId: Int): Int {
        return context.resources.getColor(resId)
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).roundToInt()
    }
}
