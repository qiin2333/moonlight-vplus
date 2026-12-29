package com.limelight.framegen

import android.content.SharedPreferences
import com.limelight.preferences.FramegenSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FramegenRuntimePlannerTest {

    @Test
    fun computePresentationFps_respectsZeroFgMultiplierAndCap() {
        assertEquals(60, FramegenRuntimePlanner.computePresentationFps(30, true, FramegenSettings.MULTIPLIER_2X, 120))
        assertEquals(90, FramegenRuntimePlanner.computePresentationFps(30, true, FramegenSettings.MULTIPLIER_3X, 120))
        assertEquals(120, FramegenRuntimePlanner.computePresentationFps(30, true, FramegenSettings.MULTIPLIER_4X, 120))
        assertEquals(120, FramegenRuntimePlanner.computePresentationFps(60, true, FramegenSettings.MULTIPLIER_4X, 120))
        assertEquals(144, FramegenRuntimePlanner.computePresentationFps(60, true, FramegenSettings.MULTIPLIER_3X, 144))
        assertEquals(120, FramegenRuntimePlanner.computePresentationFps(30, true, FramegenSettings.MULTIPLIER_ADAPTIVE, 120))
        assertEquals(120, FramegenRuntimePlanner.computePresentationFps(60, true, FramegenSettings.MULTIPLIER_ADAPTIVE, 120))
        // High-refresh streams at or above MAX_PRESENTATION_FPS (144) must not throw coerceIn(min > max).
        assertEquals(144, FramegenRuntimePlanner.computePresentationFps(144, true, FramegenSettings.MULTIPLIER_2X, 144))
        assertEquals(165, FramegenRuntimePlanner.computePresentationFps(165, true, FramegenSettings.MULTIPLIER_2X, 165))
        assertEquals(165, FramegenRuntimePlanner.computePresentationFps(165, true, FramegenSettings.MULTIPLIER_3X, 144))
        assertEquals(165, FramegenRuntimePlanner.computePresentationFps(165, true, FramegenSettings.MULTIPLIER_4X, 120))
        assertEquals(165, FramegenRuntimePlanner.computePresentationFps(165, true, FramegenSettings.MULTIPLIER_ADAPTIVE, 165))
    }

    @Test
    fun computePresentationFps_keepsLsfgAtDouble() {
        assertEquals(120, FramegenRuntimePlanner.computePresentationFps(60, false, FramegenSettings.MULTIPLIER_4X, 144))
        assertEquals(60, FramegenRuntimePlanner.computePresentationFps(30, false, FramegenSettings.MULTIPLIER_3X, 120))
    }

    @Test
    fun resolveQueueMax_liftsQueueForZeroFgMultipliers() {
        assertEquals(4, FramegenSettings.resolveQueueMax(2, FramegenSettings.MULTIPLIER_2X, true))
        assertEquals(5, FramegenSettings.resolveQueueMax(2, FramegenSettings.MULTIPLIER_3X, true))
        assertEquals(6, FramegenSettings.resolveQueueMax(2, FramegenSettings.MULTIPLIER_4X, true))
        assertEquals(6, FramegenSettings.resolveQueueMax(2, FramegenSettings.MULTIPLIER_ADAPTIVE, true))
        assertEquals(8, FramegenSettings.resolveQueueMax(8, FramegenSettings.MULTIPLIER_4X, true))
        assertEquals(2, FramegenSettings.resolveQueueMax(2, FramegenSettings.MULTIPLIER_4X, false))
    }

    @Test
    fun activeMenuModeAndIndex_reflectRealRuntimeState() {
        assertEquals(FramegenRuntimePlanner.MODE_OFF, FramegenRuntimePlanner.activeMenuMode(false, FramegenSettings.MULTIPLIER_4X))
        assertEquals(FramegenSettings.MULTIPLIER_2X, FramegenRuntimePlanner.activeMenuMode(true, FramegenSettings.MULTIPLIER_2X))
        assertEquals(FramegenSettings.MULTIPLIER_3X, FramegenRuntimePlanner.activeMenuMode(true, FramegenSettings.MULTIPLIER_3X))
        assertEquals(FramegenSettings.MULTIPLIER_4X, FramegenRuntimePlanner.activeMenuMode(true, FramegenSettings.MULTIPLIER_4X))
        assertEquals(FramegenSettings.MULTIPLIER_ADAPTIVE, FramegenRuntimePlanner.activeMenuMode(true, FramegenSettings.MULTIPLIER_ADAPTIVE))
        assertEquals(0, FramegenRuntimePlanner.menuModeIndex(FramegenRuntimePlanner.MODE_OFF))
        assertEquals(1, FramegenRuntimePlanner.menuModeIndex(FramegenSettings.MULTIPLIER_2X))
        assertEquals(2, FramegenRuntimePlanner.menuModeIndex(FramegenSettings.MULTIPLIER_3X))
        assertEquals(3, FramegenRuntimePlanner.menuModeIndex(FramegenSettings.MULTIPLIER_4X))
        assertEquals(4, FramegenRuntimePlanner.menuModeIndex(FramegenSettings.MULTIPLIER_ADAPTIVE))
        assertEquals(0, FramegenRuntimePlanner.menuModeIndex("unknown"))
    }

    @Test
    fun defaultQualityPreset_isClarityForZeroFgAndPerformanceForLsfg() {
        assertEquals(FramegenSettings.QUALITY_CLARITY, FramegenSettings.defaultQualityPreset(useZeroFg = true))
        assertEquals(FramegenSettings.QUALITY_PERFORMANCE, FramegenSettings.defaultQualityPreset(useZeroFg = false))
        assertEquals(
            1920,
            FramegenSettings.resolveInternalWidthForPreset(preset = null, useZeroFg = true, streamWidth = 2560)
        )
        assertEquals(
            640,
            FramegenSettings.resolveInternalWidthForPreset(preset = null, useZeroFg = false, streamWidth = 2560)
        )
        // Explicit saved preference is always preserved regardless of backend.
        assertEquals(
            640,
            FramegenSettings.resolveInternalWidthForPreset(
                preset = FramegenSettings.QUALITY_PERFORMANCE,
                useZeroFg = true,
                streamWidth = 2560
            )
        )
        assertEquals(
            1920,
            FramegenSettings.resolveInternalWidthForPreset(
                preset = FramegenSettings.QUALITY_CLARITY,
                useZeroFg = false,
                streamWidth = 2560
            )
        )
    }

    @Test
    fun shouldUse_excludesZeroFgForHdrStreams() {
        val prefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_ZEROFG
            )
        )
        assertFalse(
            FramegenRuntimePlanner.shouldUseForEvaluation(
                prefs = prefs,
                width = 1920,
                height = 1080,
                inputFps = 60,
                inputHdrEnabled = true,
                isReady = true
            )
        )
        assertTrue(
            FramegenRuntimePlanner.shouldUseForEvaluation(
                prefs = prefs,
                width = 1920,
                height = 1080,
                inputFps = 60,
                inputHdrEnabled = false,
                isReady = true
            )
        )
    }

    @Test
    fun shouldUse_keepsLsfgEnabledForHdrStreams() {
        val prefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_LSFG
            )
        )
        assertTrue(
            FramegenRuntimePlanner.shouldUseForEvaluation(
                prefs = prefs,
                width = 1920,
                height = 1080,
                inputFps = 60,
                inputHdrEnabled = true,
                isReady = true
            )
        )
    }

    private fun inMemoryPrefs(initial: Map<String, Any?>): SharedPreferences =
        object : SharedPreferences {
            private val values = initial.toMutableMap()
            override fun getAll(): MutableMap<String, *> = values.toMutableMap()
            override fun getString(key: String?, defValue: String?): String? =
                values[key] as? String ?: defValue
            @Suppress("UNCHECKED_CAST")
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
                values[key] as? MutableSet<String> ?: defValues
            override fun getInt(key: String?, defValue: Int): Int =
                values[key] as? Int ?: defValue
            override fun getLong(key: String?, defValue: Long): Long =
                values[key] as? Long ?: defValue
            override fun getFloat(key: String?, defValue: Float): Float =
                values[key] as? Float ?: defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean =
                values[key] as? Boolean ?: defValue
            override fun contains(key: String?): Boolean = values.containsKey(key)
            override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        }
}
