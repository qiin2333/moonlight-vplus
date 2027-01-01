package com.limelight.preferences

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import androidx.preference.ListPreference
import com.limelight.R
import java.text.Normalizer
import java.util.Locale

class LanguagePreference : ListPreference {
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int, defStyleRes: Int)
            : super(context, attrs, defStyleAttr, defStyleRes)

    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int)
            : super(context, attrs, defStyleAttr)

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    constructor(context: Context) : super(context)

    // Read each supported locale's own title once, even when the UI is in another language.
    private val searchTitles by lazy {
        buildSet {
            for (tag in context.resources.getStringArray(R.array.language_values)) {
                if (tag == PreferenceConfiguration.DEFAULT_LANGUAGE) continue
                val config = Configuration().apply { setLocale(Locale.forLanguageTag(tag)) }
                val title = context.createConfigurationContext(config).getString(R.string.title_language_list)
                add(searchText(title))
                add(searchText(title.substringBefore('(').trim()))
            }
            addAll(listOf("英文", "英语", "英語", "简体中文", "簡體中文", "繁体中文", "繁體中文", "世界语", "世界語"))
        }
    }

    internal fun matchesLanguageQuery(query: String, exact: Boolean): Boolean {
        val needle = searchText(query)
        if (needle.isEmpty()) return false
        fun matches(text: String) = if (exact) text == needle else needle in text
        return searchTitles.any(::matches) || entries.orEmpty().withIndex().any { (index, label) ->
            entryValues?.getOrNull(index)?.toString() != PreferenceConfiguration.DEFAULT_LANGUAGE && matches(searchText(label.toString()))
        }
    }

    private companion object {
        val marks = Regex("\\p{M}+")

        fun searchText(text: String): String {
            val decomposed = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            return Normalizer.normalize(marks.replace(decomposed, ""), Normalizer.Form.NFC)
        }
    }

    override fun onClick() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                // Launch the Android native app locale settings page
                val intent = Intent(Settings.ACTION_APP_LOCALE_SETTINGS).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    data = Uri.parse("package:${context.packageName}")
                }
                context.startActivity(intent, null)
                return
            } catch (_: ActivityNotFoundException) {
                // App locale settings should be present on all Android 13 devices,
                // but if not, we'll launch the old language chooser.
            }
        }

        // If we don't have native app locale settings, launch the normal dialog
        super.onClick()
    }
}
