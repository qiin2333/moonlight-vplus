package com.limelight.ui

import android.content.Context
import androidx.preference.PreferenceManager
import com.limelight.R
import java.text.NumberFormat

internal class FloatBallPreferences(private val context: Context) {
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)

    fun presetPosition(): String = FloatingButtonPlacement.normalizePreset(
        preferences.getString(KEY_PRESET_POSITION, FloatingButtonPlacement.DEFAULT_POSITION)
    )

    fun appearanceSummary(autoHideDelay: Int): String {
        val store = FloatBallPositionStore(context)
        val position = if (store.customPosition() != null || store.legacyPosition() != null) {
            context.getString(R.string.float_ball_summary_custom_position)
        } else {
            val values = context.resources.getStringArray(R.array.float_ball_position_values)
            val labels = context.resources.getStringArray(R.array.float_ball_position_entries)
            labels.getOrNull(values.indexOf(presetPosition())).orEmpty()
        }
        val delay = if (autoHideDelay <= 0) context.getString(R.string.float_ball_summary_no_hide) else {
            val seconds = NumberFormat.getNumberInstance().format(autoHideDelay / 1000.0)
            context.getString(R.string.float_ball_summary_delay, seconds)
        }
        return context.getString(R.string.float_ball_summary_enabled, position, delay)
    }

    companion object {
        const val KEY_PRESET_POSITION = "list_float_ball_position"
    }
}
