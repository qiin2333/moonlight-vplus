package com.limelight.binding.input.touchpad

import com.limelight.nvstream.jni.MoonBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTouchpadKeyboardFramesTest {
    private data class SentFrame(
        val contacts: List<Contact>,
        val widthMm: Short,
        val heightMm: Short,
        val buttonState: Byte
    )

    private class RecordingTransport(
        private val timeline: MutableList<String>
    ) : ScreenTouchpadTransport {
        val frames = mutableListOf<SentFrame>()
        var cancelAllCalls = 0
            private set

        override fun sendFrame(
            contacts: List<Contact>,
            widthMm: Short,
            heightMm: Short,
            buttonState: Byte
        ): Boolean {
            frames.add(SentFrame(contacts.toList(), widthMm, heightMm, buttonState))
            timeline.add(
                "send:[" + contacts.joinToString(",") {
                    "${it.pointerId}:${eventName(it.eventType)}"
                } + "]"
            )
            return true
        }

        override fun cancelAll(): Boolean {
            cancelAllCalls++
            timeline.add("cancel")
            return true
        }
    }

    private class FrameRouter(
        private val keyboardFingers: Int = 3,
        private val slop: Float = 10f
    ) {
        val handler = ScreenNativeTouchpadHandler()
        val timeline = mutableListOf<String>()
        val transport = RecordingTransport(timeline)
        private val gate = ScreenTouchpadGestureGate()
        private val input = ScreenTouchpadGateInput()
        private val pending = ArrayDeque<PendingFrame>()

        var keyboardToggles = 0
            private set

        private data class PendingFrame(
            val action: TouchFrameAction,
            val samples: List<TouchSample>,
            val actionPointerId: Int,
            val canceled: Boolean
        )

        fun send(
            action: ScreenTouchpadGateAction,
            actionPointerId: Int,
            eventTime: Long,
            pointerIds: IntArray,
            xs: FloatArray,
            ys: FloatArray,
            flagsCanceled: Boolean = false,
            historyX: Array<FloatArray>? = null,
            historyY: Array<FloatArray>? = null
        ): ScreenTouchpadGateCommand {
            val count = pointerIds.size
            input.action = action
            input.eventTime = eventTime
            input.pointerCount = count
            input.flagsCanceled = flagsCanceled
            input.fullControl = false
            input.keyboardFingers = keyboardFingers
            input.panZoomEnabled = false
            input.slop = slop
            input.setPointers(pointerIds, xs, ys)
            val history = historyX?.firstOrNull()?.size ?: 0
            input.historySize = history
            if (history > 0 && historyX != null && historyY != null) {
                input.ensureHistoryCapacity(count, history)
                for (i in 0 until count) {
                    historyX[i].copyInto(input.historyX[i], 0, 0, history)
                    historyY[i].copyInto(input.historyY[i], 0, 0, history)
                }
            }

            val command = gate.decide(input)
            val touchAction = when (action) {
                ScreenTouchpadGateAction.DOWN,
                ScreenTouchpadGateAction.POINTER_DOWN -> TouchFrameAction.DOWN

                ScreenTouchpadGateAction.MOVE -> TouchFrameAction.MOVE

                ScreenTouchpadGateAction.POINTER_UP,
                ScreenTouchpadGateAction.UP -> TouchFrameAction.UP

                ScreenTouchpadGateAction.CANCEL -> TouchFrameAction.CANCEL
                ScreenTouchpadGateAction.OTHER -> null
            }
            val frame = touchAction?.let {
                PendingFrame(
                    action = it,
                    samples = (0 until count).map { i ->
                        TouchSample(pointerIds[i], xs[i] / 1000f, ys[i] / 1000f, 1f)
                    },
                    actionPointerId = actionPointerId,
                    canceled = flagsCanceled
                )
            }
            when (command) {
                ScreenTouchpadGateCommand.PASS_THROUGH -> frame?.let { dispatch(it) }
                ScreenTouchpadGateCommand.PENDING -> frame?.let { pending.addLast(it) }
                ScreenTouchpadGateCommand.REPLAY -> flushPending()
                ScreenTouchpadGateCommand.REPLAY_AND_PASS -> {
                    flushPending()
                    frame?.let { dispatch(it) }
                }

                ScreenTouchpadGateCommand.TAKEOVER -> frame?.let { dispatch(it) }
                ScreenTouchpadGateCommand.CANCEL,
                ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW -> {
                    pending.clear()
                    handler.cancelAll(transport)
                }

                ScreenTouchpadGateCommand.CONSUME -> Unit
                ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD -> {
                    keyboardToggles++
                    timeline.add("toggleKeyboard")
                }
            }
            return command
        }

        private fun flushPending() {
            while (pending.isNotEmpty()) {
                dispatch(pending.removeFirst())
            }
        }

        private fun dispatch(frame: PendingFrame) {
            handler.handleFrame(
                action = frame.action,
                samples = frame.samples,
                widthMm = 100.toShort(),
                heightMm = 100.toShort(),
                transport = transport,
                actionPointerId = frame.actionPointerId,
                canceled = frame.canceled
            )
        }
    }

    @Test
    fun singleFingerLiftDriftTapSendsNoThirdFingerFrameCancelsOnceAndTogglesOnce() {
        val router = FrameRouter()
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.DOWN,
                1,
                1000L,
                intArrayOf(1),
                floatArrayOf(100f),
                floatArrayOf(500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.POINTER_DOWN,
                2,
                1005L,
                intArrayOf(1, 2),
                floatArrayOf(100f, 140f),
                floatArrayOf(500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            router.send(
                ScreenTouchpadGateAction.POINTER_DOWN,
                3,
                1010L,
                intArrayOf(1, 2, 3),
                floatArrayOf(100f, 140f, 180f),
                floatArrayOf(500f, 500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            router.send(
                ScreenTouchpadGateAction.POINTER_UP,
                3,
                1060L,
                intArrayOf(1, 2, 3),
                floatArrayOf(100f, 140f, 198f),
                floatArrayOf(500f, 500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            router.send(
                ScreenTouchpadGateAction.POINTER_UP,
                2,
                1065L,
                intArrayOf(1, 2),
                floatArrayOf(100f, 140f),
                floatArrayOf(500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME_TOGGLE_KEYBOARD,
            router.send(
                ScreenTouchpadGateAction.UP,
                1,
                1070L,
                intArrayOf(1),
                floatArrayOf(100f),
                floatArrayOf(500f)
            )
        )

        assertEquals(
            listOf(
                "send:[1:DOWN]",
                "send:[2:DOWN,1:MOVE]",
                "cancel",
                "toggleKeyboard"
            ),
            router.timeline
        )
        assertEquals(2, router.transport.frames.size)
        assertTrue(router.transport.frames.all { it.contacts.size <= 2 })
        assertTrue(
            router.transport.frames.none { frame ->
                frame.contacts.any { it.pointerId == 3 }
            }
        )
        assertEquals(1, router.transport.cancelAllCalls)
        assertEquals(1, router.keyboardToggles)

        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.DOWN,
                11,
                2000L,
                intArrayOf(11),
                floatArrayOf(300f),
                floatArrayOf(500f)
            )
        )
        assertEquals("send:[11:DOWN]", router.timeline.last())
        assertEquals(3, router.transport.frames.size)
        assertEquals(1, router.transport.cancelAllCalls)
        assertEquals(1, router.keyboardToggles)
    }

    @Test
    fun multiFingerSlideReplaysPendingDownThenSendsMovesWithoutCancel() {
        val router = FrameRouter()
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.DOWN,
                1,
                1000L,
                intArrayOf(1),
                floatArrayOf(100f),
                floatArrayOf(500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.POINTER_DOWN,
                2,
                1005L,
                intArrayOf(1, 2),
                floatArrayOf(100f, 140f),
                floatArrayOf(500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            router.send(
                ScreenTouchpadGateAction.POINTER_DOWN,
                3,
                1010L,
                intArrayOf(1, 2, 3),
                floatArrayOf(100f, 140f, 180f),
                floatArrayOf(500f, 500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.REPLAY_AND_PASS,
            router.send(
                ScreenTouchpadGateAction.MOVE,
                -1,
                1020L,
                intArrayOf(1, 2, 3),
                floatArrayOf(120f, 160f, 180f),
                floatArrayOf(500f, 500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.POINTER_UP,
                3,
                1030L,
                intArrayOf(1, 2, 3),
                floatArrayOf(120f, 160f, 180f),
                floatArrayOf(500f, 500f, 500f)
            )
        )

        assertEquals(
            listOf(
                "send:[1:DOWN]",
                "send:[2:DOWN,1:MOVE]",
                "send:[3:DOWN,1:MOVE,2:MOVE]",
                "send:[1:MOVE,2:MOVE,3:MOVE]",
                "send:[1:MOVE,2:MOVE,3:UP]"
            ),
            router.timeline
        )
        assertEquals(5, router.transport.frames.size)
        assertEquals(0, router.transport.cancelAllCalls)
        assertEquals(0, router.keyboardToggles)
    }

    @Test
    fun singleFingerExtremeDriftCancelsWithoutKeyboardOrFramesAndNextGestureRecovers() {
        val router = FrameRouter()
        router.send(
            ScreenTouchpadGateAction.DOWN,
            1,
            1000L,
            intArrayOf(1),
            floatArrayOf(100f),
            floatArrayOf(500f)
        )
        router.send(
            ScreenTouchpadGateAction.POINTER_DOWN,
            2,
            1005L,
            intArrayOf(1, 2),
            floatArrayOf(100f, 140f),
            floatArrayOf(500f, 500f)
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            router.send(
                ScreenTouchpadGateAction.POINTER_DOWN,
                3,
                1010L,
                intArrayOf(1, 2, 3),
                floatArrayOf(100f, 140f, 180f),
                floatArrayOf(500f, 500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            router.send(
                ScreenTouchpadGateAction.MOVE,
                -1,
                1020L,
                intArrayOf(1, 2, 3),
                floatArrayOf(135f, 140f, 180f),
                floatArrayOf(500f, 500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            router.send(
                ScreenTouchpadGateAction.POINTER_UP,
                2,
                1025L,
                intArrayOf(1, 2),
                floatArrayOf(100f, 140f),
                floatArrayOf(500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            router.send(
                ScreenTouchpadGateAction.UP,
                1,
                1030L,
                intArrayOf(1),
                floatArrayOf(100f),
                floatArrayOf(500f)
            )
        )
        assertEquals(
            listOf(
                "send:[1:DOWN]",
                "send:[2:DOWN,1:MOVE]",
                "cancel"
            ),
            router.timeline
        )
        assertEquals(2, router.transport.frames.size)
        assertEquals(1, router.transport.cancelAllCalls)
        assertEquals(0, router.keyboardToggles)

        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.DOWN,
                20,
                2000L,
                intArrayOf(20),
                floatArrayOf(400f),
                floatArrayOf(500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.MOVE,
                -1,
                2010L,
                intArrayOf(20),
                floatArrayOf(420f),
                floatArrayOf(500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.UP,
                20,
                2020L,
                intArrayOf(20),
                floatArrayOf(420f),
                floatArrayOf(500f)
            )
        )
        assertEquals(
            listOf(
                "send:[1:DOWN]",
                "send:[2:DOWN,1:MOVE]",
                "cancel",
                "send:[20:DOWN]",
                "send:[20:MOVE]",
                "send:[20:UP]"
            ),
            router.timeline
        )
        assertEquals(1, router.transport.cancelAllCalls)
        assertEquals(0, router.keyboardToggles)
    }

    @Test
    fun swallowedTapRevokesKeyboardWhenRemainingFingersDragBeyondExtreme() {
        val router = FrameRouter()
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.DOWN,
                1,
                1000L,
                intArrayOf(1),
                floatArrayOf(100f),
                floatArrayOf(500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PASS_THROUGH,
            router.send(
                ScreenTouchpadGateAction.POINTER_DOWN,
                2,
                1005L,
                intArrayOf(1, 2),
                floatArrayOf(100f, 140f),
                floatArrayOf(500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.PENDING,
            router.send(
                ScreenTouchpadGateAction.POINTER_DOWN,
                3,
                1010L,
                intArrayOf(1, 2, 3),
                floatArrayOf(100f, 140f, 180f),
                floatArrayOf(500f, 500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CANCEL_AND_SWALLOW,
            router.send(
                ScreenTouchpadGateAction.POINTER_UP,
                3,
                1060L,
                intArrayOf(1, 2, 3),
                floatArrayOf(100f, 140f, 180f),
                floatArrayOf(500f, 500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            router.send(
                ScreenTouchpadGateAction.MOVE,
                -1,
                1080L,
                intArrayOf(1, 2),
                floatArrayOf(135f, 140f),
                floatArrayOf(500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            router.send(
                ScreenTouchpadGateAction.POINTER_UP,
                2,
                1085L,
                intArrayOf(1, 2),
                floatArrayOf(100f, 140f),
                floatArrayOf(500f, 500f)
            )
        )
        assertEquals(
            ScreenTouchpadGateCommand.CONSUME,
            router.send(
                ScreenTouchpadGateAction.UP,
                1,
                1090L,
                intArrayOf(1),
                floatArrayOf(100f),
                floatArrayOf(500f)
            )
        )

        assertEquals(
            listOf(
                "send:[1:DOWN]",
                "send:[2:DOWN,1:MOVE]",
                "cancel"
            ),
            router.timeline
        )
        assertEquals(1, router.transport.cancelAllCalls)
        assertEquals(0, router.keyboardToggles)
    }

    companion object {
        private fun eventName(type: Byte): String = when (type.toInt()) {
            MoonBridge.LI_TOUCH_EVENT_DOWN.toInt() -> "DOWN"
            MoonBridge.LI_TOUCH_EVENT_UP.toInt() -> "UP"
            MoonBridge.LI_TOUCH_EVENT_MOVE.toInt() -> "MOVE"
            MoonBridge.LI_TOUCH_EVENT_CANCEL.toInt() -> "CANCEL"
            else -> type.toString()
        }
    }
}
