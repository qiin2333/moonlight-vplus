package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownSurfaceRendererTest {
    @Test fun badgeOpacityScalesWithTheTextIncludingFullyTransparentRgb() {
        assertEquals(0, CrownSurfaceRenderer.combineBadgeAlpha(0x00FFFFFF))
        assertEquals(102, CrownSurfaceRenderer.combineBadgeAlpha(0x80001234.toInt()))
        assertEquals(204, CrownSurfaceRenderer.combineBadgeAlpha(0xFF000000.toInt()))
    }

    @Test fun onlyFullyTransparentHiddenSticksSkipAllRuntimeEffects() {
        val transparent = 0x00FFFFFF
        val faint = 0x01000000
        assertTrue(CrownSurfaceRenderer.isStickTransparent(transparent, 0, 0x00FF0000))
        assertFalse(CrownSurfaceRenderer.isStickTransparent(faint, transparent, 0))
        assertFalse(CrownSurfaceRenderer.isStickTransparent(0, faint, transparent))
        assertFalse(CrownSurfaceRenderer.isStickTransparent(transparent, 0, faint))
    }
}
