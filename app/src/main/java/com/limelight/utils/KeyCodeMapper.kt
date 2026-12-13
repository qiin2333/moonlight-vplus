package com.limelight.utils

import android.view.KeyEvent

/**
 * 翻译核心：将 Android KeyCode 映射到 Windows Virtual-Key Code 和显示名称。
 */
object KeyCodeMapper {

    // Map: Android KeyCode -> Windows Virtual-Key Code
    private val windowsKeyMap = HashMap<Int, String>()

    // Map: Android KeyCode -> Display Name
    private val displayNameMap = HashMap<Int, String>()

    // 通用 Windows 虚拟键码（VK_SHIFT/VK_CONTROL/VK_MENU）仅用于显示与反查提示；
    // 正向映射仍使用 L/R 变体，避免发送端语义改变。
    private val genericWindowsCodeDisplay = mapOf(
        "0x10" to "Shift",
        "0x11" to "Ctrl",
        "0x12" to "Alt"
    )

    init {
        // --- 字母 (A-Z) ---
        for (i in 0 until 26) {
            val androidKeyCode = KeyEvent.KEYCODE_A + i
            val letter = ('A' + i).toString()
            val windowsKeyCode = String.format("0x%02X", 0x41 + i)
            windowsKeyMap[androidKeyCode] = windowsKeyCode
            displayNameMap[androidKeyCode] = letter
        }

        // --- 数字 (0-9) ---
        for (i in 0 until 10) {
            val androidKeyCode = KeyEvent.KEYCODE_0 + i
            val number = ('0' + i).toString()
            val windowsKeyCode = String.format("0x%02X", 0x30 + i)
            windowsKeyMap[androidKeyCode] = windowsKeyCode
            displayNameMap[androidKeyCode] = number
        }

        // --- 功能键 (F1-F12) ---
        for (i in 0 until 12) {
            val androidKeyCode = KeyEvent.KEYCODE_F1 + i
            val fKey = "F${i + 1}"
            val windowsKeyCode = String.format("0x%02X", 0x70 + i)
            windowsKeyMap[androidKeyCode] = windowsKeyCode
            displayNameMap[androidKeyCode] = fKey
        }

        // --- 数字小键盘 (0-9) ---
        for (i in 0 until 10) {
            val androidKeyCode = KeyEvent.KEYCODE_NUMPAD_0 + i
            windowsKeyMap[androidKeyCode] = String.format("0x%02X", 0x60 + i)
            displayNameMap[androidKeyCode] = "Num $i"
        }

        // --- 修饰键 ---
        addMapping(KeyEvent.KEYCODE_SHIFT_LEFT, "L-Shift", "0xA0")   // VK_LSHIFT
        addMapping(KeyEvent.KEYCODE_SHIFT_RIGHT, "R-Shift", "0xA1")  // VK_RSHIFT
        addMapping(KeyEvent.KEYCODE_CTRL_LEFT, "L-Ctrl", "0xA2")     // VK_LCONTROL
        addMapping(KeyEvent.KEYCODE_CTRL_RIGHT, "R-Ctrl", "0xA3")    // VK_RCONTROL
        addMapping(KeyEvent.KEYCODE_ALT_LEFT, "L-Alt", "0xA4")       // VK_LMENU
        addMapping(KeyEvent.KEYCODE_ALT_RIGHT, "R-Alt", "0xA5")      // VK_RMENU
        addMapping(KeyEvent.KEYCODE_META_LEFT, "L-Win", "0x5B")      // VK_LWIN
        addMapping(KeyEvent.KEYCODE_META_RIGHT, "R-Win", "0x5C")     // VK_RWIN
        addMapping(KeyEvent.KEYCODE_CAPS_LOCK, "Cap", "0x14")        // VK_CAPITAL
        addMapping(KeyEvent.KEYCODE_MENU, "Menu", "0x5D")

        // --- 控制与导航键 ---
        addMapping(KeyEvent.KEYCODE_ESCAPE, "ESC", "0x1B")
        addMapping(KeyEvent.KEYCODE_ENTER, "Enter", "0x0D")
        addMapping(KeyEvent.KEYCODE_TAB, "Tab", "0x09")
        addMapping(KeyEvent.KEYCODE_DEL, "Back", "0x08") // Backspace
        addMapping(KeyEvent.KEYCODE_SPACE, "Space", "0x20")
        addMapping(KeyEvent.KEYCODE_PAGE_UP, "PgUp", "0x21")
        addMapping(KeyEvent.KEYCODE_PAGE_DOWN, "PgDn", "0x22")
        addMapping(KeyEvent.KEYCODE_MOVE_END, "End", "0x23")
        addMapping(KeyEvent.KEYCODE_MOVE_HOME, "Home", "0x24")
        addMapping(KeyEvent.KEYCODE_DPAD_LEFT, "←", "0x25")
        addMapping(KeyEvent.KEYCODE_DPAD_UP, "↑", "0x26")
        addMapping(KeyEvent.KEYCODE_DPAD_RIGHT, "→", "0x27")
        addMapping(KeyEvent.KEYCODE_DPAD_DOWN, "↓", "0x28")
        addMapping(KeyEvent.KEYCODE_INSERT, "Ins", "0x2D")
        addMapping(KeyEvent.KEYCODE_FORWARD_DEL, "Del", "0x2E") // Delete key
        addMapping(KeyEvent.KEYCODE_SYSRQ, "PrtSc", "0x2C")
        addMapping(KeyEvent.KEYCODE_SCROLL_LOCK, "ScrLk", "0x91")
        addMapping(KeyEvent.KEYCODE_BREAK, "Pause", "0x13")
        addMapping(KeyEvent.KEYCODE_NUM_LOCK, "Num Lock", "0x90")
        addMapping(KeyEvent.KEYCODE_NUMPAD_DIVIDE, "Num /", "0x6F")
        addMapping(KeyEvent.KEYCODE_NUMPAD_MULTIPLY, "Num *", "0x6A")
        addMapping(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, "Num -", "0x6D")
        addMapping(KeyEvent.KEYCODE_NUMPAD_ADD, "Num +", "0x6B")
        addMapping(KeyEvent.KEYCODE_NUMPAD_DOT, "Num .", "0x6E")

        // --- 标点符号 ---
        addMapping(KeyEvent.KEYCODE_GRAVE, "`", "0xC0")
        addMapping(KeyEvent.KEYCODE_MINUS, "-", "0xBD")
        addMapping(KeyEvent.KEYCODE_EQUALS, "=", "0xBB")
        addMapping(KeyEvent.KEYCODE_LEFT_BRACKET, "[", "0xDB")
        addMapping(KeyEvent.KEYCODE_RIGHT_BRACKET, "]", "0xDD")
        addMapping(KeyEvent.KEYCODE_BACKSLASH, "\\", "0xDC")
        addMapping(KeyEvent.KEYCODE_SEMICOLON, ";", "0xBA")
        addMapping(KeyEvent.KEYCODE_APOSTROPHE, "'", "0xDE")
        addMapping(KeyEvent.KEYCODE_COMMA, ",", "0xBC")
        addMapping(KeyEvent.KEYCODE_PERIOD, ".", "0xBE")
        addMapping(KeyEvent.KEYCODE_SLASH, "/", "0xBF")
    }

    // 辅助方法，简化添加映射的过程
    private fun addMapping(androidKeyCode: Int, name: String, windowsKeyCode: String) {
        windowsKeyMap[androidKeyCode] = windowsKeyCode
        displayNameMap[androidKeyCode] = name
    }

    /**
     * 根据 Android KeyCode 获取对应的 Windows Virtual-Key Code。
     * @param androidKeyCode Android 的 KeyEvent 常量。
     * @return 对应的 Windows 十六进制码字符串，如果找不到则返回 null。
     */
    fun getWindowsKeyCode(androidKeyCode: Int): String? {
        return windowsKeyMap[androidKeyCode]
    }

    /**
     * 根据 Android KeyCode 获取用于在UI上显示的友好名称。
     * @param androidKeyCode Android 的 KeyEvent 常量。
     * @return 对应的显示名称，如果找不到则返回 null。
     */
    fun getDisplayName(androidKeyCode: Int): String? {
        return displayNameMap[androidKeyCode]
    }

    /**
     * 根据已存储的 Windows 虚拟键码（如 "0xA2"）获取显示名称。
     * 用于特殊按键图块的组合摘要和编辑回填。
     */
    fun displayNameForWindowsCode(windowsCode: String): String? {
        genericWindowsCodeDisplay.entries
            .firstOrNull { it.key.equals(windowsCode, ignoreCase = true) }
            ?.let { return it.value }
        val androidKeyCode = androidKeyCodeForWindowsCode(windowsCode) ?: return null
        return displayNameMap[androidKeyCode]
    }

    /**
     * 根据已存储的 Windows 虚拟键码反查 Android KeyCode，找不到时返回 null。
     */
    fun androidKeyCodeForWindowsCode(windowsCode: String): Int? {
        return windowsKeyMap.entries
            .firstOrNull { it.value.equals(windowsCode, ignoreCase = true) }
            ?.key
    }
}
