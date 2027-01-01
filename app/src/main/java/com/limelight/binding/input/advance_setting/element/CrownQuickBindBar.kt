package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.limelight.R
import kotlin.math.roundToInt

/**
 * Compact bottom quick-bind bar for continuous tap-to-bind mode.
 *
 * Public surface expected by the workbench integration:
 *   val view: LinearLayout
 *   fun position(host: FrameLayout, selected: Element?)
 *
 * `view` is added to the overlay with WRAP_CONTENT and positioned with
 * translation so margin-based measure bounds never shrink the available width
 * (which could otherwise feed back into pagination / measure). Width-driven
 * pagination is idempotent and guarded so a measure pass cannot loop.
 */
internal class CrownQuickBindBar(
    private val context: Context,
    private val onBind: (String, String) -> Unit,
    private val onAll: () -> Unit,
    private val onExit: () -> Unit
) {
    private val density = context.resources.displayMetrics.density
    private val keyGapPx = dp(4)
    private val maxContentWidthPx = dp(384)

    /*
     * Deliberately use translation instead of FrameLayout margins for placement:
     * margins take part in a WRAP_CONTENT child's measure specification, so a
     * left offset would reduce the measured max width and could re-paginate
     * forever. Translation keeps the measure spec stable at the full host width.
     */
    private val barRoot = QuickBindBarLayout(context)

    val view: LinearLayout
        get() = barRoot

    private var activeGroup = QuickBindGroup.KEYBOARD
    private var currentPage = 0
    private var pages: List<IntRange> = emptyList()
    private var pageContentWidth = -1
    private var syncing = false
    private var currentBackgroundRes = 0

    private var lastHost: FrameLayout? = null
    private var lastSelected: Element? = null
    private var lastMeasuredWidth = -1
    private var lastMeasuredHeight = -1
    private var suppressMeasureCallback = false
    private var repositionPosted = false

    private lateinit var headerWrap: QuickBindWrapLayout
    private lateinit var keyRow: LinearLayout
    private lateinit var pagerLabel: TextView
    private lateinit var prevButton: TextView
    private lateinit var nextButton: TextView
    private val groupTabs = LinkedHashMap<QuickBindGroup, TextView>()
    private val keyChips = HashMap<String, TextView>()

    init {
        barRoot.orientation = LinearLayout.VERTICAL
        barRoot.setPadding(dp(8), dp(5), dp(8), dp(6))
        barRoot.elevation = dp(8).toFloat()
        barRoot.clipChildren = false
        barRoot.clipToPadding = false

        buildHeader()
        keyRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        barRoot.addView(
            keyRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        )

        applyBackground(R.drawable.crown_quick_bind_bar_bg)
        updateGroupTabs()
        val initialContent = (
            context.resources.displayMetrics.widthPixels - dp(8) - dp(8)
            ).coerceAtLeast(dp(160))
        syncForContentWidth(initialContent)
    }

    fun position(host: FrameLayout, selected: Element?) {
        lastHost = host
        lastSelected = selected
        val hostW = host.width
        val hostH = host.height
        if (hostW <= 0 || hostH <= 0) return

        syncForContentWidth(
            (hostW - barRoot.paddingLeft - barRoot.paddingRight).coerceAtLeast(1)
        )
        normalizeLayoutParams()

        suppressMeasureCallback = true
        try {
            barRoot.measure(
                View.MeasureSpec.makeMeasureSpec(hostW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(hostH, View.MeasureSpec.AT_MOST)
            )
        } finally {
            suppressMeasureCallback = false
        }
        val barW = barRoot.measuredWidth
        val barH = barRoot.measuredHeight
        lastMeasuredWidth = barW
        lastMeasuredHeight = barH
        if (barW <= 0 || barH <= 0) return

        val obstacle = selected?.let { element ->
            CrownQuickBindGeometry.elementObstacle(
                centerX = element.getElementCentralX(),
                centerY = element.getElementCentralY(),
                width = element.getElementWidth(),
                height = element.getElementHeight(),
                handleInset = dp(16)
            )
        }
        val placement = CrownQuickBindGeometry.resolvePlacement(
            hostWidth = hostW,
            hostHeight = hostH,
            barWidth = barW,
            barHeight = barH,
            obstacle = obstacle,
            topInset = dp(46),
            sideMargin = dp(8),
            gap = dp(8)
        )
        applyBackground(
            if (placement.lifted) {
                R.drawable.crown_quick_bind_bar_floating_bg
            } else {
                R.drawable.crown_quick_bind_bar_bg
            }
        )
        barRoot.translationX = placement.left.toFloat()
        barRoot.translationY = placement.top.toFloat()
    }

    private fun buildHeader() {
        headerWrap = QuickBindWrapLayout(context, dp(4), dp(4))
        for (group in QuickBindGroup.values()) {
            val labelRes = when (group) {
                QuickBindGroup.KEYBOARD -> R.string.crown_quick_bind_group_keyboard
                QuickBindGroup.MOUSE -> R.string.crown_quick_bind_group_mouse
                QuickBindGroup.GAMEPAD -> R.string.crown_quick_bind_group_gamepad
            }
            val tab = createChip(context.getString(labelRes))
            tab.setOnClickListener {
                if (activeGroup != group) {
                    activeGroup = group
                    currentPage = 0
                    updateGroupTabs()
                    rebuildForCurrentGroup()
                    repositionIfReady()
                }
            }
            groupTabs[group] = tab
            headerWrap.addView(tab)
        }

        prevButton = createChip("‹").apply {
            contentDescription = context.getString(R.string.crown_quick_bind_prev)
            setOnClickListener { changePage(-1) }
        }
        pagerLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
            gravity = Gravity.CENTER
            minimumWidth = dp(36)
            minimumHeight = dp(30)
            setPadding(dp(2), dp(4), dp(2), dp(4))
            includeFontPadding = false
            maxLines = 1
        }
        nextButton = createChip("›").apply {
            contentDescription = context.getString(R.string.crown_quick_bind_next)
            setOnClickListener { changePage(1) }
        }
        val allButton = createChip(context.getString(R.string.crown_quick_bind_all)).apply {
            setOnClickListener { onAll() }
        }
        val exitButton = createChip(context.getString(R.string.crown_quick_bind_exit)).apply {
            setOnClickListener { onExit() }
        }

        headerWrap.addView(prevButton)
        headerWrap.addView(pagerLabel)
        headerWrap.addView(nextButton)
        headerWrap.addView(allButton)
        headerWrap.addView(exitButton)
        barRoot.addView(
            headerWrap,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun createChip(label: String): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
            setBackgroundResource(R.drawable.crown_quick_bind_chip_bg)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            gravity = Gravity.CENTER
            minimumHeight = dp(30)
            minimumWidth = dp(32)
            maxLines = 1
            includeFontPadding = false
            isClickable = true
            isFocusable = true
        }
    }

    private fun chipFor(key: QuickBindKey): TextView {
        return keyChips.getOrPut(key.tag) {
            createChip(key.label).apply {
                setOnClickListener { onBind(key.tag, key.label) }
            }
        }
    }

    private fun syncForContentWidth(contentWidth: Int) {
        if (syncing || contentWidth <= 0) return
        val target = minOf(contentWidth, maxContentWidthPx).coerceAtLeast(1)
        if (target == pageContentWidth) return
        syncing = true
        try {
            pageContentWidth = target
            rebuildForCurrentGroup()
        } finally {
            syncing = false
        }
    }

    private fun rebuildForCurrentGroup() {
        keyRow.removeAllViews()
        val keys = CrownQuickBindCatalog.keys(activeGroup)
        val widths = IntArray(keys.size) { index ->
            val chip = chipFor(keys[index])
            chip.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            chip.measuredWidth
        }
        pages = CrownQuickBindGeometry.paginate(widths, pageContentWidth, keyGapPx, maxPerPage = 8)
        currentPage = CrownQuickBindGeometry.clampPage(currentPage, pages.size)
        rebuildKeyRow()
        updatePager()
    }

    private fun rebuildKeyRow() {
        keyRow.removeAllViews()
        val keys = CrownQuickBindCatalog.keys(activeGroup)
        val pageRange = pages.getOrNull(currentPage) ?: return
        for (index in pageRange) {
            if (index !in keys.indices) continue
            val key = keys[index]
            val chip = chipFor(key)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            if (index != pageRange.last) lp.marginEnd = keyGapPx
            keyRow.addView(chip, lp)
        }
    }

    private fun updatePager() {
        val total = pages.size.coerceAtLeast(1)
        val safePage = currentPage.coerceIn(0, total - 1)
        pagerLabel.text = context.getString(
            R.string.crown_quick_bind_page,
            safePage + 1,
            total
        )
        setPagerEnabled(prevButton, total > 1 && safePage > 0)
        setPagerEnabled(nextButton, total > 1 && safePage < total - 1)
    }

    private fun setPagerEnabled(button: TextView, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.35f
    }

    private fun updateGroupTabs() {
        for ((group, tab) in groupTabs) {
            val selected = group == activeGroup
            tab.isSelected = selected
            tab.setBackgroundResource(
                if (selected) {
                    R.drawable.crown_quick_bind_chip_selected_bg
                } else {
                    R.drawable.crown_quick_bind_chip_bg
                }
            )
        }
    }

    private fun changePage(delta: Int) {
        if (pages.size <= 1) return
        val target = CrownQuickBindGeometry.clampPage(currentPage + delta, pages.size)
        if (target == currentPage) return
        currentPage = target
        rebuildKeyRow()
        updatePager()
        repositionIfReady()
    }

    private fun repositionIfReady() {
        val host = lastHost ?: return
        position(host, lastSelected)
    }

    private fun normalizeLayoutParams() {
        val existing = barRoot.layoutParams
        val resolved = (existing as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        var changed = existing !is FrameLayout.LayoutParams
        if (resolved.width != ViewGroup.LayoutParams.WRAP_CONTENT) {
            resolved.width = ViewGroup.LayoutParams.WRAP_CONTENT
            changed = true
        }
        if (resolved.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            resolved.height = ViewGroup.LayoutParams.WRAP_CONTENT
            changed = true
        }
        val gravity = Gravity.TOP or Gravity.START
        if (resolved.gravity != gravity) {
            resolved.gravity = gravity
            changed = true
        }
        if (resolved.leftMargin != 0 || resolved.topMargin != 0 ||
            resolved.rightMargin != 0 || resolved.bottomMargin != 0
        ) {
            resolved.leftMargin = 0
            resolved.topMargin = 0
            resolved.rightMargin = 0
            resolved.bottomMargin = 0
            changed = true
        }
        if (changed) barRoot.layoutParams = resolved
    }

    private fun applyBackground(resId: Int) {
        if (currentBackgroundRes != resId) {
            barRoot.setBackgroundResource(resId)
            currentBackgroundRes = resId
        }
        barRoot.background?.mutate()?.alpha = BAR_BG_ALPHA
    }

    private fun scheduleReposition() {
        if (repositionPosted) return
        if (lastHost == null) return
        repositionPosted = true
        barRoot.post {
            repositionPosted = false
            val host = lastHost ?: return@post
            if (barRoot.isAttachedToWindow) position(host, lastSelected)
        }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(context, resId)

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private inner class QuickBindBarLayout(context: Context) : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val widthMode = View.MeasureSpec.getMode(widthMeasureSpec)
            val widthSize = View.MeasureSpec.getSize(widthMeasureSpec)
            if (widthMode != View.MeasureSpec.UNSPECIFIED && widthSize > 0) {
                syncForContentWidth(
                    (widthSize - paddingLeft - paddingRight).coerceAtLeast(1)
                )
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            if (!suppressMeasureCallback) {
                val measuredW = measuredWidth
                val measuredH = measuredHeight
                if (measuredW > 0 && measuredH > 0 &&
                    (measuredW != lastMeasuredWidth || measuredH != lastMeasuredHeight)
                ) {
                    lastMeasuredWidth = measuredW
                    lastMeasuredHeight = measuredH
                    scheduleReposition()
                }
            }
        }
    }

    private companion object {
        const val BAR_BG_ALPHA = 155
    }
}

/**
 * Small wrapping row for header controls: when the host becomes narrow the
 * header wraps to a second line instead of clipping or introducing a scroll.
 */
private class QuickBindWrapLayout @JvmOverloads constructor(
    context: Context,
    private val gapX: Int = 0,
    private val gapY: Int = 0
) : ViewGroup(context) {

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams =
        ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    override fun generateLayoutParams(attrs: AttributeSet?): ViewGroup.LayoutParams =
        ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val maxWidth = if (widthMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else widthSize
        val childWidthSpec = if (widthMode == MeasureSpec.UNSPECIFIED) {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        } else {
            MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST)
        }
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        var x = 0
        var y = 0
        var rowHeight = 0
        var maxLineWidth = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            child.measure(childWidthSpec, childHeightSpec)
            val cw = child.measuredWidth.coerceAtMost(maxWidth)
            val ch = child.measuredHeight
            if (x > 0 && x + cw > maxWidth) {
                x = 0
                y += rowHeight + gapY
                rowHeight = 0
            }
            x += cw + gapX
            if (x - gapX > maxLineWidth) maxLineWidth = x - gapX
            if (ch > rowHeight) rowHeight = ch
        }

        val desiredWidth = if (widthMode == MeasureSpec.UNSPECIFIED) {
            maxLineWidth
        } else {
            maxLineWidth.coerceAtMost(widthSize)
        }
        val desiredHeight = if (rowHeight == 0) 0 else y + rowHeight
        setMeasuredDimension(
            resolveSizeAndState(desiredWidth, widthMeasureSpec, 0),
            resolveSizeAndState(desiredHeight, heightMeasureSpec, 0)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxWidth = r - l
        var x = 0
        var y = 0
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > 0 && x + cw > maxWidth) {
                x = 0
                y += rowHeight + gapY
                rowHeight = 0
            }
            child.layout(x, y, x + cw, y + ch)
            x += cw + gapX
            if (ch > rowHeight) rowHeight = ch
        }
    }
}
