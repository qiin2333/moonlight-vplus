package com.limelight.binding.input.advance_setting.element

/**
 * Compact quick-bind catalog.
 *
 * Every tag below is copied verbatim from the legacy quickKeyChips list in
 * CrownFloatingToolbarController so quick-bind callbacks stay compatible with
 * ElementController.applyQuickKeyToSelected(). Items inside each group are
 * ordered common-first, then secondary.
 */
internal enum class QuickBindGroup {
    KEYBOARD,
    MOUSE,
    GAMEPAD
}

internal data class QuickBindKey(val label: String, val tag: String)

internal object CrownQuickBindCatalog {
    val keyboard: List<QuickBindKey> = listOf(
        QuickBindKey("W", "k51"),
        QuickBindKey("A", "k29"),
        QuickBindKey("S", "k47"),
        QuickBindKey("D", "k32"),
        QuickBindKey("Space", "k62"),
        QuickBindKey("Shift", "k59"),
        QuickBindKey("Ctrl", "k113"),
        QuickBindKey("Alt", "k57"),
        QuickBindKey("E", "k33"),
        QuickBindKey("F", "k34"),
        QuickBindKey("R", "k46"),
        QuickBindKey("Q", "k45"),
        QuickBindKey("C", "k31"),
        QuickBindKey("Tab", "k61"),
        QuickBindKey("Esc", "k111"),
        QuickBindKey("KB", "PKS")
    )

    val mouse: List<QuickBindKey> = listOf(
        QuickBindKey("LMB", "m1"),
        QuickBindKey("RMB", "m3"),
        QuickBindKey("MMB", "m2"),
        QuickBindKey("Wheel↑", "SU"),
        QuickBindKey("Wheel↓", "SD")
    )

    val gamepad: List<QuickBindKey> = listOf(
        QuickBindKey("GP A", "g4096"),
        QuickBindKey("GP B", "g8192"),
        QuickBindKey("GP X", "g16384"),
        QuickBindKey("GP Y", "g32768"),
        QuickBindKey("LB", "g256"),
        QuickBindKey("RB", "g512"),
        QuickBindKey("LT", "lt"),
        QuickBindKey("RT", "rt"),
        QuickBindKey("↑", "g1"),
        QuickBindKey("↓", "g2"),
        QuickBindKey("←", "g4"),
        QuickBindKey("→", "g8"),
        QuickBindKey("Start", "g16"),
        QuickBindKey("Back", "g32"),
        QuickBindKey("LS", "g64"),
        QuickBindKey("RS", "g128")
    )

    fun keys(group: QuickBindGroup): List<QuickBindKey> = when (group) {
        QuickBindGroup.KEYBOARD -> keyboard
        QuickBindGroup.MOUSE -> mouse
        QuickBindGroup.GAMEPAD -> gamepad
    }
}
