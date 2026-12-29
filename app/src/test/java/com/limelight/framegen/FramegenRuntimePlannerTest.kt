package com.limelight.framegen

import com.limelight.preferences.FramegenSettings
import org.junit.Assert.assertEquals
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
}
