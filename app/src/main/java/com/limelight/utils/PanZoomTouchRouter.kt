package com.limelight.utils

import android.view.MotionEvent

/** Ordinary gestures keep their input mode; a viewport gesture owns its remaining contacts. */
internal class PanZoomTouchRouter(private val cancelRemote: () -> Unit) {
    enum class Route { REMOTE, TRANSFORM, IGNORE }

    private var current = Route.IGNORE
    private var gestureActive = false

    fun canObservePinch(action: Int): Boolean = action == MotionEvent.ACTION_DOWN || gestureActive

    fun route(
        action: Int, zoomEnabled: Boolean, canStartRemote: Boolean, pinchDetected: Boolean = false
    ): Route {
        if (action == MotionEvent.ACTION_DOWN) {
            gestureActive = true
            current = if (canStartRemote) Route.REMOTE else Route.IGNORE
        }

        if (gestureActive && zoomEnabled && pinchDetected && current != Route.TRANSFORM) {
            claimTransform()
        }

        // Keep ownership through the final release, including leftover fingers.
        val result = current
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            current = Route.IGNORE
            gestureActive = false
        }
        return result
    }

    /** A recognized viewport drag takes ownership before that movement reaches the host. */
    fun claimTransform(): Boolean {
        if (!gestureActive) return false
        if (current != Route.TRANSFORM) {
            cancelRemote()
            current = Route.TRANSFORM
        }
        return true
    }

    fun cancel() {
        // Mode changes also cancel timers or button releases queued by a tap.
        cancelRemote()
        current = Route.IGNORE
        gestureActive = false
    }
}
