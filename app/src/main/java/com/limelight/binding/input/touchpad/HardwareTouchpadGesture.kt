package com.limelight.binding.input.touchpad

import android.view.MotionEvent

/** Raw contacts and Android's synthesized scroll can describe the same gesture. */
internal class HardwareTouchpadGesture {
    private var owner: Int? = null
    private var contactsDown = false
    private var cancelPending = false
    // Rejected hardware sequences are remembered per device until their sequence ends.
    // Value: whether contacts of that rejected sequence are still down.
    private val blockedDevices = HashMap<Int, Boolean>()

    fun ownsContacts(deviceId: Int): Boolean = owner == deviceId && contactsDown

    internal fun allowScreenStart(sendCancel: () -> Boolean): Boolean {
        if (owner == null) return true
        if (!cancelPending) return false
        cancel(sendCancel)
        return owner == null
    }

    fun cancel(sendCancel: () -> Boolean) {
        if (owner == null) return
        cancelPending = !sendCancel()
        if (!cancelPending) {
            owner = null
            contactsDown = false
        }
    }

    private fun rejectStart(deviceId: Int, action: Int, primaryButtonDown: Boolean) {
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_MOVE ->
                blockedDevices[deviceId] = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_RELEASE ->
                if (primaryButtonDown) blockedDevices[deviceId] = false
                else blockedDevices.remove(deviceId)
            MotionEvent.ACTION_BUTTON_PRESS -> blockedDevices[deviceId] = false
            else -> Unit
        }
    }

    private fun endBlocked(deviceId: Int, action: Int, primaryButtonDown: Boolean) {
        if (!blockedDevices.containsKey(deviceId)) return
        when (action) {
            MotionEvent.ACTION_CANCEL -> blockedDevices.remove(deviceId)
            MotionEvent.ACTION_UP ->
                if (primaryButtonDown) blockedDevices[deviceId] = false
                else blockedDevices.remove(deviceId)
            MotionEvent.ACTION_BUTTON_RELEASE ->
                if (blockedDevices[deviceId] != true && !primaryButtonDown) {
                    blockedDevices.remove(deviceId)
                }
        }
    }

    fun dispatch(
        deviceId: Int, action: Int, systemPointer: Boolean, captureActive: Boolean,
        primaryButtonDown: Boolean, sendContacts: () -> Boolean, sendScroll: () -> Unit,
        sendCancel: () -> Boolean,
        allowHardwareStart: () -> Boolean = { true }
    ) {
        if (cancelPending || (!systemPointer && !captureActive)) {
            cancel(sendCancel)
            if (cancelPending || (!systemPointer && !captureActive)) {
                endBlocked(deviceId, action, primaryButtonDown)
                return
            }
        }
        val allowContactContinuation = !systemPointer && captureActive

        if (action == MotionEvent.ACTION_SCROLL) {
            if (!ownsContacts(deviceId)) sendScroll()
            return
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            blockedDevices.remove(deviceId)
            if (owner == deviceId) cancel(sendCancel)
            return
        }
        if (blockedDevices.containsKey(deviceId)) {
            if (action == MotionEvent.ACTION_DOWN) {
                blockedDevices.remove(deviceId)
            } else {
                endBlocked(deviceId, action, primaryButtonDown)
                return
            }
        }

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
            else -> return
        }
        if (owner == null && !allowHardwareStart()) {
            rejectStart(deviceId, action, primaryButtonDown)
            return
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
