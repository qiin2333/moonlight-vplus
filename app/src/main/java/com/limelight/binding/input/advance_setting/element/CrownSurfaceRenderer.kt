package com.limelight.binding.input.advance_setting.element

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Shared high-craft renderer for Crown virtual controls.
 * Uses pre-allocated Paint/Path/RectF instances and OEM-safe explicit specular banding
 * (matching virtual_controller/ControllerSurface) so buttons and sticks have tactile
 * glass depth, anti-aliased strokes, contrast-protected typography, and vector glyphs.
 */
class CrownSurfaceRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val surfaceRect = RectF()
    private val arcRect = RectF()
    private val clipPath = Path()
    private val crossPath = Path()
    private val iconPath = Path()
    private val fontMetrics = Paint.FontMetrics()

    private var cachedSweepGradient: SweepGradient? = null
    private var cachedSweepRgb: Int = -1

    fun drawButtonSurface(
        canvas: Canvas,
        width: Float,
        height: Float,
        radiusPx: Float,
        thickPx: Float,
        density: Float,
        normalColor: Int,
        pressedColor: Int,
        backgroundColor: Int,
        pressProgress: Float,
        theme: CrownMaterialTheme?
    ) {
        if (width <= 1f || height <= 1f) return
        val effectiveStroke = min(normalizeStroke(thickPx, density), min(width, height) * 0.08f)
        val inset = effectiveStroke * 0.5f + 1.5f * density
        if (width <= inset * 2f || height <= inset * 2f) return

        surfaceRect.set(inset, inset, width - inset, height - inset)
        val normalizedRadius = if (radiusPx <= 0f) 0f else maxOf(radiusPx, 2f * density)
        val clampedRadius = normalizedRadius.coerceIn(0f, min(surfaceRect.width(), surfaceRect.height()) * 0.5f)
        val scale = 1f - 0.06f * pressProgress.coerceIn(0f, 1f)
        val cx = width * 0.5f
        val cy = height * 0.5f

        val checkpoint = canvas.save()
        if (scale < 0.999f) {
            canvas.scale(scale, scale, cx, cy)
        }

        clipPath.reset()
        clipPath.addRoundRect(surfaceRect, clampedRadius, clampedRadius, Path.Direction.CW)

        // 1. Cyber / Active outer glow
        if (theme != null && (pressProgress > 0.02f || theme == CrownMaterialTheme.CYBER_GLOW)) {
            val baseGlowAlpha = if (pressProgress > 0.02f) {
                (theme.glowAlpha * (0.4f + 0.85f * pressProgress)).toInt().coerceIn(0, 120)
            } else {
                (theme.glowAlpha * 0.35f).toInt().coerceIn(0, 60)
            }
            if (baseGlowAlpha > 0) {
                val glowColor = if (pressProgress > 0.05f) pressedColor else normalColor
                strokePaint.shader = null
                strokePaint.style = Paint.Style.STROKE
                strokePaint.strokeWidth = effectiveStroke + 3.5f * density
                strokePaint.color = withAlpha(glowColor, baseGlowAlpha)
                canvas.drawPath(clipPath, strokePaint)
            }
        }

        // 2. Backdrop fill
        val bgAlpha = Color.alpha(backgroundColor)
        if (bgAlpha > 0) {
            fillPaint.shader = null
            fillPaint.color = backgroundColor
            canvas.drawPath(clipPath, fillPaint)
        }

        // 3. Layered glass gloss/shade bands (immune to OEM linear shader overrides)
        if (theme != null && bgAlpha > 0 && theme.glossStrength > 0.01f) {
            val bandCheckpoint = canvas.save()
            canvas.clipPath(clipPath)
            val bands = 20
            val bandHeight = surfaceRect.height() / bands
            val baseOpacity = bgAlpha
            for (band in 0 until bands) {
                val pos = (band + 0.5f) / bands
                val strength = when {
                    pos < 0.42f -> theme.glossStrength * (1f - pos / 0.42f)
                    pos > 0.62f -> theme.glossStrength * 0.85f * ((pos - 0.62f) / 0.38f)
                    else -> 0f
                }
                if (strength > 0.002f) {
                    val rgb = if (pos < 0.42f) 0xFFFFFF else 0x090D16
                    val a = (baseOpacity * strength).toInt().coerceIn(0, 255)
                    fillPaint.color = (a shl 24) or rgb
                    canvas.drawRect(
                        surfaceRect.left,
                        surfaceRect.top + band * bandHeight,
                        surfaceRect.right,
                        surfaceRect.top + (band + 1) * bandHeight + 0.5f,
                        fillPaint
                    )
                }
            }
            canvas.restoreToCount(bandCheckpoint)
        }

        // 4. Press inner highlight fill
        if (theme != null && pressProgress > 0.01f) {
            val pressAlpha = (theme.pressFillAlpha * pressProgress).toInt().coerceIn(0, 220)
            fillPaint.shader = null
            fillPaint.color = withAlpha(pressedColor, pressAlpha)
            canvas.drawPath(clipPath, fillPaint)
        }

        // 5. Primary rim border (blends smoothly from normalColor to pressedColor)
        val activeBorderColor = CrownMaterialTheme.mixColor(normalColor, pressedColor, pressProgress)
        if (effectiveStroke > 0f && Color.alpha(activeBorderColor) > 0) {
            strokePaint.shader = null
            strokePaint.style = Paint.Style.STROKE
            strokePaint.strokeWidth = effectiveStroke
            strokePaint.color = activeBorderColor
            canvas.drawPath(clipPath, strokePaint)
        }

        canvas.restoreToCount(checkpoint)
    }

    fun drawButtonContent(
        canvas: Canvas,
        width: Float,
        height: Float,
        density: Float,
        text: String?,
        valueTag: String?,
        iconId: String?,
        textSizePercent: Int,
        normalTextColor: Int,
        pressedTextColor: Int,
        pressProgress: Float,
        contentMode: Int = Element.CROWN_CONTENT_MODE_AUTO
    ) {
        val label = text.orEmpty()
        val scale = 1f - 0.06f * pressProgress.coerceIn(0f, 1f)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val contentColor = CrownMaterialTheme.mixColor(normalTextColor, pressedTextColor, pressProgress)

        val checkpoint = canvas.save()
        if (scale < 0.999f) {
            canvas.scale(scale, scale, cx, cy)
        }

        val resolvedIcon = iconId?.takeIf { it.isNotEmpty() } ?: inferIconFromTag(valueTag, label)
        val mode = when (contentMode) {
            Element.CROWN_CONTENT_MODE_TEXT -> 0
            Element.CROWN_CONTENT_MODE_ICON -> 1
            Element.CROWN_CONTENT_MODE_ICON_TEXT -> 2
            else -> when {
                resolvedIcon == null -> 0
                label.isEmpty() -> 1
                else -> 2
            }
        }
        val showBoth = mode == 2 && label.isNotEmpty()
        val iconCenterY = if (showBoth) height * 0.34f else cy
        val iconSide = min(width, if (showBoth) height * 0.68f else height)
        if (resolvedIcon != null && mode != 0 &&
            drawVectorIcon(canvas, resolvedIcon, cx, iconCenterY, iconSide, density, contentColor)) {
            if (showBoth) {
                textPaint.color = withAlpha(contentColor, (Color.alpha(contentColor) * 0.86f).toInt())
                textPaint.textSize = (height * (textSizePercent / 100f) * 0.5f).coerceIn(1f, maxOf(1f, height * 0.27f))
                textPaint.isFakeBoldText = true
                val measured = textPaint.measureText(label)
                val maxWidth = width * 0.8f
                if (measured > maxWidth && measured > 0f) textPaint.textSize *= maxWidth / measured
                textPaint.setShadowLayer(2f * density, 0f, 1f * density, 0xAA000000.toInt())
                textPaint.getFontMetrics(fontMetrics)
                canvas.drawText(label, cx, height * 0.76f - (fontMetrics.ascent + fontMetrics.descent) * 0.5f, textPaint)
                textPaint.clearShadowLayer()
            }
            canvas.restoreToCount(checkpoint)
            return
        }

        if (label.isNotEmpty()) {
            var targetSize = (height * (textSizePercent / 100f)).coerceAtLeast(9f * density)
            val maxTextWidth = (width * 0.80f).coerceAtLeast(12f * density)
            textPaint.textSize = targetSize
            textPaint.isFakeBoldText = label.length <= 4
            val measured = textPaint.measureText(label)
            if (measured > maxTextWidth && measured > 0f) {
                targetSize = (targetSize * (maxTextWidth / measured)).coerceAtLeast(8f * density)
                textPaint.textSize = targetSize
            }
            textPaint.color = contentColor
            textPaint.setShadowLayer(2.5f * density, 0f, 1f * density, 0x99000000.toInt())
            textPaint.getFontMetrics(fontMetrics)
            val baselineY = cy - (fontMetrics.top + fontMetrics.bottom) * 0.5f
            canvas.drawText(label, cx, baselineY, textPaint)
            textPaint.clearShadowLayer()
        }

        canvas.restoreToCount(checkpoint)
    }

    fun drawSwitchIndicator(
        canvas: Canvas,
        width: Float,
        height: Float,
        density: Float,
        active: Boolean,
        normalColor: Int,
        pressedColor: Int
    ) {
        val dotRadius = (min(width, height) * 0.065f).coerceIn(2.5f * density, 5.5f * density)
        val pad = min(width, height) * 0.18f
        val dotX = width - pad
        val dotY = pad
        if (active) {
            fillPaint.shader = null
            fillPaint.color = withAlpha(pressedColor, 0x55)
            canvas.drawCircle(dotX, dotY, dotRadius * 1.9f, fillPaint)
            fillPaint.color = pressedColor
            canvas.drawCircle(dotX, dotY, dotRadius, fillPaint)
            fillPaint.color = 0xE6FFFFFF.toInt()
            canvas.drawCircle(dotX, dotY, dotRadius * 0.45f, fillPaint)
        } else {
            strokePaint.shader = null
            strokePaint.style = Paint.Style.STROKE
            strokePaint.strokeWidth = maxOf(1f * density, 1f)
            strokePaint.color = withAlpha(normalColor, 0x99)
            canvas.drawCircle(dotX, dotY, dotRadius * 0.85f, strokePaint)
        }
    }

    fun drawCombineBadge(
        canvas: Canvas,
        width: Float,
        height: Float,
        density: Float,
        color: Int
    ) {
        val alpha = combineBadgeAlpha(color)
        if (alpha == 0) return
        val r = (1.7f * density).coerceAtLeast(1.5f)
        val cy = height * 0.80f
        val cx = width * 0.5f
        strokePaint.shader = null
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = (1f * density).coerceAtLeast(1f)
        strokePaint.color = withAlpha(color, alpha)
        canvas.drawCircle(cx - r * 0.85f, cy, r, strokePaint)
        canvas.drawCircle(cx + r * 0.85f, cy, r, strokePaint)
    }

    fun drawHiddenStick(
        canvas: Canvas, cx: Float, cy: Float, knobX: Float, knobY: Float,
        outerRadius: Float, deadZoneRadius: Float, capRadius: Float,
        thickPx: Float, density: Float,
        normalColor: Int, pressedColor: Int, backgroundColor: Int,
        pressProgress: Float, editing: Boolean, showCap: Boolean, theme: CrownMaterialTheme?
    ) {
        // Material backdrops and direction glows have their own alpha. Skip them too.
        if (!editing && isStickTransparent(normalColor, pressedColor, backgroundColor)) return
        drawStickBase(
            canvas, cx, cy, outerRadius, deadZoneRadius, thickPx, density,
            normalColor, pressedColor, backgroundColor, pressProgress,
            editing, knobX - cx, knobY - cy, theme
        )
        if (showCap) {
            drawStickCap(
                canvas, knobX, knobY, capRadius, thickPx, density,
                normalColor, pressedColor, pressProgress, theme
            )
        }
    }

    fun drawStickBase(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        outerRadius: Float,
        deadZoneRadius: Float,
        thickPx: Float,
        density: Float,
        normalColor: Int,
        pressedColor: Int,
        backgroundColor: Int,
        pressProgress: Float,
        showDeadZone: Boolean,
        knobOffsetX: Float,
        knobOffsetY: Float,
        theme: CrownMaterialTheme?
    ) {
        if (outerRadius <= 2f) return
        val stroke = min(normalizeStroke(thickPx, density), outerRadius * 0.12f)

        // Backdrop disc
        val bgAlpha = Color.alpha(backgroundColor)
        val effectiveBg = if (theme == null) {
            backgroundColor
        } else if (bgAlpha == 0 && theme != CrownMaterialTheme.STEALTH_OUTLINE) {
            theme.scaleColorAlpha(0xFF0E131E.toInt(), (theme.backdropFallbackAlpha * 0.78f).toInt())
        } else {
            backgroundColor
        }
        if (Color.alpha(effectiveBg) > 0) {
            fillPaint.shader = null
            fillPaint.color = effectiveBg
            canvas.drawCircle(cx, cy, outerRadius, fillPaint)
        }

        // Subtle inner guide ring
        strokePaint.shader = null
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = maxOf(1f, stroke * 0.65f)
        strokePaint.color = withAlpha(normalColor, (Color.alpha(normalColor) * 0.24f).toInt())
        canvas.drawCircle(cx, cy, (outerRadius - stroke * 2.5f).coerceAtLeast(1f), strokePaint)

        // Outer ring
        strokePaint.strokeWidth = stroke
        strokePaint.color = CrownMaterialTheme.mixColor(
            withAlpha(normalColor, (Color.alpha(normalColor) * 0.68f).toInt()),
            pressedColor,
            pressProgress * 0.6f
        )
        canvas.drawCircle(cx, cy, outerRadius, strokePaint)

        // Dead zone only visible during edit / deadzone calibration to avoid visual clutter
        if (showDeadZone && deadZoneRadius > 2f) {
            strokePaint.strokeWidth = maxOf(1f, 1.1f * density)
            strokePaint.color = withAlpha(normalColor, 0x66)
            canvas.drawCircle(cx, cy, deadZoneRadius, strokePaint)
        }

        // Directional SweepGradient glow arc when actively pushed
        val magnitude = hypot(knobOffsetX, knobOffsetY)
        if (theme != null && pressProgress > 0.05f && magnitude > stroke * 1.2f) {
            val angleDeg = Math.toDegrees(atan2(knobOffsetY.toDouble(), knobOffsetX.toDouble())).toFloat()
            val strength = (magnitude / outerRadius.coerceAtLeast(1f)).coerceIn(0.15f, 1f)
            val rgb = pressedColor and 0x00FFFFFF
            if (cachedSweepGradient == null || cachedSweepRgb != rgb) {
                cachedSweepRgb = rgb
                cachedSweepGradient = SweepGradient(
                    0f, 0f,
                    intArrayOf(withAlpha(pressedColor, 0xCC), 0x00000000, 0x00000000, withAlpha(pressedColor, 0xCC)),
                    floatArrayOf(0f, 0.14f, 0.86f, 1f)
                )
            }
            val save = canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(angleDeg)
            arcRect.set(-outerRadius, -outerRadius, outerRadius, outerRadius)
            strokePaint.shader = cachedSweepGradient
            strokePaint.strokeWidth = stroke * 3.2f
            strokePaint.color = withAlpha(pressedColor, (80 * strength).toInt())
            canvas.drawArc(arcRect, -42f, 84f, false, strokePaint)
            strokePaint.strokeWidth = stroke * 1.5f
            strokePaint.color = withAlpha(pressedColor, (220 * strength).toInt())
            canvas.drawArc(arcRect, -42f, 84f, false, strokePaint)
            strokePaint.shader = null
            canvas.restoreToCount(save)
        }
    }

    fun drawStickMiddleHeldRing(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        density: Float,
        pressedColor: Int
    ) {
        if (baseRadius <= 2f) return
        val ringWidth = maxOf(1.6f * density, 2f)
        strokePaint.shader = null
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = ringWidth
        strokePaint.color = withAlpha(pressedColor, 205)
        canvas.drawCircle(cx, cy, baseRadius + ringWidth * 1.4f, strokePaint)
    }

    fun drawStickMiddlePulse(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        density: Float,
        pressedColor: Int,
        progress: Float
    ) {
        if (baseRadius <= 2f) return
        val eased = 1f - (1f - progress) * (1f - progress)
        val ringRadius = (baseRadius - (2f + 4f * eased) * density).coerceAtLeast(1f)
        strokePaint.shader = null
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = maxOf(2f * density, 2.5f)
        strokePaint.color = withAlpha(
            CrownMaterialTheme.mixColor(pressedColor, 0xFFFFFFFF.toInt(), 0.35f),
            ((1f - progress) * 235f).toInt().coerceIn(0, 235)
        )
        canvas.drawCircle(cx, cy, ringRadius, strokePaint)
    }

    fun drawStickKnobContent(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        density: Float,
        text: String?,
        iconId: String?,
        contentMode: Int,
        textSizePercent: Int,
        textColor: Int,
        pressProgress: Float
    ) {
        if (radius <= 2f || (text.isNullOrEmpty() && iconId.isNullOrEmpty())) return
        val save = canvas.save()
        canvas.translate(cx - radius, cy - radius)
        drawButtonContent(
            canvas, radius * 2f, radius * 2f, density, text, null, iconId,
            textSizePercent, textColor, textColor, pressProgress, contentMode
        )
        canvas.restoreToCount(save)
    }

    fun drawStickCap(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        capRadius: Float,
        thickPx: Float,
        density: Float,
        normalColor: Int,
        pressedColor: Int,
        pressProgress: Float,
        theme: CrownMaterialTheme?
    ) {
        if (capRadius <= 2f) return
        val stroke = min(normalizeStroke(thickPx, density), capRadius * 0.15f)
        val activeColor = CrownMaterialTheme.mixColor(normalColor, pressedColor, pressProgress)

        val checkpoint = canvas.save()
        canvas.translate(cx, cy)
        surfaceRect.set(-capRadius, -capRadius, capRadius, capRadius)
        clipPath.reset()
        clipPath.addOval(surfaceRect, Path.Direction.CW)

        // Cap body fill
        fillPaint.shader = null
        fillPaint.color = CrownMaterialTheme.mixColor(
            withAlpha(0xFF1A2232.toInt(), 0xCC),
            withAlpha(pressedColor, 0x66),
            pressProgress
        )
        canvas.drawPath(clipPath, fillPaint)

        // Cap specular dome bands
        if (theme != null) {
            val bandClip = canvas.save()
            canvas.clipPath(clipPath)
            val bands = 14
            val bandH = (capRadius * 2f) / bands
            for (i in 0 until bands) {
                val pos = (i + 0.5f) / bands
                val strength = when {
                    pos < 0.42f -> (theme.glossStrength + 0.08f) * (1f - pos / 0.42f)
                    pos > 0.64f -> 0.16f * ((pos - 0.64f) / 0.36f)
                    else -> 0f
                }
                if (strength > 0.002f) {
                    val rgb = if (pos < 0.42f) 0xFFFFFF else 0x05080E
                    fillPaint.color = ((210 * strength).toInt().coerceIn(0, 255) shl 24) or rgb
                    canvas.drawRect(-capRadius, -capRadius + i * bandH, capRadius, -capRadius + (i + 1) * bandH + 0.5f, fillPaint)
                }
            }
            canvas.restoreToCount(bandClip)
        }

        // Outer rim
        strokePaint.shader = null
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = stroke
        strokePaint.color = activeColor
        canvas.drawOval(surfaceRect, strokePaint)

        // Inner thumb-grip ring
        val innerR = (capRadius - stroke * 1.8f).coerceAtLeast(1f)
        strokePaint.strokeWidth = maxOf(0.8f * density, 1f)
        strokePaint.color = withAlpha(0xFFFFFF, (42 + 48 * pressProgress).toInt())
        canvas.drawCircle(0f, 0f, innerR, strokePaint)

        canvas.restoreToCount(checkpoint)
    }

    fun drawModernDpad(
        canvas: Canvas,
        width: Float,
        height: Float,
        thickPx: Float,
        density: Float,
        directionMask: Int,
        leftMask: Int,
        upMask: Int,
        rightMask: Int,
        downMask: Int,
        normalColor: Int,
        pressedColor: Int,
        backgroundColor: Int,
        theme: CrownMaterialTheme?
    ) {
        if (width <= 8f || height <= 8f) return
        if (theme == null) {
            drawClassicDpad(
                canvas, width, height, thickPx, directionMask,
                leftMask, upMask, rightMask, downMask, normalColor, pressedColor, backgroundColor
            )
            return
        }
        val stroke = min(normalizeStroke(thickPx, density), min(width, height) * 0.08f)
        val pad = stroke * 0.5f + 2f * density
        val w = width - pad * 2f
        val h = height - pad * 2f
        val a1 = 0.34f
        val a2 = 0.66f

        crossPath.reset()
        crossPath.moveTo(pad + w * a1, pad)
        crossPath.lineTo(pad + w * a2, pad)
        crossPath.lineTo(pad + w * a2, pad + h * a1)
        crossPath.lineTo(pad + w, pad + h * a1)
        crossPath.lineTo(pad + w, pad + h * a2)
        crossPath.lineTo(pad + w * a2, pad + h * a2)
        crossPath.lineTo(pad + w * a2, pad + h)
        crossPath.lineTo(pad + w * a1, pad + h)
        crossPath.lineTo(pad + w * a1, pad + h * a2)
        crossPath.lineTo(pad, pad + h * a2)
        crossPath.lineTo(pad, pad + h * a1)
        crossPath.lineTo(pad + w * a1, pad + h * a1)
        crossPath.close()

        val bgAlpha = Color.alpha(backgroundColor)
        val effectiveBg = if (bgAlpha == 0 && theme != CrownMaterialTheme.STEALTH_OUTLINE) {
            theme.scaleColorAlpha(0xFF0E131E.toInt(), theme.backdropFallbackAlpha)
        } else {
            backgroundColor
        }
        if (Color.alpha(effectiveBg) > 0) {
            fillPaint.shader = null
            fillPaint.color = effectiveBg
            canvas.drawPath(crossPath, fillPaint)
        }

        // Cross outline
        strokePaint.shader = null
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = stroke
        strokePaint.color = withAlpha(normalColor, (Color.alpha(normalColor) * 0.85f).toInt())
        canvas.drawPath(crossPath, strokePaint)

        // Four directional lobes + directional triangles
        val cornerR = min(w, h) * 0.055f
        drawDpadArm(canvas, pad + w * 0.03f, pad + h * 0.37f, pad + w * 0.33f, pad + h * 0.63f, cornerR,
            (directionMask and leftMask) != 0, normalColor, pressedColor, stroke, theme, 180f)
        drawDpadArm(canvas, pad + w * 0.37f, pad + h * 0.03f, pad + w * 0.63f, pad + h * 0.33f, cornerR,
            (directionMask and upMask) != 0, normalColor, pressedColor, stroke, theme, -90f)
        drawDpadArm(canvas, pad + w * 0.67f, pad + h * 0.37f, pad + w * 0.97f, pad + h * 0.63f, cornerR,
            (directionMask and rightMask) != 0, normalColor, pressedColor, stroke, theme, 0f)
        drawDpadArm(canvas, pad + w * 0.37f, pad + h * 0.67f, pad + w * 0.63f, pad + h * 0.97f, cornerR,
            (directionMask and downMask) != 0, normalColor, pressedColor, stroke, theme, 90f)

        // Center tactile dimple
        val centerR = min(w, h) * 0.065f
        strokePaint.strokeWidth = maxOf(1f, stroke * 0.6f)
        strokePaint.color = withAlpha(if (directionMask != 0) pressedColor else normalColor, 0x66)
        canvas.drawCircle(width * 0.5f, height * 0.5f, centerR, strokePaint)
    }

    private fun drawClassicDpad(
        canvas: Canvas,
        width: Float,
        height: Float,
        thickPx: Float,
        directionMask: Int,
        leftMask: Int,
        upMask: Int,
        rightMask: Int,
        downMask: Int,
        normalColor: Int,
        pressedColor: Int,
        backgroundColor: Int
    ) {
        val thick = normalizeStroke(thickPx, 1f)
        val margin = thick + 5f
        val w33 = width * 0.33f
        val w66 = width * 0.66f
        val h33 = height * 0.33f
        val h66 = height * 0.66f

        crossPath.reset()
        crossPath.moveTo(w33, margin)
        crossPath.lineTo(w66, margin)
        crossPath.lineTo(width - margin, h33)
        crossPath.lineTo(width - margin, h66)
        crossPath.lineTo(w66, height - margin)
        crossPath.lineTo(w33, height - margin)
        crossPath.lineTo(margin, h66)
        crossPath.lineTo(margin, h33)
        crossPath.close()
        fillPaint.color = backgroundColor
        canvas.drawPath(crossPath, fillPaint)

        strokePaint.shader = null
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = thick

        fun drawArm(left: Float, top: Float, right: Float, bottom: Float, active: Boolean) {
            strokePaint.color = if (active) pressedColor else normalColor
            canvas.drawRect(left, top, right, bottom, strokePaint)
        }
        fun drawDiag(x1: Float, y1: Float, x2: Float, y2: Float, active: Boolean) {
            strokePaint.color = if (active) pressedColor else normalColor
            canvas.drawLine(x1, y1, x2, y2, strokePaint)
        }

        val leftActive = (directionMask and leftMask) != 0
        val upActive = (directionMask and upMask) != 0
        val rightActive = (directionMask and rightMask) != 0
        val downActive = (directionMask and downMask) != 0

        drawArm(margin, h33, w33, h66, leftActive)
        drawArm(w33, margin, w66, h33, upActive)
        drawArm(w66, h33, width - margin, h66, rightActive)
        drawArm(w33, h66, w66, height - margin, downActive)
        if (directionMask == 0) {
            drawArm(width * 0.36f, height * 0.36f, width * 0.63f, height * 0.63f, false)
        }
        drawDiag(margin, h33, w33, margin, leftActive && upActive)
        drawDiag(w66, margin, width - margin, h33, upActive && rightActive)
        drawDiag(width - margin, h66, w66, height - margin, rightActive && downActive)
        drawDiag(w33, height - margin, margin, h66, downActive && leftActive)
    }

    private fun drawDpadArm(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cornerRadius: Float,
        active: Boolean,
        normalColor: Int,
        pressedColor: Int,
        stroke: Float,
        theme: CrownMaterialTheme?,
        angleDeg: Float
    ) {
        surfaceRect.set(left, top, right, bottom)
        if (active) {
            fillPaint.shader = null
            fillPaint.color = withAlpha(pressedColor, (theme?.pressFillAlpha ?: 0x4C).coerceAtLeast(0x4C))
            canvas.drawRoundRect(surfaceRect, cornerRadius, cornerRadius, fillPaint)
            strokePaint.strokeWidth = stroke
            strokePaint.color = pressedColor
            canvas.drawRoundRect(surfaceRect, cornerRadius, cornerRadius, strokePaint)
        }
        val cx = surfaceRect.centerX()
        val cy = surfaceRect.centerY()
        val triR = min(surfaceRect.width(), surfaceRect.height()) * 0.24f
        val save = canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        iconPath.reset()
        iconPath.moveTo(triR, 0f)
        iconPath.lineTo(-triR * 0.75f, -triR * 0.78f)
        iconPath.lineTo(-triR * 0.75f, triR * 0.78f)
        iconPath.close()
        fillPaint.color = if (active) pressedColor else withAlpha(normalColor, 0x9E)
        canvas.drawPath(iconPath, fillPaint)
        canvas.restoreToCount(save)
    }

    private fun inferIconFromTag(valueTag: String?, label: String): String? {
        if (valueTag == null) return null
        return when (valueTag) {
            "SU" -> ICON_SCROLL_UP
            "SD" -> ICON_SCROLL_DOWN
            "m1" -> ICON_MOUSE_LEFT
            "m2" -> ICON_MOUSE_MIDDLE
            "m3" -> ICON_MOUSE_RIGHT
            "g4096" -> ICON_BUTTON_A
            "g8192" -> ICON_BUTTON_B
            "g16384" -> ICON_BUTTON_X
            "g32768" -> ICON_BUTTON_Y
            "g256" -> ICON_BUMPER_L
            "g512" -> ICON_BUMPER_R
            "lt" -> ICON_TRIGGER_L
            "rt" -> ICON_TRIGGER_R
            "g1" -> ICON_ARROW_UP
            "g2" -> ICON_ARROW_DOWN
            "g4" -> ICON_ARROW_LEFT
            "g8" -> ICON_ARROW_RIGHT
            "LS", "RS" -> ICON_GAMEPAD
            "OGM" -> ICON_MENU
            "EMS" -> ICON_EDIT
            "PZM" -> ICON_ZOOM
            "PKS", "AKS" -> ICON_KEYBOARD
            "MMS", "CMS", "TPM", "MTM", "MES", "MMO" -> ICON_MOUSE_LEFT
            else -> when {
                valueTag.startsWith("k") && label.isNotEmpty() -> when (label.lowercase()) {
                    "space" -> ICON_JUMP
                    "shift" -> ICON_SPRINT
                    "tab" -> ICON_BACKPACK
                    "esc" -> ICON_MENU
                    else -> null
                }
                else -> null
            }
        }
    }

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
            ICON_SCROLL_UP -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.65f, cy + r * 0.25f)
                iconPath.lineTo(cx, cy - r * 0.45f)
                iconPath.lineTo(cx + r * 0.65f, cy + r * 0.25f)
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx, cy - r * 0.35f, cx, cy + r * 0.65f, iconPaint)
            }
            ICON_SCROLL_DOWN -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.65f, cy - r * 0.25f)
                iconPath.lineTo(cx, cy + r * 0.45f)
                iconPath.lineTo(cx + r * 0.65f, cy - r * 0.25f)
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx, cy - r * 0.65f, cx, cy + r * 0.35f, iconPaint)
            }
            ICON_MOUSE_LEFT, ICON_MOUSE_RIGHT -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.62f, cy - r * 0.85f, cx + r * 0.62f, cy + r * 0.85f)
                canvas.drawRoundRect(arcRect, r * 0.55f, r * 0.55f, iconPaint)
                canvas.drawLine(cx - r * 0.6f, cy - r * 0.15f, cx + r * 0.6f, cy - r * 0.15f, iconPaint)
                canvas.drawLine(cx, cy - r * 0.85f, cx, cy - r * 0.15f, iconPaint)
                iconPaint.style = Paint.Style.FILL
                val dotX = if (icon == ICON_MOUSE_LEFT) cx - r * 0.28f else cx + r * 0.28f
                canvas.drawCircle(dotX, cy - r * 0.45f, r * 0.14f, iconPaint)
            }
            ICON_CROSSHAIR -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy, r * 0.68f, iconPaint)
                canvas.drawLine(cx - r, cy, cx - r * 0.35f, cy, iconPaint)
                canvas.drawLine(cx + r * 0.35f, cy, cx + r, cy, iconPaint)
                canvas.drawLine(cx, cy - r, cx, cy - r * 0.35f, iconPaint)
                canvas.drawLine(cx, cy + r * 0.35f, cx, cy + r, iconPaint)
            }
            ICON_JUMP -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.55f, cy - r * 0.1f)
                iconPath.lineTo(cx, cy - r * 0.72f)
                iconPath.lineTo(cx + r * 0.55f, cy - r * 0.1f)
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx - r * 0.6f, cy + r * 0.65f, cx + r * 0.6f, cy + r * 0.65f, iconPaint)
            }
            ICON_CROUCH -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.55f, cy - r * 0.25f)
                iconPath.lineTo(cx, cy + r * 0.35f)
                iconPath.lineTo(cx + r * 0.55f, cy - r * 0.25f)
                canvas.drawPath(iconPath, iconPaint)
                canvas.drawLine(cx - r * 0.65f, cy + r * 0.68f, cx + r * 0.65f, cy + r * 0.68f, iconPaint)
            }
            ICON_RELOAD -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f)
                canvas.drawArc(arcRect, -50f, 285f, false, iconPaint)
                iconPath.reset()
                iconPath.moveTo(cx + r * 0.42f, cy - r * 0.85f)
                iconPath.lineTo(cx + r * 0.68f, cy - r * 0.42f)
                iconPath.lineTo(cx + r * 0.18f, cy - r * 0.38f)
                canvas.drawPath(iconPath, iconPaint)
            }
            ICON_MENU -> {
                iconPaint.style = Paint.Style.STROKE
                for (i in -1..1) {
                    val y = cy + i * r * 0.55f
                    canvas.drawLine(cx - r * 0.68f, y, cx + r * 0.68f, y, iconPaint)
                }
            }
            ICON_EDIT -> {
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
            ICON_ZOOM -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx - r * 0.15f, cy - r * 0.15f, r * 0.55f, iconPaint)
                canvas.drawLine(cx + r * 0.25f, cy + r * 0.25f, cx + r * 0.75f, cy + r * 0.75f, iconPaint)
            }
            ICON_SHIELD -> {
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
            ICON_MOUSE_MIDDLE, ICON_MOUSE_WHEEL -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.62f, cy - r * 0.85f, cx + r * 0.62f, cy + r * 0.85f)
                canvas.drawRoundRect(arcRect, r * 0.55f, r * 0.55f, iconPaint)
                canvas.drawLine(cx, cy - r * 0.85f, cx, cy + r * 0.05f, iconPaint)
                iconPaint.style = Paint.Style.FILL
                canvas.drawRoundRect(cx - r * 0.09f, cy - r * 0.55f, cx + r * 0.09f, cy - r * 0.18f, r * 0.09f, r * 0.09f, iconPaint)
            }
            ICON_KEYBOARD -> {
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
            ICON_GAMEPAD -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.95f, cy - r * 0.48f, cx + r * 0.95f, cy + r * 0.55f)
                canvas.drawRoundRect(arcRect, r * 0.38f, r * 0.38f, iconPaint)
                canvas.drawCircle(cx - r * 0.45f, cy + r * 0.02f, r * 0.2f, iconPaint)
                canvas.drawCircle(cx + r * 0.45f, cy + r * 0.02f, r * 0.2f, iconPaint)
            }
            ICON_BUTTON_A, ICON_BUTTON_B, ICON_BUTTON_X, ICON_BUTTON_Y -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy, r * 0.72f, iconPaint)
                drawGlyphText(canvas, letterForButton(icon), cx, cy, r * 1.05f)
            }
            ICON_PS_TRIANGLE, ICON_PS_CIRCLE, ICON_PS_CROSS, ICON_PS_SQUARE -> {
                iconPaint.style = Paint.Style.STROKE
                when (icon) {
                    ICON_PS_TRIANGLE -> {
                        iconPath.reset()
                        iconPath.moveTo(cx, cy - r * 0.62f)
                        iconPath.lineTo(cx + r * 0.68f, cy + r * 0.5f)
                        iconPath.lineTo(cx - r * 0.68f, cy + r * 0.5f)
                        iconPath.close()
                        canvas.drawPath(iconPath, iconPaint)
                    }
                    ICON_PS_CIRCLE -> canvas.drawCircle(cx, cy, r * 0.62f, iconPaint)
                    ICON_PS_CROSS -> {
                        canvas.drawLine(cx - r * 0.5f, cy - r * 0.5f, cx + r * 0.5f, cy + r * 0.5f, iconPaint)
                        canvas.drawLine(cx + r * 0.5f, cy - r * 0.5f, cx - r * 0.5f, cy + r * 0.5f, iconPaint)
                    }
                    else -> canvas.drawRect(cx - r * 0.5f, cy - r * 0.5f, cx + r * 0.5f, cy + r * 0.5f, iconPaint)
                }
            }
            ICON_TRIGGER_L, ICON_TRIGGER_R -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.62f, cy - r * 0.6f, cx + r * 0.62f, cy + r * 0.55f)
                canvas.drawRoundRect(arcRect, r * 0.28f, r * 0.28f, iconPaint)
                drawGlyphText(canvas, if (icon == ICON_TRIGGER_L) "LT" else "RT", cx, cy + r * 0.06f, r * 0.6f)
            }
            ICON_BUMPER_L, ICON_BUMPER_R -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.9f, cy - r * 0.34f, cx + r * 0.9f, cy + r * 0.34f)
                canvas.drawRoundRect(arcRect, r * 0.3f, r * 0.3f, iconPaint)
                drawGlyphText(canvas, if (icon == ICON_BUMPER_L) "LB" else "RB", cx, cy + r * 0.02f, r * 0.55f)
            }
            ICON_ARROW_UP, ICON_ARROW_DOWN, ICON_ARROW_LEFT, ICON_ARROW_RIGHT -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                when (icon) {
                    ICON_ARROW_UP -> {
                        iconPath.moveTo(cx, cy - r * 0.7f)
                        iconPath.lineTo(cx - r * 0.55f, cy)
                        iconPath.lineTo(cx + r * 0.55f, cy)
                    }
                    ICON_ARROW_DOWN -> {
                        iconPath.moveTo(cx, cy + r * 0.7f)
                        iconPath.lineTo(cx - r * 0.55f, cy)
                        iconPath.lineTo(cx + r * 0.55f, cy)
                    }
                    ICON_ARROW_LEFT -> {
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
            ICON_DPAD -> {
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
            ICON_SPRINT -> {
                iconPaint.style = Paint.Style.STROKE
                for (i in 0..1) {
                    iconPath.reset()
                    iconPath.moveTo(cx - r * 0.55f + i * r * 0.5f, cy - r * 0.55f)
                    iconPath.lineTo(cx - r * 0.05f + i * r * 0.5f, cy)
                    iconPath.lineTo(cx - r * 0.55f + i * r * 0.5f, cy + r * 0.55f)
                    canvas.drawPath(iconPath, iconPaint)
                }
            }
            ICON_INTERACT -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx - r * 0.12f, cy - r * 0.32f, r * 0.3f, iconPaint)
                canvas.drawLine(cx - r * 0.12f, cy - r * 0.02f, cx - r * 0.12f, cy + r * 0.62f, iconPaint)
                canvas.drawLine(cx - r * 0.45f, cy + r * 0.22f, cx + r * 0.25f, cy + r * 0.22f, iconPaint)
            }
            ICON_BACKPACK -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.6f, cy - r * 0.45f, cx + r * 0.6f, cy + r * 0.75f)
                canvas.drawRoundRect(arcRect, r * 0.22f, r * 0.22f, iconPaint)
                arcRect.set(cx - r * 0.28f, cy - r * 0.8f, cx + r * 0.28f, cy - r * 0.35f)
                canvas.drawArc(arcRect, 180f, 180f, false, iconPaint)
                canvas.drawLine(cx - r * 0.4f, cy + r * 0.02f, cx + r * 0.4f, cy + r * 0.02f, iconPaint)
            }
            ICON_MAP -> {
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
            ICON_HEAL -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy, r * 0.75f, iconPaint)
                canvas.drawLine(cx - r * 0.4f, cy, cx + r * 0.4f, cy, iconPaint)
                canvas.drawLine(cx, cy - r * 0.4f, cx, cy + r * 0.4f, iconPaint)
            }
            ICON_GRENADE -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy + r * 0.12f, r * 0.55f, iconPaint)
                canvas.drawRect(cx - r * 0.16f, cy - r * 0.72f, cx + r * 0.16f, cy - r * 0.44f, iconPaint)
                canvas.drawLine(cx + r * 0.16f, cy - r * 0.6f, cx + r * 0.5f, cy - r * 0.78f, iconPaint)
            }
            ICON_MELEE -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawLine(cx - r * 0.6f, cy + r * 0.6f, cx + r * 0.55f, cy - r * 0.55f, iconPaint)
                canvas.drawLine(cx - r * 0.12f, cy + r * 0.5f, cx + r * 0.12f, cy + r * 0.74f, iconPaint)
            }
            ICON_FIRE -> {
                iconPaint.style = Paint.Style.STROKE
                for (i in 0 until 8) {
                    val angle = Math.toRadians((i * 45).toDouble())
                    val dx = kotlin.math.cos(angle).toFloat()
                    val dy = kotlin.math.sin(angle).toFloat()
                    canvas.drawLine(cx + dx * r * 0.25f, cy + dy * r * 0.25f, cx + dx * r * 0.8f, cy + dy * r * 0.8f, iconPaint)
                }
                canvas.drawCircle(cx, cy, r * 0.18f, iconPaint)
            }
            ICON_AIM -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawCircle(cx, cy, r * 0.55f, iconPaint)
                canvas.drawLine(cx - r * 0.9f, cy, cx - r * 0.5f, cy, iconPaint)
                canvas.drawLine(cx + r * 0.5f, cy, cx + r * 0.9f, cy, iconPaint)
                canvas.drawLine(cx, cy - r * 0.9f, cx, cy - r * 0.5f, iconPaint)
                canvas.drawLine(cx, cy + r * 0.5f, cx, cy + r * 0.9f, iconPaint)
            }
            ICON_VOICE -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.3f, cy - r * 0.75f, cx + r * 0.3f, cy + r * 0.15f)
                canvas.drawRoundRect(arcRect, r * 0.3f, r * 0.3f, iconPaint)
                arcRect.set(cx - r * 0.55f, cy - r * 0.35f, cx + r * 0.55f, cy + r * 0.4f)
                canvas.drawArc(arcRect, 0f, 180f, false, iconPaint)
                canvas.drawLine(cx, cy + r * 0.4f, cx, cy + r * 0.75f, iconPaint)
            }
            ICON_CHAT -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.8f, cy - r * 0.6f, cx + r * 0.8f, cy + r * 0.45f)
                canvas.drawRoundRect(arcRect, r * 0.28f, r * 0.28f, iconPaint)
                canvas.drawLine(cx - r * 0.3f, cy + r * 0.45f, cx - r * 0.45f, cy + r * 0.8f, iconPaint)
            }
            ICON_SCREENSHOT -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.8f, cy - r * 0.5f, cx + r * 0.8f, cy + r * 0.62f)
                canvas.drawRoundRect(arcRect, r * 0.18f, r * 0.18f, iconPaint)
                canvas.drawCircle(cx, cy + r * 0.05f, r * 0.28f, iconPaint)
                canvas.drawRect(cx - r * 0.25f, cy - r * 0.68f, cx + r * 0.25f, cy - r * 0.5f, iconPaint)
            }
            ICON_HOME -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx - r * 0.8f, cy - r * 0.05f)
                iconPath.lineTo(cx, cy - r * 0.75f)
                iconPath.lineTo(cx + r * 0.8f, cy - r * 0.05f)
                canvas.drawPath(iconPath, iconPaint)
                arcRect.set(cx - r * 0.55f, cy - r * 0.15f, cx + r * 0.55f, cy + r * 0.8f)
                canvas.drawRoundRect(arcRect, r * 0.1f, r * 0.1f, iconPaint)
            }
            ICON_BACK -> {
                iconPaint.style = Paint.Style.STROKE
                iconPath.reset()
                iconPath.moveTo(cx + r * 0.7f, cy)
                iconPath.lineTo(cx - r * 0.6f, cy)
                iconPath.moveTo(cx - r * 0.2f, cy - r * 0.4f)
                iconPath.lineTo(cx - r * 0.6f, cy)
                iconPath.lineTo(cx - r * 0.2f, cy + r * 0.4f)
                canvas.drawPath(iconPath, iconPaint)
            }
            ICON_START, ICON_SELECT -> {
                iconPaint.style = Paint.Style.STROKE
                arcRect.set(cx - r * 0.7f, cy - r * 0.32f, cx + r * 0.7f, cy + r * 0.32f)
                canvas.drawRoundRect(arcRect, r * 0.3f, r * 0.3f, iconPaint)
                drawGlyphText(canvas, if (icon == ICON_START) "ST" else "SE", cx, cy + r * 0.02f, r * 0.5f)
            }
            ICON_ROLL -> {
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
        ICON_BUTTON_A -> "A"
        ICON_BUTTON_B -> "B"
        ICON_BUTTON_X -> "X"
        else -> "Y"
    }

    fun drawIcon(canvas: Canvas, icon: String, cx: Float, cy: Float, minSide: Float, density: Float, color: Int): Boolean {
        iconPaint.color = color
        iconPaint.strokeWidth = (minSide * 0.042f).coerceIn(1.5f * density, 3.2f * density)
        iconPaint.isFakeBoldText = true
        return drawVectorIcon(canvas, icon, cx, cy, minSide, density, color)
    }

    private fun normalizeStroke(thickPx: Float, density: Float): Float {
        if (thickPx <= 0f) return 0f
        return maxOf(thickPx, density * 1.15f)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
    }

    companion object {
        internal fun combineBadgeAlpha(color: Int): Int = ((color ushr 24) * 0xCC + 127) / 255

        internal fun isStickTransparent(normal: Int, pressed: Int, background: Int): Boolean =
            (normal or pressed or background) ushr 24 == 0

        const val ICON_SCROLL_UP = "scroll_up"
        const val ICON_SCROLL_DOWN = "scroll_down"
        const val ICON_MOUSE_LEFT = "mouse_left"
        const val ICON_MOUSE_RIGHT = "mouse_right"
        const val ICON_CROSSHAIR = "crosshair"
        const val ICON_JUMP = "jump"
        const val ICON_CROUCH = "crouch"
        const val ICON_RELOAD = "reload"
        const val ICON_MENU = "menu"
        const val ICON_EDIT = "edit"
        const val ICON_ZOOM = "zoom"
        const val ICON_SHIELD = "shield"
        const val ICON_MOUSE_MIDDLE = "mouse_middle"
        const val ICON_MOUSE_WHEEL = "mouse_wheel"
        const val ICON_KEYBOARD = "keyboard"
        const val ICON_GAMEPAD = "gamepad"
        const val ICON_BUTTON_A = "button_a"
        const val ICON_BUTTON_B = "button_b"
        const val ICON_BUTTON_X = "button_x"
        const val ICON_BUTTON_Y = "button_y"
        const val ICON_PS_TRIANGLE = "ps_triangle"
        const val ICON_PS_CIRCLE = "ps_circle"
        const val ICON_PS_CROSS = "ps_cross"
        const val ICON_PS_SQUARE = "ps_square"
        const val ICON_TRIGGER_L = "trigger_l"
        const val ICON_TRIGGER_R = "trigger_r"
        const val ICON_BUMPER_L = "bumper_l"
        const val ICON_BUMPER_R = "bumper_r"
        const val ICON_ARROW_UP = "arrow_up"
        const val ICON_ARROW_DOWN = "arrow_down"
        const val ICON_ARROW_LEFT = "arrow_left"
        const val ICON_ARROW_RIGHT = "arrow_right"
        const val ICON_DPAD = "dpad"
        const val ICON_SPRINT = "sprint"
        const val ICON_INTERACT = "interact"
        const val ICON_BACKPACK = "backpack"
        const val ICON_MAP = "map"
        const val ICON_HEAL = "heal"
        const val ICON_GRENADE = "grenade"
        const val ICON_MELEE = "melee"
        const val ICON_FIRE = "fire"
        const val ICON_AIM = "aim"
        const val ICON_VOICE = "voice"
        const val ICON_CHAT = "chat"
        const val ICON_SCREENSHOT = "screenshot"
        const val ICON_HOME = "home"
        const val ICON_BACK = "back"
        const val ICON_START = "start"
        const val ICON_SELECT = "select"
        const val ICON_ROLL = "roll"

        val ALL_ICONS = listOf(
            ICON_CROSSHAIR, ICON_FIRE, ICON_AIM, ICON_JUMP, ICON_CROUCH, ICON_RELOAD,
            ICON_ROLL, ICON_SPRINT, ICON_INTERACT, ICON_BACKPACK, ICON_MAP, ICON_HEAL,
            ICON_GRENADE, ICON_MELEE, ICON_SHIELD, ICON_VOICE, ICON_CHAT, ICON_SCREENSHOT,
            ICON_MOUSE_LEFT, ICON_MOUSE_RIGHT, ICON_MOUSE_MIDDLE, ICON_MOUSE_WHEEL,
            ICON_SCROLL_UP, ICON_SCROLL_DOWN, ICON_KEYBOARD, ICON_GAMEPAD,
            ICON_BUTTON_A, ICON_BUTTON_B, ICON_BUTTON_X, ICON_BUTTON_Y,
            ICON_PS_TRIANGLE, ICON_PS_CIRCLE, ICON_PS_CROSS, ICON_PS_SQUARE,
            ICON_BUMPER_L, ICON_BUMPER_R, ICON_TRIGGER_L, ICON_TRIGGER_R,
            ICON_DPAD, ICON_ARROW_UP, ICON_ARROW_DOWN, ICON_ARROW_LEFT, ICON_ARROW_RIGHT,
            ICON_MENU, ICON_EDIT, ICON_ZOOM, ICON_HOME, ICON_BACK, ICON_START, ICON_SELECT
        )
    }
}
