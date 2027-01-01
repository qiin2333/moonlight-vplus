package com.limelight.preferences

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsSearchAliasesTest {
    @Test
    fun wallpaperFindsTheSameSettingInEachLanguage() {
        for ((locale, query) in listOf<Pair<Locale, String>>(
            Locale.SIMPLIFIED_CHINESE to "壁纸",
            Locale.TRADITIONAL_CHINESE to "桌布",
            Locale.ENGLISH to "Wallpaper",
            Locale.GERMAN to "Hintergrundbild",
            Locale.JAPANESE to "壁紙",
        )) {
            withSearch(locale) { search ->
                assertEquals("locale=$locale query=$query", setOf("background_source"), search(query))
            }
        }
    }

    @Test
    fun commonTermsFindTheIntendedSettingsInSimplifiedChinese() {
        withSearch(Locale.SIMPLIFIED_CHINESE) { search ->
            assertTrue("background_source" in search("背景"))
            assertEquals(setOf("list_resolution"), search("黑边"))
            assertTrue("use_external_display" in search("外接屏"))
            assertTrue("use_external_display" in search("副屏"))
            assertTrue(search("帧生成").any { it.substringAfterLast('.') == "checkbox_framegen_enabled" })
            assertTrue(search("双人手柄").any { it.substringAfterLast('.') == "checkbox_multi_controller" })
            assertTrue(search("帧率显示").any { it.substringAfterLast('.') == "checkbox_enable_perf_overlay" })
            assertTrue("settings.search.result.settings_input.seekbar_hardware_touchpad_pointer_speed"
                in search("鼠标速度"))
        }
        // Russian "обои" is also a substring of unrelated localized text,
        // so only assert that the wallpaper setting is among the results.
        withSearch(Locale("ru")) { ruSearch ->
            assertTrue("background_source" in ruSearch("обои"))
        }
    }

    private fun withSearch(locale: Locale, verify: ((String) -> Set<String>) -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
            val themeRes = app.resources.getIdentifier("SettingsThemeCompat", "style", app.packageName)
            val prefsXmlRes = app.resources.getIdentifier("preferences", "xml", app.packageName)
            assertTrue("SettingsThemeCompat style not found", themeRes != 0)
            assertTrue("preferences xml not found", prefsXmlRes != 0)
            val context = ContextThemeWrapper(app.createConfigurationContext(config), themeRes)
            val manager = PreferenceManager(context).apply {
                sharedPreferencesName = "settings_search_aliases_test"
            }
            try {
                val screen = manager.inflateFromResource(context, prefsXmlRes, null)
                val controller = SettingsVisibilityController({ screen }, {}, { _, _, _ -> })
                verify { query ->
                    controller.applySearch(query)
                    visibleResultKeys(screen)
                }
            } finally {
                manager.sharedPreferences?.edit()?.clear()?.commit()
            }
        }
    }

    private fun visibleResultKeys(screen: PreferenceGroup): Set<String> = buildSet {
        for (index in 0 until screen.preferenceCount) {
            val category = screen.getPreference(index) as? PreferenceCategory ?: continue
            if (!category.isVisible) continue
            for (childIndex in 0 until category.preferenceCount) {
                val row = category.getPreference(childIndex)
                if (row.isVisible) row.key?.let(::add)
            }
        }
    }
}
