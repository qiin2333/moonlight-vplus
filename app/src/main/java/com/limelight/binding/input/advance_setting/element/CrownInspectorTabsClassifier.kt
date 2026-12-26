package com.limelight.binding.input.advance_setting.element

import com.limelight.R

internal enum class CrownInspectorTabsPage {
    NORMAL,
    ADVANCED
}

/**
 * Pure grouping rules and shared tags for the two-page Crown inspector.
 * Keeping the rules out of the Android view code makes the XML coverage
 * statically testable on the JVM.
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
    const val TAG_CLOSE = "crown_inspector_close"
    const val TAG_HEADER_DELETE = "crown_header_delete"
    const val TAG_COMPACT = "crown_inspector_compact"
    const val QUICK_STYLE_TAG = "crown_inspector_quick_style"
    const val BATCH_STYLE_TAG = "crown_inspector_batch_style"
    const val TAG_THEME_ROW = "crown_inspector_theme_row"
    const val TAG_THEME_SCROLL = "crown_inspector_theme_scroll"
    const val TAG_THEME_CHIP_PREFIX = "crown_inspector_theme_chip_"
    const val TAG_COMBINE_BADGE_ROW = "crown_inspector_combine_badge_row"
    const val TAG_COMBINE_BADGE_SWITCH = "crown_inspector_combine_badge_switch"
    const val TAG_ACTION_BAR = "crown_detail_action_bar"
    const val TAG_ACTION_AUTO_COLOR = "crown_action_auto_color"
    const val TAG_ACTION_COPY = "crown_action_copy"
    const val TAG_ACTION_DELETE = "crown_action_delete"
    const val TAG_LAYER_OVERRIDE_CARD = "crown_inspector_layer_override"

    /**
     * Every section title used by page_*_clean.xml. Appearance, color and text
     * styling sections live on the advanced page; behaviors, coordinates/primary
     * sizes, group switches and management actions stay on the normal page.
     */
    val sectionPageByStringResId: Map<Int, CrownInspectorTabsPage> = linkedMapOf(
        R.string.page_section_basic_info to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_basic_settings to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_stick_config to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_dpad_config to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_dpad_settings to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_group_settings to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_child_settings to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_child_management to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_position_size to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_wheel_basic to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_wheel_config to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_key_values to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_text_config to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_operations to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_delete_operation to CrownInspectorTabsPage.NORMAL,
        R.string.page_section_outer_ring_style to CrownInspectorTabsPage.ADVANCED,
        R.string.page_section_stick_style to CrownInspectorTabsPage.ADVANCED,
        R.string.page_section_style_settings to CrownInspectorTabsPage.ADVANCED,
        R.string.page_section_appearance to CrownInspectorTabsPage.ADVANCED,
        R.string.page_section_appearance_settings to CrownInspectorTabsPage.ADVANCED,
        R.string.page_section_color_config to CrownInspectorTabsPage.ADVANCED,
        R.string.page_section_border_color to CrownInspectorTabsPage.ADVANCED,
        R.string.page_section_text_settings to CrownInspectorTabsPage.ADVANCED
    )

    /** Unknown section strings and pages without a section title stay normal. */
    fun pageForSectionStringResId(stringResId: Int): CrownInspectorTabsPage =
        sectionPageByStringResId[stringResId] ?: CrownInspectorTabsPage.NORMAL
}
