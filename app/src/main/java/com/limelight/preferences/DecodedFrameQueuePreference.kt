package com.limelight.preferences

import android.content.Context
import android.util.AttributeSet
import androidx.preference.ListPreference
import com.limelight.R

/** Keep the original slider's integer key so explicit limits also survive backup and restore. */
class DecodedFrameQueuePreference(context: Context, attrs: AttributeSet?) : ListPreference(context, attrs) {
    init {
        val fixed = (1..5).map(Int::toString)
        entryValues = (listOf("0") + fixed).toTypedArray()
        entries = (listOf(context.getString(R.string.decoder_input_buffer_mode_auto)) + fixed).toTypedArray()
    }

    override fun getPersistedString(defaultReturnValue: String?): String =
        getPersistedInt(0).coerceIn(0, 5).toString()

    override fun persistString(value: String?): Boolean =
        persistInt(requireNotNull(value).toInt())
}
