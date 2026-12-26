package com.limelight.binding.input.advance_setting.element

import android.os.Handler

internal class CrownLongPress(
    private val handler: Handler,
    private val timeoutMs: Long = 3000L,
    private val onLongPress: () -> Unit
) : Runnable {
    override fun run() {
        onLongPress()
    }

    fun arm(enabled: Boolean = true) {
        handler.removeCallbacks(this)
        if (enabled) {
            handler.postDelayed(this, timeoutMs)
        }
    }

    fun cancel() {
        handler.removeCallbacks(this)
    }
}
