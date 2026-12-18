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
