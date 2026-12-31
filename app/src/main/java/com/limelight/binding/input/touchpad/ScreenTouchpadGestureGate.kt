package com.limelight.binding.input.touchpad

internal const val SCREEN_TOUCHPAD_MIN_KEYBOARD_FINGERS = 3
internal const val SCREEN_TOUCHPAD_MAX_KEYBOARD_FINGERS = 10

/**
 * Whether the current gesture may route to the Screen Native Touchpad even while the manual
 * touch override (local pan/zoom) flag is set. Full control bypasses the local override;
 * without full control the existing override keeps owning the gesture.
 */
internal fun screenTouchpadRouteAllowed(
    fullControl: Boolean,
    touchOverrideEnabled: Boolean
): Boolean = fullControl || !touchOverrideEnabled

/**
 * Pure-JVM input router for the Screen Native Touchpad route.
 *
 * It decides whether an incoming touch event should be forwarded to the host touchpad
 * transport, held while an N-finger keyboard tap is still possible, replayed in order,
 * handed to the local three-finger pan/zoom gesture, canceled, or swallowed. It never
 * touches Android classes, MotionEvent instances or transport implementations.
 */
internal enum class ScreenTouchpadGateAction {
    DOWN,
    POINTER_DOWN,
    MOVE,
    POINTER_UP,
    UP,
    CANCEL,
    OTHER
}

internal enum class ScreenTouchpadGateCommand {
    /** Forward the current event immediately. */
    PASS_THROUGH,

    /** Buffer the current event and wait for movement/timeout/lift. */
    PENDING,

    /** Replay buffered events in order; there is no current event to forward. */
    REPLAY,

    /** Replay buffered events in order, then forward the current event. */
    REPLAY_AND_PASS,

    /** Hand the current event to ThreeFingerPanZoomGesture.tryStart. */
    TAKEOVER,

    /** Discard buffered events, cancel host contacts, consume the event and leave the route. */
    CANCEL,

    /** Tap detected: discard buffered events, cancel host contacts, swallow until final UP. */
    CANCEL_AND_SWALLOW,

    /** Consume the current event without forwarding. */
    CONSUME,

    /** Consume the final lift and toggle the local keyboard once. */
    CONSUME_TOGGLE_KEYBOARD
}

internal class ScreenTouchpadGateInput {
    var action: ScreenTouchpadGateAction = ScreenTouchpadGateAction.OTHER
    var eventTime: Long = 0L
    var pointerCount: Int = 0
    var flagsCanceled: Boolean = false
    var fullControl: Boolean = false
    var keyboardFingers: Int = 0
    var panZoomEnabled: Boolean = false
    var slop: Float = 0f
    var pointerIds: IntArray = IntArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
    var x: FloatArray = FloatArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
    var y: FloatArray = FloatArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
    var historySize: Int = 0
    var historyX: Array<FloatArray> = Array(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS) { FloatArray(0) }
    var historyY: Array<FloatArray> = Array(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS) { FloatArray(0) }

    fun ensurePointerCapacity(count: Int) {
        if (count <= pointerIds.size && count <= x.size && count <= y.size) return
        val capacity = maxOf(count, SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
        pointerIds = IntArray(capacity)
        x = FloatArray(capacity)
        y = FloatArray(capacity)
    }

    fun ensureHistoryCapacity(count: Int, history: Int) {
        ensurePointerCapacity(count)
        if (historyX.size < count) {
            historyX = Array(count) { FloatArray(0) }
            historyY = Array(count) { FloatArray(0) }
        }
        for (i in 0 until count) {
            if (historyX[i].size < history) {
                historyX[i] = FloatArray(history)
                historyY[i] = FloatArray(history)
            }
        }
    }

    fun setPointers(ids: IntArray, xs: FloatArray, ys: FloatArray) {
        require(ids.size == xs.size && ids.size == ys.size)
        ensurePointerCapacity(ids.size)
        ids.copyInto(pointerIds)
        xs.copyInto(x)
        ys.copyInto(y)
        pointerCount = ids.size
    }
}

internal class ScreenTouchpadGestureGate(
    private val tapTimeoutMs: Long = KEYBOARD_TAP_TIMEOUT_MS,
    private val maxPendingFrames: Int = MAX_PENDING_FRAMES
) {
    private enum class State { IDLE, PENDING, COMMITTED, SWALLOW }

    private var state = State.IDLE
    private var downTime = 0L
    private var pendingFrames = 0
    private var toggleKeyboardOnUp = false
    private var startCount = 0
    private val startIds = IntArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS) { -1 }
    private val startX = FloatArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
    private val startY = FloatArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
    private val sampleCurrentIndex = IntArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
    private val sampleDx = FloatArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
    private val sampleDy = FloatArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
    private val sampleDistSq = FloatArray(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)

    val isPending: Boolean
        get() = state == State.PENDING

    val isSwallowing: Boolean
        get() = state == State.SWALLOW

    fun reset() {
        state = State.IDLE
        downTime = 0L
        pendingFrames = 0
        toggleKeyboardOnUp = false
        startCount = 0
    }

    fun decide(input: ScreenTouchpadGateInput): ScreenTouchpadGateCommand {
        val action = input.action
        val count = input.pointerCount
        val canceledFlag = input.flagsCanceled

        if (input.fullControl) {
            if (state != State.IDLE) reset()
            return ScreenTouchpadGateCommand.PASS_THROUGH
        }

        if (input.panZoomEnabled) {
            if (state != State.IDLE) reset()
            return if (action == ScreenTouchpadGateAction.POINTER_DOWN && count >= 3) {
                ScreenTouchpadGateCommand.TAKEOVER
            } else {
                ScreenTouchpadGateCommand.PASS_THROUGH
            }
        }

        if (state == State.SWALLOW) {
            return when (action) {
                ScreenTouchpadGateAction.CANCEL -> {
                    reset()
                    ScreenTouchpadGateCommand.CONSUME
                }

                ScreenTouchpadGateAction.UP -> {
                    if (toggleKeyboardOnUp && remainingContactExceedsExtreme(input)) {
                        toggleKeyboardOnUp = false
                    }
                    val toggle = toggleKeyboardOnUp && !canceledFlag &&
                        isWithinTapWindow(input.eventTime)
                    reset()
                    if (toggle) {
                        ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD
                    } else {
                        ScreenTouchpadGateCommand.CONSUME
                    }
                }

                else -> {
                    if (canceledFlag ||
                        action == ScreenTouchpadGateAction.POINTER_DOWN ||
                        action == ScreenTouchpadGateAction.DOWN
                    ) {
                        toggleKeyboardOnUp = false
                    } else if (toggleKeyboardOnUp &&
                        (action == ScreenTouchpadGateAction.MOVE ||
                            action == ScreenTouchpadGateAction.POINTER_UP) &&
                        remainingContactExceedsExtreme(input)
                    ) {
                        toggleKeyboardOnUp = false
                    }
                    ScreenTouchpadGateCommand.CONSUME
                }
            }
        }

        val required = input.keyboardFingers
        if (required !in SCREEN_TOUCHPAD_MIN_KEYBOARD_FINGERS..SCREEN_TOUCHPAD_MAX_KEYBOARD_FINGERS) {
            if (state != State.IDLE) reset()
            return ScreenTouchpadGateCommand.PASS_THROUGH
        }

        when (state) {
            State.IDLE -> {
                if (action != ScreenTouchpadGateAction.POINTER_DOWN || count != required) {
                    return ScreenTouchpadGateCommand.PASS_THROUGH
                }
                if (!hasValidStartPointers(input, count)) {
                    swallowPending(toggle = false)
                    return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                }
                beginPending(input)
                return ScreenTouchpadGateCommand.PENDING
            }

            State.PENDING -> {
                when (action) {
                    ScreenTouchpadGateAction.DOWN,
                    ScreenTouchpadGateAction.CANCEL -> {
                        reset()
                        return ScreenTouchpadGateCommand.CANCEL
                    }

                    ScreenTouchpadGateAction.POINTER_DOWN -> {
                        if (canceledFlag) {
                            swallowPending(toggle = false)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        if (!hasValidExtraPointerInput(input)) {
                            swallowPending(toggle = false)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        // An extra finger arrived: commit the original N-finger sequence first.
                        commitPending()
                        return ScreenTouchpadGateCommand.REPLAY_AND_PASS
                    }

                    ScreenTouchpadGateAction.MOVE -> {
                        if (canceledFlag) {
                            swallowPending(toggle = false)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        val movement = evaluateMovement(input)
                        if ((movement and MOVEMENT_ABNORMAL) != 0) {
                            swallowPending(toggle = false)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        if ((movement and MOVEMENT_SLIDE) != 0) {
                            commitPending()
                            return ScreenTouchpadGateCommand.REPLAY_AND_PASS
                        }
                        if ((movement and MOVEMENT_EXTREME) != 0) {
                            swallowPending(toggle = false)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        if (timedOut(input.eventTime)) {
                            commitPending()
                            return ScreenTouchpadGateCommand.REPLAY_AND_PASS
                        }
                        // High sample rates can exceed the pending budget without moving:
                        // discard the excess small move and keep waiting for lift/timeout/slop.
                        if (pendingFrames >= maxPendingFrames) {
                            return ScreenTouchpadGateCommand.CONSUME
                        }
                        pendingFrames++
                        return ScreenTouchpadGateCommand.PENDING
                    }

                    ScreenTouchpadGateAction.POINTER_UP -> {
                        if (canceledFlag) {
                            swallowPending(toggle = false)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        val movement = evaluateMovement(input)
                        if ((movement and MOVEMENT_ABNORMAL) != 0) {
                            swallowPending(toggle = false)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        if ((movement and MOVEMENT_SLIDE) != 0) {
                            commitPending()
                            return ScreenTouchpadGateCommand.REPLAY_AND_PASS
                        }
                        if ((movement and MOVEMENT_EXTREME) != 0) {
                            swallowPending(toggle = false)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        if (isWithinTapWindow(input.eventTime)) {
                            swallowPending(toggle = true)
                            return ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW
                        }
                        commitPending()
                        return ScreenTouchpadGateCommand.REPLAY_AND_PASS
                    }

                    ScreenTouchpadGateAction.UP -> {
                        if (canceledFlag) {
                            reset()
                            return ScreenTouchpadGateCommand.CANCEL
                        }
                        val movement = evaluateMovement(input)
                        if ((movement and (MOVEMENT_ABNORMAL or MOVEMENT_EXTREME)) != 0) {
                            // UP is the final lift with no tail left to swallow; reset so the
                            // next gesture starts clean instead of being consumed.
                            reset()
                            return ScreenTouchpadGateCommand.CANCEL
                        }
                        commitPending()
                        return ScreenTouchpadGateCommand.REPLAY_AND_PASS
                    }

                    else -> {
                        reset()
                        return ScreenTouchpadGateCommand.CANCEL
                    }
                }
            }

            State.COMMITTED -> {
                if (action == ScreenTouchpadGateAction.DOWN) {
                    reset()
                    return decide(input)
                }
                if (action == ScreenTouchpadGateAction.UP || action == ScreenTouchpadGateAction.CANCEL) {
                    reset()
                }
                return ScreenTouchpadGateCommand.PASS_THROUGH
            }

            State.SWALLOW -> {
                // Handled above; kept exhaustive for the compiler.
                reset()
                return ScreenTouchpadGateCommand.CONSUME
            }
        }
    }

    /** Returns [ScreenTouchpadGateCommand.REPLAY] when a pending tap timed out with no MOVE. */
    fun onTimeout(now: Long): ScreenTouchpadGateCommand? {
        if (state != State.PENDING) return null
        if (now - downTime < tapTimeoutMs) return null
        commitPending()
        return ScreenTouchpadGateCommand.REPLAY
    }

    private fun beginPending(input: ScreenTouchpadGateInput) {
        state = State.PENDING
        downTime = input.eventTime
        pendingFrames = 1
        toggleKeyboardOnUp = false
        startCount = input.pointerCount.coerceAtMost(SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS)
        for (i in 0 until startCount) {
            startIds[i] = input.pointerIds[i]
            startX[i] = input.x[i]
            startY[i] = input.y[i]
        }
    }

    private fun commitPending() {
        state = State.COMMITTED
        pendingFrames = 0
        startCount = 0
    }

    private fun swallowPending(toggle: Boolean) {
        state = State.SWALLOW
        pendingFrames = 0
        if (!toggle) {
            startCount = 0
        }
        toggleKeyboardOnUp = toggle
    }

    private fun timedOut(eventTime: Long): Boolean = eventTime - downTime >= tapTimeoutMs

    private fun isWithinTapWindow(eventTime: Long): Boolean =
        eventTime - downTime in 0 until tapTimeoutMs

    private fun hasPointerData(input: ScreenTouchpadGateInput, count: Int): Boolean =
        input.pointerIds.size >= count && input.x.size >= count && input.y.size >= count

    private fun hasValidStartPointers(input: ScreenTouchpadGateInput, count: Int): Boolean {
        if (!hasPointerData(input, count)) return false
        for (i in 0 until count) {
            val x = input.x[i]
            val y = input.y[i]
            if (!x.isFinite() || !y.isFinite()) return false
            val id = input.pointerIds[i]
            for (j in 0 until i) {
                if (input.pointerIds[j] == id) return false
            }
        }
        return true
    }

    private fun hasValidExtraPointerInput(input: ScreenTouchpadGateInput): Boolean {
        val count = input.pointerCount
        if (count <= startCount || !hasPointerData(input, count)) return false
        for (i in 0 until count) {
            val x = input.x[i]
            val y = input.y[i]
            if (!x.isFinite() || !y.isFinite()) return false
            val id = input.pointerIds[i]
            for (j in 0 until i) {
                if (input.pointerIds[j] == id) return false
            }
        }
        for (s in 0 until startCount) {
            val id = startIds[s]
            var found = false
            for (i in 0 until count) {
                if (input.pointerIds[i] == id) {
                    found = true
                    break
                }
            }
            if (!found) return false
        }
        return true
    }

    /**
     * Checks the still-active pointers during SWALLOW against their original N-finger
     * down positions by pointerId. Any remaining pointer beyond the extreme threshold
     * (> 3 * slop) revokes the pending keyboard toggle.
     */
    private fun remainingContactExceedsExtreme(input: ScreenTouchpadGateInput): Boolean {
        val count = input.pointerCount
        if (count <= 0) return false
        if (startCount <= 0 || !hasPointerData(input, count)) return true
        val history = input.historySize
        if (history < 0) return true
        val slop = if (input.slop.isFinite() && input.slop > 0f) input.slop else 0f
        val tripleSlopSq = slop * slop * 9f
        for (i in 0 until count) {
            val id = input.pointerIds[i]
            var startIndex = -1
            for (s in 0 until startCount) {
                if (startIds[s] == id) {
                    startIndex = s
                    break
                }
            }
            if (startIndex < 0) return true
            val x = input.x[i]
            val y = input.y[i]
            if (!x.isFinite() || !y.isFinite()) return true
            val dx = x - startX[startIndex]
            val dy = y - startY[startIndex]
            val distSq = dx * dx + dy * dy
            if (!distSq.isFinite() || distSq > tripleSlopSq) return true
            if (history > 0) {
                if (i >= input.historyX.size || i >= input.historyY.size) return true
                if (input.historyX[i].size < history || input.historyY[i].size < history) {
                    return true
                }
                for (h in 0 until history) {
                    val hx = input.historyX[i][h]
                    val hy = input.historyY[i][h]
                    if (!hx.isFinite() || !hy.isFinite()) return true
                    val hDx = hx - startX[startIndex]
                    val hDy = hy - startY[startIndex]
                    val hDistSq = hDx * hDx + hDy * hDy
                    if (!hDistSq.isFinite() || hDistSq > tripleSlopSq) return true
                }
            }
        }
        return false
    }

    /**
     * Classifies the pending gesture from per-sample pointer positions. Every sample
     * (each history frame and the current frame) is evaluated independently, with
     * pointers aligned to the N-finger start by pointerId so asynchronous offsets
     * can never be combined into a multi-finger slide.
     */
    private fun evaluateMovement(input: ScreenTouchpadGateInput): Int {
        val count = input.pointerCount
        if (startCount <= 0 || count != startCount || !hasPointerData(input, count)) {
            return MOVEMENT_ABNORMAL
        }
        for (s in 0 until startCount) {
            val id = startIds[s]
            var found = -1
            for (i in 0 until count) {
                if (input.pointerIds[i] == id) {
                    if (found >= 0) return MOVEMENT_ABNORMAL
                    found = i
                }
            }
            if (found < 0) return MOVEMENT_ABNORMAL
            sampleCurrentIndex[s] = found
        }
        val history = input.historySize
        if (history < 0) return MOVEMENT_ABNORMAL
        if (history > 0) {
            for (s in 0 until startCount) {
                val i = sampleCurrentIndex[s]
                if (i >= input.historyX.size || i >= input.historyY.size) return MOVEMENT_ABNORMAL
                if (input.historyX[i].size < history || input.historyY[i].size < history) {
                    return MOVEMENT_ABNORMAL
                }
            }
        }

        val slop = if (input.slop.isFinite() && input.slop > 0f) input.slop else 0f
        val slopSq = slop * slop
        val doubleSlopSq = slopSq * 4f
        val tripleSlopSq = slopSq * 9f
        var hasExtreme = false
        var hasSlide = false

        // -1 is the current sample; 0 until history are historical samples in order.
        for (sample in -1 until history) {
            for (s in 0 until startCount) {
                val i = sampleCurrentIndex[s]
                val x: Float
                val y: Float
                if (sample < 0) {
                    x = input.x[i]
                    y = input.y[i]
                } else {
                    x = input.historyX[i][sample]
                    y = input.historyY[i][sample]
                }
                if (!x.isFinite() || !y.isFinite()) return MOVEMENT_ABNORMAL
                val dx = x - startX[s]
                val dy = y - startY[s]
                val distSq = dx * dx + dy * dy
                if (!distSq.isFinite()) return MOVEMENT_ABNORMAL
                sampleDx[s] = dx
                sampleDy[s] = dy
                sampleDistSq[s] = distSq
            }

            var movedCount = 0
            for (s in 0 until startCount) {
                val distSq = sampleDistSq[s]
                if (distSq > tripleSlopSq) hasExtreme = true
                if (distSq > slopSq) movedCount++
            }
            if (movedCount >= 2) {
                sampleLoop@ for (a in 0 until startCount - 1) {
                    val distASq = sampleDistSq[a]
                    if (distASq <= slopSq) continue
                    for (b in a + 1 until startCount) {
                        val distBSq = sampleDistSq[b]
                        if (distBSq <= slopSq) continue
                        val dot = sampleDx[a] * sampleDx[b] + sampleDy[a] * sampleDy[b]
                        val product = distASq * distBSq
                        val aligned = dot > 0f && 4f * dot * dot >= product
                        val outward = distASq > doubleSlopSq && distBSq > doubleSlopSq &&
                            dot < 0f && 4f * dot * dot >= product
                        if (aligned || outward) {
                            hasSlide = true
                            break@sampleLoop
                        }
                    }
                }
            }
        }

        if (hasSlide) return MOVEMENT_SLIDE
        if (hasExtreme) return MOVEMENT_EXTREME
        return MOVEMENT_NORMAL
    }

    companion object {
        const val KEYBOARD_TAP_TIMEOUT_MS = 300L
        const val MAX_PENDING_FRAMES = 64

        private const val MOVEMENT_NORMAL = 0
        private const val MOVEMENT_ABNORMAL = 1
        private const val MOVEMENT_EXTREME = 2
        private const val MOVEMENT_SLIDE = 4
    }
}

internal const val SCREEN_TOUCHPAD_MAX_TRACKED_POINTERS = 16
