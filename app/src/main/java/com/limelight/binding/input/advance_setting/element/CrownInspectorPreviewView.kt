package com.limelight.binding.input.advance_setting.element

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.limelight.R

/**
 * A hold-to-preview surface using the edited element's real renderer. Input is
 * consumed here; the live element receives neither touch events nor press state.
 */
class CrownInspectorPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private var element: Element? = null
    private var pressProgress = 0f
    private var targetPressing = false
    private var pressAnimator: ValueAnimator? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var activeConfirmKey = KeyEvent.KEYCODE_UNKNOWN
    private var touchPressing = false
    private val density = resources.displayMetrics.density
    private val hint = context.getString(R.string.crown_preview_v3_hold)
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.crown_preview_ink)
        textSize = 11f * resources.displayMetrics.scaledDensity
    }
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.crown_preview_border)
        style = Paint.Style.STROKE
        strokeWidth = density
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = hint
    }

    fun bind(value: Element?) {
        resetPreview()
        element = value
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        backgroundPaint.shader = LinearGradient(
            0f, 0f, 0f, h.coerceAtLeast(1).toFloat(),
            ContextCompat.getColor(context, R.color.crown_preview_bg_top),
            ContextCompat.getColor(context, R.color.crown_preview_bg_bottom), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 6f * density
        val corner = 10f * density
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), corner, corner, backgroundPaint)
        val halfStroke = borderPaint.strokeWidth / 2f
        canvas.drawRoundRect(
            halfStroke, halfStroke, width - halfStroke, height - halfStroke, corner, corner, borderPaint
        )

        val value = element ?: return
        hintPaint.textSize = 11f * resources.displayMetrics.scaledDensity
        val maxHintWidth = (width * 0.4f - inset * 2f).coerceAtLeast(1f)
        val hintWidth = hintPaint.measureText(hint)
        if (hintWidth > maxHintWidth) hintPaint.textSize *= maxHintWidth / hintWidth
        val hintLane = hintPaint.measureText(hint) + inset * 3f
        val baseline = height / 2f - (hintPaint.fontMetrics.ascent + hintPaint.fontMetrics.descent) / 2f
        canvas.drawText(hint, inset * 2f, baseline, hintPaint)

        val params = value.layoutParams
        val sourceWidth = value.width.takeIf { it > 0 } ?: (params?.width ?: 1).coerceAtLeast(1)
        val sourceHeight = value.height.takeIf { it > 0 } ?: (params?.height ?: 1).coerceAtLeast(1)
        val targetWidth = (width - hintLane - inset * 2f).coerceAtLeast(1f)
        val targetHeight = (height - inset * 2f).coerceAtLeast(1f)
        val scale = minOf(targetWidth / sourceWidth, targetHeight / sourceHeight)
        val left = hintLane + inset + (targetWidth - sourceWidth * scale) / 2f
        val top = (height - sourceHeight * scale) / 2f

        val checkpoint = canvas.save()
        try {
            canvas.clipRect(hintLane, 0f, width.toFloat(), height.toFloat())
            canvas.translate(left, top)
            // Fit only. Press compression and sinking belong to the real renderer.
            canvas.scale(scale, scale)
            value.drawInspectorPreview(canvas, pressProgress)
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (element == null || !isEnabled || !isShown) {
            resetPreview()
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(event.actionIndex)
                touchPressing = isInside(event.x, event.y)
                parent?.requestDisallowInterceptTouchEvent(true)
                updatePressing()
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointerId)
                if (index < 0 || !isInside(event.getX(index), event.getY(index))) {
                    // Do not transfer a hold to another finger or restart after leaving the surface.
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    touchPressing = false
                    updatePressing()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointerId) {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    touchPressing = false
                    updatePressing()
                }
            }
            MotionEvent.ACTION_UP -> {
                val clicked = touchPressing
                activePointerId = MotionEvent.INVALID_POINTER_ID
                touchPressing = false
                parent?.requestDisallowInterceptTouchEvent(false)
                updatePressing()
                if (clicked) performClick()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_OUTSIDE -> resetPreview()
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isConfirmKey(keyCode)) return super.onKeyDown(keyCode, event)
        if (element == null || !isEnabled || !isShown) return false
        if (activeConfirmKey == KeyEvent.KEYCODE_UNKNOWN && event.repeatCount == 0) {
            activeConfirmKey = keyCode
            updatePressing()
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!isConfirmKey(keyCode)) return super.onKeyUp(keyCode, event)
        if (event.isCanceled) {
            resetPreview()
            return true
        }
        if (activeConfirmKey == keyCode) {
            activeConfirmKey = KeyEvent.KEYCODE_UNKNOWN
            updatePressing()
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun isInside(x: Float, y: Float): Boolean = x >= 0f && y >= 0f && x < width && y < height

    private fun isConfirmKey(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
        keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_BUTTON_A

    private fun updatePressing() {
        val pressing = touchPressing || activeConfirmKey != KeyEvent.KEYCODE_UNKNOWN
        if (pressing == targetPressing) return
        targetPressing = pressing
        cancelAnimator()
        val target = if (pressing) 1f else 0f
        pressAnimator = ValueAnimator.ofFloat(pressProgress, target).apply {
            duration = if (pressing) 45L else 110L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pressProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun cancelAnimator() {
        pressAnimator?.let {
            it.removeAllUpdateListeners()
            it.removeAllListeners()
            it.cancel()
        }
        pressAnimator = null
    }

    private fun resetPreview() {
        cancelAnimator()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeConfirmKey = KeyEvent.KEYCODE_UNKNOWN
        touchPressing = false
        targetPressing = false
        pressProgress = 0f
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) resetPreview()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) resetPreview()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) resetPreview()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) resetPreview()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) resetPreview()
    }

    override fun onDetachedFromWindow() {
        resetPreview()
        super.onDetachedFromWindow()
    }
}
