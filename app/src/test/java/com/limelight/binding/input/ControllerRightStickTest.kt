package com.limelight.binding.input

import com.limelight.binding.input.ControllerRightStick.GyroScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerRightStickTest {
    @Test fun systemFocusLossCanDistinguishSharedGyroFromDriverMotion() {
        val stick = ControllerRightStick()
        stick.physicalY = 8200
        stick.setGyro(0, 3400, GyroScope.SLOT)
        assertTrue(stick.hasSlotGyro)
        stick.clearGyro()
        assertFalse(stick.hasSlotGyro)
        assertEquals(8200, stick.y.toInt())
        stick.setGyro(0, 3400, GyroScope.DEVICE)
        assertFalse(stick.hasSlotGyro)
        assertEquals(11600, stick.y.toInt())
    }

    @Test fun releaseWithoutAnotherStickEventRemovesBothGyroAxes() {
        val stick = ControllerRightStick()
        repeat(3) {
            stick.setGyro(3000, -12000, GyroScope.SLOT)
            assertEquals(-12000, stick.y.toInt())
            assertTrue(stick.clearGyro())
            assertEquals(0, stick.x.toInt())
            assertEquals(0, stick.y.toInt())
            assertFalse(stick.clearGyro())
        }
    }

    @Test fun releasePreservesLatestPhysicalPositionEvenAfterSaturation() {
        val stick = ControllerRightStick()
        stick.setGyro(16000, -16000, GyroScope.SLOT)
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
        stick.setGyro(1200, 1200, GyroScope.SLOT)
        assertEquals(1200, stick.x.toInt())
        assertEquals(687, stick.y.toInt())
        stick.clearGyro()
        assertEquals(512, stick.x.toInt())
        assertEquals(-513, stick.y.toInt())
    }

    @Test fun gyroCrossingZeroKeepsDeadzoneUntilRelease() {
        val stick = ControllerRightStick()
        stick.physicalX = 400
        stick.physicalY = 16000
        for (x in listOf(-1, 0, 1, 0)) {
            stick.setGyro(x.toShort(), 0, GyroScope.DEVICE)
            assertEquals(x, stick.x.toInt())
            assertEquals(16000, stick.y.toInt())
        }
        assertTrue(stick.clearGyro())
        assertEquals(400, stick.x.toInt())
        assertFalse(stick.clearGyro())
    }

    @Test fun anotherHoldOnlyKeepsSharedSamplesAlive() {
        val stick = ControllerRightStick()
        stick.setGyro(0, 14000, GyroScope.DEVICE)
        assertFalse(stick.shouldClearGyro(deviceHeld = true, slotHeld = true))
        assertTrue(stick.shouldClearGyro(deviceHeld = false, slotHeld = true))

        // The phone fallback can write to the same context as the USB driver.
        stick.setGyro(0, -6000, GyroScope.SLOT)
        assertFalse(stick.shouldClearGyro(deviceHeld = false, slotHeld = true))
        assertTrue(stick.shouldClearGyro(deviceHeld = false, slotHeld = false))
    }

    @Test fun wheelDismissalKeepsPhysicalStickUntilAFreshSampleArrives() {
        val stick = ControllerRightStick()
        stick.physicalY = -9000
        stick.setGyro(0, -11832, GyroScope.SLOT)
        assertEquals(-20832, stick.y.toInt())
        stick.clearGyro()
        repeat(2) { assertEquals(-9000, stick.y.toInt()) }
        stick.setGyro(0, 8191, GyroScope.SLOT)
        assertEquals(-809, stick.y.toInt())
    }

    @Test fun driverCaptureClearsBothInputsBeforeButtonOnlyReports() {
        val stick = ControllerRightStick()
        stick.physicalY = 9000
        stick.setGyro(11000, -13000, GyroScope.DEVICE)
        stick.clear()
        assertEquals(0, stick.x.toInt())
        assertEquals(0, stick.y.toInt())
        assertFalse(stick.clearGyro())
    }
}
