package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.limelight.R
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.BATCH_STYLE_TAG
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.QUICK_STYLE_TAG
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.TAG_ADVANCED_CONTENT
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.TAG_BAR
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.TAG_HEADER
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.TAG_NORMAL_CONTENT
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.TAG_PREVIEW
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.TAG_TAB_ADVANCED
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.TAG_TAB_NORMAL
import com.limelight.binding.input.advance_setting.element.CrownInspectorTabsClassifier.TAG_TWEAK_CARD
import com.limelight.binding.input.advance_setting.superpage.CrownSectionTextView
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar

/**
 * Two-page (Normal / Advanced appearance & tweaks) shell for the Crown inspector.
 *
 * It is installed after the legacy reflow and footer promotion. Original views are
 * only re-parented, never recreated, so every old id, listener, callback and the
 * visibility state mutated by getInfoPage() keeps working. Header, preview, tab bar
 * and the promoted footer stay shared across both pages.
 */
internal object CrownInspectorTabs {

    fun install(root: ViewGroup, scroll: ScrollView) {
        val context = root.context
        val existingBar = findViewByTag(root, TAG_BAR)
        if (existingBar != null) {
            val normalContent = findViewByTag(root, TAG_NORMAL_CONTENT) as? ViewGroup
            val advancedContent = findViewByTag(root, TAG_ADVANCED_CONTENT) as? ViewGroup
            if (normalContent != null && advancedContent != null) {
                // The page instance is cached and getInfoPage() re-binds it. Do not
                // rebuild or re-parent anything; keep the elements and reset to the
                // default Normal page. Never touch scroll.tag (compact guard/owner).
                showPage(normalContent, advancedContent, existingBar as? ViewGroup, context, advanced = false)
                scroll.scrollTo(0, 0)
                return
            }
        }

        val advancedLabels = CrownInspectorTabsClassifier.advancedSectionStringIds
            .map { context.getString(it).trim() }
            .toSet()
        val rootChildren = ArrayList<View>(root.childCount)
        for (i in 0 until root.childCount) rootChildren.add(root.getChildAt(i))

        val shared = ArrayList<View>()
        val candidates = ArrayList<View>()
        for (child in rootChildren) {
            if (isSharedInspectorView(child)) shared.add(child) else candidates.add(child)
        }

        // removeView() may clear layout params on some framework versions, so keep
        // the original outer margins before detaching the cards.
        val originalMargins = HashMap<View, IntArray>()
        for (child in candidates) {
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                originalMargins[child] = intArrayOf(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
            }
        }
        for (child in candidates) root.removeView(child)

        val normalCards = ArrayList<View>()
        val advancedCards = ArrayList<View>()
        val tweakTargets = ArrayList<View>()
        val colorTargets = ArrayList<View>()
        var quickCard: View? = null
        var batchCard: View? = null

        for (child in candidates) {
            if (child.tag == QUICK_STYLE_TAG) {
                if (quickCard == null) quickCard = child
                continue
            }
            if (child.tag == BATCH_STYLE_TAG) {
                if (batchCard == null) batchCard = child
                continue
            }
            when (fallbackDynamicCardTag(child)) {
                QUICK_STYLE_TAG -> {
                    if (quickCard == null) quickCard = child
                    continue
                }
                BATCH_STYLE_TAG -> {
                    if (batchCard == null) batchCard = child
                    continue
                }
            }

            val sectionLabel = findSectionLabel(child)
            val page = if (sectionLabel == null) CrownInspectorTabsPage.NORMAL
            else CrownInspectorTabsClassifier.pageForSectionLabel(sectionLabel, advancedLabels)
            if (page == CrownInspectorTabsPage.ADVANCED) {
                advancedCards.add(child)
                continue
            }

            // Normal cards may carry the old disclosure's fine-tuning sliders
            // (coords / thickness / layer) and, defensively, stray color fields.
            extractAdvancedRows(child, tweakTargets, colorTargets)
            if (keepNormalCard(child)) normalCards.add(child)
        }

        val normalContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = TAG_NORMAL_CONTENT
        }
        val advancedContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = TAG_ADVANCED_CONTENT
        }

        for (card in normalCards) {
            normalContainer.addView(card, movedLayoutParams(card, originalMargins))
        }

        for (card in advancedCards) {
            advancedContainer.addView(card, movedLayoutParams(card, originalMargins))
        }
        buildTweakCard(context, tweakTargets, colorTargets)?.let {
            advancedContainer.addView(it, linearLayoutParams())
        }
        quickCard?.let { normalContainer.addView(it, movedLayoutParams(it, originalMargins)) }
        batchCard?.let { normalContainer.addView(it, movedLayoutParams(it, originalMargins)) }

        val normalTab = createTab(context, context.getString(R.string.crown_inspector_tab_normal), TAG_TAB_NORMAL)
        val advancedTab = createTab(context, context.getString(R.string.crown_inspector_tab_advanced), TAG_TAB_ADVANCED)
        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = TAG_BAR
            setPadding(dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 4))
            setBackgroundResource(R.drawable.crown_inspector_tabs_bar_bg)
            addView(normalTab)
            addView(advancedTab)
        }
        normalTab.setOnClickListener {
            showPage(normalContainer, advancedContainer, tabBar, context, advanced = false)
            scroll.scrollTo(0, 0)
        }
        advancedTab.setOnClickListener {
            showPage(normalContainer, advancedContainer, tabBar, context, advanced = true)
            scroll.scrollTo(0, 0)
        }

        var insertIndex = 0
        for (view in shared) {
            val index = root.indexOfChild(view)
            if (index >= insertIndex) insertIndex = index + 1
        }
        root.addView(tabBar, insertIndex, linearLayoutParams().apply {
            bottomMargin = dp(context, 8)
        })
        root.addView(normalContainer, insertIndex + 1, linearLayoutParams())
        root.addView(advancedContainer, insertIndex + 2, linearLayoutParams())

        showPage(normalContainer, advancedContainer, tabBar, context, advanced = false)
    }

    private fun showPage(normalContent: ViewGroup,
                         advancedContent: ViewGroup,
                         tabBar: ViewGroup?,
                         context: Context,
                         advanced: Boolean) {
        normalContent.visibility = if (advanced) View.GONE else View.VISIBLE
        advancedContent.visibility = if (advanced) View.VISIBLE else View.GONE
        val normalTab = tabBar?.findViewWithTag<TextView>(TAG_TAB_NORMAL)
        val advancedTab = tabBar?.findViewWithTag<TextView>(TAG_TAB_ADVANCED)
        normalTab?.let { styleTab(it, !advanced, context) }
        advancedTab?.let { styleTab(it, advanced, context) }
    }

    private fun createTab(context: Context, label: String, tag: String): TextView =
        TextView(context).apply {
            text = label
            this.tag = tag
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isClickable = true
            isFocusable = true
            minimumHeight = dp(context, 40)
            setPadding(dp(context, 6), 0, dp(context, 6), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(context, 40), 1f).apply {
                marginStart = dp(context, 2)
                marginEnd = dp(context, 2)
            }
        }

    private fun styleTab(tab: TextView, selected: Boolean, context: Context) {
        tab.isSelected = selected
        tab.setBackgroundResource(
            if (selected) R.drawable.crown_inspector_tab_selected_bg
            else R.drawable.crown_inspector_tab_unselected_bg
        )
        tab.setTextColor(context.resources.getColor(
            if (selected) R.color.ui_shell_accent else R.color.crown_text_secondary
        ))
        tab.setTypeface(tab.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun isSharedInspectorView(view: View): Boolean {
        val tag = view.tag
        if (tag == TAG_HEADER || tag == TAG_PREVIEW) return true
        if (view.findViewById<View>(R.id.crown_page_title_text) != null) return true
        if (view.findViewById<View>(R.id.crown_inspector_preview_view) != null) return true
        if (tag == TAG_BAR || tag == TAG_NORMAL_CONTENT || tag == TAG_ADVANCED_CONTENT) return true
        return false
    }

    private fun findSectionLabel(view: View): String? {
        if (view is CrownSectionTextView && !view.text.isNullOrBlank()) {
            return view.text.toString()
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findSectionLabel(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun fallbackDynamicCardTag(view: View): String? {
        if (view !is ViewGroup || view.background == null) return null
        if (findSectionLabel(view) != null) return null
        return CrownInspectorTabsClassifier.fallbackDynamicCardTag(
            hasSeekBar = containsView(view) { it is SeekBar },
            hasButtons = containsView(view) { it !== view && (it is Button || it.isClickable) }
        )
    }

    private fun containsView(view: View, predicate: (View) -> Boolean): Boolean {
        if (predicate(view)) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (containsView(view.getChildAt(i), predicate)) return true
            }
        }
        return false
    }

    private fun extractAdvancedRows(card: View, tweakTargets: MutableList<View>, colorTargets: MutableList<View>) {
        if (card !is ViewGroup) return
        val secondary = ArrayList<View>()
        collectSecondaryRowTargets(card, card, secondary)
        for (target in secondary) {
            detachAndPrune(target, card)
            if (!tweakTargets.contains(target)) tweakTargets.add(target)
        }

        val colors = ArrayList<View>()
        collectColorRowTargets(card, card, colors)
        for (target in colors) {
            detachAndPrune(target, card)
            if (!colorTargets.contains(target)) colorTargets.add(target)
        }
    }

    private fun collectSecondaryRowTargets(view: View, card: ViewGroup, out: MutableList<View>) {
        if (view is NumberSeekbar) {
            if (CrownInspectorTabsClassifier.isSecondaryTweakId(resourceEntryName(view))) {
                val parent = view.parent as? LinearLayout
                if (parent != null && parent !== card &&
                    parent.orientation == LinearLayout.HORIZONTAL &&
                    parent.childCount in 1..2 &&
                    (0 until parent.childCount).all { isSecondarySeekbar(parent.getChildAt(it)) }
                ) {
                    if (!out.contains(parent)) out.add(parent)
                } else if (!out.contains(view)) {
                    out.add(view)
                }
            }
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectSecondaryRowTargets(view.getChildAt(i), card, out)
            }
        }
    }

    private fun isSecondarySeekbar(view: View): Boolean =
        view is NumberSeekbar &&
            CrownInspectorTabsClassifier.isSecondaryTweakId(resourceEntryName(view))

    private fun collectColorRowTargets(view: View, card: ViewGroup, out: MutableList<View>) {
        if (isInputView(view) && CrownInspectorTabsClassifier.isColorInputId(resourceEntryName(view))) {
            var target: View = view
            var parent = view.parent as? ViewGroup
            while (parent != null && parent !== card) {
                val (total, color) = inputCounts(parent)
                if (total == 0 || total != color) break
                target = parent
                parent = parent.parent as? ViewGroup
            }
            if (!out.contains(target)) out.add(target)
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectColorRowTargets(view.getChildAt(i), card, out)
            }
        }
    }

    private fun isInputView(view: View): Boolean =
        view is NumberSeekbar || view is EditText || view is Button || view is SwitchCompat

    private fun inputCounts(view: View): Pair<Int, Int> {
        var total = 0
        var color = 0
        fun visit(v: View) {
            if (isInputView(v)) {
                total++
                if (CrownInspectorTabsClassifier.isColorInputId(resourceEntryName(v))) color++
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) visit(v.getChildAt(i))
            }
        }
        visit(view)
        return Pair(total, color)
    }

    private fun detachAndPrune(target: View, boundary: ViewGroup) {
        val parent = target.parent as? ViewGroup ?: return
        parent.removeView(target)
        var current: ViewGroup = parent
        while (current !== boundary && current.parent is ViewGroup) {
            if (current.childCount != 0) break
            val grand = current.parent as ViewGroup
            grand.removeView(current)
            current = grand
        }
    }

    private fun keepNormalCard(card: View): Boolean {
        if (card.visibility != View.VISIBLE) return true
        if (card is ViewGroup) {
            for (i in 0 until card.childCount) {
                val child = card.getChildAt(i)
                if (child is CrownSectionTextView) continue
                if (hasMeaningfulContent(child)) return true
            }
        }
        // Empty after moving rows to Advanced: drop purely empty header cards,
        // but keep (collapsed) cards that still own hidden/unknown old views.
        if (containsViewWithId(card)) {
            card.visibility = View.GONE
            return true
        }
        return false
    }

    private fun hasMeaningfulContent(view: View): Boolean {
        if (view.visibility != View.VISIBLE) return false
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasMeaningfulContent(view.getChildAt(i))) return true
            }
            return false
        }
        return view is TextView || view.background != null
    }

    private fun containsViewWithId(view: View): Boolean {
        if (view.id != View.NO_ID) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (containsViewWithId(view.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun buildTweakCard(context: Context,
                               tweakTargets: List<View>,
                               colorTargets: List<View>): LinearLayout? {
        val targets = ArrayList<View>()
        targets.addAll(tweakTargets)
        targets.addAll(colorTargets)
        if (targets.isEmpty()) return null

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = TAG_TWEAK_CARD
            setBackgroundResource(
                if (isNightMode(context)) R.drawable.crown_inspector_card_bg
                else R.drawable.crown_config_section_bg
            )
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
        }
        val title = TextView(context).apply {
            text = context.getString(R.string.crown_inspector_section_tweaks)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(context.resources.getColor(R.color.crown_section_label))
            setPadding(0, 0, 0, dp(context, 6))
        }
        card.addView(title, linearLayoutParams())

        var pendingRow: LinearLayout? = null
        for (target in targets) {
            if (target is NumberSeekbar) {
                val row = pendingRow ?: LinearLayout(context).also { created ->
                    created.orientation = LinearLayout.HORIZONTAL
                    created.gravity = Gravity.CENTER_VERTICAL
                    card.addView(created, linearLayoutParams().apply {
                        topMargin = dp(context, 2)
                        bottomMargin = dp(context, 2)
                    })
                    pendingRow = created
                }
                val first = row.childCount == 0
                row.addView(target, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (first) marginEnd = dp(context, 4) else marginStart = dp(context, 4)
                })
                if (row.childCount >= 2) pendingRow = null
            } else {
                pendingRow = null
                card.addView(target, linearLayoutParams().apply {
                    bottomMargin = dp(context, 6)
                })
            }
        }
        return card
    }

    private fun movedLayoutParams(view: View, originalMargins: Map<View, IntArray>): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        val saved = originalMargins[view]
        if (saved != null) {
            params.setMargins(saved[0], saved[1], saved[2], saved[3])
        } else {
            val old = view.layoutParams as? ViewGroup.MarginLayoutParams
            if (old != null) {
                params.setMargins(old.leftMargin, old.topMargin, old.rightMargin, old.bottomMargin)
            }
        }
        return params
    }

    private fun linearLayoutParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun findViewByTag(root: View, tag: String): View? {
        if (root.tag == tag) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findViewByTag(root.getChildAt(i), tag)
                if (found != null) return found
            }
        }
        return null
    }

    private fun resourceEntryName(view: View): String {
        if (view.id == View.NO_ID) return ""
        return try {
            view.context.resources.getResourceEntryName(view.id)
        } catch (_: Resources.NotFoundException) {
            ""
        }
    }

    private fun isNightMode(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun dp(context: Context, value: Int): Int =
        Math.round(value * context.resources.displayMetrics.density)
}
