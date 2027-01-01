package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.View
import com.limelight.utils.UiHelper
import kotlin.math.max
import kotlin.math.min

class EditGridView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val paint = Paint().apply {
        color = 0x26FFFFFF
        strokeWidth = 1f
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiHelper.accentColor(context)
        strokeWidth = 1.5f * density
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val safeFillPaint = Paint().apply {
        color = 0x1EFF5252
        style = Paint.Style.FILL
    }
    private val safeHatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x38FF5252
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }
    private val safeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FF5252
        strokeWidth = 1.2f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
        style = Paint.Style.STROKE
    }
    private val safeZoneRect = RectF()
    private val hatchStepPx = (10f * density).coerceAtLeast(10f)
    private val fallbackEdgePx = 14f * density

    private var editGridWidth = 1
    private var verticalGuide = NO_GUIDE
    private var horizontalGuide = NO_GUIDE
    private var safeAreaEnabled: Boolean = CrownMaterialTheme.isSafeAreaEnabled(context)
    private var gridVisible = true

    private var marqueeEnabled = false
    private var marqueeActive = false
    private var marqueeStartX = 0f
    private var marqueeStartY = 0f
    private var marqueeEndX = 0f
    private var marqueeEndY = 0f
    private var marqueeListener: ((Float, Float, Float, Float) -> Unit)? = null
    private var marqueeActivityListener: ((Boolean) -> Unit)? = null

    fun setMarqueeActivityListener(listener: (Boolean) -> Unit) {
        marqueeActivityListener = listener
    }
    private val marqueeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x3364B5F6
        style = Paint.Style.FILL
    }
    private val marqueeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF64B5F6.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val marqueeRect = RectF()

    init {
        alpha = 0.85f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (safeAreaEnabled) {
            drawSafeAreaZones(canvas)
        }
        if (gridVisible && editGridWidth >= MIN_DISPLAY_WIDTH) {
            drawGrid(canvas)
        }
        drawAlignmentGuides(canvas)
        if (marqueeActive) {
            marqueeRect.set(
                min(marqueeStartX, marqueeEndX), min(marqueeStartY, marqueeEndY),
                max(marqueeStartX, marqueeEndX), max(marqueeStartY, marqueeEndY)
            )
            canvas.drawRect(marqueeRect, marqueeFillPaint)
            canvas.drawRect(marqueeRect, marqueeBorderPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!marqueeEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                marqueeStartX = event.x
                marqueeStartY = event.y
                marqueeEndX = event.x
                marqueeEndY = event.y
                marqueeActive = true
                marqueeActivityListener?.invoke(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!marqueeActive) return true
                marqueeEndX = event.x
                marqueeEndY = event.y
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!marqueeActive) return true
                marqueeEndX = event.x
                marqueeEndY = event.y
                val left = min(marqueeStartX, marqueeEndX)
                val top = min(marqueeStartY, marqueeEndY)
                val right = max(marqueeStartX, marqueeEndX)
                val bottom = max(marqueeStartY, marqueeEndY)
                marqueeActive = false
                invalidate()
                if (right - left < 8f && bottom - top < 8f) {
                    performClick()
                } else {
                    marqueeListener?.invoke(left, top, right, bottom)
                }
                marqueeActivityListener?.invoke(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                marqueeActive = false
                marqueeActivityListener?.invoke(false)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun drawGrid(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()

        var x = 0f
        while (x <= width) {
            canvas.drawLine(x, 0f, x, height, paint)
            x += editGridWidth
        }

        var y = 0f
        while (y <= height) {
            canvas.drawLine(0f, y, width, y, paint)
            y += editGridWidth
        }
    }

    private fun drawSafeAreaZones(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        var leftEdge = 0f
        var topEdge = 0f
        var rightEdge = 0f
        var bottomEdge = 0f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val cutout = rootWindowInsets?.displayCutout
            if (cutout != null) {
                leftEdge = cutout.safeInsetLeft.toFloat()
                topEdge = cutout.safeInsetTop.toFloat()
                rightEdge = cutout.safeInsetRight.toFloat()
                bottomEdge = cutout.safeInsetBottom.toFloat()
                for (rect in cutout.boundingRects) {
                    if (rect.width() > 0 && rect.height() > 0) {
                        drawHazardRect(
                            canvas,
                            rect.left.toFloat().coerceIn(0f, w),
                            rect.top.toFloat().coerceIn(0f, h),
                            rect.right.toFloat().coerceIn(0f, w),
                            rect.bottom.toFloat().coerceIn(0f, h)
                        )
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val gesture = rootWindowInsets?.systemGestureInsets
            if (gesture != null) {
                leftEdge = maxOf(leftEdge, gesture.left.toFloat())
                rightEdge = maxOf(rightEdge, gesture.right.toFloat())
                bottomEdge = maxOf(bottomEdge, gesture.bottom.toFloat())
            }
        }

        if (leftEdge <= 0f && rightEdge <= 0f && bottomEdge <= 0f && topEdge <= 0f) {
            leftEdge = fallbackEdgePx
            rightEdge = fallbackEdgePx
            bottomEdge = fallbackEdgePx
        }

        if (leftEdge > 2f) {
            drawHazardRect(canvas, 0f, 0f, leftEdge.coerceAtMost(w * 0.25f), h)
        }
        if (rightEdge > 2f) {
            drawHazardRect(canvas, (w - rightEdge).coerceAtLeast(w * 0.75f), 0f, w, h)
        }
        if (topEdge > 2f) {
            drawHazardRect(canvas, 0f, 0f, w, topEdge.coerceAtMost(h * 0.2f))
        }
        if (bottomEdge > 2f) {
            drawHazardRect(canvas, 0f, (h - bottomEdge).coerceAtLeast(h * 0.85f), w, h)
        }
    }

    private fun drawHazardRect(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        if (right <= left || bottom <= top) return
        safeZoneRect.set(left, top, right, bottom)
        canvas.drawRect(safeZoneRect, safeFillPaint)
        canvas.save()
        canvas.clipRect(safeZoneRect)
        val span = bottom - top
        var x = left - span
        while (x < right) {
            canvas.drawLine(x, bottom, x + span, top, safeHatchPaint)
            x += hatchStepPx
        }
        canvas.restore()
        canvas.drawRect(safeZoneRect, safeBorderPaint)
    }

    fun setSafeAreaEnabled(enabled: Boolean) {
        if (this.safeAreaEnabled != enabled) {
            this.safeAreaEnabled = enabled
            invalidate()
        }
    }

    fun computeSafeInsets(): RectF {
        val w = width.toFloat().takeIf { it > 0f } ?: resources.displayMetrics.widthPixels.toFloat()
        val h = height.toFloat().takeIf { it > 0f } ?: resources.displayMetrics.heightPixels.toFloat()
        var leftEdge = 0f
        var topEdge = 0f
        var rightEdge = 0f
        var bottomEdge = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val cutout = rootWindowInsets?.displayCutout
            if (cutout != null) {
                leftEdge = cutout.safeInsetLeft.toFloat()
                topEdge = cutout.safeInsetTop.toFloat()
                rightEdge = cutout.safeInsetRight.toFloat()
                bottomEdge = cutout.safeInsetBottom.toFloat()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val gesture = rootWindowInsets?.systemGestureInsets
            if (gesture != null) {
                leftEdge = maxOf(leftEdge, gesture.left.toFloat())
                rightEdge = maxOf(rightEdge, gesture.right.toFloat())
                bottomEdge = maxOf(bottomEdge, gesture.bottom.toFloat())
            }
        }
        if (leftEdge <= 0f && rightEdge <= 0f && bottomEdge <= 0f && topEdge <= 0f) {
            leftEdge = fallbackEdgePx
            rightEdge = fallbackEdgePx
            bottomEdge = fallbackEdgePx
        }
        return RectF(
            leftEdge.coerceAtMost(w * 0.25f),
            topEdge.coerceAtMost(h * 0.2f),
            rightEdge.coerceAtMost(w * 0.25f),
            bottomEdge.coerceAtMost(h * 0.15f)
        )
    }

    fun setEditGridWidth(editGridWidth: Int) {
        this.editGridWidth = editGridWidth
        invalidate()
    }

    fun setGridVisible(visible: Boolean) {
        if (gridVisible != visible) {
            gridVisible = visible
            invalidate()
        }
    }

    fun setMarqueeEnabled(enabled: Boolean) {
        if (marqueeEnabled != enabled) {
            marqueeEnabled = enabled
            if (marqueeActive) marqueeActivityListener?.invoke(false)
            marqueeActive = false
            invalidate()
        }
    }

    fun setMarqueeListener(listener: ((Float, Float, Float, Float) -> Unit)?) {
        marqueeListener = listener
    }

    fun isRectInHazard(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        if (!safeAreaEnabled) return false
        val insets = computeSafeInsets()
        val w = width.toFloat().takeIf { it > 0f } ?: resources.displayMetrics.widthPixels.toFloat()
        val h = height.toFloat().takeIf { it > 0f } ?: resources.displayMetrics.heightPixels.toFloat()
        if (insets.left > 2f && left < insets.left) return true
        if (insets.right > 2f && right > w - insets.right) return true
        if (insets.top > 2f && top < insets.top) return true
        if (insets.bottom > 2f && bottom > h - insets.bottom) return true
        return false
    }

    fun setAlignmentGuides(verticalGuide: Float, horizontalGuide: Float) {
        this.verticalGuide = verticalGuide
        this.horizontalGuide = horizontalGuide
        invalidate()
    }

    fun clearAlignmentGuides() {
        setAlignmentGuides(NO_GUIDE, NO_GUIDE)
    }

    private fun drawAlignmentGuides(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        if (!verticalGuide.isNaN()) {
            canvas.drawLine(verticalGuide, 0f, verticalGuide, height, guidePaint)
        }
        if (!horizontalGuide.isNaN()) {
            canvas.drawLine(0f, horizontalGuide, width, horizontalGuide, guidePaint)
        }
    }

    companion object {
        const val NO_GUIDE = Float.NaN
        private const val MIN_DISPLAY_WIDTH = 3
    }
}
