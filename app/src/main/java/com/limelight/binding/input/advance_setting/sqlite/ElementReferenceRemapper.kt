package com.limelight.binding.input.advance_setting.sqlite

import com.limelight.binding.input.advance_setting.element.WheelPadBindings

/** Remaps profile-local references after import or merge assigns new element IDs. */
internal object ElementReferenceRemapper {
    /** Missing, malformed, sentinel and unresolved child IDs do not become group members. */
    fun group(value: String?, resolveId: (Long) -> Long?): String = buildString {
        append("-1")
        for (child in value.orEmpty().split(',')) {
            val oldId = child.toLongOrNull()?.takeIf { it != -1L } ?: continue
            val newId = resolveId(oldId) ?: continue
            append(',').append(newId)
        }
    }

    /** Rewrites group IDs while preserving labels, other actions and unresolved segments. */
    fun wheel(value: String, resolveId: (Long) -> Long?): String =
        WheelPadBindings.mapStoredActions(value) { action ->
            val trimmed = action.trim()
            if (!trimmed.startsWith("gb")) return@mapStoredActions action
            val newId = trimmed.substring(2).toLongOrNull()?.let(resolveId)
                ?: return@mapStoredActions action
            val start = action.indexOf(trimmed)
            action.substring(0, start) + "gb$newId" + action.substring(start + trimmed.length)
        }
}
