package com.limelight.binding.input.advance_setting.element

import android.content.SharedPreferences
import android.view.KeyEvent
import android.view.View
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.edit
import com.limelight.R
import com.limelight.utils.AppSwitchStyle

/** Shared by the edit page and floating theme panel for the lifetime of one editor. */
internal class CrownDisplaySettings(
    private val preferences: SharedPreferences,
    private val redraw: () -> Unit
) {
    private val badge = Option("crown_show_combo_badge")
    private val cap = Option("crown_show_hidden_stick_cap")

    val showComboBadge get() = badge.enabled
    val showHiddenStickCap get() = cap.enabled

    fun bind(root: View) {
        badge.bind(root.findViewById(R.id.crown_show_combo_badge))
        cap.bind(root.findViewById(R.id.crown_show_hidden_stick_cap))
    }

    private inner class Option(private val key: String) {
        var enabled = preferences.getBoolean(key, true)
            private set
        private val switches = mutableListOf<SwitchCompat>()

        fun bind(toggle: SwitchCompat) {
            switches.add(toggle)
            toggle.isChecked = enabled
            AppSwitchStyle.apply(toggle)
            toggle.setOnCheckedChangeListener { _, checked ->
                if (checked == enabled) return@setOnCheckedChangeListener
                enabled = checked
                preferences.edit { putBoolean(key, checked) }
                switches.forEach { it.isChecked = checked }
                redraw()
            }
            // SwitchCompat already handles D-pad center and Enter.
            toggle.setOnKeyListener { view, code, event ->
                if (code != KeyEvent.KEYCODE_BUTTON_A) return@setOnKeyListener false
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) view.isPressed = true
                    KeyEvent.ACTION_UP -> {
                        val click = view.isPressed && !event.isCanceled
                        view.isPressed = false
                        if (click) view.performClick()
                    }
                }
                true
            }
        }
    }
}
