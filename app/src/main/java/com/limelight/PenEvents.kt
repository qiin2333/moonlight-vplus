package com.limelight

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.core.content.edit

internal class PenSettings(context: Context) {
    // Never persist a Crown layout ID, element reference or localized display name.
    companion object {
        const val FILE_NAME = "pen_bindings"
    }

    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    fun load(): List<PenBinding> {
        val entries = prefs.all
        return List(2) { PenBinding.decode(entries["side$it"] as? String) }
    }

    fun save(side: Int, binding: PenBinding) {
        prefs.edit { putString("side$side", binding.encode()) }
    }

    fun reset() = prefs.edit { remove("side0"); remove("side1") }
}

internal fun KeyEvent.penSide(): Int? {
    if (Build.VERSION.SDK_INT < 34 || deviceId <= 0) return null
    val side = when (keyCode) {
        KeyEvent.KEYCODE_STYLUS_BUTTON_PRIMARY -> 0
        KeyEvent.KEYCODE_STYLUS_BUTTON_SECONDARY -> 1
        else -> return null
    }
    // Never correlate a separate Bluetooth keyboard by arrival time.
    if (device?.supportsSource(InputDevice.SOURCE_STYLUS) != true) return null
    return side.takeIf { isFromSource(InputDevice.SOURCE_STYLUS) || source == InputDevice.SOURCE_KEYBOARD }
}

/** Used by both the local button tester and the active stream. */
internal class PenEvents(val buttons: PenButtons, private val leave: (Int) -> Unit = {}) {
    private val handler = Handler(Looper.getMainLooper())
    private val exits = mutableMapOf<Int, Runnable>()

    fun key(event: KeyEvent, side: Int, enabled: Boolean): Boolean {
        return buttons.key(event.deviceId, side, event.action == KeyEvent.ACTION_DOWN,
            event.repeatCount > 0, enabled && !event.isCanceled)
    }

    fun motion(event: MotionEvent, enabled: Boolean): Int {
        val state = event.buttonState
        if (Build.VERSION.SDK_INT < 23) return state
        val id = event.deviceId
        val first = MotionEvent.BUTTON_STYLUS_PRIMARY
        val second = MotionEvent.BUTTON_STYLUS_SECONDARY
        val mask = (if (state and first != 0) 1 else 0) or (if (state and second != 0) 2 else 0)
        val action = event.actionMasked
        when {
            action == MotionEvent.ACTION_CANCEL ||
                (Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0 &&
                    event.getToolType(event.actionIndex) != MotionEvent.TOOL_TYPE_FINGER) -> {
                cancel(id)
            }
            action == MotionEvent.ACTION_HOVER_EXIT -> {
                // The framework also sends HOVER_EXIT just before the tip lands.
                // Give DOWN a chance to take over without interrupting a held chord.
                exits.remove(id)?.let(handler::removeCallbacks)
                exits[id] = Runnable {
                    exits.remove(id)
                    buttons.cancel(id)
                    leave(id)
                }.also { handler.postDelayed(it, 100L) }
            }
            else -> {
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN ||
                    action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE) {
                    exits.remove(id)?.let {
                        handler.removeCallbacks(it)
                        if (action == MotionEvent.ACTION_HOVER_ENTER || action == MotionEvent.ACTION_HOVER_MOVE) {
                            buttons.cancel(id)
                        }
                    }
                }
                buttons.motion(id, mask, enabled)
            }
        }
        var filtered = state
        // Some devices expose only the legacy mouse alias alongside a stylus KeyEvent.
        if (buttons.mapped(id, 0)) {
            filtered = filtered and (first or MotionEvent.BUTTON_SECONDARY).inv()
        }
        if (buttons.mapped(id, 1)) {
            filtered = filtered and (second or MotionEvent.BUTTON_TERTIARY).inv()
        }
        return filtered
    }

    fun cancel(id: Int? = null) {
        if (id == null) {
            exits.values.forEach(handler::removeCallbacks)
            exits.clear()
        } else exits.remove(id)?.let(handler::removeCallbacks)
        buttons.cancel(id)
    }
}
