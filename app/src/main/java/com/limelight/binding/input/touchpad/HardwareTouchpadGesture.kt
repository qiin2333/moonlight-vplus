package com.limelight.binding.input.touchpad

import android.view.MotionEvent

/** Raw contacts and Android's synthesized scroll can describe the same gesture. */
internal class HardwareTouchpadGesture(private val sendRightButton: (Boolean) -> Unit) {
    private enum class Primary { UP, LEFT, RIGHT }

    private var owner: Int? = null
    private var contactsDown = false
    private var cancelPending = false
    private var primary = Primary.UP
    private var nativeLeftMayBeDown = false
    private var cancelTapOnLift = false
    private var multiFinger = false
    var rightDown = false
        private set

    fun ownsDevice(deviceId: Int): Boolean = owner == deviceId

    fun ownsContacts(deviceId: Int): Boolean = ownsDevice(deviceId) && contactsDown

    fun ownsMultiFingerGesture(deviceId: Int): Boolean = ownsContacts(deviceId) && multiFinger

    fun mouseButtons(deviceId: Int, buttons: Int): Int =
        if (ownsDevice(deviceId) && primary == Primary.RIGHT) buttons and MotionEvent.BUTTON_PRIMARY.inv()
        else buttons

    private fun setRightButton(down: Boolean) {
        if (rightDown == down) return
        rightDown = down
        sendRightButton(down)
    }

    fun cancel(sendCancel: () -> Boolean) {
        if (owner == null) return
        val onlyMouseButton = rightDown && !contactsDown && !nativeLeftMayBeDown
        setRightButton(false)
        primary = Primary.UP
        cancelTapOnLift = false
        multiFinger = false
        cancelPending = !onlyMouseButton && !sendCancel()
        if (!cancelPending) {
            nativeLeftMayBeDown = false
            owner = null
            contactsDown = false
        }
    }

    fun dispatch(
        deviceId: Int, action: Int, systemPointer: Boolean, captureActive: Boolean,
        buttonState: Int, pointerCount: Int, isRightCorner: () -> Boolean,
        sendContacts: (primaryDown: Boolean) -> Boolean, sendScroll: () -> Unit,
        sendCancel: () -> Boolean
    ) {
        val captureLost = !systemPointer && !captureActive
        if (cancelPending || captureLost) {
            cancel(sendCancel)
            if (cancelPending || captureLost) return
        }
        val allowContactContinuation = !systemPointer
        var buttonOnly = false
        val contactsAfter = when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (contactsDown || (owner != null && owner != deviceId)) cancel(sendCancel)
                if (cancelPending) return
                true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                // Captured devices can start reporting mid-gesture. A missing or failed
                // first frame must not block subsequent contacts from the same device.
                if (owner != null && owner != deviceId) return
                val releasingRight = action == MotionEvent.ACTION_UP && rightDown
                if (!contactsDown && !allowContactContinuation && !releasingRight) return
                action != MotionEvent.ACTION_UP
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (owner != null && owner != deviceId) return
                buttonOnly = true
                contactsDown
            }
            MotionEvent.ACTION_CANCEL -> {
                if (owner == deviceId) cancel(sendCancel)
                return
            }
            MotionEvent.ACTION_SCROLL -> {
                if (!ownsContacts(deviceId)) sendScroll()
                return
            }
            else -> return
        }
        // Keep the original button assignment when dragging across the corner.
        val secondary = buttonState and MotionEvent.BUTTON_SECONDARY != 0
        if (buttonState and MotionEvent.BUTTON_PRIMARY == 0) {
            primary = Primary.UP
        } else if (primary == Primary.UP) {
            primary = if (secondary || (!multiFinger && pointerCount == 1 && isRightCorner())) {
                Primary.RIGHT
            } else Primary.LEFT
        }
        val wasRight = rightDown
        val lifting = action == MotionEvent.ACTION_UP
        setRightButton(primary == Primary.RIGHT || secondary)
        if (rightDown && contactsAfter) cancelTapOnLift = true

        val left = primary == Primary.LEFT
        val sent = when {
            // The native touchpad protocol has no right button. End that contact without a tap.
            lifting && cancelTapOnLift && !left -> sendCancel()
            lifting && wasRight && !contactsDown && !nativeLeftMayBeDown && !left -> true
            buttonOnly && (wasRight || rightDown) && !nativeLeftMayBeDown && !left -> true
            else -> sendContacts(left)
        }
        // A failed batch can still have delivered an earlier historical sample.
        if (sent) nativeLeftMayBeDown = left
        else if (left && (action == MotionEvent.ACTION_MOVE || pointerCount > 1)) nativeLeftMayBeDown = true
        if (sent) {
            contactsDown = contactsAfter
            multiFinger = contactsDown && (multiFinger || pointerCount > 1)
            if (!contactsDown) cancelTapOnLift = false
            owner = if (contactsDown || left || rightDown) deviceId else null
        } else if (owner == null) {
            if (rightDown || nativeLeftMayBeDown) owner = deviceId
            else primary = Primary.UP
            cancelTapOnLift = false
            if (nativeLeftMayBeDown) cancel(sendCancel)
        } else if (!allowContactContinuation || lifting || action == MotionEvent.ACTION_POINTER_UP ||
            action == MotionEvent.ACTION_BUTTON_RELEASE) {
            cancel(sendCancel)
        }
    }
}
