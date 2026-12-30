package com.limelight.utils

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

class PanZoomHandler(
    context: Context,
    private val streamView: View,
    private val cursorOverlay: View,
    private val mirrorStreamView: View? = null,
    private val onScaleEnd: () -> Unit
) {
    private val scaleGestureDetector: ScaleGestureDetector
    private val gestureDetector: GestureDetector
    private var parent: View? = null
    private var scaleFactor = 1.0f
    private var childX = 0f
    private var childY = 0f
    private var parentWidth = 0f
    private var parentHeight = 0f
    private var childWidth = 0f
    private var childHeight = 0f
    private var imeOffsetY = 0f
    private var userTransformActive = false
    var onUserTransform: (() -> Unit)? = null

    init {
        scaleGestureDetector = ScaleGestureDetector(context, ScaleListener())
        gestureDetector = GestureDetector(context, GestureListener())

        // Everything gets easier with 0,0 as the pivot point
        streamView.pivotX = 0f
        streamView.pivotY = 0f
        mirrorStreamView?.pivotX = 0f
        mirrorStreamView?.pivotY = 0f
        cursorOverlay.pivotX = 0f
        cursorOverlay.pivotY = 0f
        mirrorStreamView?.addOnLayoutChangeListener { mirror, _, _, _, _, _, _, _, _ ->
            if (childWidth == 0f || childHeight == 0f || parent == null) return@addOnLayoutChangeListener
            mirror.scaleX = scaleFactor
            mirror.scaleY = scaleFactor
            mirror.x = childX
            mirror.y = childY + imeOffsetY
        }
    }

    fun handleTouchEvent(motionEvent: MotionEvent) {
        scaleGestureDetector.onTouchEvent(motionEvent)
        gestureDetector.onTouchEvent(motionEvent)
    }

    fun isContentFullyOffscreen(): Boolean {
        if (!updateDimensions()) return false
        return isContentFullyOffscreen(
            streamView.x,
            streamView.y,
            childWidth,
            childHeight,
            parentWidth,
            parentHeight
        )
    }

    /**
     * Restores the stream to its layout base placement and scale. Used by the
     * game menu reset button when a pan or zoom left the picture off screen.
     */
    fun resetTransform() {
        scaleFactor = 1f
        userTransformActive = false
        parent = streamView.parent as? View
        if (!updateDimensions()) return
        childX = streamView.left.toFloat()
        childY = streamView.top.toFloat()
        applyTransform()
        onScaleEnd()
    }

    private fun updateDimensions(): Boolean {
        if (parent == null) parent = streamView.parent as? View
        val currentParent = parent ?: return false
        childHeight = streamView.height * scaleFactor
        childWidth = streamView.width * scaleFactor
        parentWidth = currentParent.width.toFloat()
        parentHeight = currentParent.height.toFloat()
        return streamView.width > 0 && streamView.height > 0 &&
            currentParent.width > 0 && currentParent.height > 0
    }

    private fun applyGestureTransform() {
        if (!updateDimensions()) return
        clampPanToSoftBounds()
        applyTransform()
    }

    /**
     * Soft pan bounds limit how far the stream can travel without limiting
     * zoom. The stream center may drift at most one viewport past either
     * screen edge, so the picture can leave the screen completely but never
     * end up many screens away. Zoom keeps its own independent 0.25x-10x
     * range.
     */
    private fun clampPanToSoftBounds() {
        childX = clampPanAxis(childX, childWidth, parentWidth)
        childY = clampPanAxis(childY, childHeight, parentHeight)
    }

    private fun clampPanAxis(value: Float, contentSize: Float, viewportSize: Float): Float {
        val maxDrift = viewportSize * PAN_RANGE_VIEWPORTS
        val center = value + contentSize / 2f
        val boundedCenter = center.coerceIn(-maxDrift, viewportSize + maxDrift)
        return boundedCenter - contentSize / 2f
    }

    private fun applyTransform() {
        streamView.scaleX = scaleFactor
        streamView.scaleY = scaleFactor
        streamView.x = childX
        streamView.y = childY + imeOffsetY

        mirrorStreamView?.let { mirror ->
            mirror.scaleX = scaleFactor
            mirror.scaleY = scaleFactor
            mirror.x = childX
            mirror.y = childY + imeOffsetY
        }

        cursorOverlay.scaleX = scaleFactor
        cursorOverlay.scaleY = scaleFactor
        cursorOverlay.x = childX
        cursorOverlay.y = childY + imeOffsetY
    }

    fun setImeOffsetY(offsetY: Float) {
        imeOffsetY = offsetY.coerceAtMost(0f)
        if (childWidth == 0f || childHeight == 0f || parent == null) return
        applyTransform()
    }

    fun captureYToParent(y: Int, captureHeight: Int): Float {
        if (captureHeight <= 0) return childY
        if (!updateDimensions()) return childY
        return childY + y.coerceIn(0, captureHeight).toFloat() / captureHeight * childHeight
    }

    fun handleSurfaceChange() {
        if (!userTransformActive) {
            // DisplayPositionManager owns the base placement until the user pans or zooms.
            // View.left/top exclude our temporary translation and therefore preserve every
            // gravity, offset, stretch, rotation, and resolution-driven layout update.
            parent = streamView.parent as? View
            if (!updateDimensions()) return
            childX = streamView.left.toFloat()
            childY = streamView.top.toFloat()
            applyTransform()
            return
        }

        if (childWidth == 0f || parent == null) return

        val prevChildWidth = childWidth
        val prevChildHeight = childHeight
        val prevParentWidth = parentWidth
        val prevParentHeight = parentHeight

        if (!updateDimensions()) return

        val viewScaleX = childWidth / prevChildWidth
        val viewScaleY = childHeight / prevChildHeight

        val dPivotX1 = childX - prevParentWidth / 2
        val dPivotY1 = childY - prevParentHeight / 2

        val dPivotX2 = dPivotX1 * viewScaleX
        val dPivotY2 = dPivotY1 * viewScaleY

        childX = dPivotX2 + parentWidth / 2
        childY = dPivotY2 + parentHeight / 2

        applyGestureTransform()
    }

    private inner class ScaleListener : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val previousX = childX
            val previousY = childY
            val previousScale = scaleFactor
            val newScaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)

            // Calculate pivot point
            val focusX = detector.focusX
            val focusY = detector.focusY

            val dPivotX = (childX - focusX) / scaleFactor * newScaleFactor
            val dPivotY = (childY + imeOffsetY - focusY) / scaleFactor * newScaleFactor

            childX = focusX + dPivotX
            childY = focusY + dPivotY - imeOffsetY

            scaleFactor = newScaleFactor

            applyGestureTransform()
            if (childX != previousX || childY != previousY || scaleFactor != previousScale) {
                userTransformActive = true
                onUserTransform?.invoke()
            }
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            onScaleEnd()
        }
    }

    private inner class GestureListener : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            val previousX = childX
            val previousY = childY
            // View coordinates include the temporary IME offset. Gesture state
            // must remain in the persistent base transform or the IME offset is
            // folded into childY and applied twice on the next transform.
            childX -= distanceX
            childY -= distanceY

            applyGestureTransform()
            if (childX != previousX || childY != previousY) {
                userTransformActive = true
                onUserTransform?.invoke()
            }
            return true
        }
    }

    companion object {
        private const val MIN_SCALE = 0.25f
        private const val MAX_SCALE = 10.0f
        private const val PAN_RANGE_VIEWPORTS = 1.0f
    }
}

internal fun isContentFullyOffscreen(
    left: Float,
    top: Float,
    contentWidth: Float,
    contentHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float
): Boolean {
    if (contentWidth <= 0f || contentHeight <= 0f || viewportWidth <= 0f || viewportHeight <= 0f) {
        return false
    }
    return left >= viewportWidth || left + contentWidth <= 0f ||
        top >= viewportHeight || top + contentHeight <= 0f
}
