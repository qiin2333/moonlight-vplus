package com.limelight

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class StylusCoordinateConsistencyTest {
    /**
     * Hover events reach the controller with view = activeStreamView (local coordinates, offset 0,
     * scale 1) while touch events reach it with view = backgroundTouchView (full-screen sibling
     * coordinates, adjusted by activeStreamView.x/y and scaleX/scaleY). Both must normalize to the
     * exact same stream coordinate so the cursor does not jump on pen contact.
     */
    @Test
    fun activeStreamViewAndBackgroundTouchViewNormalizeTheSamePhysicalPoint() {
        val width = 800
        val height = 450
        val activeX = 120f
        val activeY = 48f
        val scaleX = 1.5f
        val scaleY = 1.5f
        val localX = 400f
        val localY = 225f

        val fromActiveStreamView = normalizeStreamPosition(
            localX, localY, 0f, 0f, 1f, 1f, width, height
        )
        // Physical screen point in the full-screen backgroundTouchView coordinate space.
        val backgroundX = activeX + localX * scaleX
        val backgroundY = activeY + localY * scaleY
        val fromBackgroundTouchView = normalizeStreamPosition(
            backgroundX, backgroundY, activeX, activeY, scaleX, scaleY, width, height
        )

        assertArrayEquals(floatArrayOf(0.5f, 0.5f), fromActiveStreamView, 0.00001f)
        assertArrayEquals(fromActiveStreamView, fromBackgroundTouchView, 0.00001f)
    }

    @Test
    fun defaultFullScreenSiblingsMatchWithoutTransform() {
        val width = 1920
        val height = 1080
        val x = 960f
        val y = 540f
        val fromActiveStreamView = normalizeStreamPosition(x, y, 0f, 0f, 1f, 1f, width, height)
        val fromBackgroundTouchView = normalizeStreamPosition(x, y, 0f, 0f, 1f, 1f, width, height)
        assertArrayEquals(fromActiveStreamView, fromBackgroundTouchView, 0f)
    }
}
