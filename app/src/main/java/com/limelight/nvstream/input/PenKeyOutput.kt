package com.limelight.nvstream.input

import com.limelight.binding.input.KeyboardTranslator
import com.limelight.binding.input.advance_setting.element.CrownChord

/** Session-local owners. Keep the original packet flags for non-pen senders.
 * Crown repeats a button snapshot, so external downs are idempotent. */
internal class PenKeyOutput(
    private val keyboard: (Short, Byte, Byte, Byte) -> Unit,
    private val mouse: (Byte, Boolean) -> Unit
) {
    private val physical = mutableSetOf<Int>()
    private val virtual = mutableSetOf<Int>()
    private val counts = mutableMapOf<Int, Int>()
    private val held = mutableMapOf<Any, List<Int>>()

    @Synchronized
    fun key(code: Short, direction: Byte, modifiers: Byte, flags: Byte, fromVirtual: Boolean = false) {
        val vk = code.toInt() and 255
        val keys = if (fromVirtual) virtual else physical
        if (direction == KeyboardPacket.KEY_DOWN) keys.add(vk) else keys.remove(vk)
        if (vk !in counts) keyboard(code, direction, modifiers, flags)
    }

    @Synchronized
    fun button(code: Byte, down: Boolean) {
        val id = -code.toInt()
        if (down) physical.add(id) else physical.remove(id)
        if (id !in counts) mouse(code, down)
    }

    private fun modifier(key: Int) = when (key) {
        0x10, 0xA0, 0xA1 -> KeyboardPacket.MODIFIER_SHIFT.toInt()
        0x11, 0xA2, 0xA3 -> KeyboardPacket.MODIFIER_CTRL.toInt()
        0x12, 0xA4, 0xA5 -> KeyboardPacket.MODIFIER_ALT.toInt()
        0x5B, 0x5C -> KeyboardPacket.MODIFIER_META.toInt()
        else -> 0
    }

    private fun modifiers(): Int = (physical + virtual + counts.keys).fold(0) { mask, vk -> mask or modifier(vk) }

    @Synchronized
    fun press(owner: Any, chord: String) {
        if (owner in held) return
        // Mouse codes occupy the negative range. Keyboard codes are translated
        // exactly like Crown virtual keys, without physical keyboard remapping.
        val keys = CrownChord.split(chord).map { tag ->
            val code = tag.drop(1).toIntOrNull() ?: return
            when (tag.firstOrNull()) {
                'k' -> KeyboardTranslator.translateVirtual(code).toInt() and 255
                'm' -> if (code in 1..5) -code else return
                else -> return
            }
        }
        if (0 in keys || keys.size > CrownChord.MAX_KEYS) return
        val required = keys.fold(0) { mask, vk -> mask or modifier(vk) }
        val active = modifiers()
        if (keys.size > 1 && active and required.inv() != 0) return
        // Count a borrowed right/left modifier under the actual key that is down.
        // Its external owner can release it before the pen releases the chord.
        val acquired = if (keys.size == 1 || active == 0) keys else keys.map { key ->
            val bit = modifier(key)
            if (bit == 0 || active and bit == 0 || key in counts || key in physical || key in virtual) key
            else (physical + virtual + counts.keys).first { modifier(it) == bit }
        }.distinct()
        held[owner] = acquired
        CrownChord.dispatch(acquired, true) { change(it, true) }
    }

    @Synchronized
    fun release(owner: Any) {
        val keys = held.remove(owner) ?: return
        CrownChord.dispatch(keys, false) { change(it, false) }
    }

    private fun change(key: Int, down: Boolean) {
        val count = counts[key] ?: 0
        val next = if (down) count + 1 else count - 1
        if (next == 0) counts.remove(key) else counts[key] = next
        if ((count > 0 && next > 0) || key in physical || key in virtual) return
        if (key < 0) mouse((-key).toByte(), down)
        else keyboard((0x8000 or key).toShort(), if (down) KeyboardPacket.KEY_DOWN else KeyboardPacket.KEY_UP,
            modifiers().toByte(), 0)
    }
}
