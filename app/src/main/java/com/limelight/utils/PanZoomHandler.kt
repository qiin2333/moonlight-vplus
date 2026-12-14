package com.limelight.utils

import android.content.Context
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration

import com.limelight.Game

class PanZoomHandler(
    context: Context,
    private val game: Game,
    private val streamView: View,
    private val cursorOverlay: View
) {
    private val scaleGestureDetector: ScaleGestureDetector
    private var transformClaimed = false
    private var touchPointerCount = 0
    private var claimRemoteTransform: (() -> Boolean)? = null
    private var claimRemotePointDrag: (() -> Boolean)? = null
    private enum class PanMode { TOUCH, POINT, POINTER }
    private var panMode = PanMode.POINTER
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val holdTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val gestureHandler = Handler(Looper.getMainLooper())
    private val claimHeldPan = Runnable {
        if (panMode == PanMode.POINT) claimPointDrag() else claimPan()
    }
    private var panCandidate = false
    private var panActive = false
    private var panBlocked = false
    private var pinchClaimed = false
    private var candidatePointers = 0
    private var candidateAt = 0L
    private val startX = FloatArray(2)
    private val startY = FloatArray(2)
    private val previousX = FloatArray(2)
    private val previousY = FloatArray(2)
    private val distanceMoved = FloatArray(2)
    private var lastPanX = 0f
    private var lastPanY = 0f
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
        // Double taps and stylus buttons retain their original remote behavior.
        scaleGestureDetector.isQuickScaleEnabled = false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            scaleGestureDetector.isStylusScaleEnabled = false
        }

        // Everything gets easier with 0,0 as the pivot point
        streamView.pivotX = 0f
        streamView.pivotY = 0f
        cursorOverlay.pivotX = 0f
        cursorOverlay.pivotY = 0f
    }

    fun handleTouchEvent(
        eventView: View?, motionEvent: MotionEvent,
        onPointHold: () -> Boolean = { false }, onTransformClaimed: () -> Boolean = { true }
    ): Boolean {
        touchPointerCount = motionEvent.pointerCount
        if (motionEvent.actionMasked == MotionEvent.ACTION_DOWN) resetGesture()
        claimRemoteTransform = onTransformClaimed
        claimRemotePointDrag = onPointHold
        val parentEvent = obtainParentEvent(eventView, motionEvent)
        try {
            // A span change gets first choice; parallel movement follows the input mode.
            scaleGestureDetector.onTouchEvent(parentEvent)
            observePan(parentEvent)
        } finally {
            parentEvent.recycle()
        }
        val consumed = transformClaimed
        if (motionEvent.actionMasked == MotionEvent.ACTION_UP ||
            motionEvent.actionMasked == MotionEvent.ACTION_CANCEL) resetGesture()
        return consumed
    }

    private fun resetGesture() {
        stopPan()
        candidatePointers = 0
        panBlocked = false
        pinchClaimed = false
        transformClaimed = false
        claimRemoteTransform = null
        claimRemotePointDrag = null
    }

    private fun stopPan() {
        gestureHandler.removeCallbacks(claimHeldPan)
        panCandidate = false
        panActive = false
    }

    private fun startPanCandidate(event: MotionEvent) {
        stopPan()
        candidatePointers = event.pointerCount
        candidateAt = event.eventTime
        for (i in 0 until candidatePointers) {
            startX[i] = event.getX(i)
            startY[i] = event.getY(i)
            previousX[i] = startX[i]
            previousY[i] = startY[i]
            distanceMoved[i] = 0f
        }
        lastPanX = (0 until candidatePointers).sumOf { startX[it].toDouble() }.toFloat() / candidatePointers
        lastPanY = (0 until candidatePointers).sumOf { startY[it].toDouble() }.toFloat() / candidatePointers
        panCandidate = true
        gestureHandler.postDelayed(claimHeldPan, holdTimeout)
    }

    private fun claimPointDrag() {
        if (!panCandidate || panBlocked || pinchClaimed) return
        // A stationary Point hold belongs to the host. It must never turn into
        // a viewport pan on the first move, even when that move is delivered late.
        if (claimRemotePointDrag?.invoke() == true) stopPan()
    }

    private fun claimPan() {
        if (!panCandidate || panBlocked || pinchClaimed) return
        if (!transformClaimed && claimRemoteTransform?.invoke() != true) return
        transformClaimed = true
        panActive = true
        panCandidate = false
        gestureHandler.removeCallbacks(claimHeldPan)
    }

    internal fun isWaitingForTwoFingerHold(): Boolean = panCandidate && candidatePointers == 2

    private fun observePan(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                panMode = when {
                    game.prefConfig.touchscreenTrackpad -> PanMode.POINTER
                    game.prefConfig.enableEnhancedTouch -> PanMode.TOUCH
                    else -> PanMode.POINT
                }
                if (panMode == PanMode.POINT) startPanCandidate(event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                stopPan()
                if (event.pointerCount != 2) panBlocked = true
                if (!panBlocked && !pinchClaimed && event.pointerCount == 2 && panMode != PanMode.POINT) {
                    startPanCandidate(event)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Never reinterpret a leftover contact as a new pan gesture.
                stopPan()
                panBlocked = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (panBlocked || pinchClaimed || event.pointerCount != candidatePointers) return
                if (panCandidate) {
                    // Check older samples first: a batched scroll must not become a hold.
                    for (sample in 0..event.historySize) {
                        val historical = sample < event.historySize
                        val time = if (historical) event.getHistoricalEventTime(sample) else event.eventTime
                        if (time - candidateAt >= holdTimeout) {
                            if (panMode == PanMode.POINT) claimPointDrag() else claimPan()
                            if (!panCandidate) break
                        }
                        var moved = false
                        for (i in 0 until candidatePointers) {
                            val x = if (historical) event.getHistoricalX(i, sample) else event.getX(i)
                            val y = if (historical) event.getHistoricalY(i, sample) else event.getY(i)
                            val dx = x - startX[i]
                            val dy = y - startY[i]
                            val stepX = x - previousX[i]
                            val stepY = y - previousY[i]
                            distanceMoved[i] += kotlin.math.sqrt(stepX * stepX + stepY * stepY)
                            previousX[i] = x
                            previousY[i] = y
                            moved = moved || dx * dx + dy * dy > touchSlop * touchSlop ||
                                (panMode != PanMode.POINT && distanceMoved[i] > touchSlop)
                        }
                        if (moved) {
                            if (panMode != PanMode.POINT) stopPan() else claimPan()
                            break
                        }
                    }
                }
                if (panActive) {
                    val x = (0 until candidatePointers).sumOf { event.getX(it).toDouble() }.toFloat() / candidatePointers
                    val y = (0 until candidatePointers).sumOf { event.getY(it).toDouble() }.toFloat() / candidatePointers
                    panBy(x - lastPanX, y - lastPanY)
                    lastPanX = x
                    lastPanY = y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopPan()
        }
    }

    internal fun obtainParentEvent(eventView: View?, motionEvent: MotionEvent): MotionEvent {
        return MotionEvent.obtain(motionEvent).apply {
            // Detectors must see stable parent pixels even when the event was
            // delivered to a child whose transform is changing during the pinch.
            if (eventView == streamView) {
                val matrix = Matrix()
                matrix.setScale(streamView.scaleX, streamView.scaleY)
                matrix.postTranslate(streamView.x, streamView.y)
                transform(matrix)
            } else if (eventView != null) {
                if (eventView.parent == streamView.parent) {
                    offsetLocation(eventView.x, eventView.y)
                } else {
                    val streamParent = streamView.parent as? View
                    if (streamParent != null) {
                        val sourceLocation = IntArray(2)
                        val parentLocation = IntArray(2)
                        eventView.getLocationOnScreen(sourceLocation)
                        streamParent.getLocationOnScreen(parentLocation)
                        offsetLocation(
                            (sourceLocation[0] - parentLocation[0]).toFloat(),
                            (sourceLocation[1] - parentLocation[1]).toFloat()
                        )
                    }
                }
            }
        }
    }

    fun cancelTouchGesture() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            scaleGestureDetector.onTouchEvent(cancel)
        } finally {
            resetGesture()
            cancel.recycle()
        }
    }

    fun resetToFit() {
        cancelTouchGesture()
        scaleFactor = 1f
        userTransformActive = false
        handleSurfaceChange()
        onUserTransform?.invoke()
        game.updatePipAutoEnter()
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

    private fun constrainToBounds() {
        if (!updateDimensions()) return

        if (parentWidth >= childWidth) {
            childX = (parentWidth - childWidth) / 2
        } else {
            val boundaryX = parentWidth - childWidth
            childX = maxOf(boundaryX, minOf(childX, 0f))
        }

        if (parentHeight >= childHeight) {
            childY = (parentHeight - childHeight) / 2
        } else {
            val boundaryY = parentHeight - childHeight
            childY = maxOf(boundaryY, minOf(childY, 0f))
        }

        applyTransform()
    }

    private fun applyTransform() {
        streamView.scaleX = scaleFactor
        streamView.scaleY = scaleFactor
        streamView.x = childX
        streamView.y = childY + imeOffsetY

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

        constrainToBounds()
    }

    private inner class ScaleListener : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            if (touchPointerCount != 2 || panBlocked) return false
            if (!transformClaimed && claimRemoteTransform?.invoke() != true) return false
            stopPan()
            pinchClaimed = true
            transformClaimed = true
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (touchPointerCount != 2) return false
            val previousX = childX
            val previousY = childY
            val previousScale = scaleFactor
            var newScaleFactor = scaleFactor * detector.scaleFactor
            newScaleFactor = newScaleFactor.coerceIn(MIN_SCALE, MAX_SCALE)

            // Calculate pivot point
            val focusX = detector.focusX
            val focusY = detector.focusY

            val dPivotX = (childX - focusX) / scaleFactor * newScaleFactor
            val dPivotY = (childY + imeOffsetY - focusY) / scaleFactor * newScaleFactor

            childX = focusX + dPivotX
            childY = focusY + dPivotY - imeOffsetY

            scaleFactor = newScaleFactor

            constrainToBounds()
            if (childX != previousX || childY != previousY || scaleFactor != previousScale) {
                userTransformActive = true
                onUserTransform?.invoke()
            }
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            game.updatePipAutoEnter()
        }
    }

    /** Apply a pan in parent pixels, shared by screen gestures and the arrow handle. */
    fun panBy(deltaX: Float, deltaY: Float) {
        if (!updateDimensions()) return
        val previousX = childX
        val previousY = childY
        childX += deltaX
        childY += deltaY
        constrainToBounds()
        if (childX != previousX || childY != previousY) {
            userTransformActive = true
            onUserTransform?.invoke()
        }
    }

    companion object {
        private const val MIN_SCALE = 1.0f
        private const val MAX_SCALE = 10.0f
    }
}
