package com.limelight.binding.input

import org.junit.Assert.assertEquals
import org.junit.Test

class ControllerTriggerPressureTest {
    @Test fun strongestPressureWinsForEveryPairInEitherOrder() {
        for (a in 0..255) {
            for (b in 0..255) {
                val merged = maxTriggerPressure(a.toByte(), b.toByte()).toInt() and 0xff
                assertEquals("trigger pressures $a and $b", maxOf(a, b), merged)
            }
        }
    }
}
