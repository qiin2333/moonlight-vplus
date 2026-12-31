package com.limelight.binding.input.touchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTouchpadGestureGateTest {
    private val ids3 = intArrayOf(100, 101, 102)
    private val xs3 = floatArrayOf(100f, 140f, 180f)
    private val ys3 = floatArrayOf(100f, 130f, 160f)

    private fun ids(count: Int): IntArray = IntArray(count) { 100 + it }

    private fun xs(count: Int, delta: Float = 0f): FloatArray =
        FloatArray(count) { 100f + it * 40f + delta }

    private fun ys(count: Int, delta: Float = 0f): FloatArray =
        FloatArray(count) { 100f + it * 30f + delta }

    private class Harness(
        private val keyboardFingers: Int = 3,
        private val panZoom: Boolean = false,
        private val fullControl: Boolean = false,
        private val slop: Float = 10f,
        maxPendingFrames: Int = ScreenTouchpadGestureGate.MAX_PENDING_FRAMES
    ) {
        val gate = ScreenTouchpadGestureGate(maxPendingFrames = maxPendingFrames)
        val forwarded = mutableListOf<String>()
        val pending = mutableListOf<String>()
        var cancelCount = 0
        var toggleCount = 0
        var takeoverCount = 0
        var consumedCount = 0

        fun send(
            label: String,
            action: ScreenTouchpadGateAction,
            time: Long,
            pointerIds: IntArray,
            x: FloatArray,
            y: FloatArray,
            flagsCanceled: Boolean = false,
            historyX: Array<FloatArray>? = null,
            historyY: Array<FloatArray>? = null
        ): ScreenTouchpadGateCommand {
            val input = ScreenTouchpadGateInput()
            input.action = action
            input.eventTime = time
            input.setPointers(pointerIds, x, y)
            input.keyboardFingers = keyboardFingers
            input.panZoomEnabled = panZoom
            input.fullControl = fullControl
            input.slop = slop
            input.flagsCanceled = flagsCanceled
            if (historyX != null && historyY != null) {
                input.historyX = historyX
                input.historyY = historyY
                input.historySize = historyX.firstOrNull()?.size ?: 0
            }
            val command = gate.decide(input)
            when (command) {
                ScreenTouchpadGateCommand.PASS_THROUGH -> forwarded.add(label)
                ScreenTouchpadGateCommand.PENDING -> pending.add(label)
                ScreenTouchpadGateCommand.REPLAY -> flushPending()
                ScreenTouchpadGateCommand.REPLAY_AND_PASS -> {
                    flushPending()
                    forwarded.add(label)
                }
                ScreenTouchpadGateCommand.TAKEOVER -> takeoverCount++
                ScreenTouchpadGateCommand.CANCEL -> {
                    pending.clear()
                    cancelCount++
                }
                ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW -> {
                    pending.clear()
                    cancelCount++
                }
                ScreenTouchpadGateCommand.CONSUME -> consumedCount++
                ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD -> {
                    consumedCount++
                    toggleCount++
                }
            }
            return command
        }

        fun timeout(now: Long): ScreenTouchpadGateCommand? {
            val command = gate.onTimeout(now)
            if (command == ScreenTouchpadGateCommand.REPLAY) flushPending()
            return command
        }

        private fun flushPending() {
            forwarded.addAll(pending)
            pending.clear()
        }
    }

    private fun Harness.tapNFingers(n: Int, downTime: Long = 1000L, prefix: String = "g"): List<ScreenTouchpadGateCommand> {
        val commands = mutableListOf<ScreenTouchpadGateCommand>()
        for (i in 1..n) {
            val action = if (i == 1) ScreenTouchpadGateAction.DOWN else ScreenTouchpadGateAction.POINTER_DOWN
            commands.add(
                send(
                    "$prefix.down$i",
                    action,
                    downTime + i * 5L,
                    ids(i),
                    xs(i),
                    ys(i)
                )
            )
        }
        val liftTime = downTime + 80L
        commands.add(
            send(
                "$prefix.lift1",
                ScreenTouchpadGateAction.POINTER_UP,
                liftTime,
                ids(n),
                xs(n),
                ys(n)
            )
        )
        for (remaining in n - 1 downTo 1) {
            val action = if (remaining == 1) ScreenTouchpadGateAction.UP else ScreenTouchpadGateAction.POINTER_UP
            commands.add(
                send(
                    "$prefix.up$remaining",
                    action,
                    liftTime + (n - remaining) * 5L,
                    ids(remaining),
                    xs(remaining),
                    ys(remaining)
                )
            )
        }
        return commands
    }

    @Test
    fun fullControlBypassesKeyboardCandidateAndPanZoom() {
        val harness = Harness(keyboardFingers = 3, panZoom = true, fullControl = true)
        val commands = harness.tapNFingers(3)

        assertTrue(commands.all { it == ScreenTouchpadGateCommand.PASS_THROUGH })
        assertEquals(
            listOf("g.down1", "g.down2", "g.down3", "g.lift1", "g.up2", "g.up1"),
            harness.forwarded
        )
        assertTrue(harness.pending.isEmpty())
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
        assertEquals(0, harness.takeoverCount)
    }

    @Test
    fun fullControlPassesSingleAndDoubleFingerEventsImmediately() {
        val harness = Harness(keyboardFingers = 4, panZoom = true, fullControl = true)
        val commands = listOf(
            harness.send("d1", ScreenTouchpadGateAction.DOWN, 10L, ids(1), xs(1), ys(1)),
            harness.send("m1", ScreenTouchpadGateAction.MOVE, 20L, ids(1), xs(1, 1f), ys(1)),
            harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 30L, ids(2), xs(2), ys(2)),
            harness.send("m2", ScreenTouchpadGateAction.MOVE, 40L, ids(2), xs(2, 1f), ys(2)),
            harness.send("u2", ScreenTouchpadGateAction.POINTER_UP, 50L, ids(2), xs(2), ys(2)),
            harness.send("u1", ScreenTouchpadGateAction.UP, 60L, ids(1), xs(1), ys(1))
        )

        assertTrue(commands.all { it == ScreenTouchpadGateCommand.PASS_THROUGH })
        assertEquals(listOf("d1", "m1", "d2", "m2", "u2", "u1"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
    }

    @Test
    fun keyboardDisabledPassesAllEventsDirectly() {
        for (disabled in listOf(0, -1)) {
            val harness = Harness(keyboardFingers = disabled)
            val commands = harness.tapNFingers(3)

            assertTrue("disabled=$disabled", commands.all { it == ScreenTouchpadGateCommand.PASS_THROUGH })
            assertEquals(6, harness.forwarded.size)
            assertTrue(harness.pending.isEmpty())
            assertEquals(0, harness.toggleCount)
            assertEquals(0, harness.cancelCount)
        }
    }

    @Test
    fun singleAndDoubleFingerInputPassesWithoutPending() {
        val harness = Harness(keyboardFingers = 3)
        val commands = listOf(
            harness.send("d1", ScreenTouchpadGateAction.DOWN, 10L, ids(1), xs(1), ys(1)),
            harness.send("m1", ScreenTouchpadGateAction.MOVE, 20L, ids(1), xs(1, 2f), ys(1)),
            harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 30L, ids(2), xs(2), ys(2)),
            harness.send("m2", ScreenTouchpadGateAction.MOVE, 40L, ids(2), xs(2, 2f), ys(2)),
            harness.send("u2", ScreenTouchpadGateAction.POINTER_UP, 50L, ids(2), xs(2), ys(2)),
            harness.send("u1", ScreenTouchpadGateAction.UP, 60L, ids(1), xs(1), ys(1))
        )

        assertTrue(commands.all { it == ScreenTouchpadGateCommand.PASS_THROUGH })
        assertEquals(listOf("d1", "m1", "d2", "m2", "u2", "u1"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(0, harness.toggleCount)
    }

    @Test
    fun customThreeToTenFingerTapCancelsHostAndNeverSendsNFingerFrame() {
        for (n in 3..10) {
            val harness = Harness(keyboardFingers = n)
            val commands = harness.tapNFingers(n)

            for (i in 0 until n - 1) {
                assertEquals("n=$n down${i + 1}", ScreenTouchpadGateCommand.PASS_THROUGH, commands[i])
            }
            assertEquals("n=$n nth down", ScreenTouchpadGateCommand.PENDING, commands[n - 1])
            assertEquals("n=$n first lift", ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW, commands[n])
            for (i in n + 1 until commands.size - 1) {
                assertEquals("n=$n remaining lift", ScreenTouchpadGateCommand.CONSUME, commands[i])
            }
            assertEquals("n=$n final up", ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD, commands.last())

            assertEquals("n=$n forwarded", (1 until n).map { "g.down$it" }, harness.forwarded)
            assertTrue("n=$n pending empty", harness.pending.isEmpty())
            assertEquals("n=$n cancel", 1, harness.cancelCount)
            assertEquals("n=$n toggle", 1, harness.toggleCount)
            assertFalse("n=$n host saw Nth down", harness.forwarded.contains("g.down$n"))
        }
    }

    @Test
    fun keyboardFingersOutsideConfiguredRangePassThrough() {
        for (unsupported in listOf(1, 2, 11, 16)) {
            val harness = Harness(keyboardFingers = unsupported)
            val commands = listOf(
                harness.send("d1", ScreenTouchpadGateAction.DOWN, 10L, ids(1), xs(1), ys(1)),
                harness.send("m1", ScreenTouchpadGateAction.MOVE, 20L, ids(1), xs(1, 1f), ys(1)),
                harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 30L, ids(2), xs(2), ys(2)),
                harness.send("u2", ScreenTouchpadGateAction.POINTER_UP, 40L, ids(2), xs(2), ys(2)),
                harness.send("u1", ScreenTouchpadGateAction.UP, 50L, ids(1), xs(1), ys(1))
            )

            assertTrue("unsupported=$unsupported", commands.all { it == ScreenTouchpadGateCommand.PASS_THROUGH })
            assertEquals("unsupported=$unsupported", 5, harness.forwarded.size)
            assertTrue(harness.pending.isEmpty())
            assertEquals(0, harness.toggleCount)
            assertEquals(0, harness.cancelCount)
        }
    }

    @Test
    fun keyboardFingersGreaterThanFiveIsNotClampedToFive() {
        val harness = Harness(keyboardFingers = 6)
        val commands = harness.tapNFingers(6)

        for (i in 0 until 5) {
            assertEquals(ScreenTouchpadGateCommand.PASS_THROUGH, commands[i])
        }
        assertEquals(ScreenTouchpadGateCommand.PENDING, commands[5])
        assertEquals(ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW, commands[6])
        assertEquals(ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD, commands.last())
        assertEquals((1..5).map { "g.down$it" }, harness.forwarded)
        assertEquals(1, harness.cancelCount)
        assertEquals(1, harness.toggleCount)
    }

    @Test
    fun swipeReplaysPendingDownAndMovesInOrder() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send("mSmall", ScreenTouchpadGateAction.MOVE, 1020L, ids3, xs(3, 2f), ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            harness.send("mBig", ScreenTouchpadGateAction.MOVE, 1030L, ids3, xs(3, 20f), ys3)
        )

        assertEquals(listOf("d1", "d2", "d3", "mSmall", "mBig"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)

        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            harness.send("mAfter", ScreenTouchpadGateAction.MOVE, 1040L, ids3, xs(3, 25f), ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            harness.send("uAfter", ScreenTouchpadGateAction.UP, 1050L, ids(1), xs(1), ys(1))
        )
        assertEquals(listOf("d1", "d2", "d3", "mSmall", "mBig", "mAfter", "uAfter"), harness.forwarded)
    }

    @Test
    fun timeoutWithoutMoveReplaysPendingDownInOrder() {
        val harness = Harness(keyboardFingers = 3)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(listOf("d3"), harness.pending)

        assertNull(harness.timeout(1309L))
        assertTrue(harness.gate.isPending)
        assertEquals(ScreenTouchpadGateCommand.REPLAY, harness.timeout(1310L))
        assertEquals(listOf("d1", "d2", "d3"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertFalse(harness.gate.isPending)

        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            harness.send("mAfter", ScreenTouchpadGateAction.MOVE, 1320L, ids3, xs(3, 1f), ys3)
        )
        assertEquals(listOf("d1", "d2", "d3", "mAfter"), harness.forwarded)
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
    }

    @Test
    fun timeoutOnMoveOrSlowLiftReplaysPending() {
        val moveHarness = Harness(keyboardFingers = 3)
        moveHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        moveHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        moveHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            moveHarness.send("mSlow", ScreenTouchpadGateAction.MOVE, 1310L, ids3, xs3, ys3)
        )
        assertEquals(listOf("d1", "d2", "d3", "mSlow"), moveHarness.forwarded)
        assertEquals(0, moveHarness.toggleCount)
        assertEquals(0, moveHarness.cancelCount)

        val liftHarness = Harness(keyboardFingers = 3)
        liftHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        liftHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        liftHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            liftHarness.send("liftSlow", ScreenTouchpadGateAction.POINTER_UP, 1310L, ids3, xs3, ys3)
        )
        assertEquals(listOf("d1", "d2", "d3", "liftSlow"), liftHarness.forwarded)
        assertEquals(0, liftHarness.toggleCount)
        assertEquals(0, liftHarness.cancelCount)
    }

    @Test
    fun extraFingerReplaysPendingSequenceThenPasses() {
        val harness = Harness(keyboardFingers = 3)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        harness.send("mSmall", ScreenTouchpadGateAction.MOVE, 1015L, ids3, xs(3, 1f), ys3)
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            harness.send("d4", ScreenTouchpadGateAction.POINTER_DOWN, 1020L, ids(4), xs(4), ys(4))
        )
        assertEquals(listOf("d1", "d2", "d3", "mSmall", "d4"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
        assertEquals(0, harness.takeoverCount)

        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            harness.send("m4", ScreenTouchpadGateAction.MOVE, 1030L, ids(4), xs(4, 1f), ys(4))
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            harness.send("u4", ScreenTouchpadGateAction.POINTER_UP, 1040L, ids(4), xs(4), ys(4))
        )
        assertEquals(listOf("d1", "d2", "d3", "mSmall", "d4", "m4", "u4"), harness.forwarded)
    }

    @Test
    fun historyMultiFingerSlideReplaysAndMismatchedLiftIdCancelsWithoutToggle() {
        val historyHarness = Harness(keyboardFingers = 3, slop = 10f)
        historyHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        historyHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        historyHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        val historyX = arrayOf(
            floatArrayOf(100f),
            floatArrayOf(160f),
            floatArrayOf(200f)
        )
        val historyY = arrayOf(
            floatArrayOf(100f),
            floatArrayOf(130f),
            floatArrayOf(160f)
        )
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            historyHarness.send(
                "liftHistory",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                ids3,
                xs3,
                ys3,
                historyX = historyX,
                historyY = historyY
            )
        )
        assertEquals(listOf("d1", "d2", "d3", "liftHistory"), historyHarness.forwarded)
        assertEquals(0, historyHarness.toggleCount)
        assertEquals(0, historyHarness.cancelCount)

        val liftHarness = Harness(keyboardFingers = 3, slop = 10f)
        liftHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        liftHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        liftHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            liftHarness.send(
                "liftMoved",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                ids3,
                xs(3, 15f),
                ys3
            )
        )
        assertEquals(listOf("d1", "d2", "d3", "liftMoved"), liftHarness.forwarded)
        assertEquals(0, liftHarness.toggleCount)
        assertEquals(0, liftHarness.cancelCount)

        val idHarness = Harness(keyboardFingers = 3, slop = 10f)
        idHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        idHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        idHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            idHarness.send(
                "liftOtherId",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                intArrayOf(100, 101, 999),
                xs3,
                ys3
            )
        )
        assertEquals(listOf("d1", "d2"), idHarness.forwarded)
        assertTrue(idHarness.pending.isEmpty())
        assertEquals(1, idHarness.cancelCount)
        assertEquals(0, idHarness.toggleCount)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            idHarness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            idHarness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertEquals(0, idHarness.toggleCount)
    }

    @Test
    fun singleFingerHistoryDriftWithinToleranceStillTogglesKeyboardOnce() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        val historyX = arrayOf(
            floatArrayOf(100f),
            floatArrayOf(140f),
            floatArrayOf(198f)
        )
        val historyY = arrayOf(
            floatArrayOf(100f),
            floatArrayOf(130f),
            floatArrayOf(160f)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send(
                "liftDriftHistory",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                ids3,
                xs3,
                ys3,
                historyX = historyX,
                historyY = historyY
            )
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(1, harness.cancelCount)
        assertEquals(0, harness.toggleCount)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertEquals(1, harness.toggleCount)
    }

    @Test
    fun singleFingerLiftDriftWithinToleranceStillTogglesKeyboardOnce() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        val liftX = floatArrayOf(100f, 140f, 198f)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send(
                "liftDrift",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                ids3,
                liftX,
                ys3
            )
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(1, harness.cancelCount)
        assertEquals(0, harness.toggleCount)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertEquals(1, harness.toggleCount)
    }

    @Test
    fun asynchronousHistoryDriftAcrossSamplesDoesNotFormSlide() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        val historyX = arrayOf(
            floatArrayOf(118f, 100f),
            floatArrayOf(140f, 158f),
            floatArrayOf(180f, 180f)
        )
        val historyY = arrayOf(
            floatArrayOf(100f, 100f),
            floatArrayOf(130f, 130f),
            floatArrayOf(160f, 160f)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send(
                "liftAsyncHistory",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                ids3,
                xs3,
                ys3,
                historyX = historyX,
                historyY = historyY
            )
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(1, harness.cancelCount)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertEquals(1, harness.toggleCount)
    }

    @Test
    fun asynchronousMoveDriftAcrossSamplesIsNotCombinedIntoSlide() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send(
                "mA",
                ScreenTouchpadGateAction.MOVE,
                1020L,
                ids3,
                floatArrayOf(118f, 140f, 180f),
                ys3
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send(
                "mB",
                ScreenTouchpadGateAction.MOVE,
                1030L,
                ids3,
                floatArrayOf(100f, 158f, 180f),
                ys3
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send("liftTap", ScreenTouchpadGateAction.POINTER_UP, 1060L, ids3, xs3, ys3)
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(1, harness.cancelCount)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertEquals(1, harness.toggleCount)
    }

    @Test
    fun twoFingerSameDirectionSlideReplaysPendingInOrder() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            harness.send(
                "mTwoFingers",
                ScreenTouchpadGateAction.MOVE,
                1020L,
                ids3,
                floatArrayOf(120f, 160f, 180f),
                ys3
            )
        )
        assertEquals(listOf("d1", "d2", "d3", "mTwoFingers"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
    }

    @Test
    fun twoFingerOppositeOutwardOverDoubleSlopIsSlide() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            harness.send(
                "mOutward",
                ScreenTouchpadGateAction.MOVE,
                1020L,
                ids3,
                floatArrayOf(75f, 165f, 180f),
                ys3
            )
        )
        assertEquals(listOf("d1", "d2", "d3", "mOutward"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
    }

    @Test
    fun twoFingerOppositeDriftBelowDoubleSlopStaysTap() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send(
                "mSmallOutward",
                ScreenTouchpadGateAction.MOVE,
                1020L,
                ids3,
                floatArrayOf(85f, 155f, 180f),
                ys3
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send("liftTap", ScreenTouchpadGateAction.POINTER_UP, 1060L, ids3, xs3, ys3)
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(1, harness.cancelCount)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertEquals(1, harness.toggleCount)
    }

    @Test
    fun historySlideReturningToStartStillReplays() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        val historyX = arrayOf(
            floatArrayOf(120f),
            floatArrayOf(160f),
            floatArrayOf(180f)
        )
        val historyY = arrayOf(
            floatArrayOf(100f),
            floatArrayOf(130f),
            floatArrayOf(160f)
        )
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            harness.send(
                "liftReturned",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                ids3,
                xs3,
                ys3,
                historyX = historyX,
                historyY = historyY
            )
        )
        assertEquals(listOf("d1", "d2", "d3", "liftReturned"), harness.forwarded)
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
    }

    @Test
    fun reorderedPointerIdsMatchByPointerIdForSlideAndDrift() {
        val slideHarness = Harness(keyboardFingers = 3, slop = 10f)
        slideHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        slideHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        slideHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            slideHarness.send(
                "mReordered",
                ScreenTouchpadGateAction.MOVE,
                1020L,
                intArrayOf(102, 100, 101),
                floatArrayOf(200f, 120f, 160f),
                floatArrayOf(160f, 100f, 130f)
            )
        )
        assertEquals(
            listOf("d1", "d2", "d3", "mReordered"),
            slideHarness.forwarded
        )
        assertEquals(0, slideHarness.cancelCount)

        val driftHarness = Harness(keyboardFingers = 3, slop = 10f)
        driftHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        driftHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        driftHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            driftHarness.send(
                "liftReorderedDrift",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                intArrayOf(102, 100, 101),
                floatArrayOf(198f, 100f, 140f),
                floatArrayOf(160f, 100f, 130f)
            )
        )
        assertEquals(listOf("d1", "d2"), driftHarness.forwarded)
        assertEquals(1, driftHarness.cancelCount)
        assertEquals(0, driftHarness.toggleCount)
    }

    @Test
    fun invalidCoordinatesCancelWithoutToggleOrReplay() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY)) {
            val liveHarness = Harness(keyboardFingers = 3, slop = 10f)
            liveHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
            liveHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
            liveHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
            assertEquals(
                "bad=$bad",
                ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
                liveHarness.send(
                    "liftBad",
                    ScreenTouchpadGateAction.POINTER_UP,
                    1060L,
                    ids3,
                    floatArrayOf(bad, 140f, 180f),
                    ys3
                )
            )
            assertEquals(listOf("d1", "d2"), liveHarness.forwarded)
            assertTrue(liveHarness.pending.isEmpty())
            assertEquals(1, liveHarness.cancelCount)
            assertEquals(0, liveHarness.toggleCount)
            assertEquals(
                ScreenTouchpadGateCommand.CONSUME,
                liveHarness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
            )
            assertEquals(
                ScreenTouchpadGateCommand.CONSUME,
                liveHarness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
            )
            assertEquals(0, liveHarness.toggleCount)

            val historyHarness = Harness(keyboardFingers = 3, slop = 10f)
            historyHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
            historyHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
            historyHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
            assertEquals(
                "historyBad=$bad",
                ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
                historyHarness.send(
                    "liftBadHistory",
                    ScreenTouchpadGateAction.POINTER_UP,
                    1060L,
                    ids3,
                    xs3,
                    ys3,
                    historyX = arrayOf(
                        floatArrayOf(100f),
                        floatArrayOf(bad),
                        floatArrayOf(180f)
                    ),
                    historyY = arrayOf(
                        floatArrayOf(100f),
                        floatArrayOf(130f),
                        floatArrayOf(160f)
                    )
                )
            )
            assertEquals(listOf("d1", "d2"), historyHarness.forwarded)
            assertEquals(1, historyHarness.cancelCount)
            assertEquals(0, historyHarness.toggleCount)
        }
    }

    @Test
    fun invalidExtraPointerDownCancelsWithoutReplayOrToggle() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send(
                "d4Duplicate",
                ScreenTouchpadGateAction.POINTER_DOWN,
                1020L,
                intArrayOf(100, 101, 102, 101),
                xs(4),
                ys(4)
            )
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(1, harness.cancelCount)
        assertEquals(0, harness.toggleCount)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up4", ScreenTouchpadGateAction.POINTER_UP, 1025L, ids(4), xs(4), ys(4))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up3", ScreenTouchpadGateAction.POINTER_UP, 1030L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1035L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1040L, ids(1), xs(1), ys(1))
        )
        assertEquals(0, harness.toggleCount)
    }

    @Test
    fun abnormalFinalUpResetsWithoutReplayAndNextGestureRecovers() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL,
            harness.send(
                "badUp",
                ScreenTouchpadGateAction.UP,
                1060L,
                ids3,
                floatArrayOf(Float.NaN, 140f, 180f),
                ys3
            )
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(1, harness.cancelCount)
        assertEquals(0, harness.toggleCount)
        assertFalse(harness.gate.isPending)
        assertFalse(harness.gate.isSwallowing)

        val next = harness.tapNFingers(3, downTime = 2000L, prefix = "next")
        assertEquals(ScreenTouchpadGateCommand.PENDING, next[2])
        assertEquals(ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW, next[3])
        assertEquals(ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD, next.last())
        assertEquals(1, harness.toggleCount)
    }

    @Test
    fun singleFingerExtremeDisplacementCancelsWithoutToggleOrReplay() {
        for (onMove in listOf(true, false)) {
            val harness = Harness(keyboardFingers = 3, slop = 10f)
            harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
            harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
            harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
            val movedX = floatArrayOf(135f, 140f, 180f)
            val command = if (onMove) {
                harness.send("mExtreme", ScreenTouchpadGateAction.MOVE, 1020L, ids3, movedX, ys3)
            } else {
                harness.send(
                    "liftExtreme",
                    ScreenTouchpadGateAction.POINTER_UP,
                    1060L,
                    ids3,
                    movedX,
                    ys3
                )
            }
            assertEquals("onMove=$onMove", ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW, command)
            assertEquals(listOf("d1", "d2"), harness.forwarded)
            assertTrue(harness.pending.isEmpty())
            assertEquals(1, harness.cancelCount)
            assertEquals(0, harness.toggleCount)
            assertEquals(
                ScreenTouchpadGateCommand.CONSUME,
                harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
            )
            assertEquals(
                ScreenTouchpadGateCommand.CONSUME,
                harness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
            )
            assertEquals(0, harness.toggleCount)
            assertFalse(harness.gate.isSwallowing)
        }
    }

    @Test
    fun fullControlPassesThroughMultiFingerMovementAndLiftDriftImmediately() {
        val harness = Harness(keyboardFingers = 3, panZoom = true, fullControl = true, slop = 10f)
        val commands = listOf(
            harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1)),
            harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2)),
            harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3),
            harness.send(
                "mAll",
                ScreenTouchpadGateAction.MOVE,
                1020L,
                ids3,
                floatArrayOf(120f, 160f, 200f),
                ys3
            ),
            harness.send(
                "liftDrift",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                ids3,
                floatArrayOf(118f, 140f, 180f),
                ys3
            ),
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2)),
            harness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertTrue(commands.all { it == ScreenTouchpadGateCommand.PASS_THROUGH })
        assertEquals(
            listOf("d1", "d2", "d3", "mAll", "liftDrift", "up2", "up1"),
            harness.forwarded
        )
        assertTrue(harness.pending.isEmpty())
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
        assertFalse(harness.gate.isPending)
        assertFalse(harness.gate.isSwallowing)
    }

    @Test
    fun cancelWhilePendingClearsWithoutToggleOrReplayAndNextGestureRecovers() {
        val harness = Harness(keyboardFingers = 3)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL,
            harness.send("cancel", ScreenTouchpadGateAction.CANCEL, 1020L, ids3, xs3, ys3)
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertEquals(1, harness.cancelCount)
        assertEquals(0, harness.toggleCount)
        assertFalse(harness.gate.isPending)

        val next = harness.tapNFingers(3, downTime = 2000L, prefix = "next")
        assertEquals(ScreenTouchpadGateCommand.PENDING, next[2])
        assertEquals(ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW, next[3])
        assertEquals(ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD, next.last())
        assertEquals(1, harness.toggleCount)
        assertEquals(listOf("d1", "d2", "next.down1", "next.down2"), harness.forwarded)
    }

    @Test
    fun flaggedCanceledLiftSwallowsWithoutToggleAndNextGestureRecovers() {
        val harness = Harness(keyboardFingers = 3)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send(
                "liftCanceled",
                ScreenTouchpadGateAction.POINTER_UP,
                1060L,
                ids3,
                xs3,
                ys3,
                flagsCanceled = true
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(1, harness.cancelCount)
        assertEquals(0, harness.toggleCount)
        assertFalse(harness.gate.isSwallowing)

        val next = harness.tapNFingers(3, downTime = 2000L, prefix = "next")
        assertEquals(ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD, next.last())
        assertEquals(1, harness.toggleCount)
    }

    @Test
    fun cancelDuringSwallowAndFlaggedFinalLiftDoNotToggle() {
        val h = Harness(keyboardFingers = 3)
        h.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        h.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        h.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            h.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1060L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            h.send("cancel", ScreenTouchpadGateAction.CANCEL, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(0, h.toggleCount)
        assertFalse(h.gate.isSwallowing)

        val flaggedHarness = Harness(keyboardFingers = 3)
        flaggedHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        flaggedHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        flaggedHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            flaggedHarness.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1060L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            flaggedHarness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1065L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            flaggedHarness.send(
                "up1Canceled",
                ScreenTouchpadGateAction.UP,
                1070L,
                ids(1),
                xs(1),
                ys(1),
                flagsCanceled = true
            )
        )
        assertEquals(0, flaggedHarness.toggleCount)
        assertFalse(flaggedHarness.gate.isSwallowing)
    }

    @Test
    fun flaggedCanceledPendingEventNeverReplaysAndSwallowsWithoutToggle() {
        val moveHarness = Harness(keyboardFingers = 3)
        moveHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        moveHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        moveHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            moveHarness.send("m1", ScreenTouchpadGateAction.MOVE, 1020L, ids3, xs(3, 1f), ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            moveHarness.send(
                "mCanceled",
                ScreenTouchpadGateAction.MOVE,
                1030L,
                ids3,
                xs3,
                ys3,
                flagsCanceled = true
            )
        )
        assertEquals(listOf("d1", "d2"), moveHarness.forwarded)
        assertTrue(moveHarness.pending.isEmpty())
        assertEquals(1, moveHarness.cancelCount)
        assertTrue(moveHarness.gate.isSwallowing)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            moveHarness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1035L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            moveHarness.send("up1", ScreenTouchpadGateAction.UP, 1040L, ids(1), xs(1), ys(1))
        )
        assertEquals(0, moveHarness.toggleCount)
        assertFalse(moveHarness.gate.isSwallowing)

        val downHarness = Harness(keyboardFingers = 3)
        downHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        downHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        downHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            downHarness.send(
                "d4Canceled",
                ScreenTouchpadGateAction.POINTER_DOWN,
                1020L,
                ids(4),
                xs(4),
                ys(4),
                flagsCanceled = true
            )
        )
        assertEquals(listOf("d1", "d2"), downHarness.forwarded)
        assertTrue(downHarness.pending.isEmpty())
        assertEquals(1, downHarness.cancelCount)
        assertEquals(0, downHarness.toggleCount)
    }

    @Test
    fun swallowRevokesToggleOnFlaggedCanceledOrReplacementFinger() {
        val canceledThenAdded = Harness(keyboardFingers = 3)
        canceledThenAdded.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        canceledThenAdded.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        canceledThenAdded.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            canceledThenAdded.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1060L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            canceledThenAdded.send(
                "up2Canceled",
                ScreenTouchpadGateAction.POINTER_UP,
                1065L,
                ids(2),
                xs(2),
                ys(2),
                flagsCanceled = true
            )
        )
        assertTrue(canceledThenAdded.gate.isSwallowing)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            canceledThenAdded.send(
                "addedFinger",
                ScreenTouchpadGateAction.POINTER_DOWN,
                1068L,
                intArrayOf(100, 101, 200),
                xs3,
                ys3
            )
        )
        assertTrue(canceledThenAdded.gate.isSwallowing)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            canceledThenAdded.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1075L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            canceledThenAdded.send("up1", ScreenTouchpadGateAction.UP, 1080L, ids(1), xs(1), ys(1))
        )
        assertEquals(listOf("d1", "d2"), canceledThenAdded.forwarded)
        assertEquals(1, canceledThenAdded.cancelCount)
        assertEquals(0, canceledThenAdded.toggleCount)
        assertFalse(canceledThenAdded.gate.isSwallowing)

        val replacement = Harness(keyboardFingers = 3)
        replacement.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        replacement.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        replacement.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            replacement.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1060L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            replacement.send("d4", ScreenTouchpadGateAction.POINTER_DOWN, 1065L, ids(4), xs(4), ys(4))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            replacement.send("up3", ScreenTouchpadGateAction.POINTER_UP, 1070L, ids(3), xs(3), ys(3))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            replacement.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1075L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            replacement.send("up1", ScreenTouchpadGateAction.UP, 1080L, ids(1), xs(1), ys(1))
        )
        assertEquals(1, replacement.cancelCount)
        assertEquals(0, replacement.toggleCount)
        assertFalse(replacement.gate.isSwallowing)
    }

    @Test
    fun swallowFinalUpAfterTapWindowConsumesWithoutToggle() {
        val harness = Harness(keyboardFingers = 3)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 990L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 995L, ids(2), xs(2), ys(2))
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1000L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1050L, ids3, xs3, ys3)
        )
        assertTrue(harness.gate.isSwallowing)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("drag", ScreenTouchpadGateAction.MOVE, 1305L, ids(3), xs(3, 10f), ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1310L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1320L, ids(1), xs(1), ys(1))
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(1, harness.cancelCount)
        assertEquals(0, harness.toggleCount)
        assertFalse(harness.gate.isSwallowing)
    }

    @Test
    fun swallowFinalUpWithinTapWindowStillTogglesKeyboard() {
        val harness = Harness(keyboardFingers = 3)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 990L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 995L, ids(2), xs(2), ys(2))
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1000L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1050L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1260L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1299L, ids(1), xs(1), ys(1))
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(1, harness.cancelCount)
        assertEquals(1, harness.toggleCount)
        assertFalse(harness.gate.isSwallowing)
    }

    @Test
    fun swallowRemainingFingerDragBeyondExtremeRevokesToggleForMovePointerUpAndUp() {
        for (action in listOf(
            ScreenTouchpadGateAction.MOVE,
            ScreenTouchpadGateAction.POINTER_UP,
            ScreenTouchpadGateAction.UP
        )) {
            val harness = Harness(keyboardFingers = 3, slop = 10f)
            harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
            harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
            harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
            assertEquals(
                ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
                harness.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1060L, ids3, xs3, ys3)
            )
            assertTrue(harness.gate.isSwallowing)
            when (action) {
                ScreenTouchpadGateAction.MOVE -> {
                    assertEquals(
                        ScreenTouchpadGateCommand.CONSUME,
                        harness.send(
                            "drag",
                            ScreenTouchpadGateAction.MOVE,
                            1080L,
                            ids(2),
                            floatArrayOf(135f, 140f),
                            ys(2)
                        )
                    )
                    assertEquals(
                        ScreenTouchpadGateCommand.CONSUME,
                        harness.send(
                            "up2",
                            ScreenTouchpadGateAction.POINTER_UP,
                            1085L,
                            ids(2),
                            xs(2),
                            ys(2)
                        )
                    )
                    assertEquals(
                        ScreenTouchpadGateCommand.CONSUME,
                        harness.send("up1", ScreenTouchpadGateAction.UP, 1090L, ids(1), xs(1), ys(1))
                    )
                }

                ScreenTouchpadGateAction.POINTER_UP -> {
                    assertEquals(
                        ScreenTouchpadGateCommand.CONSUME,
                        harness.send(
                            "dragUp",
                            ScreenTouchpadGateAction.POINTER_UP,
                            1080L,
                            ids(2),
                            floatArrayOf(135f, 140f),
                            ys(2)
                        )
                    )
                    assertEquals(
                        ScreenTouchpadGateCommand.CONSUME,
                        harness.send("up1", ScreenTouchpadGateAction.UP, 1085L, ids(1), xs(1), ys(1))
                    )
                }

                ScreenTouchpadGateAction.UP -> {
                    assertEquals(
                        ScreenTouchpadGateCommand.CONSUME,
                        harness.send(
                            "dragFinal",
                            ScreenTouchpadGateAction.UP,
                            1080L,
                            ids(1),
                            floatArrayOf(135f),
                            floatArrayOf(100f)
                        )
                    )
                }

                else -> error("unexpected action $action")
            }
            assertEquals("action=$action", 0, harness.toggleCount)
            assertEquals("action=$action", 1, harness.cancelCount)
            assertEquals("action=$action", listOf("d1", "d2"), harness.forwarded)
            assertFalse("action=$action", harness.gate.isSwallowing)
        }
    }

    @Test
    fun swallowStationaryRemainingFingersStillTogglesKeyboardOnce() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1050L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("m2", ScreenTouchpadGateAction.MOVE, 1070L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, 1085L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("m1", ScreenTouchpadGateAction.MOVE, 1090L, ids(1), xs(1), ys(1))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            harness.send("up1", ScreenTouchpadGateAction.UP, 1100L, ids(1), xs(1), ys(1))
        )
        assertEquals(1, harness.toggleCount)
        assertEquals(1, harness.cancelCount)
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertFalse(harness.gate.isSwallowing)
    }

    @Test
    fun fullControlRouteHelperBypassesTouchOverrideOnlyWhenEnabled() {
        assertTrue(screenTouchpadRouteAllowed(fullControl = true, touchOverrideEnabled = true))
        assertTrue(screenTouchpadRouteAllowed(fullControl = true, touchOverrideEnabled = false))
        assertTrue(screenTouchpadRouteAllowed(fullControl = false, touchOverrideEnabled = false))
        assertFalse(screenTouchpadRouteAllowed(fullControl = false, touchOverrideEnabled = true))
    }

    @Test
    fun panZoomTakesOverAtThirdFingerBeforeNativeSend() {
        for (keyboardFingers in listOf(0, 3, 4)) {
            val harness = Harness(keyboardFingers = keyboardFingers, panZoom = true)
            assertEquals(
                ScreenTouchpadGateCommand.PASS_THROUGH,
                harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
            )
            assertEquals(
                ScreenTouchpadGateCommand.PASS_THROUGH,
                harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
            )
            assertEquals(
                ScreenTouchpadGateCommand.TAKEOVER,
                harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
            )
            assertEquals(listOf("d1", "d2"), harness.forwarded)
            assertTrue(harness.pending.isEmpty())
            assertEquals(1, harness.takeoverCount)
            assertEquals(0, harness.toggleCount)
            assertEquals(0, harness.cancelCount)
        }
    }

    @Test
    fun panZoomPassesSingleFingerAndDoesNotTakeOverWithoutThirdFinger() {
        val harness = Harness(keyboardFingers = 3, panZoom = true)
        val commands = listOf(
            harness.send("d1", ScreenTouchpadGateAction.DOWN, 10L, ids(1), xs(1), ys(1)),
            harness.send("m1", ScreenTouchpadGateAction.MOVE, 20L, ids(1), xs(1, 2f), ys(1)),
            harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 30L, ids(2), xs(2), ys(2)),
            harness.send("m2", ScreenTouchpadGateAction.MOVE, 40L, ids(2), xs(2, 2f), ys(2)),
            harness.send("u2", ScreenTouchpadGateAction.POINTER_UP, 50L, ids(2), xs(2), ys(2)),
            harness.send("u1", ScreenTouchpadGateAction.UP, 60L, ids(1), xs(1), ys(1))
        )
        assertTrue(commands.all { it == ScreenTouchpadGateCommand.PASS_THROUGH })
        assertEquals(listOf("d1", "m1", "d2", "m2", "u2", "u1"), harness.forwarded)
        assertEquals(0, harness.takeoverCount)
        assertTrue(harness.pending.isEmpty())
    }

    @Test
    fun pendingBufferIsBoundedAndFlushesInOrder() {
        val harness = Harness(keyboardFingers = 3, maxPendingFrames = 3)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send("m1", ScreenTouchpadGateAction.MOVE, 1015L, ids3, xs(3, 1f), ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send("m2", ScreenTouchpadGateAction.MOVE, 1020L, ids3, xs(3, 2f), ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("m3", ScreenTouchpadGateAction.MOVE, 1025L, ids3, xs(3, 3f), ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("m4", ScreenTouchpadGateAction.MOVE, 1027L, ids3, xs(3, 4f), ys3)
        )
        assertTrue(harness.gate.isPending)
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(listOf("d3", "m1", "m2"), harness.pending)
        assertEquals(2, harness.consumedCount)

        assertEquals(ScreenTouchpadGateCommand.REPLAY, harness.timeout(1310L))
        assertEquals(listOf("d1", "d2", "d3", "m1", "m2"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertFalse(harness.gate.isPending)
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
    }

    @Test
    fun highFrequencyStationaryTapBeyondPendingLimitDoesNotLeakNFingerFrame() {
        val harness = Harness(keyboardFingers = 3, slop = 10f)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        )
        var time = 1010L
        var excess = 0
        for (i in 1..80) {
            time += 2L
            val command = harness.send("m$i", ScreenTouchpadGateAction.MOVE, time, ids3, xs3, ys3)
            if (command == ScreenTouchpadGateCommand.CONSUME) {
                excess++
            } else {
                assertEquals("m$i", ScreenTouchpadGateCommand.PENDING, command)
            }
        }
        assertTrue(excess > 0)
        assertTrue(harness.gate.isPending)
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(64, harness.pending.size)

        val liftTime = time + 10L
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            harness.send("lift1", ScreenTouchpadGateAction.POINTER_UP, liftTime, ids3, xs3, ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("up2", ScreenTouchpadGateAction.POINTER_UP, liftTime + 5L, ids(2), xs(2), ys(2))
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            harness.send("up1", ScreenTouchpadGateAction.UP, liftTime + 10L, ids(1), xs(1), ys(1))
        )
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertFalse(harness.forwarded.contains("d3"))
        assertTrue(harness.pending.isEmpty())
        assertEquals(1, harness.toggleCount)
        assertEquals(1, harness.cancelCount)
    }

    @Test
    fun swipeAfterOvershootingPendingLimitStillReplaysNFingerDown() {
        val harness = Harness(keyboardFingers = 3, slop = 10f, maxPendingFrames = 3)
        harness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        harness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        harness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        harness.send("m1", ScreenTouchpadGateAction.MOVE, 1015L, ids3, xs(3, 1f), ys3)
        harness.send("m2", ScreenTouchpadGateAction.MOVE, 1020L, ids3, xs(3, 2f), ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("m3", ScreenTouchpadGateAction.MOVE, 1025L, ids3, xs(3, 3f), ys3)
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            harness.send("m4", ScreenTouchpadGateAction.MOVE, 1027L, ids3, xs(3, 4f), ys3)
        )
        assertTrue(harness.gate.isPending)
        assertEquals(listOf("d1", "d2"), harness.forwarded)
        assertEquals(listOf("d3", "m1", "m2"), harness.pending)

        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            harness.send("mBig", ScreenTouchpadGateAction.MOVE, 1030L, ids3, xs(3, 20f), ys3)
        )
        assertEquals(listOf("d1", "d2", "d3", "m1", "m2", "mBig"), harness.forwarded)
        assertTrue(harness.pending.isEmpty())
        assertFalse(harness.gate.isPending)
        assertEquals(0, harness.toggleCount)
        assertEquals(0, harness.cancelCount)
    }

    @Test
    fun resetClearsPendingAndSwallowForLifecycleCancellation() {
        val pendingHarness = Harness(keyboardFingers = 3)
        pendingHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        pendingHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        pendingHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertTrue(pendingHarness.gate.isPending)
        pendingHarness.gate.reset()
        assertFalse(pendingHarness.gate.isPending)
        assertNull(pendingHarness.timeout(2000L))
        assertEquals(listOf("d1", "d2"), pendingHarness.forwarded)
        assertEquals(0, pendingHarness.toggleCount)

        val swallowHarness = Harness(keyboardFingers = 3)
        swallowHarness.send("d1", ScreenTouchpadGateAction.DOWN, 1000L, ids(1), xs(1), ys(1))
        swallowHarness.send("d2", ScreenTouchpadGateAction.POINTER_DOWN, 1005L, ids(2), xs(2), ys(2))
        swallowHarness.send("d3", ScreenTouchpadGateAction.POINTER_DOWN, 1010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            swallowHarness.send("lift1", ScreenTouchpadGateAction.POINTER_UP, 1060L, ids3, xs3, ys3)
        )
        assertTrue(swallowHarness.gate.isSwallowing)
        swallowHarness.gate.reset()
        assertFalse(swallowHarness.gate.isSwallowing)
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            swallowHarness.send("lateUp", ScreenTouchpadGateAction.UP, 1070L, ids(1), xs(1), ys(1))
        )
        assertEquals(0, swallowHarness.toggleCount)
    }

    @Test
    fun nextGestureRecoveryAfterTapCancelAndReplay() {
        val harness = Harness(keyboardFingers = 3)
        val first = harness.tapNFingers(3, downTime = 1000L, prefix = "a")
        assertEquals(ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD, first.last())
        assertEquals(1, harness.toggleCount)

        val second = harness.tapNFingers(3, downTime = 2000L, prefix = "b")
        assertEquals(ScreenTouchpadGateCommand.PENDING, second[2])
        assertEquals(ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD, second.last())
        assertEquals(2, harness.toggleCount)

        harness.send("c.d1", ScreenTouchpadGateAction.DOWN, 3000L, ids(1), xs(1), ys(1))
        harness.send("c.d2", ScreenTouchpadGateAction.POINTER_DOWN, 3005L, ids(2), xs(2), ys(2))
        harness.send("c.d3", ScreenTouchpadGateAction.POINTER_DOWN, 3010L, ids3, xs3, ys3)
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL,
            harness.send("c.cancel", ScreenTouchpadGateAction.CANCEL, 3020L, ids3, xs3, ys3)
        )
        assertEquals(2, harness.toggleCount)

        val fourth = harness.tapNFingers(3, downTime = 4000L, prefix = "d")
        assertEquals(ScreenTouchpadGateCommand.PENDING, fourth[2])
        assertEquals(ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD, fourth.last())
        assertEquals(3, harness.toggleCount)
        assertTrue(harness.pending.isEmpty())
    }
}
