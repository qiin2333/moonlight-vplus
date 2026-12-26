package com.limelight.binding.input.advance_setting.element

import android.graphics.Canvas
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.limelight.R
import com.limelight.utils.AppSwitchStyle
import kotlin.math.roundToInt

/**
 * Material theme and icon picker popovers, extracted from
 * [CrownFloatingToolbarController] without behavior changes.
 */
internal class CrownAppearancePopovers(
    private val overlayRoot: FrameLayout,
    private val elementController: ElementController,
    private val createTextChip: (String, () -> Unit) -> TextView,
    private val createIconTextChip: (Int, String, Boolean, () -> Unit) -> LinearLayout,
    private val onDismissPopovers: () -> Unit,
    private val onRefresh: () -> Unit
) {
    private val context = overlayRoot.context

    private lateinit var themePopoverScroll: ScrollView
    private val themeChipMap = LinkedHashMap<CrownMaterialTheme, TextView>()
    private lateinit var idleFadeSwitch: SwitchCompat
    private lateinit var safeAreaSwitch: SwitchCompat
    private lateinit var upgradeClassicChip: TextView

    private lateinit var iconPopover: LinearLayout
    private val iconModeChips = LinkedHashMap<Int, TextView>()

    val themeRoot: ViewGroup
        get() = themePopoverScroll
    val iconRoot: ViewGroup
        get() = iconPopover

    fun build() {
        buildTheme()
        buildIcon()
    }

    private fun buildTheme() {
        val themePopover = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(12).toFloat()
            isClickable = true
        }

        val header = TextView(context).apply {
            text = context.getString(R.string.crown_theme_section)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
        }
        themePopover.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        // Let the last row use the available width for longer preset names.
        val themes = CrownMaterialTheme.values()
        val columns = 3
        for (rowStart in themes.indices step columns) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (idx in rowStart until minOf(rowStart + columns, themes.size)) {
                val theme = themes[idx]
                val chip = createTextChip(context.getString(theme.labelRes)) {
                    elementController.applyMaterialThemeToAll(theme)
                    syncTheme()
                }.apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                themeChipMap[theme] = chip
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(2)
                    marginEnd = dp(2)
                }
                row.addView(chip, lp)
            }
            themePopover.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }

        // Screen auto-color button
        val autoColorBtn = createIconTextChip(
            R.drawable.phc_action_auto_color,
            context.getString(R.string.crown_auto_color_all_action),
            false
        ) {
            onDismissPopovers()
            elementController.applyCrownAutoColorsToAllFromToolbar()
        }
        themePopover.addView(autoColorBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        upgradeClassicChip = createTextChip(context.getString(R.string.crown_theme_upgrade_classic)) {
            onDismissPopovers()
            elementController.upgradeClassicElements()
        }
        themePopover.addView(upgradeClassicChip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        // Idle fade toggle row
        idleFadeSwitch = SwitchCompat(context).apply {
            AppSwitchStyle.apply(this)
            setOnCheckedChangeListener { _, isChecked ->
                elementController.setIdleFadeEnabled(isChecked)
            }
        }
        themePopover.addView(
            createToggleRow(context.getString(R.string.crown_idle_fade_switch), idleFadeSwitch),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(4) }
        )

        // Safe area toggle row
        safeAreaSwitch = SwitchCompat(context).apply {
            AppSwitchStyle.apply(this)
            setOnCheckedChangeListener { _, isChecked ->
                elementController.setSafeAreaEnabled(isChecked)
            }
        }
        themePopover.addView(
            createToggleRow(context.getString(R.string.crown_safe_area_switch), safeAreaSwitch),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        themePopoverScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            addView(themePopover)
        }
        val availableHeight = context.resources.displayMetrics.heightPixels - dp(90)
        val popoverHeight = maxOf(dp(200), minOf(availableHeight, dp(380)))
        val params = FrameLayout.LayoutParams(
            dp(268),
            popoverHeight,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(62)
        }
        overlayRoot.addView(themePopoverScroll, params)
    }

    private fun buildIcon() {
        iconPopover = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.crown_floating_bar_bg)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(12).toFloat()
            visibility = View.GONE
            isClickable = true
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(createTextChip(context.getString(R.string.crown_back)) {
            onDismissPopovers()
            onRefresh()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })
        headerRow.addView(TextView(context).apply {
            text = context.getString(R.string.crown_icon_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
        })
        iconPopover.addView(headerRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val modes = listOf(
            Element.CROWN_CONTENT_MODE_TEXT to R.string.crown_content_mode_text,
            Element.CROWN_CONTENT_MODE_ICON to R.string.crown_content_mode_icon,
            Element.CROWN_CONTENT_MODE_ICON_TEXT to R.string.crown_content_mode_icon_text
        )
        for ((mode, labelRes) in modes) {
            val chip = createTextChip(context.getString(labelRes)) {
                val selected = editSelectedElement { it.setCrownContentMode(mode) } ?: return@createTextChip
                syncIcon(selected)
            }
            iconModeChips[mode] = chip
            modeRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(4) })
        }
        iconPopover.addView(modeRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (rowIcons in CrownSurfaceRenderer.ALL_ICONS.chunked(6)) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (icon in rowIcons) {
                row.addView(IconChipView(icon), LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                    marginEnd = dp(4)
                    bottomMargin = dp(4)
                })
            }
            grid.addView(row)
        }
        val scroller = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(grid)
        }
        iconPopover.addView(scroller, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(152)
        ))

        val params = FrameLayout.LayoutParams(
            dp(300),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        )
        overlayRoot.addView(iconPopover, params)
    }

    fun syncTheme() {
        val activeTheme = elementController.materialTheme
        for ((theme, chip) in themeChipMap) {
            chip.setBackgroundResource(
                if (theme == activeTheme) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
        }
        idleFadeSwitch.setOnCheckedChangeListener(null)
        idleFadeSwitch.isChecked = CrownMaterialTheme.isIdleFadeEnabled(context)
        idleFadeSwitch.setOnCheckedChangeListener { _, isChecked ->
            elementController.setIdleFadeEnabled(isChecked)
        }
        safeAreaSwitch.setOnCheckedChangeListener(null)
        safeAreaSwitch.isChecked = CrownMaterialTheme.isSafeAreaEnabled(context)
        safeAreaSwitch.setOnCheckedChangeListener { _, isChecked ->
            elementController.setSafeAreaEnabled(isChecked)
        }
        upgradeClassicChip.visibility = if (elementController.hasClassicElements()) View.VISIBLE else View.GONE
    }

    fun syncIcon(element: Element) {
        val mode = element.crownContentMode()
        for ((chipMode, chip) in iconModeChips) {
            val active = chipMode == mode ||
                (mode == Element.CROWN_CONTENT_MODE_AUTO && chipMode == Element.CROWN_CONTENT_MODE_ICON_TEXT)
            chip.setBackgroundResource(
                if (active) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
        }
    }

    private fun editSelectedElement(edit: (Element) -> Unit): Element? {
        val selected = elementController.getSelectedElement() ?: return null
        val before = elementController.captureSnapshot(selected)
        edit(selected)
        elementController.commitElementChange(selected, before)
        return elementController.getSelectedElement()
    }

    private fun createToggleRow(label: String, toggle: SwitchCompat): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener { toggle.isChecked = !toggle.isChecked }
            val tv = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(color(R.color.crown_text_primary))
            }
            toggle.minimumWidth = dp(56)
            toggle.minimumHeight = dp(40)
            addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(toggle)
        }
    }

    private inner class IconChipView(private val icon: String) : View(context) {
        init {
            setBackgroundResource(R.drawable.crown_chip_bg)
            contentDescription = icon.replace('_', ' ')
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val selected = editSelectedElement { selected ->
                    selected.setCrownIcon(icon)
                    if (selected.crownContentMode() == Element.CROWN_CONTENT_MODE_AUTO) {
                        selected.setCrownContentMode(Element.CROWN_CONTENT_MODE_ICON_TEXT)
                    }
                } ?: return@setOnClickListener
                syncIcon(selected)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val density = resources.displayMetrics.density
            elementController.surfaceRenderer.drawIcon(
                canvas, icon, width / 2f, height / 2f,
                minOf(width, height).toFloat(), density, color(R.color.crown_text_primary)
            )
        }
    }

    private fun color(resId: Int): Int {
        return context.resources.getColor(resId)
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).roundToInt()
    }
}
