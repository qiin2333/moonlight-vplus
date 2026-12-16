package com.limelight

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class StreamPositionMappingTest {
    @Test fun doesNotTransformStreamLocalCoordinatesTwice() {
        assertArrayEquals(floatArrayOf(0.25f, 0.75f),
            normalizeStreamPosition(100f, 150f, -100f, -100f, 2f, 2f, 400, 200,
                coordinatesInStream = true), 0.00001f)
    }

    @Test fun mapsTranslatedAndScaledScreenCoordinates() {
        assertArrayEquals(floatArrayOf(0.5f, 0.5f),
            normalizeStreamPosition(300f, 100f, -100f, -100f, 2f, 2f, 400, 200), 0.00001f)
    }

    @Test fun mapsCoordinatesAlreadyRelativeToTheStream() {
        assertArrayEquals(floatArrayOf(0.25f, 0.75f),
            normalizeStreamPosition(100f, 150f, 0f, 0f, 1f, 1f, 400, 200), 0.00001f)
    }

    @Test fun mapsAQuarterSizeDesktopCenteredInsideBlackBorders() {
        // A 400x200 desktop occupies 200x100 pixels at (100, 50).
        assertArrayEquals(floatArrayOf(0.25f, 0.75f),
            normalizeStreamPosition(150f, 125f, 100f, 50f, 0.5f, 0.5f, 400, 200), 0.00001f)
    }

    @Test fun includesTheTemporaryKeyboardOffset() {
        assertArrayEquals(floatArrayOf(0.75f, 0.25f),
            normalizeStreamPosition(500f, 50f, -100f, -50f, 2f, 2f, 400, 200), 0.00001f)
    }

    @Test fun detectsBlackBordersBeforeClampingDragCoordinates() {
        assertArrayEquals(floatArrayOf(-0.25f, 1.5f),
            normalizeStreamPosition(50f, 200f, 100f, 50f, 0.5f, 0.5f, 400, 200,
                clampToBounds = false), 0.00001f)
        assertArrayEquals(floatArrayOf(0f, 1f),
            normalizeStreamPosition(50f, 200f, 100f, 50f, 0.5f, 0.5f, 400, 200), 0.00001f)
    }

    @Test fun mapsTheSameTargetFromTheParentAndFromTheVideoAtEveryZoom() {
        for (zoom in listOf(0.5f, 1f, 2f, 5f, 10f)) {
            val expected = floatArrayOf(0.25f, 0.75f)
            assertArrayEquals(expected,
                normalizeStreamPosition(100f * zoom - 100f, 150f * zoom - 50f,
                    -100f, -50f, zoom, zoom, 400, 200), 0.00001f)
            assertArrayEquals(expected,
                normalizeStreamPosition(100f, 150f, -100f, -50f, zoom, zoom, 400, 200,
                    coordinatesInStream = true), 0.00001f)
        }
    }

    @Test fun clampsOutsideBoundsAndHandlesInvalidDimensions() {
        assertArrayEquals(floatArrayOf(0f, 1f),
            normalizeStreamPosition(-10f, 300f, 0f, 0f, 1f, 1f, 400, 200), 0.00001f)
        assertArrayEquals(floatArrayOf(0f, 0f),
            normalizeStreamPosition(10f, 20f, 0f, 0f, 0f, 1f, 400, 200), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f),
            normalizeStreamPosition(10f, 20f, 0f, 0f, 1f, 1f, 0, 200), 0f)
    }
}
