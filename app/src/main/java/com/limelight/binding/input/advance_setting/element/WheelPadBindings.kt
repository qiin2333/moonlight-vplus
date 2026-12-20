package com.limelight.binding.input.advance_setting.element

/** Keeps saved actions and display names aligned with the visible wheel sectors. */
internal object WheelPadBindings {
    data class Loaded(val values: MutableList<String>, val names: MutableList<String>)

    // The legacy format reserves commas for sectors and '+' for simultaneous keys.
    // Valid CMAC payloads only contain digital tags, booleans and integers.
    private fun transformMacros(value: String, from: String, to: String): String {
        if (CrownBindingActions.MACRO_PREFIX !in value) return value
        return value.split('+').joinToString("+") { key ->
            if (key.startsWith(CrownBindingActions.MACRO_PREFIX)) key.replace(from, to) else key
        }
    }

    fun serialize(values: List<String>): String = values.joinToString(",") { transformMacros(it, ",", "%2C") }

    /** Popup wheels commit on finger-up, so there is no remaining hold interval. */
    fun popupAction(value: String): String? {
        if (CrownBindingActions.MACRO_PREFIX !in value) return value
        val actions = value.split('+').map { item ->
            val tag = item.trim()
            if (!tag.startsWith(CrownBindingActions.MACRO_PREFIX)) return@map item
            val macro = CrownBindingActions.parseMacro(tag)
            if (!macro.isValid || macro.hold) return null
            if (macro.repeat) CrownBindingActions.encodeMacro(macro.steps) else tag
        }
        return actions.joinToString("+")
    }

    fun load(value: String?, names: List<String>?, count: Int): Loaded {
        require(count >= 2)
        val tokens = value?.takeIf { it.isNotEmpty() }?.split(',').orEmpty()
        val values = ArrayList<String>(count)
        val loadedNames = ArrayList<String>(count)
        for (i in 0 until count) {
            // Legacy names were unescaped. Keep the stored slot order rather than
            // guessing whether a comma was a name character or an empty sector.
            val parts = tokens.getOrNull(i)?.split('|', limit = 2)
            values.add(transformMacros(parts?.get(0) ?: "null", "%2C", ","))
            loadedNames.add(if (names != null) names.getOrElse(i) { "" }
                else parts?.getOrNull(1).orEmpty())
        }
        return Loaded(values, loadedNames)
    }

    fun resize(values: MutableList<String>, names: MutableList<String>, count: Int) {
        require(count >= 2)
        while (values.size > count) values.removeAt(values.lastIndex)
        while (names.size > count) names.removeAt(names.lastIndex)
        while (values.size < count) values.add("null")
        while (names.size < count) names.add("")
    }
}
