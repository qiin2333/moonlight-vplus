package com.limelight.binding.input

import android.view.InputDevice
import android.view.KeyEvent
import java.util.Locale

/**
 * 触控笔设备与上下滑手势键识别，供无障碍层放行判断与 [XiaomiStylusGestureHandler] 共用。
 *
 * 小米焦点触控笔 Pro 的 196/197 事件在系统里通常以 source=0x101（SOURCE_KEYBOARD）上报，
 * 设备名可能是 "Xiaomi Focus Pen Pro Keyboard" 或 "Xiaomi Focus Pen Pro Mouse"，并不带
 * SOURCE_STYLUS 位，因此需要结合设备名判断；同时必须排除纯手柄（含摇杆/手柄按键），
 * 避免误放行真实手柄按键。
 */
object StylusDeviceClassifier {
    const val KEYCODE_SLIDE_UP = 196 // KeyEvent.KEYCODE_BUTTON_9
    const val KEYCODE_SLIDE_DOWN = 197 // KeyEvent.KEYCODE_BUTTON_10

    fun isStylusGestureKey(keyCode: Int): Boolean =
        keyCode == KEYCODE_SLIDE_UP || keyCode == KEYCODE_SLIDE_DOWN

    /** 是否为触控笔上报的上下滑手势键（196/197）。 */
    fun isStylusGestureKeyEvent(event: KeyEvent, helperConnected: Boolean): Boolean {
        if (!isStylusGestureKey(event.keyCode)) return false
        return isStylusDevice(event.deviceId, event.device, helperConnected)
    }

    fun isStylusDevice(deviceId: Int, device: InputDevice?, helperConnected: Boolean): Boolean {
        if (device == null) {
            // 部分系统虚拟注入事件没有 device 对象，已绑定手写笔引擎时按触控笔处理。
            return helperConnected
        }
        return isStylusDevice(deviceId, device.sources, device.name, helperConnected)
    }

    fun isStylusDevice(
        deviceId: Int,
        sources: Int,
        deviceName: String?,
        helperConnected: Boolean
    ): Boolean {
        val name = (deviceName ?: "").lowercase(Locale.ROOT)
        val supportsStylus = (sources and InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS ||
            (sources and InputDevice.SOURCE_BLUETOOTH_STYLUS) == InputDevice.SOURCE_BLUETOOTH_STYLUS
        if (supportsStylus) return true

        val isGamepad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        val looksLikeGamepad = GAMEPAD_NAME_KEYWORDS.any { name.contains(it) }
        val looksLikeExplicitStylus = EXPLICIT_STYLUS_NAME_KEYWORDS.any { containsWord(name, it) }
        // 纯手柄/摇杆（即使名字含 xiaomi/touch 等泛词）不得按触控笔放行。
        if ((isGamepad || looksLikeGamepad) && !looksLikeExplicitStylus) return false

        if (STYLUS_NAME_KEYWORDS.any { containsWord(name, it) }) return true
        if (deviceId <= 0 && helperConnected) return true
        return false
    }

    /** Whole-word keyword match so names like "Open Gamepad" do not match "pen". */
    private fun containsWord(name: String, word: String): Boolean {
        var index = name.indexOf(word)
        while (index >= 0) {
            val beforeOk = index == 0 || !name[index - 1].isLetterOrDigit()
            val afterIndex = index + word.length
            val afterOk = afterIndex >= name.length || !name[afterIndex].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            index = name.indexOf(word, index + 1)
        }
        return false
    }

    private val STYLUS_NAME_KEYWORDS = listOf(
        "xiaomi", "focus", "pen", "stylus", "pencil", "touch", "uinput"
    )

    private val EXPLICIT_STYLUS_NAME_KEYWORDS = listOf(
        "pen", "stylus", "pencil"
    )

    private val GAMEPAD_NAME_KEYWORDS = listOf(
        "xbox", "dualsense", "dualshock", "playstation", "nintendo", "switch",
        "joycon", "gamepad", "game pad", "controller", "手柄"
    )
}
