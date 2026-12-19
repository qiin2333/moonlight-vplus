package com.limelight.binding.input

import com.limelight.nvstream.input.ControllerPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * The system-controller side of the wheel: one ring of eight sectors. Pushing highlights, releasing
 * Start runs, and an item that was just left fades for a moment first.
 */
class StartGestureReducerTest {
    /** Slot, stick vector and action, spelled out rather than read back from the table under test. */
    private val sectors = listOf(
        Triple(0, 0f to hostStickYToWheelAxis(32766), StartWheelAction.MENU),
        Triple(1, 0.7f to -0.7f, StartWheelAction.GYRO),
        Triple(2, 0.9f to 0f, StartWheelAction.MOUSE),
        Triple(3, 0.7f to 0.7f, StartWheelAction.GAME_BAR),
        Triple(4, 0f to hostStickYToWheelAxis(-32766), StartWheelAction.KEYBOARD),
        Triple(5, -0.7f to 0.7f, StartWheelAction.DISCONNECT),
        Triple(6, -0.9f to 0f, StartWheelAction.PERFORMANCE_TOGGLE),
        Triple(7, -0.7f to -0.7f, StartWheelAction.WIN)
    )

    @Test
    fun disabledStartStaysIdle() {
        val reducer = StartGestureReducer(750)
        reducer.onStartDown(100, false)

        assertFalse(reducer.onLongPressTimeout(900, false).wheel.visible)
        assertFalse(reducer.onStartUp(901).actions.contains(StartGestureReducer.EventAction.COMMIT_ACTION))
        assertEquals(StartGestureReducer.State.IDLE, reducer.state())
    }

    @Test
    fun theWheelOpensWithoutTakingTheInputYet() {
        val shown = StartGestureReducer(750).also { it.onStartDown(100, true) }
            .onLongPressTimeout(850, true)

        assertTrue(shown.wheel.visible)
        assertEquals(-1, shown.wheel.slot)
        assertFalse(shown.consumeAllInput)
        assertFalse(shown.sendNeutralState)
    }

    @Test
    fun everySectorPointsAtItsItem() {
        sectors.forEach { (slot, vector, action) ->
            val selected = wheel().pull(vector.first, vector.second)

            assertEquals("slot $slot", slot, selected.wheel.slot)
            assertEquals("slot $slot", action, selected.wheel.highlighted)
            assertFalse("slot $slot", selected.wheel.returning)
            assertTrue("slot $slot", selected.actions.contains(StartGestureReducer.EventAction.SELECTION_CHANGED))
        }
    }

    @Test
    fun aStickChoosesOnlyOncePushedFarEnoughAndAnItemHoldsUntilTheStickIsNearlyBack() {
        // Short of the push that chooses, nothing is pointed at and nothing is taken from the game.
        val driftingReducer = wheel()
        val drifting = driftingReducer.pull(0.5f, 0f, frames = 4)
        assertNull(drifting.wheel.highlighted)
        assertFalse(drifting.consumeAllInput)
        assertNull(driftingReducer.onStartUp(1200).committedAction)

        // Pushed far enough, it still takes two reports in a row: one can be a wobble.
        val chosen = wheel()
        assertNull(chosen.pull(0.9f, 0f, frames = 1).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, chosen.pull(0.9f, 0f, frames = 1).wheel.highlighted)

        // On its way back the stick leans towards the menu without being pushed: the mouse stays,
        // until the stick is nearly in the middle and the mouse starts to fade.
        assertEquals(StartWheelAction.MOUSE, chosen.pull(0.15f, -0.45f).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, chosen.pull(0.45f, 0f, frames = 1).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, chosen.pull(0.41f, 0f, frames = 1).wheel.highlighted)
        assertTrue(chosen.pull(0.39f, 0f, frames = 1).wheel.returning)
    }

    @Test
    fun theCutBetweenTwoSectorsLetsTheItemGoFromEitherSide() {
        val divider = direction(112.5f)

        // From the mouse's side; a little back inside the sector ends the fade again.
        val mouse = wheel().also { it.pull(0.9f, 0f) }
        assertTrue(mouse.pull(divider.first, divider.second, frames = 1).wheel.returning)
        val justInside = direction(107f)
        assertFalse(mouse.pull(justInside.first, justInside.second, frames = 1).wheel.returning)

        // From the game bar's side: the divider is as far from the game bar as from the mouse, and
        // rounding counts it as the game bar's, which must not keep the game bar.
        val gameBar = wheel().also { it.pull(0.7f, 0.7f) }
        assertTrue(gameBar.pull(divider.first, divider.second, frames = 1).wheel.returning)
        assertEquals(StartWheelAction.GAME_BAR, gameBar.onStartUp(1200).committedAction)
    }

    @Test
    fun lettingTheStickGoOnlyFadesTheItemAndStartStillRunsIt() {
        val released = wheel().also { it.pull(0.9f, 0f) }
        val letGo = released.letGo()

        // Nothing runs on the stick: the item waits for Start, and keeps the input until then.
        assertNull(letGo.committedAction)
        assertEquals(StartWheelAction.MOUSE, letGo.wheel.highlighted)
        assertTrue(letGo.wheel.returning)
        assertEquals(1550L, letGo.wheel.returnDeadlineMs)
        assertTrue(letGo.actions.contains(StartGestureReducer.EventAction.RETURN_STARTED))
        assertTrue(letGo.consumeAllInput)

        // 70 ms after the stick: thumbs letting go of both never leave in the same instant.
        assertEquals(StartWheelAction.MOUSE, released.onStartUp(1170).committedAction)
        // Nothing is held any more, so the game has its input back at once.
        assertEquals(StartGestureReducer.State.IDLE, released.state())
        // The clock of a fade that is over strikes into nothing.
        assertTrue(released.expire(1600).actions.isEmpty())

        // Left alone for its whole time, the item is gone and Start then runs nothing.
        val faded = wheel().also { it.pull(0.9f, 0f) }
        faded.letGo(1100)
        assertEquals(StartWheelAction.MOUSE, faded.expire(1549).wheel.highlighted)
        val gone = faded.expire(1550)
        assertEquals(-1, gone.wheel.slot)
        assertTrue(gone.actions.contains(StartGestureReducer.EventAction.SELECTION_CHANGED))
        assertFalse(faded.onStartUp(1600).actions.contains(StartGestureReducer.EventAction.COMMIT_ACTION))
    }

    @Test
    fun pointingAtTheItemAgainEndsItsFadeAndLeavingOnceMoreStartsANewOne() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        assertEquals(1550L, reducer.letGo(1100).wheel.returnDeadlineMs)

        // One report back on the item is enough. The clock of the old fade then strikes into nothing.
        assertEquals(0L, reducer.pull(0.9f, 0f, frames = 1, at = 1300).wheel.returnDeadlineMs)
        assertEquals(StartWheelAction.MOUSE, reducer.expire(1550).wheel.highlighted)

        // Left once more, the fade is a new one that ends later than the first would have.
        assertEquals(1890L, reducer.letGo(at = 1440).wheel.returnDeadlineMs)
        assertEquals(StartWheelAction.MOUSE, reducer.onStartUp(1600).committedAction)
    }

    @Test
    fun anotherItemCanBePickedWhileTheFirstFadesButOnlyOnceItsDirectionIsAccepted() {
        val picked = wheel().also { it.pull(0.9f, 0f) }
        assertTrue(picked.letGo(1100).wheel.returning)

        // One report towards the performance item is not enough to select it, and no reason to keep
        // the mouse either: the fade goes on.
        val towards = picked.pull(-0.9f, 0f, frames = 1, at = 1300)
        assertTrue(towards.wheel.returning)
        assertEquals(StartWheelAction.MOUSE, towards.wheel.highlighted)
        assertEquals(
            StartWheelAction.PERFORMANCE_TOGGLE,
            picked.pull(-0.9f, 0f, frames = 1, at = 1310).wheel.highlighted
        )
        assertEquals(StartWheelAction.PERFORMANCE_TOGGLE, picked.onStartUp(1400).committedAction)

        // Interrupted by the stick resting short of a push, the direction selects nothing and the
        // mouse fades out after all.
        val interrupted = wheel().also { it.pull(0.9f, 0f) }
        interrupted.letGo(1100)
        assertTrue(interrupted.pull(-0.9f, 0f, frames = 1, at = 1500).wheel.returning)
        assertTrue(interrupted.pull(-0.45f, 0f, frames = 1, at = 1520).wheel.returning)
        assertNull(interrupted.onStartUp(1600).committedAction)
    }

    @Test
    fun aReportThatArrivesAfterTheFadeTimeEndsTheFadeAndStillCounts() {
        // The clock has not struck; the only thing that reported was the stick wobbling in the middle.
        val wobbled = wheel().also { it.pull(0.9f, 0f) }
        wobbled.letGo(1100)
        val wobble = wobbled.pull(0.05f, 0.05f, frames = 1, at = 1700)
        assertEquals(-1, wobble.wheel.slot)
        assertTrue(wobble.actions.contains(StartGestureReducer.EventAction.SELECTION_CHANGED))
        assertNull(wobbled.onStartUp(1750).committedAction)

        // A D-pad press after the fade time is not swallowed along with the old item.
        val pressed = wheel().also { it.pull(0.9f, 0f) }
        pressed.letGo(1100)
        val menu = pressed.pull(0f, 0f, dpad = ControllerPacket.UP_FLAG, frames = 1, at = 1600)
        assertEquals(StartWheelAction.MENU, menu.wheel.highlighted)
        assertEquals(StartWheelAction.MENU, pressed.onStartUp(1700).committedAction)
    }

    @Test
    fun aReleaseOfStartIsJudgedByItsOwnTimeNotByWhetherTheClockHasStruck() {
        // The clock has not struck; Start is let go once the item has faded.
        val tooLate = wheel().also { it.pull(0.9f, 0f) }
        tooLate.letGo(1100)
        assertNull(tooLate.onStartUp(1550).committedAction)
        assertEquals(StartGestureReducer.State.IDLE, tooLate.state())

        // The clock struck first; Start was let go before the deadline all the same.
        val inTime = wheel().also { it.pull(0.9f, 0f) }
        inTime.letGo(1100)
        assertEquals(-1, inTime.expire(1550).wheel.slot)
        // The stick wobbling in the middle afterwards is not another choice.
        assertEquals(-1, inTime.pull(0.05f, 0.05f, frames = 1, at = 1560).wheel.slot)
        assertEquals(StartWheelAction.MOUSE, inTime.onStartUp(1540).committedAction)
    }

    @Test
    fun pointingAtAnEmptySectorAfterTheFadeForgetsTheFadedItem() {
        val reducer = wheel(isItemAvailable = { it != StartWheelAction.GAME_BAR }).also { it.pull(0.9f, 0f) }
        reducer.letGo(1100)
        assertEquals(-1, reducer.expire(1550).wheel.slot)

        // Pointed at a sector with nothing in it, then let go: the mouse is not what a release runs.
        assertEquals(3, reducer.pull(0.7f, 0.7f, at = 1560).wheel.slot)
        assertEquals(-1, reducer.letGo(at = 1570).wheel.slot)

        assertNull(reducer.onStartUp(1540).committedAction)
    }

    @Test
    fun releasingStartWhilePointingRunsTheItem() {
        val reducer = wheel().also { it.pull(-0.9f, 0f) }

        val release = reducer.onStartUp(900)

        assertEquals(StartWheelAction.PERFORMANCE_TOGGLE, release.committedAction)
        assertEquals(StartGestureReducer.State.WAIT_FOR_RELEASE, reducer.state())
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0f)
        val centered = reducer.onButtonSnapshot(0)
        assertFalse(centered.consumeAllInput)
        assertEquals(StartGestureReducer.State.IDLE, reducer.state())
    }

    @Test
    fun releasingWithNothingPointedAtRunsNothing() {
        val reducer = wheel()

        val release = reducer.onStartUp(900)

        assertTrue(release.actions.contains(StartGestureReducer.EventAction.HIDE_WHEEL))
        assertFalse(release.actions.contains(StartGestureReducer.EventAction.COMMIT_ACTION))
        assertEquals(StartGestureReducer.State.IDLE, reducer.state())
    }

    @Test
    fun aDirectionHeldWhenTheWheelAppearsIsBlockedUntilItIsLetGoOrClearlyTurns() {
        // The direction is the player moving, so the game keeps it until the wheel uses it.
        val held = wheel(heldStickX = 0.9f).pull(0.9f, 0f, frames = 3)
        assertEquals(-1, held.wheel.slot)
        assertFalse(held.consumeAllInput)
        assertFalse(held.sendNeutralState)

        // Turned clearly away, it chooses like any push.
        val turned = wheel(heldStickX = 0.9f)
        assertEquals(StartWheelAction.GYRO, turned.pull(0.7f, -0.7f).wheel.highlighted)

        // Let go instead, and a later push to that direction chooses as usual.
        val letGo = wheel(heldStickX = 0.9f)
        assertNull(letGo.letGo().committedAction)
        assertEquals(StartWheelAction.MOUSE, letGo.pull(0.9f, 0f).wheel.highlighted)
    }

    @Test
    fun aHeldStickStaysQuietWhenTheOtherOneIsLetGo() {
        // Walking with the left stick and steering the camera with the right as the wheel appears.
        val reducer = wheel(heldLeftY = -0.9f, heldRightX = 0.9f)
        assertNull(reducer.pull(0f, -0.9f, rightX = 0.9f).wheel.highlighted)

        // The camera stick relaxes; the walking stick has not moved, so it still does not choose.
        val relaxed = reducer.pull(0f, -0.9f, rightX = 0.2f)

        assertEquals(-1, relaxed.wheel.slot)
        assertFalse(relaxed.consumeAllInput)
        assertNull(reducer.onStartUp(1200).committedAction)

        // Once it has rested, the same stick chooses as usual.
        val rested = wheel(heldLeftY = -0.9f, heldRightX = 0.9f)
        rested.pull(0f, 0f, rightX = 0.2f)
        assertEquals(StartWheelAction.MENU, rested.pull(0f, -0.9f, rightX = 0.2f).wheel.highlighted)
    }

    @Test
    fun aHeldStickThatTakesOverOnlyFadesTheItem() {
        // Walking with the left stick and pointing with the right, which is the one let go first.
        val reducer = wheel(heldLeftY = -0.9f)
        assertEquals(StartWheelAction.MOUSE, reducer.pull(0f, -0.9f, rightX = 0.9f).wheel.highlighted)

        val takenOver = reducer.pull(0f, -0.9f, frames = 1)

        assertTrue(takenOver.wheel.returning)
        assertEquals(StartWheelAction.MOUSE, takenOver.wheel.highlighted)
        assertTrue(takenOver.actions.contains(StartGestureReducer.EventAction.RETURN_STARTED))
        // The walking stick keeps reporting; that must not cut the fade short.
        assertTrue(reducer.pull(0f, -0.9f, frames = 1, at = 1200).wheel.returning)
        assertEquals(StartWheelAction.MOUSE, reducer.onStartUp(1300).committedAction)
    }

    @Test
    fun aDirectionNeedsTwoReportsInARow() {
        // One report towards the mouse, back in the middle, then one more: not two in a row.
        val centred = wheel()
        assertNull(centred.pull(0.9f, 0f, frames = 1).wheel.highlighted)
        assertNull(centred.letGo().wheel.highlighted)
        assertNull(centred.pull(0.9f, 0f, frames = 1).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, centred.pull(0.9f, 0f, frames = 1).wheel.highlighted)

        // A held stick taking over between two reports breaks the direction off just the same.
        val takenOver = wheel(heldLeftY = -0.9f)
        assertNull(takenOver.pull(0f, -0.9f, rightX = 0.9f, frames = 1).wheel.highlighted)
        assertNull(takenOver.pull(0f, -0.9f, frames = 1).wheel.highlighted)
        assertNull(takenOver.pull(0f, 0f, rightX = 0.9f, frames = 1).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, takenOver.pull(0f, 0f, rightX = 0.9f, frames = 1).wheel.highlighted)
    }

    @Test
    fun anUnavailableItemIsAnEmptySectorThatDoesNotLinger() {
        val noGyro = wheel(isItemAvailable = { it != StartWheelAction.GYRO })

        val empty = noGyro.pull(0.7f, -0.7f)

        assertEquals(1, empty.wheel.slot)
        assertTrue(empty.wheel.emptySlot)
        assertNull(empty.wheel.highlighted)
        // There was nothing there to run, so nothing is kept a moment longer.
        assertEquals(-1, noGyro.letGo().wheel.slot)
        assertFalse(noGyro.onStartUp(1200).actions.contains(StartGestureReducer.EventAction.COMMIT_ACTION))

        // Nor when the stick that pointed at it is let go and a held one takes over.
        val takenOver = wheel(heldStickX = 0.9f, isItemAvailable = { it != StartWheelAction.GAME_BAR })
        assertEquals(3, takenOver.pull(0.9f, 0f, rightX = 0.9f, rightY = 0.9f).wheel.slot)
        val leftBehind = takenOver.pull(0.9f, 0f, frames = 1)
        assertEquals(-1, leftBehind.wheel.slot)
        assertTrue(leftBehind.actions.contains(StartGestureReducer.EventAction.SELECTION_CHANGED))
    }

    @Test
    fun aTappedDpadDirectionPointsAndCanChangeBeforeStartIsReleased() {
        val changing = wheel()
        assertEquals(
            StartWheelAction.MENU,
            changing.pull(0f, 0f, dpad = ControllerPacket.UP_FLAG, frames = 1).wheel.highlighted
        )
        assertEquals(
            StartWheelAction.MOUSE,
            changing.pull(0f, 0f, dpad = ControllerPacket.RIGHT_FLAG, frames = 1).wheel.highlighted
        )
        assertTrue(changing.letGo().wheel.returning)
        assertEquals(StartWheelAction.MOUSE, changing.onStartUp(1170).committedAction)

        val diagonal = wheel()
        assertEquals(
            StartWheelAction.DISCONNECT,
            diagonal.pull(
                0f, 0f,
                dpad = ControllerPacket.DOWN_FLAG or ControllerPacket.LEFT_FLAG,
                frames = 1
            ).wheel.highlighted
        )
        assertEquals(StartWheelAction.DISCONNECT, diagonal.onStartUp(1100).committedAction)
    }

    @Test
    fun theHighlightFollowsWhicheverControlSteers() {
        // The right stick chooses while the left one is pushed elsewhere.
        val sticks = wheel()
        sticks.pull(0.5f, -0.9f, rightX = 0.9f)
        assertEquals(StartWheelAction.MOUSE, sticks.pull(0.5f, -0.9f, rightX = 0.9f).wheel.highlighted)

        // The right stick is let go: the left one, still pushed, is what steers now.
        assertEquals(StartWheelAction.GYRO, sticks.pull(0.5f, -0.9f, rightX = 0f).wheel.highlighted)

        // The D-pad wins while it is held, and the stick takes over again once it is not.
        val dpad = wheel().also { it.pull(0f, 0f, rightX = 0.9f) }
        assertEquals(
            StartWheelAction.MENU,
            dpad.pull(0f, 0f, rightX = 0.9f, frames = 1, dpad = ControllerPacket.UP_FLAG).wheel.highlighted
        )
        assertEquals(
            StartWheelAction.MOUSE,
            dpad.pull(0f, 0f, rightX = 0.9f).wheel.highlighted
        )
    }

    @Test
    fun theMenuRunsThroughItsOwnRequestAndAFailureRollsBack() {
        val opening = wheel().also { it.pull(0f, -0.9f) }
        val request = opening.onStartUp(1100)
        assertEquals(StartWheelAction.MENU, request.committedAction)
        assertTrue(request.actions.contains(StartGestureReducer.EventAction.OPEN_GAME_MENU))
        assertNotNull(request.menuOpenRequestId)
        assertEquals(StartGestureReducer.State.MENU_PENDING, opening.state())
        val opened = opening.onGameMenuOpenResult(requireNotNull(request.menuOpenRequestId), true)
        assertEquals(StartGestureReducer.State.MENU_ACTIVE, opening.state())
        assertTrue(opened.consumeAllInput)

        // Start is let go while the stick still points at the menu.
        val failing = wheel().also { it.pull(0f, -0.9f) }
        val failedRequest = failing.onStartUp(1100)
        val failed = failing.onGameMenuOpenResult(requireNotNull(failedRequest.menuOpenRequestId), false)
        assertEquals(StartGestureReducer.State.WAIT_FOR_RELEASE, failing.state())
        assertTrue(failed.consumeAllInput)
        val stale = failing.onGameMenuOpenResult(requireNotNull(failedRequest.menuOpenRequestId), true)
        assertEquals(StartGestureReducer.State.WAIT_FOR_RELEASE, failing.state())
        assertTrue(stale.consumeAllInput)
    }

    @Test
    fun cancelAndResetDismissWithoutRunning() {
        val cancelled = wheel().also { it.pull(0f, 0.9f) }
        val cancel = cancelled.onButtonSnapshot(ControllerPacket.B_FLAG)
        assertTrue(cancel.actions.contains(StartGestureReducer.EventAction.HIDE_WHEEL))
        assertFalse(cancel.actions.contains(StartGestureReducer.EventAction.COMMIT_ACTION))
        assertEquals(StartGestureReducer.State.WAIT_FOR_RELEASE, cancelled.state())
        assertNull(cancelled.onStartUp(900).committedAction)

        val resetting = wheel()
        val reset = resetting.reset()
        assertEquals(
            listOf(
                StartGestureReducer.EventAction.CANCEL_LONG_PRESS,
                StartGestureReducer.EventAction.HIDE_WHEEL
            ),
            reset.actions
        )
        assertEquals(StartGestureReducer.State.IDLE, resetting.state())
    }

    @Test
    fun buttonOnlyWheelCancelReleasesCaptureOnTheLastKeyUpInEitherOrder() {
        for (startFirst in listOf(true, false)) {
            val reducer = wheel()
            val cancel = reducer.onButtonSnapshot(ControllerPacket.PLAY_FLAG or ControllerPacket.B_FLAG)
            assertTrue(cancel.sendNeutralState)
            assertEquals(StartGestureReducer.State.WAIT_FOR_RELEASE, reducer.state())

            // Android need not report any new axis values while a trigger stays held.
            val first = if (startFirst) {
                reducer.onStartUp(1100, ControllerPacket.B_FLAG)
            } else {
                reducer.onButtonSnapshot(ControllerPacket.PLAY_FLAG)
            }
            assertTrue(first.consumeAllInput)
            assertFalse(first.sendNeutralState)
            assertEquals(StartGestureReducer.State.WAIT_FOR_RELEASE, reducer.state())

            val last = if (startFirst) reducer.onButtonSnapshot(0) else reducer.onStartUp(1200)
            assertFalse(last.consumeAllInput)
            assertFalse(last.sendNeutralState)
            assertEquals(StartGestureReducer.State.IDLE, reducer.state())
        }
    }

    @Test
    fun gyroCanSteerTheWheelButCannotHoldCaptureAfterCancel() {
        val reducer = StartGestureReducer(750)
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0f)
        reducer.onStartDown(100, true)
        reducer.onLongPressTimeout(850, true)
        reducer.onSelection(0f, 0f, 0.9f, 0f, 0, 1000)
        val steered = reducer.onSelection(0f, 0f, 0.9f, 0f, 0, 1001)
        assertEquals(StartWheelAction.MOUSE, steered.wheel.highlighted)
        val cancel = reducer.onButtonSnapshot(ControllerPacket.PLAY_FLAG or ControllerPacket.B_FLAG)
        assertFalse(cancel.wheel.visible)
        assertTrue(reducer.onButtonSnapshot(ControllerPacket.PLAY_FLAG).consumeAllInput)
        assertFalse(reducer.onStartUp(1100).consumeAllInput)
        assertEquals(StartGestureReducer.State.IDLE, reducer.state())
    }

    @Test
    fun aCenteredWheelAxisCannotReleaseAPhysicallyHeldStick() {
        val reducer = StartGestureReducer(750)
        reducer.recordPhysicalSticks(0f, 0f, 0.9f, 0f)
        reducer.onStartDown(100, true)
        reducer.onLongPressTimeout(850, true, rightStickX = 0f)
        reducer.onSelection(0f, 0f, 0f, 0f, 0, 1000)
        reducer.onButtonSnapshot(ControllerPacket.PLAY_FLAG or ControllerPacket.B_FLAG)
        assertTrue(reducer.onStartUp(1100).consumeAllInput)
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0f)
        assertFalse(reducer.onButtonSnapshot(0).consumeAllInput)
    }

    @Test
    fun losingMenuFocusGuardsOnlyTheHeldStickAndKeepsButtonsUsable() {
        val reducer = StartGestureReducer(750)
        reducer.onGameMenuOpenedExternally()
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0.8f)
        reducer.onMenuFocusLost()
        assertEquals(StartGestureReducer.State.MENU_ACTIVE, reducer.state())
        assertFalse(reducer.onGameMenuUnavailable().consumeAllInput)
        assertFalse(reducer.onButtonSnapshot(ControllerPacket.LB_FLAG).consumeAllInput)
        assertFalse(reducer.onButtonSnapshot(0).consumeAllInput)

        // Trigger changes can repeat the held Y, and changing direction is not a release.
        val right = StartGestureReducer.StickGuard(right = true)
        assertEquals(right, reducer.recordPhysicalSticks(0.9f, 0f, 0f, 0.8f))
        assertEquals(right, reducer.recordPhysicalSticks(0f, 0f, -0.4f, 0f))
        assertEquals(right, reducer.recordPhysicalSticks(0f, 0f, 0f, 0.25f))
        assertEquals(StartGestureReducer.StickGuard(), reducer.recordPhysicalSticks(0f, 0f, 0f, 0.9f))
    }

    @Test
    fun twoSticksHeldAtFocusLossCanReleaseIndependently() {
        val reducer = StartGestureReducer(750)
        reducer.onGameMenuOpenedExternally()
        reducer.recordPhysicalSticks(-0.8f, 0f, 0f, 0.7f)
        reducer.onMenuFocusLost()
        reducer.onMenuFocusLost()
        assertFalse(reducer.onGameMenuUnavailable().consumeAllInput)
        assertEquals(StartGestureReducer.StickGuard(true, true), reducer.recordPhysicalSticks(-0.8f, 0f, 0f, 0f))
        assertEquals(StartGestureReducer.StickGuard(left = true), reducer.recordPhysicalSticks(0f, 0.9f, 0.9f, 0f))
        assertEquals(StartGestureReducer.StickGuard(left = true), reducer.recordPhysicalSticks(0f, 0f, 0.9f, 0f))
        assertEquals(StartGestureReducer.StickGuard(), reducer.recordPhysicalSticks(0.9f, 0f, 0.9f, 0f))
    }

    @Test
    fun aRealCenterInTheMenuRemovesTheGuardBeforeReturningToTheGame() {
        val reducer = StartGestureReducer(750)
        reducer.onGameMenuOpenedExternally()
        reducer.recordPhysicalSticks(0f, 0.9f, 0f, 0f)
        reducer.onMenuFocusLost()
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0f)
        assertFalse(reducer.onGameMenuUnavailable().consumeAllInput)
        assertEquals(StartGestureReducer.StickGuard(), reducer.recordPhysicalSticks(0f, 0.9f, 0f, 0f))
    }

    @Test
    fun aStickFirstMovedAfterFocusReturnsStillUsesNormalMenuCapture() {
        val reducer = StartGestureReducer(750)
        reducer.onGameMenuOpenedExternally()
        reducer.onMenuFocusLost()
        reducer.recordPhysicalSticks(0.8f, 0f, 0f, 0f)
        assertTrue(reducer.onGameMenuUnavailable().consumeAllInput)
    }

    @Test
    fun focusGuardSurvivesSameDeviceReplacementAndStartCancellation() {
        val original = StartGestureReducer(750)
        original.onGameMenuOpenedExternally()
        original.recordPhysicalSticks(0f, 0f, 0f, 0.8f)
        original.onMenuFocusLost()
        val replacement = StartGestureReducer(750)
        original.copyMenuSticksTo(replacement)
        original.reset()
        replacement.onGameMenuOpenedExternally()
        assertFalse(replacement.onGameMenuUnavailable().consumeAllInput)
        replacement.onStartDown(100, true)
        replacement.reset()
        val afterDismiss = StartGestureReducer(750)
        replacement.copyMenuSticksTo(afterDismiss)
        assertTrue(afterDismiss.recordPhysicalSticks(0f, 0f, 0f, 0.8f).right)
        assertFalse(afterDismiss.onButtonSnapshot(ControllerPacket.LB_FLAG).consumeAllInput)
        assertFalse(StartGestureReducer(750).recordPhysicalSticks(0f, 0f, 0f, 0.8f).right)
    }

    @Test
    fun replacingTheSameDeviceInAnOpenMenuKeepsItsReleaseGuard() {
        val original = StartGestureReducer(750)
        original.onGameMenuOpenedExternally()
        original.recordPhysicalSticks(0f, 0f, 0f, 0.8f)
        val replacement = StartGestureReducer(750)
        original.copyMenuSticksTo(replacement)
        original.reset()
        replacement.onGameMenuOpenedExternally()
        assertTrue(replacement.onGameMenuUnavailable().consumeAllInput)
        replacement.recordPhysicalSticks(0f, 0f, 0f, 0f)
        assertFalse(replacement.onButtonSnapshot(0).consumeAllInput)
    }

    @Test
    fun aStickHeldAcrossMenuDismissalSurvivesKeyOnlyReportsUntilItCenters() {
        val reducer = StartGestureReducer(750)
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0.9f)
        assertTrue(reducer.onGameMenuOpenedExternally().sendNeutralState)
        reducer.onButtonSnapshot(0)
        assertTrue(reducer.onGameMenuUnavailable().consumeAllInput)

        assertTrue(reducer.onButtonSnapshot(ControllerPacket.LB_FLAG).consumeAllInput)
        assertTrue(reducer.onButtonSnapshot(0).consumeAllInput)
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0.52f)
        assertTrue(reducer.onButtonSnapshot(0).consumeAllInput)
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0f)
        assertFalse(reducer.onButtonSnapshot(0).consumeAllInput)
        assertFalse(reducer.onButtonSnapshot(ControllerPacket.LB_FLAG).consumeAllInput)
    }

    @Test
    fun aCenterEventDeliveredOnlyToTheMenuReleasesTheFirstGameInput() {
        val reducer = StartGestureReducer(750)
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0.9f)
        reducer.onGameMenuOpenedExternally()
        reducer.onButtonSnapshot(0)
        reducer.recordPhysicalSticks(0f, 0f, 0f, 0f)
        assertFalse(reducer.onGameMenuUnavailable().consumeAllInput)
        assertFalse(reducer.onButtonSnapshot(ControllerPacket.LB_FLAG).consumeAllInput)
    }

    @Test
    fun menuNavigationWaitsForBothSticksAndUsesTheExistingReleaseThreshold() {
        val reducer = StartGestureReducer(750)
        reducer.onGameMenuOpenedExternally()
        reducer.recordPhysicalSticks(-0.7f, 0f, 0.8f, 0f)
        reducer.recordPhysicalSticks(-0.4f, 0f, 0f, 0f)
        assertTrue(reducer.onGameMenuUnavailable().consumeAllInput)
        reducer.recordPhysicalSticks(-0.25f, 0f, 0f, 0f)
        assertFalse(reducer.onButtonSnapshot(0).consumeAllInput)
    }

    @Test
    fun anExternalMenuHidesTheWheelAndEachSessionSendsItsOwnNeutralState() {
        val idle = StartGestureReducer(750)
        assertTrue(idle.onGameMenuOpenedExternally().sendNeutralState)
        idle.onGameMenuUnavailable()
        assertEquals(StartGestureReducer.State.IDLE, idle.state())
        assertTrue(idle.onGameMenuOpenedExternally().sendNeutralState)

        val shown = wheel().also { it.pull(0.9f, 0f) }
        val opened = shown.onGameMenuOpenedExternally()
        assertEquals(1, opened.actions.count { it == StartGestureReducer.EventAction.HIDE_WHEEL })
        assertFalse(opened.wheel.visible)
        assertEquals(StartGestureReducer.State.MENU_ACTIVE, shown.state())

        // The stick centers in the dialog. Start is still held, so dismissal waits for its release.
        shown.recordPhysicalSticks(0f, 0f, 0f, 0f)
        shown.onGameMenuUnavailable()
        assertEquals(StartGestureReducer.State.WAIT_FOR_RELEASE, shown.state())
        shown.onStartUp(900)
        assertEquals(StartGestureReducer.State.IDLE, shown.state())
    }

    @Test
    fun theStrongerStickWinsWhenNeitherHasOwnershipYet() {
        val selected = wheel().pull(0.4f, 0f, rightX = 0.9f)

        assertEquals(StartWheelAction.MOUSE, selected.wheel.highlighted)
        assertTrue(selected.actions.contains(StartGestureReducer.EventAction.SELECTION_CHANGED))
    }

    /** The wheel opened and waiting, with optional directions already held as it appeared. */
    private fun wheel(
        heldStickX: Float = 0f,
        isItemAvailable: (StartWheelAction) -> Boolean = { true },
        heldLeftY: Float = 0f,
        heldRightX: Float = 0f
    ): StartGestureReducer = StartGestureReducer(750, isItemAvailable = isItemAvailable).also {
        it.onStartDown(100, true)
        it.onLongPressTimeout(850, true, leftStickX = heldStickX, leftStickY = heldLeftY, rightStickX = heldRightX)
    }

    /** A stick pushed fully in [degrees], clockwise from up. */
    private fun direction(degrees: Float): Pair<Float, Float> {
        val angle = Math.toRadians(degrees.toDouble())
        return sin(angle).toFloat() to -cos(angle).toFloat()
    }

    /** Holds a direction for [frames] reports at the time [at]; analog selection needs two stable frames. */
    private fun StartGestureReducer.pull(
        leftX: Float,
        leftY: Float,
        rightX: Float = 0f,
        rightY: Float = 0f,
        dpad: Int = 0,
        frames: Int = 2,
        at: Long = 1000
    ): StartGestureReducer.Update {
        recordPhysicalSticks(leftX, leftY, rightX, rightY)
        var update = onSelection(leftX, leftY, rightX, rightY, dpad, at)
        repeat(frames - 1) { update = onSelection(leftX, leftY, rightX, rightY, dpad, at) }
        return update
    }

    /** Back to the middle at the time [at]: what was pointed at starts to fade. */
    private fun StartGestureReducer.letGo(at: Long = 1100): StartGestureReducer.Update =
        pull(0f, 0f, frames = 1, at = at)

    /** The timer that ends a fade goes off at [at]. */
    private fun StartGestureReducer.expire(at: Long): StartGestureReducer.Update = onSelectionExpired(at)
}
