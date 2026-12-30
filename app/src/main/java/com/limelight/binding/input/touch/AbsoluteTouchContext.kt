package com.limelight.binding.input.touch

import android.os.Handler
import android.os.Looper
import android.view.View
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.input.MouseButtonPacket

internal class TouchButtonPressOwnership {
    private data class Press(val button: Byte, val token: Long)

    private var nextToken = 0L
    private var pressed: Press? = null

    fun press(button: Byte): Long {
        nextToken += 1
        pressed = Press(button, nextToken)
        return nextToken
    }

    fun tokenFor(button: Byte): Long? = pressed?.takeIf { it.button == button }?.token

    fun release(button: Byte, token: Long? = null): Boolean {
        val current = pressed ?: return false
        if (current.button != button || (token != null && current.token != token)) return false
        pressed = null
        return true
    }

    fun releaseOwnedButton(): Byte? = pressed?.button.also { pressed = null }
}

internal fun shouldUpdateAbsoluteTouchPosition(
    confirmedTap: Boolean,
    confirmedLongPress: Boolean,
    movedBeyondDeadZone: Boolean
): Boolean = confirmedTap || confirmedLongPress || movedBeyondDeadZone

class AbsoluteTouchContext(
    private val conn: NvConnection,
    private val actionIndex: Int,
    private var targetView: View,
    private val sendButton: (Byte, Boolean) -> Unit
) : TouchContext {
    private var lastTouchDownX = 0
    private var lastTouchDownY = 0
    private var lastTouchDownTime: Long = 0
    private var lastTouchUpX = 0
    private var lastTouchUpY = 0
    private var lastTouchUpTime: Long = 0
    private var lastTouchLocationX = 0
    private var lastTouchLocationY = 0
    private var cancelled = false
    private var confirmedLongPress = false
    private var confirmedTap = false
    private val buttonPressOwnership = TouchButtonPressOwnership()
    private var pendingLeftButtonUp: Runnable? = null

    private val handler: Handler = Handler(Looper.getMainLooper())

    private val longPressRunnable = Runnable {
        // This timer should have already expired, but cancel it just in case
        cancelTapDownTimer()

        // Switch from a left click to a right click after a long press
        confirmedLongPress = true
        if (confirmedTap) {
            releaseTouchButton(MouseButtonPacket.BUTTON_LEFT)
            confirmedTap = false
        }
        pressTouchButton(MouseButtonPacket.BUTTON_RIGHT)
    }

    private val tapDownRunnable = Runnable {
        // Start our tap
        tapConfirmed()
    }

    fun setTargetView(view: View) {
        this.targetView = view
    }

    fun hasPendingTapPulse(): Boolean = pendingLeftButtonUp != null

    /** Release a pending tap pulse now and cancel its delayed left-button-up runnable. */
    fun flushPendingTapPulse() {
        val runnable = pendingLeftButtonUp ?: return
        clearPendingLeftButtonUp()
        runnable.run()
    }

    private fun pressTouchButton(button: Byte): Long {
        val token = buttonPressOwnership.press(button)
        sendButton(button, true)
        return token
    }

    private fun releaseTouchButton(button: Byte, token: Long? = null) {
        if (buttonPressOwnership.release(button, token)) sendButton(button, false)
    }

    private fun clearPendingLeftButtonUp() {
        pendingLeftButtonUp?.let(handler::removeCallbacks)
        pendingLeftButtonUp = null
    }

    private fun scheduleLeftButtonUp(token: Long) {
        clearPendingLeftButtonUp()
        val runnable = object : Runnable {
            override fun run() {
                releaseTouchButton(MouseButtonPacket.BUTTON_LEFT, token)
                if (pendingLeftButtonUp === this) pendingLeftButtonUp = null
            }
        }
        pendingLeftButtonUp = runnable
        handler.postDelayed(runnable, 100)
    }

    override fun getActionIndex(): Int = actionIndex

    override fun touchDownEvent(eventX: Int, eventY: Int, eventTime: Long, isNewFinger: Boolean): Boolean {
        if (!isNewFinger) {
            return true
        }

        if (actionIndex == 0) {
            clearPendingLeftButtonUp()
            releaseTouchButton(MouseButtonPacket.BUTTON_LEFT)
        }

        lastTouchLocationX = eventX
        lastTouchDownX = eventX
        lastTouchLocationY = eventY
        lastTouchDownY = eventY
        lastTouchDownTime = eventTime
        cancelled = false
        confirmedTap = false
        confirmedLongPress = false

        if (actionIndex == 0) {
            startTapDownTimer()
            startLongPressTimer()
        }

        return true
    }

    private fun distanceExceeds(deltaX: Int, deltaY: Int, limit: Double): Boolean {
        return Math.sqrt(Math.pow(deltaX.toDouble(), 2.0) + Math.pow(deltaY.toDouble(), 2.0)) > limit
    }

    private fun updatePosition(eventX: Int, eventY: Int) {
        val clampedX = eventX.coerceIn(0, targetView.width)
        val clampedY = eventY.coerceIn(0, targetView.height)

        conn.sendMousePosition(
            clampedX.toShort(), clampedY.toShort(),
            targetView.width.toShort(), targetView.height.toShort()
        )
    }

    override fun touchUpEvent(eventX: Int, eventY: Int, eventTime: Long) {
        if (cancelled) {
            return
        }

        if (actionIndex == 0) {
            cancelLongPressTimer()
            cancelTapDownTimer()

            if (confirmedLongPress) {
                confirmedLongPress = false
                releaseTouchButton(MouseButtonPacket.BUTTON_RIGHT)
            } else if (confirmedTap) {
                confirmedTap = false
                releaseTouchButton(MouseButtonPacket.BUTTON_LEFT)
            } else {
                tapConfirmed()
                val token = buttonPressOwnership.tokenFor(MouseButtonPacket.BUTTON_LEFT)
                if (token != null) scheduleLeftButtonUp(token)
                confirmedTap = false
            }
        }

        lastTouchLocationX = eventX
        lastTouchUpX = eventX
        lastTouchLocationY = eventY
        lastTouchUpY = eventY
        lastTouchUpTime = eventTime
    }

    private fun startLongPressTimer() {
        cancelLongPressTimer()
        handler.postDelayed(longPressRunnable, LONG_PRESS_TIME_THRESHOLD.toLong())
    }

    private fun cancelLongPressTimer() {
        handler.removeCallbacks(longPressRunnable)
    }

    private fun startTapDownTimer() {
        cancelTapDownTimer()
        handler.postDelayed(tapDownRunnable, TOUCH_DOWN_DEAD_ZONE_TIME_THRESHOLD.toLong())
    }

    private fun cancelTapDownTimer() {
        handler.removeCallbacks(tapDownRunnable)
    }

    private fun tapConfirmed() {
        if (confirmedTap || confirmedLongPress) {
            return
        }

        confirmedTap = true
        cancelTapDownTimer()

        if (lastTouchDownTime - lastTouchUpTime > DOUBLE_TAP_TIME_THRESHOLD ||
            distanceExceeds(
                lastTouchDownX - lastTouchUpX,
                lastTouchDownY - lastTouchUpY,
                DOUBLE_TAP_DISTANCE_THRESHOLD.toDouble()
            )
        ) {
            updatePosition(lastTouchDownX, lastTouchDownY)
        }
        pressTouchButton(MouseButtonPacket.BUTTON_LEFT)
    }

    override fun touchMoveEvent(eventX: Int, eventY: Int, eventTime: Long): Boolean {
        if (cancelled) {
            return true
        }
        if (actionIndex == 0) {
            if (distanceExceeds(
                    eventX - lastTouchDownX, eventY - lastTouchDownY,
                    LONG_PRESS_DISTANCE_THRESHOLD.toDouble()
                )
            ) {
                cancelLongPressTimer()
            }
            if (shouldUpdateAbsoluteTouchPosition(
                    confirmedTap,
                    confirmedLongPress,
                    distanceExceeds(
                        eventX - lastTouchDownX,
                        eventY - lastTouchDownY,
                        TOUCH_DOWN_DEAD_ZONE_DISTANCE_THRESHOLD.toDouble()
                    )
                )
            ) {
                tapConfirmed()
                updatePosition(eventX, eventY)
            }
        } else if (actionIndex == 1) {
            conn.sendMouseHighResScroll(((eventY - lastTouchLocationY) * SCROLL_SPEED_FACTOR).toShort())
        }

        lastTouchLocationX = eventX
        lastTouchLocationY = eventY

        return true
    }

    override fun cancelTouch() {
        cancelled = true

        cancelLongPressTimer()
        cancelTapDownTimer()

        confirmedLongPress = false
        confirmedTap = false
        clearPendingLeftButtonUp()
        buttonPressOwnership.releaseOwnedButton()?.let { sendButton(it, false) }
    }

    override fun isCancelled(): Boolean = cancelled

    override fun setPointerCount(pointerCount: Int) {
        if (actionIndex == 0 && pointerCount > 1) {
            cancelTouch()
        }
    }

    companion object {
        private const val SCROLL_SPEED_FACTOR = 3

        private const val LONG_PRESS_TIME_THRESHOLD = 650
        private const val LONG_PRESS_DISTANCE_THRESHOLD = 30

        private const val DOUBLE_TAP_TIME_THRESHOLD = 250
        private const val DOUBLE_TAP_DISTANCE_THRESHOLD = 60

        private const val TOUCH_DOWN_DEAD_ZONE_TIME_THRESHOLD = 100
        private const val TOUCH_DOWN_DEAD_ZONE_DISTANCE_THRESHOLD = 20
    }
}
