package com.limelight.nvstream.input

import java.util.concurrent.atomic.AtomicReference

/** Only the overlay that sent the last movement can represent the host pointer. */
internal class MousePositionOwner {
    private val owner = AtomicReference<Runnable?>()

    fun owns(overlay: Runnable) = owner.get() === overlay

    // The evdev and UI threads must publish ownership and enqueue the native
    // packet in the same order. Keep view reads and release independent of I/O.
    inline fun sendRelative(dx: Short, dy: Short, send: () -> Unit) = synchronized(this) {
        if (dx.toInt() != 0 || dy.toInt() != 0) clear()
        send()
    }

    inline fun sendPosition(overlay: Runnable?, send: () -> Unit) = synchronized(this) {
        setOwner(overlay)
        send()
    }

    fun clear() = setOwner(null)

    // Mouse packets can come from input threads. Notify the displaced overlay once,
    // even when no UI frame is otherwise pending (e.g. an external USB mouse).
    private fun setOwner(overlay: Runnable?) {
        if (owner.get() === overlay) return
        val previous = owner.getAndSet(overlay)
        if (previous !== overlay) previous?.run()
    }

    fun release(overlay: Runnable) {
        owner.compareAndSet(overlay, null)
    }
}
