package com.limelight.binding.input.advance_setting.element

import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Error
import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Step
import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Validation

/**
 * Pure editing model for the §11 macro timeline. No Android dependencies, so the
 * insertion, ordering, wait and validation rules can be unit tested on the JVM.
 */
object CrownMacroEditorModel {

    enum class InsertMode {
        /** Default: insert a complete press + release pair. */
        CLICK,
        /** Insert only a press step. */
        PRESS,
        /** Insert only a release step. */
        RELEASE
    }

    data class Draft(
        val steps: List<Step>,
        val parseError: Error? = null,
        val repeat: Boolean = false,
        val hold: Boolean = false
    ) {
        fun validation(): Validation =
            parseError?.let { Validation(it) } ?: CrownBindingActions.validateMacro(steps, hold)
    }

    /**
     * Loads an existing CMAC tag. A malformed tag keeps the error visible until the
     * user edits/clears the draft; valid legacy sequences load their exact steps.
     */
    fun draftFromTag(initialTag: String?): Draft {
        val tag = initialTag?.trim().orEmpty()
        if (!tag.startsWith(CrownBindingActions.MACRO_PREFIX)) return Draft(emptyList())
        val parsed = CrownBindingActions.parseMacro(tag)
        return when (parsed.validation.error) {
            Error.INVALID_JSON -> Draft(emptyList(), Error.INVALID_JSON)
            Error.TOO_MANY_STEPS -> Draft(parsed.steps, Error.TOO_MANY_STEPS, parsed.repeat, parsed.hold)
            else -> Draft(parsed.steps, repeat = parsed.repeat, hold = parsed.hold)
        }
    }

    fun heldTags(steps: List<Step>): Set<String> {
        val held = linkedSetOf<String>()
        for (step in steps) {
            if (step !is Step.Input) continue
            if (step.down) held.add(step.tag) else held.remove(step.tag)
        }
        return held
    }

    fun totalMs(steps: List<Step>): Int =
        steps.filterIsInstance<Step.Wait>()
            .sumOf { it.waitMs.toLong() }
            .coerceIn(0L, Int.MAX_VALUE.toLong())
            .toInt()

    fun insertionError(steps: List<Step>, tag: String, mode: InsertMode): Error? {
        if (!CrownBindingActions.isMacroInputTag(tag)) return Error.INVALID_INPUT
        val added = if (mode == InsertMode.CLICK) 2 else 1
        if (steps.size + added > CrownBindingActions.MAX_STEPS) return Error.TOO_MANY_STEPS
        val held = heldTags(steps)
        return when (mode) {
            InsertMode.CLICK, InsertMode.PRESS ->
                if (tag in held) Error.DUPLICATE_PRESS else null
            InsertMode.RELEASE ->
                if (tag !in held) Error.RELEASE_WITHOUT_PRESS else null
        }
    }

    fun insertInput(steps: List<Step>, tag: String, mode: InsertMode): List<Step>? {
        if (insertionError(steps, tag, mode) != null) return null
        val result = steps.toMutableList()
        when (mode) {
            InsertMode.CLICK -> {
                result += Step.Input(tag, true)
                result += Step.Input(tag, false)
            }
            InsertMode.PRESS -> result += Step.Input(tag, true)
            InsertMode.RELEASE -> result += Step.Input(tag, false)
        }
        return result
    }

    fun waitInsertionError(steps: List<Step>, waitMs: Int): Error? {
        if (waitMs !in 1..CrownBindingActions.MAX_DURATION_MS) return Error.INVALID_WAIT
        if (steps.size + 1 > CrownBindingActions.MAX_STEPS) return Error.TOO_MANY_STEPS
        val total = steps.filterIsInstance<Step.Wait>().sumOf { it.waitMs.toLong() }
        if (total + waitMs > CrownBindingActions.MAX_DURATION_MS) return Error.TOO_LONG
        return null
    }

    fun insertWait(steps: List<Step>, waitMs: Int): List<Step>? {
        if (waitInsertionError(steps, waitMs) != null) return null
        return steps + Step.Wait(waitMs)
    }

    fun updateWait(steps: List<Step>, index: Int, waitMs: Int): List<Step> {
        if (index !in steps.indices || steps[index] !is Step.Wait) return steps
        return steps.toMutableList().also { it[index] = Step.Wait(waitMs) }
    }

    fun moveStep(steps: List<Step>, index: Int, delta: Int): List<Step>? {
        val target = index + delta
        if (index !in steps.indices || target !in steps.indices) return null
        val result = steps.toMutableList()
        val step = result.removeAt(index)
        result.add(target, step)
        return result
    }

    fun deleteStep(steps: List<Step>, index: Int): List<Step> {
        if (index !in steps.indices) return steps
        return steps.toMutableList().also { it.removeAt(index) }
    }

    /** Returns the legacy-compatible CMAC tag only when the whole sequence is valid. */
    fun encodeIfValid(steps: List<Step>, repeat: Boolean = false, hold: Boolean = false): String? {
        if (repeat && hold) return null
        if (!CrownBindingActions.validateMacro(steps, hold).isValid) return null
        return try {
            CrownBindingActions.encodeMacro(steps, repeat = repeat, hold = hold)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
