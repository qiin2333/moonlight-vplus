package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownInspectorTabsTest {

    @Test
    fun tagContractMatchesMainControllerIntegration() {
        assertEquals("crown_inspector_quick_style", CrownInspectorTabsClassifier.QUICK_STYLE_TAG)
        assertEquals("crown_inspector_batch_style", CrownInspectorTabsClassifier.BATCH_STYLE_TAG)
        assertEquals("crown_inspector_tabs_bar", CrownInspectorTabsClassifier.TAG_BAR)
        assertEquals("crown_inspector_tabs_tab_normal", CrownInspectorTabsClassifier.TAG_TAB_NORMAL)
        assertEquals("crown_inspector_tabs_tab_advanced", CrownInspectorTabsClassifier.TAG_TAB_ADVANCED)
        assertEquals("crown_inspector_tabs_normal_content", CrownInspectorTabsClassifier.TAG_NORMAL_CONTENT)
        assertEquals("crown_inspector_tabs_advanced_content", CrownInspectorTabsClassifier.TAG_ADVANCED_CONTENT)
    }

    @Test
    fun allLegacySectionTitlesAreClassified() {
        val expectedNormal = setOf(
            "page_section_basic_info",
            "page_section_basic_settings",
            "page_section_stick_config",
            "page_section_dpad_config",
            "page_section_dpad_settings",
            "page_section_group_settings",
            "page_section_child_settings",
            "page_section_child_management",
            "page_section_position_size",
            "page_section_wheel_basic",
            "page_section_wheel_config",
            "page_section_key_values",
            "page_section_text_config",
            "page_section_operations",
            "page_section_delete_operation"
        )
        val expectedAdvanced = setOf(
            "page_section_outer_ring_style",
            "page_section_stick_style",
            "page_section_style_settings",
            "page_section_appearance",
            "page_section_appearance_settings",
            "page_section_color_config",
            "page_section_border_color",
            "page_section_text_settings"
        )
        assertEquals(expectedNormal + expectedAdvanced, CrownInspectorTabsClassifier.sectionPageByResourceName.keys)
        assertEquals(8, CrownInspectorTabsClassifier.advancedSectionStringIds.size)
        for (name in expectedNormal) {
            assertEquals(name, CrownInspectorTabsPage.NORMAL,
                CrownInspectorTabsClassifier.pageForSectionResourceName(name))
        }
        for (name in expectedAdvanced) {
            assertEquals(name, CrownInspectorTabsPage.ADVANCED,
                CrownInspectorTabsClassifier.pageForSectionResourceName(name))
        }
        // Unknown/new cards stay visible on the default page rather than disappearing.
        assertEquals(CrownInspectorTabsPage.NORMAL,
            CrownInspectorTabsClassifier.pageForSectionResourceName("page_section_future"))
    }

    @Test
    fun labeledClassificationOnlyPromotesKnownAdvancedTitles() {
        val advanced = setOf("Appearance", "Color Config", "Text Settings")
        assertEquals(CrownInspectorTabsPage.ADVANCED,
            CrownInspectorTabsClassifier.pageForSectionLabel(" Color Config ", advanced))
        assertEquals(CrownInspectorTabsPage.NORMAL,
            CrownInspectorTabsClassifier.pageForSectionLabel("Position & Size", advanced))
        assertEquals(CrownInspectorTabsPage.NORMAL,
            CrownInspectorTabsClassifier.pageForSectionLabel("外观", emptySet()))
    }

    @Test
    fun secondaryFineTuningIdsCoverOldDisclosureTargets() {
        val advancedIds = listOf(
            "page_analog_stick_central_x",
            "page_group_button_central_y",
            "page_wheel_pad_thick",
            "page_group_button_layer"
        )
        for (id in advancedIds) {
            assertTrue(id, CrownInspectorTabsClassifier.isSecondaryTweakId(id))
        }
        val normalIds = listOf(
            "page_group_button_width",
            "page_group_button_height",
            "page_group_button_radius",
            "page_group_button_text_size",
            "page_group_button_child_other_attribute_follow",
            "page_group_button_copy"
        )
        for (id in normalIds) {
            assertFalse(id, CrownInspectorTabsClassifier.isSecondaryTweakId(id))
        }
        assertTrue(CrownInspectorTabsClassifier.isColorInputId("page_group_button_normal_color"))
        assertTrue(CrownInspectorTabsClassifier.isColorInputId("page_wheel_pad_center_text_color"))
        assertFalse(CrownInspectorTabsClassifier.isColorInputId("page_group_button_width"))
    }

    @Test
    fun fallbackDynamicCardsAreRecognizedWhenMainTagIsAbsent() {
        assertEquals(CrownInspectorTabsClassifier.QUICK_STYLE_TAG,
            CrownInspectorTabsClassifier.fallbackDynamicCardTag(hasSeekBar = true, hasButtons = true))
        assertEquals(CrownInspectorTabsClassifier.BATCH_STYLE_TAG,
            CrownInspectorTabsClassifier.fallbackDynamicCardTag(hasSeekBar = false, hasButtons = true))
        assertNull(CrownInspectorTabsClassifier.fallbackDynamicCardTag(hasSeekBar = false, hasButtons = false))
    }
}
