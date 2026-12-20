package com.limelight.binding.input.advance_setting.element

import com.limelight.R

internal enum class CrownInspectorTabsPage {
    NORMAL,
    ADVANCED
}

/**
 * Pure grouping rules for the two-page Crown inspector. Keeping the rules out of
 * the Android view code makes the XML coverage statically testable on the JVM.
 */
internal object CrownInspectorTabsClassifier {
    const val TAG_BAR = "crown_inspector_tabs_bar"
    const val TAG_TAB_NORMAL = "crown_inspector_tabs_tab_normal"
    const val TAG_TAB_ADVANCED = "crown_inspector_tabs_tab_advanced"
    const val TAG_NORMAL_CONTENT = "crown_inspector_tabs_normal_content"
    const val TAG_ADVANCED_CONTENT = "crown_inspector_tabs_advanced_content"
    const val TAG_TWEAK_CARD = "crown_inspector_tabs_tweak_card"
    const val TAG_HEADER = "crown_inspector_header"
    const val TAG_PREVIEW = "crown_inspector_preview"
    const val QUICK_STYLE_TAG = "crown_inspector_quick_style"
    const val BATCH_STYLE_TAG = "crown_inspector_batch_style"

    /**
     * Every section title used by page_*_clean.xml. Appearance, color and text
     * styling sections live on the advanced page; behaviors, coordinates/primary
     * sizes, group switches and management actions stay on the normal page.
     */
    val sectionPageByResourceName: Map<String, CrownInspectorTabsPage> = linkedMapOf(
        "page_section_basic_info" to CrownInspectorTabsPage.NORMAL,
        "page_section_basic_settings" to CrownInspectorTabsPage.NORMAL,
        "page_section_stick_config" to CrownInspectorTabsPage.NORMAL,
        "page_section_dpad_config" to CrownInspectorTabsPage.NORMAL,
        "page_section_dpad_settings" to CrownInspectorTabsPage.NORMAL,
        "page_section_group_settings" to CrownInspectorTabsPage.NORMAL,
        "page_section_child_settings" to CrownInspectorTabsPage.NORMAL,
        "page_section_child_management" to CrownInspectorTabsPage.NORMAL,
        "page_section_position_size" to CrownInspectorTabsPage.NORMAL,
        "page_section_wheel_basic" to CrownInspectorTabsPage.NORMAL,
        "page_section_wheel_config" to CrownInspectorTabsPage.NORMAL,
        "page_section_key_values" to CrownInspectorTabsPage.NORMAL,
        "page_section_text_config" to CrownInspectorTabsPage.NORMAL,
        "page_section_operations" to CrownInspectorTabsPage.NORMAL,
        "page_section_delete_operation" to CrownInspectorTabsPage.NORMAL,
        "page_section_outer_ring_style" to CrownInspectorTabsPage.ADVANCED,
        "page_section_stick_style" to CrownInspectorTabsPage.ADVANCED,
        "page_section_style_settings" to CrownInspectorTabsPage.ADVANCED,
        "page_section_appearance" to CrownInspectorTabsPage.ADVANCED,
        "page_section_appearance_settings" to CrownInspectorTabsPage.ADVANCED,
        "page_section_color_config" to CrownInspectorTabsPage.ADVANCED,
        "page_section_border_color" to CrownInspectorTabsPage.ADVANCED,
        "page_section_text_settings" to CrownInspectorTabsPage.ADVANCED
    )

    /** Empty on purpose: every known page is covered; unknown cards stay normal. */
    val advancedSectionStringIds: List<Int> = listOf(
        R.string.page_section_outer_ring_style,
        R.string.page_section_stick_style,
        R.string.page_section_style_settings,
        R.string.page_section_appearance,
        R.string.page_section_appearance_settings,
        R.string.page_section_color_config,
        R.string.page_section_border_color,
        R.string.page_section_text_settings
    )

    /** Layout fine-tuning sliders which used to live in the old collapsible disclosure. */
    val secondaryTweakIdSuffixes: List<String> = listOf(
        "_central_x",
        "_central_y",
        "_thick",
        "_layer"
    )

    fun pageForSectionResourceName(resourceEntryName: String): CrownInspectorTabsPage =
        sectionPageByResourceName[resourceEntryName] ?: CrownInspectorTabsPage.NORMAL

    fun pageForSectionLabel(label: String, advancedLabels: Set<String>): CrownInspectorTabsPage =
        if (label.trim() in advancedLabels) CrownInspectorTabsPage.ADVANCED else CrownInspectorTabsPage.NORMAL

    fun isSecondaryTweakId(resourceEntryName: String): Boolean =
        secondaryTweakIdSuffixes.any { resourceEntryName.endsWith(it) }

    fun isColorInputId(resourceEntryName: String): Boolean =
        resourceEntryName.contains("color")

    fun fallbackDynamicCardTag(hasSeekBar: Boolean, hasButtons: Boolean): String? = when {
        hasSeekBar -> QUICK_STYLE_TAG
        hasButtons -> BATCH_STYLE_TAG
        else -> null
    }
}
