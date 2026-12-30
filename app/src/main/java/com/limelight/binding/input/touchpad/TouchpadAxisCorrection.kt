package com.limelight.binding.input.touchpad

import com.limelight.binding.input.MouseAxisCorrection

/**
 * Re-maps touchpad coordinates for hardware that reports its axes rotated by a quarter turn.
 */
internal object TouchpadAxisCorrection {
    /**
     * Some tablet keyboards report a rightward swipe as growing Y and an upward swipe as
     * growing X. Sending (y, 1 - x) restores the host's axis order. For movement deltas this
     * is the same quarter turn as [com.limelight.binding.input.MouseAxisCorrection.ROTATE_270].
     */
    fun apply(x: Float, y: Float, enabled: Boolean): Pair<Float, Float> =
        if (enabled) y to (1f - x) else x to y

    /** The host scales pointer travel from the reported size, so the size must follow the swap. */
    fun deviceSizeMm(widthMm: Int, heightMm: Int, enabled: Boolean): Pair<Int, Int> =
        if (enabled) heightMm to widthMm else widthMm to heightMm

    /**
     * Turn for relative movement. Hosts without touchpad contacts (Windows 10) only receive
     * mouse deltas, so the tablet pad needs its own turn there while a separate mouse keeps
     * [mouse].
     */
    fun forRelativeMovement(role: TouchpadRole, enabled: Boolean, mouse: MouseAxisCorrection): MouseAxisCorrection =
        if (enabled && role == TouchpadRole.TABLET) MouseAxisCorrection.ROTATE_270 else mouse
}
