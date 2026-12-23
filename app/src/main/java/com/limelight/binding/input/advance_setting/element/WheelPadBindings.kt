package com.limelight.binding.input.advance_setting.element

/** Keeps saved actions and display names aligned with the visible wheel sectors. */
internal object WheelPadBindings {
    data class Loaded(val values: MutableList<String>, val names: MutableList<String>)

    private const val ENCODED_PERCENT = "%25"
    private const val ENCODED_COMMA = "%2C"
    private const val ENCODED_PIPE = "%7C"
    private val LAYER_ACTION_PREFIXES = listOf("@hold:", "@toggle:", "@switch:")

    private fun isLayerActionTag(tag: String): Boolean =
        LAYER_ACTION_PREFIXES.any { tag.startsWith(it) }

    // Only structured payloads (macros and layer attachments) are escaped; ordinary key names stay verbatim.
    private fun escapeMacro(value: String): String = value
        .replace("%", ENCODED_PERCENT)
        .replace(",", ENCODED_COMMA)
        .replace("|", ENCODED_PIPE)

    private fun decodeEscapes(value: String): String {
        if ('%' !in value) return value
        val result = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            if (value[index] == '%' && index + 2 < value.length) {
                when (value.substring(index + 1, index + 3).uppercase()) {
                    "25" -> {
                        result.append('%')
                        index += 3
                        continue
                    }
                    "2C" -> {
                        result.append(',')
                        index += 3
                        continue
                    }
                    "7C" -> {
                        result.append('|')
                        index += 3
                        continue
                    }
                    else -> Unit
                }
            }
            result.append(value[index])
            index++
        }
        return result.toString()
    }

    private fun encodePart(part: String): String {
        val trimmed = part.trim()
        if (trimmed.startsWith(CrownBindingActions.MACRO_PREFIX)) return escapeMacro(part)
        if (!isLayerActionTag(trimmed)) return part
        val separator = part.indexOf('|')
        if (separator < 0) return part
        val head = part.substring(0, separator)
        val attachment = part.substring(separator + 1)
        val encodedAttachment = if (attachment.trim().startsWith(CrownBindingActions.MACRO_PREFIX)) {
            escapeMacro(attachment)
        } else {
            attachment
        }
        return "$head/$encodedAttachment"
    }

    private fun encodeSector(value: String): String =
        if (value.isEmpty()) value else value.split('+').joinToString("+") { encodePart(it) }

    private fun isValidLayerAttachment(head: String, attachment: String): Boolean =
        CrownContexts.parseLayerAction("$head|$attachment") != null

    private fun parseLayerPart(token: String, start: Int, part: String): Pair<String, String?> {
        val pipe = part.indexOf('|')
        val slash = part.indexOf('/')
        if (pipe < 0 && slash < 0) return part to null
        if (slash >= 0 && (pipe < 0 || slash < pipe)) {
            val head = part.substring(0, slash)
            val tail = part.substring(slash + 1)
            val namePipe = tail.indexOf('|')
            val rawAttachment = if (namePipe >= 0) tail.substring(0, namePipe) else tail
            val value = head + "|" + decodeEscapes(rawAttachment)
            val inlineName = if (namePipe >= 0) token.substring(start + slash + 1 + namePipe + 1) else null
            return value to inlineName
        }
        // Legacy unescaped layer attachment: decide between attachment and inline name once.
        val head = part.substring(0, pipe)
        val rest = part.substring(pipe + 1)
        val namePipe = rest.indexOf('|')
        val candidateRaw = if (namePipe >= 0) rest.substring(0, namePipe) else rest
        val candidate = decodeEscapes(candidateRaw)
        if (candidateRaw.isNotEmpty() && isValidLayerAttachment(head, candidate)) {
            val value = head + "|" + candidate
            val inlineName = if (namePipe >= 0) token.substring(start + pipe + 1 + namePipe + 1) else null
            return value to inlineName
        }
        return head to token.substring(start + pipe + 1)
    }

    private fun splitSectorToken(token: String): Pair<String, String> {
        if (token.isEmpty()) return "" to ""
        val parts = ArrayList<String>()
        var start = 0
        while (true) {
            val plus = token.indexOf('+', start)
            val end = if (plus < 0) token.length else plus
            val part = token.substring(start, end)
            val trimmed = part.trim()
            when {
                trimmed.startsWith(CrownBindingActions.MACRO_PREFIX) -> {
                    val pipe = part.indexOf('|')
                    if (pipe >= 0) {
                        parts.add(decodeEscapes(part.substring(0, pipe)))
                        return parts.joinToString("+") to token.substring(start + pipe + 1)
                    }
                    parts.add(decodeEscapes(part))
                }
                isLayerActionTag(trimmed) -> {
                    val (value, inlineName) = parseLayerPart(token, start, part)
                    parts.add(value)
                    if (inlineName != null) return parts.joinToString("+") to inlineName
                }
                else -> {
                    val pipe = part.indexOf('|')
                    if (pipe >= 0) {
                        parts.add(part.substring(0, pipe))
                        return parts.joinToString("+") to token.substring(start + pipe + 1)
                    }
                    parts.add(part)
                }
            }
            if (plus < 0) break
            start = plus + 1
        }
        return parts.joinToString("+") to ""
    }

    fun serialize(values: List<String>): String = values.joinToString(",") { encodeSector(it) }

    private fun popupMacro(tag: String): String? {
        val macro = CrownBindingActions.parseMacro(tag)
        if (!macro.isValid || macro.hold) return null
        return if (macro.repeat) CrownBindingActions.encodeMacro(macro.steps) else tag
    }

    /** Popup wheels commit on finger-up, so there is no remaining hold interval. */
    fun popupAction(value: String): String? {
        if (CrownBindingActions.MACRO_PREFIX !in value) return value
        val actions = value.split('+').map { item ->
            val tag = item.trim()
            when {
                tag.startsWith(CrownBindingActions.MACRO_PREFIX) ->
                    popupMacro(tag) ?: return null
                isLayerActionTag(tag) && tag.contains('|') -> {
                    val separator = tag.indexOf('|')
                    val head = tag.substring(0, separator)
                    val attachment = tag.substring(separator + 1)
                    if (attachment.startsWith(CrownBindingActions.MACRO_PREFIX)) {
                        val normalized = popupMacro(attachment) ?: return null
                        "$head|$normalized"
                    } else {
                        item
                    }
                }
                else -> item
            }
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
            val token = tokens.getOrNull(i)
            if (token == null) {
                values.add("null")
                loadedNames.add(if (names != null) names.getOrElse(i) { "" } else "")
                continue
            }
            val (rawValue, inlineName) = splitSectorToken(token)
            values.add(rawValue)
            loadedNames.add(if (names != null) names.getOrElse(i) { "" } else inlineName)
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
