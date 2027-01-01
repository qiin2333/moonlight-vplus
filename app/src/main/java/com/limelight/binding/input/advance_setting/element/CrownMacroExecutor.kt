package com.limelight.binding.input.advance_setting.element

/**
 * A bounded, cancellable sequence. Cancellation always releases every input it still
 * holds, in reverse press order. In hold mode the final held inputs stay down and the
 * run remains active until [cancel] is called.
 */
class CrownMacroExecutor(
    private val schedule: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val send: (String, Boolean) -> Unit,
    private val onFinished: () -> Unit = {}
) {
    private var steps = emptyList<CrownBindingActions.Step>()
    private var cursor = 0
    private var repeat = false
    private var hold = false
    private var hasWait = false
    private var cancelling = false
    private var runToken = 0
    private var pending: Runnable? = null
    private val held = linkedSetOf<String>()
    var running = false
        private set

    fun start(
        sequence: List<CrownBindingActions.Step>,
        repeat: Boolean = false,
        hold: Boolean = false
    ): Boolean {
        if (running || cancelling || (repeat && hold)) return false
        if (!CrownBindingActions.validateMacro(sequence, hold).isValid) return false
        steps = sequence.toList()
        cursor = 0
        this.repeat = repeat
        this.hold = hold
        hasWait = steps.any { it is CrownBindingActions.Step.Wait }
        held.clear()
        runToken++
        running = true
        advance()
        return true
    }

    private fun scheduleNext(delayMs: Long) {
        val token = runToken
        val runnable = Runnable {
            if (!running || runToken != token) return@Runnable
            pending = null
            advance()
        }
        pending = runnable
        schedule(runnable, delayMs)
    }

    private fun advance() {
        val token = runToken
        while (running && runToken == token && cursor < steps.size) {
            when (val step = steps[cursor++]) {
                is CrownBindingActions.Step.Input -> {
                    if (step.down) held.add(step.tag) else held.remove(step.tag)
                    send(step.tag, step.down)
                    if (!running || runToken != token) return
                }
                is CrownBindingActions.Step.Wait -> {
                    scheduleNext(step.waitMs.toLong())
                    return
                }
            }
        }
        if (!running || runToken != token) return
        when {
            repeat -> {
                cursor = 0
                scheduleNext(if (hasWait) 0L else MIN_REPEAT_INTERVAL_MS)
            }
            hold -> Unit
            else -> cancel()
        }
    }

    fun cancel() {
        if (!running) return
        running = false
        cancelling = true
        repeat = false
        hold = false
        runToken++
        val scheduled = pending
        pending = null
        if (scheduled != null) remove(scheduled)
        val releases = held.toList().asReversed()
        held.clear()
        steps = emptyList()
        cursor = 0
        releases.forEach { send(it, false) }
        cancelling = false
        onFinished()
    }

    companion object {
        const val MIN_REPEAT_INTERVAL_MS = 40L
    }
}
