package com.limelight.framegen

import com.limelight.nvstream.jni.MoonBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PyrowaveFramegenPolicyTest {

    @Test
    fun pyrowaveWithZeroFg_allowsSdrAndSupportedHdrModes() {
        val supportedModes = listOf(
            MoonBridge.HDR_MODE_SDR,
            MoonBridge.HDR_MODE_HDR10,
            MoonBridge.HDR_MODE_HLG,
            MoonBridge.HDR_MODE_HDR10_PLUS,
            MoonBridge.HDR_MODE_DOLBY_VISION,
            MoonBridge.HDR_MODE_DOLBY_VISION_84
        )
        for (hdrMode in supportedModes) {
            val fgRequested = PyrowaveFramegenPolicy.shouldRequestFramegen(
                framegenRequestedByPreference = true,
                pyrowaveSelected = true,
                isExternalDisplay = false,
                useZeroFgBackend = true,
                hdrMode = hdrMode,
                inputFps = 60,
                width = 2560,
                height = 1440
            )
            assertTrue("Expected framegen allowed for hdrMode=$hdrMode", fgRequested)

            if (hdrMode != MoonBridge.HDR_MODE_SDR) {
                val hdrEnabled = PyrowaveFramegenPolicy.shouldEnablePyrowaveHdr(
                    willStreamHdr = true,
                    pyrowaveSelected = true,
                    pyrowaveRequestedHdrMode = hdrMode,
                    framegenRequested = fgRequested,
                    preferredColorSpaceIsRec709 = true,
                    useZeroFgBackend = true
                )
                assertTrue("Expected PyroWave HDR enabled for hdrMode=$hdrMode", hdrEnabled)
            }

            assertNull(
                "Expected no unavailable reason for hdrMode=$hdrMode",
                PyrowaveFramegenPolicy.resolveUnavailableReason(
                    pyrowaveSelected = true,
                    useZeroFgBackend = true,
                    isExternalDisplay = false,
                    isNativeVivid = PyrowaveFramegenPolicy.isNativeVividMode(hdrMode),
                    inputFps = 60,
                    width = 2560,
                    height = 1440
                )
            )
        }
    }

    @Test
    fun pyrowaveWithLsfg_blocksFramegenAndKeepsHdrWhenOff() {
        val fgRequested = PyrowaveFramegenPolicy.shouldRequestFramegen(
            framegenRequestedByPreference = true,
            pyrowaveSelected = true,
            isExternalDisplay = false,
            useZeroFgBackend = false,
            hdrMode = MoonBridge.HDR_MODE_HDR10,
            inputFps = 60,
            width = 2560,
            height = 1440
        )
        assertFalse(fgRequested)
        assertTrue(
            PyrowaveFramegenPolicy.shouldEnablePyrowaveHdr(
                willStreamHdr = true,
                pyrowaveSelected = true,
                pyrowaveRequestedHdrMode = MoonBridge.HDR_MODE_HDR10,
                framegenRequested = fgRequested,
                preferredColorSpaceIsRec709 = true,
                useZeroFgBackend = false
            )
        )
        assertEquals(
            "pyrowave",
            PyrowaveFramegenPolicy.resolveUnavailableReason(
                pyrowaveSelected = true,
                useZeroFgBackend = false,
                isExternalDisplay = false,
                isNativeVivid = false,
                inputFps = 60,
                width = 2560,
                height = 1440
            )
        )
    }

    @Test
    fun pyrowaveWithNativeVivid_keepsDirectHdrOutput() {
        val vividModes = listOf(MoonBridge.HDR_MODE_VIVID_PQ, MoonBridge.HDR_MODE_VIVID_HLG)
        for (hdrMode in vividModes) {
            assertTrue(PyrowaveFramegenPolicy.isNativeVividMode(hdrMode))
            assertFalse(PyrowaveFramegenPolicy.isHdrModeSupportedWithZeroFg(hdrMode))
            val fgRequested = PyrowaveFramegenPolicy.shouldRequestFramegen(
                framegenRequestedByPreference = true,
                pyrowaveSelected = true,
                isExternalDisplay = false,
                useZeroFgBackend = true,
                hdrMode = hdrMode,
                inputFps = 60,
                width = 2560,
                height = 1440
            )
            assertFalse("Expected Vivid direct output for hdrMode=$hdrMode", fgRequested)
            assertTrue(
                PyrowaveFramegenPolicy.shouldEnablePyrowaveHdr(
                    willStreamHdr = true,
                    pyrowaveSelected = true,
                    pyrowaveRequestedHdrMode = hdrMode,
                    framegenRequested = fgRequested,
                    preferredColorSpaceIsRec709 = true,
                    useZeroFgBackend = true
                )
            )
            assertEquals(
                "pyrowave",
                PyrowaveFramegenPolicy.resolveUnavailableReason(
                    pyrowaveSelected = true,
                    useZeroFgBackend = true,
                    isExternalDisplay = false,
                    isNativeVivid = true,
                    inputFps = 60,
                    width = 2560,
                    height = 1440
                )
            )
        }
    }

    @Test
    fun externalDisplayAndHighFpsAndOversizedRes_rejectFramegen() {
        assertFalse(
            PyrowaveFramegenPolicy.shouldRequestFramegen(
                framegenRequestedByPreference = true,
                pyrowaveSelected = true,
                isExternalDisplay = true,
                useZeroFgBackend = true,
                hdrMode = MoonBridge.HDR_MODE_SDR,
                inputFps = 60,
                width = 1920,
                height = 1080
            )
        )
        assertEquals(
            "external_display",
            PyrowaveFramegenPolicy.resolveUnavailableReason(
                pyrowaveSelected = true,
                useZeroFgBackend = true,
                isExternalDisplay = true,
                isNativeVivid = false,
                inputFps = 60,
                width = 1920,
                height = 1080
            )
        )
        assertFalse(
            PyrowaveFramegenPolicy.shouldRequestFramegen(
                framegenRequestedByPreference = true,
                pyrowaveSelected = true,
                isExternalDisplay = false,
                useZeroFgBackend = true,
                hdrMode = MoonBridge.HDR_MODE_SDR,
                inputFps = 144,
                width = 1920,
                height = 1080
            )
        )
        assertEquals(
            "fps_cap",
            PyrowaveFramegenPolicy.resolveUnavailableReason(
                pyrowaveSelected = true,
                useZeroFgBackend = true,
                isExternalDisplay = false,
                isNativeVivid = false,
                inputFps = 144,
                width = 1920,
                height = 1080
            )
        )
        assertFalse(
            PyrowaveFramegenPolicy.isAllowed(
                useZeroFgBackend = true,
                isExternalDisplay = false,
                isNativeVivid = false,
                inputFps = 60,
                width = 5120,
                height = 2880
            )
        )
        assertEquals(
            "resolution",
            PyrowaveFramegenPolicy.resolveUnavailableReason(
                pyrowaveSelected = true,
                useZeroFgBackend = true,
                isExternalDisplay = false,
                isNativeVivid = false,
                inputFps = 60,
                width = 5120,
                height = 2880
            )
        )
    }

    @Test
    fun pyrowaveDynamicToggle_activeMenuModeAndNonRec709Guard() {
        assertEquals(
            FramegenRuntimePlanner.MODE_OFF,
            FramegenRuntimePlanner.activeMenuMode(captureActive = false, multiplierMode = "3x")
        )
        assertEquals(
            "3x",
            FramegenRuntimePlanner.activeMenuMode(captureActive = true, multiplierMode = "3x")
        )
        assertFalse(
            PyrowaveFramegenPolicy.shouldEnablePyrowaveHdr(
                willStreamHdr = true,
                pyrowaveSelected = true,
                pyrowaveRequestedHdrMode = MoonBridge.HDR_MODE_HDR10,
                framegenRequested = true,
                preferredColorSpaceIsRec709 = false,
                useZeroFgBackend = true
            )
        )
    }
}
