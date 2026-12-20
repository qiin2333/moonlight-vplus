package com.limelight.gamemenu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreeFingerPanZoomOptionTest {
    @Test
    fun rowTogglesGestureAndResetActionIsWired() {
        var count = 0
        var resets = 0
        val action = Runnable { count++ }
        val reset = Runnable { resets++ }
        val option = threeFingerPanZoomOption("Pan/Zoom", true, action, reset, "Reset pan and zoom")
        val inline = option.inlineControl as GameMenu.InlineControl.ResetToggle
        assertSame(action, option.runnable)
        assertSame(action, inline.toggleAction)
        assertSame(reset, inline.resetAction)
        assertEquals("Reset pan and zoom", inline.resetContentDescription)
        assertTrue(inline.checked)
        assertEquals(GameMenuOptionPresentation.COMPATIBLE_ACTION, option.presentation)
        assertTrue(option.isKeepDialog)
        assertFalse(option.isWithGameFocus)
        option.runnable!!.run()
        assertEquals(1, count)
        inline.toggleAction!!.run()
        assertEquals(2, count)
        inline.resetAction.run()
        assertEquals(1, resets)
    }
}
