package com.limelight.binding.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerRightStickTest {
    @Test fun releaseWithoutAnotherStickEventRemovesBothGyroAxes() {
        val stick = ControllerRightStick()
        repeat(3) {
            stick.setGyro(3000, -12000)
            assertEquals(-12000, stick.y.toInt())
            assertTrue(stick.clearGyro())
            assertEquals(0, stick.x.toInt())
            assertEquals(0, stick.y.toInt())
            assertFalse(stick.clearGyro())
        }
    }

    @Test fun releasePreservesLatestPhysicalPositionEvenAfterSaturation() {
        val stick = ControllerRightStick()
        stick.setGyro(16000, -16000)
        stick.physicalX = 25000
        stick.physicalY = -25000
        assertEquals(0x7FFE, stick.x.toInt())
        assertEquals(-0x7FFE, stick.y.toInt())
        stick.clearGyro()
        assertEquals(25000, stick.x.toInt())
        assertEquals(-25000, stick.y.toInt())
        stick.physicalY = 0
        assertEquals(0, stick.y.toInt())
    }

    @Test fun smallPhysicalInputsPassThroughOutsideFusion() {
        val stick = ControllerRightStick()
        stick.physicalX = 512
        stick.physicalY = -513
        stick.setGyro(1200, 1200)
        assertEquals(1200, stick.x.toInt())
        assertEquals(687, stick.y.toInt())
        stick.clearGyro()
        assertEquals(512, stick.x.toInt())
        assertEquals(-513, stick.y.toInt())
    }

    @Test fun captureClearsBothInputsBeforeButtonOnlyReports() {
        val stick = ControllerRightStick()
        stick.physicalY = 9000
        stick.setGyro(11000, -13000)
        stick.clear()
        assertEquals(0, stick.x.toInt())
        assertEquals(0, stick.y.toInt())
        assertFalse(stick.clearGyro())
    }
}
