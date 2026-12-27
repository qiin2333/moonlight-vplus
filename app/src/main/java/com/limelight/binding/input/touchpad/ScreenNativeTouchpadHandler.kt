package com.limelight.binding.input.touchpad

import android.view.MotionEvent
import com.limelight.nvstream.jni.MoonBridge
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Transport used by [ScreenNativeTouchpadHandler] to emit complete touchpad frames.
 * It intentionally has no dependency on the sideband transport or on a host connection
 * so the handler can be shared by branches that only speak the Sunshine touchpad protocol.
 */
interface ScreenTouchpadTransport {
    fun sendFrame(
        contacts: List<Contact>,
        widthMm: Short,
        heightMm: Short,
        buttonState: Byte
    ): Boolean

    fun cancelAll(): Boolean
}

data class Contact(
    val eventType: Byte,
    val pointerId: Int,
    val x: Float,
    val y: Float,
    val pressure: Float
)

/** One normalized pointer sample taken from a screen touch event. */
data class TouchSample(
    val pointerId: Int,
    val x: Float,
    val y: Float,
    val pressure: Float = 1f
)

/** Pure action subset consumed by [ScreenNativeTouchpadHandler.handleFrame]. */
enum class TouchFrameAction {
    DOWN,
    MOVE,
    UP,
    CANCEL
}

/**
 * Compacts wide two-thumb contacts into the host's native precision touchpad range
 * (Windows rejects two-finger gestures beyond roughly 50 mm). The first tracked contact
 * is anchored; wider followers are moved to [targetMaxDistanceMm] from the anchor while
 * retaining their own virtual offset so scrolling stays 1:1 and anchor hand-off never jumps.
 */
class ScreenTouchpadCompactor(
    private val compactWideTwoThumb: Boolean = true,
    targetMaxDistanceMm: Float = ScreenNativeTouchpadHandler.DEFAULT_TARGET_MAX_DISTANCE_MM
) {
    private val maxDistanceMm: Float = if (targetMaxDistanceMm.isFinite() && targetMaxDistanceMm > 0f) {
        targetMaxDistanceMm
    } else {
        ScreenNativeTouchpadHandler.DEFAULT_TARGET_MAX_DISTANCE_MM
    }

    private class ContactState(
        var rawX: Float,
        var rawY: Float,
        var virtualX: Float,
        var virtualY: Float,
        var distanceLimitMm: Float
    )

    private val states = LinkedHashMap<Int, ContactState>()
    private var anchorId: Int? = null

    fun reset() {
        states.clear()
        anchorId = null
    }

    fun compact(
        contacts: List<Contact>,
        widthMm: Short,
        heightMm: Short
    ): List<Contact> {
        if (contacts.isEmpty()) {
            reset()
            return emptyList()
        }
        if (!compactWideTwoThumb) {
            reset()
            return contacts.map {
                it.copy(x = clampNormalized(it.x), y = clampNormalized(it.y))
            }
        }

        val safeWidth = if (widthMm > 0) widthMm.toFloat() else ScreenNativeTouchpadHandler.FALLBACK_WIDTH_MM.toFloat()
        val safeHeight = if (heightMm > 0) heightMm.toFloat() else ScreenNativeTouchpadHandler.FALLBACK_HEIGHT_MM.toFloat()

        val presentIds = HashSet<Int>(contacts.size)
        val releaseIds = HashSet<Int>()
        for (contact in contacts) {
            presentIds.add(contact.pointerId)
            val rawX = clampNormalized(contact.x) * safeWidth
            val rawY = clampNormalized(contact.y) * safeHeight
            val existing = states[contact.pointerId]
            when (contact.eventType) {
                MoonBridge.LI_TOUCH_EVENT_DOWN -> {
                    if (existing == null) {
                        if (states.size < MAX_TRACKED_CONTACTS) {
                            states[contact.pointerId] = ContactState(rawX, rawY, rawX, rawY, maxDistanceMm)
                            if (anchorId == null) {
                                anchorId = contact.pointerId
                            }
                        }
                    } else {
                        moveState(existing, rawX, rawY)
                    }
                }

                MoonBridge.LI_TOUCH_EVENT_MOVE -> {
                    existing?.let { moveState(it, rawX, rawY) }
                }

                MoonBridge.LI_TOUCH_EVENT_UP,
                MoonBridge.LI_TOUCH_EVENT_CANCEL -> {
                    if (existing != null) {
                        moveState(existing, rawX, rawY)
                        releaseIds.add(contact.pointerId)
                    }
                }

                MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL -> {
                    releaseIds.addAll(states.keys)
                }
            }
        }

        // A full frame that no longer lists a tracked pointer means that pointer lifted.
        val liftedIds = HashSet<Int>(releaseIds)
        for (id in states.keys) {
            if (id !in presentIds) {
                liftedIds.add(id)
            }
        }
        val releasedPositions = HashMap<Int, Pair<Float, Float>>()
        for (id in liftedIds) {
            states.remove(id)?.let { releasedPositions[id] = it.virtualX to it.virtualY }
        }

        val currentAnchor = anchorId
        if (currentAnchor == null || !states.containsKey(currentAnchor)) {
            val nextAnchor = states.keys.firstOrNull()
            anchorId = nextAnchor
            if (currentAnchor != null && nextAnchor != null) {
                preserveHandoffSpacing()
            }
        }

        if (states.isEmpty()) {
            reset()
        } else if (states.size >= 2) {
            compactFollowers()
        }

        val outputs = ArrayList<Contact>(contacts.size)
        for (contact in contacts) {
            val state = states[contact.pointerId]
            val vx: Float
            val vy: Float
            if (state != null) {
                vx = state.virtualX
                vy = state.virtualY
            } else {
                val released = releasedPositions[contact.pointerId]
                if (released != null) {
                    vx = released.first
                    vy = released.second
                } else {
                    vx = clampNormalized(contact.x) * safeWidth
                    vy = clampNormalized(contact.y) * safeHeight
                }
            }
            val normalizedX = (vx / safeWidth).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
            val normalizedY = (vy / safeHeight).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
            if (state != null) {
                state.virtualX = normalizedX * safeWidth
                state.virtualY = normalizedY * safeHeight
            }
            outputs.add(contact.copy(x = normalizedX, y = normalizedY))
        }
        return outputs
    }

    private fun moveState(state: ContactState, rawX: Float, rawY: Float) {
        val deltaX = rawX - state.rawX
        val deltaY = rawY - state.rawY
        state.rawX = rawX
        state.rawY = rawY
        state.virtualX += deltaX
        state.virtualY += deltaY
    }

    private fun preserveHandoffSpacing() {
        val anchor = states[anchorId] ?: return
        for ((id, state) in states) {
            if (id == anchorId) continue
            val distance = kotlin.math.hypot(
                state.virtualX - anchor.virtualX,
                state.virtualY - anchor.virtualY
            )
            state.distanceLimitMm = if (distance.isFinite()) {
                max(maxDistanceMm, distance)
            } else {
                maxDistanceMm
            }
        }
    }

    private fun compactFollowers() {
        val anchor = states[anchorId] ?: return
        for ((id, state) in states) {
            if (id == anchorId) continue
            val limitMm = state.distanceLimitMm
            var dx = state.virtualX - anchor.virtualX
            var dy = state.virtualY - anchor.virtualY
            val distance = kotlin.math.hypot(dx, dy)
            if (distance > limitMm) {
                val scale = limitMm / distance
                dx *= scale
                dy *= scale
                state.virtualX = anchor.virtualX + dx
                state.virtualY = anchor.virtualY + dy
            }

            val rawDx = state.rawX - anchor.rawX
            val rawDy = state.rawY - anchor.rawY
            val rawDistance = kotlin.math.hypot(rawDx, rawDy)
            if (rawDistance > MIN_RAW_DISTANCE_MM) {
                val alignment = dx * rawDx + dy * rawDy
                if (alignment <= 0f) {
                    // The physical fingers still keep this order, so do not let their
                    // virtual positions cross while pinching past the compacted spacing.
                    val separation = min(limitMm, min(MIN_SEPARATION_MM, rawDistance))
                    val ux = rawDx / rawDistance
                    val uy = rawDy / rawDistance
                    state.virtualX = anchor.virtualX + ux * separation
                    state.virtualY = anchor.virtualY + uy * separation
                }
            }
        }
    }

    private fun clampNormalized(value: Float): Float =
        if (!value.isFinite()) 0f else value.coerceIn(0f, 1f)

    companion object {
        private const val MAX_TRACKED_CONTACTS = 5
        private const val MIN_SEPARATION_MM = 0.5f
        private const val MIN_RAW_DISTANCE_MM = 0.0001f
    }
}

/**
 * Core handler for the screen-as-native-precision-touchpad mode.
 * It forwards complete pointer frames to a [ScreenTouchpadTransport] and performs no
 * local mouse, wheel, click or gesture emulation.
 */
class ScreenNativeTouchpadHandler(
    compactWideTwoThumb: Boolean = true,
    targetMaxDistanceMm: Float = DEFAULT_TARGET_MAX_DISTANCE_MM
) {
    private val compactor = ScreenTouchpadCompactor(compactWideTwoThumb, targetMaxDistanceMm)
    private val active = LinkedHashMap<Int, TouchSample>()
    private var releaseFailure = false

    fun handleMotionEvent(
        event: MotionEvent,
        viewWidthPx: Int,
        viewHeightPx: Int,
        xdpi: Float,
        ydpi: Float,
        transport: ScreenTouchpadTransport
    ): Boolean {
        val (widthMm, heightMm) = computePhysicalSizeMm(viewWidthPx, viewHeightPx, xdpi, ydpi)
        val buttonState = touchpadButtonState(event)
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionIndex !in 0 until event.pointerCount) {
                    return false
                }
                handleFrame(
                    action = TouchFrameAction.DOWN,
                    samples = extractSamples(event, null, viewWidthPx, viewHeightPx),
                    widthMm = widthMm,
                    heightMm = heightMm,
                    transport = transport,
                    actionPointerId = event.getPointerId(event.actionIndex),
                    buttonState = buttonState
                )
            }

            MotionEvent.ACTION_MOVE -> {
                var handled = true
                for (historyIndex in 0 until event.historySize) {
                    val samples = extractSamples(event, historyIndex, viewWidthPx, viewHeightPx)
                    handled = handleMoveSamples(samples, widthMm, heightMm, buttonState, transport) && handled
                }
                val samples = extractSamples(event, null, viewWidthPx, viewHeightPx)
                handleMoveSamples(samples, widthMm, heightMm, buttonState, transport) && handled
            }

            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_UP -> {
                if (event.actionIndex !in 0 until event.pointerCount) {
                    return false
                }
                handleFrame(
                    action = TouchFrameAction.UP,
                    samples = extractSamples(event, null, viewWidthPx, viewHeightPx),
                    widthMm = widthMm,
                    heightMm = heightMm,
                    transport = transport,
                    actionPointerId = event.getPointerId(event.actionIndex),
                    buttonState = buttonState,
                    canceled = (event.flags and MotionEvent.FLAG_CANCELED) != 0
                )
            }

            MotionEvent.ACTION_CANCEL -> cancelAll(transport)

            else -> false
        }
    }

    /**
     * Pure frame entry point. [samples] is the complete raw pointer list for the event;
     * [actionPointerId] identifies the changed pointer for DOWN/UP actions.
     */
    fun handleFrame(
        action: TouchFrameAction,
        samples: List<TouchSample>,
        widthMm: Short,
        heightMm: Short,
        transport: ScreenTouchpadTransport,
        actionPointerId: Int = -1,
        buttonState: Byte = 0,
        canceled: Boolean = false
    ): Boolean = when (action) {
        TouchFrameAction.DOWN -> handleDownSamples(
            samples, actionPointerId, widthMm, heightMm, buttonState, transport
        )

        TouchFrameAction.MOVE -> handleMoveSamples(samples, widthMm, heightMm, buttonState, transport)

        TouchFrameAction.UP -> handleUpSamples(
            samples, actionPointerId, canceled, widthMm, heightMm, buttonState, transport
        )

        TouchFrameAction.CANCEL -> cancelAll(transport)
    }

    fun cancelAll(transport: ScreenTouchpadTransport): Boolean {
        reset()
        return transport.cancelAll()
    }

    fun reset() {
        active.clear()
        compactor.reset()
        releaseFailure = false
    }

    internal fun consumeReleaseFailure(): Boolean {
        val result = releaseFailure
        releaseFailure = false
        return result
    }

    private fun handleDownSamples(
        samples: List<TouchSample>,
        actionPointerId: Int,
        widthMm: Short,
        heightMm: Short,
        buttonState: Byte,
        transport: ScreenTouchpadTransport
    ): Boolean {
        val incoming = samplesById(samples)
        updateActiveFrom(incoming)

        val newSample = incoming[actionPointerId]
        var accepted = false
        if (newSample != null && actionPointerId !in active && active.size < MAX_TOUCHPAD_CONTACTS) {
            active[actionPointerId] = newSample
            accepted = true
        }
        if (active.isEmpty()) {
            return false
        }

        val contacts = ArrayList<Contact>(active.size)
        if (accepted && newSample != null) {
            contacts.add(
                Contact(
                    MoonBridge.LI_TOUCH_EVENT_DOWN,
                    actionPointerId,
                    newSample.x,
                    newSample.y,
                    newSample.pressure
                )
            )
        }
        for ((id, sample) in active) {
            if (accepted && id == actionPointerId) {
                continue
            }
            contacts.add(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, id, sample.x, sample.y, sample.pressure)
            )
        }
        return sendContacts(contacts, widthMm, heightMm, buttonState, transport)
    }

    private fun handleMoveSamples(
        samples: List<TouchSample>,
        widthMm: Short,
        heightMm: Short,
        buttonState: Byte,
        transport: ScreenTouchpadTransport
    ): Boolean {
        if (active.isEmpty()) {
            return false
        }
        updateActiveFrom(samplesById(samples))
        val contacts = ArrayList<Contact>(active.size)
        for ((id, sample) in active) {
            contacts.add(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, id, sample.x, sample.y, sample.pressure)
            )
        }
        return sendContacts(contacts, widthMm, heightMm, buttonState, transport)
    }

    private fun handleUpSamples(
        samples: List<TouchSample>,
        actionPointerId: Int,
        canceled: Boolean,
        widthMm: Short,
        heightMm: Short,
        buttonState: Byte,
        transport: ScreenTouchpadTransport
    ): Boolean {
        if (active.isEmpty()) {
            return false
        }
        updateActiveFrom(samplesById(samples))

        val lifted = active[actionPointerId]
        val contacts = ArrayList<Contact>(active.size)
        for ((id, sample) in active) {
            if (id == actionPointerId) {
                continue
            }
            contacts.add(
                Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, id, sample.x, sample.y, sample.pressure)
            )
        }
        if (lifted != null) {
            val eventType = if (canceled) {
                MoonBridge.LI_TOUCH_EVENT_CANCEL
            } else {
                MoonBridge.LI_TOUCH_EVENT_UP
            }
            contacts.add(Contact(eventType, actionPointerId, lifted.x, lifted.y, lifted.pressure))
        }
        if (contacts.isEmpty()) {
            return false
        }

        val handled = sendContacts(contacts, widthMm, heightMm, buttonState, transport)
        if (lifted != null) {
            if (handled) {
                active.remove(actionPointerId)
            } else {
                // A failed release frame ends this sequence: drop all local contacts so no
                // residual MOVE/UP frames are emitted while the pending cleanup is retried.
                reset()
                releaseFailure = true
            }
        }
        return handled
    }

    private fun updateActiveFrom(incoming: Map<Int, TouchSample>) {
        for (id in active.keys.toList()) {
            val sample = incoming[id]
            if (sample != null) {
                active[id] = sample
            }
        }
    }

    private fun sendContacts(
        rawContacts: List<Contact>,
        widthMm: Short,
        heightMm: Short,
        buttonState: Byte,
        transport: ScreenTouchpadTransport
    ): Boolean {
        val contacts = compactor.compact(rawContacts, widthMm, heightMm)
        if (contacts.isEmpty()) {
            return false
        }
        return transport.sendFrame(contacts, widthMm, heightMm, buttonState)
    }

    private fun samplesById(samples: List<TouchSample>): Map<Int, TouchSample> {
        val result = HashMap<Int, TouchSample>(samples.size)
        for (sample in samples) {
            result[sample.pointerId] = TouchSample(
                pointerId = sample.pointerId,
                x = clampNormalized(sample.x),
                y = clampNormalized(sample.y),
                pressure = clampPressure(sample.pressure)
            )
        }
        return result
    }

    private fun extractSamples(
        event: MotionEvent,
        historyIndex: Int?,
        viewWidthPx: Int,
        viewHeightPx: Int
    ): List<TouchSample> {
        val count = event.pointerCount
        if (count <= 0) {
            return emptyList()
        }
        val samples = ArrayList<TouchSample>(count)
        for (index in 0 until count) {
            val rawX = if (historyIndex == null) {
                event.getX(index)
            } else {
                event.getHistoricalX(index, historyIndex)
            }
            val rawY = if (historyIndex == null) {
                event.getY(index)
            } else {
                event.getHistoricalY(index, historyIndex)
            }
            val pressure = if (historyIndex == null) {
                event.getPressure(index)
            } else {
                event.getHistoricalPressure(index, historyIndex)
            }
            samples.add(
                TouchSample(
                    pointerId = event.getPointerId(index),
                    x = normalizeAxis(rawX, viewWidthPx),
                    y = normalizeAxis(rawY, viewHeightPx),
                    pressure = clampPressure(pressure)
                )
            )
        }
        return samples
    }

    companion object {
        const val MAX_TOUCHPAD_CONTACTS = 5
        const val FALLBACK_WIDTH_MM = 120
        const val FALLBACK_HEIGHT_MM = 70
        const val MIN_SIZE_MM = 40
        const val MAX_SIZE_MM = 200
        const val DEFAULT_TARGET_MAX_DISTANCE_MM = 36.0f

        fun computePhysicalSizeMm(
            viewWidthPx: Int,
            viewHeightPx: Int,
            xdpi: Float,
            ydpi: Float
        ): Pair<Short, Short> {
            if (viewWidthPx <= 0 || viewHeightPx <= 0 ||
                !xdpi.isFinite() || !ydpi.isFinite() || xdpi <= 0f || ydpi <= 0f
            ) {
                return FALLBACK_WIDTH_MM.toShort() to FALLBACK_HEIGHT_MM.toShort()
            }
            var widthMm = viewWidthPx.toFloat() * 25.4f / xdpi
            var heightMm = viewHeightPx.toFloat() * 25.4f / ydpi
            if (!widthMm.isFinite() || !heightMm.isFinite() || widthMm <= 0f || heightMm <= 0f) {
                return FALLBACK_WIDTH_MM.toShort() to FALLBACK_HEIGHT_MM.toShort()
            }

            val maxDimension = max(widthMm, heightMm)
            if (maxDimension > MAX_SIZE_MM) {
                val scale = MAX_SIZE_MM / maxDimension
                widthMm *= scale
                heightMm *= scale
            }
            val minDimension = min(widthMm, heightMm)
            if (minDimension < MIN_SIZE_MM) {
                val scale = MIN_SIZE_MM / minDimension
                widthMm *= scale
                heightMm *= scale
            }

            widthMm = widthMm.coerceIn(MIN_SIZE_MM.toFloat(), MAX_SIZE_MM.toFloat())
            heightMm = heightMm.coerceIn(MIN_SIZE_MM.toFloat(), MAX_SIZE_MM.toFloat())
            val width = widthMm.roundToInt().coerceIn(MIN_SIZE_MM, MAX_SIZE_MM).toShort()
            val height = heightMm.roundToInt().coerceIn(MIN_SIZE_MM, MAX_SIZE_MM).toShort()
            return width to height
        }

        private fun touchpadButtonState(event: MotionEvent): Byte {
            var state = 0
            if ((event.buttonState and MotionEvent.BUTTON_PRIMARY) != 0) {
                state = state or MoonBridge.SS_TOUCHPAD_BUTTON_PRIMARY.toInt()
            }
            return state.toByte()
        }

        private fun normalizeAxis(value: Float, sizePx: Int): Float {
            if (sizePx <= 0 || !value.isFinite()) {
                return 0f
            }
            return (value / sizePx).coerceIn(0f, 1f)
        }

        private fun clampNormalized(value: Float): Float =
            if (!value.isFinite()) 0f else value.coerceIn(0f, 1f)

        private fun clampPressure(value: Float): Float =
            if (!value.isFinite()) 0f else value.coerceIn(0f, 1f)
    }
}

/** Top-level convenience mirror of [ScreenNativeTouchpadHandler.computePhysicalSizeMm]. */
fun computePhysicalSizeMm(
    viewWidthPx: Int,
    viewHeightPx: Int,
    xdpi: Float,
    ydpi: Float
): Pair<Short, Short> = ScreenNativeTouchpadHandler.computePhysicalSizeMm(
    viewWidthPx,
    viewHeightPx,
    xdpi,
    ydpi
)
