package com.limelight

import com.limelight.binding.input.KeyboardTranslator
import com.limelight.binding.input.advance_setting.element.CrownChord
import com.limelight.binding.input.advance_setting.element.WheelPadBindings
import com.limelight.binding.input.advance_setting.element.WheelPadGeometry

internal enum class PenType(val id: String) {
    NATIVE("native"), KEY("key"), MOUSE("mouse"), CHORD("chord"), WHEEL("wheel")
}

internal const val PEN_SECTORS = 8

internal fun penSector(dx: Float, dy: Float, radius: Float): Int =
    if (dx * dx + dy * dy <= radius * radius) -1
    else WheelPadGeometry.segmentIndexForVector(dx, dy, PEN_SECTORS, false)

internal data class PenBinding(val type: PenType = PenType.NATIVE, val payload: String = "") {
    fun encode() = "${type.id}:$payload"
    fun sectors() = WheelPadBindings.load(payload, null, PEN_SECTORS).values
    val usesMouse get() = type == PenType.MOUSE || (type == PenType.CHORD && 'm' in payload)

    companion object {
        fun wheel(values: List<String>) = PenBinding(PenType.WHEEL, values.joinToString(","))

        private fun validTag(tag: String): Boolean {
            val code = tag.drop(1).toIntOrNull() ?: return false
            return when (tag) {
                "k$code" -> KeyboardTranslator.translateVirtual(code).toInt() != 0
                "m$code" -> code in 1..5
                else -> false
            }
        }

        private fun validChord(value: String): Boolean {
            val keys = CrownChord.split(value)
            return keys.size in 1..CrownChord.MAX_KEYS && keys.distinct().size == keys.size && keys.all(::validTag)
        }

        fun decode(value: String?): PenBinding {
            if (value == null || value.length > 256) return PenBinding()
            val type = PenType.entries.firstOrNull { it.id == value.substringBefore(':') } ?: return PenBinding()
            val payload = value.substringAfter(':', "")
            val valid = when (type) {
                PenType.NATIVE -> false
                PenType.KEY -> payload.startsWith('k') && validTag(payload)
                PenType.MOUSE -> payload.startsWith('m') && validTag(payload)
                PenType.CHORD -> validChord(payload)
                PenType.WHEEL -> payload.split(',').let { sectors ->
                    sectors.size == PEN_SECTORS && sectors.all { it == "null" || validChord(it) }
                }
            }
            return if (valid) PenBinding(type, payload) else PenBinding()
        }
    }
}

internal enum class PenEdge { DOWN, UP, CANCEL }

/** One press per device and physical side. A zero-button hover must not end a
 * key-only press. A duplicate source can release before or after the other. */
internal class PenButtons(private val send: (Int, Int, PenBinding, PenEdge) -> Unit) {
    private class Device {
        var keys = 0
        var motion = 0
        var blocked = 0
        var blockedMapped = 0
        val active = arrayOfNulls<PenBinding>(2)
        val down get() = keys or motion
    }

    private val devices = mutableMapOf<Int, Device>()
    var bindings = List(2) { PenBinding() }
    fun tracking(id: Int) = devices[id]?.let { it.down != 0 || it.blocked != 0 } == true
    fun pressed(side: Int) = devices.values.any { it.active[side] != null }
    fun held(id: Int, side: Int) = devices[id]?.active?.get(side)
    fun shouldTrackKey(id: Int, side: Int): Boolean {
        if (mapped(id, side) || held(id, side) != null) return true
        // Cancellation clears the binding, but a dual-reported native press
        // still needs its KeyEvent release to unblock this side.
        val keys = devices[id]?.keys ?: return false
        return keys and (1 shl side) != 0
    }

    fun mapped(id: Int, side: Int): Boolean {
        val device = devices[id]
        val bit = 1 shl side
        if (device != null && device.blocked and bit != 0) return device.blockedMapped and bit != 0
        return (held(id, side) ?: bindings[side]).type != PenType.NATIVE
    }
    fun mouse(id: Int) = devices[id]?.active?.any { it?.usesMouse == true } == true

    fun key(id: Int, side: Int, down: Boolean, repeat: Boolean = false, enabled: Boolean = true): Boolean {
        val device = devices.getOrPut(id) { Device() }
        val bit = 1 shl side
        val consume = mapped(id, side)
        if (repeat && down && device.keys and bit == 0) return consume
        device.keys = if (down) device.keys or bit else device.keys and bit.inv()
        update(id, device, enabled)
        return consume
    }

    fun motion(id: Int, mask: Int, enabled: Boolean = true): Int {
        val device = devices.getOrPut(id) { Device() }
        device.motion = mask
        update(id, device, enabled)
        return visible(id, mask)
    }

    fun visible(id: Int, mask: Int): Int {
        var result = mask
        for (side in 0..1) if (mapped(id, side)) result = result and (1 shl side).inv()
        return result
    }

    private fun update(id: Int, device: Device, enabled: Boolean) {
        if (!enabled) return cancel(id)
        device.blocked = device.blocked and device.down
        val allowed = device.down and device.blocked.inv()
        for (side in 0..1) {
            val active = device.active[side]
            if (active != null && allowed and (1 shl side) == 0) {
                device.active[side] = null
                send(id, side, active, PenEdge.UP)
            }
        }
        for (side in 0..1) {
            if (device.active[side] == null && allowed and (1 shl side) != 0) {
                val binding = bindings[side]
                device.active[side] = binding
                send(id, side, binding, PenEdge.DOWN)
            }
        }
    }

    fun cancel(id: Int? = null) {
        for ((deviceId, device) in devices) {
            if (id != null && deviceId != id) continue
            // A cancelled key may still report a mouse alias. Keep its original
            // routing even if preferences change before the physical release.
            device.blockedMapped = device.down and visible(deviceId, device.down).inv()
            device.blocked = device.down
            for (side in 0..1) {
                val binding = device.active[side] ?: continue
                device.active[side] = null
                send(deviceId, side, binding, PenEdge.CANCEL)
            }
        }
    }
}
