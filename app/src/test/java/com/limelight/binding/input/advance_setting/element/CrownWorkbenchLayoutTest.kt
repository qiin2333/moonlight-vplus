package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownWorkbenchLayoutTest {
    @Test fun quickBarDocksOppositeSelectedElement() {
        // Element on the left half -> bar on the right edge.
        assertTrue(CrownWorkbenchLayout.shouldDockRight(200f, 1200))
        // Element on the right half -> bar on the left edge.
        assertFalse(CrownWorkbenchLayout.shouldDockRight(900f, 1200))
        // Center belongs to the left-dock choice (bar on the right).
        assertTrue(CrownWorkbenchLayout.shouldDockRight(600f, 1200))
    }

    @Test fun dockedLeftSnapsToScreenEdges() {
        assertEquals(1000, CrownWorkbenchLayout.dockedLeft(1200, 200, dockRight = true))
        assertEquals(0, CrownWorkbenchLayout.dockedLeft(1200, 200, dockRight = false))
        // Guard against narrow windows / oversized bars.
        assertEquals(0, CrownWorkbenchLayout.dockedLeft(120, 200, dockRight = true))
    }

    @Test fun quickBarIsVerticallyCentered() {
        assertEquals(300, CrownWorkbenchLayout.centeredTop(800, 200))
        assertEquals(0, CrownWorkbenchLayout.centeredTop(100, 200))
    }

    @Test fun topBarCollapseSlidesFullyOffScreen() {
        assertEquals(0f, CrownWorkbenchLayout.collapsedTranslationY(false, 44), 0.001f)
        assertEquals(-44f, CrownWorkbenchLayout.collapsedTranslationY(true, 44), 0.001f)
    }

    @Test fun inspectorOpenShowsOnlyInspector() {
        assertTrue(CrownWorkbenchLayout.topBarVisible(false))
        assertFalse(CrownWorkbenchLayout.topBarVisible(true))
        assertTrue(CrownWorkbenchLayout.peekVisible(collapsed = true, inspectorOpen = false))
        assertFalse(CrownWorkbenchLayout.peekVisible(collapsed = true, inspectorOpen = true))
        assertFalse(CrownWorkbenchLayout.peekVisible(collapsed = false, inspectorOpen = false))
    }

    @Test fun widthConstantsMatchApprovedVisualContract() {
        assertEquals(320, CrownWorkbenchLayout.INSPECTOR_WIDTH_DP)
        assertEquals(320, CrownWorkbenchLayout.ADD_PANEL_WIDTH_DP)
    }
}
