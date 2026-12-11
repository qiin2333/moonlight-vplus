package com.limelight.utils

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.nvstream.http.NvApp
import com.limelight.preferences.PreferenceConfiguration
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppSettingsManagerResolutionTest {
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            super.getSharedPreferences("app_settings_resolution_test_$name", mode)
    }
    private val globalPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val lastSettingsPreferences = context.getSharedPreferences("app_last_settings", Context.MODE_PRIVATE)
    private val manager = AppSettingsManager(context)
    private val app = NvApp("Resolution scale test", 17, false)
    private val computerUuid = "resolution-scale-test"

    @Before
    @After
    fun clearIsolatedPreferences() {
        assertTrue(globalPreferences.edit().clear().commit())
        assertTrue(lastSettingsPreferences.edit().clear().commit())
    }

    @Test
    fun meteredBitrateCopyPreservesScaleThroughLastSettingsRoundTrip() {
        assertEquals(100, PreferenceConfiguration().resolutionScale)
        for (scale in listOf(50, 100, 150, 400)) {
            val active = PreferenceConfiguration().apply {
                width = 1920
                height = 1080
                fps = 60
                bitrate = 10_000
                resolutionScale = scale
            }
            // Match Game's metered-session save path, retaining the normal bitrate.
            val saved = active.copy().apply { bitrate = 20_000 }
            assertEquals(scale, saved.resolutionScale)
            manager.saveAppLastSettings(computerUuid, app, saved)
            val restored = requireNotNull(manager.getAppLastSettings(computerUuid, app))
            assertEquals(scale, restored.resolutionScale)

            val intent = Intent()
            AppSettingsManager.addLastSettingsToIntent(intent, restored)
            val session = PreferenceConfiguration()
            assertTrue(manager.applyLastSettingsFromIntent(intent, session))
            assertEquals(scale, session.resolutionScale)
            assertEquals(20_000, session.bitrate)
        }
    }

    @Test
    fun invalidStoredAndIntentScalesFallBackToUnscaled() {
        assertEquals(100, PreferenceConfiguration.readPreferences(context).resolutionScale)
        for (scale in listOf(0, -1, 150)) {
            val expected = if (scale > 0) scale else 100
            assertTrue(globalPreferences.edit()
                .putInt(PreferenceConfiguration.HOST_SCALE_PREF_STRING, scale).commit())
            assertEquals(expected, PreferenceConfiguration.readPreferences(context).resolutionScale)

            val record = JSONObject().put("resolutionScale", scale)
            assertTrue(lastSettingsPreferences.edit()
                .putString("${computerUuid}_${app.appId}", record.toString()).commit())
            val restored = requireNotNull(manager.getAppLastSettings(computerUuid, app))
            assertEquals(expected, restored.resolutionScale)

            val intent = Intent()
            AppSettingsManager.addLastSettingsToIntent(intent, restored)
            // Inject the raw legacy value to exercise the Intent boundary independently.
            intent.putExtra("LastSettingsResolutionScale", scale)
            val session = PreferenceConfiguration().apply { resolutionScale = 200 }
            assertTrue(manager.applyLastSettingsFromIntent(intent, session))
            assertEquals(expected, session.resolutionScale)

            intent.removeExtra("LastSettingsResolutionScale")
            session.resolutionScale = 200
            assertTrue(manager.applyLastSettingsFromIntent(intent, session))
            assertEquals(200, session.resolutionScale)
        }
    }

    @Test
    fun savedDimensionsReplaceInheritedResolutionMode() {
        for (custom in listOf(false, true)) {
            val saved = PreferenceConfiguration().apply {
                width = if (custom) 2222 else 1920
                height = if (custom) 1111 else 1080
            }
            val intent = Intent()
            AppSettingsManager.addLastSettingsToIntent(intent, saved)
            val session = PreferenceConfiguration().apply {
                isNativeResolution = true
                isCustomResolution = !custom
            }

            assertTrue(manager.applyLastSettingsFromIntent(intent, session))

            assertEquals(saved.width, session.width)
            assertEquals(saved.height, session.height)
            assertFalse(session.isNativeResolution)
            assertEquals(custom, session.isCustomResolution)
        }
    }

    @Test
    fun intentWithoutDimensionsPreservesSessionResolutionMode() {
        val intent = Intent()
        AppSettingsManager.addLastSettingsToIntent(intent, PreferenceConfiguration())
        intent.removeExtra("LastSettingsWidth")
        intent.removeExtra("LastSettingsHeight")
        val session = PreferenceConfiguration().apply {
            width = 2560
            height = 1440
            isNativeResolution = true
        }

        assertTrue(manager.applyLastSettingsFromIntent(intent, session))

        assertEquals(2560, session.width)
        assertEquals(1440, session.height)
        assertTrue(session.isNativeResolution)
        assertFalse(session.isCustomResolution)
    }
}
