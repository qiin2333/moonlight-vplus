package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.limelight.R
import kotlin.math.roundToInt

/**
 * Compact Size / Aspect / Corner / Opacity popover, extracted from
 * [CrownFloatingToolbarController] without behavior changes.
 */
internal class CrownSizePopover(
    private val context: Context,
    private val elementController: ElementController,
    private val createTextChip: (String, () -> Unit) -> TextView,
    private val topBarHeight: () -> Int,
    private val onDismissPopovers: () -> Unit,
    private val onRefresh: () -> Unit,
    private val onRepositionContextualBar: () -> Unit,
    private val onFocusPopover: (ViewGroup, View?) -> Unit,
    private val onUpdateTopBarStates: () -> Unit
) {
    private data class ElementEdit(
        val element: Element,
        val before: ContentValues?,
        val width: Int = element.getElementWidth(),
        val height: Int = element.getElementHeight()
    )

    private var overlayRoot: FrameLayout? = null
    private lateinit var popover: LinearLayout
    private lateinit var sizeValueLabel: TextView
    private lateinit var sizeSeekBar: SeekBar
    private lateinit var aspectLockBtn: TextView
    private lateinit var cornerRow: LinearLayout
    private lateinit var opacityValueLabel: TextView
    private lateinit var opacitySeekBar: SeekBar
    private var sizePopoverVisible = false
    private var popoverElement: Element? = null
    private var updatingSliderProgrammatically = false

    val isVisible: Boolean
        get() = sizePopoverVisible

    fun attachTo(overlayRoot: FrameLayout) {
        if (::popover.isInitialized) return
        this.overlayRoot = overlayRoot
        build(overlayRoot)
    }

    fun toggle(selected: Element, opener: View?, contextualBar: View) {
        val show = !sizePopoverVisible
        onDismissPopovers()
        if (show) {
            sizePopoverVisible = true
            popoverElement = selected
            updatingSliderProgrammatically = true
            val w = selected.getElementWidth()
            val h = selected.getElementHeight()
            sizeSeekBar.max = (selected.getSliderWidthLimit(w, h) - 40).coerceAtLeast(0)
            sizeValueLabel.text = "${context.getString(R.string.crown_popover_size)}: $w×$h"
            sizeSeekBar.progress = (w - 40).coerceIn(0, sizeSeekBar.max)
            aspectLockBtn.setBackgroundResource(
                if (selected.isAspectRatioLocked()) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
            cornerRow.visibility = if (selected.getCrownStyle()?.radius != null) View.VISIBLE else View.GONE
            val opacity = selected.getOverallOpacityPercent() ?: 85
            opacityValueLabel.text = "${context.getString(R.string.crown_popover_opacity)}: $opacity%"
            opacitySeekBar.progress = (opacity - 10).coerceIn(0, opacitySeekBar.max)
            updatingSliderProgrammatically = false

            popover.visibility = View.VISIBLE
            contextualBar.visibility = View.GONE
            onFocusPopover(popover, opener)
            overlayRoot?.post { reposition() }
        }
        onUpdateTopBarStates()
    }

    fun hide(): Boolean {
        popoverElement = null
        if (!sizePopoverVisible) return false
        sizePopoverVisible = false
        popover.visibility = View.GONE
        return true
    }

    fun isBoundTo(element: Element?): Boolean = sizePopoverVisible && popoverElement === element

    fun reposition() {
        val selected = elementController.getSelectedElement() ?: return
        val host = overlayRoot ?: return
        val hostW = host.width
        val hostH = host.height
        if (hostW <= 0 || hostH <= 0) return

        popover.measure(
            View.MeasureSpec.makeMeasureSpec(dp(264), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(hostH, View.MeasureSpec.AT_MOST)
        )
        val popW = popover.measuredWidth
        val popH = popover.measuredHeight
        val topSafe = topBarHeight().coerceAtLeast(dp(44)) + dp(14)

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

        val lp = popover.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = left
        lp.topMargin = top
        popover.layoutParams = lp
    }

    private fun capturePopoverEdit(): ElementEdit? = popoverElement?.let {
        ElementEdit(it, elementController.captureSnapshot(it))
    }

    private fun savePopoverEdit(edit: ElementEdit) {
        if (edit.element !== popoverElement) return
        edit.element.save()
        edit.element.persistCrownLayoutExtras()
        elementController.commitElementChange(edit.element, edit.before)
    }

    private fun build(overlayRoot: FrameLayout) {
        popover = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(12).toFloat()
            visibility = View.GONE
            isClickable = true
        }
        popover.addView(createTextChip(context.getString(R.string.crown_back)) {
            onDismissPopovers()
            onRefresh()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        buildSizeControls()
        buildCornerRow()
        buildOpacityControls()

        val params = FrameLayout.LayoutParams(
            dp(264),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        )
        overlayRoot.addView(popover, params)
    }

    private fun buildSizeControls() {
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
            val before = elementController.captureSnapshot(selected)
            val next = !selected.isAspectRatioLocked()
            selected.setAspectRatioLocked(next)
            elementController.commitElementChange(selected, before)
            val w = selected.getElementWidth()
            val h = selected.getElementHeight()
            updatingSliderProgrammatically = true
            sizeSeekBar.max = (selected.getSliderWidthLimit(w, h) - 40).coerceAtLeast(0)
            sizeSeekBar.progress = (w - 40).coerceIn(0, sizeSeekBar.max)
            updatingSliderProgrammatically = false
            aspectLockBtn.setBackgroundResource(
                if (next) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
        }
        sizeHeader.addView(sizeValueLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sizeHeader.addView(aspectLockBtn)
        popover.addView(sizeHeader)

        sizeSeekBar = SeekBar(context).apply {
            max = 360
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var tracking: ElementEdit? = null

                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    tracking = capturePopoverEdit()
                }

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingSliderProgrammatically) return
                    val edit = tracking ?: capturePopoverEdit() ?: return
                    val selected = edit.element
                    if (selected !== popoverElement) return
                    selected.resizeFromWidth(progress + 40, edit.width, edit.height)
                    sizeValueLabel.text = "${context.getString(R.string.crown_popover_size)}: ${selected.getElementWidth()}×${selected.getElementHeight()}"
                    onRepositionContextualBar()
                    if (tracking == null) savePopoverEdit(edit)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    val edit = tracking
                    tracking = null
                    edit?.let(::savePopoverEdit)
                }
            })
        }
        popover.addView(sizeSeekBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4); bottomMargin = dp(8) })
    }

    private fun buildCornerRow() {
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
                onUpdateTopBarStates()
            }
            cornerRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) })
        }
        popover.addView(cornerRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
    }

    private fun buildOpacityControls() {
        opacityValueLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.crown_text_primary))
            setTypeface(typeface, Typeface.BOLD)
        }
        popover.addView(opacityValueLabel)

        opacitySeekBar = SeekBar(context).apply {
            max = 90
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var tracking: ElementEdit? = null
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    tracking = capturePopoverEdit()
                }

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser || updatingSliderProgrammatically) return
                    val edit = tracking ?: capturePopoverEdit() ?: return
                    val selected = edit.element
                    if (selected !== popoverElement) return
                    val percent = (progress + 10).coerceIn(10, 100)
                    selected.setOverallOpacityPercent(percent)
                    opacityValueLabel.text = "${context.getString(R.string.crown_popover_opacity)}: $percent%"
                    if (tracking == null) savePopoverEdit(edit)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    val edit = tracking
                    tracking = null
                    edit?.let(::savePopoverEdit)
                }
            })
        }
        popover.addView(opacitySeekBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
    }

    private fun color(resId: Int): Int {
        return ContextCompat.getColor(context, resId)
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).roundToInt()
    }
}
