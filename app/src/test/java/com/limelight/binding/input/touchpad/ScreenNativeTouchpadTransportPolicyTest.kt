package com.limelight.binding.input.touchpad

import com.limelight.nvstream.jni.MoonBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenNativeTouchpadTransportPolicyTest {
    private val padWidth = 145.toShort()
    private val padHeight = 47.toShort()

    private data class CancelCall(val connection: Any, val widthMm: Short, val heightMm: Short)
    private data class FrameCall(
        val connection: Any,
        val contacts: List<Contact>,
        val widthMm: Short,
        val heightMm: Short,
        val buttonState: Byte
    )

    private class FakeScheduler : ScreenTouchpadDelayedScheduler {
        private var pendingTask: Runnable? = null
        private var dueAtMs = 0L
        var nowMs = 0L
        val scheduledDelays = mutableListOf<Long>()
        val allTasks = mutableListOf<Runnable>()

        val hasPending: Boolean
            get() = pendingTask != null

        override fun schedule(delayMs: Long, task: Runnable) {
            pendingTask = task
            dueAtMs = nowMs + delayMs
            scheduledDelays.add(delayMs)
            allTasks.add(task)
        }

        override fun cancel() {
            pendingTask = null
            dueAtMs = 0L
        }

        fun advanceBy(ms: Long) {
            nowMs += ms
            val task = pendingTask ?: return
            if (dueAtMs <= nowMs) {
                pendingTask = null
                task.run()
            }
        }

        /** Invokes a previously captured task even if the policy cancelled it. */
        fun fireCaptured(index: Int) {
            allTasks[index].run()
        }
    }

    private class Harness(
        var connection: Any? = CONNECTION_A,
        var connected: Boolean = true,
        var flags: Int = FLAG_EVENTS or FLAG_FRAME,
        retryDelays: LongArray = longArrayOf(16L, 50L, 100L)
    ) {
        val scheduler = FakeScheduler()
        val legacyCalls = mutableListOf<CancelCall>()
        val frameCancelCalls = mutableListOf<CancelCall>()
        val frameCalls = mutableListOf<FrameCall>()
        var legacyResult: (Any, Short, Short) -> Int = { _, _, _ -> 0 }
        var frameCancelResult: (Any, Short, Short) -> Int = { _, _, _ -> 0 }
        var frameSendResult: (Any, List<Contact>, Short, Short, Byte) -> Int =
            { _, _, _, _, _ -> 0 }
        val policy = ScreenNativeTouchpadTransportPolicy<Any>(
            scheduler = scheduler,
            currentConnection = { activeScreenTouchpadConnection(connected, connection) },
            hostFeatureFlags = { flags },
            sendFrame = { conn, contacts, width, height, buttonState ->
                frameCalls.add(
                    FrameCall(conn, contacts.toList(), width, height, buttonState)
                )
                frameSendResult(conn, contacts, width, height, buttonState)
            },
            sendLegacyCancel = { conn, width, height ->
                legacyCalls.add(CancelCall(conn, width, height))
                legacyResult(conn, width, height)
            },
            sendFrameCancel = { conn, width, height ->
                frameCancelCalls.add(CancelCall(conn, width, height))
                frameCancelResult(conn, width, height)
            },
            retryDelaysMs = retryDelays
        )

        fun sendPolicyFrame(
            conn: Any,
            contacts: List<Contact>,
            result: Int,
            widthMm: Short = PAD_WIDTH_MM,
            heightMm: Short = PAD_HEIGHT_MM
        ): Int {
            val previous = frameSendResult
            frameSendResult = { _, _, _, _, _ -> result }
            try {
                return policy.sendFrame(conn, contacts, widthMm, heightMm, 0)
            } finally {
                frameSendResult = previous
            }
        }

        fun failRelease(
            eventType: Byte = MoonBridge.LI_TOUCH_EVENT_UP,
            conn: Any = connection as Any
        ): Int = sendPolicyFrame(
            conn,
            listOf(Contact(eventType, 0, 0.5f, 0.5f, 1f)),
            -1
        )
    }

    @Test
    fun cancelPrefersLegacyEventWhenBothCapabilitiesAdvertised() {
        val harness = Harness(flags = FLAG_EVENTS or FLAG_FRAME)

        assertTrue(harness.policy.cancelNow(padWidth, padHeight))
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(CONNECTION_A, harness.legacyCalls.single().connection)
        assertEquals(padWidth, harness.legacyCalls.single().widthMm)
        assertEquals(padHeight, harness.legacyCalls.single().heightMm)
        assertTrue(harness.frameCancelCalls.isEmpty())
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
    }

    @Test
    fun frameOnlyHostUsesFrameCancelAll() {
        val harness = Harness(flags = FLAG_FRAME)

        assertTrue(harness.policy.cancelNow(padWidth, padHeight))
        assertTrue(harness.legacyCalls.isEmpty())
        assertEquals(1, harness.frameCancelCalls.size)
        assertEquals(padWidth, harness.frameCancelCalls.single().widthMm)
        assertEquals(padHeight, harness.frameCancelCalls.single().heightMm)
        assertFalse(harness.policy.hasPendingCleanup)
    }

    @Test
    fun legacyUnsupportedFallsBackToFrameAndStaysOnFrame() {
        val harness = Harness(flags = FLAG_EVENTS or FLAG_FRAME)
        harness.legacyResult = { _, _, _ -> MoonBridge.LI_ERR_UNSUPPORTED }

        assertTrue(harness.policy.cancelNow(padWidth, padHeight))
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(1, harness.frameCancelCalls.size)

        assertTrue(harness.policy.cancelNow(padWidth, padHeight))
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(2, harness.frameCancelCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
    }

    @Test
    fun legacyGenericFailureDoesNotSwitchProtocolAndRetriesLegacy() {
        val harness = Harness(flags = FLAG_EVENTS or FLAG_FRAME)
        harness.legacyResult = { _, _, _ -> -1 }

        assertFalse(harness.policy.cancelNow(padWidth, padHeight))
        assertEquals(1, harness.legacyCalls.size)
        assertTrue(harness.frameCancelCalls.isEmpty())
        assertTrue(harness.policy.hasPendingCleanup)
        assertTrue(harness.scheduler.hasPending)
        assertEquals(listOf(16L), harness.scheduler.scheduledDelays)

        harness.scheduler.advanceBy(16)
        assertEquals(2, harness.legacyCalls.size)
        assertTrue(harness.frameCancelCalls.isEmpty())
        assertEquals(listOf(16L, 50L), harness.scheduler.scheduledDelays)
        assertTrue(harness.policy.hasPendingCleanup)

        harness.legacyResult = { _, _, _ -> 0 }
        harness.scheduler.advanceBy(50)
        assertEquals(3, harness.legacyCalls.size)
        assertTrue(harness.frameCancelCalls.isEmpty())
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        harness.scheduler.advanceBy(1_000)
        assertEquals(3, harness.legacyCalls.size)
    }

    @Test
    fun legacyOnlyUnsupportedFailsWithoutFrameFallback() {
        val harness = Harness(flags = FLAG_EVENTS)
        harness.legacyResult = { _, _, _ -> MoonBridge.LI_ERR_UNSUPPORTED }

        assertFalse(harness.policy.cancelNow(padWidth, padHeight))
        assertEquals(1, harness.legacyCalls.size)
        assertTrue(harness.frameCancelCalls.isEmpty())
        assertTrue(harness.policy.hasPendingCleanup)
        assertTrue(harness.scheduler.hasPending)
    }

    @Test
    fun noCancelCapabilityIsNoOp() {
        val harness = Harness(flags = 0)

        assertTrue(harness.policy.cancelNow(padWidth, padHeight))
        assertTrue(harness.legacyCalls.isEmpty())
        assertTrue(harness.frameCancelCalls.isEmpty())
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
    }

    @Test
    fun frameCancelFailureSchedulesBoundedRetriesAndRecovers() {
        val harness = Harness(flags = FLAG_FRAME)
        harness.frameCancelResult = { _, _, _ -> -1 }

        assertFalse(harness.policy.cancelNow(padWidth, padHeight))
        assertEquals(1, harness.frameCancelCalls.size)
        assertTrue(harness.legacyCalls.isEmpty())
        assertTrue(harness.policy.hasPendingCleanup)
        assertEquals(listOf(16L), harness.scheduler.scheduledDelays)

        harness.frameCancelResult = { _, _, _ -> 0 }
        harness.scheduler.advanceBy(16)
        assertEquals(2, harness.frameCancelCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        harness.scheduler.advanceBy(1_000)
        assertEquals(2, harness.frameCancelCalls.size)
    }

    @Test
    fun releaseFailuresForUpAndSingleCancelScheduleCleanup() {
        for (eventType in listOf(
            MoonBridge.LI_TOUCH_EVENT_UP,
            MoonBridge.LI_TOUCH_EVENT_CANCEL
        )) {
            val harness = Harness(flags = FLAG_EVENTS or FLAG_FRAME)
            assertEquals(-1, harness.failRelease(eventType))
            assertTrue("eventType=$eventType", harness.policy.hasPendingCleanup)
            assertTrue(harness.scheduler.hasPending)
            assertEquals(listOf(16L), harness.scheduler.scheduledDelays)
            assertTrue("release failure must not send an immediate orphan cancel",
                harness.legacyCalls.isEmpty())
            assertTrue(harness.frameCancelCalls.isEmpty())
        }
    }

    @Test
    fun cancelAllFailureSchedulesCleanupRetries() {
        val harness = Harness(flags = FLAG_EVENTS or FLAG_FRAME)
        harness.legacyResult = { _, _, _ -> -1 }

        assertFalse(harness.policy.cancelNow(padWidth, padHeight))
        assertTrue(harness.policy.hasPendingCleanup)
        assertTrue(harness.scheduler.hasPending)
        assertEquals(listOf(16L), harness.scheduler.scheduledDelays)
    }

    @Test
    fun normalDownAndMoveFailuresDoNotScheduleCleanup() {
        val harness = Harness()
        val down = listOf(Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 1, 0.5f, 0.5f, 1f))
        val move = listOf(Contact(MoonBridge.LI_TOUCH_EVENT_MOVE, 1, 0.6f, 0.5f, 1f))

        assertEquals(-1, harness.sendPolicyFrame(CONNECTION_A, down, -1))
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
        assertEquals(-1, harness.sendPolicyFrame(CONNECTION_A, move, -1))
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
        assertTrue(harness.scheduler.scheduledDelays.isEmpty())
        assertEquals(2, harness.frameCalls.size)
    }

    @Test
    fun releaseFailureRetrySuccessClearsPendingAndStopsRetries() {
        val harness = Harness()

        assertEquals(-1, harness.failRelease())
        assertTrue(harness.policy.hasPendingCleanup)
        assertEquals(listOf(16L), harness.scheduler.scheduledDelays)

        harness.scheduler.advanceBy(16)
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(CONNECTION_A, harness.legacyCalls.single().connection)
        assertEquals(padWidth, harness.legacyCalls.single().widthMm)
        assertEquals(padHeight, harness.legacyCalls.single().heightMm)
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        harness.scheduler.advanceBy(1_000)
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(listOf(16L), harness.scheduler.scheduledDelays)
    }

    @Test
    fun releaseFailureRetriesAreBoundedThenNextDownRecovers() {
        val harness = Harness()
        harness.legacyResult = { _, _, _ -> -1 }

        assertEquals(-1, harness.failRelease())
        assertTrue(harness.policy.hasPendingCleanup)
        assertTrue(harness.legacyCalls.isEmpty())

        harness.scheduler.advanceBy(16)
        assertEquals(1, harness.legacyCalls.size)
        harness.scheduler.advanceBy(50)
        assertEquals(2, harness.legacyCalls.size)
        harness.scheduler.advanceBy(100)
        assertEquals(3, harness.legacyCalls.size)

        assertTrue(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
        assertEquals(listOf(16L, 50L, 100L), harness.scheduler.scheduledDelays)
        harness.scheduler.advanceBy(1_000)
        assertEquals(3, harness.legacyCalls.size)
        assertTrue(harness.policy.hasPendingCleanup)

        harness.legacyResult = { _, _, _ -> 0 }
        assertTrue(harness.policy.handleNewNativeDown())
        assertEquals(4, harness.legacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        assertTrue(harness.policy.handleNewNativeDown())
        harness.scheduler.advanceBy(1_000)
        assertEquals(4, harness.legacyCalls.size)
    }

    @Test
    fun newDownBlocksWhenCleanupFailsThenNextDownCanRecover() {
        val harness = Harness()
        harness.legacyResult = { _, _, _ -> -1 }
        assertEquals(-1, harness.failRelease())

        assertFalse(harness.policy.handleNewNativeDown())
        assertEquals(1, harness.legacyCalls.size)
        assertTrue(harness.policy.hasPendingCleanup)
        assertTrue(harness.scheduler.hasPending)

        harness.legacyResult = { _, _, _ -> 0 }
        assertTrue(harness.policy.handleNewNativeDown())
        assertEquals(2, harness.legacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
    }

    @Test
    fun newDownCleanupSuccessCancelsPendingRetryAndStaleTimerCannotCancelGesture() {
        val harness = Harness()
        harness.legacyResult = { _, _, _ -> 0 }
        assertEquals(-1, harness.failRelease())
        assertEquals(1, harness.scheduler.allTasks.size)

        assertTrue(harness.policy.handleNewNativeDown())
        assertEquals(1, harness.legacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        // Even if a stale posted runnable is invoked, it must not cancel the new gesture.
        harness.scheduler.fireCaptured(0)
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(0, harness.frameCancelCalls.size)
        harness.scheduler.advanceBy(1_000)
        assertEquals(1, harness.legacyCalls.size)

        // The next normal DOWN needs no extra cleanup.
        assertTrue(harness.policy.handleNewNativeDown())
        assertEquals(1, harness.legacyCalls.size)
    }

    @Test
    fun timerRecoveryAfterFailedNewDownLetsFollowingDownProceed() {
        val harness = Harness()
        harness.legacyResult = { _, _, _ -> -1 }
        assertEquals(-1, harness.failRelease())

        assertFalse(harness.policy.handleNewNativeDown())
        assertEquals(1, harness.legacyCalls.size)

        harness.legacyResult = { _, _, _ -> 0 }
        harness.scheduler.advanceBy(16)
        assertEquals(2, harness.legacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        assertTrue(harness.policy.handleNewNativeDown())
        assertEquals(2, harness.legacyCalls.size)
    }

    @Test
    fun partialLiftFailureResetsHandlerStopsResidualFramesAndSchedulesCleanup() {
        val harness = Harness()
        val transport = object : ScreenTouchpadTransport {
            override fun sendFrame(
                contacts: List<Contact>,
                widthMm: Short,
                heightMm: Short,
                buttonState: Byte
            ): Boolean = harness.policy.sendFrame(
                CONNECTION_A, contacts, widthMm, heightMm, buttonState
            ) == 0

            override fun cancelAll(): Boolean = harness.policy.cancelNow()
        }
        val handler = ScreenNativeTouchpadHandler()
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(TouchSample(0, 0.2f, 0.5f, 1f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 0
            )
        )
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(
                    TouchSample(0, 0.2f, 0.5f, 1f),
                    TouchSample(1, 0.6f, 0.5f, 1f)
                ),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 1
            )
        )
        harness.frameSendResult = { _, contacts, _, _, _ ->
            if (contacts.any {
                    it.eventType == MoonBridge.LI_TOUCH_EVENT_UP ||
                        it.eventType == MoonBridge.LI_TOUCH_EVENT_CANCEL
                }
            ) {
                -1
            } else {
                0
            }
        }

        assertFalse(
            handler.handleFrame(
                TouchFrameAction.UP,
                listOf(
                    TouchSample(0, 0.2f, 0.5f, 1f),
                    TouchSample(1, 0.6f, 0.5f, 1f)
                ),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 0
            )
        )
        assertTrue(handler.consumeReleaseFailure())
        assertTrue(harness.policy.hasPendingCleanup)
        assertTrue(harness.scheduler.hasPending)
        assertEquals(listOf(16L), harness.scheduler.scheduledDelays)
        val framesAfterFailure = harness.frameCalls.size

        // Local contacts were reset: no residual MOVE or UP may be sent.
        assertFalse(
            handler.handleFrame(
                TouchFrameAction.MOVE,
                listOf(TouchSample(1, 0.6f, 0.5f, 1f)),
                padWidth,
                padHeight,
                transport
            )
        )
        assertFalse(
            handler.handleFrame(
                TouchFrameAction.UP,
                listOf(TouchSample(1, 0.6f, 0.5f, 1f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 1
            )
        )
        assertEquals(framesAfterFailure, harness.frameCalls.size)

        // Cleanup succeeds and a later new DOWN starts a clean gesture.
        harness.frameSendResult = { _, _, _, _, _ -> 0 }
        harness.scheduler.advanceBy(16)
        assertEquals(1, harness.legacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
        val framesBeforeNewDown = harness.frameCalls.size
        assertTrue(
            handler.handleFrame(
                TouchFrameAction.DOWN,
                listOf(TouchSample(2, 0.3f, 0.3f, 1f)),
                padWidth,
                padHeight,
                transport,
                actionPointerId = 2
            )
        )
        assertEquals(framesBeforeNewDown + 1, harness.frameCalls.size)
        assertEquals(
            MoonBridge.LI_TOUCH_EVENT_DOWN,
            harness.frameCalls.last().contacts.single().eventType
        )
    }

    @Test
    fun reconnectionAndDisconnectNeverResendPendingCleanupToNewSession() {
        val harness = Harness(connection = CONNECTION_A)
        harness.legacyResult = { _, _, _ -> 0 }
        assertEquals(-1, harness.failRelease())
        assertTrue(harness.policy.hasPendingCleanup)

        harness.connection = CONNECTION_B
        harness.scheduler.advanceBy(16)
        assertTrue(harness.legacyCalls.isEmpty())
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        // A new failure on the new connection is bound only to that connection.
        assertEquals(-1, harness.failRelease(conn = CONNECTION_B))
        harness.scheduler.advanceBy(16)
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(CONNECTION_B, harness.legacyCalls.single().connection)
        assertFalse(harness.policy.hasPendingCleanup)

        // Disconnect drops pending retry immediately without sending.
        assertEquals(-1, harness.failRelease(conn = CONNECTION_B))
        harness.connection = null
        harness.scheduler.advanceBy(16)
        assertEquals(1, harness.legacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
    }

    @Test
    fun resetForNewConnectionCancelsRetriesAndClearsProtocolFallbackCache() {
        val harness = Harness(flags = FLAG_EVENTS or FLAG_FRAME)
        harness.legacyResult = { _, _, _ -> MoonBridge.LI_ERR_UNSUPPORTED }
        assertTrue(harness.policy.cancelNow(padWidth, padHeight))
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(1, harness.frameCancelCalls.size)

        harness.policy.resetForNewConnection()
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        harness.legacyResult = { _, _, _ -> 0 }
        assertTrue(harness.policy.cancelNow(padWidth, padHeight))
        assertEquals(2, harness.legacyCalls.size)
        assertEquals(1, harness.frameCancelCalls.size)

        harness.legacyResult = { _, _, _ -> -1 }
        assertEquals(-1, harness.failRelease())
        assertTrue(harness.scheduler.hasPending)
        harness.policy.resetForNewConnection()
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
        val callsBefore = harness.legacyCalls.size
        harness.scheduler.advanceBy(1_000)
        assertEquals(callsBefore, harness.legacyCalls.size)
    }

    @Test
    fun pendingCleanupSurvivesSameConnectionSyncForModeSwitch() {
        val harness = Harness()
        assertEquals(-1, harness.failRelease())
        assertTrue(harness.policy.hasPendingCleanup)

        // Mode switches keep the same connection, so cleanup must not be forgotten.
        harness.policy.syncConnection()
        assertTrue(harness.policy.hasPendingCleanup)
        assertTrue(harness.scheduler.hasPending)

        harness.scheduler.advanceBy(16)
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(CONNECTION_A, harness.legacyCalls.single().connection)
        assertFalse(harness.policy.hasPendingCleanup)
    }

    @Test
    fun retainedConnectionObjectDisconnectedExitsPendingRetryAndDoesNotResend() {
        assertEquals(CONNECTION_A, activeScreenTouchpadConnection(true, CONNECTION_A))
        assertNull(activeScreenTouchpadConnection(false, CONNECTION_A))
        assertNull(activeScreenTouchpadConnection(true, null))

        val harness = Harness(connection = CONNECTION_A)
        harness.legacyResult = { _, _, _ -> -1 }
        assertEquals(-1, harness.failRelease())
        assertTrue(harness.policy.hasPendingCleanup)

        // stopConnection can keep the connection object non-null after connected turns false.
        harness.connected = false
        harness.legacyResult = { _, _, _ -> 0 }
        harness.scheduler.advanceBy(16)
        assertTrue(harness.legacyCalls.isEmpty())
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        // Same object still referenced but disconnected: no cancel/retry may reach JNI.
        assertTrue(harness.policy.cancelNow())
        assertTrue(harness.legacyCalls.isEmpty())
        assertTrue(harness.frameCancelCalls.isEmpty())

        // Re-activating the retained connection object must not resend the old cleanup.
        harness.connected = true
        harness.scheduler.advanceBy(1_000)
        assertTrue(harness.legacyCalls.isEmpty())
        assertFalse(harness.policy.hasPendingCleanup)

        // A fresh failure after reconnection still schedules cleanup normally.
        harness.legacyResult = { _, _, _ -> -1 }
        assertEquals(-1, harness.failRelease())
        harness.scheduler.advanceBy(16)
        assertEquals(1, harness.legacyCalls.size)
        assertEquals(CONNECTION_A, harness.legacyCalls.single().connection)
    }

    @Test
    fun staleSchedulerTaskCannotRunCurrentOrOldCallback() {
        val posted = mutableListOf<Pair<Runnable, Long>>()
        val removed = mutableListOf<Runnable>()
        val scheduler = ScreenTouchpadSerialScheduler(
            postDelayed = { task, delayMs -> posted.add(task to delayMs) },
            removeCallbacks = { task -> removed.add(task) }
        )
        var firstRuns = 0
        var secondRuns = 0

        scheduler.schedule(16) { firstRuns++ }
        scheduler.schedule(50) { secondRuns++ }
        assertEquals(1, removed.size)
        assertEquals(posted[0].first, removed.single())
        assertEquals(50L, posted[1].second)

        // Invoking the stale captured runnable directly must not execute any callback.
        posted[0].first.run()
        assertEquals(0, firstRuns)
        assertEquals(0, secondRuns)

        posted[1].first.run()
        assertEquals(0, firstRuns)
        assertEquals(1, secondRuns)
        posted[1].first.run()
        assertEquals(1, secondRuns)
    }

    @Test
    fun repeatedReleaseFailureKeepsSingleDelayedTask() {
        val harness = Harness()
        assertEquals(-1, harness.failRelease())
        assertEquals(-1, harness.failRelease())

        assertTrue(harness.policy.hasPendingCleanup)
        assertEquals(1, harness.scheduler.allTasks.size)
        assertEquals(listOf(16L), harness.scheduler.scheduledDelays)

        harness.scheduler.advanceBy(16)
        assertEquals(1, harness.legacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
    }

    companion object {
        private const val FLAG_EVENTS = 0x10
        private const val FLAG_FRAME = 0x20
        private const val CONNECTION_A = "conn-A"
        private const val CONNECTION_B = "conn-B"
        private const val PAD_WIDTH_MM: Short = 145
        private const val PAD_HEIGHT_MM: Short = 47
    }
}
