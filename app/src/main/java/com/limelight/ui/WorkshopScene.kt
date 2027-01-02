package com.limelight.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Coordinates are in the prototype's 500 × 300 artboard. All layers share a 2x atlas. */
internal class WorkshopScene(private val atlas: Bitmap, accent: Int) {
    private enum class Part(x: Int, y: Int, w: Int, h: Int, left: Int = 0, top: Int = 0) {
        SKY(0, 0, 500, 300),
        HEAD(4, 306, 218, 175, 4, 1),
        HAIR(222, 301, 165, 151, 31, 77),
        BODY(387, 306, 68, 74, 85, 141),
        ARM(434, 380, 53, 40, 62, 130),
        EYES(393, 422, 78, 43, 72, 97),
        CLOSED(4, 744, 76, 24, 74, 112),
        SMILE(480, 466, 28, 19, 101, 129),
        MOUTH(486, 427, 26, 26, 101, 125),
        DROP(465, 320, 36, 46, -18, -23),
        CHASSIS(1, 490, 232, 72, 200, 152),
        CAB(225, 551, 204, 102, 216, 81),
        MAST(38, 656, 134, 84, 259, 36),
        PANEL(214, 696, 112, 46, -56, -23),
        SEAL(0, 562, 200, 70, -98, -35),
        CART(233, 451, 167, 99, 11, 161),
        JOINT(467, 500, 34, 34, -17, -17),
        TORCH(447, 535, 56, 34, -16, -17),
        WHEEL(360, 702, 60, 60, -30, -30),
        SLEEVE(409, 655, 49, 40, 119, 145),
        STEERING(458, 679, 52, 64, -19, -26),
        HAND(428, 730, 22, 20, -11, -10);

        val source = Rect(x * 2, y * 2, (x + w) * 2, (y + h) * 2)
        val dest = RectF(left.toFloat(), top.toFloat(), (left + w).toFloat(), (top + h).toFloat())
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val skyTint = Paint().apply {
        shader = LinearGradient(0f, 0f, 0f, 215f,
            Color.argb(72, Color.red(accent), Color.green(accent), Color.blue(accent)),
            accent and 0x00ffffff, Shader.TileMode.CLAMP)
    }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val hits = floatArrayOf(2.02f, 3.64f, 4.56f, 5.52f, 7.8f, 8.49f, 10.32f, 11.29f)

    private fun Canvas.draw(part: Part) = drawBitmap(atlas, part.source, part.dest, paint)

    private inline fun Canvas.layer(x: Float, y: Float, angle: Float = 0f, size: Float = 1f, draw: Canvas.() -> Unit) {
        save()
        translate(x, y)
        if (angle != 0f) rotate(angle)
        if (size != 1f) scale(size, size)
        draw()
        restore()
    }

    private fun ease(t: Float, start: Float, duration: Float): Float {
        val u = ((t - start) / duration).coerceIn(0f, 1f)
        return u * u * (3 - 2 * u)
    }

    fun draw(canvas: Canvas, progress: Float, time: Float, outro: Float) = with(canvas) {
        val t = progress * 12
        val drive = ease(outro, .22f, .76f)
        draw(Part.SKY)
        drawRect(0f, 0f, 500f, 215f, skyTint)
        // A satellite crosses the open sky above the assembly vehicle.
        layer(138f, 88f, -18f) {
            pen.style = Paint.Style.STROKE
            pen.color = 0x79fff1ba
            pen.strokeWidth = 1.5f
            drawArc(-164f, -42f, 164f, 42f, 184f, 144f, false, pen)
            pen.style = Paint.Style.FILL
            val angle = 4.55f + progress * 1.06f
            val sx = 164 * cos(angle)
            val sy = 42 * sin(angle)
            pen.color = 0xffffe9a9.toInt()
            drawOval(sx - 10, sy - 1.5f, sx + 10, sy + 1.5f, pen)
            drawOval(sx - 1.5f, sy - 10, sx + 1.5f, sy + 10, pen)
            drawCircle(sx, sy, 3f, pen)
        }
        val base = 1 - ease(t, .25f, 1.65f)
        val cab = 1 - ease(t, 5.9f, 1.7f)
        val rack = 1 - ease(t, 8.65f, 1.5f)
        val hook = if (t < 4) 136 - 225 * base - 208 * ease(t, 1.96f, 1.05f)
            else 68 - 192 * cab - 177 * ease(t, 7.68f, .85f)
        if (hook > -30) {
            pen.color = 0xffffda92.toInt()
            pen.strokeWidth = 3f
            drawLine(304f, 0f, 304f, hook - 19, pen)
            drawLine(328f, 0f, 328f, hook - 19, pen)
            drawLine(316f, hook - 11, 263f, hook + 30, pen)
            drawLine(316f, hook - 11, 374f, hook + 30, pen)
            pen.color = 0xff36314d.toInt()
            drawRoundRect(295f, hook - 28, 337f, hook - 10, 4f, 4f, pen)
            pen.color = 0xffffcc64.toInt()
            pen.strokeWidth = 5f
            for (i in 0..2) drawLine(300f + i * 12, hook - 14, 310f + i * 12, hook - 24, pen)
        }
        layer(57 * drive, 0f) {
            pen.color = 0x46514760
            drawOval(205f, 232f, 431f, 249f, pen)
            layer(0f, -225 * base) { draw(Part.CHASSIS) }
            layer(0f, -192 * cab) { draw(Part.CAB) }
            layer(0f, -137 * rack) {
                draw(Part.MAST)
                layer(267f, 97f, -11f) {
                    scale(.12f + .88f * ease(t, 10.13f, 1.05f), 1f)
                    draw(Part.PANEL)
                }
            }
            for (i in 0..2) {
                val u = ease(t, 2.32f + i * .97f, 1.22f)
                val x = 246f + 71 * i
                val offset = (539 - x) * (1 - u)
                layer(x + offset, 216 - 9 * sin(PI.toFloat() * u), (offset + 57 * drive) * 2.29f) {
                    draw(Part.WHEEL)
                }
            }
            if (t >= 11.12f) {
                pen.color = 0xffffee84.toInt()
                drawRoundRect(393f, 151f, 408f, 162f, 3f, 3f, pen)
                pen.color = 0x66ffec83
                drawOval(406f, 141f, 498f, 173f, pen)
            }
        }

        val wheel = ease(t, 2.46f, .88f) - ease(t, 5.82f, .75f)
        val high = ease(t, 6.24f, .95f) - ease(t, 11.47f, .53f)
        val travel = 22 * wheel + 9 * high + 61 * drive
        val bob = sin(travel * .38f) + .55f * sin(travel * .83f)
        var lag = 12f
        for (hit in hits) if (abs(t - hit) < abs(lag)) lag = t - hit
        val reach = ease(lag, -.27f, .27f) - ease(lag, .25f, .17f)
        val win = ease(outro, 0f, .25f)
        layer(travel, bob) {
            drawDriver(time, wheel, high, reach, win)
            draw(Part.CART)
            for (i in 0..2) layer(49f + 47 * i, 232f, travel * 3.25f, .72f) { draw(Part.WHEEL) }
            val tipX = 193 + 8 * wheel - 10 * win
            val tipY = 176 + 26 * wheel - 28 * high + 6 * sin(time * 3) - 48 * win
            drawBoom(
                tipX + reach * (220 + 26 * wheel + 12 * high - travel - tipX),
                tipY + reach * (190 + 26 * wheel - 31 * high - bob - tipY),
                148 + 14 * wheel + 7 * reach,
                144 + 15 * wheel - 28 * high - 20 * win + 4 * sin(time * 3),
                reach > .92f && sin(time * 21) > 0f
            )
        }
        if (outro > .12f) {
            val u = ease(outro, .12f, .26f)
            layer(306f, 52f, -9f, .83f * u + .18f * sin(u * PI.toFloat())) { draw(Part.SEAL) }
        }
    }

    private fun Canvas.drawDriver(time: Float, wheel: Float, high: Float, reach: Float, win: Float) {
        val tilt = 4 + 5 * wheel + 3 * reach - 6 * win
        val breath = 3 * wheel - 1.6f * sin(time * 3.8f)
        layer(2f, 42f, size = .72f) {
            draw(Part.HAIR)
            layer(0f, breath) {
                rotate(tilt, 113f, 203f)
                layer(0f, 0f) {
                    rotate(-72 + 32 * wheel + 8 * sin(time * 4) + win * (96 + 23 * sin(time * 13)), 99f, 156f)
                    draw(Part.ARM)
                }
                draw(Part.BODY)
                layer(3 + 2 * reach, 0f) {
                    rotate(10 * wheel - 5 * high - 5 + 3 * sin(time * 3.1f) - 5 * win, 110f, 148f)
                    draw(Part.HEAD)
                    if (time % 2.75f > 2.6f || win > .5f) draw(Part.CLOSED)
                    else layer(1 + reach, 1.5f * wheel - high) { draw(Part.EYES) }
                    draw(if (win > .3f || reach > .7f) Part.MOUTH else Part.SMILE)
                }
            }
            draw(Part.SLEEVE)
            layer(159f, 171f, 9 * sin(time * 5)) { draw(Part.STEERING) }
            layer(156f, 168 - 2 * sin(time * 5)) { draw(Part.HAND) }
            layer(49 + 3 * sin(time * 3), 133 + breath + 4 * sin(time * 4), size = .55f + .33f * wheel) {
                draw(Part.DROP)
            }
        }
    }

    private fun Canvas.drawBoom(x: Float, y: Float, elbowX: Float, elbowY: Float, spark: Boolean) {
        val angle = atan2(y - 184, x - 145) * .7f
        val wristX = x - 34 * cos(angle)
        val wristY = y - 34 * sin(angle)
        for (i in 0..1) {
            pen.strokeWidth = if (i == 0) 21f else 15f
            pen.color = if (i == 0) 0xff233839.toInt() else 0xffde683b.toInt()
            drawLine(145f, 193f, elbowX, elbowY, pen)
            drawLine(elbowX, elbowY, wristX, wristY, pen)
        }
        layer(145f, 193f) { draw(Part.JOINT) }
        layer(elbowX, elbowY) { draw(Part.JOINT) }
        layer(wristX, wristY, angle * 57.296f) { draw(Part.TORCH) }
        if (spark) {
            pen.color = 0xffffec93.toInt()
            pen.strokeWidth = 3f
            for (i in 0..2) {
                val direction = -2.45f + i * 1.2f
                drawLine(x + 6 * cos(direction), y + 6 * sin(direction),
                    x + 20 * cos(direction), y + 20 * sin(direction), pen)
            }
        }
    }
}
