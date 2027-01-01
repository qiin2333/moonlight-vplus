package com.limelight.binding.input.advance_setting.element

/**
 * Pure press-source ownership for one DigitalCommonButton.
 *
 * The direct touch and every slide-in source hold their own entry. Releasing one
 * source never releases another source, and clearing returns the sources in
 * reverse press order so the caller can release every handler exactly once.
 */
internal class CrownSlideContacts {
    private val heldSources = LinkedHashSet<Any>()

    val isHeld: Boolean
        get() = heldSources.isNotEmpty()

    val heldCount: Int
        get() = heldSources.size

    fun isHeldBy(source: Any): Boolean = heldSources.contains(source)

    fun activeSources(): List<Any> = heldSources.toList()

    /** Returns true when [source] became newly held. */
    fun press(source: Any): Boolean = heldSources.add(source)

    /** Returns true when [source] was held and has now been removed. */
    fun release(source: Any): Boolean = heldSources.remove(source)

    /** Removes all sources and returns them in reverse press order. */
    fun clear(): List<Any> {
        if (heldSources.isEmpty()) return emptyList()
        val released = heldSources.toList().asReversed()
        heldSources.clear()
        return released
    }
}

/**
 * Tracks which targets one direct-touch source currently slides over.
 * [update] reports targets that left and targets that entered so callers can
 * release stale slide contacts before pressing new ones.
 */
internal class CrownSlideTracker<T> {
    private val targets = LinkedHashSet<T>()

    val activeTargets: List<T>
        get() = targets.toList()

    class Delta<E>(val entered: List<E>, val left: List<E>)

    /** A canvas contains each view once. Unchanged MOVE events need no delta or snapshot. */
    fun matchesDistinct(hits: List<T>): Boolean {
        if (hits.size != targets.size) return false
        for (i in hits.indices) if (hits[i] !in targets) return false
        return true
    }

    fun update(desired: Collection<T>): Delta<T> {
        val desiredSet = LinkedHashSet(desired)
        val left = targets.filter { it !in desiredSet }
        for (target in left) {
            targets.remove(target)
        }
        val entered = ArrayList<T>()
        for (target in desiredSet) {
            if (targets.add(target)) {
                entered.add(target)
            }
        }
        return Delta(entered, left)
    }

    fun clear(): List<T> {
        if (targets.isEmpty()) return emptyList()
        val removed = targets.toList()
        targets.clear()
        return removed
    }
}

/**
 * Ordered press/release ownership for DigitalCombineButton slots.
 *
 * Press callbacks run inside the session they started. If a callback synchronously
 * resets the session (for example EMS leaves Normal mode and ElementController
 * cancels active input), the remaining slots are not pressed. Release always only
 * touches slots that were actually pressed, in reverse press order.
 */
internal class CrownCombineSlots {
    private val activeSlots = ArrayList<Int>()
    private var sessionEpoch = 0L

    val isHolding: Boolean
        get() = activeSlots.isNotEmpty()

    fun activeSlots(): List<Int> = activeSlots.toList()

    fun pressInOrder(
        slots: List<Int>,
        canContinue: () -> Boolean = { true },
        hasHandler: (Int) -> Boolean = { true },
        send: (Int, Boolean) -> Unit
    ) {
        val epoch = sessionEpoch
        for (slot in slots) {
            if (epoch != sessionEpoch || !canContinue()) return
            if (!hasHandler(slot)) continue
            activeSlots.add(slot)
            send(slot, true)
            if (epoch != sessionEpoch) return
        }
    }

    fun releaseAll(send: (Int, Boolean) -> Unit) {
        if (activeSlots.isEmpty()) return
        sessionEpoch++
        val released = activeSlots.toList().asReversed()
        activeSlots.clear()
        for (slot in released) {
            send(slot, false)
        }
    }
}

/**
 * Pure latch state for DigitalSwitchButton. ACTION_CANCEL and releaseLatchedInput
 * both clear the visual/key lock through the same transition.
 */
internal class CrownSwitchLatch {
    var isLatched: Boolean = false
        private set

    /** Returns true when the latch is now on, false when it toggled off. */
    fun toggle(): Boolean {
        isLatched = !isLatched
        return isLatched
    }

    /** Clears the latch synchronously. Returns true when it was previously latched. */
    fun clear(): Boolean {
        if (!isLatched) return false
        isLatched = false
        return true
    }
}
