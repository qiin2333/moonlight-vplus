package com.limelight.binding.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import com.limelight.Game
import com.limelight.LimeLog
import com.limelight.nvstream.input.KeyboardPacket

/**
 * 拦截小米焦点触控笔 Pro 的笔身上滑（196 / KEYCODE_BUTTON_9）与下滑（197 / KEYCODE_BUTTON_10），
 * 将其翻译为用户配置的 Windows Virtual-Key 码并通过 Moonlight 协议发送给主机。
 *
 * 196/197 在 Android 标准里也是部分手柄的额外按键，因此只有在确认事件来自触控笔
 * （或来自已绑定手写笔引擎时的虚拟注入）且功能开关开启时才会拦截。
 */
class XiaomiStylusGestureHandler(
    private val game: Game,
    private val helper: XiaomiStylusHelper
) {
    private val handler = Handler(Looper.getMainLooper())

    private var heldKey: Int? = null
    private var heldDownAt = 0L
    private var pendingUpKey: Int? = null
    private var pendingUpRunnable: Runnable? = null
    private val heldGesture = StylusGestureHeldState()

    private val loggedDevices = HashSet<Int>()

    /** 返回 true 表示事件已被消费，不应再交给手柄/键盘分支处理。 */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode != KEYCODE_SLIDE_UP && keyCode != KEYCODE_SLIDE_DOWN) return false
        if (!game.prefConfig.enableXiaomiStylusGestureMap) return false

        val device = event.device
        val action = event.action
        // Android KeyEvent has no ACTION_CANCEL; canceled key events arrive as ACTION_UP with
        // KeyEvent.FLAG_CANCELED, so ACTION_UP covers both normal and canceled releases.
        val isRelease = action == KeyEvent.ACTION_UP
        // A held gesture must still be released if the helper service dropped between DOWN
        // and UP (e.g. null-device virtual injection), even though the classifier would now
        // reject the event because helper.isConnected is false.
        val forcedRelease = isRelease && heldGesture.shouldForceRelease(keyCode, event.deviceId)
        val isStylus = forcedRelease || isStylusDevice(event, device)
        logDeviceOnce(event, device, isStylus)
        if (!isStylus) return false

        val vk = if (keyCode == KEYCODE_SLIDE_UP) {
            game.prefConfig.xiaomiStylusSlideUpVk
        } else {
            game.prefConfig.xiaomiStylusSlideDownVk
        }

        when (action) {
            KeyEvent.ACTION_DOWN -> {
                if (vk <= 0) return true
                if (event.repeatCount == 0) {
                    handleDown(vk, keyCode, event.deviceId)
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                handleUp(vk)
                return true
            }
            KeyEvent.ACTION_MULTIPLE -> return true
        }
        return false
    }

    /** 退到后台/退出串流时调用，确保不会卡键并清理延迟抬起。 */
    fun releaseAll() {
        flushPendingUp()
        heldKey?.let { sendKey(it, down = false) }
        heldKey = null
        heldDownAt = 0L
        heldGesture.clear()
    }

    private fun handleDown(vk: Int, keyCode: Int, deviceId: Int) {
        // 同一手势的抬起被脉冲保护延迟时，先立即补齐上一次抬起，避免粘连。
        flushPendingUp()
        heldKey?.let { sendKey(it, down = false) }
        sendKey(vk, down = true)
        heldKey = vk
        heldDownAt = SystemClock.uptimeMillis()
        heldGesture.recordDown(keyCode, deviceId)
    }

    private fun handleUp(vk: Int) {
        val currentHeld = heldKey
        heldGesture.clear()
        if (currentHeld == null) return
        heldKey = null
        if (currentHeld != vk) {
            // 不同按键交叠，先释放旧的
            sendKey(currentHeld, down = false)
            return
        }
        val elapsed = SystemClock.uptimeMillis() - heldDownAt
        heldDownAt = 0L
        if (elapsed >= MIN_PULSE_DURATION_MS) {
            sendKey(vk, down = false)
            return
        }
        val remaining = MIN_PULSE_DURATION_MS - elapsed
        pendingUpKey = vk
        val runnable = Runnable {
            if (pendingUpKey == vk) {
                pendingUpKey = null
                pendingUpRunnable = null
                sendKey(vk, down = false)
            }
        }
        pendingUpRunnable = runnable
        handler.postDelayed(runnable, remaining)
    }

    private fun flushPendingUp() {
        pendingUpRunnable?.let { handler.removeCallbacks(it) }
        pendingUpRunnable = null
        pendingUpKey?.let { sendKey(it, down = false) }
        pendingUpKey = null
    }

    private fun sendKey(vk: Int, down: Boolean) {
        val conn = game.conn ?: return
        val direction = if (down) KeyboardPacket.KEY_DOWN else KeyboardPacket.KEY_UP
        try {
            conn.sendKeyboardInput(vk.toShort(), direction, 0, 0)
        } catch (e: Exception) {
            LimeLog.warning("XiaomiStylus: sendKeyboardInput failed vk=0x${vk.toString(16)}: ${e.message}")
        }
    }

    private fun isStylusDevice(event: KeyEvent, device: InputDevice?): Boolean {
        return StylusDeviceClassifier.isStylusDevice(event.deviceId, device, helper.isConnected)
    }

    private fun logDeviceOnce(event: KeyEvent, device: InputDevice?, accepted: Boolean) {
        val deviceKey = event.deviceId
        if (!loggedDevices.add(deviceKey)) return
        val name = device?.name ?: "<null>"
        val vendor = device?.vendorId ?: -1
        val product = device?.productId ?: -1
        val sources = device?.sources ?: -1
        Log.d(
            TAG,
            "gesture event key=${event.keyCode} deviceId=$deviceKey " +
                "name=\"$name\" vendorId=$vendor productId=$product sources=0x${sources.toString(16)} " +
                "helperConnected=${helper.isConnected} helperRegistered=${helper.isRegistered} accepted=$accepted"
        )
    }

    companion object {
        private const val TAG = "XiaomiStylus"
        const val KEYCODE_SLIDE_UP = StylusDeviceClassifier.KEYCODE_SLIDE_UP
        const val KEYCODE_SLIDE_DOWN = StylusDeviceClassifier.KEYCODE_SLIDE_DOWN

        /** 按下与抬起的最小间隔，避免固件同帧上报导致 PC 游戏漏识别。 */
        private const val MIN_PULSE_DURATION_MS = 38L
    }
}
