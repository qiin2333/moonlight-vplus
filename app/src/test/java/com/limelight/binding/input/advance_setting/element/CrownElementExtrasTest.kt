package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CrownElementExtrasTest {
    @Test
    fun cachedMaterialFollowsEditsRemovalAndMergedProfiles() {
        val extras = CrownElementExtras("""{"materialPressScale":0.85,"unknown":"keep"}""")
        val initial = extras.getMaterialParams()
        assertEquals(0.85f, initial.pressScale, 0f)
        assertSame(initial, extras.getMaterialParams())
        extras.set(CrownMaterialParams.KEY_PRESS_SCALE, "0.91")
        assertEquals(0.91f, extras.getMaterialParams().pressScale, 0f)
        extras.set(CrownMaterialParams.KEY_PRESS_SCALE, null)
        assertEquals(CrownMaterialParams.DEFAULT_PRESS_SCALE, extras.getMaterialParams().pressScale, 0f)
        extras.setMaterialParams(initial.copy(glowRadiusDp = 99f))
        assertEquals(CrownMaterialParams.MAX_GLOW_RADIUS_DP, extras.getMaterialParams().glowRadiusDp, 0f)
        extras.mergeJson("""{"materialGlowRadiusDp":4,"materialLockAccent":true}""")
        val expected = initial.copy(glowRadiusDp = 4f, lockAccent = true)
        assertEquals(expected, extras.getMaterialParams())
        val restored = CrownElementExtras(extras.toJson())
        assertEquals(expected, restored.getMaterialParams())
        assertEquals("keep", restored.getString("unknown"))
    }
}
