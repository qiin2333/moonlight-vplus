package com.limelight.nvstream.input

import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** Keep the hotspot in video coordinates across rotation, resizing and zoom. */
internal class OverlayMousePosition {
    private var x = 0.5f
    private var y = 0.5f

    fun pixelX(width: Int) = (x * (width - 1).coerceAtLeast(0)).roundToInt()
    fun pixelY(height: Int) = (y * (height - 1).coerceAtLeast(0)).roundToInt()

    fun reset() {
        x = 0.5f
        y = 0.5f
    }

    fun remember(px: Int, py: Int, width: Int, height: Int) {
        if (width <= 1 || height <= 1) return reset()
        // Match the native absolute mouse packet's inclusive last pixel.
        x = (px.toFloat() / (width - 1)).coerceIn(0f, 1f)
        y = (py.toFloat() / (height - 1)).coerceIn(0f, 1f)
    }

    fun move(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite()) return
        x = (x + dx).coerceIn(0f, 1f)
        y = (y + dy).coerceIn(0f, 1f)
    }
}

/** Only the overlay that sent the last movement can represent the host pointer. */
internal class MousePositionOwner {
    private val owner = AtomicReference<Runnable?>()
    private val position = OverlayMousePosition()

    fun owns(overlay: Runnable) = owner.get() === overlay

    // The evdev and UI threads must publish ownership and enqueue the native
    // packet in the same order. Keep view reads and release independent of I/O.
    inline fun sendRelative(dx: Short, dy: Short, send: () -> Unit) = synchronized(this) {
        if (dx.toInt() != 0 || dy.toInt() != 0) {
            clear()
            position.reset() // Host acceleration makes the resulting position unknowable.
        }
        send()
    }

    inline fun sendAbsolute(x: Short, y: Short, width: Short, height: Short, send: () -> Unit) = synchronized(this) {
        clear()
        position.remember(x.toInt(), y.toInt(), width.toInt(), height.toInt())
        send()
    }

    inline fun sendOverlayMove(
        overlay: Runnable, dx: Float, dy: Float, send: (OverlayMousePosition) -> Unit
    ) = synchronized(this) {
        position.move(dx, dy)
        setOwner(overlay)
        send(position)
    }

    fun readOverlayPosition(overlay: Runnable, width: Int, height: Int, point: FloatArray): Boolean {
        if (!owns(overlay)) return false
        point[0] = position.pixelX(width).toFloat()
        point[1] = position.pixelY(height).toFloat()
        // An external move revokes ownership before changing either coordinate.
        return owns(overlay)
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
