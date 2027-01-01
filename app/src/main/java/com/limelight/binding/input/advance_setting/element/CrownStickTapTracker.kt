package com.limelight.binding.input.advance_setting.element

/** Per-instance double-tap state and dead-zone reference time shared by all sticks. */
internal class CrownStickTapTracker {
    companion object {
        const val DOUBLE_TAP_TIMEOUT_MS = 350L
    }

    var lastDownTime: Long = 0L
        private set

    private var lastWasDouble = false

    /** Records a DOWN event and returns whether it completes a double tap. */
    fun onDown(eventTime: Long): Boolean {
        val isDouble = lastDownTime > 0L &&
            !lastWasDouble &&
            eventTime - lastDownTime <= DOUBLE_TAP_TIMEOUT_MS
        lastWasDouble = isDouble
        lastDownTime = eventTime
        return isDouble
    }

    fun reset() {
        lastDownTime = 0L
        lastWasDouble = false
    }
}
