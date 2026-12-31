package com.limelight.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.widget.ProgressBar
import androidx.core.graphics.ColorUtils
import com.limelight.utils.UiHelper

/** Keep the diagonal stripes at a constant pitch, even at 1% and in landscape. */
class WorkshopProgressBar(context: Context, attrs: AttributeSet) : ProgressBar(context, attrs) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiHelper.accentSoftColor(context) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val accent = UiHelper.accentColor(context)
        val light = ColorUtils.blendARGB(accent, 0xffffffff.toInt(), .32f)
        val unit = resources.displayMetrics.density
        shader = LinearGradient(0f, 0f, 11 * unit, 7 * unit,
            intArrayOf(accent, accent, light, light), floatArrayOf(0f, .60f, .63f, 1f), Shader.TileMode.REPEAT)
    }

    override fun onDraw(canvas: Canvas) {
        if (isIndeterminate) {
            super.onDraw(canvas)
            return
        }
        val h = height.toFloat()
        val w = width.toFloat()
        val radius = h / 2
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, track)
        val length = w * progress / max.coerceAtLeast(1)
        val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) w - length else 0f
        canvas.drawRoundRect(left, 0f, left + length, h, radius, radius, fill)
    }
}
