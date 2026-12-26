package com.limelight.preferences

import android.content.Context
import android.util.AttributeSet
import androidx.preference.ListPreference
import com.limelight.binding.input.virtual_controller.OscSettingsButtonStore

/** An XML default would turn opening Settings into a timestamped sync edit. */
class OscSettingsStylePreference(context: Context, attrs: AttributeSet?) : ListPreference(context, attrs) {
    override fun getValue(): String = super.getValue() ?: OscSettingsButtonStore.DEFAULT_STYLE

    // ListPreference looks up the entry using its stored field, bypassing getValue().
    override fun getEntry(): CharSequence? = entries?.getOrNull(findIndexOfValue(value))
}
