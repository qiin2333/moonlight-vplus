package com.limelight.framegen

import android.content.SharedPreferences
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.FramegenSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun resolveInternalWidthForPreset_scalesAllPresetsForTabletAndPhone() {
        // 2560 stream: clarity 0.75x -> 1920, balanced 0.50x -> 1280, performance 0.25x -> 640
        assertEquals(1920, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_CLARITY, true, 2560))
        assertEquals(1280, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_BALANCED, true, 2560))
        assertEquals(640, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_PERFORMANCE, true, 2560))
        // 2656 phone stream: clarity 0.75x -> 1984 (ZeroFG uncapped to 3840), balanced -> 1328, performance -> 656
        assertEquals(1984, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_CLARITY, true, 2656))
        assertEquals(1328, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_BALANCED, true, 2656))
        assertEquals(656, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_PERFORMANCE, true, 2656))
        // Custom 100% on ZeroFG passes full native width without 1920 clamp (so fg==present skips FSR1)
        assertEquals(2560, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_CUSTOM, true, 2560, 100))
        assertEquals(2656, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_CUSTOM, true, 2656, 100))
        assertEquals(3408, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_CUSTOM, true, 3408, 100))
        // LSFG stays capped at 1920 to protect low-end shader cost
        assertEquals(1920, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_CUSTOM, false, 2560, 100))
        assertEquals(1024, FramegenSettings.resolveInternalWidthForPreset(FramegenSettings.QUALITY_CUSTOM, true, 2560, 40))
        // Capture resolution covers 2560x1440, 2656x1220, tablet native 3408x2272, and 4K 3840x2160
        assertEquals(true, FramegenSettings.isCaptureResolutionSupported(2560, 1440))
        assertEquals(true, FramegenSettings.isCaptureResolutionSupported(2656, 1220))
        assertEquals(true, FramegenSettings.isCaptureResolutionSupported(3408, 2272))
        assertEquals(true, FramegenSettings.isCaptureResolutionSupported(3840, 2160))
    }

    @Test
    fun shouldUse_allowsZeroFgForHdrStreams() {
        val prefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_ZEROFG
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

    @Test
    fun buildConfigForStream_allowsZeroFgForHdr10AndHlg() {
        val prefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_ZEROFG,
                FramegenSettings.PREF_MULTIPLIER_MODE to FramegenSettings.MULTIPLIER_4X
            )
        )

        val hdr10Config = FramegenRuntimePlanner.buildConfigForStream(
            prefs = prefs,
            width = 2560,
            height = 1440,
            inputFps = 30,
            inputHdrEnabled = true,
            inputHdrMode = MoonBridge.HDR_MODE_HDR10,
            inputHdrFullRange = true,
            maxDisplayFps = 120,
            isReady = true
        )
        assertNotNull(hdr10Config)
        assertTrue(hdr10Config!!.inputHdrEnabled)
        assertEquals(MoonBridge.HDR_MODE_HDR10, hdr10Config.inputHdrMode)
        assertTrue(hdr10Config.inputHdrFullRange)
        assertEquals(120, hdr10Config.presentationFps)

        val hlgConfig = FramegenRuntimePlanner.buildConfigForStream(
            prefs = prefs,
            width = 2560,
            height = 1440,
            inputFps = 30,
            inputHdrEnabled = true,
            inputHdrMode = MoonBridge.HDR_MODE_HLG,
            inputHdrFullRange = false,
            maxDisplayFps = 120,
            isReady = true
        )
        assertNotNull(hlgConfig)
        assertTrue(hlgConfig!!.inputHdrEnabled)
        assertEquals(MoonBridge.HDR_MODE_HLG, hlgConfig.inputHdrMode)
        assertFalse(hlgConfig.inputHdrFullRange)
        assertEquals(120, hlgConfig.presentationFps)

        val sdrConfig = FramegenRuntimePlanner.buildConfigForStream(
            prefs = prefs,
            width = 2560,
            height = 1440,
            inputFps = 30,
            inputHdrEnabled = false,
            inputHdrMode = MoonBridge.HDR_MODE_HDR10,
            inputHdrFullRange = true,
            maxDisplayFps = 120,
            isReady = true
        )
        assertNotNull(sdrConfig)
        assertFalse(sdrConfig!!.inputHdrEnabled)
        assertEquals(MoonBridge.HDR_MODE_SDR, sdrConfig.inputHdrMode)
        assertFalse(sdrConfig.inputHdrFullRange)
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_MAILBOX, sdrConfig.sdrPresentModeCode)
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_MAILBOX, sdrConfig.hdrPresentModeCode)
    }

    @Test
    fun swapchainPresentModes_defaultAndOverrides() {
        val emptyPrefs = inMemoryPrefs(emptyMap())
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_MAILBOX, FramegenSettings.sdrPresentMode(emptyPrefs))
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_MAILBOX, FramegenSettings.sdrPresentModeCode(emptyPrefs))
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_MAILBOX, FramegenSettings.hdrPresentMode(emptyPrefs))
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_MAILBOX, FramegenSettings.hdrPresentModeCode(emptyPrefs))

        val overridePrefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_ZEROFG,
                FramegenSettings.PREF_SDR_PRESENT_MODE to FramegenSettings.SWAPCHAIN_MODE_FIFO,
                FramegenSettings.PREF_HDR_PRESENT_MODE to FramegenSettings.SWAPCHAIN_MODE_FIFO
            )
        )
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_FIFO, FramegenSettings.sdrPresentMode(overridePrefs))
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_FIFO, FramegenSettings.hdrPresentMode(overridePrefs))

        val cfg = FramegenRuntimePlanner.buildConfigForStream(
            prefs = overridePrefs,
            width = 2560,
            height = 1440,
            inputFps = 60,
            inputHdrEnabled = true,
            inputHdrMode = MoonBridge.HDR_MODE_HDR10,
            inputHdrFullRange = true,
            maxDisplayFps = 120,
            isReady = true
        )
        assertNotNull(cfg)
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_FIFO, cfg!!.sdrPresentModeCode)
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_FIFO, cfg.hdrPresentModeCode)

        val unknownPrefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_SDR_PRESENT_MODE to "invalid",
                FramegenSettings.PREF_HDR_PRESENT_MODE to "invalid"
            )
        )
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_MAILBOX, FramegenSettings.sdrPresentMode(unknownPrefs))
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_MAILBOX, FramegenSettings.hdrPresentMode(unknownPrefs))
    }

    @Test
    fun swapchainPresentModes_asymmetricSdrAndHdrOverrides() {
        val fifoMailboxPrefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_ZEROFG,
                FramegenSettings.PREF_SDR_PRESENT_MODE to FramegenSettings.SWAPCHAIN_MODE_FIFO,
                FramegenSettings.PREF_HDR_PRESENT_MODE to FramegenSettings.SWAPCHAIN_MODE_MAILBOX
            )
        )
        val cfg1 = FramegenRuntimePlanner.buildConfigForStream(
            prefs = fifoMailboxPrefs,
            width = 2560,
            height = 1440,
            inputFps = 60,
            inputHdrEnabled = true,
            inputHdrMode = MoonBridge.HDR_MODE_HDR10,
            inputHdrFullRange = true,
            maxDisplayFps = 120,
            isReady = true
        )
        assertNotNull(cfg1)
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_FIFO, cfg1!!.sdrPresentModeCode)
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_MAILBOX, cfg1.hdrPresentModeCode)

        val mailboxFifoPrefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_ZEROFG,
                FramegenSettings.PREF_SDR_PRESENT_MODE to FramegenSettings.SWAPCHAIN_MODE_MAILBOX,
                FramegenSettings.PREF_HDR_PRESENT_MODE to FramegenSettings.SWAPCHAIN_MODE_FIFO
            )
        )
        val cfg2 = FramegenRuntimePlanner.buildConfigForStream(
            prefs = mailboxFifoPrefs,
            width = 2560,
            height = 1440,
            inputFps = 60,
            inputHdrEnabled = true,
            inputHdrMode = MoonBridge.HDR_MODE_HDR10,
            inputHdrFullRange = true,
            maxDisplayFps = 120,
            isReady = true
        )
        assertNotNull(cfg2)
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_MAILBOX, cfg2!!.sdrPresentModeCode)
        assertEquals(FramegenSettings.SWAPCHAIN_MODE_CODE_FIFO, cfg2.hdrPresentModeCode)
    }

    @Test
    fun menuModesForBackend_andAdaptiveCap() {
        assertEquals(
            listOf(FramegenRuntimePlanner.MODE_OFF, FramegenSettings.MULTIPLIER_2X),
            FramegenRuntimePlanner.menuModesForBackend(useZeroFg = false)
        )
        assertEquals(
            FramegenSettings.MULTIPLIER_2X,
            FramegenRuntimePlanner.activeMenuMode(
                captureActive = true,
                multiplierMode = FramegenSettings.MULTIPLIER_4X,
                useZeroFg = false
            )
        )
        assertEquals(
            FramegenRuntimePlanner.MENU_MODES,
            FramegenRuntimePlanner.menuModesForBackend(useZeroFg = true)
        )
        assertEquals(
            120,
            FramegenRuntimePlanner.computePresentationFps(
                inputFps = 30,
                useZeroFg = true,
                multiplierMode = FramegenSettings.MULTIPLIER_ADAPTIVE,
                maxDisplayFps = 144
            )
        )
    }

    @Test
    fun upscaleMode_defaultsToFsr1AndSupportsBilinearOverride() {
        val emptyPrefs = inMemoryPrefs(emptyMap())
        assertEquals(FramegenSettings.UPSCALE_MODE_FSR1, FramegenSettings.upscaleMode(emptyPrefs))
        assertEquals(FramegenSettings.UPSCALE_MODE_CODE_FSR1, FramegenSettings.upscaleModeCode(emptyPrefs))

        val bilinearPrefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_ZEROFG,
                FramegenSettings.PREF_UPSCALE_MODE to FramegenSettings.UPSCALE_MODE_BILINEAR
            )
        )
        assertEquals(FramegenSettings.UPSCALE_MODE_BILINEAR, FramegenSettings.upscaleMode(bilinearPrefs))
        assertEquals(FramegenSettings.UPSCALE_MODE_CODE_BILINEAR, FramegenSettings.upscaleModeCode(bilinearPrefs))

        val cfg = FramegenRuntimePlanner.buildConfigForStream(
            prefs = bilinearPrefs,
            width = 2560,
            height = 1440,
            inputFps = 60,
            inputHdrEnabled = false,
            inputHdrMode = MoonBridge.HDR_MODE_SDR,
            inputHdrFullRange = false,
            maxDisplayFps = 120,
            isReady = true
        )
        assertNotNull(cfg)
        assertEquals(FramegenSettings.UPSCALE_MODE_CODE_BILINEAR, cfg!!.upscaleModeCode)

        val invalidPrefs = inMemoryPrefs(mapOf(FramegenSettings.PREF_UPSCALE_MODE to "invalid"))
        assertEquals(FramegenSettings.UPSCALE_MODE_FSR1, FramegenSettings.upscaleMode(invalidPrefs))
        assertEquals(FramegenSettings.UPSCALE_MODE_CODE_FSR1, FramegenSettings.upscaleModeCode(invalidPrefs))

        val sgsrPrefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to true,
                FramegenSettings.PREF_BACKEND to FramegenSettings.BACKEND_ZEROFG,
                FramegenSettings.PREF_UPSCALE_MODE to FramegenSettings.UPSCALE_MODE_SGSR1
            )
        )
        assertEquals(FramegenSettings.UPSCALE_MODE_SGSR1, FramegenSettings.upscaleMode(sgsrPrefs))
        assertEquals(FramegenSettings.UPSCALE_MODE_CODE_SGSR1, FramegenSettings.upscaleModeCode(sgsrPrefs))
        val sgsrCfg = FramegenRuntimePlanner.buildConfigForStream(
            prefs = sgsrPrefs,
            width = 2560,
            height = 1440,
            inputFps = 60,
            inputHdrEnabled = false,
            inputHdrMode = MoonBridge.HDR_MODE_SDR,
            inputHdrFullRange = false,
            maxDisplayFps = 120,
            isReady = true
        )
        assertNotNull(sgsrCfg)
        assertEquals(FramegenSettings.UPSCALE_MODE_CODE_SGSR1, sgsrCfg!!.upscaleModeCode)
        assertFalse(sgsrCfg.pureUpscaleOnly)

        val legacyOffPrefs = inMemoryPrefs(mapOf(FramegenSettings.PREF_UPSCALE_MODE to "off"))
        assertEquals(FramegenSettings.UPSCALE_MODE_BILINEAR, FramegenSettings.upscaleMode(legacyOffPrefs))
        assertEquals(FramegenSettings.UPSCALE_MODE_CODE_BILINEAR, FramegenSettings.upscaleModeCode(legacyOffPrefs))
    }

    @Test
    fun pureUpscale1x_requiresExplicitSwitch_uncapsFps_andSkipsNativeResolution() {
        // Default global upscale switch is false — never hijacks existing users.
        val defaultPrefs = inMemoryPrefs(emptyMap())
        assertFalse(FramegenSettings.isGlobalUpscaleEnabled(defaultPrefs))
        assertNull(
            FramegenRuntimePlanner.buildConfigForStream(
                prefs = defaultPrefs,
                width = 2560,
                height = 1440,
                inputFps = 120,
                inputHdrEnabled = false,
                inputHdrMode = MoonBridge.HDR_MODE_SDR,
                inputHdrFullRange = false,
                isReady = false,
                contentWidth = 3408,
                contentHeight = 1917,
                isPureUpscaleReady = true
            )
        )

        // Explicit global upscale enabled + SGSR1 on 1440p -> 3408x1917 at 120fps and 144fps.
        val sgsr1xPrefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_ENABLED to false,
                FramegenSettings.PREF_GLOBAL_UPSCALE_ENABLED to true,
                FramegenSettings.PREF_UPSCALE_MODE to FramegenSettings.UPSCALE_MODE_SGSR1
            )
        )
        for (fps in listOf(60, 90, 120, 144)) {
            val cfg = FramegenRuntimePlanner.buildConfigForStream(
                prefs = sgsr1xPrefs,
                width = 2560,
                height = 1440,
                inputFps = fps,
                inputHdrEnabled = true,
                inputHdrMode = MoonBridge.HDR_MODE_HDR10,
                inputHdrFullRange = true,
                isReady = false,
                contentWidth = 3408,
                contentHeight = 1917,
                isPureUpscaleReady = true
            )
            assertNotNull("pureUpscale 1x should work at ${fps}fps", cfg)
            assertTrue(cfg!!.pureUpscaleOnly)
            assertEquals(fps, cfg.presentationFps)
            assertEquals(FramegenSettings.MULTIPLIER_CODE_1X, cfg.multiplierModeCode)
            assertEquals(FramegenSettings.UPSCALE_MODE_CODE_SGSR1, cfg.upscaleModeCode)
            assertFalse(cfg.zeroPacerEnabled)
            assertEquals(2560, cfg.internalWidth)
        }

        // Native or downsampled stream (stream >= content) automatically skips pure upscale 1x.
        assertNull(
            FramegenRuntimePlanner.buildConfigForStream(
                prefs = sgsr1xPrefs,
                width = 3408,
                height = 1917,
                inputFps = 120,
                inputHdrEnabled = false,
                inputHdrMode = MoonBridge.HDR_MODE_SDR,
                inputHdrFullRange = false,
                isReady = false,
                contentWidth = 3408,
                contentHeight = 1917,
                isPureUpscaleReady = true
            )
        )
        assertNull(
            FramegenRuntimePlanner.buildConfigForStream(
                prefs = sgsr1xPrefs,
                width = 3840,
                height = 2160,
                inputFps = 60,
                inputHdrEnabled = false,
                inputHdrMode = MoonBridge.HDR_MODE_SDR,
                inputHdrFullRange = false,
                isReady = false,
                contentWidth = 3408,
                contentHeight = 1917,
                isPureUpscaleReady = true
            )
        )

        // Bilinear mode does not arm pure upscale 1x interception.
        val bilinear1xPrefs = inMemoryPrefs(
            mapOf(
                FramegenSettings.PREF_GLOBAL_UPSCALE_ENABLED to true,
                FramegenSettings.PREF_UPSCALE_MODE to FramegenSettings.UPSCALE_MODE_BILINEAR
            )
        )
        assertNull(
            FramegenRuntimePlanner.buildConfigForStream(
                prefs = bilinear1xPrefs,
                width = 1920,
                height = 1080,
                inputFps = 120,
                inputHdrEnabled = false,
                inputHdrMode = MoonBridge.HDR_MODE_SDR,
                inputHdrFullRange = false,
                isReady = false,
                contentWidth = 3408,
                contentHeight = 1917,
                isPureUpscaleReady = true
            )
        )

        // Content display size helper: 16:9 stream on 3408x2272 tablet -> 3408x1917 (letterboxed), 3408x2272 (stretched).
        assertEquals(
            3408 to 1917,
            FramegenRuntimePlanner.computeContentDisplaySize(2560, 1440, 3408, 2272, stretchVideo = false)
        )
        assertEquals(
            3408 to 2272,
            FramegenRuntimePlanner.computeContentDisplaySize(2560, 1440, 3408, 2272, stretchVideo = true)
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
