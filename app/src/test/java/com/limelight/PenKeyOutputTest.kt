package com.limelight

import com.limelight.nvstream.input.PenKeyOutput
import org.junit.Assert.assertEquals
import org.junit.Test

class PenKeyOutputTest {
    private val sent = mutableListOf<String>()
    private val output = PenKeyOutput({ code, direction, mods, _ ->
        sent += "${code.toInt() and 255}/$direction/$mods"
    }, { button, down -> sent += "m$button/$down" })

    @Test fun physicalCtrlAndVirtualShiftAreRespected() {
        output.key(163, 3, 2, 0)
        output.press(1, "k113+k54")
        output.release(1)
        output.key(160, 3, 1, 0, true)
        output.press(2, "k113+k54")
        output.release(2)
        assertEquals(listOf("163/3/2", "90/3/2", "90/4/2", "160/3/1"), sent)
    }

    @Test fun borrowedRightCtrlIsHeldUntilThePenReleasesItsLetter() {
        output.key(163, 3, 2, 0)
        output.press(1, "k113+k54")
        output.key(163, 4, 0, 0)
        assertEquals(listOf("163/3/2", "90/3/2"), sent)
        output.release(1)
        assertEquals(listOf("163/3/2", "90/3/2", "90/4/2", "163/4/0"), sent)
    }

    @Test fun twoOwnersAndRepeatedDownHoldUntilLastRelease() {
        output.press(1, "k57")
        output.press(1, "k57")
        output.press(2, "k57")
        output.release(1)
        assertEquals(listOf("164/3/4"), sent)
        output.release(2)
        assertEquals(listOf("164/3/4", "164/4/0"), sent)
    }

    @Test fun mouseAndKeyboardReleaseInReverseOrder() {
        output.press(1, "k113+k29+m5")
        output.release(1)
        assertEquals(listOf("162/3/2","65/3/2","m5/true","m5/false","65/4/2","162/4/0"), sent)
    }

    @Test fun mouseOwnershipSurvivesLatePhysicalPress() {
        output.press(1, "m3")
        output.button(3, true)
        output.release(1)
        assertEquals(listOf("m3/true"), sent)
        output.button(3, false)
        assertEquals(listOf("m3/true","m3/false"), sent)
    }
}
