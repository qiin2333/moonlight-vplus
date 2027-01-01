package com.limelight.binding.input.advance_setting.element

import androidx.annotation.StringRes
import com.limelight.R

/**
 * Pure data + filtering model for the unified action picker (§11 A).
 *
 * All binding tags follow the tags already accepted by the legacy Crown binding
 * entry points (quickKeyChips in CrownFloatingToolbarController, page_device.xml
 * and ElementController.applyQuickKeyToSelected).
 */
object CrownUnifiedActionPickerData {

    enum class Tab(@StringRes val titleRes: Int) {
        KEYBOARD(R.string.crown_picker_tab_keyboard),
        GAMEPAD(R.string.crown_picker_tab_gamepad),
        MACRO(R.string.crown_picker_tab_macro),
        MOUSE(R.string.crown_picker_tab_mouse),
        SYSTEM(R.string.crown_picker_tab_system),

        /** Conditional tab shown only when the current profile has key layers. */
        LAYER(0);

        companion object {
            /** Source compatibility alias for callers compiled against the old four-tab model. */
            val KEYBOARD_MOUSE: Tab get() = KEYBOARD
        }
    }

    enum class Group {
        KEYCAP,
        MOUSE,
        WHEEL,
        GAMEPAD_FACE,
        GAMEPAD_SHOULDER,
        GAMEPAD_DPAD,
        GAMEPAD_SYSTEM,
        MACRO,
        SYSTEM
    }

    data class ActionItem(
        val id: String,
        val tag: String,
        @StringRes val labelRes: Int?,
        val fallbackLabel: String,
        val group: Group,
        val aliases: List<String> = emptyList()
    )

    data class InitialSelection(
        val tab: Tab,
        val item: ActionItem
    )

    private fun keycap(
        id: String,
        tag: String,
        @StringRes labelRes: Int,
        fallbackLabel: String,
        aliases: List<String> = emptyList()
    ) = ActionItem(id, tag, labelRes, fallbackLabel, Group.KEYCAP, aliases)

    private fun mouse(
        id: String,
        tag: String,
        @StringRes labelRes: Int,
        fallbackLabel: String,
        aliases: List<String>
    ) = ActionItem(id, tag, labelRes, fallbackLabel, Group.MOUSE, aliases)

    private fun wheel(
        id: String,
        tag: String,
        @StringRes labelRes: Int,
        fallbackLabel: String,
        aliases: List<String>
    ) = ActionItem(id, tag, labelRes, fallbackLabel, Group.WHEEL, aliases)

    private fun gamepad(
        id: String,
        tag: String,
        @StringRes labelRes: Int,
        fallbackLabel: String,
        group: Group,
        aliases: List<String> = emptyList()
    ) = ActionItem(id, tag, labelRes, fallbackLabel, group, aliases)

    val keycapRows: List<List<ActionItem>> = listOf(
        listOf(
            keycap("key_esc", "k111", R.string.crown_picker_key_esc, "Esc"),
            keycap("key_tab", "k61", R.string.crown_picker_key_tab, "Tab"),
            keycap("key_backtick", "k68", R.string.crown_picker_key_backtick, "`"),
            keycap("key_1", "k8", R.string.crown_picker_key_1, "1"),
            keycap("key_2", "k9", R.string.crown_picker_key_2, "2"),
            keycap("key_3", "k10", R.string.crown_picker_key_3, "3"),
            keycap("key_4", "k11", R.string.crown_picker_key_4, "4"),
            keycap("key_5", "k12", R.string.crown_picker_key_5, "5")
        ),
        listOf(
            keycap("key_q", "k45", R.string.crown_picker_key_q, "Q"),
            keycap("key_w", "k51", R.string.crown_picker_key_w, "W"),
            keycap("key_e", "k33", R.string.crown_picker_key_e, "E"),
            keycap("key_r", "k46", R.string.crown_picker_key_r, "R"),
            keycap("key_t", "k48", R.string.crown_picker_key_t, "T")
        ),
        listOf(
            keycap("key_a", "k29", R.string.crown_picker_key_a, "A"),
            keycap("key_s", "k47", R.string.crown_picker_key_s, "S"),
            keycap("key_d", "k32", R.string.crown_picker_key_d, "D"),
            keycap("key_f", "k34", R.string.crown_picker_key_f, "F"),
            keycap("key_g", "k35", R.string.crown_picker_key_g, "G")
        ),
        listOf(
            keycap("key_z", "k54", R.string.crown_picker_key_z, "Z"),
            keycap("key_x", "k52", R.string.crown_picker_key_x, "X"),
            keycap("key_c", "k31", R.string.crown_picker_key_c, "C"),
            keycap("key_v", "k50", R.string.crown_picker_key_v, "V"),
            keycap("key_b", "k30", R.string.crown_picker_key_b, "B")
        ),
        listOf(
            keycap("key_shift", "k59", R.string.crown_picker_key_shift, "Shift"),
            keycap("key_ctrl", "k113", R.string.crown_picker_key_ctrl, "Ctrl"),
            keycap("key_alt", "k57", R.string.crown_picker_key_alt, "Alt"),
            keycap("key_space", "k62", R.string.crown_picker_key_space, "Space"),
            keycap("key_enter", "k66", R.string.crown_picker_key_enter, "Enter"),
            keycap("key_backspace", "k67", R.string.crown_picker_key_backspace, "Backspace")
        )
    )

    val keycapItems: List<ActionItem> = keycapRows.flatten()

    val mouseItems: List<ActionItem> = listOf(
        mouse(
            "mouse_left", "m1", R.string.crown_picker_mouse_left, "Left",
            listOf("left", "lmb", "左键", "左鍵", "鼠标左键", "滑鼠左鍵")
        ),
        mouse(
            "mouse_right", "m3", R.string.crown_picker_mouse_right, "Right",
            listOf("right", "rmb", "右键", "右鍵", "鼠标右键", "滑鼠右鍵")
        ),
        mouse(
            "mouse_middle", "m2", R.string.crown_picker_mouse_middle, "Middle",
            listOf("middle", "mmb", "中键", "中鍵", "滚轮键", "滾輪鍵")
        ),
        mouse(
            "mouse_side1", "m4", R.string.crown_picker_mouse_side1, "Side 1",
            listOf("side 1", "side1", "x1", "m4", "侧键1", "側鍵1")
        ),
        mouse(
            "mouse_side2", "m5", R.string.crown_picker_mouse_side2, "Side 2",
            listOf("side 2", "side2", "x2", "m5", "侧键2", "側鍵2")
        )
    )

    val wheelItems: List<ActionItem> = listOf(
        wheel(
            "wheel_up", "SU", R.string.crown_picker_wheel_up, "Wheel ↑",
            listOf("wheel up", "scroll up", "up", "滚轮上", "滚轮↑", "滾輪上", "滾輪↑")
        ),
        wheel(
            "wheel_down", "SD", R.string.crown_picker_wheel_down, "Wheel ↓",
            listOf("wheel down", "scroll down", "down", "滚轮下", "滚轮↓", "滾輪下", "滾輪↓")
        )
    )

    val mouseWheelItems: List<ActionItem> = mouseItems + wheelItems

    /** Combined legacy list retained for compatibility; the UI tabs split keyboard and mouse. */
    val keyboardMouseItems: List<ActionItem> = keycapItems + mouseWheelItems

    val gamepadItems: List<ActionItem> = listOf(
        gamepad("gp_a", "g4096", R.string.crown_picker_gamepad_a, "A", Group.GAMEPAD_FACE, listOf("a")),
        gamepad("gp_b", "g8192", R.string.crown_picker_gamepad_b, "B", Group.GAMEPAD_FACE, listOf("b")),
        gamepad("gp_x", "g16384", R.string.crown_picker_gamepad_x, "X", Group.GAMEPAD_FACE, listOf("x")),
        gamepad("gp_y", "g32768", R.string.crown_picker_gamepad_y, "Y", Group.GAMEPAD_FACE, listOf("y")),
        gamepad("gp_lb", "g256", R.string.crown_picker_gamepad_lb, "LB", Group.GAMEPAD_SHOULDER, listOf("bumper l", "左肩键", "左肩鍵")),
        gamepad("gp_rb", "g512", R.string.crown_picker_gamepad_rb, "RB", Group.GAMEPAD_SHOULDER, listOf("bumper r", "右肩键", "右肩鍵")),
        gamepad("gp_lt", "lt", R.string.crown_picker_gamepad_lt, "LT", Group.GAMEPAD_SHOULDER, listOf("left trigger", "左扳机", "左扳機")),
        gamepad("gp_rt", "rt", R.string.crown_picker_gamepad_rt, "RT", Group.GAMEPAD_SHOULDER, listOf("right trigger", "右扳机", "右扳機")),
        gamepad("gp_up", "g1", R.string.crown_picker_gamepad_up, "↑", Group.GAMEPAD_DPAD, listOf("up", "dpad up", "上")),
        gamepad("gp_down", "g2", R.string.crown_picker_gamepad_down, "↓", Group.GAMEPAD_DPAD, listOf("down", "dpad down", "下")),
        gamepad("gp_left", "g4", R.string.crown_picker_gamepad_left, "←", Group.GAMEPAD_DPAD, listOf("left", "dpad left", "左")),
        gamepad("gp_right", "g8", R.string.crown_picker_gamepad_right, "→", Group.GAMEPAD_DPAD, listOf("right", "dpad right", "右")),
        gamepad("gp_ls", "g64", R.string.crown_picker_gamepad_ls, "LS", Group.GAMEPAD_SYSTEM, listOf("l3", "left stick", "左摇杆", "左搖桿")),
        gamepad("gp_rs", "g128", R.string.crown_picker_gamepad_rs, "RS", Group.GAMEPAD_SYSTEM, listOf("r3", "right stick", "右摇杆", "右搖桿")),
        gamepad(
            "gp_view", "g32", R.string.crown_picker_gamepad_view, "View", Group.GAMEPAD_SYSTEM,
            listOf("view", "back", "select", "视图", "視圖", "返回", "选择", "選擇")
        ),
        gamepad(
            "gp_menu", "g16", R.string.crown_picker_gamepad_menu, "Menu", Group.GAMEPAD_SYSTEM,
            listOf("menu", "start", "菜单", "選單", "开始", "開始")
        )
    )

    /** Tabs always available in the picker; [Tab.LAYER] is appended conditionally. */
    val allTabs: List<Tab> = listOf(Tab.KEYBOARD, Tab.GAMEPAD, Tab.MACRO, Tab.MOUSE, Tab.SYSTEM)

    val defaultKeyboardItem: ActionItem
        get() = keycapItems.first { it.id == "key_w" }

    private val emptyItem = ActionItem("system_null", "null", R.string.empty_value, "None", Group.SYSTEM)

    /** Tabs in §11 order: keyboard, gamepad, macro, mouse, system, plus optional layer tab. */
    fun displayTabs(
        allowMacro: Boolean = true,
        keyboardVisible: Boolean = true,
        mouseVisible: Boolean = true,
        gamepadVisible: Boolean = true,
        layerVisible: Boolean = false
    ): List<Tab> = buildList {
        if (keyboardVisible) add(Tab.KEYBOARD)
        if (gamepadVisible) add(Tab.GAMEPAD)
        if (allowMacro) add(Tab.MACRO)
        if (mouseVisible) add(Tab.MOUSE)
        if (layerVisible) add(Tab.LAYER)
        add(Tab.SYSTEM)
    }

    fun isTabVisible(
        tab: Tab,
        allowMacro: Boolean = true,
        keyboardVisible: Boolean = true,
        mouseVisible: Boolean = true,
        gamepadVisible: Boolean = true,
        layerVisible: Boolean = false
    ): Boolean = displayTabs(allowMacro, keyboardVisible, mouseVisible, gamepadVisible, layerVisible)
        .contains(tab)

    fun itemsForTab(tab: Tab): List<ActionItem> = when (tab) {
        Tab.KEYBOARD -> keycapItems
        Tab.GAMEPAD -> gamepadItems
        Tab.MOUSE -> mouseWheelItems
        Tab.MACRO, Tab.SYSTEM, Tab.LAYER -> emptyList()
    }

    fun tabForItem(item: ActionItem): Tab = when (item.group) {
        Group.KEYCAP -> Tab.KEYBOARD
        Group.MOUSE, Group.WHEEL -> Tab.MOUSE
        Group.GAMEPAD_FACE, Group.GAMEPAD_SHOULDER, Group.GAMEPAD_DPAD, Group.GAMEPAD_SYSTEM -> Tab.GAMEPAD
        Group.MACRO -> Tab.MACRO
        Group.SYSTEM -> Tab.SYSTEM
    }

    fun defaultItemForTab(tab: Tab): ActionItem = when (tab) {
        Tab.KEYBOARD -> defaultKeyboardItem
        Tab.GAMEPAD -> gamepadItems.first { it.tag == "g4096" }
        Tab.MACRO -> ActionItem("macro_new", "", R.string.crown_picker_tab_macro, "Macro", Group.MACRO)
        Tab.MOUSE -> mouseItems.first { it.tag == "m1" }
        Tab.SYSTEM -> emptyItem
        Tab.LAYER -> ActionItem("layer", "", R.string.crown_ctx_layer_kind, "Layer", Group.SYSTEM)
    }

    fun findByTag(tag: String?, allowMacro: Boolean = true): ActionItem? {
        val normalized = tag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return keyboardMouseItems.firstOrNull { it.tag == normalized }
            ?: gamepadItems.firstOrNull { it.tag == normalized }
            ?: when {
                Regex("k[0-9]+").matches(normalized) -> ActionItem("key_$normalized", normalized, null, normalized, Group.KEYCAP)
                normalized in listOf("LS", "RS", "g1024") -> ActionItem("gp_$normalized", normalized, null, normalized, Group.GAMEPAD_SYSTEM)
                normalized.startsWith(CrownBindingActions.MACRO_PREFIX) ->
                    if (allowMacro) {
                        ActionItem("macro", normalized, R.string.crown_picker_tab_macro, "Macro", Group.MACRO)
                    } else {
                        null
                    }
                normalized == "null" || CrownBindingActions.isRetiredLayerTag(normalized) -> emptyItem
                normalized in systemTags || normalized.startsWith("DCS:") ->
                    ActionItem("system_${normalized.substringBefore(':')}", normalized, null, normalized, Group.SYSTEM)
                else -> null
            }
    }

    val systemTags = setOf("null", "MMS", "CMS", "TPM", "MTM", "MES", "PKS", "AKS", "CSW", "DCS", "PZM", "OGM", "EMS", "MMO", "DSC")

    /**
     * Resolves the restored binding to a visible tab. Hidden devices and disallowed
     * macros never become the initial selection (including a macro [initialTag] when
     * [allowMacro] is false); they fall back to the first visible tab's default item.
     */
    fun resolveInitialSelection(
        initialTag: String?,
        allowMacro: Boolean = true,
        keyboardVisible: Boolean = true,
        mouseVisible: Boolean = true,
        gamepadVisible: Boolean = true,
        layerVisible: Boolean = false
    ): InitialSelection {
        val tabs = displayTabs(allowMacro, keyboardVisible, mouseVisible, gamepadVisible, layerVisible)
        val normalizedTag = initialTag?.trim().orEmpty()
        if (layerVisible && (
                normalizedTag.startsWith("@hold:") ||
                    normalizedTag.startsWith("@toggle:") ||
                    normalizedTag.startsWith("@switch:")
                )
        ) {
            return InitialSelection(Tab.LAYER, defaultItemForTab(Tab.LAYER))
        }
        val found = findByTag(initialTag, allowMacro)
        if (found != null) {
            val tab = tabForItem(found)
            if (tab in tabs) {
                return InitialSelection(tab, found)
            }
        }
        val fallbackTab = tabs.firstOrNull() ?: Tab.SYSTEM
        return InitialSelection(fallbackTab, defaultItemForTab(fallbackTab))
    }
}
