package com.limelight

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.limelight.nvstream.jni.MoonBridge

/** A locally captured tip must not resume a host stroke midway through a contact. */
internal class PenContacts {
    private val down = mutableSetOf<Int>()
    private val draining = mutableSetOf<Int>()

    fun draining(id: Int) = id in draining

    fun begin(id: Int) {
        down.add(id)
        draining.remove(id)
    }

    fun claim(id: Int) {
        if (id in down) draining.add(id)
    }

    fun claimAll(triggerId: Int, releasePointer: (Int) -> Unit) {
        // CANCEL_ALL retires every tip, even when the initiating pen is hovering.
        // Their UP events will be consumed, so release compatibility clicks now.
        draining.addAll(down)
        releasePointer(triggerId)
        for (id in down) if (id != triggerId) releasePointer(id)
    }

    fun consume(id: Int, owned: Boolean): Boolean {
        if (owned) claim(id)
        // Activation can claim this tip even if another pen owns the wheel.
        return owned || draining(id)
    }

    fun end(id: Int) {
        down.remove(id)
        draining.remove(id)
    }

    fun cancel(id: Int?, offline: Boolean) {
        // Device removal and session teardown cannot deliver a matching tip-up.
        if (id != null) end(id)
        else if (offline) {
            down.clear()
            draining.clear()
        }
    }
}

/** Stream side of the standalone pen bindings. Does not construct a Crown controller. */
internal class PenStream(
    private val game: Game,
    private val normalize: (View?, MotionEvent, Int) -> FloatArray,
    private val releasePointer: (Int) -> Unit
) {
    private data class Owner(val id: Int, val side: Int)
    private data class Point(val root: View, val x: Float, val y: Float, val nx: Float, val ny: Float)

    private val settings = PenSettings(game)
    private val buttons = PenButtons(::edge).apply { bindings = settings.load() }
    private val points = mutableMapOf<Int, Point>()
    private val events = PenEvents(buttons) { id -> points.remove(id) }
    private val pending = mutableMapOf<Owner, PenBinding>()
    private val contacts = PenContacts()
    private var wheelOwner: Owner? = null
    private var wheelOrigin: Point? = null
    private var wheel: PenWheel? = null
    private var disconnected = false
    private val handler = Handler(Looper.getMainLooper())
    private val taps = mutableMapOf<Owner, Runnable>()

    fun reload() { buttons.bindings = settings.load() }

    fun key(event: KeyEvent): Boolean {
        val side = event.penSide() ?: return false
        if (!buttons.shouldTrackKey(event.deviceId, side)) return false
        return events.key(event, side, game.acceptsPenBindings())
    }

    private fun local(id: Int) = wheelOwner?.id == id || buttons.mouse(id)

    /** null means the local wheel or mouse drag owns this sample. */
    fun motion(view: View?, event: MotionEvent): Int? {
        val id = event.deviceId
        if (buttons.bindings.all { it.type == PenType.NATIVE } && !buttons.tracking(id) && !contacts.draining(id)) return event.buttonState
        val enabled = game.acceptsPenBindings()
        val action = event.actionMasked
        val index = (0 until event.pointerCount).firstOrNull {
            event.getToolType(it) == MotionEvent.TOOL_TYPE_STYLUS || event.getToolType(it) == MotionEvent.TOOL_TYPE_ERASER
        } ?: return event.buttonState
        val contact = index == event.actionIndex
        if (contact && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN)) {
            contacts.begin(id)
        }
        val owned = local(id) || contacts.draining(id)
        points.remove(id)
        if (enabled && view != null && action != MotionEvent.ACTION_CANCEL && action != MotionEvent.ACTION_HOVER_EXIT &&
            (owned || buttons.bindings.any { it.type == PenType.WHEEL || it.usesMouse })) {
            val root = view.rootView
            val target = game.activeStreamView
            if (target != null && target.width > 0 && target.height > 0 && root.width > 0 && root.height > 0) {
                val (nx, ny) = normalize(view, event, index)
                val location = IntArray(2)
                view.getLocationInWindow(location)
                val point = Point(root, location[0] + event.getX(index) * view.scaleX,
                    location[1] + event.getY(index) * view.scaleY, nx, ny)
                points[id] = point
                if (wheelOwner?.id == id) wheel?.move(point.x, point.y)
                if (buttons.mouse(id)) position(point)
            }
        }

        val filtered = events.motion(event, enabled)
        if (enabled && pending.isNotEmpty()) {
            for (side in 0..1) {
                val owner = Owner(id, side)
                pending[owner]?.let { begin(owner, it) }
            }
        }
        val consume = contacts.consume(id, owned || local(id))
        if (action == MotionEvent.ACTION_CANCEL ||
            (contact && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP))) {
            contacts.end(id)
        }
        return if (consume) null else filtered
    }

    private fun position(point: Point): Boolean {
        val target = game.activeStreamView ?: return false
        if (target.width <= 0 || target.height <= 0 || !point.nx.isFinite() || !point.ny.isFinite()) return false
        game.conn?.sendMousePosition(
            (point.nx * target.width).toInt().toShort(), (point.ny * target.height).toInt().toShort(),
            target.width.toShort(), target.height.toShort()
        ) ?: return false
        return true
    }

    fun cancelHostPens(triggerId: Int): Boolean {
        contacts.claimAll(triggerId, releasePointer)
        return game.conn?.sendPenEvent(
            MoonBridge.LI_TOUCH_EVENT_CANCEL_ALL, MoonBridge.LI_TOOL_TYPE_UNKNOWN, 0,
            0f, 0f, 0f, 0f, 0f, MoonBridge.LI_ROT_UNKNOWN, MoonBridge.LI_TILT_UNKNOWN
        ) != MoonBridge.LI_ERR_UNSUPPORTED
    }

    private fun begin(owner: Owner, binding: PenBinding) {
        if (binding.type == PenType.WHEEL || binding.usesMouse) {
            val point = points[owner.id]
            if (point == null) {
                pending[owner] = binding
                return
            }
            pending.remove(owner)
            cancelHostPens(owner.id)
            if (binding.type == PenType.WHEEL) {
                if (wheelOwner == null) {
                    wheelOwner = owner
                    wheelOrigin = point
                    wheel = PenWheel(point.root, point.x, point.y, binding.sectors())
                }
                return
            }
            if (!position(point)) return
        }
        game.conn?.pressPenKeys(owner, binding.payload)
    }

    private fun edge(id: Int, side: Int, binding: PenBinding, edge: PenEdge) {
        if (binding.type == PenType.NATIVE) return
        val owner = Owner(id, side)
        if (edge == PenEdge.DOWN) {
            taps.remove(owner)?.let { handler.removeCallbacks(it); it.run() }
            begin(owner, binding)
            return
        }
        pending.remove(owner)
        if (binding.type != PenType.WHEEL) {
            if (!disconnected) game.conn?.releasePenKeys(owner)
            return
        }
        if (wheelOwner != owner) return
        val choice = wheel?.close()
        val origin = wheelOrigin
        wheelOrigin = null
        wheel = null
        wheelOwner = null
        if (edge != PenEdge.UP || choice == null || !game.acceptsPenBindings()) return
        val connection = game.conn ?: return
        // Moving to a sector selects a command. Click where the wheel was opened.
        if ('m' in choice && (origin == null || !origin.root.isAttachedToWindow || !position(origin))) return
        connection.pressPenKeys(owner, choice)
        // Same short tap as a popup Crown wheel. Never release into a new session.
        taps[owner] = Runnable {
            taps.remove(owner)
            if (game.conn === connection && !disconnected) connection.releasePenKeys(owner)
        }.also { handler.postDelayed(it, 30L) }
    }

    fun cancel(id: Int? = null, offline: Boolean = false) {
        disconnected = offline
        try {
            events.cancel(id)
            for ((owner, tap) in taps.toMap()) if (id == null || owner.id == id) {
                handler.removeCallbacks(tap)
                tap.run()
            }
            if (id == null) points.clear() else points.remove(id)
            contacts.cancel(id, offline)
        } finally {
            disconnected = false
        }
    }
}
