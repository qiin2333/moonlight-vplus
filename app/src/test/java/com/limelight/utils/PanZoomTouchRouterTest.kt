package com.limelight.utils

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class PanZoomTouchRouterTest {
    @Test fun enabledMagnifierStillDeliversOrdinaryTouchesToTheSelectedMode() {
        val router = PanZoomTouchRouter { error("Ordinary input must not be canceled") }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP)) {
            assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(action, true, true))
        }
    }

    @Test fun onlyARecognizedPinchTakesOverAndKeepsTheRemainingFinger() {
        var cancellations = 0
        val router = PanZoomTouchRouter { cancellations++ }
        assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(MotionEvent.ACTION_DOWN, true, true))
        assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(MotionEvent.ACTION_POINTER_DOWN, true, true))
        assertEquals(PanZoomTouchRouter.Route.TRANSFORM,
            router.route(MotionEvent.ACTION_MOVE, true, true, pinchDetected = true))
        for (action in listOf(MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
            assertEquals(PanZoomTouchRouter.Route.TRANSFORM, router.route(action, true, true))
        }
        assertEquals(1, cancellations)
        assertEquals(PanZoomTouchRouter.Route.IGNORE, router.route(MotionEvent.ACTION_MOVE, true, true))
        assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(MotionEvent.ACTION_DOWN, true, true))
    }

    @Test fun normalMultiTouchKeepsItsRemoteRouteWithARetainedViewport() {
        val router = PanZoomTouchRouter { error("A normal gesture must keep its mode") }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP)) {
            assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(action, false, true))
        }
    }

    @Test fun aRemoteDragStillReleasesOutsideTheVideo() {
        val router = PanZoomTouchRouter { }
        router.route(MotionEvent.ACTION_DOWN, false, true)
        assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(MotionEvent.ACTION_MOVE, false, false))
        assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(MotionEvent.ACTION_UP, false, false))
    }

    @Test fun aTouchThatStartsOnABorderCannotBecomeARemoteClick() {
        val router = PanZoomTouchRouter { }
        assertEquals(PanZoomTouchRouter.Route.IGNORE, router.route(MotionEvent.ACTION_DOWN, false, false))
        assertEquals(PanZoomTouchRouter.Route.IGNORE, router.route(MotionEvent.ACTION_MOVE, false, true))
        assertEquals(PanZoomTouchRouter.Route.IGNORE, router.route(MotionEvent.ACTION_UP, false, true))
    }

    @Test fun closingAdjustmentDiscardsRemainingContactsBeforeRestoringRemoteInput() {
        var cancellations = 0
        val router = PanZoomTouchRouter { cancellations++ }
        router.route(MotionEvent.ACTION_DOWN, true, true)
        router.cancel()
        assertEquals(1, cancellations)
        for (action in listOf(MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
            assertEquals(PanZoomTouchRouter.Route.IGNORE, router.route(action, false, true))
        }
        assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(MotionEvent.ACTION_DOWN, false, true))
    }

    @Test fun enteringAdjustmentCancelsARemoteGestureAndWaitsForAFreshDown() {
        var cancellations = 0
        val router = PanZoomTouchRouter { cancellations++ }
        router.route(MotionEvent.ACTION_DOWN, false, true)
        router.cancel()
        assertEquals(1, cancellations)
        assertEquals(PanZoomTouchRouter.Route.IGNORE, router.route(MotionEvent.ACTION_UP, true, true))
        assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(MotionEvent.ACTION_DOWN, true, true))
    }

    @Test fun systemCancelEndsAdjustmentAndRequiresAFreshDown() {
        val router = PanZoomTouchRouter { }
        router.route(MotionEvent.ACTION_DOWN, true, true)
        router.route(MotionEvent.ACTION_MOVE, true, true, pinchDetected = true)
        assertEquals(PanZoomTouchRouter.Route.TRANSFORM, router.route(MotionEvent.ACTION_CANCEL, true, true))
        assertEquals(PanZoomTouchRouter.Route.IGNORE, router.route(MotionEvent.ACTION_MOVE, true, true))
    }

    @Test fun modeChangeAlsoCancelsTimersAfterAFinishedRemoteTap() {
        var cancellations = 0
        val router = PanZoomTouchRouter { cancellations++ }
        router.route(MotionEvent.ACTION_DOWN, false, true)
        router.route(MotionEvent.ACTION_UP, false, true)
        router.cancel()
        assertEquals(1, cancellations)
    }

    @Test fun cancellationCannotBeUndoneByALatePinchWithoutANewDown() {
        val router = PanZoomTouchRouter { }
        router.route(MotionEvent.ACTION_DOWN, true, true)
        router.cancel()
        assertEquals(false, router.canObservePinch(MotionEvent.ACTION_MOVE))
        assertEquals(PanZoomTouchRouter.Route.IGNORE,
            router.route(MotionEvent.ACTION_MOVE, true, true, pinchDetected = true))
    }

    @Test fun aDisabledMagnifierCannotTakeOverARemoteGesture() {
        val router = PanZoomTouchRouter { error("Zoom is disabled") }
        router.route(MotionEvent.ACTION_DOWN, false, true)
        assertEquals(PanZoomTouchRouter.Route.REMOTE,
            router.route(MotionEvent.ACTION_MOVE, false, true, pinchDetected = true))
    }

    @Test fun aViewportDragClaimsAnActiveGestureExactlyOnce() {
        var cancellations = 0
        val router = PanZoomTouchRouter { cancellations++ }
        assertEquals(false, router.claimTransform())
        router.route(MotionEvent.ACTION_DOWN, true, true)
        router.route(MotionEvent.ACTION_POINTER_DOWN, true, true)
        assertEquals(true, router.claimTransform())
        assertEquals(true, router.claimTransform())
        assertEquals(1, cancellations)
        assertEquals(PanZoomTouchRouter.Route.TRANSFORM, router.route(MotionEvent.ACTION_MOVE, true, true))
        assertEquals(PanZoomTouchRouter.Route.TRANSFORM, router.route(MotionEvent.ACTION_UP, true, true))
        assertEquals(false, router.claimTransform())
        assertEquals(PanZoomTouchRouter.Route.REMOTE, router.route(MotionEvent.ACTION_DOWN, true, true))
    }

    @Test fun aCanceledDragCannotClaimTheRemainingFinger() {
        var cancellations = 0
        val router = PanZoomTouchRouter { cancellations++ }
        router.route(MotionEvent.ACTION_DOWN, true, true)
        router.route(MotionEvent.ACTION_POINTER_DOWN, true, true)
        router.cancel()
        assertEquals(false, router.claimTransform())
        assertEquals(1, cancellations)
        assertEquals(PanZoomTouchRouter.Route.IGNORE, router.route(MotionEvent.ACTION_UP, true, true))
    }
}
