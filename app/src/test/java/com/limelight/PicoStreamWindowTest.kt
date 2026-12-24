package com.limelight

import com.limelight.PicoStreamWindow.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PicoStreamWindowTest {
    private val min = Size(640, 360)
    private val max = Size(5400, 3600)

    @Test
    fun keepsNativeStreamDimensionsWithinBounds() {
        for (size in listOf(Size(3440, 1440), Size(2560, 1440), Size(2944, 1840), min, max)) {
            assertEquals(size, size.fit(min, max))
        }
    }

    @Test
    fun scalesBothAxesWhenEitherExceedsItsLimit() {
        assertEquals(Size(5400, 2250), Size(7680, 3200).fit(min, max))
        assertEquals(Size(1800, 3600), Size(2160, 4320).fit(min, max))
    }

    @Test
    fun scalesUpToMeetBothMinimumDimensions() {
        assertEquals(Size(720, 360), Size(320, 160).fit(min, max))
        assertEquals(Size(640, 480), Size(320, 240).fit(min, max))
    }

    @Test
    fun leavesExistingLayoutAloneForInvalidOrIncompatibleBounds() {
        assertNull(Size(0, 1440).fit(min, max))
        assertNull(Size(2560, -1).fit(min, max))
        assertNull(Size(2560, 1440).fit(min, Size(0, 0)))
        assertNull(Size(10000, 100).fit(min, max))
    }

    @Test
    fun unavailableWithoutPicoFramework() {
        assertNull(PicoStreamWindow.createIfSupported())
    }
}
