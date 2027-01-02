package com.limelight.nvstream.input

import java.util.concurrent.atomic.AtomicReference

/** Only the overlay that sent the last movement can represent the host pointer. */
internal class MousePositionOwner {
    private val owner = AtomicReference<Runnable?>()

    fun owns(overlay: Runnable) = owner.get() === overlay

    fun relativeMove(dx: Short, dy: Short) {
        if (dx.toInt() != 0 || dy.toInt() != 0) movedBy()
    }

    // Mouse packets can come from input threads. Notify the displaced overlay once,
    // even when no UI frame is otherwise pending (e.g. an external USB mouse).
    fun movedBy(overlay: Runnable? = null) {
        if (owner.get() === overlay) return
        val previous = owner.getAndSet(overlay)
        if (previous !== overlay) previous?.run()
    }

    fun release(overlay: Runnable) {
        owner.compareAndSet(overlay, null)
    }
}
