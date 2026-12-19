package com.limelight.preferences

import android.app.AlertDialog
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import com.limelight.R
import com.limelight.binding.input.advance_setting.KeyboardKeyPickerController
import com.limelight.utils.KeyCodeMapper

/** 将 Windows Virtual-Key 码格式化为界面显示名称，例如 "PgUp (0x21)"。 */
internal object StylusKeyNameFormatter {
    fun windowsHex(vk: Int): String = String.format("0x%02X", vk and 0xFF)

    fun displayName(vk: Int): String {
        val hex = windowsHex(vk)
        val name = KeyCodeMapper.displayNameForWindowsCode(hex)
        return if (name != null) "$name ($hex)" else hex
    }

    /** 从键盘选择器的 TextView tag（"k<AndroidKeyCode>"）解析出 Windows VK 码。 */
    fun vkFromKeyTag(tag: String?): Int? {
        val androidKeyCode = tag?.removePrefix("k")?.toIntOrNull() ?: return null
        val hex = KeyCodeMapper.getWindowsKeyCode(androidKeyCode) ?: return null
        return hex.removePrefix("0x").toIntOrNull(16)?.takeIf { it in 0x01..0xFE }
    }
}

/**
 * 复用游戏内虚拟键盘的完整 PC 键盘选择器（主键区 / 导航区 / 数字小键盘），
 * 为小米触控笔侧滑手势选择任意映射按键。
 */
internal object StylusKeyPickerDialog {
    fun show(
        context: Context,
        titleRes: Int,
        currentVk: Int,
        onSelected: (Int) -> Unit
    ): AlertDialog {
        val builder = AlertDialog.Builder(context, R.style.VirtualKeyboardDialogStyle)
        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_stylus_key_picker, null)
        builder.setView(dialogView)
        val dialog = builder.create()
        dialog.window?.apply {
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0f)
            decorView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }

        dialogView.findViewById<TextView>(R.id.text_view_stylus_key_title)?.setText(titleRes)
        dialogView.findViewById<TextView>(R.id.text_view_stylus_key_current)?.text =
            context.getString(R.string.stylus_key_picker_current, StylusKeyNameFormatter.displayName(currentVk))

        val cancelButton = dialogView.findViewById<Button>(R.id.button_stylus_key_cancel)
        cancelButton?.setText(R.string.dialog_button_cancel)
        cancelButton?.setOnClickListener { dialog.dismiss() }

        val pickerRoot = dialogView.findViewById<ViewGroup>(R.id.keyboard_drawing)
        val picker = KeyboardKeyPickerController(
            root = pickerRoot,
            onKeySelected = { key ->
                val vk = StylusKeyNameFormatter.vkFromKeyTag(key.tag?.toString())
                if (vk != null) {
                    onSelected(vk)
                    dialog.dismiss()
                }
            },
            externalViews = listOfNotNull(cancelButton),
            onDismiss = { dialog.dismiss() }
        )

        dialog.show()
        picker.requestInitialFocus()
        return dialog
    }
}
