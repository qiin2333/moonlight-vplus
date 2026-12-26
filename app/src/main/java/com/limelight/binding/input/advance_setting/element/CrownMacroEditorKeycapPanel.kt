package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.limelight.R
import kotlin.math.roundToInt

/**
 * Reusable original keycap panel: three legacy keyboard pages (main/nav/num) with
 * their original tags/keys, plus an optional compact mouse/wheel row for macros.
 */
internal class CrownMacroEditorKeycapPanel(
    private val context: Context,
    private val onKeySelected: (tag: String, label: String) -> Unit,
    private val selectedTag: () -> String? = { null },
    includeMouseWheel: Boolean = false
) {
    private val density = context.resources.displayMetrics.density
    private val keyViews = mutableListOf<Pair<String, TextView>>()
    private val pageTags = listOf(mutableListOf<String>(), mutableListOf<String>(), mutableListOf<String>())
    private val labels = LinkedHashMap<String, String>()
    private val tabs: List<TextView>
    private val pages: List<View>

    val keyLabels: Map<String, String> get() = labels
    val view: LinearLayout

    init {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val keyboard = LayoutInflater.from(context)
            .inflate(R.layout.crown_keyboard_key_picker, root, false) as LinearLayout
        keyboard.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        )
        root.addView(keyboard)

        val tabMain = keyboard.findViewById<TextView>(R.id.keyboard_picker_tab_main)
        val tabNav = keyboard.findViewById<TextView>(R.id.keyboard_picker_tab_nav)
        val tabNum = keyboard.findViewById<TextView>(R.id.keyboard_picker_tab_num)
        val pageMain = keyboard.findViewById<View>(R.id.keyboard_picker_main)
        val pageNav = keyboard.findViewById<View>(R.id.keyboard_picker_nav)
        val pageNum = keyboard.findViewById<View>(R.id.keyboard_picker_num)
        tabs = listOf(tabMain, tabNav, tabNum)
        pages = listOf(pageMain, pageNav, pageNum)
        tabs.forEachIndexed { index, tab ->
            tab.setOnClickListener { showPage(index) }
        }
        bindKeys(keyboard)
        if (includeMouseWheel) root.addView(buildMouseWheelRow())

        val initialSelected = selectedTag()
        val selectedPage = pageTags.indexOfFirst { tags -> initialSelected != null && initialSelected in tags }
        showPage(selectedPage.coerceAtLeast(0))
        refreshSelection()
        view = root
    }

    private fun bindKeys(view: View) {
        if (view is TextView) {
            val tag = view.tag as? String
            if (tag != null && KEY_TAG.matches(tag)) {
                val label = view.text?.toString()?.trim().orEmpty().ifBlank { tag }
                bindKey(tag, label, view)
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) bindKeys(view.getChildAt(index))
        }
    }

    private fun bindKey(tag: String, label: String, view: TextView) {
        labels[tag] = label
        keyViews += tag to view
        val pageIndex = pages.indexOfFirst { page -> isInside(page, view) }
        if (pageIndex >= 0) pageTags[pageIndex].add(tag)
        if (view.contentDescription.isNullOrBlank()) view.contentDescription = label
        view.isClickable = true
        view.isFocusable = true
        view.setOnClickListener { onKeySelected(tag, label) }
    }

    private fun isInside(container: View, child: View): Boolean {
        var current: Any? = child.parent
        while (current is View) {
            if (current === container) return true
            current = current.parent
        }
        return false
    }

    private fun buildMouseWheelRow(): View {
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(30)
            )
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        for (item in CrownUnifiedActionPickerData.mouseWheelItems) {
            val label = item.labelRes?.let { context.getString(it) } ?: item.fallbackLabel
            labels[item.tag] = label
            val chip = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(R.color.crown_text_primary))
                includeFontPadding = false
                isSingleLine = true
                setPadding(dp(8), 0, dp(8), 0)
                minimumHeight = dp(26)
                setBackgroundResource(R.drawable.crown_picker_keycap_bg)
                contentDescription = label
                isClickable = true
                isFocusable = true
                setOnClickListener { onKeySelected(item.tag, label) }
            }
            row.addView(
                chip,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(26)
                ).apply { marginEnd = dp(4) }
            )
        }
        scroll.addView(row)
        return scroll
    }

    private fun showPage(index: Int) {
        pages.forEachIndexed { i, page ->
            page.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        tabs.forEachIndexed { i, tab ->
            tab.isSelected = i == index
            tab.setTextColor(color(if (i == index) R.color.crown_text_primary else R.color.crown_text_secondary))
        }
    }

    fun refreshSelection() {
        val selected = selectedTag()
        for ((tag, view) in keyViews) {
            val active = selected != null && tag == selected
            view.isSelected = active
            view.setTextColor(color(if (active) R.color.ui_shell_accent else R.color.crown_text_primary))
        }
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun color(resId: Int): Int = ContextCompat.getColor(context, resId)

    private companion object {
        val KEY_TAG = Regex("k[0-9]+")
    }
}
