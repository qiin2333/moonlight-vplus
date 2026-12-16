package com.limelight.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import com.limelight.R

/** Drag to pan the viewport; hold first to reposition the handle itself. */
@SuppressLint("ClickableViewAccessibility")
class PanZoomControl(
    context: Context,
    private val onPanStart: () -> Unit,
    private val onPan: (Float, Float) -> Unit
) : ImageView(context) {
    var isDragging = false
        private set
    private var moved = false
    private var repositioning = false
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val holdTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val gestureHandler = Handler(Looper.getMainLooper())
    private val startReposition = Runnable { beginReposition() }
    private val positionPreferences = context.getSharedPreferences("pan_zoom_control_position", Context.MODE_PRIVATE)
    private var relativeX = positionPreferences.getFloat("x", Float.NaN)
    private var relativeY = positionPreferences.getFloat("y", Float.NaN)
    private var observedParent: View? = null
    private val layoutListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applySavedPosition() }

    init {
        val density = resources.displayMetrics.density
        val size = (48 * density).toInt()
        layoutParams = FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = (12 * density).toInt()
        }
        setImageResource(R.drawable.ic_pan_zoom_move)
        setBackgroundResource(R.drawable.pan_zoom_control_background)
        val padding = (12 * density).toInt()
        setPadding(padding, padding, padding, padding)
        contentDescription = context.getString(R.string.pan_zoom_move_handle)
        isClickable = true
        visibility = View.GONE
        elevation = 8 * density
        addOnLayoutChangeListener(layoutListener)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onPanStart()
                isDragging = true
                moved = false
                repositioning = false
                downAt = event.eventTime
                downX = event.rawX
                downY = event.rawY
                lastX = event.rawX
                lastY = event.rawY
                isPressed = true
                parent?.requestDisallowInterceptTouchEvent(true)
                gestureHandler.postDelayed(startReposition, holdTimeout)
            }
            MotionEvent.ACTION_MOVE -> if (isDragging) {
                if (!moved && event.eventTime - downAt >= holdTimeout) beginReposition()
                val dx = event.rawX - lastX
                val dy = event.rawY - lastY
                val fromDownX = event.rawX - downX
                val fromDownY = event.rawY - downY
                if (!moved && !repositioning &&
                    fromDownX * fromDownX + fromDownY * fromDownY <= touchSlop * touchSlop) return true
                if (dx != 0f || dy != 0f) {
                    moved = true
                    gestureHandler.removeCallbacks(startReposition)
                    if (repositioning) moveHandleBy(dx, dy) else onPan(dx, dy)
                }
                lastX = event.rawX
                lastY = event.rawY
            }
            MotionEvent.ACTION_UP -> {
                if (isDragging && !moved && !repositioning) performClick()
                cancelDrag()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> cancelDrag()
        }
        return true
    }

    private fun beginReposition() {
        if (!isDragging || moved) return
        repositioning = true
        isActivated = true
    }

    private fun moveHandleBy(dx: Float, dy: Float) {
        val container = parent as? View ?: return
        val maxX = (container.width - container.paddingRight - width).toFloat().coerceAtLeast(container.paddingLeft.toFloat())
        val maxY = (container.height - container.paddingBottom - height).toFloat().coerceAtLeast(container.paddingTop.toFloat())
        x = (x + dx).coerceIn(container.paddingLeft.toFloat(), maxX)
        y = (y + dy).coerceIn(container.paddingTop.toFloat(), maxY)
    }

    private fun savePosition() {
        val container = parent as? View ?: return
        val availableX = container.width - container.paddingLeft - container.paddingRight - width
        val availableY = container.height - container.paddingTop - container.paddingBottom - height
        if (availableX <= 0 || availableY <= 0) return
        relativeX = ((x - container.paddingLeft) / availableX).coerceIn(0f, 1f)
        relativeY = ((y - container.paddingTop) / availableY).coerceIn(0f, 1f)
        positionPreferences.edit().putFloat("x", relativeX).putFloat("y", relativeY).apply()
    }

    private fun applySavedPosition() {
        if (isDragging || !relativeX.isFinite() || !relativeY.isFinite() || width <= 0 || height <= 0) return
        val container = parent as? View ?: return
        val availableX = (container.width - container.paddingLeft - container.paddingRight - width).coerceAtLeast(0)
        val availableY = (container.height - container.paddingTop - container.paddingBottom - height).coerceAtLeast(0)
        x = container.paddingLeft + relativeX.coerceIn(0f, 1f) * availableX
        y = container.paddingTop + relativeY.coerceIn(0f, 1f) * availableY
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observedParent = parent as? View
        observedParent?.addOnLayoutChangeListener(layoutListener)
        applySavedPosition()
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        observedParent?.removeOnLayoutChangeListener(layoutListener)
        observedParent = null
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun cancelDrag() {
        gestureHandler.removeCallbacks(startReposition)
        if (repositioning && moved) savePosition()
        isDragging = false
        repositioning = false
        isPressed = false
        isActivated = false
        parent?.requestDisallowInterceptTouchEvent(false)
    }
}
