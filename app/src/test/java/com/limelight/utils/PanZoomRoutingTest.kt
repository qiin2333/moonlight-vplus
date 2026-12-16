package com.limelight.utils

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class PanZoomRoutingTest {
    @Test fun theRemoteRouteIsAvailableUntilTheHandlerClaimsPinching() {
        val router = PanZoomTouchRouter { }
        assertEquals(PanZoomTouchRouter.Route.REMOTE,
            router.route(MotionEvent.ACTION_DOWN, zoomEnabled = true, canStartRemote = true))
    }

    @Test fun aPinchCanStartFromTheBlackBorderWithoutClickingIt() {
        val router = PanZoomTouchRouter { }
        assertEquals(PanZoomTouchRouter.Route.IGNORE,
            router.route(MotionEvent.ACTION_DOWN, zoomEnabled = true, canStartRemote = false))
        assertEquals(PanZoomTouchRouter.Route.TRANSFORM,
            router.route(MotionEvent.ACTION_MOVE, zoomEnabled = true, canStartRemote = false, pinchDetected = true))
    }
}
