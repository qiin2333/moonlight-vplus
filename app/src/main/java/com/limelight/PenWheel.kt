package com.limelight

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.View
import com.limelight.binding.input.advance_setting.element.CrownChord
import com.limelight.binding.input.advance_setting.element.WheelPadGeometry
import com.limelight.utils.UiHelper
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal fun penLabel(value: String): String {
    if (value == "null" || value.isEmpty()) return "—"
    return CrownChord.split(value).joinToString(" + ") { tag ->
        if (tag.startsWith("m")) listOf("", "LMB", "MMB", "RMB", "X1", "X2")[tag.drop(1).toInt()]
        else when (val code = tag.drop(1).toInt()) {
            KeyEvent.KEYCODE_CTRL_LEFT -> "Ctrl"
            KeyEvent.KEYCODE_SHIFT_LEFT -> "Shift"
            KeyEvent.KEYCODE_ALT_LEFT -> "Alt"
            KeyEvent.KEYCODE_META_LEFT -> "Win"
            KeyEvent.KEYCODE_SPACE -> "Space"
            KeyEvent.KEYCODE_DEL -> "Backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "Del"
            else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").replace('_', ' ')
        }
    }
}

/** Draw on the input window without taking focus or intercepting a pointer stream.
 * Near an edge, fit the wheel on screen. Both the original tip and the visible center cancel. */
internal class PenWheel(
    private val root: View, private val startX: Float, private val startY: Float,
    private val values: List<String>
) : Drawable() {
    private val density = root.resources.displayMetrics.density
    private val radius = min(146f * density, min(root.width, root.height) * .46f)
    private val cx = startX.coerceIn(radius, root.width - radius)
    private val cy = startY.coerceIn(radius, root.height - radius)
    private val circle = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
    private val accent = UiHelper.accentColor(root.context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val labels = values.map { value ->
        val label = penLabel(value)
        if (label.length <= 9) listOf(label) else label.split(" + ")
    }
    private var selected = -1

    init {
        setBounds(0, 0, root.width, root.height)
        root.overlay.add(this)
    }

    fun move(x: Float, y: Float) {
        val next = if (penSector(x - startX, y - startY, radius * .12f) < 0) -1
            else penSector(x - cx, y - cy, radius * .23f)
        if (next != selected) {
            selected = next
            invalidateSelf()
        }
    }

    fun close(): String? {
        root.overlay.remove(this)
        return values.getOrNull(selected)?.takeUnless { it == "null" }
    }

    override fun draw(canvas: Canvas) {
        val sweep = WheelPadGeometry.sweepAngleDegrees(values.size)
        for (i in labels.indices) {
            val start = WheelPadGeometry.segmentStartAngleDegrees(i, values.size, false)
            paint.color = if (i == selected) accent else 0xea202431.toInt()
            canvas.drawArc(circle, start + .5f, sweep - 1f, true, paint)
            val angle = Math.toRadians((start + sweep / 2).toDouble())
            val x = cx + cos(angle).toFloat() * radius * .69f
            val y = cy + sin(angle).toFloat() * radius * .69f
            paint.color = Color.WHITE
            val lines = labels[i]
            val height = radius * min(.113f, .42f / lines.size)
            for (line in lines.indices) {
                paint.textSize = height * .94f
                paint.textSize *= min(1f, radius * .47f / paint.measureText(lines[line]).coerceAtLeast(1f))
                val middle = y + height * (line - (lines.lastIndex * .5f))
                canvas.drawText(lines[line], x, middle - (paint.ascent() + paint.descent()) / 2, paint)
            }
        }
        paint.color = 0xff11141d.toInt()
        canvas.drawCircle(cx, cy, radius * .23f, paint)
        paint.color = Color.WHITE
        paint.textSize = radius * .15f
        canvas.drawText(if (selected == -1) "×" else (selected + 1).toString(), cx, cy + radius * .05f, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
