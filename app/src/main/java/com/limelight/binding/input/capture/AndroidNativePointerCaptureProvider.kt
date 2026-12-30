package com.limelight.binding.input.capture

import android.annotation.TargetApi
import android.app.Activity
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import com.limelight.LimeLog
import com.limelight.binding.input.touchpad.TouchpadRole

@TargetApi(Build.VERSION_CODES.O)
open class AndroidNativePointerCaptureProvider(
    activity: Activity,
    protected val targetView: View,
    private val useAbsoluteTouchpadInput: () -> Boolean = { false }
) : AndroidPointerIconCaptureProvider(activity, targetView), InputManager.InputDeviceListener {

    private val inputManager: InputManager = activity.getSystemService(InputManager::class.java)
    private var requestedAbsolute: Boolean? = null

    companion object {
        private const val ANDROID_17_API_LEVEL = 37
        private const val POINTER_CAPTURE_MODE_ABSOLUTE_FIELD = "POINTER_CAPTURE_MODE_ABSOLUTE"
        private const val POINTER_CAPTURE_MODE_RELATIVE_FIELD = "POINTER_CAPTURE_MODE_RELATIVE"

        fun isCaptureProviderSupported(): Boolean {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        }
    }

    protected fun hasCaptureCompatibleInputDevice(): Boolean {
        for (id in InputDevice.getDeviceIds()) {
            val device = InputDevice.getDevice(id) ?: continue

            if (device.supportsSource(InputDevice.SOURCE_TOUCHSCREEN) &&
                !targetView.context.packageManager.hasSystemFeature("org.chromium.arc.device_management") &&
                !TouchpadRole.isCompositePad(device.sources, TouchpadRole.of(device))
            ) {
                continue
            }

            if (device.supportsSource(InputDevice.SOURCE_MOUSE) ||
                device.supportsSource(InputDevice.SOURCE_MOUSE_RELATIVE) ||
                device.supportsSource(InputDevice.SOURCE_TOUCHPAD)
            ) {
                return true
            }
        }
        return false
    }

    override fun showCursor() {
        super.showCursor()
        requestedAbsolute = null
        inputManager.unregisterInputDeviceListener(this)
        targetView.releasePointerCapture()
    }

    override fun hideCursor() {
        prepareCapture()
        if (hasCaptureCompatibleInputDevice() && targetView.hasWindowFocus()) {
            requestPointerCaptureForTouchpadMode(targetView)
        }
    }

    protected fun captureModeChanged(): Boolean =
        Build.VERSION.SDK_INT >= ANDROID_17_API_LEVEL && requestedAbsolute != useAbsoluteTouchpadInput()

    protected fun requestPointerCaptureForTouchpadMode(view: View) {
        if (Build.VERSION.SDK_INT >= ANDROID_17_API_LEVEL) {
            val absolute = useAbsoluteTouchpadInput()
            requestedAbsolute = absolute
            try {
                val modeField = if (absolute) {
                    POINTER_CAPTURE_MODE_ABSOLUTE_FIELD
                } else {
                    POINTER_CAPTURE_MODE_RELATIVE_FIELD
                }
                val mode = View::class.java
                    .getField(modeField)
                    .getInt(null)
                View::class.java
                    .getMethod("requestPointerCapture", Int::class.javaPrimitiveType)
                    .invoke(view, mode)
                return
            } catch (e: ReflectiveOperationException) {
                LimeLog.warning("Android 17 pointer capture mode unavailable; using the platform default: " + e.message)
            } catch (e: SecurityException) {
                LimeLog.warning("Android 17 pointer capture mode access denied; using the platform default: " + e.message)
            }
        }
        view.requestPointerCapture()
    }

    /** Prepare native capture without requesting it on this provider's default target. */
    protected fun prepareCapture() {
        super.hideCursor()
        inputManager.registerInputDeviceListener(this, null)
    }

    override fun onWindowFocusChanged(focusActive: Boolean) {
        if (!focusActive || !isCapturing || isCursorVisible) {
            return
        }

        Handler(Looper.getMainLooper()).postDelayed({
            if (isCapturing && !isCursorVisible && targetView.hasWindowFocus() && hasCaptureCompatibleInputDevice()) {
                requestPointerCaptureForTouchpadMode(targetView)
            }
        }, 500)
    }

    override fun isCapturingActive(): Boolean {
        return isCapturing && targetView.hasPointerCapture()
    }

    override fun eventHasRelativeMouseAxes(event: MotionEvent): Boolean {
        val eventSource = event.source
        return (eventSource == InputDevice.SOURCE_MOUSE_RELATIVE && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) ||
            (eventSource == InputDevice.SOURCE_TOUCHPAD && targetView.hasPointerCapture())
    }

    private fun relativeAxisX(event: MotionEvent) =
        if (event.source == InputDevice.SOURCE_MOUSE_RELATIVE) MotionEvent.AXIS_X else MotionEvent.AXIS_RELATIVE_X

    private fun relativeAxisY(event: MotionEvent) =
        if (event.source == InputDevice.SOURCE_MOUSE_RELATIVE) MotionEvent.AXIS_Y else MotionEvent.AXIS_RELATIVE_Y

    override fun getRelativeAxisSamples(event: MotionEvent): List<Pair<Float, Float>> {
        val axisX = relativeAxisX(event)
        val axisY = relativeAxisY(event)
        val samples = ArrayList<Pair<Float, Float>>(event.historySize + 1)
        for (i in 0 until event.historySize) {
            samples.add(event.getHistoricalAxisValue(axisX, i) to event.getHistoricalAxisValue(axisY, i))
        }
        samples.add(event.getAxisValue(axisX) to event.getAxisValue(axisY))
        return samples
    }

    override fun getRelativeAxisX(event: MotionEvent): Float =
        getRelativeAxisSamples(event).fold(0f) { sum, sample -> sum + sample.first }

    override fun getRelativeAxisY(event: MotionEvent): Float =
        getRelativeAxisSamples(event).fold(0f) { sum, sample -> sum + sample.second }

    protected open fun refreshCaptureDevices() {
        if (!isCapturing || isCursorVisible) return
        if (!hasCaptureCompatibleInputDevice()) {
            if (targetView.hasPointerCapture()) targetView.releasePointerCapture()
        } else if (targetView.hasWindowFocus() && (!targetView.hasPointerCapture() || captureModeChanged())) {
            requestPointerCaptureForTouchpadMode(targetView)
        }
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshCaptureDevices()
    override fun onInputDeviceRemoved(deviceId: Int) = refreshCaptureDevices()
    override fun onInputDeviceChanged(deviceId: Int) = refreshCaptureDevices()
}

/**
 * Captures on the Activity window and on the Presentation window. Some devices keep
 * input focus on Display 0 while a Presentation renders to the external display;
 * other devices let the Presentation window take input focus.
 */
@TargetApi(Build.VERSION_CODES.O)
class AndroidExternalPointerCaptureProvider(
    activity: Activity,
    captureHost: View,
    private val externalStreamView: View,
    useAbsoluteTouchpadInput: () -> Boolean = { false }
) : AndroidNativePointerCaptureProvider(activity, captureHost, useAbsoluteTouchpadInput) {

    private val captureTargets = listOf(targetView, externalStreamView)
    private val captureHandler = Handler(Looper.getMainLooper())
    private var recoveryAttempt = 0
    private val captureRecovery = object : Runnable {
        override fun run() {
            if (!isCapturing || isCursorVisible) return

            if (captureTargets.none { it.hasWindowFocus() } || !hasCaptureCompatibleInputDevice()) {
                LimeLog.info("External mouse capture recovery paused; waiting for window focus or compatible input device; ${captureTargetState()}")
                recoveryAttempt = 0
                return
            }

            recoveryAttempt++
            if (requestCaptureOnFocusedTargets("retry $recoveryAttempt")) {
                recoveryAttempt = 0
                return
            }

            if (recoveryAttempt >= MAX_CAPTURE_RECOVERY_ATTEMPTS) {
                LimeLog.warning("External mouse capture recovery stopped after $recoveryAttempt attempts; ${captureTargetState()}")
                recoveryAttempt = 0
                return
            }
            captureHandler.postDelayed(this, CAPTURE_RETRY_DELAY_MS)
        }
    }

    private fun hasActivePointerCapture(): Boolean =
        captureTargets.any { it.hasPointerCapture() }

    private fun captureTargetState(): String = captureTargets.joinToString {
        "${targetName(it)}(windowFocus=${it.hasWindowFocus()}, viewFocus=${it.hasFocus()}, captured=${it.hasPointerCapture()})"
    }

    private fun targetName(view: View): String = when (view) {
        externalStreamView -> "external"
        else -> "activity"
    }

    private fun requestCaptureOnFocusedTargets(reason: String): Boolean {
        if (!isCapturing || isCursorVisible) return false
        val focusedTargets = captureTargets.filter { it.hasWindowFocus() }
        if (focusedTargets.isEmpty()) {
            LimeLog.info("External mouse capture waiting for a focused window ($reason); ${captureTargetState()}")
            return false
        }

        val changeMode = captureModeChanged()
        if (!changeMode && focusedTargets.any { it.hasPointerCapture() }) {
            LimeLog.info("External mouse capture active ($reason); ${captureTargetState()}")
            captureHandler.removeCallbacks(captureRecovery)
            return true
        }

        if (!hasCaptureCompatibleInputDevice()) {
            LimeLog.info("External mouse capture has no compatible input device ($reason); ${captureTargetState()}")
            return false
        }

        focusedTargets.forEach { target ->
            if (!target.hasPointerCapture() || changeMode) {
                requestPointerCaptureForTouchpadMode(target)
            }
        }
        LimeLog.info("External mouse capture requested ($reason); ${captureTargetState()}")
        return false
    }

    private fun scheduleCaptureRecovery(reason: String, resetAttempts: Boolean = false) {
        if (!isCapturing || isCursorVisible) return
        if (resetAttempts) recoveryAttempt = 0
        captureHandler.removeCallbacks(captureRecovery)
        LimeLog.info("External mouse capture recovery scheduled ($reason); ${captureTargetState()}")
        captureHandler.postDelayed(captureRecovery, CAPTURE_RETRY_DELAY_MS)
    }

    override fun showCursor() {
        captureHandler.removeCallbacks(captureRecovery)
        recoveryAttempt = 0
        super.showCursor()
        externalStreamView.releasePointerCapture()
        externalStreamView.pointerIcon = null
        LimeLog.info("External mouse capture disabled; ${captureTargetState()}")
    }

    override fun destroy() {
        captureHandler.removeCallbacks(captureRecovery)
        recoveryAttempt = 0
        disableCapture()
        super.destroy()
    }

    override fun hideCursor() {
        prepareCapture()
        externalStreamView.pointerIcon = PointerIcon.getSystemIcon(
            externalStreamView.context,
            PointerIcon.TYPE_NULL
        )
        recoveryAttempt = 0
        requestCaptureOnFocusedTargets("capture enabled")
        scheduleCaptureRecovery("capture enabled")
    }

    override fun onWindowFocusChanged(focusActive: Boolean) {
        LimeLog.info("External mouse capture window focus changed: active=$focusActive; ${captureTargetState()}")
        if (focusActive) {
            scheduleCaptureRecovery("window focus regained", resetAttempts = true)
        } else if (captureTargets.none { it.hasWindowFocus() }) {
            captureHandler.removeCallbacks(captureRecovery)
            recoveryAttempt = 0
        } else {
            LimeLog.info("External mouse capture focus lost on one target; ${captureTargetState()}")
            scheduleCaptureRecovery("focus lost on one target", resetAttempts = true)
        }
    }

    override fun isCapturingActive(): Boolean =
        isCapturing && hasActivePointerCapture()

    override fun eventHasRelativeMouseAxes(event: MotionEvent): Boolean {
        if (super.eventHasRelativeMouseAxes(event)) return true
        val eventSource = event.source
        return eventSource == InputDevice.SOURCE_TOUCHPAD && hasActivePointerCapture()
    }

    override fun refreshCaptureDevices() {
        if (!isCapturing || isCursorVisible) return
        if (!hasCaptureCompatibleInputDevice()) {
            captureHandler.removeCallbacks(captureRecovery)
            captureTargets.forEach(View::releasePointerCapture)
        } else if (!hasActivePointerCapture() || captureModeChanged()) {
            requestCaptureOnFocusedTargets("input devices changed")
            scheduleCaptureRecovery("input devices changed", resetAttempts = true)
        }
    }

    private companion object {
        private const val CAPTURE_RETRY_DELAY_MS = 250L
        private const val MAX_CAPTURE_RECOVERY_ATTEMPTS = 12
    }
}
