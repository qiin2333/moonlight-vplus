package com.limelight.binding.input.advance_setting.element

/** Crown stores chords as ordered device tags (for example k113+k54).
 * Release in reverse order so modifiers outlive the keys they modify. */
internal object CrownChord {
    const val MAX_KEYS = 5

    fun split(value: String) = value.split('+').map { it.trim() }

    inline fun <T> dispatch(keys: List<T>, down: Boolean, send: (T) -> Unit) {
        if (down) for (key in keys) send(key)
        else for (i in keys.indices.reversed()) send(keys[i])
    }
}
