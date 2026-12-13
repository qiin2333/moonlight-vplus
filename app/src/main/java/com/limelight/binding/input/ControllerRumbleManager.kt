@file:Suppress("DEPRECATION")
package com.limelight.binding.input

import android.annotation.TargetApi
import android.hardware.BatteryState
import android.hardware.Sensor
import android.hardware.lights.Light
import android.hardware.lights.LightState
import android.hardware.lights.LightsRequest
import android.media.AudioAttributes
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

import com.limelight.LimeLog
import com.limelight.binding.input.driver.AbstractController
import com.limelight.binding.input.driver.DualSenseAdaptiveTriggerEffect
import com.limelight.binding.input.haptics.SingleMotorRumbleFold
import com.limelight.nvstream.input.ControllerPacket
import com.limelight.nvstream.jni.MoonBridge

import org.cgutman.shieldcontrollerextensions.SceChargingState
import org.cgutman.shieldcontrollerextensions.SceConnectionType
import java.util.concurrent.atomic.AtomicReference

/**
 * 振动、LED 与电池状态管理器
 */
class ControllerRumbleManager(private val handler: ControllerHandler) {

    val supportsDeviceTick: Boolean by lazy {
        supportsDeviceDetailTick(handler.deviceVibrator)
    }

    val deviceTickIntervalMs: Long
        get() = com.limelight.binding.input.haptics.DeviceDetailProfile.tickIntervalMs(
            Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT, Build.DISPLAY)

    private val deviceTick by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        else null
    }
    private val gameVibrationAttributes by lazy {
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()
    }

    /** Called only on the device coordinator's serial worker, never on the receive/UI thread. */
    fun playDeviceDetailTick() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && supportsDeviceTick)
            deviceTick?.let { handler.deviceVibrator.vibrate(it, gameVibrationAttributes) }
    }

    private data class BaseRumble(val lowFrequency: Short, val highFrequency: Short)
    private data class TriggerRumble(val left: Short, val right: Short)
    private data class AdaptiveTriggers(
        val eventFlags: Byte,
        val typeLeft: Byte,
        val typeRight: Byte,
        val left: ByteArray,
        val right: ByteArray
    )

    private inner class UsbRumbleOutput(val device: AbstractController) {
        private val pendingBase = AtomicReference<BaseRumble?>()
        private val pendingTriggers = AtomicReference<TriggerRumble?>()
        private val pendingAdaptiveTriggers = AtomicReference<AdaptiveTriggers?>()
        @Volatile
        private var closed = false
        private val runnable = Runnable {
            if (closed) return@Runnable
            pendingBase.getAndSet(null)?.let { rumble ->
                try {
                    device.rumble(rumble.lowFrequency, rumble.highFrequency)
                } catch (e: Exception) {
                    LimeLog.warning("Controller rumble failed: ${e.message}")
                }
            }
            pendingTriggers.getAndSet(null)?.let { rumble ->
                try {
                    device.rumbleTriggers(rumble.left, rumble.right)
                } catch (e: Exception) {
                    LimeLog.warning("Controller trigger rumble failed: ${e.message}")
                }
            }
            pendingAdaptiveTriggers.getAndSet(null)?.let { triggers ->
                try {
                    device.setAdaptiveTriggers(
                        triggers.eventFlags,
                        triggers.typeLeft,
                        triggers.typeRight,
                        triggers.left,
                        triggers.right
                    )
                } catch (e: Exception) {
                    LimeLog.warning("Controller adaptive triggers failed: ${e.message}")
                }
            }
        }

        fun submitBase(rumble: BaseRumble) {
            if (closed) return
            pendingBase.set(rumble)
            schedule()
        }

        fun submitTriggers(rumble: TriggerRumble) {
            if (closed) return
            pendingTriggers.set(rumble)
            schedule()
        }

        fun submitAdaptiveTriggers(triggers: AdaptiveTriggers) {
            if (closed) return
            pendingAdaptiveTriggers.set(triggers)
            schedule()
        }

        private fun schedule() {
            if (closed) return
            // A stable runnable lets the worker keep only this device's latest state.
            handler.backgroundThreadHandler.removeCallbacks(runnable)
            if (!handler.backgroundThreadHandler.post(runnable)) {
                pendingBase.set(null)
                pendingTriggers.set(null)
                pendingAdaptiveTriggers.set(null)
            }
        }

        fun close() {
            closed = true
            pendingBase.set(null)
            pendingTriggers.set(null)
            pendingAdaptiveTriggers.set(null)
            handler.backgroundThreadHandler.removeCallbacks(runnable)
        }
    }

    private val usbRumbleOutputsLock = Any()
    private val usbRumbleOutputs = mutableMapOf<Int, UsbRumbleOutput>()

    @TargetApi(31)
    fun hasDualAmplitudeControlledRumbleVibrators(vm: VibratorManager): Boolean {
        val vibratorIds = vm.vibratorIds

        // There must be exactly 2 vibrators on this device
        if (vibratorIds.size != 2) {
            return false
        }

        // Both vibrators must have amplitude control
        for (vid in vibratorIds) {
            if (!vm.getVibrator(vid).hasAmplitudeControl()) {
                return false
            }
        }

        return true
    }

    // This must only be called if hasDualAmplitudeControlledRumbleVibrators() is true!
    @TargetApi(31)
    private fun rumbleDualVibrators(vm: VibratorManager, lowFreqMotor: Short, highFreqMotor: Short) {
        // Normalize motor values to 0-255 amplitudes for VibrationManager
        val highAmp = (highFreqMotor.toInt() shr 8) and 0xFF
        val lowAmp = (lowFreqMotor.toInt() shr 8) and 0xFF

        // If they're both zero, we can just call cancel().
        if (lowAmp == 0 && highAmp == 0) {
            vm.cancel()
            return
        }

        // There's no documentation that states that vibrators for FF_RUMBLE input devices will
        // always be enumerated in this order, but it seems consistent between Xbox Series X (USB),
        // PS3 (USB), and PS4 (USB+BT) controllers on Android 12 Beta 3.
        val vibratorIds = vm.vibratorIds
        val vibratorAmplitudes = intArrayOf(highAmp, lowAmp)

        val combo = CombinedVibration.startParallel()

        for (i in vibratorIds.indices) {
            // It's illegal to create a VibrationEffect with an amplitude of 0.
            // Simply excluding that vibrator from our ParallelCombination will turn it off.
            if (vibratorAmplitudes[i] != 0) {
                combo.addVibrator(vibratorIds[i], VibrationEffect.createOneShot(60000, vibratorAmplitudes[i]))
            }
        }

        val vibrationAttributes = VibrationAttributes.Builder()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrationAttributes.setUsage(VibrationAttributes.USAGE_MEDIA)
        }

        vm.vibrate(combo.combine(), vibrationAttributes.build())
    }

    @TargetApi(31)
    fun hasQuadAmplitudeControlledRumbleVibrators(vm: VibratorManager): Boolean {
        val vibratorIds = vm.vibratorIds

        // There must be exactly 4 vibrators on this device
        if (vibratorIds.size != 4) {
            return false
        }

        // All vibrators must have amplitude control
        for (vid in vibratorIds) {
            if (!vm.getVibrator(vid).hasAmplitudeControl()) {
                return false
            }
        }

        return true
    }

    // This must only be called if hasQuadAmplitudeControlledRumbleVibrators() is true!
    @TargetApi(31)
    private fun rumbleQuadVibrators(vm: VibratorManager, lowFreqMotor: Short, highFreqMotor: Short, leftTrigger: Short, rightTrigger: Short) {
        // Normalize motor values to 0-255 amplitudes for VibrationManager
        val highAmp = (highFreqMotor.toInt() shr 8) and 0xFF
        val lowAmp = (lowFreqMotor.toInt() shr 8) and 0xFF
        val ltAmp = (leftTrigger.toInt() shr 8) and 0xFF
        val rtAmp = (rightTrigger.toInt() shr 8) and 0xFF

        // If they're all zero, we can just call cancel().
        if (lowAmp == 0 && highAmp == 0 && ltAmp == 0 && rtAmp == 0) {
            vm.cancel()
            return
        }

        // This is a guess based upon the behavior of FF_RUMBLE, but untested due to lack of Linux
        // support for trigger rumble!
        val vibratorIds = vm.vibratorIds
        val vibratorAmplitudes = intArrayOf(highAmp, lowAmp, ltAmp, rtAmp)

        val combo = CombinedVibration.startParallel()

        for (i in vibratorIds.indices) {
            // It's illegal to create a VibrationEffect with an amplitude of 0.
            // Simply excluding that vibrator from our ParallelCombination will turn it off.
            if (vibratorAmplitudes[i] != 0) {
                combo.addVibrator(vibratorIds[i], VibrationEffect.createOneShot(60000, vibratorAmplitudes[i]))
            }
        }

        val vibrationAttributes = VibrationAttributes.Builder()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrationAttributes.setUsage(VibrationAttributes.USAGE_MEDIA)
        }

        vm.vibrate(combo.combine(), vibrationAttributes.build())
    }

    fun rumbleSingleVibrator(
        vibrator: Vibrator = handler.deviceVibrator,
        lowFreqMotor: Short,
        highFreqMotor: Short,
        durationMs: Long = 60_000L
    ) {
        // Since we can only use a single amplitude value, compute the desired amplitude with the
        // shared single-motor fold (the one place that owns those weights).
        // NB: This value is now 0-255 as required by VibrationEffect.
        val simulatedAmplitude = SingleMotorRumbleFold.amplitude(lowFreqMotor, highFreqMotor)
        vibrateSingleAmplitude(vibrator, simulatedAmplitude, durationMs)
    }

    fun vibrateSingleAmplitude(
        vibrator: Vibrator = handler.deviceVibrator,
        amplitude: Int,
        durationMs: Long = 60_000L
    ) {
        val safeAmplitude = amplitude.coerceIn(0, 255)
        if (safeAmplitude == 0) {
            // This case is easy - just cancel the current effect and get out.
            // NB: We cannot simply check lowFreqMotor == highFreqMotor == 0
            // because our simulatedAmplitude could be 0 even though our inputs
            // are not (ex: lowFreqMotor == 0 && highFreqMotor == 1).
            vibrator.cancel()
            return
        }

        // Attempt to use amplitude-based control if we're on Oreo and the device
        // supports amplitude-based vibration control.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (vibrator.hasAmplitudeControl()) {
                val effect = VibrationEffect.createOneShot(durationMs, safeAmplitude)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val vibrationAttributes = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_MEDIA)
                        .build()
                    vibrator.vibrate(effect, vibrationAttributes)
                } else {
                    val audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .build()
                    vibrator.vibrate(effect, audioAttributes)
                }
                return
            }
        }

        // If we reach this point, we don't have amplitude controls available, so
        // we must emulate it by PWMing the vibration. Ick.
        val timings = finitePwmWaveform(safeAmplitude, durationMs)
        vibratePwmWaveform(vibrator, timings)
    }

    private fun finitePwmWaveform(amplitude: Int, durationMs: Long): LongArray {
        val onTime = ((amplitude / 255.0) * PWM_PERIOD_MS).toLong().coerceAtLeast(1L)
        val offTime = PWM_PERIOD_MS - onTime
        val cycleCount = ((durationMs + PWM_PERIOD_MS - 1L) / PWM_PERIOD_MS)
            .toInt()
            .coerceAtLeast(1)
        val timings = LongArray(cycleCount * 2 + 1)
        var remainingMs = durationMs
        for (cycle in 0 until cycleCount) {
            val cycleOnTime = minOf(onTime, remainingMs)
            remainingMs -= cycleOnTime
            val cycleOffTime = minOf(offTime, remainingMs)
            remainingMs -= cycleOffTime
            timings[cycle * 2 + 1] = cycleOnTime
            timings[cycle * 2 + 2] = cycleOffTime
        }
        return timings
    }

    private fun vibratePwmWaveform(vibrator: Vibrator, timings: LongArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val vibrationAttributes = VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_MEDIA)
                .build()
            vibrator.vibrate(
                VibrationEffect.createWaveform(timings, -1),
                vibrationAttributes
            )
        } else {
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .build()
            @Suppress("DEPRECATION")
            vibrator.vibrate(timings, -1, audioAttributes)
        }
    }

    private fun usbRumbleOutput(device: AbstractController): UsbRumbleOutput =
        synchronized(usbRumbleOutputsLock) {
            val controllerId = device.getControllerId()
            val existing = usbRumbleOutputs[controllerId]
            if (existing?.device === device) {
                existing
            } else {
                existing?.close()
                UsbRumbleOutput(device).also { usbRumbleOutputs[controllerId] = it }
            }
        }

    internal fun forgetUsbDevice(device: AbstractController) {
        val output = synchronized(usbRumbleOutputsLock) {
            val controllerId = device.getControllerId()
            usbRumbleOutputs[controllerId]
                ?.takeIf { it.device === device }
                ?.also { usbRumbleOutputs.remove(controllerId) }
        }
        output?.close()
    }

    fun handleRumble(
        controllerNumber: Short,
        lowFreqMotor: Short,
        highFreqMotor: Short
    ) {
        if (handler.stopped) {
            return
        }

        for (i in 0 until handler.inputDeviceContexts.size()) {
            val deviceContext = handler.inputDeviceContexts.valueAt(i)
            if (!handler.isContextUsable(deviceContext)) continue

            if (handler.prefConfig.multiController && !deviceContext.assignedControllerNumber) {
                continue
            }

            if (deviceContext.controllerNumber == controllerNumber) {
                deviceContext.lowFreqMotor = lowFreqMotor
                deviceContext.highFreqMotor = highFreqMotor

                if (deviceContext.directDualSenseBluetoothOutput?.updateRumble(
                        lowFreqMotor,
                        highFreqMotor
                    ) == true
                ) {
                    continue
                }
                rumbleWithAndroidApis(deviceContext)
            }
        }

        for (deviceContext in handler.driverControllerContexts.values) {
            if (!handler.isContextUsable(deviceContext)) continue

            if (handler.prefConfig.multiController && !deviceContext.assignedControllerNumber) {
                continue
            }

            if (deviceContext.controllerNumber == controllerNumber) {
                val device = deviceContext.device ?: continue
                val capabilities = device.capabilities.toInt()
                if (capabilities and MoonBridge.LI_CCAP_RUMBLE.toInt() != 0) {
                    usbRumbleOutput(device).submitBase(BaseRumble(lowFreqMotor, highFreqMotor))
                }
            }
        }
    }

    internal fun handleDirectBluetoothSendFailure(deviceContext: InputDeviceContext) {
        if (handler.stopped || deviceContext.lowFreqMotor.toInt() == 0 &&
            deviceContext.highFreqMotor.toInt() == 0
        ) {
            return
        }
        rumbleWithAndroidApis(deviceContext)
    }

    private fun rumbleWithAndroidApis(deviceContext: InputDeviceContext) {
        // Prefer the documented Android 12 API which can address both controller motors.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && deviceContext.vibratorManager != null) {
            if (deviceContext.quadVibrators) {
                rumbleQuadVibrators(
                    deviceContext.vibratorManager!!,
                    deviceContext.lowFreqMotor, deviceContext.highFreqMotor,
                    deviceContext.leftTriggerMotor, deviceContext.rightTriggerMotor
                )
            } else {
                rumbleDualVibrators(
                    deviceContext.vibratorManager!!,
                    deviceContext.lowFreqMotor, deviceContext.highFreqMotor
                )
            }
        } else if (!handler.sceManager.rumble(
                deviceContext.inputDevice,
                deviceContext.lowFreqMotor.toInt(),
                deviceContext.highFreqMotor.toInt()
            )) {
            deviceContext.vibrator?.let { vibrator ->
                rumbleSingleVibrator(
                    vibrator,
                    deviceContext.lowFreqMotor,
                    deviceContext.highFreqMotor
                )
            }
        }
    }

    fun handleRumbleTriggers(controllerNumber: Short, leftTrigger: Short, rightTrigger: Short) {
        if (handler.stopped) {
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (i in 0 until handler.inputDeviceContexts.size()) {
                val deviceContext = handler.inputDeviceContexts.valueAt(i)
                if (!handler.isContextUsable(deviceContext)) continue

                if (handler.prefConfig.multiController && !deviceContext.assignedControllerNumber) {
                    continue
                }

                if (deviceContext.controllerNumber == controllerNumber) {
                    deviceContext.leftTriggerMotor = leftTrigger
                    deviceContext.rightTriggerMotor = rightTrigger

                    if (deviceContext.directDualSenseBluetoothOutput?.updateTriggerRumble(
                            leftTrigger,
                            rightTrigger
                        ) == true
                    ) {
                        continue
                    }

                    if (deviceContext.quadVibrators) {
                        rumbleQuadVibrators(
                            deviceContext.vibratorManager!!,
                            deviceContext.lowFreqMotor, deviceContext.highFreqMotor,
                            deviceContext.leftTriggerMotor, deviceContext.rightTriggerMotor
                        )
                    }
                }
            }
        }

        for (deviceContext in handler.driverControllerContexts.values) {
            if (!handler.isContextUsable(deviceContext)) continue

            if (handler.prefConfig.multiController && !deviceContext.assignedControllerNumber) {
                continue
            }

            if (deviceContext.controllerNumber == controllerNumber) {
                val device = deviceContext.device ?: continue
                val capabilities = device.capabilities.toInt()
                if (capabilities and MoonBridge.LI_CCAP_TRIGGER_RUMBLE.toInt() != 0) {
                    usbRumbleOutput(device).submitTriggers(
                        TriggerRumble(leftTrigger, rightTrigger)
                    )
                }
            }
        }
    }

    fun handleAdaptiveTriggers(
        controllerNumber: Short,
        eventFlags: Byte,
        typeLeft: Byte,
        typeRight: Byte,
        left: ByteArray,
        right: ByteArray
    ) {
        if (handler.stopped ||
            left.size != DualSenseAdaptiveTriggerEffect.PAYLOAD_SIZE ||
            right.size != DualSenseAdaptiveTriggerEffect.PAYLOAD_SIZE
        ) {
            return
        }

        // Callers hand off exclusive payload snapshots, so queue them as-is for the
        // USB output worker, which only reads them.
        val triggers = AdaptiveTriggers(eventFlags, typeLeft, typeRight, left, right)
        for (i in 0 until handler.inputDeviceContexts.size()) {
            val deviceContext = handler.inputDeviceContexts.valueAt(i)
            if (!handler.isContextUsable(deviceContext)) continue
            if (handler.prefConfig.multiController && !deviceContext.assignedControllerNumber) {
                continue
            }
            if (deviceContext.controllerNumber == controllerNumber) {
                if (eventFlags.toInt() and DualSenseAdaptiveTriggerEffect.PLAYER_LED_FLAG != 0 &&
                    left.isNotEmpty()
                ) {
                    deviceContext.directDualSenseBluetoothOutput
                        ?.updatePlayerLeds(left[0].toInt() and 0x1F)
                }
                deviceContext.directDualSenseBluetoothOutput?.updateAdaptiveTriggers(
                    eventFlags,
                    typeLeft,
                    typeRight,
                    left,
                    right
                )
            }
        }
        for (deviceContext in handler.driverControllerContexts.values) {
            if (!handler.isContextUsable(deviceContext)) continue
            if (handler.prefConfig.multiController && !deviceContext.assignedControllerNumber) {
                continue
            }
            if (deviceContext.controllerNumber == controllerNumber) {
                val device = deviceContext.device ?: continue
                if (device.supportsAdaptiveTriggers) {
                    usbRumbleOutput(device).submitAdaptiveTriggers(triggers)
                }
            }
        }
    }

    fun clearAdaptiveTriggers(controllerNumber: Short) {
        handleAdaptiveTriggers(
            controllerNumber,
            DualSenseAdaptiveTriggerEffect.BOTH_FLAGS.toByte(),
            DualSenseAdaptiveTriggerEffect.TYPE_OFF,
            DualSenseAdaptiveTriggerEffect.TYPE_OFF,
            ByteArray(DualSenseAdaptiveTriggerEffect.PAYLOAD_SIZE),
            ByteArray(DualSenseAdaptiveTriggerEffect.PAYLOAD_SIZE)
        )
    }

    fun handleSetControllerLED(controllerNumber: Short, r: Byte, g: Byte, b: Byte) {
        if (handler.stopped) {
            return
        }

        for (deviceContext in handler.driverControllerContexts.values) {
            if (!handler.isContextUsable(deviceContext)) continue
            if (handler.prefConfig.multiController && !deviceContext.assignedControllerNumber) {
                continue
            }
            if (deviceContext.controllerNumber == controllerNumber) {
                deviceContext.device?.let { device ->
                    // Post to the background thread: USB transfers can block and this
                    // arrives on the common-c callback thread.
                    handler.backgroundThreadHandler.post {
                        if (handler.isContextUsable(deviceContext)) device.setControllerLED(r, g, b)
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            for (i in 0 until handler.inputDeviceContexts.size()) {
                val deviceContext = handler.inputDeviceContexts.valueAt(i)
                if (!handler.isContextUsable(deviceContext)) continue

                if (deviceContext.controllerNumber == controllerNumber &&
                    deviceContext.directDualSenseBluetoothOutput?.updateLightbar(r, g, b) == true
                ) {
                    continue
                }

                // Ignore input devices without an RGB LED
                if (deviceContext.controllerNumber == controllerNumber && deviceContext.hasRgbLed) {
                    // The lock keeps this open/request from interleaving with the main
                    // thread transferring the session in migrateContext() or closing it
                    // in destroy(). updateLightbar() above stays outside: it's a blocking
                    // BT/USB write that must not stall the main thread behind this lock.
                    synchronized(handler.lightsSessionLock) {
                        // This context was read from the map before the lock was taken,
                        // so re-validate it: the main thread may have migrated it
                        // (onInputDeviceChanged), removed it (onInputDeviceRemoved),
                        // or torn the handler down while we waited. Opening a session on
                        // a stale context would leak it with nothing left to close it.
                        if (!handler.isContextUsable(deviceContext) ||
                            handler.inputDeviceContexts.get(deviceContext.id) !== deviceContext
                        ) {
                            return@synchronized
                        }
                        try {
                            // Create a new light session if one doesn't already exist
                            if (deviceContext.lightsSession == null) {
                                deviceContext.lightsSession = deviceContext.inputDevice!!.lightsManager.openSession()
                            }

                            // Convert the RGB components into the integer value that LightState uses
                            val argbValue = 0xFF000000.toInt() or
                                    ((r.toInt() shl 16) and 0xFF0000) or
                                    ((g.toInt() shl 8) and 0xFF00) or
                                    (b.toInt() and 0xFF)
                            val lightState = LightState.Builder().setColor(argbValue).build()

                            // Set the RGB value for each RGB-controllable LED on the device
                            val lightsRequestBuilder = LightsRequest.Builder()
                            for (light in deviceContext.inputDevice!!.lightsManager.lights) {
                                if (light.hasRgbControl()) {
                                    lightsRequestBuilder.addLight(light, lightState)
                                }
                            }

                            // Apply the LED changes
                            deviceContext.lightsSession!!.requestLights(lightsRequestBuilder.build())
                        } catch (e: Exception) {
                            // openSession()/requestLights() are Binder calls into
                            // system_server, which some OEM ROMs crash server-side during
                            // device re-enumeration. Drop the session so the next command
                            // starts over instead of killing the callback thread.
                            LimeLog.warning("Failed to update RGB LED: $e")
                            val failedSession = deviceContext.lightsSession
                            deviceContext.lightsSession = null
                            try {
                                failedSession?.close()
                            } catch (ignored: Exception) {
                            }
                        }
                    }
                }
            }
        }
    }

    // Only called on the controller background thread, not from a Binder callback.
    @TargetApi(31)
    fun sendControllerBatteryPacket(context: InputDeviceContext) {
        if (!handler.isContextUsable(context) || !context.controllerArrival.isReported) return
        val inputDevice = context.inputDevice ?: return
        if (!handler.sceManager.isRecognizedDevice(inputDevice)) return

        // SCE may disconnect while reading the snapshot. A failed optional
        // telemetry read must not crash the session or invent a battery level.
        val batteryPercentage: Int
        val connectionType: SceConnectionType
        val chargingState: SceChargingState
        try {
            batteryPercentage = handler.sceManager.getBatteryPercentage(inputDevice)
            connectionType = handler.sceManager.getConnectionType(inputDevice)
            chargingState = handler.sceManager.getChargingState(inputDevice)
        } catch (e: RuntimeException) {
            LimeLog.warning("Failed to read SHIELD battery state: $e")
            return
        }
        if (batteryPercentage !in 0..100 && connectionType == SceConnectionType.UNKNOWN &&
            chargingState == SceChargingState.UNKNOWN) return
        val currentBatteryCapacity = if (batteryPercentage !in 0..100) {
            Float.NaN
        } else {
            batteryPercentage / 100f
        }

        // We can make some assumptions about charge state based on the connection type
        val currentBatteryStatus = if (connectionType == SceConnectionType.WIRED || connectionType == SceConnectionType.BOTH) {
            if (batteryPercentage == 100) {
                BatteryState.STATUS_FULL
            } else if (chargingState == SceChargingState.NOT_CHARGING) {
                BatteryState.STATUS_NOT_CHARGING
            } else {
                BatteryState.STATUS_CHARGING
            }
        } else if (connectionType == SceConnectionType.WIRELESS) {
            if (chargingState == SceChargingState.CHARGING) {
                BatteryState.STATUS_CHARGING
            } else {
                BatteryState.STATUS_DISCHARGING
            }
        } else {
            // If connection type is unknown, just use the charge state
            if (batteryPercentage == 100) {
                BatteryState.STATUS_FULL
            } else if (chargingState == SceChargingState.NOT_CHARGING) {
                BatteryState.STATUS_DISCHARGING
            } else if (chargingState == SceChargingState.CHARGING) {
                BatteryState.STATUS_CHARGING
            } else {
                BatteryState.STATUS_UNKNOWN
            }
        }

        // Revalidate the live slot after Binder calls, without holding an input
        // lock during those calls. Serialize the send with arrival/removal.
        handler.withControllerInputLock {
            if (!handler.isContextUsable(context) || !context.assignedControllerNumber ||
                !context.controllerArrival.isReported || !handler.isControllerSlotEnabled(context.controllerNumber) ||
                handler.inputDeviceContextSnapshot.none { it === context } ||
                !handler.sceManager.isRecognizedDevice(inputDevice)) return@withControllerInputLock

            if (currentBatteryStatus != context.lastReportedBatteryStatus ||
                !areBatteryCapacitiesEqual(currentBatteryCapacity, context.lastReportedBatteryCapacity)
            ) {
                val state: Byte = when (currentBatteryStatus) {
                    BatteryState.STATUS_UNKNOWN -> MoonBridge.LI_BATTERY_STATE_UNKNOWN
                    BatteryState.STATUS_CHARGING -> MoonBridge.LI_BATTERY_STATE_CHARGING
                    BatteryState.STATUS_DISCHARGING -> MoonBridge.LI_BATTERY_STATE_DISCHARGING
                    BatteryState.STATUS_NOT_CHARGING -> MoonBridge.LI_BATTERY_STATE_NOT_CHARGING
                    BatteryState.STATUS_FULL -> MoonBridge.LI_BATTERY_STATE_FULL
                    else -> return@withControllerInputLock
                }

                val percentage: Byte = if (currentBatteryCapacity.isNaN()) {
                    MoonBridge.LI_BATTERY_PERCENTAGE_UNKNOWN
                } else {
                    (currentBatteryCapacity * 100).toInt().toByte()
                }

                if (handler.conn.sendControllerBatteryEvent(context.controllerNumber.toByte(), state, percentage) == 0) {
                    context.lastReportedBatteryStatus = currentBatteryStatus
                    context.lastReportedBatteryCapacity = currentBatteryCapacity
                }
            }
        }
    }

    companion object {
        private const val PWM_PERIOD_MS = 20L

        fun supportsDeviceDetailTick(vibrator: Vibrator): Boolean =
            Build.VERSION.SDK_INT >= 30 && vibrator.hasVibrator() && try {
                vibrator.areEffectsSupported(VibrationEffect.EFFECT_TICK).firstOrNull() ==
                    Vibrator.VIBRATION_EFFECT_SUPPORT_YES
            } catch (_: RuntimeException) { false }

        fun areBatteryCapacitiesEqual(first: Float, second: Float): Boolean {
            // With no NaNs involved, it is a simple equality comparison.
            if (!first.isNaN() && !second.isNaN()) {
                return first == second
            } else {
                // If we have a NaN in one or both positions, compare NaN-ness instead.
                // Equality comparisons will always return false for NaN.
                return first.isNaN() == second.isNaN()
            }
        }
    }
}
