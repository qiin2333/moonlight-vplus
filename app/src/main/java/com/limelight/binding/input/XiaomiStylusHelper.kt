package com.limelight.binding.input

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import com.limelight.LimeLog

/**
 * 免 SDK 直连 HyperOS 内置手写笔引擎（Pencil Engine）。
 *
 * 小米焦点触控笔 Pro 的笔身双击/上下滑手势默认只对已向系统手写笔引擎注册的应用上报
 * （196 = KEYCODE_BUTTON_9 上滑，197 = KEYCODE_BUTTON_10 下滑）。这里通过绑定系统服务
 * 并注册当前包名，让系统向本应用放行这些按键事件。
 *
 * 实机验证过的 HyperOS 协议为：
 *   - 服务：com.xiaomi.touchservice / com.xiaomi.touchservice.pencilengine.PencilEngineManagerService
 *   - 主接口：com.xiaomi.touchservice.pencilengine.IPencilEngine
 *     transaction 1 = register(callback)
 *     transaction 2 = unregister()
 *     transaction 3 = setFeature(id, on) -> 0 表示成功（触控手势 feature = 2）
 *     transaction 4 = register(callback, packageName)（引擎版本 0.3.2）
 *   - 回调接口：com.xiaomi.touchservice.pencilengine.IPencilEngineCallback
 *
 * 同时兼容另一种公开描述过的 IPencilEngineService 协议作为兜底：
 *   - 主接口：com.xiaomi.touchservice.IPencilEngineService
 *     1 = registerCallbackWithPackage(callback, packageName)
 *     2 = unregisterCallbackWithPackage(callback, packageName)
 *     3 = sendCommand(command, value)
 *
 * 在非小米/非 HyperOS 设备或没有触控笔的设备上绑定会静默失败，不抛出任何异常。
 */
class XiaomiStylusHelper(context: Context) : ServiceConnection {

    private val context: Context = context.applicationContext

    private var bound = false
    private var bindingComponent: ComponentName? = null
    private var binder: IBinder? = null
    @Volatile
    private var registered = false
    private var callbackRegistered = false
    private var legacyCallbackBinder: IBinder? = null
    private var registrationAttempted = false
    private var protocol: Protocol = Protocol.NONE
    private var autoRebind = false

    /**
     * Invoked after the system PencilEngine service disconnects. May fire on a Binder thread;
     * callers that touch UI/game state must marshal to the main thread themselves.
     */
    @Volatile
    var onServiceDisconnectedListener: (() -> Unit)? = null

    /** 服务是否已经绑定并且拿到了 Binder（不代表手势已成功开启）。 */
    val isConnected: Boolean
        get() = bound && binder != null

    /** 是否已成功注册并开启触控笔手势上报。 */
    val isRegistered: Boolean
        get() = registered

    private enum class Protocol {
        NONE,
        PENCIL_ENGINE,
        LEGACY_SERVICE
    }

    private val callback: Binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            reply?.writeNoException()
            return true
        }
    }

    /**
     * 在串流界面回到前台时调用。重复调用安全。
     */
    fun bind() {
        if (bound) return
        autoRebind = true
        for (component in serviceCandidates()) {
            val intent = Intent().setComponent(component)
            val connected = try {
                context.bindService(intent, this, Context.BIND_AUTO_CREATE)
            } catch (e: SecurityException) {
                LimeLog.warning("XiaomiStylus: bindService SecurityException (${component.flattenToShortString()}): ${e.message}")
                false
            } catch (e: IllegalArgumentException) {
                LimeLog.warning("XiaomiStylus: bindService IllegalArgumentException (${component.flattenToShortString()}): ${e.message}")
                false
            } catch (e: Exception) {
                LimeLog.warning("XiaomiStylus: bindService failed (${component.flattenToShortString()}): ${e.message}")
                false
            }
            if (connected) {
                bound = true
                bindingComponent = component
                LimeLog.info("XiaomiStylus: binding ${component.flattenToShortString()}")
                return
            }
            // 绑定失败时系统仍可能持有连接，需要安全解绑后再尝试下一个候选。
            runCatching { context.unbindService(this) }
        }
        LimeLog.info("XiaomiStylus: PencilEngine service not available, stylus gestures disabled")
    }

    /**
     * 退到后台或退出串流时调用：先恢复/关闭手势并注销回调，再解绑。
     */
    fun unbind() {
        autoRebind = false
        val service = binder
        if (service != null) {
            unregisterFromService(service)
        }
        binder = null
        registered = false
        callbackRegistered = false
        legacyCallbackBinder = null
        registrationAttempted = false
        protocol = Protocol.NONE
        if (bound) {
            try {
                context.unbindService(this)
            } catch (e: IllegalArgumentException) {
                // 已经解绑或连接未建立，忽略
            } catch (e: Exception) {
                LimeLog.warning("XiaomiStylus: unbindService failed: ${e.message}")
            }
            bound = false
        }
        bindingComponent = null
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        binder = service
        registered = registerWithService(service)
        if (!registered) {
            // registerWithService already tried to roll back the registration; make sure
            // unbind() will not attempt to unregister from a protocol that was never registered.
            if (!callbackRegistered) {
                protocol = Protocol.NONE
                legacyCallbackBinder = null
            }
        }
        LimeLog.info(
            "XiaomiStylus: connected ${name.flattenToShortString()}, " +
                "protocol=$protocol, registered=$registered"
        )
    }

    override fun onServiceDisconnected(name: ComponentName) {
        // 系统服务进程重启时保留绑定，系统会再次回调 onServiceConnected。
        val wasRegistered = registered
        binder = null
        registered = false
        callbackRegistered = false
        legacyCallbackBinder = null
        registrationAttempted = false
        protocol = Protocol.NONE
        LimeLog.info("XiaomiStylus: service disconnected ${name.flattenToShortString()}")
        if (wasRegistered) {
            try {
                onServiceDisconnectedListener?.invoke()
            } catch (t: Throwable) {
                LimeLog.warning("XiaomiStylus: disconnect listener failed: ${t.message}")
            }
        }
    }

    override fun onBindingDied(name: ComponentName) {
        LimeLog.info("XiaomiStylus: binding died ${name.flattenToShortString()}")
        val shouldRebind = autoRebind
        unbind()
        if (shouldRebind) bind()
    }

    override fun onNullBinding(name: ComponentName) {
        LimeLog.warning("XiaomiStylus: null binding ${name.flattenToShortString()}")
        val shouldRebind = autoRebind
        unbind()
        if (shouldRebind) {
            // 不再无限重试，避免异常服务反复拉起
            autoRebind = false
        }
    }

    private fun serviceCandidates(): List<ComponentName> {
        val candidates = LinkedHashSet<ComponentName>()
        val pm = context.packageManager

        // 1. 优先按 Action 动态解析显式 ComponentName，兼容不同 HyperOS 版本。
        for (action in SERVICE_ACTIONS) {
            val resolved = runCatching {
                pm.queryIntentServices(Intent(action), 0)
            }.getOrDefault(emptyList())
            for (info in resolved) {
                val pkg = info.serviceInfo?.packageName ?: continue
                val cls = info.serviceInfo.name ?: continue
                if (pkg.contains("xiaomi", ignoreCase = true) ||
                    pkg.contains("miui", ignoreCase = true) ||
                    cls.contains("PencilEngine", ignoreCase = true)
                ) {
                    candidates.add(ComponentName(pkg, cls))
                }
            }
        }

        // 2. 已知的显式组件名兜底（即使包可见性受限，直接 bindService 也会静默失败）。
        candidates.addAll(KNOWN_COMPONENTS)
        return candidates.toList()
    }

    private fun registerWithService(service: IBinder): Boolean {
        registrationAttempted = true
        val descriptor = runCatching { service.interfaceDescriptor }.getOrNull().orEmpty()
        LimeLog.info("XiaomiStylus: interface descriptor=$descriptor")

        // 实机验证的 HyperOS 协议优先。
        if (descriptor.isEmpty() || descriptor.contains("pencilengine.IPencilEngine")) {
            if (registerPencilEngine(service)) {
                protocol = Protocol.PENCIL_ENGINE
                return true
            }
        }
        // 兼容兜底协议。
        if (descriptor.isEmpty() || descriptor.contains("IPencilEngineService")) {
            if (registerLegacyService(service)) {
                protocol = Protocol.LEGACY_SERVICE
                return true
            }
        }
        return false
    }

    private fun registerPencilEngine(service: IBinder): Boolean {
        val version = runCatching {
            Settings.System.getString(context.contentResolver, SETTING_PENCIL_ENGINE_VERSION)
        }.getOrNull()
        val registeredOk = if (version == PENCIL_ENGINE_VERSION_032) {
            transact(
                service,
                TOKEN_PENCIL_ENGINE,
                CODE_REGISTER_PACKAGE,
                expectIntResult = false
            ) {
                writeStrongBinder(callback)
                writeString(context.packageName)
            } != null
        } else {
            transact(
                service,
                TOKEN_PENCIL_ENGINE,
                CODE_REGISTER,
                expectIntResult = false
            ) {
                writeStrongBinder(callback)
            } != null
        }
        if (!registeredOk) {
            LimeLog.warning("XiaomiStylus: pencil engine register failed (version=$version)")
            return false
        }
        protocol = Protocol.PENCIL_ENGINE
        callbackRegistered = true
        val status = transact(
            service,
            TOKEN_PENCIL_ENGINE,
            CODE_SET_FEATURE,
            expectIntResult = true
        ) {
            writeInt(FEATURE_TOUCH_GESTURES)
            writeInt(1)
        }
        if (status != 0) {
            LimeLog.warning("XiaomiStylus: pencil engine setFeature(2,1) failed status=$status")
            // The callback was already registered; roll it back so it cannot leak.
            val rolledBack = transact(
                service,
                TOKEN_PENCIL_ENGINE,
                CODE_UNREGISTER,
                expectIntResult = false
            ) {} != null
            if (rolledBack) {
                callbackRegistered = false
                protocol = Protocol.NONE
            } else {
                LimeLog.warning("XiaomiStylus: pencil engine rollback unregister failed; unbind will retry")
            }
            return false
        }
        return true
    }

    private fun registerLegacyService(service: IBinder): Boolean {
        val callbackBinder = Binder().apply {
            attachInterface(null, DESCRIPTOR_LEGACY_CALLBACK)
        }
        val registerOk = transact(
            service,
            DESCRIPTOR_LEGACY_SERVICE,
            CODE_LEGACY_REGISTER,
            expectIntResult = false
        ) {
            writeStrongBinder(callbackBinder)
            writeString(context.packageName)
        } != null
        if (!registerOk) {
            LimeLog.warning("XiaomiStylus: legacy service register failed")
            return false
        }
        protocol = Protocol.LEGACY_SERVICE
        callbackRegistered = true
        // Remember the exact binder passed to registerCallbackWithPackage so unregister uses
        // the same callback reference.
        legacyCallbackBinder = callbackBinder
        // sendCommand(2, 1)：开启触控笔侧滑手势上报
        val commandOk = transact(
            service,
            DESCRIPTOR_LEGACY_SERVICE,
            CODE_LEGACY_SEND_COMMAND,
            expectIntResult = false
        ) {
            writeInt(FEATURE_TOUCH_GESTURES)
            writeInt(1)
        } != null
        if (!commandOk) {
            LimeLog.warning("XiaomiStylus: legacy service sendCommand(2,1) failed")
            // The callback was already registered; roll it back so it cannot leak.
            val rolledBack = transact(
                service,
                DESCRIPTOR_LEGACY_SERVICE,
                CODE_LEGACY_UNREGISTER,
                expectIntResult = false
            ) {
                writeStrongBinder(callbackBinder)
                writeString(context.packageName)
            } != null
            if (rolledBack) {
                callbackRegistered = false
                legacyCallbackBinder = null
                protocol = Protocol.NONE
            } else {
                LimeLog.warning("XiaomiStylus: legacy rollback unregister failed; unbind will retry")
            }
            return false
        }
        return true
    }

    private fun unregisterFromService(service: IBinder) {
        try {
            when (protocol) {
                Protocol.PENCIL_ENGINE -> {
                    // 分开调用：关闭失败不能阻止注销回调。
                    runCatching {
                        transact(service, TOKEN_PENCIL_ENGINE, CODE_SET_FEATURE, expectIntResult = true) {
                            writeInt(FEATURE_TOUCH_GESTURES)
                            writeInt(0)
                        }
                    }
                    runCatching {
                        transact(service, TOKEN_PENCIL_ENGINE, CODE_UNREGISTER, expectIntResult = false) {}
                    }
                }
                Protocol.LEGACY_SERVICE -> {
                    runCatching {
                        transact(service, DESCRIPTOR_LEGACY_SERVICE, CODE_LEGACY_SEND_COMMAND, expectIntResult = false) {
                            writeInt(FEATURE_TOUCH_GESTURES)
                            writeInt(0)
                        }
                    }
                    runCatching {
                        val registeredCallback = legacyCallbackBinder ?: callback
                        transact(service, DESCRIPTOR_LEGACY_SERVICE, CODE_LEGACY_UNREGISTER, expectIntResult = false) {
                            writeStrongBinder(registeredCallback)
                            writeString(context.packageName)
                        }
                    }
                }
                Protocol.NONE -> Unit
            }
        } catch (e: Exception) {
            LimeLog.warning("XiaomiStylus: unregister failed: ${e.message}")
        }
    }

    /**
     * 发送一次 Binder 事务。失败（事务码不存在/远程异常/SecurityException）返回 null。
     */
    private fun transact(
        service: IBinder,
        descriptor: String,
        code: Int,
        expectIntResult: Boolean,
        args: Parcel.() -> Unit
    ): Int? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(descriptor)
            data.args()
            if (!service.transact(code, data, reply, 0)) return null
            reply.readException()
            if (expectIntResult) reply.readInt() else 0
        } catch (e: Exception) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    companion object {
        private const val TOKEN_PENCIL_ENGINE = "com.xiaomi.touchservice.pencilengine.IPencilEngine"
        private const val CODE_REGISTER = 1
        private const val CODE_UNREGISTER = 2
        private const val CODE_SET_FEATURE = 3
        private const val CODE_REGISTER_PACKAGE = 4
        private const val FEATURE_TOUCH_GESTURES = 2
        private const val SETTING_PENCIL_ENGINE_VERSION = "stylus_pencil_engine_version"
        private const val PENCIL_ENGINE_VERSION_032 = "0.3.2"

        private const val DESCRIPTOR_LEGACY_SERVICE = "com.xiaomi.touchservice.IPencilEngineService"
        private const val DESCRIPTOR_LEGACY_CALLBACK = "com.xiaomi.touchservice.IPencilCallback"
        private const val CODE_LEGACY_REGISTER = 1
        private const val CODE_LEGACY_UNREGISTER = 2
        private const val CODE_LEGACY_SEND_COMMAND = 3

        private val SERVICE_ACTIONS = listOf(
            "com.xiaomi.touchservice.PencilEngineService",
            "com.xiaomi.touchservice.pencilengine.IPencilEngine"
        )

        private val KNOWN_COMPONENTS = listOf(
            ComponentName(
                "com.xiaomi.touchservice",
                "com.xiaomi.touchservice.pencilengine.PencilEngineManagerService"
            ),
            ComponentName("com.xiaomi.touchservice", "com.xiaomi.touchservice.PencilEngineService"),
            ComponentName("com.miui.handwriting", "com.miui.handwriting.PencilEngineService"),
            ComponentName("com.miui.handwriting", "com.miui.handwriting.pencilengine.PencilEngineManagerService")
        )
    }
}
