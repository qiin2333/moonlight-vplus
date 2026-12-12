package com.limelight.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class ExternalMouseModeTest {
    @Test
    fun externalMouseSwitchesInBothDirectionsWithoutSelectingTrackpad() {
        val modes = listOf(true, false, true).map { desktop ->
            ExternalMouseMode.resolve(externalMouseSelected = true, desktopModeSupported = true, desktop)
        }
        assertEquals(listOf(ExternalMouseMode.SYSTEM_POINTER, ExternalMouseMode.RELATIVE_CAPTURE,
            ExternalMouseMode.SYSTEM_POINTER), modes)
    }

    @Test
    fun negotiatedHintOverridesTheManualBaselineOnlyInSupportedMouseModes() {
        for (hint in listOf(true, false)) {
            assertEquals(hint, activeMouseModeHint(hint, true, true, true, false))
            assertEquals(null, activeMouseModeHint(hint, false, true, true, false))
            assertEquals(null, activeMouseModeHint(hint, true, false, true, false))
            assertEquals(null, activeMouseModeHint(hint, true, true, false, false))
            assertEquals(null, activeMouseModeHint(hint, true, true, true, true))
        }
        assertEquals(null, activeMouseModeHint(null, true, true, true, false))
    }

    @Test
    fun devicesWithoutTheSwitchKeepTheirExistingSystemPointer() {
        for (desktop in listOf(true, false)) {
            assertEquals(ExternalMouseMode.SYSTEM_POINTER, ExternalMouseMode.resolve(true, false, desktop))
            assertEquals(ExternalMouseMode.OTHER_PRESET, ExternalMouseMode.resolve(false, true, desktop))
        }
    }
}
