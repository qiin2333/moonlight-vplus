package com.limelight.binding.input

import kotlin.math.hypot
import kotlin.math.roundToInt

enum class StylusMouseButton { PRIMARY, SECONDARY }

/** Timer abstraction so the mouse gesture state machine is JVM-testable. */
interface StylusTimerScheduler {
    fun schedule(token: String, delayMs: Long, action: () -> Unit)
    fun cancel(token: String)
}

/** Host-side effects of the mouse mapping mode. Coordinates are stream-view pixels. */
interface StylusMouseSink {
    fun moveMouse(x: Int, y: Int)
    fun setButton(button: StylusMouseButton, down: Boolean)
    fun hapticFeedback()
}

/** Quantize a normalized stream coordinate to a valid pixel inside the stream view. */
internal fun normalizedToStreamPixel(normalized: FloatArray, width: Int, height: Int): IntArray {
    if (width <= 0 || height <= 0 || normalized.size < 2) return intArrayOf(0, 0)
    val maxX = (width - 1).coerceAtLeast(0)
    val maxY = (height - 1).coerceAtLeast(0)
    return intArrayOf(
        (normalized[0].coerceIn(0f, 1f) * maxX).roundToInt().coerceIn(0, maxX),
        (normalized[1].coerceIn(0f, 1f) * maxY).roundToInt().coerceIn(0, maxY)
    )
}

/**
 * Tracks the fallback AbsoluteTouchContext contact separately from its 100 ms post-tap
 * left-button release pulse, so a new contact or releaseAll can preempt/clean up the pulse
 * even after the pen has already lifted.
 */
internal class StylusFallbackTouchState {
    var contactActive: Boolean = false
        private set
    var tapPulsePending: Boolean = false
        private set

    fun onDown() {
        tapPulsePending = false
        contactActive = true
    }

    fun onUp(pulsePendingAfterUp: Boolean) {
        contactActive = false
        tapPulsePending = pulsePendingAfterUp
    }

    fun onCancel() {
        contactActive = false
        tapPulsePending = false
    }

    fun hasPendingPulse(): Boolean = tapPulsePending
}

/**
 * Mouse-mode gesture state machine for TOOL_TYPE_STYLUS / TOOL_TYPE_ERASER.
 *
 * Phases:
 * - IDLE: no pen contact; hover moves the cursor and pending click pulses may still be running.
 * - PENDING: pen down within touchSlop; waiting for drag or the long-press timer.
 * - DRAG: pen moved past touchSlop; PRIMARY is held until UP.
 * - RIGHT: long press fired (SECONDARY down -> short pulse up); rest of this contact is consumed.
 *
 * Pending click pulses (35ms left / 40ms right) are always flushed synchronously before a new
 * gesture event or a releaseAll, so fast double taps and tap-then-drag never lose their UP.
 */
class StylusMouseGesture(
    private val sink: StylusMouseSink,
    private val scheduler: StylusTimerScheduler,
    private val touchSlopPx: Float,
    private val longPressMs: Long = DEFAULT_LONG_PRESS_MS,
    private val leftClickPulseMs: Long = DEFAULT_LEFT_CLICK_PULSE_MS,
    private val rightClickPulseMs: Long = DEFAULT_RIGHT_CLICK_PULSE_MS,
    private val log: (String) -> Unit = {}
) {
    enum class Phase { IDLE, PENDING, DRAG, RIGHT }

    var phase: Phase = Phase.IDLE
        private set

    private var downX = 0
    private var downY = 0
    private var leftDown = false
    private var rightDown = false
    private var pendingLeftUp = false
    private var pendingRightUp = false

    val isLeftDown: Boolean get() = leftDown
    val isRightDown: Boolean get() = rightDown
    val hasActiveState: Boolean
        get() = phase != Phase.IDLE || leftDown || rightDown || pendingLeftUp || pendingRightUp

    fun onHover(x: Int, y: Int) {
        if (phase == Phase.IDLE) {
            // Release any pending click pulse before moving the cursor so the pulse
            // cannot turn into an unintended drag.
            flushAllButtons("hover_preempt")
            sink.moveMouse(x, y)
        }
    }

    fun onDown(x: Int, y: Int) {
        // A new contact preempts any pending click pulse or stuck button from the previous contact.
        flushAllButtons("new_down")
        scheduler.cancel(TOKEN_LONG_PRESS)
        phase = Phase.PENDING
        downX = x
        downY = y
        sink.moveMouse(x, y)
        scheduler.schedule(TOKEN_LONG_PRESS, longPressMs) { onLongPress() }
    }

    fun onMove(x: Int, y: Int) {
        when (phase) {
            Phase.PENDING -> {
                val distance = hypot((x - downX).toDouble(), (y - downY).toDouble())
                if (distance > touchSlopPx) {
                    scheduler.cancel(TOKEN_LONG_PRESS)
                    flushAllButtons("drag_start")
                    phase = Phase.DRAG
                    // Press at the original down point before moving to the current position,
                    // so a fast pen flick cannot start the drag after an overshoot.
                    sink.moveMouse(downX, downY)
                    pressPrimary("drag_start")
                    sink.moveMouse(x, y)
                    log("drag_start")
                }
            }
            Phase.DRAG -> sink.moveMouse(x, y)
            Phase.RIGHT -> {
                // Ignore movement after right-click trigger; prevents accidental left clicks.
            }
            Phase.IDLE -> {
                // Stray move without a pen down; ignore.
            }
        }
    }

    fun onUp(x: Int, y: Int) {
        scheduler.cancel(TOKEN_LONG_PRESS)
        when (phase) {
            Phase.PENDING -> {
                // Flush any previous pulse before the new click is issued.
                flushAllButtons("tap_preempt")
                sink.moveMouse(x, y)
                pressPrimary("tap")
                pendingLeftUp = true
                scheduler.schedule(TOKEN_LEFT_UP, leftClickPulseMs) {
                    if (pendingLeftUp) releaseButton(StylusMouseButton.PRIMARY, "tap_pulse_done")
                }
                log("click_left")
            }
            Phase.DRAG -> {
                sink.moveMouse(x, y)
                releaseButton(StylusMouseButton.PRIMARY, "drag_end")
                log("drag_end")
            }
            Phase.RIGHT -> {
                // If the short right pulse is still pending, release it immediately on pen up.
                releaseButton(StylusMouseButton.SECONDARY, "right_release_on_up")
                log("right_end")
            }
            Phase.IDLE -> {
                // Late UP after releaseAll/cancel: only make sure no button is left held.
                flushAllButtons("stray_up")
            }
        }
        phase = Phase.IDLE
    }

    fun onCancel() {
        releaseAll("cancel")
    }

    fun releaseAll(reason: String = "release_all") {
        val hadState = hasActiveState
        scheduler.cancel(TOKEN_LONG_PRESS)
        flushAllButtons(reason)
        phase = Phase.IDLE
        if (hadState) log("release_all:$reason")
    }

    private fun onLongPress() {
        if (phase != Phase.PENDING) return
        flushAllButtons("long_press_preempt")
        phase = Phase.RIGHT
        sink.hapticFeedback()
        pressSecondary("long_press")
        pendingRightUp = true
        scheduler.schedule(TOKEN_RIGHT_UP, rightClickPulseMs) {
            if (pendingRightUp) releaseButton(StylusMouseButton.SECONDARY, "right_pulse_done")
        }
        log("long_press_right")
    }

    private fun pressPrimary(reason: String) {
        if (!leftDown) {
            sink.setButton(StylusMouseButton.PRIMARY, true)
            leftDown = true
        }
        log("left_down:$reason")
    }

    private fun pressSecondary(reason: String) {
        if (!rightDown) {
            sink.setButton(StylusMouseButton.SECONDARY, true)
            rightDown = true
        }
        log("right_down:$reason")
    }

    private fun flushAllButtons(reason: String) {
        if (pendingLeftUp || leftDown) releaseButton(StylusMouseButton.PRIMARY, reason)
        if (pendingRightUp || rightDown) releaseButton(StylusMouseButton.SECONDARY, reason)
    }

    private fun releaseButton(button: StylusMouseButton, reason: String) {
        when (button) {
            StylusMouseButton.PRIMARY -> {
                if (pendingLeftUp) {
                    scheduler.cancel(TOKEN_LEFT_UP)
                    pendingLeftUp = false
                }
                if (leftDown) {
                    sink.setButton(StylusMouseButton.PRIMARY, false)
                    leftDown = false
                    log("left_up:$reason")
                }
            }
            StylusMouseButton.SECONDARY -> {
                if (pendingRightUp) {
                    scheduler.cancel(TOKEN_RIGHT_UP)
                    pendingRightUp = false
                }
                if (rightDown) {
                    sink.setButton(StylusMouseButton.SECONDARY, false)
                    rightDown = false
                    log("right_up:$reason")
                }
            }
        }
    }

    companion object {
        const val DEFAULT_LONG_PRESS_MS = 450L
        const val DEFAULT_LEFT_CLICK_PULSE_MS = 35L
        const val DEFAULT_RIGHT_CLICK_PULSE_MS = 40L
        private const val TOKEN_LONG_PRESS = "long_press"
        private const val TOKEN_LEFT_UP = "left_up"
        private const val TOKEN_RIGHT_UP = "right_up"
    }
}
