package com.limelight.binding.input

/**
 * MotionEvent action constants mirrored locally so the mixed-pointer splitting logic
 * can be unit-tested on the JVM without Android framework stubs.
 */
internal object StylusMotionActions {
    const val DOWN = 0
    const val UP = 1
    const val MOVE = 2
    const val CANCEL = 3
    const val POINTER_DOWN = 5
    const val POINTER_UP = 6
    const val POINTER_INDEX_SHIFT = 8
}

internal data class FingerOnlyAction(val actionMasked: Int, val actionIndex: Int)

/**
 * Compute the action for a finger-only MotionEvent after removing stylus/eraser pointers.
 *
 * - Returns null when the event must not be forwarded to the finger pipeline.
 * - A POINTER_DOWN/POINTER_UP that leaves a single finger becomes DOWN/UP, so the
 *   finger pipeline never gets a dangling POINTER_UP without a prior finger DOWN.
 * - A stylus pointer entering/leaving while fingers stay down produces no finger state change.
 */
internal fun computeFingerOnlyAction(
    actionMasked: Int,
    actionIndex: Int,
    pointerCount: Int,
    isStylusPointer: (Int) -> Boolean
): FingerOnlyAction? {
    if (pointerCount <= 0) return null
    val safeActionIndex = if (actionIndex in 0 until pointerCount) actionIndex else 0
    var fingerCount = 0
    for (i in 0 until pointerCount) {
        if (!isStylusPointer(i)) fingerCount++
    }
    if (fingerCount <= 0) return null

    fun fingerIndexBefore(index: Int): Int {
        var count = 0
        for (i in 0 until index) {
            if (!isStylusPointer(i)) count++
        }
        return count
    }

    return when (actionMasked) {
        StylusMotionActions.DOWN -> {
            if (isStylusPointer(safeActionIndex)) null else FingerOnlyAction(StylusMotionActions.DOWN, 0)
        }
        StylusMotionActions.POINTER_DOWN -> {
            if (isStylusPointer(safeActionIndex)) {
                // Stylus pointer added while fingers are already down; finger state is unchanged.
                null
            } else {
                val newIndex = fingerIndexBefore(safeActionIndex)
                if (fingerCount == 1) {
                    // First finger contact from the finger pipeline's point of view.
                    FingerOnlyAction(StylusMotionActions.DOWN, 0)
                } else {
                    FingerOnlyAction(StylusMotionActions.POINTER_DOWN, newIndex)
                }
            }
        }
        StylusMotionActions.POINTER_UP -> {
            if (isStylusPointer(safeActionIndex)) {
                // Stylus lifted while fingers remain; finger pipeline keeps its contacts.
                null
            } else {
                val newIndex = fingerIndexBefore(safeActionIndex)
                if (fingerCount == 1) {
                    // Last remaining finger: must be ACTION_UP, not POINTER_UP.
                    FingerOnlyAction(StylusMotionActions.UP, 0)
                } else {
                    FingerOnlyAction(StylusMotionActions.POINTER_UP, newIndex)
                }
            }
        }
        StylusMotionActions.UP -> {
            if (isStylusPointer(safeActionIndex)) null else FingerOnlyAction(StylusMotionActions.UP, 0)
        }
        StylusMotionActions.MOVE -> FingerOnlyAction(StylusMotionActions.MOVE, 0)
        StylusMotionActions.CANCEL -> FingerOnlyAction(StylusMotionActions.CANCEL, 0)
        else -> null
    }
}

/** Mirrors android.view.MotionEvent.FLAG_CANCELED for JVM unit tests. */
internal const val STYLUS_MOTION_FLAG_CANCELED = 0x00000020

/** True when an UP / POINTER_UP event is actually a canceled gesture. */
internal fun isCanceledUpAction(actionMasked: Int, flags: Int): Boolean =
    (actionMasked == StylusMotionActions.UP || actionMasked == StylusMotionActions.POINTER_UP) &&
        (flags and STYLUS_MOTION_FLAG_CANCELED) != 0

/**
 * Only a canceled UP/POINTER_UP whose action pointer is the stylus/eraser should cancel the
 * mapped pen state. A canceled finger POINTER_UP in a mixed event belongs to the finger pipeline.
 */
internal fun isCanceledStylusUpAction(
    actionMasked: Int,
    flags: Int,
    actionPointerIsStylus: Boolean
): Boolean = actionPointerIsStylus && isCanceledUpAction(actionMasked, flags)

/**
 * Tracks native touch pointers whose DOWN send failed transiently and must be retried before
 * any MOVE can be delivered. Pointers without a delivered DOWN must skip UP/cancel sends.
 */
internal class NativeTouchDownRetryState {
    private val pending = LinkedHashSet<Int>()

    fun markDownFailed(androidPointerId: Int) {
        pending.add(androidPointerId)
    }

    fun needsDownRetry(androidPointerId: Int): Boolean = pending.contains(androidPointerId)

    fun onDownSent(androidPointerId: Int) {
        pending.remove(androidPointerId)
    }

    fun clear(androidPointerId: Int) {
        pending.remove(androidPointerId)
    }

    /** Returns true when this pointer's UP must be skipped (its DOWN never reached the host). */
    fun onPointerUp(androidPointerId: Int): Boolean = pending.remove(androidPointerId)

    fun pendingPointerIds(): List<Int> = pending.toList()

    fun clear() {
        pending.clear()
    }
}

internal enum class NativeTouchMoveStep { RETRY_DOWN, MOVE }

internal fun nativeTouchMoveSteps(needsDownRetry: Boolean): List<NativeTouchMoveStep> =
    if (needsDownRetry) {
        listOf(NativeTouchMoveStep.RETRY_DOWN, NativeTouchMoveStep.MOVE)
    } else {
        listOf(NativeTouchMoveStep.MOVE)
    }

internal fun nativeTouchCancelHostIds(
    activeHostIds: List<Int>,
    pendingDownHostIds: Collection<Int>
): List<Int> = activeHostIds.filter { it !in pendingDownHostIds }

/** Mirrors MoonBridge.LI_ERR_UNSUPPORTED without loading native code in JVM tests. */
internal const val STYLUS_LI_ERR_UNSUPPORTED = -5501

internal enum class StylusTouchSendOutcome { SENT, UNSUPPORTED, FAILED }

/** Classify LiSendTouchEvent's return value (0 = queued, LI_ERR_UNSUPPORTED = protocol gap). */
internal fun classifyTouchSendOutcome(result: Int): StylusTouchSendOutcome = when (result) {
    0 -> StylusTouchSendOutcome.SENT
    STYLUS_LI_ERR_UNSUPPORTED -> StylusTouchSendOutcome.UNSUPPORTED
    else -> StylusTouchSendOutcome.FAILED
}

sealed class PanZoomTouchCancellation {
    object CancelAll : PanZoomTouchCancellation()
    data class CancelPointers(val pointerIds: List<Int>) : PanZoomTouchCancellation()
}

/**
 * When the stylus owns active native touch contacts, cancelling three-finger pan/zoom must not
 * broadcast CANCEL_ALL (which would also kill stylus host pointers); cancel only finger pointers.
 */
internal fun computePanZoomTouchCancellation(
    fingerPointerIds: Collection<Int>,
    stylusHostPointerIds: Collection<Int>
): PanZoomTouchCancellation =
    if (stylusHostPointerIds.isEmpty()) {
        PanZoomTouchCancellation.CancelAll
    } else {
        PanZoomTouchCancellation.CancelPointers(fingerPointerIds.distinct())
    }

/** Route a split finger-only event to an owned gesture first, then to the core handler. */
internal inline fun <T> dispatchFilteredFingerEvent(
    filteredEvent: T,
    handleOwnedGesture: (T) -> Boolean,
    handleCore: (T) -> Boolean
): Boolean = if (handleOwnedGesture(filteredEvent)) true else {
    handleCore(filteredEvent)
    true
}

/**
 * Selects historical sample indices in strictly ascending eventTime order for replay before the
 * current sample. Non-monotonic samples (<= previous selected time) and samples not earlier than
 * the current event time are skipped so MotionEvent.addBatch cannot receive bad timestamps.
 */
internal fun selectAscendingHistoryIndices(
    historyTimes: LongArray,
    currentEventTime: Long
): IntArray {
    val selected = ArrayList<Int>(historyTimes.size)
    var lastTime = Long.MIN_VALUE
    for (index in historyTimes.indices) {
        val time = historyTimes[index]
        if (time <= lastTime || time >= currentEventTime) continue
        selected.add(index)
        lastTime = time
    }
    return selected.toIntArray()
}

/**
 * Allocates non-negative host pointer IDs for the stylus touch channel starting well above
 * normal Android finger pointer IDs so the two never collide on the host.
 */
class StylusPointerIdAllocator(private val base: Int = STYLUS_HOST_POINTER_BASE) {
    private val ids = LinkedHashMap<Int, Int>()
    private var next = base

    fun acquire(androidPointerId: Int): Int = ids.getOrPut(androidPointerId) {
        val allocated = next
        next += 1
        allocated
    }

    fun activeFor(androidPointerId: Int): Int? = ids[androidPointerId]

    fun release(androidPointerId: Int): Int? = ids.remove(androidPointerId)

    fun activeIds(): List<Int> = ids.values.toList()

    fun clear(): List<Int> {
        val active = ids.values.toList()
        ids.clear()
        return active
    }

    fun reset() {
        ids.clear()
        next = base
    }

    companion object {
        /** Android normally uses pointer IDs in the 0..31 range. */
        const val STYLUS_HOST_POINTER_BASE = 100
    }
}
