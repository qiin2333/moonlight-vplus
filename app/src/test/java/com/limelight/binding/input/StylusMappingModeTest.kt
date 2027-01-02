package com.limelight.binding.input

import org.junit.Assert.assertEquals
import org.junit.Test

class StylusMappingModeTest {
    @Test
    fun parsesKnownValues() {
        assertEquals(StylusMappingMode.NATIVE, StylusMappingMode.parse("native"))
        assertEquals(StylusMappingMode.MOUSE, StylusMappingMode.parse("mouse"))
        assertEquals(StylusMappingMode.TOUCH, StylusMappingMode.parse("touch"))
        assertEquals(StylusMappingMode.MOUSE, StylusMappingMode.parse(" MOUSE "))
    }

    @Test
    fun invalidOrMissingValueFallsBackToNative() {
        assertEquals(StylusMappingMode.NATIVE, StylusMappingMode.parse(null))
        assertEquals(StylusMappingMode.NATIVE, StylusMappingMode.parse(""))
        assertEquals(StylusMappingMode.NATIVE, StylusMappingMode.parse("pen"))
    }

    @Test
    fun preferenceKeyIsIndependent() {
        assertEquals("stylus_mapping_mode", StylusMappingMode.PREF_KEY)
    }
}
