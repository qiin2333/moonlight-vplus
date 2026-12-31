package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.*
import org.junit.Test

class CrownMacroExecutorTest {
    @Test fun executesInOrderAndWaitsWithoutBlocking() {
        val output = mutableListOf<Pair<String, Boolean>>()
        val queue = mutableListOf<Pair<Runnable, Long>>()
        val runner = CrownMacroExecutor({ r, ms -> queue.add(r to ms) }, { r -> queue.removeAll { it.first === r } },
            { tag, down -> output.add(tag to down) })
        assertTrue(runner.start(listOf(CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(100), CrownBindingActions.Step.Input("k51", false))))
        assertEquals(listOf("k51" to true), output)
        assertEquals(100L, queue.single().second)
        queue.removeAt(0).first.run()
        assertEquals(listOf("k51" to true, "k51" to false), output)
        assertFalse(runner.running)
    }

    @Test fun cancellationReleasesKeysAndCannotReplayDelayedSteps() {
        val output = mutableListOf<Pair<String, Boolean>>()
        var pending: Runnable? = null
        val runner = CrownMacroExecutor({ r, _ -> pending = r }, { pending = null }, { t, d -> output.add(t to d) })
        runner.start(listOf(CrownBindingActions.Step.Input("m1", true), CrownBindingActions.Step.Wait(500),
            CrownBindingActions.Step.Input("m1", false)))
        val stale = pending!!
        runner.cancel()
        assertNull(pending)
        stale.run()
        assertEquals(listOf("m1" to true, "m1" to false), output)
    }

    @Test fun invalidOrReentrantSequencesNeverStart() {
        var sent = 0
        val runner = CrownMacroExecutor({ _, _ -> }, { }, { _, _ -> sent++ })
        assertFalse(runner.start(listOf(CrownBindingActions.Step.Input("k51", true))))
        assertEquals(0, sent)
        val sequence = listOf(CrownBindingActions.Step.Input("k51", true), CrownBindingActions.Step.Wait(20),
            CrownBindingActions.Step.Input("k51", false))
        assertTrue(runner.start(sequence))
        assertFalse(runner.start(sequence))
        runner.cancel()
    }

    @Test fun repeatModeLoopsAndCancelImmediatelyReleasesHeldKeys() {
        val output = mutableListOf<Pair<String, Boolean>>()
        val queue = mutableListOf<Pair<Runnable, Long>>()
        val runner = CrownMacroExecutor(
            { r, ms -> queue.add(r to ms) },
            { r -> queue.removeAll { it.first === r } },
            { tag, down -> output.add(tag to down) }
        )
        val steps = listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Wait(50),
            CrownBindingActions.Step.Input("k51", false)
        )
        val encoded = CrownBindingActions.encodeMacro(steps, repeat = true)
        val parsed = CrownBindingActions.parseMacro(encoded)
        assertTrue(parsed.isValid)
        assertTrue(parsed.repeat)
        assertEquals(steps, parsed.steps)

        assertTrue(runner.start(parsed.steps, repeat = parsed.repeat))
        assertEquals(listOf("k51" to true), output)
        queue.removeAt(0).first.run() // finishes cycle 1, schedules cycle 2
        assertEquals(listOf("k51" to true, "k51" to false), output)
        assertTrue(runner.running)
        queue.removeAt(0).first.run() // starts cycle 2, holds k51
        assertEquals(listOf("k51" to true, "k51" to false, "k51" to true), output)
        runner.cancel() // immediate interrupt on release
        assertFalse(runner.running)
        assertTrue(queue.isEmpty())
        assertEquals(listOf("k51" to true, "k51" to false, "k51" to true, "k51" to false), output)
    }

    @Test fun repeatWithoutWaitEnforcesMinimumInterval() {
        val queue = mutableListOf<Pair<Runnable, Long>>()
        val runner = CrownMacroExecutor({ r, ms -> queue.add(r to ms) }, { queue.clear() }, { _, _ -> })
        val steps = listOf(
            CrownBindingActions.Step.Input("k51", true),
            CrownBindingActions.Step.Input("k51", false)
        )
        assertTrue(runner.start(steps, repeat = true))
        assertEquals(CrownMacroExecutor.MIN_REPEAT_INTERVAL_MS, queue.single().second)
        runner.cancel()
    }

    @Test fun holdModeStaysRunningAndReleasesRemainingInputsInReverseLastPressOrder() {
        val output = mutableListOf<Pair<String, Boolean>>()
        val queue = mutableListOf<Pair<Runnable, Long>>()
        var finished = 0
        val runner = CrownMacroExecutor(
            { r, ms -> queue.add(r to ms) },
            { r -> queue.removeAll { it.first === r } },
            { tag, down -> output.add(tag to down) },
            { finished++ }
        )
        val steps = listOf(
            CrownBindingActions.Step.Input("k1", true),
            CrownBindingActions.Step.Input("k2", true),
            CrownBindingActions.Step.Input("k3", true),
            CrownBindingActions.Step.Input("k2", false),
            CrownBindingActions.Step.Wait(100),
            CrownBindingActions.Step.Input("k1", false),
            CrownBindingActions.Step.Input("k1", true),
            CrownBindingActions.Step.Input("m1", true),
            CrownBindingActions.Step.Wait(50)
        )
        val parsed = CrownBindingActions.parseMacro(
            CrownBindingActions.encodeMacro(steps, hold = true)
        )
        assertTrue(parsed.isValid)
        assertTrue(parsed.hold)

        assertTrue(runner.start(parsed.steps, repeat = parsed.repeat, hold = parsed.hold))
        assertEquals(
            listOf("k1" to true, "k2" to true, "k3" to true, "k2" to false),
            output
        )
        assertEquals(100L, queue.single().second)
        queue.removeAt(0).first.run()
        assertEquals(
            listOf("k1" to true, "k2" to true, "k3" to true, "k2" to false,
                "k1" to false, "k1" to true, "m1" to true),
            output
        )
        assertEquals(50L, queue.single().second)
        queue.removeAt(0).first.run()
        assertTrue(runner.running)
        assertTrue(queue.isEmpty())
        assertEquals(0, finished)

        // Reentrant start while the hold run is still active must be rejected.
        assertFalse(runner.start(parsed.steps, hold = true))

        runner.cancel()
        assertFalse(runner.running)
        assertEquals(listOf("m1" to false, "k1" to false, "k3" to false), output.takeLast(3))
        assertEquals(1, finished)
        val outputSize = output.size
        runner.cancel()
        assertEquals(outputSize, output.size)
        assertEquals(1, finished)
    }

    @Test fun holdCancelDuringWaitRemovesCallbackAndStaleWaitCannotAdvanceRestartedRun() {
        val output = mutableListOf<Pair<String, Boolean>>()
        val queue = mutableListOf<Pair<Runnable, Long>>()
        var finished = 0
        val runner = CrownMacroExecutor(
            { r, ms -> queue.add(r to ms) },
            { r -> queue.removeAll { it.first === r } },
            { tag, down -> output.add(tag to down) },
            { finished++ }
        )
        assertTrue(runner.start(listOf(
            CrownBindingActions.Step.Input("k1", true),
            CrownBindingActions.Step.Wait(500),
            CrownBindingActions.Step.Input("k2", true)
        ), hold = true))
        val stale = queue.single().first
        runner.cancel()
        assertTrue(queue.isEmpty())
        assertEquals(listOf("k1" to true, "k1" to false), output)
        assertEquals(1, finished)

        assertTrue(runner.start(listOf(
            CrownBindingActions.Step.Input("m1", true),
            CrownBindingActions.Step.Wait(10),
            CrownBindingActions.Step.Input("k2", true)
        ), hold = true))
        assertEquals(1, queue.size)
        stale.run()
        assertEquals(1, queue.size)
        assertEquals(10L, queue.single().second)
        assertEquals(listOf("k1" to true, "k1" to false, "m1" to true), output)

        queue.removeAt(0).first.run()
        assertEquals(
            listOf("k1" to true, "k1" to false, "m1" to true, "k2" to true),
            output
        )
        assertTrue(runner.running)
        runner.cancel()
        assertEquals(
            listOf("k1" to true, "k1" to false, "m1" to true, "k2" to true,
                "k2" to false, "m1" to false),
            output
        )
        assertEquals(2, finished)
    }

    @Test fun holdReentrantCancelDuringSendReleasesOnceAndStopsRemainingSteps() {
        val output = mutableListOf<Pair<String, Boolean>>()
        var finished = 0
        lateinit var runner: CrownMacroExecutor
        runner = CrownMacroExecutor(
            { _, _ -> },
            { },
            { tag, down ->
                output.add(tag to down)
                if (tag == "k1" && down) runner.cancel()
            },
            { finished++ }
        )
        assertTrue(runner.start(listOf(
            CrownBindingActions.Step.Input("k1", true),
            CrownBindingActions.Step.Input("k2", true)
        ), hold = true))
        assertFalse(runner.running)
        assertEquals(listOf("k1" to true, "k1" to false), output)
        assertEquals(1, finished)
        runner.cancel()
        assertEquals(1, finished)
        assertEquals(2, output.size)
    }

    @Test fun holdStartRejectsInvalidSequencesAndRepeatCombination() {
        var sent = 0
        val runner = CrownMacroExecutor({ _, _ -> }, { }, { _, _ -> sent++ })
        assertFalse(runner.start(listOf(
            CrownBindingActions.Step.Input("k1", true),
            CrownBindingActions.Step.Input("k1", false)
        ), hold = true))
        assertFalse(runner.start(
            listOf(CrownBindingActions.Step.Input("k1", true)),
            repeat = true,
            hold = true
        ))
        assertFalse(runner.start(listOf(CrownBindingActions.Step.Input("k1", true))))
        assertFalse(runner.running)
        assertEquals(0, sent)
    }
}
