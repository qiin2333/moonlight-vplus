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

    @Test fun roundingAtEitherEdgeDoesNotJumpToTheCenter() {
        val axis = CrownAnchorAxis(300, 400, 200f / 300)
        assertEquals(99, axis.referencePosition(133))
        assertEquals(132, axis.display(axis.referencePosition(133) / 300f))
        val right = CrownAnchorAxis(302, 600, 1f)
        assertEquals(202, right.referencePosition(400))
    }

    @Test fun movingAcrossThirdsChoosesTheNearestRestorablePosition() {
        checkRoundTrip(400, 320, 200f / 300)
        checkRoundTrip(300, 400, 200f / 300)
        checkRoundTrip(301, 460, 0.75f)
        checkRoundTrip(302, 600, 1f)
        checkRoundTrip(401, 310, 1.1f)
    }

    private fun checkRoundTrip(reference: Int, canvas: Int, scale: Float) {
        val axis = CrownAnchorAxis(reference, canvas, scale)
        val projected = (0..reference).map { axis.display(it.toFloat() / reference) }
        for (pixel in 0..canvas) {
            val saved = axis.referencePosition(pixel)
            val restored = projected[saved]
            val nearest = projected.minOf { kotlin.math.abs(it - pixel) }
            assertEquals("$reference to $canvas at $pixel", nearest, kotlin.math.abs(restored - pixel))
            assertEquals(restored, projected[axis.referencePosition(restored)])
        }
    }
}
