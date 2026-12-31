package com.limelight.binding.input.touchpad

import android.view.MotionEvent.*
import com.limelight.nvstream.jni.MoonBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeTouchpadArbiterTest {
    private val padWidth = 145.toShort()
    private val padHeight = 47.toShort()

    private class FakeScheduler : ScreenTouchpadDelayedScheduler {
        private var pendingTask: Runnable? = null
        private var dueAtMs = 0L
        private var nowMs = 0L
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

        fun fireCaptured(index: Int) {
            allTasks[index].run()
        }
    }

    private class Harness {
        val scheduler = FakeScheduler()
        val screenLegacyCalls = mutableListOf<Long>()
        val screenFrameCancelCalls = mutableListOf<Long>()
        val screenFrameCalls = mutableListOf<Contact>()
        var screenLegacyResult = 0
        var screenFrameCancelResult = 0
        var screenFrameResult = 0
        var connection: Any? = CONNECTION_A
        var connected = true
        var screenActive = false

        val policy = ScreenNativeTouchpadTransportPolicy<Any>(
            scheduler = scheduler,
            currentConnection = { activeScreenTouchpadConnection(connected, connection) },
            hostFeatureFlags = { FLAG_EVENTS or FLAG_FRAME },
            sendFrame = { _, contacts, _, _, _ ->
                screenFrameCalls.addAll(contacts)
                screenFrameResult
            },
            sendLegacyCancel = { _, _, _ ->
                screenLegacyCalls.add(1L)
                screenLegacyResult
            },
            sendFrameCancel = { _, _, _ ->
                screenFrameCancelCalls.add(1L)
                screenFrameCancelResult
            }
        )
        val arbiter = NativeTouchpadArbiter(
            screenSequenceActive = { screenActive },
            cleanupScreenPending = { policy.handleNewNativeDown() }
        )
        val rightEvents = mutableListOf<Boolean>()
        var gesture = HardwareTouchpadGesture { rightEvents.add(it) }
        val forwarded = mutableListOf<Int>()
        var scrolls = 0
        var hardwareCancels = 0
        var hardwareCancelResult = true

        fun hardware(
            action: Int,
            deviceId: Int = 1,
            desktop: Boolean = true,
            captured: Boolean = false,
            accepted: Boolean = true,
            buttonDown: Boolean = false,
            secondary: Boolean = false,
            corner: Boolean = false,
            fingers: Int = 1
        ) {
            val buttons = (if (buttonDown) BUTTON_PRIMARY else 0) or
                (if (secondary) BUTTON_SECONDARY else 0)
            gesture.dispatch(
                deviceId, action, desktop, captured, buttons, fingers,
                isRightCorner = { corner },
                sendContacts = {
                    forwarded.add(action)
                    accepted
                },
                sendScroll = { scrolls++ },
                sendCancel = {
                    hardwareCancels++
                    hardwareCancelResult
                },
                allowHardwareStart = { arbiter.allowHardwareStart() }
            )
        }

        fun removeDevice(deviceId: Int) {
            gesture.forgetBlockedDevice(deviceId)
            if (gesture.ownsDevice(deviceId)) {
                gesture.cancel {
                    hardwareCancels++
                    hardwareCancelResult
                }
            }
        }

        fun screenDown(): Boolean {
            if (!gesture.allowScreenStart {
                    hardwareCancels++
                    hardwareCancelResult
                }) {
                return false
            }
            if (!policy.handleNewNativeDown()) return false
            screenActive = true
            return true
        }

        fun screenUp() {
            screenActive = false
        }

        fun failScreenRelease() {
            screenFrameResult = -1
            try {
                assertEquals(
                    -1,
                    policy.sendFrame(
                        CONNECTION_A,
                        listOf(Contact(MoonBridge.LI_TOUCH_EVENT_UP, 0, 0.5f, 0.5f, 1f)),
                        PAD_WIDTH_MM,
                        PAD_HEIGHT_MM,
                        0
                    )
                )
            } finally {
                screenFrameResult = 0
            }
            screenActive = false
        }

        fun reconnect() {
            policy.resetForNewConnection()
            gesture = HardwareTouchpadGesture { rightEvents.add(it) }
            screenActive = false
            forwarded.clear()
            rightEvents.clear()
            scrolls = 0
            hardwareCancels = 0
        }
    }

    @Test
    fun screenFirstRejectsHardwareSequenceButAllowsOtherDeviceAndScroll() {
        val harness = Harness()
        assertTrue(harness.screenDown())

        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_MOVE, deviceId = 1)
        harness.hardware(ACTION_SCROLL, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())
        assertEquals(1, harness.scrolls)

        // A blocked device must not swallow another device's independent new gesture.
        harness.screenUp()
        harness.hardware(ACTION_DOWN, deviceId = 2)
        assertEquals(listOf(ACTION_DOWN), harness.forwarded)
        harness.hardware(ACTION_MOVE, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN), harness.forwarded)
        harness.hardware(ACTION_UP, deviceId = 2)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)

        // A new DOWN recovers the dropped tail.
        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(
            listOf(ACTION_DOWN, ACTION_UP, ACTION_DOWN, ACTION_UP),
            harness.forwarded
        )
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun hardwareFirstRejectsScreenWithoutSendingScreenCancel() {
        val harness = Harness()
        harness.hardware(ACTION_DOWN, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN), harness.forwarded)

        assertFalse(harness.screenDown())
        assertFalse(harness.screenActive)
        harness.hardware(ACTION_MOVE, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_MOVE), harness.forwarded)
        assertFalse(harness.screenDown())
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
        assertEquals(0, harness.hardwareCancels)

        harness.hardware(ACTION_UP, deviceId = 1)
        assertTrue(harness.screenDown())
        assertTrue(harness.screenActive)
        assertEquals(0, harness.policy.sendFrame(
            CONNECTION_A,
            listOf(Contact(MoonBridge.LI_TOUCH_EVENT_DOWN, 0, 0.5f, 0.5f, 1f)),
            padWidth,
            padHeight,
            0
        ))
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun heldPrimaryButtonAcrossLastFingerUpKeepsHardwareOwnerAgainstScreen() {
        val harness = Harness()
        harness.hardware(ACTION_DOWN, buttonDown = true)
        harness.hardware(ACTION_UP, buttonDown = true)
        assertFalse(harness.screenDown())

        harness.hardware(ACTION_BUTTON_RELEASE)
        assertTrue(harness.screenDown())
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
    }

    @Test
    fun hardwareCancelFailureRetriesBeforeAllowingScreen() {
        val harness = Harness()
        harness.hardware(ACTION_BUTTON_PRESS, buttonDown = true)
        harness.hardwareCancelResult = false
        harness.hardware(ACTION_BUTTON_RELEASE, accepted = false)
        assertEquals(1, harness.hardwareCancels)

        assertFalse(harness.screenDown())
        assertFalse(harness.screenActive)
        assertEquals(2, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())

        harness.hardwareCancelResult = true
        assertTrue(harness.screenDown())
        assertEquals(3, harness.hardwareCancels)
        assertTrue(harness.screenActive)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun screenCleanupSuccessBeforeHardwareStartRevokesStaleRetry() {
        val harness = Harness()
        harness.failScreenRelease()
        assertTrue(harness.policy.hasPendingCleanup)
        assertEquals(listOf(16L), harness.scheduler.scheduledDelays)

        harness.hardware(ACTION_DOWN, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN), harness.forwarded)
        assertEquals(1, harness.screenLegacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
        assertEquals(0, harness.hardwareCancels)

        // Stale retry callback must neither send a screen cancel nor disturb hardware.
        harness.scheduler.fireCaptured(0)
        harness.scheduler.advanceBy(1_000)
        assertEquals(1, harness.screenLegacyCalls.size)
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
        harness.hardware(ACTION_MOVE, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_MOVE, ACTION_UP), harness.forwarded)
        assertEquals(0, harness.hardwareCancels)
    }

    @Test
    fun screenCleanupFailureBlocksHardwareUntilRetrySucceedsAndNewDownRecovers() {
        val harness = Harness()
        harness.failScreenRelease()
        harness.screenLegacyResult = -1
        val staleTaskCount = harness.scheduler.allTasks.size
        assertEquals(1, staleTaskCount)

        harness.hardware(ACTION_DOWN, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())
        assertEquals(1, harness.screenLegacyCalls.size)
        assertTrue(harness.policy.hasPendingCleanup)
        harness.hardware(ACTION_MOVE, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())

        harness.screenLegacyResult = 0
        harness.scheduler.advanceBy(16)
        assertEquals(2, harness.screenLegacyCalls.size)
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)

        // Blocked device stays blocked mid-sequence; another device can start cleanly.
        harness.hardware(ACTION_MOVE, deviceId = 1)
        harness.hardware(ACTION_DOWN, deviceId = 2)
        harness.hardware(ACTION_UP, deviceId = 2)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)

        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(
            listOf(ACTION_DOWN, ACTION_UP, ACTION_DOWN, ACTION_UP),
            harness.forwarded
        )
        harness.scheduler.fireCaptured(0)
        assertEquals(2, harness.screenLegacyCalls.size)
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
        assertEquals(0, harness.hardwareCancels)
    }

    @Test
    fun rejectedHardwareButtonsAndHeldPrimaryStayBlockedAcrossLastFingerUp() {
        val harness = Harness()
        assertTrue(harness.screenDown())

        harness.hardware(ACTION_DOWN, deviceId = 1, buttonDown = true)
        harness.hardware(ACTION_UP, deviceId = 1, buttonDown = true)
        assertTrue(harness.forwarded.isEmpty())
        harness.screenUp()
        harness.hardware(ACTION_MOVE, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())

        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 1, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1)
        assertEquals(listOf(ACTION_BUTTON_PRESS, ACTION_BUTTON_RELEASE), harness.forwarded)

        harness.screenDown()
        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 2, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 2)
        assertEquals(2, harness.forwarded.size)
        harness.screenUp()
        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 2, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 2)
        assertEquals(
            listOf(ACTION_BUTTON_PRESS, ACTION_BUTTON_RELEASE, ACTION_BUTTON_PRESS, ACTION_BUTTON_RELEASE),
            harness.forwarded
        )
        assertEquals(0, harness.hardwareCancels)
    }

    @Test
    fun captureMidGestureStartRequiresArbitrationAndBlockedCaptureCannotTakeOver() {
        val harness = Harness()

        // Idle capture mid-gesture start remains allowed.
        harness.hardware(ACTION_MOVE, deviceId = 1, desktop = false, captured = true)
        assertEquals(listOf(ACTION_MOVE), harness.forwarded)
        assertFalse(harness.screenDown())
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        assertTrue(harness.screenDown())

        // Screen owns: capture cannot take over from MOVE without a prior DOWN.
        harness.hardware(ACTION_MOVE, deviceId = 2, desktop = false, captured = true)
        harness.hardware(ACTION_POINTER_DOWN, deviceId = 2, desktop = false, captured = true)
        harness.hardware(ACTION_POINTER_UP, deviceId = 2, desktop = false, captured = true)
        harness.hardware(ACTION_UP, deviceId = 2, desktop = false, captured = true)
        assertEquals(listOf(ACTION_MOVE, ACTION_UP), harness.forwarded)

        // Rejected DOWN also blocks a later capture MOVE from taking over.
        harness.hardware(ACTION_DOWN, deviceId = 3, desktop = false, captured = true)
        harness.hardware(ACTION_MOVE, deviceId = 3, desktop = false, captured = true)
        harness.screenUp()
        harness.hardware(ACTION_MOVE, deviceId = 3, desktop = false, captured = true)
        harness.hardware(ACTION_UP, deviceId = 3, desktop = false, captured = true)
        assertEquals(listOf(ACTION_MOVE, ACTION_UP), harness.forwarded)
        harness.hardware(ACTION_DOWN, deviceId = 3, desktop = false, captured = true)
        harness.hardware(ACTION_UP, deviceId = 3, desktop = false, captured = true)
        assertEquals(
            listOf(ACTION_MOVE, ACTION_UP, ACTION_DOWN, ACTION_UP),
            harness.forwarded
        )
        assertEquals(0, harness.hardwareCancels)
    }

    @Test
    fun explicitCancelAndModeChangeReleaseOwnerForScreen() {
        val harness = Harness()
        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.gesture.cancel {
            harness.hardwareCancels++
            true
        }
        assertEquals(1, harness.hardwareCancels)
        assertTrue(harness.screenDown())
        harness.screenUp()

        harness.hardware(ACTION_DOWN, deviceId = 2)
        harness.hardware(ACTION_MOVE, deviceId = 2, desktop = false, captured = false)
        assertEquals(2, harness.hardwareCancels)
        assertTrue(harness.screenDown())
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun reconnectDropsBlockedHardwareAndStaleScreenCleanup() {
        val harness = Harness()
        harness.failScreenRelease()
        harness.screenLegacyResult = -1
        harness.hardware(ACTION_DOWN, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())
        assertEquals(1, harness.screenLegacyCalls.size)
        assertTrue(harness.policy.hasPendingCleanup)

        harness.reconnect()
        assertFalse(harness.policy.hasPendingCleanup)
        assertFalse(harness.scheduler.hasPending)
        harness.scheduler.fireCaptured(0)
        harness.scheduler.advanceBy(1_000)
        assertEquals(1, harness.screenLegacyCalls.size)

        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertTrue(harness.screenDown())
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun lostCaptureTerminalEventsClearBlockedHardwareSequence() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true)
        harness.screenUp()
        harness.hardware(ACTION_CANCEL, deviceId = 1, desktop = false, captured = false)
        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 1, desktop = false, captured = true, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1, desktop = false, captured = true)
        assertEquals(listOf(ACTION_BUTTON_PRESS, ACTION_BUTTON_RELEASE), harness.forwarded)

        harness.forwarded.clear()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 2, desktop = false, captured = true)
        harness.screenUp()
        harness.hardware(ACTION_UP, deviceId = 2, desktop = false, captured = false)
        harness.hardware(ACTION_MOVE, deviceId = 2, desktop = false, captured = true)
        harness.hardware(ACTION_UP, deviceId = 2, desktop = false, captured = true)
        assertEquals(listOf(ACTION_MOVE, ACTION_UP), harness.forwarded)

        // Terminal events for an unblocked device must not create a blocked entry.
        harness.forwarded.clear()
        harness.hardware(ACTION_UP, deviceId = 3, desktop = false, captured = false, buttonDown = true)
        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 3, desktop = false, captured = true, buttonDown = true)
        assertEquals(listOf(ACTION_BUTTON_PRESS), harness.forwarded)
        assertEquals(0, harness.hardwareCancels)
    }

    @Test
    fun lostCaptureReleaseAfterHeldPrimaryUpClearsBlockedSequence() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true, buttonDown = true)
        harness.screenUp()
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = false, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1, desktop = false, captured = false)
        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 1, desktop = false, captured = true, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1, desktop = false, captured = true)
        assertEquals(listOf(ACTION_BUTTON_PRESS, ACTION_BUTTON_RELEASE), harness.forwarded)
        assertEquals(0, harness.hardwareCancels)
    }

    @Test
    fun buttonReleaseWhileFingersRemainDownKeepsBlockedSequenceBlocked() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true, buttonDown = true)
        harness.screenUp()
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1, desktop = false, captured = false)
        harness.hardware(ACTION_MOVE, deviceId = 1, desktop = false, captured = true)
        assertTrue(harness.forwarded.isEmpty())

        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertEquals(0, harness.hardwareCancels)
    }

    @Test
    fun pendingOtherDeviceCancelStillClearsBlockedTerminalState() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true)
        harness.screenUp()
        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 2, buttonDown = true)
        harness.hardwareCancelResult = false
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 2, accepted = false)
        harness.forwarded.clear()

        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        assertTrue(harness.forwarded.isEmpty())
        harness.hardwareCancelResult = true
        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 1, desktop = false, captured = true, buttonDown = true)
        assertEquals(listOf(ACTION_BUTTON_PRESS), harness.forwarded)
    }

    @Test
    fun rejectedRightClickSendsNoRightButtonOrCancelAndKeepsTailBlockedAcrossUp() {
        val harness = Harness()
        assertTrue(harness.screenDown())

        harness.hardware(ACTION_DOWN, deviceId = 1, secondary = true)
        harness.hardware(ACTION_UP, deviceId = 1, secondary = true)
        harness.hardware(ACTION_DOWN, deviceId = 2, corner = true)
        harness.hardware(ACTION_UP, deviceId = 2, corner = true)
        assertTrue(harness.forwarded.isEmpty())
        assertTrue(harness.rightEvents.isEmpty())
        assertEquals(0, harness.hardwareCancels)

        harness.screenUp()
        harness.hardware(ACTION_MOVE, deviceId = 1)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())
        assertTrue(harness.rightEvents.isEmpty())
        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertTrue(harness.rightEvents.isEmpty())
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun normalRightClickAndHeldRightAcrossUpKeepHardwareOwnerUntilRelease() {
        val harness = Harness()
        harness.hardware(ACTION_DOWN, deviceId = 1, secondary = true)
        harness.hardware(ACTION_MOVE, deviceId = 1, secondary = true)
        harness.hardware(ACTION_UP, deviceId = 1, secondary = true)
        assertEquals(listOf(true), harness.rightEvents)
        assertFalse(harness.screenDown())

        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1)
        assertEquals(listOf(true, false), harness.rightEvents)
        assertTrue(harness.screenDown())
        assertEquals(listOf(ACTION_DOWN, ACTION_MOVE), harness.forwarded)
        // Ending the accepted right-click contact cancels the native touchpad contact without a tap.
        assertEquals(1, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun removingOwningDeviceWithHeldPrimaryAllowsScreenTakeover() {
        val harness = Harness()
        harness.hardware(ACTION_DOWN, deviceId = 1, buttonDown = true)
        harness.hardware(ACTION_UP, deviceId = 1, buttonDown = true)
        assertTrue(harness.gesture.ownsDevice(1))
        assertFalse(harness.screenDown())

        harness.removeDevice(1)
        assertEquals(1, harness.hardwareCancels)
        assertTrue(harness.screenDown())
        assertTrue(harness.screenActive)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun removingBlockedDeviceForgetsOnlyThatDeviceWithoutCancelingScreen() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_MOVE, deviceId = 1, desktop = false, captured = true)
        assertTrue(harness.forwarded.isEmpty())

        harness.removeDevice(1)
        assertTrue(harness.screenActive)
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())

        harness.screenUp()
        harness.hardware(ACTION_MOVE, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        assertEquals(listOf(ACTION_MOVE, ACTION_UP), harness.forwarded)
        assertEquals(0, harness.hardwareCancels)
    }

    @Test
    fun rejectedHeldPrimaryRedownAcrossLastFingerUpStaysBlockedUntilReleaseAndUp() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, buttonDown = true)
        harness.hardware(ACTION_UP, deviceId = 1, buttonDown = true)
        harness.screenUp()
        harness.hardware(ACTION_DOWN, deviceId = 1, buttonDown = true)
        harness.hardware(ACTION_MOVE, deviceId = 1, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1)
        harness.hardware(ACTION_MOVE, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())

        harness.hardware(ACTION_UP, deviceId = 1)
        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertTrue(harness.rightEvents.isEmpty())
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun rejectedHeldSecondaryRedownAcrossLastFingerUpStaysBlockedUntilReleaseAndUp() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, secondary = true)
        harness.hardware(ACTION_UP, deviceId = 1, secondary = true)
        harness.screenUp()
        harness.hardware(ACTION_DOWN, deviceId = 1, secondary = true)
        harness.hardware(ACTION_MOVE, deviceId = 1, secondary = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1)
        harness.hardware(ACTION_MOVE, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())
        assertTrue(harness.rightEvents.isEmpty())

        harness.hardware(ACTION_UP, deviceId = 1)
        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertTrue(harness.rightEvents.isEmpty())
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun rejectedRightCornerPrimaryRedownStaysBlockedWithoutRightButtonOrCancel() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, buttonDown = true, corner = true)
        harness.hardware(ACTION_UP, deviceId = 1, buttonDown = true, corner = true)
        harness.screenUp()
        harness.hardware(ACTION_DOWN, deviceId = 1, buttonDown = true, corner = true)
        harness.hardware(ACTION_MOVE, deviceId = 1, buttonDown = true, corner = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1)
        harness.hardware(ACTION_MOVE, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())
        assertTrue(harness.rightEvents.isEmpty())
        assertEquals(0, harness.hardwareCancels)

        harness.hardware(ACTION_UP, deviceId = 1)
        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertTrue(harness.rightEvents.isEmpty())
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun rejectedHeldButtonReleaseWithFingerDownStaysBlockedUntilUp() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, buttonDown = true)
        harness.screenUp()
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1)
        harness.hardware(ACTION_MOVE, deviceId = 1)
        assertTrue(harness.forwarded.isEmpty())

        harness.hardware(ACTION_UP, deviceId = 1)
        harness.hardware(ACTION_DOWN, deviceId = 1)
        harness.hardware(ACTION_UP, deviceId = 1)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertTrue(harness.rightEvents.isEmpty())
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun lostCaptureRedownKeepsBlockedContactsUntilUp() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true, buttonDown = true)
        harness.screenUp()
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = false, buttonDown = true)
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = false, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_MOVE, deviceId = 1, desktop = false, captured = true)
        assertTrue(harness.forwarded.isEmpty())
        assertTrue(harness.rightEvents.isEmpty())

        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertTrue(harness.rightEvents.isEmpty())
        assertEquals(0, harness.hardwareCancels)
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    @Test
    fun pendingOtherDeviceCancelRedownKeepsBlockedContactsUntilUp() {
        val harness = Harness()
        assertTrue(harness.screenDown())
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true, buttonDown = true)
        harness.screenUp()
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true, buttonDown = true)

        harness.hardware(ACTION_BUTTON_PRESS, deviceId = 2, buttonDown = true)
        harness.hardwareCancelResult = false
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 2, accepted = false)
        harness.forwarded.clear()
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true, buttonDown = true)
        harness.hardware(ACTION_BUTTON_RELEASE, deviceId = 1, desktop = false, captured = true)
        assertTrue(harness.forwarded.isEmpty())
        assertTrue(harness.rightEvents.isEmpty())

        harness.hardwareCancelResult = true
        harness.hardware(ACTION_MOVE, deviceId = 1, desktop = false, captured = true)
        assertTrue(harness.forwarded.isEmpty())
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_DOWN, deviceId = 1, desktop = false, captured = true)
        harness.hardware(ACTION_UP, deviceId = 1, desktop = false, captured = true)
        assertEquals(listOf(ACTION_DOWN, ACTION_UP), harness.forwarded)
        assertTrue(harness.rightEvents.isEmpty())
        assertTrue(harness.screenLegacyCalls.isEmpty())
        assertTrue(harness.screenFrameCancelCalls.isEmpty())
    }

    companion object {
        private const val FLAG_EVENTS = 0x10
        private const val FLAG_FRAME = 0x20
        private const val CONNECTION_A = "conn-A"
        private const val PAD_WIDTH_MM: Short = 145
        private const val PAD_HEIGHT_MM: Short = 47
    }
}
