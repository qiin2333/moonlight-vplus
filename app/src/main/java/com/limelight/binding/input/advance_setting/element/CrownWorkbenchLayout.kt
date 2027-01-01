package com.limelight.binding.input.advance_setting.element

/**
 * Pure geometry helpers for the Crown workbench shell (Phase 0 -> S1).
 *
 * Keeping the dock/collapse math here makes it cheap to verify with plain JVM
 * unit tests while the view layer stays a thin adapter.
 */
object CrownWorkbenchLayout {
    const val INSPECTOR_WIDTH_DP = 320
    const val ADD_PANEL_WIDTH_DP = 320

    /**
     * The contextual quick bar docks on the side opposite the selected element:
     * element on the left half -> bar on the right edge; element on the right
     * half (or exactly centered) -> bar on the left edge.
     */
    fun shouldDockRight(selectedCenterX: Float, hostWidth: Int): Boolean =
        selectedCenterX <= hostWidth / 2f

    fun dockedLeft(hostWidth: Int, barWidth: Int, dockRight: Boolean): Int =
        if (dockRight) (hostWidth - barWidth).coerceAtLeast(0) else 0

    fun centeredTop(hostHeight: Int, barHeight: Int): Int =
        ((hostHeight - barHeight) / 2).coerceAtLeast(0)

    fun collapsedTranslationY(collapsed: Boolean, barHeight: Int): Float =
        if (collapsed) -barHeight.toFloat() else 0f

    fun peekVisible(collapsed: Boolean, inspectorOpen: Boolean): Boolean =
        collapsed && !inspectorOpen

    fun topBarVisible(inspectorOpen: Boolean): Boolean = !inspectorOpen
}
