package com.limelight.binding.input.advance_setting.element

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node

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
        assertEquals("crown_inspector_header", CrownInspectorTabsClassifier.TAG_HEADER)
        assertEquals("crown_inspector_preview", CrownInspectorTabsClassifier.TAG_PREVIEW)
        assertEquals("crown_inspector_close", CrownInspectorTabsClassifier.TAG_CLOSE)
        assertEquals("crown_header_delete", CrownInspectorTabsClassifier.TAG_HEADER_DELETE)
        assertEquals("crown_inspector_compact", CrownInspectorTabsClassifier.TAG_COMPACT)
        assertEquals("crown_inspector_tabs_tweak_card", CrownInspectorTabsClassifier.TAG_TWEAK_CARD)
        assertEquals("crown_inspector_theme_row", CrownInspectorTabsClassifier.TAG_THEME_ROW)
        assertEquals("crown_inspector_theme_scroll", CrownInspectorTabsClassifier.TAG_THEME_SCROLL)
        assertEquals("crown_inspector_theme_chip_", CrownInspectorTabsClassifier.TAG_THEME_CHIP_PREFIX)
        assertEquals("crown_inspector_combine_badge_row", CrownInspectorTabsClassifier.TAG_COMBINE_BADGE_ROW)
        assertEquals("crown_inspector_combine_badge_switch", CrownInspectorTabsClassifier.TAG_COMBINE_BADGE_SWITCH)
        assertEquals("crown_detail_action_bar", CrownInspectorTabsClassifier.TAG_ACTION_BAR)
        assertEquals("crown_action_auto_color", CrownInspectorTabsClassifier.TAG_ACTION_AUTO_COLOR)
        assertEquals("crown_action_copy", CrownInspectorTabsClassifier.TAG_ACTION_COPY)
        assertEquals("crown_action_delete", CrownInspectorTabsClassifier.TAG_ACTION_DELETE)
        assertEquals("crown_inspector_layer_override", CrownInspectorTabsClassifier.TAG_LAYER_OVERRIDE_CARD)
    }

    @Test
    fun sectionTitlesAreClassifiedByExplicitStringResourceIds() {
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
        val expectedIds = (expectedNormal + expectedAdvanced).map { stringId(it) }.toSet()
        assertEquals(expectedIds, CrownInspectorTabsClassifier.sectionPageByStringResId.keys)
        assertEquals(23, CrownInspectorTabsClassifier.sectionPageByStringResId.size)
        assertEquals(
            8,
            CrownInspectorTabsClassifier.sectionPageByStringResId.values.count {
                it == CrownInspectorTabsPage.ADVANCED
            }
        )
        for (name in expectedNormal) {
            assertEquals(
                name,
                CrownInspectorTabsPage.NORMAL,
                CrownInspectorTabsClassifier.pageForSectionStringResId(stringId(name))
            )
        }
        for (name in expectedAdvanced) {
            assertEquals(
                name,
                CrownInspectorTabsPage.ADVANCED,
                CrownInspectorTabsClassifier.pageForSectionStringResId(stringId(name))
            )
        }
        assertEquals(CrownInspectorTabsPage.NORMAL, CrownInspectorTabsClassifier.pageForSectionStringResId(0))
        assertEquals(
            CrownInspectorTabsPage.NORMAL,
            CrownInspectorTabsClassifier.pageForSectionStringResId(stringId("crown_inspector_tab_normal"))
        )

        val xmlSectionNames = cleanLayoutNames
            .flatMap { layoutElements(it) }
            .mapNotNull { sectionTextResourceName(it) }
            .toSet()
        assertEquals(expectedNormal + expectedAdvanced, xmlSectionNames)
        for (name in xmlSectionNames) {
            val expected = if (name in expectedAdvanced) {
                CrownInspectorTabsPage.ADVANCED
            } else {
                CrownInspectorTabsPage.NORMAL
            }
            assertEquals(
                "XML section $name",
                expected,
                CrownInspectorTabsClassifier.pageForSectionStringResId(stringId(name))
            )
        }
    }

    @Test
    fun explicitTagsAreUsedForSharedChromeAndDynamicStyleCards() {
        assertNotEquals(CrownInspectorTabsClassifier.QUICK_STYLE_TAG, CrownInspectorTabsClassifier.BATCH_STYLE_TAG)
        assertEquals(
            CrownInspectorTabsClassifier.TAG_HEADER,
            layoutElements("crown_inspector_header.xml").first().getAttributeNS(ANDROID_NS, "tag")
        )
        assertEquals(
            CrownInspectorTabsClassifier.TAG_PREVIEW,
            layoutElements("crown_inspector_preview.xml").first().getAttributeNS(ANDROID_NS, "tag")
        )
    }

    @Test
    fun xmlRoleTablesCoverAllTwelveAttributePages() {
        val actionCounts = HashMap<CrownInspectorActionRole, Int>()
        var colorCount = 0
        var secondaryCount = 0
        var valueCount = 0
        for (layoutName in cleanLayoutNames) {
            for (element in layoutElements(layoutName)) {
                val name = idResourceName(element) ?: continue
                val id = idId(name)
                val label = "$layoutName:$name"

                val expectedAction = when {
                    name.endsWith("_copy") -> CrownInspectorActionRole.COPY
                    name.endsWith("_delete") -> CrownInspectorActionRole.DELETE
                    name.endsWith("_reset") -> CrownInspectorActionRole.RESET
                    name.endsWith("_ensure") -> CrownInspectorActionRole.ENSURE
                    else -> null
                }
                assertEquals("$label action role", expectedAction, CrownInspectorRoles.actionRoleFor(id))
                if (expectedAction != null) {
                    actionCounts[expectedAction] = (actionCounts[expectedAction] ?: 0) + 1
                }

                val expectedColor = when {
                    name.endsWith("_pressed_text_color") -> CrownInspectorColorRole.PRESSED_TEXT
                    name.endsWith("_normal_text_color") -> CrownInspectorColorRole.NORMAL_TEXT
                    name.endsWith("_center_text_color") -> CrownInspectorColorRole.NORMAL_TEXT
                    name.endsWith("_text_color") -> CrownInspectorColorRole.NORMAL_TEXT
                    name.endsWith("_border_color") -> CrownInspectorColorRole.BORDER
                    name.endsWith("_normal_color") -> CrownInspectorColorRole.NORMAL
                    name.endsWith("_pressed_color") -> CrownInspectorColorRole.PRESSED
                    name.endsWith("_background_color") -> CrownInspectorColorRole.BACKGROUND
                    else -> null
                }
                assertEquals("$label color role", expectedColor, CrownInspectorRoles.colorRoleFor(id))
                assertEquals("$label color input", expectedColor != null, CrownInspectorRoles.isColorInput(id))
                if (expectedColor != null) colorCount++

                val expectedSecondary = name.endsWith("_central_x") ||
                    name.endsWith("_central_y") ||
                    name.endsWith("_thick") ||
                    name.endsWith("_layer")
                assertEquals("$label secondary tweak", expectedSecondary, CrownInspectorRoles.isSecondaryTweak(id))
                if (expectedSecondary) secondaryCount++

                val expectedValue = name.contains("_value") && element.tagName.endsWith("TextView")
                assertEquals("$label value label", expectedValue, CrownInspectorRoles.isValueLabel(id))
                if (expectedValue) valueCount++
            }
        }
        assertEquals(11, actionCounts[CrownInspectorActionRole.COPY])
        assertEquals(12, actionCounts[CrownInspectorActionRole.DELETE])
        assertEquals(1, actionCounts[CrownInspectorActionRole.RESET])
        assertEquals(1, actionCounts[CrownInspectorActionRole.ENSURE])
        assertEquals(51, colorCount)
        assertEquals(47, secondaryCount)
        assertEquals(24, valueCount)
    }

    @Test
    fun dynamicWheelRowRolesAreExplicitAndUnknownIdsHaveNoRole() {
        val itemRowIds = layoutElements("item_key_value.xml")
            .mapNotNull { idResourceName(it) }
        assertEquals(listOf("item_key_value_title", "item_key_value_name", "item_key_value_value"), itemRowIds)
        for (name in itemRowIds) {
            val id = idId(name)
            assertTrue(name, CrownInspectorRoles.isValueLabel(id))
            assertNull(name, CrownInspectorRoles.actionRoleFor(id))
            assertNull(name, CrownInspectorRoles.colorRoleFor(id))
            assertFalse(name, CrownInspectorRoles.isSecondaryTweak(id))
        }

        val unknown = idId("page_group_button_width")
        assertNull(CrownInspectorRoles.actionRoleFor(unknown))
        assertNull(CrownInspectorRoles.colorRoleFor(unknown))
        assertFalse(CrownInspectorRoles.isSecondaryTweak(unknown))
        assertFalse(CrownInspectorRoles.isValueLabel(unknown))
        assertFalse(CrownInspectorRoles.isValueLabel(idId("page_wheel_pad_values_container")))
        assertFalse(CrownInspectorRoles.isValueLabel(idId("page_analog_stick_value")))
        assertFalse(CrownInspectorRoles.isValueLabel(idId("page_invisible_analog_stick_value")))
        assertFalse(CrownInspectorRoles.isColorInput(Int.MAX_VALUE))
        assertNull(CrownInspectorRoles.actionRoleFor(Int.MAX_VALUE))
    }

    private val cleanLayoutNames: List<String> = listOf(
        "page_analog_stick_clean.xml",
        "page_digital_combine_button_clean.xml",
        "page_digital_common_button_clean.xml",
        "page_digital_movable_button_clean.xml",
        "page_digital_pad_clean.xml",
        "page_digital_stick_clean.xml",
        "page_digital_switch_button_clean.xml",
        "page_group_button_clean.xml",
        "page_invisible_analog_stick_clean.xml",
        "page_invisible_digital_stick_clean.xml",
        "page_simplify_performance_clean.xml",
        "page_wheel_pad_clean.xml"
    )

    private fun layoutElements(layoutName: String): List<Element> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        val document = factory.newDocumentBuilder().parse(layoutFile(layoutName))
        val elements = ArrayList<Element>()
        fun visit(node: Node) {
            if (node is Element) elements.add(node)
            for (i in 0 until node.childNodes.length) {
                visit(node.childNodes.item(i))
            }
        }
        visit(document.documentElement)
        return elements
    }

    private fun layoutFile(layoutName: String): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        repeat(5) {
            val current = directory ?: return@repeat
            for (prefix in listOf("app/src/main/", "src/main/", "main/", "")) {
                val candidate = File(current, "${prefix}res/layout/$layoutName")
                if (candidate.isFile) return candidate
            }
            directory = current.parentFile
        }
        error("Cannot locate res/layout/$layoutName from ${System.getProperty("user.dir")}")
    }

    private fun idResourceName(element: Element): String? {
        val raw = element.getAttributeNS(ANDROID_NS, "id")
        val prefix = when {
            raw.startsWith("@+id/") -> "@+id/"
            raw.startsWith("@id/") -> "@id/"
            else -> return null
        }
        return raw.substring(prefix.length)
    }

    private fun sectionTextResourceName(element: Element): String? {
        if (!element.tagName.endsWith("CrownSectionTextView")) return null
        val raw = element.getAttributeNS(ANDROID_NS, "text")
        return if (raw.startsWith("@string/")) raw.removePrefix("@string/") else null
    }

    private fun idId(name: String): Int = resourceId("id", name)

    private fun stringId(name: String): Int = resourceId("string", name)

    private fun resourceId(type: String, name: String): Int {
        val rClass = Class.forName("com.limelight.R\$$type")
        return rClass.getField(name).getInt(null)
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
