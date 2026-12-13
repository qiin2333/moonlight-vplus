package com.limelight.binding.input.touchpad

import android.view.MotionEvent

/** Raw contacts and Android's synthesized scroll can describe the same gesture. */
internal class HardwareTouchpadGesture {
    private var owner: Int? = null
    private var contactsDown = false
    private var cancelPending = false

    fun ownsContacts(deviceId: Int): Boolean = owner == deviceId && contactsDown

    fun cancel(sendCancel: () -> Boolean) {
        if (owner == null) return
        cancelPending = !sendCancel()
        if (!cancelPending) {
            owner = null
            contactsDown = false
        }
    }

    fun dispatch(
        deviceId: Int, action: Int, systemPointer: Boolean, captureActive: Boolean,
        primaryButtonDown: Boolean, sendContacts: () -> Boolean, sendScroll: () -> Unit,
        sendCancel: () -> Boolean
    ) {
        if (cancelPending || (!systemPointer && !captureActive)) {
            cancel(sendCancel)
            if (cancelPending || (!systemPointer && !captureActive)) return
        }
        val allowContactContinuation = !systemPointer && captureActive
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
                if (!ownsContacts(deviceId) &&
                    (!allowContactContinuation || (owner != null && owner != deviceId))) return
                action != MotionEvent.ACTION_UP
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (owner != null && owner != deviceId) return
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
        if (sendContacts()) {
            contactsDown = contactsAfter
            // Every raw frame carries the current physical button state, even the final UP.
            owner = if (contactsDown || primaryButtonDown) deviceId else null
        } else if (owner == deviceId && (!allowContactContinuation ||
                action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP ||
                action == MotionEvent.ACTION_BUTTON_RELEASE)) {
            cancel(sendCancel)
        }
    }
}
