package com.limelight.binding.input

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.os.Looper
import android.view.KeyEvent
import android.view.Surface

import com.limelight.LimeLog
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.PreferenceConfiguration

/** Outcome of applying a device-gyro listener request. */
internal enum class DeviceGyroRegistrationResult {
    APPLIED,
    UNAVAILABLE,
    RETRYABLE_FAILURE,
}

/** Which local assistant, if any, consumes controller 0's gyroscope. */
enum class GyroAssistantMode {
    OFF,
    RIGHT_STICK,
    MOUSE;

    companion object {
        /** The only place that interprets the two mutually exclusive persisted flags. */
        fun from(prefConfig: PreferenceConfiguration): GyroAssistantMode = when {
            prefConfig.gyroToMouse -> MOUSE
            prefConfig.gyroToRightStick -> RIGHT_STICK
            else -> OFF
        }
    }
}

/**
 * 陀螺仪相关功能管理器
 * 处理陀螺仪到鼠标映射、陀螺仪到右摇杆映射、传感器注册与保持激活逻辑
 *
 * 源与监听器变更由主线程处理；最终体感效果通过控制器输入锁与切源串行化。
 */
class ControllerGyroManager(private val handler: ControllerHandler) {

    /** Where controller 0's gyro samples currently come from. */
    private enum class GyroSource {
        /** Nothing registered for an assistant; host demand owns the sensor. */
        NONE,
        /** Controller 0's own Android InputDevice sensor. */
        INPUT_DEVICE,
        /** A USB driver controller that pushes samples through its own callback. */
        DRIVER,
        /** The built-in device gyroscope, registered on defaultContext. */
        DEVICE,
    }

    companion object {
        const val TRIGGER_ACTIVATE_THRESHOLD = 0.2f
        const val GYRO_ACTIVATION_ALWAYS = -1000
    }

    // Gyro-to-mouse accumulator (sub-pixel remainder)
    @Volatile var gyroMouseRemainX = 0f
    @Volatile var gyroMouseRemainY = 0f
    @Volatile var gyroMouseLastTimestamp = 0L

    private val controllerGyroLivenessTracker = ControllerGyroLivenessTracker()
    private val controllerGyroDemand = ControllerGyroDemandState()

    @Volatile private var activeSource = GyroSource.NONE
        set(value) = handler.withControllerInputLock {
            if (field != value && (field == GyroSource.DEVICE || value == GyroSource.DEVICE)) {
                // Invalidate the old gyro tail before the new source can submit. Accel is independent.
                handler.motionSender.pauseGyro(0)
                gyroMouseLastTimestamp = 0
                gyroMouseRemainX = 0f
                gyroMouseRemainY = 0f
                flushRightStickFusion { it.controllerNumber.toInt() == 0 }
            }
            field = value
        }
    /** Android input device IDs whose gyro proved unusable, kept until the device disappears. */
    private val rejectedInputDeviceIds = mutableSetOf<Int>()
    /** Set when controller 0's USB driver gyro proved unusable. */
    private var driverGyroRejected = false
    /** Bumped when the controller-0 source changes, to drop stale async fallback work. */
    @Volatile private var sourceGeneration = 0L
    private var deviceGyroRetryAvailable = true


    fun applyGyroToMouse(wx: Float, wy: Float, timestamp: Long) {
        if (gyroMouseLastTimestamp == 0L) {
            gyroMouseLastTimestamp = timestamp
            return
        }
        var dt = (timestamp - gyroMouseLastTimestamp) * 1e-9f
        gyroMouseLastTimestamp = timestamp
        // Clamp dt to avoid huge jumps after sensor pauses (e.g. app backgrounded)
        if (dt > 0.05f) dt = 0.05f

        // sensitivity: pixels per radian. gyroSensitivityMultiplier scales it.
        val sensitivity = 800f * handler.prefConfig.gyroSensitivityMultiplier

        var deltaX = wx * dt * sensitivity
        var deltaY = wy * dt * sensitivity

        if (handler.prefConfig.gyroInvertXAxis) deltaX = -deltaX
        if (handler.prefConfig.gyroInvertYAxis) deltaY = -deltaY

        // Accumulate sub-pixel remainder to avoid truncation at slow speeds
        gyroMouseRemainX += deltaX
        gyroMouseRemainY += deltaY

        val sendX = gyroMouseRemainX.toInt().toShort()
        val sendY = gyroMouseRemainY.toInt().toShort()
        if (sendX.toInt() != 0) gyroMouseRemainX -= sendX
        if (sendY.toInt() != 0) gyroMouseRemainY -= sendY

        if (sendX.toInt() != 0 || sendY.toInt() != 0) {
            handler.conn.sendMouseMove(sendX, sendY)
        }
    }

    fun applyGyroToRightStick(controllerNumber: Short, gyroXDegPerSec: Float, gyroYDegPerSec: Float) {
        if (!isRightStickMode || !isGyroHoldActiveFor(controllerNumber)) return
        val targetContext = findControllerContext(controllerNumber) ?: return
        applyGyroToRightStick(targetContext, gyroXDegPerSec, gyroYDegPerSec, ControllerRightStick.GyroScope.SLOT)
    }

    /**
     * Driver callbacks already own their context. Taking it directly keeps this off
     * inputDeviceContexts, which is a SparseArray owned by the main thread.
     */
    internal fun applyGyroToRightStick(
        context: GenericControllerContext,
        gyroXDegPerSec: Float,
        gyroYDegPerSec: Float,
        scope: ControllerRightStick.GyroScope
    ) {
        val effectiveSensitivity = 180.0f / handler.prefConfig.gyroSensitivityMultiplier
        var scaledX = -ControllerHandler.clampFloat(gyroXDegPerSec / effectiveSensitivity, -1.0f, 1.0f)
        var scaledY = ControllerHandler.clampFloat(gyroYDegPerSec / effectiveSensitivity, -1.0f, 1.0f)

        if (handler.prefConfig.gyroInvertXAxis) {
            scaledX = -scaledX
        }
        if (handler.prefConfig.gyroInvertYAxis) {
            scaledY = -scaledY
        }

        context.rightStick.setGyro(
            (scaledX * 0x7FFE).toInt().toShort(),
            (scaledY * 0x7FFE).toInt().toShort(),
            scope
        )
        handler.sendControllerInputPacket(context)
    }

    private fun findControllerContext(controllerNumber: Short): GenericControllerContext? {
        // Unassigned pads use 0 as a placeholder. A sensor event must not assign them.
        for (context in handler.driverControllerContexts.values) {
            if (context.assignedControllerNumber && context.controllerNumber == controllerNumber) return context
        }
        for (context in handler.inputDeviceContextSnapshot) {
            if (context.assignedControllerNumber && context.controllerNumber == controllerNumber) return context
        }

        // 控制器0的默认上下文回退
        if (controllerNumber.toInt() == 0) {
            return handler.defaultContext
        }

        return null
    }

    val assistantMode: GyroAssistantMode
        get() = GyroAssistantMode.from(handler.prefConfig)

    val isRightStickMode: Boolean
        get() = assistantMode == GyroAssistantMode.RIGHT_STICK

    val isMouseMode: Boolean
        get() = assistantMode == GyroAssistantMode.MOUSE

    fun setActivationKey(keyCode: Int) {
        handler.withControllerInputLock {
            handler.prefConfig.gyroActivationKeyCode = keyCode
            recomputeGyroHoldForAllContexts()
        }
    }

    fun setAssistantMode(mode: GyroAssistantMode) {
        handler.withControllerInputLock {
            val previousMode = assistantMode
            if (previousMode == GyroAssistantMode.RIGHT_STICK && mode != previousMode) {
                // Otherwise the host keeps the last fused deflection until some other axis event.
                flushRightStickFusion { true }
            }

            beginNewSourceLifecycle()
            // Storing the mode as two flags keeps the persisted format, but only here.
            handler.prefConfig.gyroToMouse = mode == GyroAssistantMode.MOUSE
            handler.prefConfig.gyroToRightStick = mode == GyroAssistantMode.RIGHT_STICK
            updateAssistantDemand()
            gyroMouseRemainX = 0f
            gyroMouseRemainY = 0f
            gyroMouseLastTimestamp = 0

            recomputeGyroHoldForAllContexts()
        }
        applySource(resolveSource())
    }

    /**
     * The trigger and gyro can belong to different devices sharing a slot. Clear every
     * contribution before publishing, since each packet merges the entire slot.
     * Called under the controller input lock.
     */
    private inline fun flushRightStickFusion(publish: Boolean = true, shouldClear: (GenericControllerContext) -> Boolean) {
        val changed = mutableListOf<GenericControllerContext>()
        for (context in allGyroContexts()) {
            if (!shouldClear(context)) continue
            if (context.rightStick.clearGyro() && publish && context.assignedControllerNumber) {
                changed.add(context)
            }
        }
        changed.distinctBy { it.controllerNumber to it.mouseEmulationActive }
            .forEach(handler::sendControllerInputPacket)
    }

    /**
     * Controller 0's Android InputDevice contexts. Enumerated-but-unassigned devices also
     * report controller number 0, so they must not be mistaken for the real slot owner.
     */
    private fun controller0InputContexts(): List<InputDeviceContext> =
        (0 until handler.inputDeviceContexts.size())
            .map { handler.inputDeviceContexts.valueAt(it) }
            .filter {
                it.controllerNumber.toInt() == 0 &&
                    (it.assignedControllerNumber || it.controllerGyroRoutingParticipated)
            }

    /**
     * A gamepad often enumerates as several InputDevices sharing controller 0, and device IDs
     * are reassigned on every reconnect, so pick by capability rather than by ordering.
     */
    private fun controller0InputContextWithGyro(): InputDeviceContext? =
        controller0InputContexts().sortedBy { if (handler.joyConSupport.preferMotionSource(it)) 0 else 1 }.firstOrNull {
            val deviceId = it.inputDevice?.id
            (deviceId == null || deviceId !in rejectedInputDeviceIds) &&
                it.sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
        }

    private fun controller0DriverContext(): DriverControllerContext? =
        handler.driverControllerContexts.values.firstOrNull { it.controllerNumber.toInt() == 0 }

    /** Decide which source should feed the assistant. Pure: performs no registration. */
    private fun resolveSource(): GyroSource {
        if (assistantMode == GyroAssistantMode.OFF) return GyroSource.NONE

        if (controller0InputContexts().isNotEmpty()) {
            return if (controller0InputContextWithGyro() != null) {
                GyroSource.INPUT_DEVICE
            } else {
                GyroSource.DEVICE
            }
        }

        val driverContext = controller0DriverContext()
        if (driverContext != null) {
            val hasDriverGyro = !driverGyroRejected && driverContext.device?.let {
                (it.capabilities.toInt() and MoonBridge.LI_CCAP_GYRO.toInt()) != 0
            } == true
            return if (hasDriverGyro) GyroSource.DRIVER else GyroSource.DEVICE
        }

        // Nothing owns slot 0. The on-screen controller writes into defaultContext too,
        // so the device gyroscope is always the right target here.
        return GyroSource.DEVICE
    }

    /** Make [source] the only registered gyro source for controller 0. */
    private fun applySource(source: GyroSource) {
        when (source) {
            GyroSource.NONE -> releaseAssistantSource()

            GyroSource.INPUT_DEVICE -> {
                registerDeviceGyroForDefaultContext(false)
                activeSource = GyroSource.INPUT_DEVICE
                controller0InputContextWithGyro()?.let {
                    handler.backgroundThreadHandler.removeCallbacks(it.enableSensorRunnable)
                }
                handler.handleSetMotionEventState(
                    0.toShort(),
                    MoonBridge.LI_MOTION_TYPE_GYRO,
                    controllerGyroDemand.effectiveReportRateHz,
                    isHostRequest = false
                )
            }

            GyroSource.DRIVER -> {
                registerDeviceGyroForDefaultContext(false)
                activeSource = GyroSource.DRIVER
            }

            GyroSource.DEVICE -> {
                val result = registerDeviceGyroForDefaultContext(
                    enable = true,
                    allowWhenControllerPresent = true,
                    reportRateHz = controllerGyroDemand.effectiveReportRateHz
                )
                if (result == DeviceGyroRegistrationResult.APPLIED) {
                    activeSource = GyroSource.DEVICE
                    unregisterController0InputListeners()
                } else {
                    LimeLog.warning("Device gyroscope unavailable for controller 0 ($result)")
                }
            }
        }
    }

    /** Assistant is off: hand controller 0's sensor back to whatever the host asked for. */
    private fun releaseAssistantSource() {
        val servedByDeviceGyro = activeSource == GyroSource.DEVICE
        val hostReportRateHz = controllerGyroDemand.hostReportRateHz
        if (servedByDeviceGyro) {
            if (hostReportRateHz.toInt() == 0) {
                activeSource = GyroSource.NONE
                registerDeviceGyroForDefaultContext(false)
                return
            }
            registerDeviceGyroForDefaultContext(
                enable = true,
                allowWhenControllerPresent = true,
                reportRateHz = controllerGyroDemand.effectiveReportRateHz
            )
            return
        }

        activeSource = GyroSource.NONE
        registerDeviceGyroForDefaultContext(false)
        handler.handleSetMotionEventState(
            0.toShort(),
            MoonBridge.LI_MOTION_TYPE_GYRO,
            hostReportRateHz,
            isHostRequest = false
        )
    }

    /** Drop Android InputDevice gyro listeners for controller 0, keeping their stored rate. */
    private fun unregisterController0InputListeners() {
        for (context in controller0InputContexts()) {
            handler.unregisterMotionListener(context, MoonBridge.LI_MOTION_TYPE_GYRO)
        }
    }

    /**
     * Observe physical-controller gyro samples before they are routed to an assistant
     * or forwarded to the host. This is shared by Android sensors and custom drivers.
     */
    fun onControllerGyroSample(
        x: Float,
        y: Float,
        z: Float,
        controllerNumber: Short,
        timestampNanos: Long
    ) {
        if (controllerNumber.toInt() != 0) return
        if (activeSource == GyroSource.DEVICE) return
        if (!isDeviceGyroFallbackAllowed()) return

        val generation = sourceGeneration
        if (!controllerGyroLivenessTracker.onSample(x, y, z, timestampNanos)) {
            return
        }

        handler.mainThreadHandler.post {
            if (handler.stopped || generation != sourceGeneration) return@post
            if (activeSource == GyroSource.DEVICE) return@post
            if (!isDeviceGyroFallbackAllowed()) return@post

            rejectControllerSensor("is reporting only zero samples")
        }
    }

    /**
     * Controller 0's own sensor is unusable. Pin the demand to the device gyroscope, allowing
     * a single retry when the device sensor merely refused this registration attempt.
     */
    private fun rejectControllerSensor(reason: String) {
        val rejectedInputContext = controller0InputContextWithGyro()
        val rejectedDriver = activeSource == GyroSource.DRIVER

        when (
            registerDeviceGyroForDefaultContext(
                enable = true,
                allowWhenControllerPresent = true,
                reportRateHz = controllerGyroDemand.effectiveReportRateHz
            )
        ) {
            DeviceGyroRegistrationResult.APPLIED -> {
                rejectedInputContext?.inputDevice?.id?.let { rejectedInputDeviceIds.add(it) }
                if (rejectedDriver) {
                    driverGyroRejected = true
                }
                activeSource = GyroSource.DEVICE
                unregisterController0InputListeners()
                LimeLog.warning("Controller 0 gyroscope $reason; using device gyroscope")
            }
            DeviceGyroRegistrationResult.RETRYABLE_FAILURE -> {
                if (deviceGyroRetryAvailable) {
                    deviceGyroRetryAvailable = false
                    reopenLivenessDetection()
                    LimeLog.warning("Device gyroscope registration failed; retrying once")
                } else {
                    LimeLog.warning("Device gyroscope retry failed; keeping controller gyroscope")
                }
            }
            DeviceGyroRegistrationResult.UNAVAILABLE ->
                LimeLog.warning("Device gyroscope is unavailable; keeping controller gyroscope")
        }
    }

    private fun isDeviceGyroFallbackAllowed(): Boolean =
        controllerGyroDemand.assistantEnabled ||
            (handler.prefConfig.gamepadMotionSensorsFallbackToDevice &&
                controllerGyroDemand.hostReportRateHz.toInt() != 0)

    /** Controller 0's own sensor refused registration, so move the demand to the device gyro. */
    internal fun onControllerGyroRegistrationFailed(controllerNumber: Short) {
        if (controllerNumber.toInt() != 0 || activeSource == GyroSource.DEVICE) return
        if (!isDeviceGyroFallbackAllowed()) return
        rejectControllerSensor("could not be registered")
    }

    private fun updateAssistantDemand() {
        controllerGyroDemand.updateAssistantEnabled(isAssistantEnabled)
    }

    /** Starts a new source lifecycle with a fresh bounded registration retry. */
    private fun beginNewSourceLifecycle() {
        deviceGyroRetryAvailable = true
        reopenLivenessDetection()
    }

    /** Reopens liveness detection without replenishing the current source's retry budget. */
    private fun reopenLivenessDetection() {
        sourceGeneration++
        controllerGyroLivenessTracker.reset()
    }

    fun isUsingDeviceGyroFallback(controllerNumber: Short): Boolean =
        controllerNumber.toInt() == 0 && activeSource == GyroSource.DEVICE

    /** Controller 0 has exactly one resolved source; other controllers own their own gyro. */
    fun isAssistantSourceFor(controllerNumber: Short): Boolean =
        controllerNumber.toInt() != 0 || activeSource == GyroSource.DRIVER

    /** Gyro state is main-thread owned, but USB driver threads reach these entry points. */
    private fun runOnMainThread(block: () -> Unit) {
        if (Looper.myLooper() === handler.mainThreadHandler.looper) {
            block()
        } else {
            handler.mainThreadHandler.post(block)
        }
    }

    /**
     * Controller 0's owner changed, so the source must be re-resolved. Reachable from a USB
     * driver thread via reportControllerState -> assignControllerNumberIfNeeded.
     */
    fun onController0OwnerChanged(releaseDeviceGyro: Boolean) {
        runOnMainThread {
            if (handler.stopped) return@runOnMainThread
            if (releaseDeviceGyro && isAssistantEnabled &&
                handler.defaultContext.gyroListener != null
            ) {
                registerDeviceGyroForDefaultContext(false)
                LimeLog.info("Physical controller connected, released defaultContext gyro")
            }
            onControllerSourceChanged(0.toShort())
            onSensorsReenabled()
        }
    }

    fun onControllerSourceChanged(controllerNumber: Short) {
        if (controllerNumber.toInt() != 0) return
        runOnMainThread {
            // Each sibling InputDevice of one gamepad reaches this, so rejections may only be
            // dropped when the rejected device itself is gone - not on any source notification.
            pruneRejectedSources()

            if (activeSource == GyroSource.DEVICE) {
                registerDeviceGyroForDefaultContext(false)
            }
            activeSource = GyroSource.NONE
            beginNewSourceLifecycle()
        }
    }

    fun retireController(controllerNumber: Short) {
        if (controllerNumber.toInt() != 0) return
        runOnMainThread {
            controllerGyroDemand.updateHostReportRate(0)
            handler.defaultContext.gyroReportRateHz = 0
            handler.defaultContext.accelReportRateHz = 0
            registerDeviceGyroForDefaultContext(false)
            activeSource = GyroSource.NONE
            beginNewSourceLifecycle()
        }
    }

    /** A reconnected device deserves a fresh evaluation, a still-present one does not. */
    private fun pruneRejectedSources() {
        if (rejectedInputDeviceIds.isNotEmpty()) {
            val presentIds = (0 until handler.inputDeviceContexts.size())
                .mapNotNull { handler.inputDeviceContexts.valueAt(it).inputDevice?.id }
                .toSet()
            rejectedInputDeviceIds.retainAll(presentIds)
        }
        if (driverGyroRejected && controller0DriverContext() == null) {
            driverGyroRejected = false
        }
    }

    /** Route later host enable/disable requests away from a known phantom sensor. */
    fun handleControllerGyroReportRate(
        controllerNumber: Short,
        reportRateHz: Short,
        isHostRequest: Boolean
    ): Boolean {
        if (controllerNumber.toInt() != 0) return false
        if (isHostRequest) {
            controllerGyroDemand.updateHostReportRate(reportRateHz)
        }
        if (!isUsingDeviceGyroFallback(controllerNumber)) return false

        registerDeviceGyroForDefaultContext(
            enable = controllerGyroDemand.shouldSample,
            allowWhenControllerPresent = true,
            reportRateHz = controllerGyroDemand.effectiveReportRateHz
        )
        return true
    }

    /**
     * Combine independent host and assistant demand into the rate used by the
     * physical listener. Controller contexts store this effective sampling rate,
     * while [controllerGyroDemand] remains the source of truth for host demand.
     */
    fun effectiveControllerGyroReportRate(
        controllerNumber: Short,
        requestedReportRateHz: Short
    ): Short {
        if (controllerNumber.toInt() != 0) return requestedReportRateHz
        return if (controllerGyroDemand.shouldSample) {
            controllerGyroDemand.effectiveReportRateHz
        } else {
            0
        }
    }

    // 在系统重新启用传感器时，检查并恢复陀螺仪功能
    fun onSensorsReenabled() {
        runOnMainThread {
            if (handler.stopped) return@runOnMainThread
            if (!handler.isControllerSlotEnabled(0)) {
                registerDeviceGyroForDefaultContext(false)
                activeSource = GyroSource.NONE
                return@runOnMainThread
            }
            // Contexts created or migrated after the assistant was turned on start with a
            // cleared hold flag, so demand and hold must be rebuilt on every restore.
            updateAssistantDemand()

            val mode = assistantMode
            if (mode != GyroAssistantMode.OFF) {
                LimeLog.info("Sensors re-enabled, restoring gyro assistant: $mode")
                handler.withControllerInputLock { recomputeGyroHoldForAllContexts() }
                applySource(resolveSource())
                return@runOnMainThread
            }

            if (controllerGyroDemand.hostReportRateHz.toInt() != 0) {
                LimeLog.info("Sensors re-enabled, restoring host gyroscope request")
                handler.handleSetMotionEventState(
                    0.toShort(),
                    MoonBridge.LI_MOTION_TYPE_GYRO,
                    controllerGyroDemand.hostReportRateHz,
                    isHostRequest = false
                )
            }
        }
    }

    /**
     * 直接在 defaultContext 上注册/注销手机内置陀螺仪。
     * handleSetMotionEventState 只遍历 inputDeviceContexts，defaultContext 不在其中，
     * 所以需要这个专用方法。
     *
     * 注意：通常如果已有物理手柄（controllerNumber=0 的 InputDeviceContext 存在），
     * 则不注册，避免与手柄自身的传感器路径冲突产生双重输入。调用方确认手柄
     * 没有陀螺仪时，可以显式允许设备传感器回退。
     * 启用请求会区分永久不可用和可重试的监听注册失败。
     */
    internal fun registerDeviceGyroForDefaultContext(
        enable: Boolean,
        allowWhenControllerPresent: Boolean = false,
        reportRateHz: Short = 120
    ): DeviceGyroRegistrationResult {
        if (enable) {
            // 如果已有物理手柄占据 controllerNumber=0，不在 defaultContext 上额外注册
            // 手柄的传感器由 handleSetMotionEventState 通过 inputDeviceContexts 管理
            if (!allowWhenControllerPresent) {
                for (i in 0 until handler.inputDeviceContexts.size()) {
                    if (handler.inputDeviceContexts.valueAt(i).controllerNumber.toInt() == 0) {
                        LimeLog.info("Physical controller present, skipping defaultContext gyro registration")
                        return DeviceGyroRegistrationResult.UNAVAILABLE
                    }
                }
                // 同样检查 USB 手柄
                for (context in handler.driverControllerContexts.values) {
                    if (context.controllerNumber.toInt() == 0) {
                        LimeLog.info("USB controller present, skipping defaultContext gyro registration")
                        return DeviceGyroRegistrationResult.UNAVAILABLE
                    }
                }
            }
            if (handler.defaultContext.sensorManager == null) {
                if (handler.deviceSensorManager == null) {
                    LimeLog.warning("deviceSensorManager is null, cannot register gyro on defaultContext")
                    return DeviceGyroRegistrationResult.UNAVAILABLE
                }
                handler.defaultContext.sensorManager = handler.deviceSensorManager
            }
            val sensorManager = handler.defaultContext.sensorManager!!
            val gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            if (gyroSensor == null) {
                LimeLog.warning("No gyroscope sensor available on this device")
                return DeviceGyroRegistrationResult.UNAVAILABLE
            }

            val oldListener = handler.defaultContext.gyroListener
            val newListener = createSensorListener(
                handler.defaultContext.controllerNumber,
                MoonBridge.LI_MOTION_TYPE_GYRO,
                true /* needsDeviceOrientationCorrection */,
                { current -> handler.defaultContext.gyroListener === current }
            )
            val registered = sensorManager.registerListener(
                newListener, gyroSensor, 1000000 / reportRateHz
            )
            if (!registered) {
                LimeLog.warning("Failed to register gyro on defaultContext")
                return DeviceGyroRegistrationResult.RETRYABLE_FAILURE
            }

            handler.withControllerInputLock {
                handler.defaultContext.gyroListener = newListener
            }
            oldListener?.let { sensorManager.unregisterListener(it) }
            handler.defaultContext.gyroReportRateHz = reportRateHz
            LimeLog.info("Gyro registered on defaultContext")
            return DeviceGyroRegistrationResult.APPLIED
        } else {
            if (handler.defaultContext.gyroListener != null && handler.defaultContext.sensorManager != null) {
                handler.unregisterMotionListener(handler.defaultContext, MoonBridge.LI_MOTION_TYPE_GYRO)
                handler.defaultContext.gyroReportRateHz = 0
                // 清除我们设置的 sensorManager，避免泄漏给右摇杆模式
                handler.defaultContext.sensorManager = null
                LimeLog.info("Gyro unregistered from defaultContext")
            }
            return DeviceGyroRegistrationResult.APPLIED
        }
    }

    /** Every context that can carry gyro state, including the default/on-screen one. */
    private fun allGyroContexts(): List<GenericControllerContext> {
        val contexts = mutableListOf<GenericControllerContext>()
        contexts.addAll(handler.driverControllerContexts.values)
        contexts.addAll(handler.inputDeviceContextSnapshot)
        contexts.add(handler.defaultContext)
        return contexts
    }

    /**
     * 检查是否有任何物理手柄或虚拟手柄连接
     * @return 如果有手柄连接返回true，否则返回false
     */
    fun hasAnyController(): Boolean {
        // 检查是否有物理手柄（InputDevice）
        if (handler.inputDeviceContexts.size() > 0) {
            return true
        }
        // 检查是否有USB手柄
        if (handler.driverControllerContexts.isNotEmpty()) {
            return true
        }
        // 检查虚拟手柄是否启用
        // 虚拟手柄通常使用 defaultContext (controllerNumber=0)
        // 如果王冠功能启用，说明虚拟手柄可用
        if (handler.prefConfig.onscreenController) {
            return true
        }
        return false
    }

    private fun holdFromCurrentTriggers(context: GenericControllerContext): Boolean =
        computeAnalogHold(
            (context.leftTrigger.toInt() and 0xFF) / 255.0f,
            (context.rightTrigger.toInt() and 0xFF) / 255.0f
        )

    internal fun onWheelReleased(context: InputDeviceContext) {
        handler.withControllerInputLock {
            // Capture already discarded the old sample. Only a fresh one may move the stick.
            if (isRightStickMode) context.gyroHoldActive = holdFromCurrentTriggers(context)
        }
    }

    private fun recomputeGyroHoldForAllContexts() {
        // A key change can move the hold between devices in the same slot. Decide
        // which slots lost their last hold only after updating every device.
        for (c in allGyroContexts()) {
            c.gyroHoldActive = holdFromCurrentTriggers(c)
        }
        if (isRightStickMode) {
            flushRightStickFusion {
                it.rightStick.shouldClearGyro(it.gyroHoldActive, isGyroHoldActiveFor(it.controllerNumber))
            }
        }
    }

    private fun computeAnalogHold(leftTrigger: Float, rightTrigger: Float): Boolean {
        if (!isAssistantEnabled) return false
        return when (handler.prefConfig.gyroActivationKeyCode) {
            GYRO_ACTIVATION_ALWAYS -> true
            KeyEvent.KEYCODE_BUTTON_L2 -> leftTrigger >= TRIGGER_ACTIVATE_THRESHOLD
            KeyEvent.KEYCODE_BUTTON_R2 -> rightTrigger >= TRIGGER_ACTIVATE_THRESHOLD
            else -> false
        }
    }

    val isAssistantEnabled: Boolean
        get() = assistantMode != GyroAssistantMode.OFF

    fun updateAnalogHold(context: GenericControllerContext, leftTrigger: Float, rightTrigger: Float) {
        if (computeAnalogHold(leftTrigger, rightTrigger)) {
            context.gyroHoldActive = true
        } else {
            releaseHold(context)
        }
    }

    fun updateGyroHoldFromDigital(context: GenericControllerContext, keyCode: Int, isDown: Boolean) {
        val activation = handler.prefConfig.gyroActivationKeyCode
        when {
            !isAssistantEnabled -> releaseHold(context)
            activation == GYRO_ACTIVATION_ALWAYS -> context.gyroHoldActive = true
            activation == keyCode -> if (isDown) context.gyroHoldActive = true else releaseHold(context)
        }
    }

    /** Called under the input lock before the wheel or menu publishes its neutral packet. */
    internal fun onInputCaptured(context: GenericControllerContext) {
        context.gyroHoldActive = false
        if (!isRightStickMode) return
        if (!context.assignedControllerNumber && handler.prefConfig.multiController) return

        // ALWAYS can keep the slot held. A button-only report after dismissal must
        // not replay a pre-capture sample, even when it lives on a different device.
        flushRightStickFusion(publish = false) { it.controllerNumber == context.controllerNumber }
    }

    private fun hasSystemController(number: Short): Boolean =
        (number.toInt() == 0 && handler.hasFallbackInput) ||
        handler.inputDeviceContextSnapshot.any { it.assignedControllerNumber && it.controllerNumber == number }

    // Called under the input lock, before the cleared slots are published together.
    internal fun onSystemInputFocusLost(): List<GenericControllerContext> {
        if (handler.prefConfig.gyroActivationKeyCode != GYRO_ACTIVATION_ALWAYS) {
            handler.inputDeviceContextSnapshot.forEach { it.gyroHoldActive = false }
            if (handler.hasFallbackInput) {
                handler.defaultContext.gyroHoldActive = holdFromCurrentTriggers(handler.defaultContext)
            }
        }
        if (!isRightStickMode) return emptyList()
        // A phone gyro sample can live on the USB or screen context. Preserve its
        // physical axes and any device-local gyro while discarding the shared sample.
        return allGyroContexts().filter { context ->
            context.assignedControllerNumber && hasSystemController(context.controllerNumber) &&
                context.rightStick.clearSlotGyro()
        }
    }

    fun releaseHold(context: GenericControllerContext) {
        if (!context.gyroHoldActive) return
        handler.withControllerInputLock {
            context.gyroHoldActive = false
            if (isRightStickMode) {
                val slotHeld = isGyroHoldActiveFor(context.controllerNumber)
                // Unassignment publishes its own survivor or removal packet.
                flushRightStickFusion(publish = context.assignedControllerNumber) {
                    it.controllerNumber == context.controllerNumber &&
                        it.rightStick.shouldClearGyro(it.gyroHoldActive, slotHeld)
                }
            }
        }
    }

    /** Hand-rolled rather than using [allGyroContexts]: this runs once per gyro sample. */
    fun isGyroHoldActiveFor(controllerNumber: Short): Boolean {
        // A new device's placeholder number must not activate player one's gyro.
        for (c in handler.driverControllerContexts.values) {
            if (c.assignedControllerNumber && c.controllerNumber == controllerNumber && c.gyroHoldActive) return true
        }
        for (c in handler.inputDeviceContextSnapshot) {
            if (c.assignedControllerNumber && c.controllerNumber == controllerNumber && c.gyroHoldActive) return true
        }
        return handler.defaultContext.controllerNumber == controllerNumber &&
            handler.defaultContext.gyroHoldActive
    }

    fun createSensorListener(controllerNumber: Short, motionType: Byte, needsDeviceOrientationCorrection: Boolean,
                             sourceActive: (SensorEventListener) -> Boolean): SensorEventListener {
        return object : SensorEventListener {
            override fun onSensorChanged(sensorEvent: SensorEvent) {
                if (handler.stopped) return

                var x = 0
                var y = 1
                var z = 2
                var xFactor = 1
                var yFactor = 1
                var zFactor = 1

                if (needsDeviceOrientationCorrection) {
                    @Suppress("DEPRECATION")
                    val deviceRotation = handler.activityContext.windowManager.defaultDisplay.rotation
                    when (deviceRotation) {
                        Surface.ROTATION_0, Surface.ROTATION_180 -> {
                            x = 0; y = 2; z = 1
                        }
                        Surface.ROTATION_90, Surface.ROTATION_270 -> {
                            x = 1; y = 2; z = 0
                        }
                    }

                    when (deviceRotation) {
                        Surface.ROTATION_0 -> zFactor = -1
                        Surface.ROTATION_90 -> { xFactor = -1; zFactor = -1 }
                        Surface.ROTATION_180 -> xFactor = -1
                        Surface.ROTATION_270 -> { /* defaults */ }
                    }
                }

                val vx = sensorEvent.values[x] * xFactor
                val vy = sensorEvent.values[y] * yFactor
                val vz = sensorEvent.values[z] * zFactor
                // Conversion/display lookup stays outside the commit lock. A queued or
                // already-running callback must still own its listener when it takes effect.
                handler.withControllerInputLock {
                    if (handler.stopped || !sourceActive(this) ||
                        !handler.isControllerSlotEnabled(controllerNumber) ||
                        handler.isControllerLocallyCaptured(controllerNumber)) return@withControllerInputLock

                    if (motionType == MoonBridge.LI_MOTION_TYPE_GYRO) {
                        if (!needsDeviceOrientationCorrection) {
                            if (isUsingDeviceGyroFallback(controllerNumber)) return@withControllerInputLock
                            onControllerGyroSample(vx, vy, vz, controllerNumber, sensorEvent.timestamp)
                        }
                        // Convert rad/s to deg/s; mouse mapping continues to use rad/s.
                        val gx = vx * 57.2957795f
                        val gy = vy * 57.2957795f
                        val gz = vz * 57.2957795f
                        if (isAssistantEnabled && isGyroHoldActiveFor(controllerNumber)) {
                            handler.motionSender.pauseGyro(controllerNumber)
                            if (!handler.systemInputFocus.focused && hasSystemController(controllerNumber)) {
                                return@withControllerInputLock
                            }
                            if (isMouseMode) applyGyroToMouse(vz, vx, sensorEvent.timestamp)
                            else applyGyroToRightStick(controllerNumber, gz, gx)
                        } else {
                            handler.motionSender.submit(controllerNumber, motionType, gx, gy, gz)
                        }
                    } else {
                        // Acceleration remains in m/s^2.
                        handler.motionSender.submit(controllerNumber, motionType, vx, vy, vz)
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
        }
    }

    fun onStreamStopped() {
        beginNewSourceLifecycle()
        activeSource = GyroSource.NONE
        rejectedInputDeviceIds.clear()
        driverGyroRejected = false
        controllerGyroDemand.clear()
    }
}
