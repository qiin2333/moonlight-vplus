package com.limelight.preferences

import com.limelight.preferences.PreferenceConfiguration.FormatOption
import org.junit.Assert.assertEquals
import org.junit.Test

class Sdr10FormatTest {
    @Test
    fun independentSdr10IsLimitedToAutoHevcAndAv1() {
        assertEquals(
            setOf(FormatOption.AUTO, FormatOption.FORCE_HEVC, FormatOption.FORCE_AV1),
            FormatOption.entries.filter { it.supportsSdr10 }.toSet(),
        )
    }
}
