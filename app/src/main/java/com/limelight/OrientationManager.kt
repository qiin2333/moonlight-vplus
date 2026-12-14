@file:Suppress("DEPRECATION")
package com.limelight

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.Display
import com.limelight.nvstream.NvConnection
import com.limelight.preferences.PreferenceConfiguration

/**
 * 管理串流 Activity 的屏幕旋转和方向同步。
 *
 * 职责：
 * - 根据用户配置和外接显示器状态设置 Activity 方向
 * - 检测用户物理旋转并通知服务端同步
 * - 处理服务端主动推送的分辨率/方向变更
 * - 防止客户端↔服务端旋转通知死循环
 */
class OrientationManager(
    private val activity: Activity,
    private val originalWidth: Int,
    private val originalHeight: Int,
    private val rotableScreen: Boolean,
    private val hasOnscreenControls: Boolean,
    private val displayProvider: () -> Display?,
) {
    var connection: NvConnection? = null
    var connected = false

    /** 上次已知的旋转方向：-1=未知, 0=竖屏, 1=横屏 */
    private var lastRotation = -1

    /**
     * 主机面板的原生朝向（横屏=true）。连接时先把主机强制回原生朝向，再用强制后的
     * 分辨率估计，避免上一次会话遗留的旋转状态误导估计。null=尚未估计。
     */
    private var hostNativeIsLandscape: Boolean? = null

    /** 本会话是否已把主机强制回原生朝向。确认前暂缓方向对齐，防止读到旋转中的旧分辨率。 */
    private var nativeOrientationForced = false

    /** 本会话最近一次收到的主机分辨率，用于原生朝向估计。 */
    private var lastServerWidth = 0
    private var lastServerHeight = 0

    /** 是否正在处理服务端主动推送的旋转（防止回环通知） */
    var isServerInitiatedRotation = false
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var pendingRotationRunnable: Runnable? = null

    companion object {
        private const val ROTATION_DEBOUNCE_MS = 3000L
        private const val SERVER_ROTATION_SETTLE_MS = 1000L
    }

    // ──────────────────────────────────────────────
    // 公开 API
    // ──────────────────────────────────────────────

    /**
     * 根据用户原始配置和屏幕特征设置 Activity 方向。
     * 始终基于 [originalWidth]/[originalHeight]，不受服务端运行时分辨率变更影响。
     */
    fun setPreferredOrientation() {
        val display = displayProvider()

        val desiredOrientation = when {
            originalWidth > originalHeight -> Configuration.ORIENTATION_LANDSCAPE
            originalHeight > originalWidth -> Configuration.ORIENTATION_PORTRAIT
            hasOnscreenControls -> Configuration.ORIENTATION_LANDSCAPE
            else -> Configuration.ORIENTATION_UNDEFINED
        }

        activity.requestedOrientation = when {
            rotableScreen -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            display != null && PreferenceConfiguration.isSquarishScreen(display) -> when (desiredOrientation) {
                Configuration.ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
                Configuration.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            }
            else -> when (desiredOrientation) {
                Configuration.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
            }
        }
    }

    /**
     * Activity 配置变更时调用。处理：
     * - 服务端旋转到位后恢复 FULL_USER
     * - 用户物理旋转后通知服务端
     */
    fun onConfigurationChanged() {
        if (isServerInitiatedRotation) {
            // 服务端推送的旋转已到位，取消安全兜底定时器，立即恢复自由旋转
            handler.removeCallbacksAndMessages(null)
            isServerInitiatedRotation = false
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            LimeLog.info("OrientationManager: server rotation settled, restored FULL_USER")
        } else {
            setPreferredOrientation()
            if (rotableScreen && connection != null) {
                handleRotationChange()
            }
        }
    }

    /**
     * 流连接建立时调用。先把主机强制回原生朝向（angle=0 恒为原生），确认后再对齐到
     * 客户端方向。这样无论上次会话把主机留在什么朝向，本次连接都能得到正确的原生朝向估计。
     */
    fun onConnectionEstablished() {
        val conn = connection ?: return
        conn.rotateDisplay(0, object : NvConnection.DisplayRotationCallback {
            override fun onSuccess(angle: Int) {
                nativeOrientationForced = true
                alignToOrientation()
            }

            override fun onFailure(errorMessage: String) {
                LimeLog.warning("OrientationManager: failed to force native orientation: $errorMessage")
            }
        })
    }

    /**
     * 首次收到服务端分辨率时调用。
     * - rotableScreen=true：检查客户端物理方向是否匹配服务端，不匹配则通知服务端
     * - rotableScreen=false：若服务端方向与用户配置不匹配，重置服务端旋转
     */
    fun syncOrientationOnFirstFrame(serverWidth: Int, serverHeight: Int) {
        lastServerWidth = serverWidth
        lastServerHeight = serverHeight
        if (lastRotation != -1 || !connected) return
        alignToOrientation()
    }

    /**
     * 主机已强制回原生朝向后，把主机对齐到客户端当前方向。原生朝向用强制后的分辨率估计。
     */
    private fun alignToOrientation() {
        if (!connected || lastRotation != -1) return
        if (!nativeOrientationForced) return
        if (lastServerWidth <= 0 || lastServerHeight <= 0) return

        hostNativeIsLandscape = lastServerWidth > lastServerHeight
        val serverIsLandscape = lastServerWidth > lastServerHeight

        if (rotableScreen) {
            val display = displayProvider() ?: return
            val size = android.graphics.Point()
            display.getRealSize(size)
            val clientIsLandscape = size.x > size.y
            lastRotation = if (clientIsLandscape) 1 else 0
            if (clientIsLandscape != serverIsLandscape) {
                // 初始对齐直接发送（不经防抖），避免紧随的 onServerResolutionChanged 取消待执行旋转。
                sendOrientation(clientIsLandscape, debounce = false)
            }
        } else {
            val configIsLandscape = originalWidth > originalHeight
            lastRotation = if (configIsLandscape) 1 else 0
            if (configIsLandscape != serverIsLandscape) {
                sendOrientation(configIsLandscape, debounce = false)
            }
        }
    }

    /**
     * 客户端方向对应的旋转角。主机按“相对自身原生朝向”的绝对角应用，因此横屏原生主机
     * 与竖屏原生主机（如 Legion Go）的映射相反。未估计时回退到旧映射（横屏→0）。
     */
    private fun angleForClientOrientation(clientIsLandscape: Boolean): Int {
        val nativeIsLandscape = hostNativeIsLandscape ?: true
        return if (clientIsLandscape == nativeIsLandscape) 0 else 90
    }

    /**
     * 把目标朝向换算成旋转角并发送。debounce=true 走 3 秒防抖（物理旋转），
     * false 直接发送（连接时的初始对齐）。
     */
    private fun sendOrientation(desiredIsLandscape: Boolean, debounce: Boolean) {
        val conn = connection ?: return
        val angle = angleForClientOrientation(desiredIsLandscape)
        val send = Runnable {
            LimeLog.info("OrientationManager: rotate to $angle degrees")
            conn.rotateDisplay(angle, object : NvConnection.DisplayRotationCallback {
                override fun onSuccess(angle: Int) {
                    LimeLog.info("Display rotated to $angle degrees")
                }

                override fun onFailure(errorMessage: String) {
                    LimeLog.warning("Failed to rotate display: $errorMessage")
                }
            })
            if (debounce) pendingRotationRunnable = null
        }
        if (debounce) {
            pendingRotationRunnable?.let { handler.removeCallbacks(it) }
            pendingRotationRunnable = send
            handler.postDelayed(send, ROTATION_DEBOUNCE_MS)
        } else {
            send.run()
        }
    }

    /**
     * 服务端分辨率变更时调用，处理方向锁定和恢复。
     * - rotableScreen=true：短暂锁定方向匹配服务端，1 秒后恢复 FULL_USER
     * - rotableScreen=false：重新设置用户配置的方向（不受服务端影响）
     */
    fun onServerResolutionChanged(isLandscape: Boolean) {
        if (rotableScreen) {
            handler.removeCallbacksAndMessages(null)
            isServerInitiatedRotation = true
            activity.requestedOrientation = if (isLandscape)
                ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
            else
                ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
            handler.postDelayed({
                isServerInitiatedRotation = false
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            }, SERVER_ROTATION_SETTLE_MS)
        } else {
            setPreferredOrientation()
        }
    }

    /**
     * 连接断开/重置时调用，清除旋转状态。
     */
    fun reset() {
        lastRotation = -1
        hostNativeIsLandscape = null
        nativeOrientationForced = false
        lastServerWidth = 0
        lastServerHeight = 0
        isServerInitiatedRotation = false
        pendingRotationRunnable?.let { handler.removeCallbacks(it) }
        pendingRotationRunnable = null
    }

    /**
     * Activity 销毁时调用，清理所有 Handler 回调。
     */
    fun cleanup() {
        handler.removeCallbacksAndMessages(null)
        pendingRotationRunnable = null
    }

    // ──────────────────────────────────────────────
    // 内部实现
    // ──────────────────────────────────────────────

    /**
     * 检测物理旋转变化，通知服务端同步分辨率。
     * 带 3 秒防抖，避免频繁通知。
     */
    private fun handleRotationChange() {
        val orientation = activity.resources.configuration.orientation
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        val currentOrientation = if (isLandscape) 1 else 0

        LimeLog.info("handleRotationChange: isLandscape=$isLandscape, lastRotation=$lastRotation")

        val conn = connection
        if (conn == null || !connected) {
            LimeLog.warning("handleRotationChange: connection not ready")
            return
        }

        when {
            lastRotation == -1 -> {
                lastRotation = currentOrientation
                LimeLog.info("handleRotationChange: first call, orientation=$currentOrientation")
            }
            currentOrientation == lastRotation -> return
            else -> lastRotation = currentOrientation
        }

        sendOrientation(isLandscape, debounce = true)
    }
}
