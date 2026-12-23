package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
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
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.content.res.AppCompatResources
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

    private val layerOverrideCard = CrownInspectorLayerOverrideCard(
        context = context,
        elementController = elementController,
        isNightMode = { isNightMode() },
        dp = { dp(it) },
        refreshCombineBadge = { page, owner -> refreshCrownCombineBadgeRow(page, owner) },
        syncDetailActionBar = { page, owner -> syncCrownDetailActionBar(page, owner) }
    )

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
        CrownInspectorViews.findDetailScrollView(page)?.let { scroll ->
            val root = scroll.getChildAt(0) as? ViewGroup ?: return@let
            CrownInspectorTabs.install(root, scroll)
        }
        refreshCrownInspectorControls(page)
        normalizeInspectorValueTextColors(page)
        layerOverrideCard.sync(page, owner)
    }

    private fun normalizeInspectorValueTextColors(root: View) {
        if (root is TextView && root !is android.widget.Button && root !is androidx.appcompat.widget.SwitchCompat &&
            root.id != View.NO_ID
        ) {
            if (CrownInspectorRoles.isValueLabel(root.id)) {
                root.setTextColor(ContextCompat.getColor(context, R.color.crown_text_primary))
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                normalizeInspectorValueTextColors(root.getChildAt(i))
            }
        }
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
        if (headerRow.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_CLOSE) == null) {
            val close = TextView(context).apply {
                text = "×"
                tag = CrownInspectorTabsClassifier.TAG_CLOSE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(ContextCompat.getColor(context, R.color.crown_text_secondary))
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
            val scrollView = CrownInspectorViews.findDetailScrollView(page) ?: return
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
        val scrollView = CrownInspectorViews.findDetailScrollView(page)
        if (scrollView == null || CrownInspectorTabsClassifier.TAG_COMPACT == scrollView.tag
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
        scrollView.tag = CrownInspectorTabsClassifier.TAG_COMPACT
    }

    private fun setupInspectorL1Tools(page: SuperPageLayout, rootContainer: ViewGroup) {
        val owner = getCrownAutoColorOwner(page) ?: elementController.getSelectedElement() ?: return
        val quickCard = LinearLayout(context).apply {
            tag = CrownInspectorTabsClassifier.QUICK_STYLE_TAG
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
            setTextColor(ContextCompat.getColor(context, R.color.crown_text_primary))
            setTypeface(typeface, Typeface.BOLD)
        }
        var opacitySnapshot: ContentValues? = null
        var trackingOpacity = false
        val opacitySeek = SeekBar(context).apply {
            max = 90
            val accent = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.ui_shell_accent))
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
                setTextColor(ContextCompat.getColor(context, R.color.crown_text_secondary))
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
        if (quickCard.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_THEME_ROW) != null) return

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = CrownInspectorTabsClassifier.TAG_THEME_ROW
            setPadding(0, dp(4), 0, dp(4))
        }
        val label = TextView(context).apply {
            text = context.getString(R.string.crown_theme_section)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.crown_text_secondary))
        }
        row.addView(label, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) })

        val scroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            tag = CrownInspectorTabsClassifier.TAG_THEME_SCROLL
        }
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (theme in CrownMaterialTheme.values()) {
            val chip = TextView(context).apply {
                text = context.getString(theme.labelRes)
                tag = CrownInspectorTabsClassifier.TAG_THEME_CHIP_PREFIX + theme.id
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
        if (quickCard.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_COMBINE_BADGE_ROW) != null) return

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = CrownInspectorTabsClassifier.TAG_COMBINE_BADGE_ROW
            setPadding(0, dp(2), 0, dp(2))
        }
        val badgeLabel = context.getString(R.string.crown_show_combine_badge)
        val label = TextView(context).apply {
            text = badgeLabel
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.crown_text_primary))
        }
        val toggle = SwitchCompat(context).apply {
            tag = CrownInspectorTabsClassifier.TAG_COMBINE_BADGE_SWITCH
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
        if (page.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_THEME_ROW) == null) return
        val activeId = owner.crownMaterialPresetId()
        for (theme in CrownMaterialTheme.values()) {
            val chip = page.findViewWithTag<TextView>(
                CrownInspectorTabsClassifier.TAG_THEME_CHIP_PREFIX + theme.id
            ) ?: continue
            val selected = activeId == theme.id
            chip.isSelected = selected
            chip.setBackgroundResource(
                if (selected) R.drawable.crown_chip_selected_bg else R.drawable.crown_chip_bg
            )
            chip.setTextColor(ContextCompat.getColor(
                context,
                if (selected) R.color.ui_shell_accent else R.color.crown_text_primary
            ))
        }
    }

    private fun refreshCrownCombineBadgeRow(page: SuperPageLayout, owner: Element) {
        val toggle = page.findViewWithTag<SwitchCompat>(
            CrownInspectorTabsClassifier.TAG_COMBINE_BADGE_SWITCH
        ) ?: return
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
            tag = CrownInspectorTabsClassifier.BATCH_STYLE_TAG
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
        if (page.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_ACTION_BAR) != null) {
            return
        }

        val actionButtons = ArrayList<Button>()
        collectCrownActionButtons(page, actionButtons)
        val autoColorOwner = getCrownAutoColorOwner(page)
        val actionOwner = autoColorOwner ?: elementController.getSelectedElement()
        val supportsAutoColor = autoColorOwner != null && autoColorOwner.supportsCrownAutoColors()
        val isGroupOwner = autoColorOwner is GroupButton
        val copyButton = findCrownActionButton(actionButtons, CrownInspectorActionRole.COPY)
        val deleteButton = findCrownActionButton(actionButtons, CrownInspectorActionRole.DELETE)
        if (copyButton == null && deleteButton == null && !supportsAutoColor) {
            return
        }

        val actionBar = LinearLayout(context)
        actionBar.tag = CrownInspectorTabsClassifier.TAG_ACTION_BAR
        actionBar.gravity = Gravity.CENTER_VERTICAL
        actionBar.orientation = LinearLayout.HORIZONTAL
        actionBar.setPadding(dp(12), dp(10), dp(12), dp(14))
        actionBar.setBackgroundResource(
            if (isNightMode()) R.drawable.crown_inspector_footer_bg else R.drawable.crown_panel_footer_bg
        )

        val detailScroll = CrownInspectorViews.findDetailScrollView(page)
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
                tag = CrownInspectorTabsClassifier.TAG_ACTION_AUTO_COLOR
            }
            actionBar.addView(autoColorButton, createCrownIconActionParams())
        }

        if (copyButton != null && autoColorOwner != null) {
            val copyAction = createCrownTextActionButton(
                copyButton.text ?: context.getString(R.string.crown_ctx_copy), false
            ) {
                elementController.duplicateElement(autoColorOwner)
                page.pageReturn()
            }.apply {
                tag = CrownInspectorTabsClassifier.TAG_ACTION_COPY
            }
            actionBar.addView(copyAction, LinearLayout.LayoutParams(
                0, dp(42), 1f))
            actionBar.addView(View(context), LinearLayout.LayoutParams(dp(8), 1))
            copyButton.setVisibility(View.GONE)
            hideActionRowIfNeeded(copyButton)
        }

        if (deleteButton != null) {
            val hideInLayer = actionOwner != null &&
                elementController.layerEditPolicy.deleteAction(actionOwner) == CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER
            val originalDeleteLabel: CharSequence = when {
                isGroupOwner -> context.getString(R.string.crown_inspector_delete_group_only)
                else -> deleteButton.text ?: context.getString(R.string.crown_ctx_delete)
            }
            val deleteLabel = if (hideInLayer) context.getString(R.string.crown_ctx_hide_in_layer) else originalDeleteLabel
            val deleteAction = createCrownTextActionButton(deleteLabel, false) {
                deleteInspectorElement(page)
            }.apply {
                tag = CrownInspectorTabsClassifier.TAG_ACTION_DELETE
                setTag(TAG_ACTION_ORIGINAL_LABEL, originalDeleteLabel)
            }
            (deleteAction.getChildAt(0) as? TextView)?.setTextColor(
                ContextCompat.getColor(context, R.color.app_action_sheet_danger)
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
        val root = CrownInspectorViews.findDetailScrollView(page)?.getChildAt(0) as? ViewGroup
        if (root != null) {
            hideEmptySectionCards(root, emptySet())
        }
    }

    private fun syncCrownDetailActionBar(page: SuperPageLayout, owner: Element?) {
        val actionBar = page.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_ACTION_BAR) as? ViewGroup ?: return
        val policy = elementController.layerEditPolicy
        val lockAppearance = owner != null && !policy.canEditAppearance(owner)
        val lockDuplicate = owner != null && !policy.canDuplicate(owner)
        val hideInLayer = owner != null &&
            policy.deleteAction(owner) == CrownLayerEditPolicy.DeleteAction.HIDE_IN_LAYER
        actionBar.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_ACTION_AUTO_COLOR)?.let { button ->
            button.visibility = if (lockAppearance) View.GONE else View.VISIBLE
            button.isEnabled = !lockAppearance
            button.alpha = if (lockAppearance) 0.45f else 1f
        }
        actionBar.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_ACTION_COPY)?.let { action ->
            action.visibility = if (lockDuplicate) View.GONE else View.VISIBLE
            action.isEnabled = !lockDuplicate
            action.alpha = if (lockDuplicate) 0.45f else 1f
        }
        actionBar.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_ACTION_DELETE)?.let { action ->
            val labelView = (action as? ViewGroup)?.getChildAt(0) as? TextView ?: return@let
            val originalLabel = action.getTag(TAG_ACTION_ORIGINAL_LABEL) as? CharSequence
                ?: context.getString(R.string.crown_ctx_delete)
            labelView.text = if (hideInLayer) context.getString(R.string.crown_ctx_hide_in_layer) else originalLabel
            labelView.setTextColor(ContextCompat.getColor(context, R.color.app_action_sheet_danger))
        }
    }

    private fun findCrownActionButton(
        actionButtons: List<Button>,
        role: CrownInspectorActionRole
    ): Button? {
        for (button in actionButtons) {
            if (CrownInspectorRoles.actionRoleFor(button.id) == role) {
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
        text.setTextColor(ContextCompat.getColor(
            context,
            if (primary) R.color.crown_on_accent else R.color.crown_text_secondary
        ))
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
        if (header == null || page.findViewWithTag<View>(CrownInspectorTabsClassifier.TAG_HEADER_DELETE) != null) {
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
        deleteButton.tag = CrownInspectorTabsClassifier.TAG_HEADER_DELETE
        deleteButton.setColorFilter(
            ContextCompat.getColor(context, R.color.app_action_sheet_danger))
        val params = LinearLayout.LayoutParams(dp(32), dp(32))
        params.marginStart = dp(8)
        header.addView(deleteButton, params)
    }

    private fun createCrownIconActionButton(iconResId: Int, contentDescription: CharSequence, listener: View.OnClickListener): ImageButton {
        val actionButton = ImageButton(context)
        actionButton.setBackgroundResource(R.drawable.crown_action_icon_button_bg)
        actionButton.setColorFilter(ContextCompat.getColor(context, R.color.crown_text_primary))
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
        val target = element ?: return
        if (!elementController.layerEditPolicy.canEditAppearance(target)) {
            return
        }
        if (context !is Game) {
            Toast.makeText(context, R.string.crown_auto_color_no_frame, Toast.LENGTH_SHORT).show()
            return
        }

        CrownScreenColorSampler.sample(context as Game, object : CrownScreenColorSampler.Callback {
            override fun onPalette(palette: CrownAutoColorPalette) {
                if (target.applyCrownAutoColors(palette, page)) {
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
                    if (!elementController.layerEditPolicy.canEditAppearance(element)) {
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
        return CrownInspectorRoles.actionRoleFor(view.id) != null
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
            radioButton.setTextColor(ContextCompat.getColor(context, R.color.crown_text_primary))
            radioButton.buttonTintList = getColorStateList(R.color.crown_radio_button)
        } else if (view is Button) {
            val button = view as Button
            button.setBackgroundResource(R.drawable.crown_config_action_button_bg)
            button.setTextColor(ContextCompat.getColor(context, R.color.crown_text_primary))
        } else if (view is EditText) {
            val editText = view as EditText
            editText.setTextColor(ContextCompat.getColor(context, R.color.crown_text_primary))
            editText.setHintTextColor(ContextCompat.getColor(context, R.color.crown_text_secondary))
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
        return AppCompatResources.getColorStateList(context, colorResId)
    }

    companion object {
        private val TAG_ACTION_ORIGINAL_LABEL: Int = R.id.crown_action_original_label
    }
}
