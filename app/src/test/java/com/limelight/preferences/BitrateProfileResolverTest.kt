package com.limelight.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class BitrateProfileResolverTest {
    @Test
    fun meteredNetworkOnlySelectsTheMeteredProfileWhenDualBitrateIsEnabled() {
        assertEquals(BitrateProfile.METERED, BitrateProfileResolver.resolve(true, true))
        assertEquals(BitrateProfile.NORMAL, BitrateProfileResolver.resolve(true, false))
        assertEquals(BitrateProfile.NORMAL, BitrateProfileResolver.resolve(false, true))
        assertEquals(BitrateProfile.NORMAL, BitrateProfileResolver.resolve(false, false))
    }

    @Test
    fun defaultMeteredBitrateIsHalfOfNormalButNeverBelowTheFloor() {
        assertEquals(10_000, PreferenceConfiguration.getDefaultMeteredBitrate(20_000))
        assertEquals(500, PreferenceConfiguration.getDefaultMeteredBitrate(600))
        assertEquals(500, PreferenceConfiguration.getDefaultMeteredBitrate(0))
    }
}
