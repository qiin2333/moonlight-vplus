package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Test

class CrownAnchorAxisTest {
    @Test fun centerUsesShortSideScaleAndEdgesUseAxisRatio() {
        val axis = CrownAnchorAxis(400, 320, 200f / 300)
        assertEquals(230, axis.referencePosition(180))
        assertEquals(50, axis.referencePosition(40))
        assertEquals(350, axis.referencePosition(280))
        assertEquals(180, axis.display(230f / 400))
    }

    @Test fun returningToTheReferenceCanvasDoesNotScaleAgain() {
        val axis = CrownAnchorAxis(400, 400, 1f)
        for (pixel in 0..400) assertEquals(pixel, axis.referencePosition(pixel))
    }

    @Test fun movingAcrossThirdsChoosesTheNearestRestorablePosition() {
        val axis = CrownAnchorAxis(400, 320, 200f / 300)
        for (pixel in 0..320) {
            val saved = axis.referencePosition(pixel)
            val restored = axis.display(saved / 400f)
            val nearest = (0..400).minOf { kotlin.math.abs(axis.display(it / 400f) - pixel) }
            assertEquals("position $pixel", nearest, kotlin.math.abs(restored - pixel))
            assertEquals(restored, axis.display(axis.referencePosition(restored) / 400f))
        }
    }
}
