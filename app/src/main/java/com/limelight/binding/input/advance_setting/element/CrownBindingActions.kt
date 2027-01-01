package com.limelight.binding.input.advance_setting.element

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

/** Wire format shared by the picker and the input executor. No Android dependencies. */
object CrownBindingActions {
    const val MACRO_PREFIX = "CMAC:"
    const val MAX_STEPS = 64
    const val MAX_DURATION_MS = 30_000

    sealed class Step {
        data class Input(val tag: String, val down: Boolean) : Step()
        data class Wait(val waitMs: Int) : Step()
    }

    enum class Error {
        INVALID_JSON, EMPTY, TOO_MANY_STEPS, INVALID_INPUT, INVALID_WAIT,
        TOO_LONG, DUPLICATE_PRESS, RELEASE_WITHOUT_PRESS, UNRELEASED_INPUT, NO_INPUT,
        NOTHING_HELD
    }

    data class Validation(val error: Error? = null, val stepIndex: Int? = null, val totalMs: Int = 0) {
        val isValid: Boolean get() = error == null
    }

    data class MacroResult(
        val steps: List<Step>,
        val validation: Validation,
        val repeat: Boolean = false,
        val hold: Boolean = false
    ) {
        val isValid: Boolean get() = validation.isValid
    }

    /** Only digital keyboard/mouse actions are permitted; macro/system recursion is excluded. */
    fun isMacroInputTag(tag: String): Boolean = when {
        tag == "SU" || tag == "SD" -> true
        Regex("m[1-5]").matches(tag) -> true
        Regex("k[1-9][0-9]*").matches(tag) -> tag.substring(1).toIntOrNull() in 1..32767
        else -> false
    }

    fun validateMacro(steps: List<Step>, hold: Boolean = false): Validation {
        val total = steps.filterIsInstance<Step.Wait>().sumOf { it.waitMs.toLong() }
        val totalMs = total.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        fun invalid(error: Error, index: Int? = null) = Validation(error, index, totalMs)
        if (steps.isEmpty()) return invalid(Error.EMPTY)
        if (steps.size > MAX_STEPS) return invalid(Error.TOO_MANY_STEPS)
        val held = linkedSetOf<String>()
        var hasInput = false
        steps.forEachIndexed { index, step ->
            when (step) {
                is Step.Wait -> if (step.waitMs !in 1..MAX_DURATION_MS) return invalid(Error.INVALID_WAIT, index)
                is Step.Input -> {
                    if (!isMacroInputTag(step.tag)) return invalid(Error.INVALID_INPUT, index)
                    hasInput = true
                    if (step.down) {
                        if (!held.add(step.tag)) return invalid(Error.DUPLICATE_PRESS, index)
                    } else if (!held.remove(step.tag)) return invalid(Error.RELEASE_WITHOUT_PRESS, index)
                }
            }
        }
        if (total > MAX_DURATION_MS) return invalid(Error.TOO_LONG)
        if (!hasInput) return invalid(Error.NO_INPUT)
        if (hold) {
            if (held.isEmpty()) return invalid(Error.NOTHING_HELD)
        } else if (held.isNotEmpty()) {
            return invalid(Error.UNRELEASED_INPUT)
        }
        return Validation(totalMs = totalMs)
    }

    /** Rejects malformed/coerced fields, duplicate or unknown fields, and trailing JSON. */
    fun parseMacro(tag: String?): MacroResult {
        val invalid = MacroResult(emptyList(), Validation(Error.INVALID_JSON))
        if (tag == null || !tag.startsWith(MACRO_PREFIX) || tag.length > 32_768) return invalid
        return try {
            val steps = mutableListOf<Step>()
            var repeat = false
            var hold = false
            JsonReader(StringReader(tag.removePrefix(MACRO_PREFIX))).use { reader ->
                reader.strictness = Strictness.STRICT
                fun readStepsArray(): MacroResult? {
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (steps.size == MAX_STEPS) {
                            return MacroResult(steps.toList(), Validation(Error.TOO_MANY_STEPS), repeat, hold)
                        }
                        reader.beginObject()
                        val fields = mutableSetOf<String>()
                        var inputTag: String? = null
                        var down: Boolean? = null
                        var waitMs: Int? = null
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            require(fields.add(name))
                            when (name) {
                                "tag" -> {
                                    require(reader.peek() == JsonToken.STRING)
                                    inputTag = reader.nextString()
                                }
                                "down" -> {
                                    require(reader.peek() == JsonToken.BOOLEAN)
                                    down = reader.nextBoolean()
                                }
                                "waitMs" -> {
                                    require(reader.peek() == JsonToken.NUMBER)
                                    val number = reader.nextString()
                                    require(Regex("-?(0|[1-9][0-9]*)").matches(number))
                                    waitMs = requireNotNull(number.toIntOrNull())
                                }
                                else -> error("Unknown macro field")
                            }
                        }
                        reader.endObject()
                        steps += when (fields) {
                            setOf("tag", "down") -> Step.Input(requireNotNull(inputTag), requireNotNull(down))
                            setOf("waitMs") -> Step.Wait(requireNotNull(waitMs))
                            else -> error("Invalid macro step")
                        }
                    }
                    reader.endArray()
                    return null
                }
                when (reader.peek()) {
                    JsonToken.BEGIN_ARRAY -> readStepsArray()?.let { return it }
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        val topFields = mutableSetOf<String>()
                        var hasSteps = false
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            require(topFields.add(name))
                            when (name) {
                                "repeat" -> {
                                    require(reader.peek() == JsonToken.BOOLEAN)
                                    repeat = reader.nextBoolean()
                                }
                                "hold" -> {
                                    require(reader.peek() == JsonToken.BOOLEAN)
                                    hold = reader.nextBoolean()
                                }
                                "steps" -> {
                                    hasSteps = true
                                    readStepsArray()?.let { return it }
                                }
                                else -> error("Unknown macro wrapper field")
                            }
                        }
                        reader.endObject()
                        require(hasSteps)
                        require(!(repeat && hold))
                    }
                    else -> error("Invalid macro root")
                }
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
            MacroResult(steps.toList(), validateMacro(steps, hold), repeat, hold)
        } catch (_: Exception) {
            invalid
        }
    }

    /** Throws for invalid sequences, so no caller can accidentally persist an invalid macro. */
    fun encodeMacro(steps: List<Step>, repeat: Boolean = false, hold: Boolean = false): String {
        require(!(repeat && hold)) { "Macro cannot enable both repeat and hold" }
        val validation = validateMacro(steps, hold)
        require(validation.isValid) { "Invalid macro: ${validation.error}" }
        val array = steps.joinToString(prefix = "[", postfix = "]", separator = ",") { step ->
            when (step) {
                is Step.Input -> "{\"tag\":\"${step.tag}\",\"down\":${step.down}}"
                is Step.Wait -> "{\"waitMs\":${step.waitMs}}"
            }
        }
        return when {
            hold -> "${MACRO_PREFIX}{\"hold\":true,\"steps\":$array}"
            repeat -> "${MACRO_PREFIX}{\"repeat\":true,\"steps\":$array}"
            else -> MACRO_PREFIX + array
        }
    }

    /** Historical layer bindings are retired no-ops, regardless of their former ID. */
    fun isRetiredLayerTag(tag: String?): Boolean =
        tag?.startsWith("CLYR:") == true || tag?.startsWith("CHLD:") == true
}
