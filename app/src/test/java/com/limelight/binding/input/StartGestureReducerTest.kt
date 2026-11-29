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
    fun analogSelectionNeedsTwoStableFramesAndKeepsUntilTheStickIsNearlyCentred() {
        val reducer = wheel()

        assertNull(reducer.pull(0.9f, 0f, frames = 1).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, reducer.pull(0.9f, 0f, frames = 1).wheel.highlighted)
        // Between the two thresholds an item that is pointed at stays pointed at.
        assertEquals(StartWheelAction.MOUSE, reducer.pull(0.45f, 0f, frames = 1).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, reducer.pull(0.41f, 0f, frames = 1).wheel.highlighted)
        assertTrue(reducer.pull(0.39f, 0f, frames = 1).wheel.returning)
    }

    @Test
    fun aDriftBelowTheActivationThresholdSelectsNothing() {
        val reducer = wheel()

        val drifting = reducer.pull(0.5f, 0f, frames = 4)

        assertNull(drifting.wheel.highlighted)
        assertFalse(drifting.consumeAllInput)
        assertNull(reducer.onStartUp(1200).committedAction)
        assertEquals(StartGestureReducer.State.IDLE, reducer.state())
    }

    @Test
    fun lettingTheStickGoOnlyFadesTheItemAndStartStillRunsIt() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }

        val letGo = reducer.letGo()

        // Nothing runs on the stick: the item waits for Start, and keeps the input until then.
        assertNull(letGo.committedAction)
        assertEquals(StartWheelAction.MOUSE, letGo.wheel.highlighted)
        assertTrue(letGo.wheel.returning)
        assertTrue(letGo.actions.contains(StartGestureReducer.EventAction.RETURN_STARTED))
        assertTrue(letGo.consumeAllInput)
        assertEquals(StartGestureReducer.State.WHEEL_VISIBLE, reducer.state())

        val release = reducer.onStartUp(1170)

        // 70 ms after the stick: thumbs letting go of both never leave in the same instant.
        assertEquals(StartWheelAction.MOUSE, release.committedAction)
        // Nothing is held any more, so the game has its input back at once.
        assertEquals(StartGestureReducer.State.IDLE, reducer.state())
    }

    @Test
    fun theItemIsGoneOnceItsTimeHasRunOut() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        reducer.letGo(1100)

        assertEquals(StartWheelAction.MOUSE, reducer.expire(1549).wheel.highlighted)

        val gone = reducer.expire(1550)

        assertEquals(-1, gone.wheel.slot)
        assertNull(gone.wheel.highlighted)
        assertFalse(gone.wheel.returning)
        assertTrue(gone.actions.contains(StartGestureReducer.EventAction.SELECTION_CHANGED))
        val release = reducer.onStartUp(1600)
        assertFalse(release.actions.contains(StartGestureReducer.EventAction.COMMIT_ACTION))
        assertEquals(StartGestureReducer.State.IDLE, reducer.state())
    }

    @Test
    fun pointingAgainDuringTheFadeKeepsTheItem() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        assertTrue(reducer.letGo(1100).wheel.returning)

        val again = reducer.pull(0.9f, 0f, at = 1300)

        assertEquals(StartWheelAction.MOUSE, again.wheel.highlighted)
        assertFalse(again.wheel.returning)
        assertEquals(StartWheelAction.MOUSE, reducer.expire(1550).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, reducer.onStartUp(1600).committedAction)
    }

    @Test
    fun anotherItemCanBePickedWhileTheFirstFades() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        reducer.letGo(1100)

        assertEquals(StartWheelAction.PERFORMANCE_TOGGLE, reducer.pull(-0.9f, 0f, at = 1300).wheel.highlighted)
        assertEquals(StartWheelAction.PERFORMANCE_TOGGLE, reducer.onStartUp(1400).committedAction)
    }

    @Test
    fun aLateTimerChangesNothingOnceTheWheelIsGone() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        reducer.letGo(1100)
        assertEquals(StartWheelAction.MOUSE, reducer.onStartUp(1200).committedAction)

        val late = reducer.expire(1600)

        assertTrue(late.actions.isEmpty())
        assertFalse(late.wheel.visible)
    }

    @Test
    fun anInputThatArrivesAfterTheTimeEndsTheFadeItself() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        assertTrue(reducer.letGo(1100).wheel.returning)

        // No timer ran; the only thing that reported was the stick wobbling in the middle.
        val wobble = reducer.pull(0.05f, 0.05f, frames = 1, at = 1700)

        assertEquals(-1, wobble.wheel.slot)
        assertFalse(wobble.wheel.returning)
        assertTrue(wobble.actions.contains(StartGestureReducer.EventAction.SELECTION_CHANGED))
        assertNull(reducer.onStartUp(1750).committedAction)
    }

    @Test
    fun aDirectionPushedAfterItsTimeRanOutIsWhatRuns() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        reducer.letGo(1100)

        // The timer ran late, so this D-pad press is the first report since the fade was due.
        val pushed = reducer.pull(0f, 0f, dpad = ControllerPacket.UP_FLAG, frames = 1, at = 1600)

        assertEquals(StartWheelAction.MENU, pushed.wheel.highlighted)
        assertEquals(StartWheelAction.MENU, reducer.onStartUp(1700).committedAction)
    }

    @Test
    fun aLateTimerDoesNotKeepTheItemRunnable() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        reducer.letGo(1100)

        // The timer has not run; Start is let go once the item has faded.
        val release = reducer.onStartUp(1550)

        assertNull(release.committedAction)
        assertFalse(release.actions.contains(StartGestureReducer.EventAction.COMMIT_ACTION))
        assertEquals(StartGestureReducer.State.IDLE, reducer.state())
    }

    @Test
    fun aReleaseMadeInTimeStillRunsAfterTheClockHasStruck() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        reducer.letGo(1100)
        // The clock ran first; the stick wobbling in the middle afterwards is not another choice.
        assertEquals(-1, reducer.expire(1550).wheel.slot)
        assertEquals(-1, reducer.pull(0.05f, 0.05f, frames = 1, at = 1560).wheel.slot)

        val release = reducer.onStartUp(1540)

        assertEquals(StartWheelAction.MOUSE, release.committedAction)
    }

    @Test
    fun pointingAtAnEmptySectorAfterTheFadeForgetsTheFadedItem() {
        val reducer = wheel(isItemAvailable = { it != StartWheelAction.GAME_BAR }).also { it.pull(0.9f, 0f) }
        reducer.letGo(1100)
        assertEquals(-1, reducer.expire(1550).wheel.slot)

        assertEquals(3, reducer.pull(0.7f, 0.7f, at = 1560).wheel.slot)
        assertEquals(-1, reducer.letGo(at = 1570).wheel.slot)

        assertNull(reducer.onStartUp(1540).committedAction)
    }

    @Test
    fun aStickOnItsWayBackKeepsTheItemItIsLeaving() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }

        // Leaning towards the menu, but not pushed hard enough to pick it from nothing: so not hard
        // enough to pick it over what is pointed at either.
        assertEquals(StartWheelAction.MOUSE, reducer.pull(0.15f, -0.45f).wheel.highlighted)
        assertEquals(StartWheelAction.MENU, reducer.pull(0.15f, -0.65f).wheel.highlighted)
    }

    @Test
    fun theLineInTheMiddleOfACutLetsTheHigherItemGoToo() {
        val reducer = wheel().also { it.pull(0.7f, 0.7f) }
        assertEquals(StartWheelAction.GAME_BAR, reducer.pull(0.7f, 0.7f).wheel.highlighted)
        // As far from the game bar as from the mouse, and rounding counts it as the game bar's side.
        val divider = direction(112.5f)

        assertTrue(reducer.pull(divider.first, divider.second, frames = 1).wheel.returning)

        assertEquals(StartWheelAction.GAME_BAR, reducer.onStartUp(1200).committedAction)
    }

    @Test
    fun turningOntoTheCutBetweenTwoSectorsFadesTheItem() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        val cut = direction(112.5f)
        val justInside = direction(107f)

        assertTrue(reducer.pull(cut.first, cut.second, frames = 1).wheel.returning)
        assertEquals(StartWheelAction.MOUSE, reducer.pull(justInside.first, justInside.second, frames = 1).wheel.highlighted)
    }

    @Test
    fun releasingStartWhilePointingRunsTheItem() {
        val reducer = wheel().also { it.pull(-0.9f, 0f) }

        val release = reducer.onStartUp(900, leftStickX = -0.9f)

        assertEquals(StartWheelAction.PERFORMANCE_TOGGLE, release.committedAction)
        assertEquals(StartGestureReducer.State.WAIT_FOR_RELEASE, reducer.state())
        val centered = reducer.onInputSnapshot(0, leftStickX = 0f)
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
    fun aDirectionHeldAtOpenIsBlockedAndKeepsReachingTheGame() {
        val reducer = wheel(heldStickX = 0.9f)

        val held = reducer.pull(0.9f, 0f, frames = 3)

        assertEquals(-1, held.wheel.slot)
        assertNull(held.wheel.highlighted)
        // The direction is the player moving, so the game keeps it until the wheel uses it.
        assertFalse(held.consumeAllInput)
        assertFalse(held.sendNeutralState)

        assertNull(reducer.letGo().committedAction)
        assertEquals(StartWheelAction.MOUSE, reducer.pull(0.9f, 0f).wheel.highlighted)
        assertTrue(reducer.letGo().wheel.returning)
        assertEquals(StartWheelAction.MOUSE, reducer.onStartUp(1200).committedAction)
    }

    @Test
    fun aBlockedDirectionSelectsOnceItClearlyTurns() {
        val turned = wheel(heldStickX = 0.9f).pull(0.7f, -0.7f)

        assertEquals(StartWheelAction.GYRO, turned.wheel.highlighted)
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
        assertNull(reducer.onStartUp(1200, leftStickY = -0.9f).committedAction)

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
        assertEquals(StartWheelAction.MOUSE, reducer.onStartUp(1300, leftStickY = -0.9f).committedAction)
    }

    @Test
    fun aDirectionNeedsTwoReportsInARow() {
        val reducer = wheel()

        // One report towards the mouse, back in the middle, then one more: not two in a row.
        assertNull(reducer.pull(0.9f, 0f, frames = 1).wheel.highlighted)
        assertNull(reducer.letGo().wheel.highlighted)
        assertNull(reducer.pull(0.9f, 0f, frames = 1).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, reducer.pull(0.9f, 0f, frames = 1).wheel.highlighted)
    }

    @Test
    fun aHeldStickTakingOverInterruptsAPendingDirection() {
        val reducer = wheel(heldLeftY = -0.9f)
        assertNull(reducer.pull(0f, -0.9f, rightX = 0.9f, frames = 1).wheel.highlighted)

        // The pointing stick relaxes, so the walking stick is what is left: it must not choose.
        assertNull(reducer.pull(0f, -0.9f, frames = 1).wheel.highlighted)
        assertNull(reducer.pull(0f, 0f, frames = 1).wheel.highlighted)
        // The report before the walking stick took over no longer counts.
        assertNull(reducer.pull(0f, 0f, rightX = 0.9f, frames = 1).wheel.highlighted)
        assertEquals(StartWheelAction.MOUSE, reducer.pull(0f, 0f, rightX = 0.9f, frames = 1).wheel.highlighted)
    }

    @Test
    fun theSnapshotSaysWhenTheFadeEnds() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        assertEquals(0L, reducer.pull(0.9f, 0f, frames = 1).wheel.returnDeadlineMs)

        val leaving = reducer.letGo(1100)

        assertEquals(1550L, leaving.wheel.returnDeadlineMs)
        // Pointed at again, so nothing fades; left once more, and the fade ends later than the first.
        assertEquals(0L, reducer.pull(0.9f, 0f, at = 1440).wheel.returnDeadlineMs)
        assertEquals(1890L, reducer.letGo(at = 1440).wheel.returnDeadlineMs)
        assertEquals(0L, reducer.expire(1890).wheel.returnDeadlineMs)
    }

    @Test
    fun aDirectionThatIsNotAcceptedYetBringsNothingBack() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        assertTrue(reducer.letGo(1100).wheel.returning)

        // One report towards the menu while the mouse item fades: not enough to select it, so it is no
        // reason to keep the mouse either. The stick then rests short of a push.
        val towardsMenu = reducer.pull(0f, -0.9f, frames = 1, at = 1500)
        assertTrue(towardsMenu.wheel.returning)
        assertEquals(StartWheelAction.MOUSE, towardsMenu.wheel.highlighted)
        assertTrue(reducer.pull(0f, -0.45f, frames = 1, at = 1520).wheel.returning)

        assertNull(reducer.onStartUp(1600).committedAction)
    }

    @Test
    fun pointingAtTheFadingItemAgainEndsTheFadeAtOnce() {
        val reducer = wheel().also { it.pull(0.9f, 0f) }
        assertTrue(reducer.letGo(1100).wheel.returning)

        val again = reducer.pull(0.9f, 0f, frames = 1, at = 1200)

        assertFalse(again.wheel.returning)
        assertEquals(StartWheelAction.MOUSE, reducer.onStartUp(1600).committedAction)
    }

    @Test
    fun anEmptySectorDoesNotLingerWhenAHeldStickTakesOver() {
        val reducer = wheel(heldStickX = 0.9f, isItemAvailable = { it != StartWheelAction.GAME_BAR })
        assertEquals(3, reducer.pull(0.9f, 0f, rightX = 0.9f, rightY = 0.9f).wheel.slot)

        // The stick that pointed at the empty sector is let go; the other is still held from before.
        val leftBehind = reducer.pull(0.9f, 0f, frames = 1)

        assertEquals(-1, leftBehind.wheel.slot)
        assertFalse(leftBehind.wheel.returning)
        assertTrue(leftBehind.actions.contains(StartGestureReducer.EventAction.SELECTION_CHANGED))
        assertNull(reducer.onStartUp(1200, leftStickX = 0.9f).committedAction)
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
    fun anUnavailableItemIsAnEmptySector() {
        val reducer = wheel(isItemAvailable = { it != StartWheelAction.GYRO })

        val empty = reducer.pull(0.7f, -0.7f)

        assertEquals(1, empty.wheel.slot)
        assertTrue(empty.wheel.emptySlot)
        assertNull(empty.wheel.highlighted)
        // There was nothing there to run, so nothing is kept a moment longer.
        assertEquals(-1, reducer.letGo().wheel.slot)
        assertEquals(StartGestureReducer.State.WHEEL_VISIBLE, reducer.state())
        assertFalse(reducer.onStartUp(1200).actions.contains(StartGestureReducer.EventAction.COMMIT_ACTION))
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
        val failedRequest = failing.onStartUp(1100, leftStickY = -0.9f)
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
        val cancel = cancelled.onInputSnapshot(ControllerPacket.B_FLAG)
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

        // Start is still held, so dismissal waits for its release.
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
        var update = onSelection(leftX, leftY, rightX, rightY, dpad, at)
        repeat(frames - 1) { update = onSelection(leftX, leftY, rightX, rightY, dpad, at) }
        return update
    }

    /** Back to the middle at the time [at]: what was pointed at starts to fade. */
    private fun StartGestureReducer.letGo(at: Long = 1100): StartGestureReducer.Update =
        onSelection(0f, 0f, 0f, 0f, 0, at)

    /** The timer that ends a fade goes off at [at]. */
    private fun StartGestureReducer.expire(at: Long): StartGestureReducer.Update = onSelectionExpired(at)
}
