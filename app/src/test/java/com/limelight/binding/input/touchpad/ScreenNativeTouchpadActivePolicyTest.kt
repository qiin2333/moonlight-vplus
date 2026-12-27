package com.limelight.binding.input.touchpad

import com.limelight.nvstream.jni.MoonBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenNativeTouchpadActivePolicyTest {
    @Test
    fun hostSupportRequiresConnectionFrameCapabilityAndNoRuntimeUnsupportedFlag() {
        assertTrue(
            isHostScreenNativeTouchpadSupported(
                hasConnection = true,
                frameEventsAdvertised = true,
                runtimeUnsupported = false
            )
        )
        assertFalse(
            "saved preference without a connection must not activate",
            isHostScreenNativeTouchpadSupported(
                hasConnection = false,
                frameEventsAdvertised = true,
                runtimeUnsupported = false
            )
        )
        assertFalse(
            "host without LI_FF_TOUCHPAD_FRAME_EVENTS must not activate",
            isHostScreenNativeTouchpadSupported(
                hasConnection = true,
                frameEventsAdvertised = (SCREEN_TOUCHPAD_HOST_FEATURE_EVENTS and
                    MoonBridge.LI_FF_TOUCHPAD_FRAME_EVENTS) != 0,
                runtimeUnsupported = false
            )
        )
        assertFalse(
            "runtime LI_ERR_UNSUPPORTED fallback must not activate",
            isHostScreenNativeTouchpadSupported(
                hasConnection = true,
                frameEventsAdvertised = true,
                runtimeUnsupported = true
            )
        )
    }

    @Test
    fun activeRequiresAllOriginalPreferenceConditions() {
        val hostSupported = isHostScreenNativeTouchpadSupported(
            hasConnection = true,
            frameEventsAdvertised = true,
            runtimeUnsupported = false
        )
        assertTrue(
            isScreenNativeTouchpadActiveForPreferences(
                hostSupported = hostSupported,
                screenNativeTouchpad = true,
                touchscreenTrackpad = true,
                nativeMousePointer = false,
                screenDs5Touchpad = false
            )
        )

        val inactiveCases = listOf(
            "saved but unsupported" to isScreenNativeTouchpadActiveForPreferences(
                hostSupported = false,
                screenNativeTouchpad = true,
                touchscreenTrackpad = true,
                nativeMousePointer = false,
                screenDs5Touchpad = false
            ),
            "runtime unsupported" to isScreenNativeTouchpadActiveForPreferences(
                hostSupported = isHostScreenNativeTouchpadSupported(
                    hasConnection = true,
                    frameEventsAdvertised = true,
                    runtimeUnsupported = true
                ),
                screenNativeTouchpad = true,
                touchscreenTrackpad = true,
                nativeMousePointer = false,
                screenDs5Touchpad = false
            ),
            "preference off" to isScreenNativeTouchpadActiveForPreferences(
                hostSupported = true,
                screenNativeTouchpad = false,
                touchscreenTrackpad = true,
                nativeMousePointer = false,
                screenDs5Touchpad = false
            ),
            "not in touchscreen trackpad mode" to isScreenNativeTouchpadActiveForPreferences(
                hostSupported = true,
                screenNativeTouchpad = true,
                touchscreenTrackpad = false,
                nativeMousePointer = false,
                screenDs5Touchpad = false
            ),
            "native mouse pointer mode" to isScreenNativeTouchpadActiveForPreferences(
                hostSupported = true,
                screenNativeTouchpad = true,
                touchscreenTrackpad = true,
                nativeMousePointer = true,
                screenDs5Touchpad = false
            ),
            "DS5 touchpad mode" to isScreenNativeTouchpadActiveForPreferences(
                hostSupported = true,
                screenNativeTouchpad = true,
                touchscreenTrackpad = true,
                nativeMousePointer = false,
                screenDs5Touchpad = true
            ),
            "no connection" to isScreenNativeTouchpadActiveForPreferences(
                hostSupported = isHostScreenNativeTouchpadSupported(
                    hasConnection = false,
                    frameEventsAdvertised = true,
                    runtimeUnsupported = false
                ),
                screenNativeTouchpad = true,
                touchscreenTrackpad = true,
                nativeMousePointer = false,
                screenDs5Touchpad = false
            )
        )
        for ((name, active) in inactiveCases) {
            assertFalse(name, active)
        }
    }

    @Test
    fun internalEventsConstantMatchesLockedLimelightHeader() {
        assertEquals(0x10, SCREEN_TOUCHPAD_HOST_FEATURE_EVENTS)
        assertEquals(0x20, MoonBridge.LI_FF_TOUCHPAD_FRAME_EVENTS)
    }
}
