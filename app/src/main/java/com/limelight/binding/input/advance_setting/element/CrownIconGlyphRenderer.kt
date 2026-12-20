package com.limelight.binding.input.advance_setting.element

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Stateless vector icon glyph renderer for Crown virtual controls.
 * Extracted from [CrownSurfaceRenderer] with identical glyph paths, stroke widths,
 * caps/joins, shadows, colors and anti-aliasing behavior.
 */
internal object CrownIconGlyphRenderer {

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val arcRect = RectF()
    private val iconPath = Path()
    private val fontMetrics = Paint.FontMetrics()

    fun drawIcon(
        canvas: Canvas,
        iconId: String,
        cx: Float,
        cy: Float,
        size: Float,
        color: Int,
        density: Float
    ): Boolean {
        iconPaint.color = color
        iconPaint.strokeWidth = (size * 0.042f).coerceIn(1.5f * density, 3.2f * density)
        iconPaint.isFakeBoldText = true
        return drawVectorIcon(canvas, iconId, cx, cy, size, density, color)
    }

    fun drawIcon(
        canvas: Canvas,
        icon: String,
        cx: Float,
        cy: Float,
        minSide: Float,
        density: Float,
        color: Int
    ): Boolean = drawIcon(canvas, icon, cx, cy, minSide, color, density)

    private fun drawVectorIcon(
        canvas: Canvas,
        icon: String,
        cx: Float,
        cy: Float,
        minSide: Float,
        density: Float,
        color: Int
    ): Boolean {
        val r = (minSide * 0.23f).coerceAtLeast(6f * density)
        iconPaint.color = color
        iconPaint.strokeWidth = (minSide * 0.042f).coerceIn(1.5f * density, 3.2f * density)
        iconPaint.setShadowLayer(2f * density, 0f, 1f * density, 0x88000000.toInt())
        var drawn = true
        when (icon) {
            CrownSurfaceRenderer.ICON_SCROLL_UP -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.65f, cy + r * 0.25f)
                iconPath.lineTo(cx, cy - r * 0.45f)
                iconPath.lineTo(cx + r * 0.65f, cy + r * 0.25f)
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx, cy - r * 0.35f, cx, cy + r * 0.65f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_SCROLL_DOWN -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.65f, cy - r * 0.25f)
                iconPath.lineTo(cx, cy + r * 0.45f)
                iconPath.lineTo(cx + r * 0.65f, cy - r * 0.25f)
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx, cy - r * 0.65f, cx, cy + r * 0.35f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_MOUSE_LEFT, CrownSurfaceRenderer.ICON_MOUSE_RIGHT -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.62f, cy - r * 0.85f, cx + r * 0.62f, cy + r * 0.85f)
                canvas.drawRoundRect(arcRect, r * 0.55f, r * 0.55f, iconPaint)
                canvas.drawLine(cx - r * 0.6f, cy - r * 0.15f, cx + r * 0.6f, cy - r * 0.15f, iconPaint)
                canvas.drawLine(cx, cy - r * 0.85f, cx, cy - r * 0.15f, iconPaint)
                iconPaint.style = Paint.Style.FILL
                val dotX = if (icon == CrownSurfaceRenderer.ICON_MOUSE_LEFT) cx - r * 0.28f else cx + r * 0.28f
                canvas.drawCircle(dotX, cy - r * 0.45f, r * 0.14f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_CROSSHAIR -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy, r * 0.68f, iconPaint)
                canvas.drawLine(cx - r, cy, cx - r * 0.35f, cy, iconPaint)
                canvas.drawLine(cx + r * 0.35f, cy, cx + r, cy, iconPaint)
                canvas.drawLine(cx, cy - r, cx, cy - r * 0.35f, iconPaint)
                canvas.drawLine(cx, cy + r * 0.35f, cx, cy + r, iconPaint)
            }
            CrownSurfaceRenderer.ICON_JUMP -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.55f, cy - r * 0.1f)
                iconPath.lineTo(cx, cy - r * 0.72f)
                iconPath.lineTo(cx + r * 0.55f, cy - r * 0.1f)
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx - r * 0.6f, cy + r * 0.65f, cx + r * 0.6f, cy + r * 0.65f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_CROUCH -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.55f, cy - r * 0.25f)
                iconPath.lineTo(cx, cy + r * 0.35f)
                iconPath.lineTo(cx + r * 0.55f, cy - r * 0.25f)
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx - r * 0.65f, cy + r * 0.68f, cx + r * 0.65f, cy + r * 0.68f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_RELOAD -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f)
                canvas.drawArc(arcRect, -50f, 285f, false, iconPaint)
                iconPath.reset()
                iconPath.moveTo(cx + r * 0.42f, cy - r * 0.85f)
                iconPath.lineTo(cx + r * 0.68f, cy - r * 0.42f)
                iconPath.lineTo(cx + r * 0.18f, cy - r * 0.38f)
                canvas.drawPath(iconPath, iconPaint)
            }
            CrownSurfaceRenderer.ICON_MENU -> {
                iconPaint.style = Paint.Style.STROKE
                for (i in -1..1) {
                    val y = cy + i * r * 0.55f
                    canvas.drawLine(cx - r * 0.68f, y, cx + r * 0.68f, y, iconPaint)
                }
            }
            CrownSurfaceRenderer.ICON_EDIT -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.65f, cy + r * 0.65f)
                iconPath.lineTo(cx - r * 0.55f, cy + r * 0.18f)
                iconPath.lineTo(cx + r * 0.38f, cy - r * 0.72f)
                iconPath.lineTo(cx + r * 0.72f, cy - r * 0.38f)
                iconPath.lineTo(cx - r * 0.18f, cy + r * 0.55f)
                iconPath.close()
                canvas.drawPath(iconPath, iconPaint)
            }
            CrownSurfaceRenderer.ICON_ZOOM -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx - r * 0.15f, cy - r * 0.15f, r * 0.55f, iconPaint)
                canvas.drawLine(cx + r * 0.25f, cy + r * 0.25f, cx + r * 0.75f, cy + r * 0.75f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_SHIELD -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx, cy - r * 0.82f)
                iconPath.lineTo(cx + r * 0.7f, cy - r * 0.5f)
                iconPath.lineTo(cx + r * 0.58f, cy + r * 0.2f)
                iconPath.lineTo(cx, cy + r * 0.82f)
                iconPath.lineTo(cx - r * 0.58f, cy + r * 0.2f)
                iconPath.lineTo(cx - r * 0.7f, cy - r * 0.5f)
                iconPath.close()
                canvas.drawPath(iconPath, iconPaint)
            }
            else -> drawn = drawExtraIcon(canvas, icon, cx, cy, r)
        }
        iconPaint.clearShadowLayer()
        return drawn
    }

    private fun drawExtraIcon(canvas: Canvas, icon: String, cx: Float, cy: Float, r: Float): Boolean {
        when (icon) {
            CrownSurfaceRenderer.ICON_MOUSE_MIDDLE, CrownSurfaceRenderer.ICON_MOUSE_WHEEL -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.62f, cy - r * 0.85f, cx + r * 0.62f, cy + r * 0.85f)
                canvas.drawRoundRect(arcRect, r * 0.55f, r * 0.55f, iconPaint)
                canvas.drawLine(cx, cy - r * 0.85f, cx, cy + r * 0.05f, iconPaint)
                iconPaint.style = Paint.Style.FILL
                canvas.drawRoundRect(cx - r * 0.09f, cy - r * 0.55f, cx + r * 0.09f, cy - r * 0.18f, r * 0.09f, r * 0.09f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_KEYBOARD -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.9f, cy - r * 0.55f, cx + r * 0.9f, cy + r * 0.55f)
                canvas.drawRoundRect(arcRect, r * 0.16f, r * 0.16f, iconPaint)
                iconPaint.style = Paint.Style.FILL
                for (row in 0..1) {
                    for (col in -2..2) {
                        canvas.drawCircle(cx + col * r * 0.3f, cy - r * 0.2f + row * r * 0.36f, r * 0.075f, iconPaint)
                    }
                }
            }
            CrownSurfaceRenderer.ICON_GAMEPAD -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.95f, cy - r * 0.48f, cx + r * 0.95f, cy + r * 0.55f)
                canvas.drawRoundRect(arcRect, r * 0.38f, r * 0.38f, iconPaint)
                canvas.drawCircle(cx - r * 0.45f, cy + r * 0.02f, r * 0.2f, iconPaint)
                canvas.drawCircle(cx + r * 0.45f, cy + r * 0.02f, r * 0.2f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_BUTTON_A, CrownSurfaceRenderer.ICON_BUTTON_B,
            CrownSurfaceRenderer.ICON_BUTTON_X, CrownSurfaceRenderer.ICON_BUTTON_Y -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy, r * 0.72f, iconPaint)
                drawGlyphText(canvas, letterForButton(icon), cx, cy, r * 1.05f)
            }
            CrownSurfaceRenderer.ICON_PS_TRIANGLE, CrownSurfaceRenderer.ICON_PS_CIRCLE,
            CrownSurfaceRenderer.ICON_PS_CROSS, CrownSurfaceRenderer.ICON_PS_SQUARE -> {
                iconPaint.style = Paint.Style.STROKE
                when (icon) {
                    CrownSurfaceRenderer.ICON_PS_TRIANGLE -> {
                        iconPath.reset()
                        iconPath.moveTo(cx, cy - r * 0.62f)
                        iconPath.lineTo(cx + r * 0.68f, cy + r * 0.5f)
                        iconPath.lineTo(cx - r * 0.68f, cy + r * 0.5f)
                        iconPath.close()
                        canvas.drawPath(iconPath, iconPaint)
                    }
                    CrownSurfaceRenderer.ICON_PS_CIRCLE -> canvas.drawCircle(cx, cy, r * 0.62f, iconPaint)
                    CrownSurfaceRenderer.ICON_PS_CROSS -> {
                        canvas.drawLine(cx - r * 0.5f, cy - r * 0.5f, cx + r * 0.5f, cy + r * 0.5f, iconPaint)
                        canvas.drawLine(cx + r * 0.5f, cy - r * 0.5f, cx - r * 0.5f, cy + r * 0.5f, iconPaint)
                    }
                    else -> canvas.drawRect(cx - r * 0.5f, cy - r * 0.5f, cx + r * 0.5f, cy + r * 0.5f, iconPaint)
                }
            }
            CrownSurfaceRenderer.ICON_TRIGGER_L, CrownSurfaceRenderer.ICON_TRIGGER_R -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.62f, cy - r * 0.6f, cx + r * 0.62f, cy + r * 0.55f)
                canvas.drawRoundRect(arcRect, r * 0.28f, r * 0.28f, iconPaint)
                drawGlyphText(
                    canvas,
                    if (icon == CrownSurfaceRenderer.ICON_TRIGGER_L) "LT" else "RT",
                    cx,
                    cy + r * 0.06f,
                    r * 0.6f
                )
            }
            CrownSurfaceRenderer.ICON_BUMPER_L, CrownSurfaceRenderer.ICON_BUMPER_R -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.9f, cy - r * 0.34f, cx + r * 0.9f, cy + r * 0.34f)
                canvas.drawRoundRect(arcRect, r * 0.3f, r * 0.3f, iconPaint)
                drawGlyphText(
                    canvas,
                    if (icon == CrownSurfaceRenderer.ICON_BUMPER_L) "LB" else "RB",
                    cx,
                    cy + r * 0.02f,
                    r * 0.55f
                )
            }
            CrownSurfaceRenderer.ICON_ARROW_UP, CrownSurfaceRenderer.ICON_ARROW_DOWN,
            CrownSurfaceRenderer.ICON_ARROW_LEFT, CrownSurfaceRenderer.ICON_ARROW_RIGHT -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                when (icon) {
                    CrownSurfaceRenderer.ICON_ARROW_UP -> {
                        iconPath.moveTo(cx, cy - r * 0.7f)
                        iconPath.lineTo(cx - r * 0.55f, cy)
                        iconPath.lineTo(cx + r * 0.55f, cy)
                    }
                    CrownSurfaceRenderer.ICON_ARROW_DOWN -> {
                        iconPath.moveTo(cx, cy + r * 0.7f)
                        iconPath.lineTo(cx - r * 0.55f, cy)
                        iconPath.lineTo(cx + r * 0.55f, cy)
                    }
                    CrownSurfaceRenderer.ICON_ARROW_LEFT -> {
                        iconPath.moveTo(cx - r * 0.7f, cy)
                        iconPath.lineTo(cx, cy - r * 0.55f)
                        iconPath.lineTo(cx, cy + r * 0.55f)
                    }
                    else -> {
                        iconPath.moveTo(cx + r * 0.7f, cy)
                        iconPath.lineTo(cx, cy - r * 0.55f)
                        iconPath.lineTo(cx, cy + r * 0.55f)
                    }
                }
                iconPath.close()
                canvas.drawPath(iconPath, iconPaint)
            }
            CrownSurfaceRenderer.ICON_DPAD -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.28f, cy - r * 0.85f)
                iconPath.lineTo(cx + r * 0.28f, cy - r * 0.85f)
                iconPath.lineTo(cx + r * 0.28f, cy - r * 0.28f)
                iconPath.lineTo(cx + r * 0.85f, cy - r * 0.28f)
                iconPath.lineTo(cx + r * 0.85f, cy + r * 0.28f)
                iconPath.lineTo(cx + r * 0.28f, cy + r * 0.28f)
                iconPath.lineTo(cx + r * 0.28f, cy + r * 0.85f)
                iconPath.lineTo(cx - r * 0.28f, cy + r * 0.85f)
                iconPath.lineTo(cx - r * 0.28f, cy + r * 0.28f)
                iconPath.lineTo(cx - r * 0.85f, cy + r * 0.28f)
                iconPath.lineTo(cx - r * 0.85f, cy - r * 0.28f)
                iconPath.lineTo(cx - r * 0.28f, cy - r * 0.28f)
                iconPath.close()
                canvas.drawPath(iconPath, iconPaint)
            }
            CrownSurfaceRenderer.ICON_SPRINT -> {
                iconPaint.style = Paint.Style.STROKE
                for (i in 0..1) {
                    iconPath.reset()
                    iconPath.moveTo(cx - r * 0.55f + i * r * 0.5f, cy - r * 0.55f)
                    iconPath.lineTo(cx - r * 0.05f + i * r * 0.5f, cy)
                    iconPath.lineTo(cx - r * 0.55f + i * r * 0.5f, cy + r * 0.55f)
                    canvas.drawPath(iconPath, iconPaint)
                }
            }
            CrownSurfaceRenderer.ICON_INTERACT -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx - r * 0.12f, cy - r * 0.32f, r * 0.3f, iconPaint)
                canvas.drawLine(cx - r * 0.12f, cy - r * 0.02f, cx - r * 0.12f, cy + r * 0.62f, iconPaint)
                canvas.drawLine(cx - r * 0.45f, cy + r * 0.22f, cx + r * 0.25f, cy + r * 0.22f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_BACKPACK -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.6f, cy - r * 0.45f, cx + r * 0.6f, cy + r * 0.75f)
                canvas.drawRoundRect(arcRect, r * 0.22f, r * 0.22f, iconPaint)
                arcRect.set(cx - r * 0.28f, cy - r * 0.8f, cx + r * 0.28f, cy - r * 0.35f)
                canvas.drawArc(arcRect, 180f, 180f, false, iconPaint)
                canvas.drawLine(cx - r * 0.4f, cy + r * 0.02f, cx + r * 0.4f, cy + r * 0.02f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_MAP -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.85f, cy - r * 0.55f)
                iconPath.lineTo(cx - r * 0.3f, cy - r * 0.75f)
                iconPath.lineTo(cx + r * 0.3f, cy - r * 0.4f)
                iconPath.lineTo(cx + r * 0.85f, cy - r * 0.6f)
                iconPath.lineTo(cx + r * 0.85f, cy + r * 0.55f)
                iconPath.lineTo(cx + r * 0.3f, cy + r * 0.75f)
                iconPath.lineTo(cx - r * 0.3f, cy + r * 0.4f)
                iconPath.lineTo(cx - r * 0.85f, cy + r * 0.6f)
                iconPath.close()
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx - r * 0.3f, cy - r * 0.75f, cx - r * 0.3f, cy + r * 0.4f, iconPaint)
                canvas.drawLine(cx + r * 0.3f, cy - r * 0.4f, cx + r * 0.3f, cy + r * 0.75f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_HEAL -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy, r * 0.75f, iconPaint)
                canvas.drawLine(cx - r * 0.4f, cy, cx + r * 0.4f, cy, iconPaint)
                canvas.drawLine(cx, cy - r * 0.4f, cx, cy + r * 0.4f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_GRENADE -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy + r * 0.12f, r * 0.55f, iconPaint)
                canvas.drawRect(cx - r * 0.16f, cy - r * 0.72f, cx + r * 0.16f, cy - r * 0.44f, iconPaint)
                canvas.drawLine(cx + r * 0.16f, cy - r * 0.6f, cx + r * 0.5f, cy - r * 0.78f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_MELEE -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawLine(cx - r * 0.6f, cy + r * 0.6f, cx + r * 0.55f, cy - r * 0.55f, iconPaint)
                canvas.drawLine(cx - r * 0.12f, cy + r * 0.5f, cx + r * 0.12f, cy + r * 0.74f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_FIRE -> {
                iconPaint.style = Paint.Style.STROKE
                for (i in 0 until 8) {
                    val angle = Math.toRadians((i * 45).toDouble())
                    val dx = kotlin.math.cos(angle).toFloat()
                    val dy = kotlin.math.sin(angle).toFloat()
                    canvas.drawLine(cx + dx * r * 0.25f, cy + dy * r * 0.25f, cx + dx * r * 0.8f, cy + dy * r * 0.8f, iconPaint)
                }
                canvas.drawCircle(cx, cy, r * 0.18f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_AIM -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy, r * 0.55f, iconPaint)
                canvas.drawLine(cx - r * 0.9f, cy, cx - r * 0.5f, cy, iconPaint)
                canvas.drawLine(cx + r * 0.5f, cy, cx + r * 0.9f, cy, iconPaint)
                canvas.drawLine(cx, cy - r * 0.9f, cx, cy - r * 0.5f, iconPaint)
                canvas.drawLine(cx, cy + r * 0.5f, cx, cy + r * 0.9f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_VOICE -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.3f, cy - r * 0.75f, cx + r * 0.3f, cy + r * 0.15f)
                canvas.drawRoundRect(arcRect, r * 0.3f, r * 0.3f, iconPaint)
                arcRect.set(cx - r * 0.55f, cy - r * 0.35f, cx + r * 0.55f, cy + r * 0.4f)
                canvas.drawArc(arcRect, 0f, 180f, false, iconPaint)
                canvas.drawLine(cx, cy + r * 0.4f, cx, cy + r * 0.75f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_CHAT -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.8f, cy - r * 0.6f, cx + r * 0.8f, cy + r * 0.45f)
                canvas.drawRoundRect(arcRect, r * 0.28f, r * 0.28f, iconPaint)
                canvas.drawLine(cx - r * 0.3f, cy + r * 0.45f, cx - r * 0.45f, cy + r * 0.8f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_SCREENSHOT -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.8f, cy - r * 0.5f, cx + r * 0.8f, cy + r * 0.62f)
                canvas.drawRoundRect(arcRect, r * 0.18f, r * 0.18f, iconPaint)
                canvas.drawCircle(cx, cy + r * 0.05f, r * 0.28f, iconPaint)
                canvas.drawRect(cx - r * 0.25f, cy - r * 0.68f, cx + r * 0.25f, cy - r * 0.5f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_HOME -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.8f, cy - r * 0.05f)
                iconPath.lineTo(cx, cy - r * 0.75f)
                iconPath.lineTo(cx + r * 0.8f, cy - r * 0.05f)
                canvas.drawPath(iconPath, iconPaint)
                arcRect.set(cx - r * 0.55f, cy - r * 0.15f, cx + r * 0.55f, cy + r * 0.8f)
                canvas.drawRoundRect(arcRect, r * 0.1f, r * 0.1f, iconPaint)
            }
            CrownSurfaceRenderer.ICON_BACK -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx + r * 0.7f, cy)
                iconPath.lineTo(cx - r * 0.6f, cy)
                iconPath.moveTo(cx - r * 0.2f, cy - r * 0.4f)
                iconPath.lineTo(cx - r * 0.6f, cy)
                iconPath.lineTo(cx - r * 0.2f, cy + r * 0.4f)
                canvas.drawPath(iconPath, iconPaint)
            }
            CrownSurfaceRenderer.ICON_START, CrownSurfaceRenderer.ICON_SELECT -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.7f, cy - r * 0.32f, cx + r * 0.7f, cy + r * 0.32f)
                canvas.drawRoundRect(arcRect, r * 0.3f, r * 0.3f, iconPaint)
                drawGlyphText(canvas, if (icon == CrownSurfaceRenderer.ICON_START) "ST" else "SE", cx, cy + r * 0.02f, r * 0.5f)
            }
            CrownSurfaceRenderer.ICON_ROLL -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.65f, cy - r * 0.65f, cx + r * 0.65f, cy + r * 0.65f)
                canvas.drawArc(arcRect, -60f, 300f, false, iconPaint)
                iconPath.reset()
                iconPath.moveTo(cx + r * 0.62f, cy - r * 0.62f)
                iconPath.lineTo(cx + r * 0.72f, cy - r * 0.18f)
                iconPath.lineTo(cx + r * 0.3f, cy - r * 0.42f)
                canvas.drawPath(iconPath, iconPaint)
            }
            else -> return false
        }
        return true
    }

    private fun drawGlyphText(canvas: Canvas, text: String, cx: Float, cy: Float, textSize: Float) {
        textPaint.color = iconPaint.color
        textPaint.textSize = textSize
        textPaint.isFakeBoldText = true
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.setShadowLayer(2f, 0f, 1f, 0x88000000.toInt())
        textPaint.getFontMetrics(fontMetrics)
        val baseline = cy - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
        canvas.drawText(text, cx, baseline, textPaint)
        textPaint.clearShadowLayer()
    }

    private fun letterForButton(icon: String): String = when (icon) {
        CrownSurfaceRenderer.ICON_BUTTON_A -> "A"
        CrownSurfaceRenderer.ICON_BUTTON_B -> "B"
        CrownSurfaceRenderer.ICON_BUTTON_X -> "X"
        else -> "Y"
    }
}
