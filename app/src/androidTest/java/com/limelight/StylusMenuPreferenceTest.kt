package com.limelight

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.preferences.PreferenceConfiguration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** PreferenceConfiguration construction loads streaming JNI and requires Android. */
@RunWith(AndroidJUnit4::class)
class StylusMenuPreferenceTest {
    @Test
    fun copyPreservesShowStylusModeInMenuDefaultAndEnabled() {
        val defaultConfig = PreferenceConfiguration()
        assertFalse(defaultConfig.showStylusModeInMenu)
        assertFalse(defaultConfig.copy().showStylusModeInMenu)

        defaultConfig.showStylusModeInMenu = true
        assertTrue(defaultConfig.copy().showStylusModeInMenu)
    }
}
