package com.limelight

import androidx.annotation.StringRes
import com.limelight.preferences.PreferenceConfiguration

/** The same three destinations are available in stream controls and settings. */
internal enum class StreamOverlay(@param:StringRes val title: Int, @param:StringRes val purpose: Int, val settingsKey: String) {
    BALL(R.string.title_float_ball_settings, R.string.overlay_ball_purpose, "settings_float_ball"),
    CROWN(R.string.game_menu_crown_function, R.string.overlay_crown_purpose, "checkbox_show_onscreen_keyboard"),
    GAMEPAD(R.string.overlay_gamepad, R.string.overlay_pad_purpose, PreferenceConfiguration.ONSCREEN_CONTROLLER_PREF_STRING)
}
