package com.limelight.binding.input.advance_setting.element

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.limelight.binding.input.advance_setting.MouseStickMotion
import com.limelight.binding.input.advance_setting.TouchController
import kotlin.math.atan2

/** Dedicated mouse control. The cap position controls speed, not the host cursor position. */
internal class CrownMouseStick(
    private val view: View,
    private val touch: TouchController,
    useHandle: Boolean,
    private val showMoveHint: () -> Unit,
    private val click: () -> Unit
) : Runnable {
    private val motion = MouseStickMotion()
    private var sensitivity = 100
    private var lastFrame = 0L
    private val gesture = MouseStickGesture(useHandle)
    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private var downTime = 0L
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0f
    private var startY = 0f
    private val beginRelocation = Runnable {
        if (!view.isPressed || !view.isShown || !view.hasWindowFocus()) {
            cancel()
        } else if (gesture.longPress()) {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            view.invalidate()
        }
    }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val arrow = Path().apply {
        moveTo(-6.5f, -9f)
        lineTo(-5f, 6.2f)
        lineTo(-1.6f, 2.8f)
        lineTo(1.7f, 9f)
        lineTo(5.2f, 7.1f)
        lineTo(1.9f, 1.1f)
        lineTo(7.1f, 0.5f)
        close()
    }

    fun handle(event: MotionEvent, sense: Int): Boolean {
        val radius = minOf(view.width, view.height) * 0.5f
        val x = event.x - view.width * 0.5f
        val y = event.y - view.height * 0.5f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel()
                if (!gesture.begin(x, y, radius, touchSlop)) return false
                downTime = event.eventTime
                downRawX = event.rawX
                downRawY = event.rawY
                startX = view.x
                startY = view.y
                view.isPressed = true
                sensitivity = sense
                if (gesture.canArm) {
                    view.postDelayed(beginRelocation, ViewConfiguration.getLongPressTimeout().toLong())
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!view.isPressed) return true
                gesture.move(x, y)
                if (!gesture.canArm) view.removeCallbacks(beginRelocation)
            }
            MotionEvent.ACTION_UP -> {
                val clicked = gesture.isTap(x, y, radius, event.eventTime - downTime)
                val hint = gesture.showMoveHint
                if (gesture.mode == MouseStickGesture.Mode.RELOCATE) {
                    relocate(event)
                    gesture.reset() // Keep the new offset on a completed drag.
                }
                cancel()
                if (clicked) click()
                if (hint) showMoveHint()
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                cancel()
                return true
            }
            else -> return true
        }
        when (gesture.mode) {
            MouseStickGesture.Mode.RELOCATE -> relocate(event)
            MouseStickGesture.Mode.STEER -> {
                // The visible center is always neutral, even after an off-center press.
                val travel = (radius * 0.54f).coerceAtLeast(1f)
                motion.setDisplacement(x / travel, y / travel)
                if (motion.speed == 0f) {
                    stopFrames()
                } else if (lastFrame == 0L) {
                    lastFrame = SystemClock.uptimeMillis()
                    view.postOnAnimation(this)
                }
            }
            else -> Unit
        }
        view.invalidate()
        return true
    }

    private fun relocate(event: MotionEvent) {
        val canvas = view.parent as? View ?: return
        if (canvas.width <= 0 || canvas.height <= 0) return
        view.x = MouseStickGesture.position(startX, event.rawX - downRawX, view.width, canvas.width)
        view.y = MouseStickGesture.position(startY, event.rawY - downRawY, view.height, canvas.height)
    }

    fun resetPosition() {
        cancel()
        view.translationX = 0f
        view.translationY = 0f
    }

    override fun run() {
        if (lastFrame == 0L) return
        if (!view.isPressed || !view.isShown || !view.hasWindowFocus()) {
            cancel()
            return
        }
        val now = SystemClock.uptimeMillis()
        motion.advance(now - lastFrame, sensitivity)
        lastFrame = now
        touch.moveMouseStick(motion)
        view.postOnAnimation(this)
    }

    private fun stopFrames() {
        if (lastFrame != 0L) view.removeCallbacks(this)
        lastFrame = 0L
        motion.stop()
    }

    fun cancel() {
        stopFrames()
        view.removeCallbacks(beginRelocation)
        if (gesture.mode == MouseStickGesture.Mode.RELOCATE) {
            view.x = startX
            view.y = startY
        }
        gesture.reset()
        view.isPressed = false
        view.invalidate()
    }

    private fun ink(color: Int, opacity: Float, stroke: Float = 0f) {
        pen.color = color
        pen.alpha = (Color.alpha(color) * opacity).toInt()
        pen.style = if (stroke == 0f) Paint.Style.FILL else Paint.Style.STROKE
        pen.strokeWidth = stroke
    }

    fun draw(canvas: Canvas, normal: Int, accent: Int, background: Int, glyph: Int, thickness: Int) {
        val scale = minOf(view.width, view.height) / 100f
        if (scale <= 0f) return
        val pressed = view.isPressed
        val rim = if (pressed) accent else normal
        val line = (thickness / scale).coerceIn(0.8f, 2.2f)
        canvas.save()
        canvas.translate(view.width * 0.5f, view.height * 0.5f)
        canvas.scale(scale, scale)
        ink(background, 1f)
        canvas.drawCircle(0f, 0f, 48f, pen)
        ink(rim, 0.68f, line)
        canvas.drawCircle(0f, 0f, 48f, pen)
        canvas.save()
        repeat(24) { index ->
            val major = index % 6 == 0
            ink(rim, if (major) 1f else 0.54f, if (major) 2f else 1.1f)
            canvas.drawLine(0f, -43f, 0f, if (major) -38f else -41f, pen)
            canvas.rotate(15f)
        }
        canvas.restore()
        if (gesture.readyToMove) {
            // The outer ring remains visible even when the thumb covers the activation area.
            ink(accent, 1f, 2.8f)
            repeat(4) { quadrant ->
                canvas.drawArc(-48f, -48f, 48f, 48f, quadrant * 90f - 17f, 34f, false, pen)
            }
        }
        val capX = 27f * motion.x
        val capY = 27f * motion.y
        if (motion.speed > 0f) {
            val angle = Math.toDegrees(atan2(motion.y, motion.x).toDouble()).toFloat()
            val sweep = 24f + motion.speed * 46f
            ink(accent, 0.22f, 8f)
            canvas.drawArc(-45f, -45f, 45f, 45f, angle - sweep / 2, sweep, false, pen)
            ink(accent, 1f, 2.6f)
            canvas.drawArc(-48f, -48f, 48f, 48f, angle - sweep / 2, sweep, false, pen)
            ink(accent, 0.30f, 11f)
            canvas.drawLine(0f, 0f, capX, capY, pen)
            ink(accent, 1f)
            canvas.drawCircle(0f, 0f, 2f, pen)
        }
        if (gesture.useHandle && gesture.mode != MouseStickGesture.Mode.STEER) {
            val offset = 50f * MouseStickGesture.HANDLE_OFFSET
            canvas.save()
            canvas.translate(offset, -offset)
            ink(0xff0c1626.toInt(), Color.alpha(normal) / 255f)
            canvas.drawCircle(0f, 0f, 11f, pen)
            ink(accent, if (gesture.readyToMove) 0.55f else 0.16f)
            canvas.drawCircle(0f, 0f, 11f, pen)
            ink(accent, 1f, 1.25f)
            canvas.drawCircle(0f, 0f, 11f, pen)
            drawMoveIcon(canvas, glyph, 0.68f)
            canvas.restore()
        }
        canvas.translate(capX, capY)
        ink(0xff0c1626.toInt(), Color.alpha(normal) / 255f)
        canvas.drawCircle(0f, 0f, 18.5f, pen)
        ink(rim, if (pressed) 0.36f else 0.12f)
        canvas.drawCircle(0f, 0f, 18.5f, pen)
        ink(rim, 1f, line)
        canvas.drawCircle(0f, 0f, 18.5f, pen)
        if (gesture.readyToMove) {
            drawMoveIcon(canvas, glyph, 1f)
        } else {
            ink(glyph, 1f)
            canvas.drawPath(arrow, pen)
        }
        canvas.restore()
    }

    private fun drawMoveIcon(canvas: Canvas, glyph: Int, scale: Float) {
        canvas.save()
        canvas.scale(scale, scale)
        ink(glyph, 1f, 1.9f)
        repeat(4) {
            canvas.drawLine(0f, 0f, 0f, -10f, pen)
            canvas.drawLine(-3f, -7f, 0f, -10f, pen)
            canvas.drawLine(3f, -7f, 0f, -10f, pen)
            canvas.rotate(90f)
        }
        canvas.restore()
    }
}
