package com.limelight.binding.input.advance_setting.element

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils

/**
 * Per-wheel geometry and text rendering helpers for WheelPad.
 *
 * One instance is owned by CrownWheelRenderer and holds reusable RectF, Path,
 * FontMetrics and TextPaint scratch objects internally so no scratch object is
 * allocated per draw frame. Reusable paints are supplied by the caller.
 */
internal class CrownWheelTextRenderer {
    private val outerRect = RectF()
    private val innerRect = RectF()
    private val arcRect = RectF()
    private val pointerPath = Path()
    private val fontMetrics = Paint.FontMetrics()
    private val measurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val splitLines = arrayOf("", "")

    fun buildAnnularSectorPath(
        path: Path,
        cx: Float,
        cy: Float,
        innerR: Float,
        outerR: Float,
        startDeg: Float,
        sweepDeg: Float
    ) {
        path.reset()
        outerRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        innerRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        path.arcTo(outerRect, startDeg, sweepDeg, true)
        path.arcTo(innerRect, startDeg + sweepDeg, -sweepDeg, false)
        path.close()
    }

    /**
     * Keeps the required seven-parameter call shape. To reproduce WheelPad's
     * previous rendering exactly, callers should also pass the wheel's accent
     * arc paint and pressed color through [accentArcPaint] and [pressedColor].
     * [density] is retained by contract; the original implementation used raw
     * pixel constants and never consulted density, so it stays unused here to
     * keep rendering identical.
     */
    @Suppress("UNUSED_PARAMETER")
    fun drawCenterDirectionPointer(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        innerR: Float,
        angleDeg: Float,
        pointerPaint: Paint,
        density: Float,
        accentArcPaint: Paint? = null,
        pressedColor: Int = 0
    ) {
        val arcPaint = accentArcPaint ?: Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        val arcR = Math.max(4f, innerR - 3f)
        arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
        arcPaint.strokeWidth = 3.2f
        arcPaint.color = 0xEEFFFFFF.toInt()
        arcPaint.setShadowLayer(6f, 0f, 0f, pressedColor)
        canvas.drawArc(arcRect, angleDeg - 18f, 36f, false, arcPaint)
        arcPaint.setShadowLayer(0f, 0f, 0f, 0)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        pointerPath.reset()
        pointerPath.moveTo(innerR + 2f, 0f)
        pointerPath.lineTo(innerR - 6f, -4.5f)
        pointerPath.lineTo(innerR - 6f, 4.5f)
        pointerPath.close()
        pointerPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawPath(pointerPath, pointerPaint)
        canvas.restore()
    }

    private fun computeCircleChordWidth(safeRadius: Float, blockHeight: Float): Float {
        val halfH = Math.min(safeRadius * 0.76f, blockHeight * 0.44f)
        return (2.0 * Math.sqrt(Math.max(1f, safeRadius * safeRadius - halfH * halfH).toDouble())).toFloat()
    }

    private fun computeSectorLineMaxWidth(
        tx: Float,
        lineCenterYOffset: Float,
        lineHeight: Float,
        innerR: Float,
        outerR: Float,
        startAngleDeg: Float,
        sweepAngleDeg: Float
    ): Float {
        if (sweepAngleDeg <= 0f || outerR <= innerR) return 0f
        val halfH = (lineHeight * 0.45f).coerceAtLeast(0.5f)
        val a1 = Math.toRadians(startAngleDeg.toDouble())
        val a2 = Math.toRadians((startAngleDeg + sweepAngleDeg).toDouble())
        val cos1 = Math.cos(a1).toFloat()
        val sin1 = Math.sin(a1).toFloat()
        val cos2 = Math.cos(a2).toFloat()
        val sin2 = Math.sin(a2).toFloat()

        var minW = Float.MAX_VALUE
        val topW = scanlineCenteredWidthInSector(
            tx, lineCenterYOffset - halfH, innerR, outerR, cos1, sin1, cos2, sin2)
        if (topW < minW) minW = topW
        val midW = scanlineCenteredWidthInSector(
            tx, lineCenterYOffset, innerR, outerR, cos1, sin1, cos2, sin2)
        if (midW < minW) minW = midW
        val bottomW = scanlineCenteredWidthInSector(
            tx, lineCenterYOffset + halfH, innerR, outerR, cos1, sin1, cos2, sin2)
        if (bottomW < minW) minW = bottomW
        return if (minW == Float.MAX_VALUE) 0f else minW * 0.94f
    }

    private fun scanlineCenteredWidthInSector(
        tx: Float,
        y: Float,
        innerR: Float,
        outerR: Float,
        cos1: Float,
        sin1: Float,
        cos2: Float,
        sin2: Float
    ): Float {
        val absY = Math.abs(y)
        if (absY >= outerR) return 0f

        val xOuter = Math.sqrt((outerR * outerR - y * y).toDouble()).toFloat()
        var xMin = -xOuter
        var xMax = xOuter

        val eps = 1e-5f
        // 边 1：y * cos1 - x * sin1 >= 0
        if (Math.abs(sin1) < eps) {
            if (y * cos1 < -1e-4f) return 0f
        } else if (sin1 > 0f) {
            xMax = minOf(xMax, (y * cos1) / sin1)
        } else {
            xMin = maxOf(xMin, (y * cos1) / sin1)
        }

        // 边 2：x * sin2 - y * cos2 >= 0
        if (Math.abs(sin2) < eps) {
            if (-y * cos2 < -1e-4f) return 0f
        } else if (sin2 > 0f) {
            xMin = maxOf(xMin, (y * cos2) / sin2)
        } else {
            xMax = minOf(xMax, (y * cos2) / sin2)
        }

        if (xMax <= xMin) return 0f

        if (absY < innerR) {
            val xInner = Math.sqrt((innerR * innerR - y * y).toDouble()).toFloat()
            if (tx >= 0f) {
                xMin = maxOf(xMin, xInner)
            } else {
                xMax = minOf(xMax, -xInner)
            }
        }

        if (tx < xMin || tx > xMax) return 0f
        return 2f * minOf(tx - xMin, xMax - tx)
    }

    private fun computeLineGlyphHeight(paint: Paint): Float {
        paint.getFontMetrics(fontMetrics)
        return (fontMetrics.descent - fontMetrics.ascent).coerceAtLeast(1f)
    }

    private fun computeTwoLineStep(paint: Paint): Float = computeLineGlyphHeight(paint) * 1.08f

    /** 带内边距的扫描线算不出宽度时，回退到真实可绘环带重试一次。 */
    private fun computeSectorLineMaxWidthWithFallback(
        tx: Float,
        lineCenterYOffset: Float,
        lineHeight: Float,
        segInnerR: Float,
        segOuterR: Float,
        drawInnerR: Float,
        drawOuterR: Float,
        startAngleDeg: Float,
        sweepAngleDeg: Float
    ): Float {
        val padded = computeSectorLineMaxWidth(
            tx, lineCenterYOffset, lineHeight, segInnerR, segOuterR, startAngleDeg, sweepAngleDeg)
        if (padded > 0f) return padded
        return computeSectorLineMaxWidth(
            tx, lineCenterYOffset, lineHeight, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
    }

    fun drawAdaptiveSectorText(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        tx: Float,
        ty: Float,
        segInnerR: Float,
        segOuterR: Float,
        drawInnerR: Float,
        drawOuterR: Float,
        startAngleDeg: Float,
        sweepAngleDeg: Float,
        targetSize: Float,
        maxHeight: Float,
        paintText: Paint
    ) {
        if (text.isEmpty() || drawOuterR <= drawInnerR) return

        val bandThickness = (segOuterR - segInnerR).coerceAtLeast(0.5f)
        val minSize = minOf(targetSize, maxOf(2f, minOf(20f, bandThickness * 0.75f)))

        var size1 = minOf(targetSize, maxHeight)
        paintText.textSize = size1
        var glyphH1 = computeLineGlyphHeight(paintText)
        var maxW1 = computeSectorLineMaxWidthWithFallback(
            tx, ty, glyphH1, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
        var measured1 = paintText.measureText(text)

        if (measured1 > maxW1) {
            if (maxW1 > 1f) {
                size1 = maxOf(minSize, size1 * ((maxW1 * 0.94f) / measured1))
                paintText.textSize = size1
                glyphH1 = computeLineGlyphHeight(paintText)
                maxW1 = computeSectorLineMaxWidthWithFallback(
                    tx, ty, glyphH1, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
                measured1 = paintText.measureText(text)
                if (measured1 > maxW1 && size1 > minSize && maxW1 > 1f) {
                    size1 = maxOf(minSize, size1 * ((maxW1 * 0.94f) / measured1))
                    paintText.textSize = size1
                    glyphH1 = computeLineGlyphHeight(paintText)
                    maxW1 = computeSectorLineMaxWidthWithFallback(
                        tx, ty, glyphH1, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
                    measured1 = paintText.measureText(text)
                }
            } else {
                size1 = minSize
                paintText.textSize = size1
                glyphH1 = computeLineGlyphHeight(paintText)
                maxW1 = computeSectorLineMaxWidthWithFallback(
                    tx, ty, glyphH1, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
                measured1 = paintText.measureText(text)
            }
        }

        val drawX = cx + tx
        val drawY = cy + ty
        val canTryTwoLines = text.length >= 4 && maxHeight >= minSize * 2.4f
        val preferOneLine = measured1 <= maxW1 && size1 >= targetSize * 0.65f
        if (!canTryTwoLines || preferOneLine) {
            val finalOne = ellipsizeWithFallback(text, paintText, maxW1)
            drawSingleLineCentered(canvas, finalOne, drawX, drawY, paintText)
            return
        }

        val lines = splitBalancedTwoLines(text)
        if (lines[1].isEmpty()) {
            val finalOne = ellipsizeWithFallback(text, paintText, maxW1)
            drawSingleLineCentered(canvas, finalOne, drawX, drawY, paintText)
            return
        }

        var size2 = minOf(targetSize * 0.85f, maxHeight / 2.45f)
        paintText.textSize = size2
        var glyphH2 = computeLineGlyphHeight(paintText)
        var step2 = computeTwoLineStep(paintText)
        var wLine1 = computeSectorLineMaxWidthWithFallback(
            tx, ty - step2 / 2f, glyphH2, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
        var wLine2 = computeSectorLineMaxWidthWithFallback(
            tx, ty + step2 / 2f, glyphH2, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
        var maxW2 = minOf(wLine1, wLine2)
        var maxLineW2 = maxOf(paintText.measureText(lines[0]), paintText.measureText(lines[1]))

        if (maxLineW2 > maxW2) {
            if (maxW2 > 1f) {
                size2 = maxOf(minSize, size2 * ((maxW2 * 0.94f) / maxLineW2))
                paintText.textSize = size2
                glyphH2 = computeLineGlyphHeight(paintText)
                step2 = computeTwoLineStep(paintText)
                wLine1 = computeSectorLineMaxWidthWithFallback(
                    tx, ty - step2 / 2f, glyphH2, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
                wLine2 = computeSectorLineMaxWidthWithFallback(
                    tx, ty + step2 / 2f, glyphH2, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
                maxW2 = minOf(wLine1, wLine2)
                maxLineW2 = maxOf(paintText.measureText(lines[0]), paintText.measureText(lines[1]))
                if (maxLineW2 > maxW2 && size2 > minSize && maxW2 > 1f) {
                    size2 = maxOf(minSize, size2 * ((maxW2 * 0.94f) / maxLineW2))
                    paintText.textSize = size2
                    glyphH2 = computeLineGlyphHeight(paintText)
                    step2 = computeTwoLineStep(paintText)
                    wLine1 = computeSectorLineMaxWidthWithFallback(
                        tx, ty - step2 / 2f, glyphH2, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
                    wLine2 = computeSectorLineMaxWidthWithFallback(
                        tx, ty + step2 / 2f, glyphH2, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
                }
            } else {
                size2 = minSize
                paintText.textSize = size2
                glyphH2 = computeLineGlyphHeight(paintText)
                step2 = computeTwoLineStep(paintText)
                wLine1 = computeSectorLineMaxWidthWithFallback(
                    tx, ty - step2 / 2f, glyphH2, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
                wLine2 = computeSectorLineMaxWidthWithFallback(
                    tx, ty + step2 / 2f, glyphH2, segInnerR, segOuterR, drawInnerR, drawOuterR, startAngleDeg, sweepAngleDeg)
            }
        }

        if (size2 > size1 * 1.15f || measured1 > maxW1) {
            val l1 = ellipsizeWithFallback(lines[0], paintText, wLine1)
            val l2 = ellipsizeWithFallback(lines[1], paintText, wLine2)
            drawTwoLinesCentered(canvas, l1, l2, drawX, drawY, step2, paintText)
        } else {
            paintText.textSize = size1
            val finalOne = ellipsizeWithFallback(text, paintText, maxW1)
            drawSingleLineCentered(canvas, finalOne, drawX, drawY, paintText)
        }
    }

    fun drawFittedCenterText(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        discRadius: Float,
        targetSize: Float,
        paint: Paint
    ) {
        if (text.isEmpty() || discRadius <= 4f) return

        val safeRadius = discRadius * 0.86f
        val maxHeight = safeRadius * 1.50f
        val minSize = minOf(targetSize, maxOf(12f, minOf(18f, discRadius * 0.16f)))

        var size1 = minOf(targetSize, maxHeight)
        paint.textSize = size1
        var glyphH1 = computeLineGlyphHeight(paint)
        var maxW1 = computeCircleChordWidth(safeRadius, glyphH1)
        var measured1 = paint.measureText(text)

        if (measured1 > maxW1 && maxW1 > 4f) {
            size1 = maxOf(minSize, size1 * ((maxW1 * 0.94f) / measured1))
            paint.textSize = size1
            glyphH1 = computeLineGlyphHeight(paint)
            maxW1 = computeCircleChordWidth(safeRadius, glyphH1)
            measured1 = paint.measureText(text)
            if (measured1 > maxW1 && size1 > minSize) {
                size1 = maxOf(minSize, size1 * ((maxW1 * 0.94f) / measured1))
                paint.textSize = size1
                glyphH1 = computeLineGlyphHeight(paint)
                maxW1 = computeCircleChordWidth(safeRadius, glyphH1)
                measured1 = paint.measureText(text)
            }
        }

        val canTryTwoLines = text.length >= 4 && maxHeight >= minSize * 2.4f
        val preferOneLine = measured1 <= maxW1 && size1 >= targetSize * 0.65f
        if (!canTryTwoLines || preferOneLine) {
            val finalOne = ellipsizeWithFallback(text, paint, maxW1)
            drawSingleLineCentered(canvas, finalOne, cx, cy, paint)
            return
        }

        val lines = splitBalancedTwoLines(text)
        if (lines[1].isEmpty()) {
            val finalOne = ellipsizeWithFallback(text, paint, maxW1)
            drawSingleLineCentered(canvas, finalOne, cx, cy, paint)
            return
        }

        var size2 = minOf(targetSize * 0.85f, maxHeight / 2.45f)
        paint.textSize = size2
        var glyphH2 = computeLineGlyphHeight(paint)
        var step2 = computeTwoLineStep(paint)
        // 两行文本总高度 = 行距 + 单行字形高
        var maxW2 = computeCircleChordWidth(safeRadius, step2 + glyphH2)
        var maxLineW2 = maxOf(paint.measureText(lines[0]), paint.measureText(lines[1]))

        if (maxLineW2 > maxW2 && maxW2 > 4f) {
            size2 = maxOf(minSize, size2 * ((maxW2 * 0.94f) / maxLineW2))
            paint.textSize = size2
            glyphH2 = computeLineGlyphHeight(paint)
            step2 = computeTwoLineStep(paint)
            maxW2 = computeCircleChordWidth(safeRadius, step2 + glyphH2)
            maxLineW2 = maxOf(paint.measureText(lines[0]), paint.measureText(lines[1]))
            if (maxLineW2 > maxW2 && size2 > minSize) {
                size2 = maxOf(minSize, size2 * ((maxW2 * 0.94f) / maxLineW2))
                paint.textSize = size2
                glyphH2 = computeLineGlyphHeight(paint)
                step2 = computeTwoLineStep(paint)
                maxW2 = computeCircleChordWidth(safeRadius, step2 + glyphH2)
            }
        }

        if (size2 > size1 * 1.15f || measured1 > maxW1) {
            val l1 = ellipsizeWithFallback(lines[0], paint, maxW2)
            val l2 = ellipsizeWithFallback(lines[1], paint, maxW2)
            drawTwoLinesCentered(canvas, l1, l2, cx, cy, step2, paint)
        } else {
            paint.textSize = size1
            val finalOne = ellipsizeWithFallback(text, paint, maxW1)
            drawSingleLineCentered(canvas, finalOne, cx, cy, paint)
        }
    }

    private fun splitBalancedTwoLines(text: String): Array<String> {
        val len = text.length
        val mid = len / 2
        var bestSplit = -1
        var bestDist = Int.MAX_VALUE

        val minIdx = Math.max(1, len / 4)
        val maxIdx = Math.min(len - 1, len * 3 / 4)
        for (i in minIdx..maxIdx) {
            val prev = text[i - 1]
            val cur = text[i]
            val breakAfter = prev == ' ' || prev == ']' || prev == '+' || prev == '-' ||
                prev == '|' || prev == '/'
            val breakBefore = cur == ' ' || cur == '['
            if (breakAfter || breakBefore) {
                val dist = Math.abs(i - mid)
                if (dist < bestDist) {
                    bestDist = dist
                    bestSplit = i
                }
            }
        }

        if (bestSplit == -1) {
            bestSplit = mid
        }
        if (bestSplit > 0 && bestSplit < len && Character.isLowSurrogate(text[bestSplit])) {
            bestSplit++
        }
        if (bestSplit <= 0 || bestSplit >= len) {
            splitLines[0] = text
            splitLines[1] = ""
            return splitLines
        }

        val l1 = text.substring(0, bestSplit).trim()
        val l2 = text.substring(bestSplit).trim()
        if (l1.isEmpty() || l2.isEmpty()) {
            splitLines[0] = text
            splitLines[1] = ""
            return splitLines
        }
        splitLines[0] = l1
        splitLines[1] = l2
        return splitLines
    }

    private fun ellipsizeWithFallback(text: String, paint: Paint, maxWidth: Float): String {
        if (text.isEmpty() || maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text

        measurePaint.set(paint)
        val result = TextUtils.ellipsize(text, measurePaint, maxWidth, TextUtils.TruncateAt.END).toString()
        if (result.isEmpty()) {
            // 按完整码点截取，避免把 Emoji 的代理对劈成半个乱码
            val firstCharCount = Character.charCount(text.codePointAt(0))
            val firstGlyph = text.substring(0, firstCharCount)
            val singleW = paint.measureText(firstGlyph)
            if (singleW > maxWidth && singleW > 0f) {
                // 两行共用 Paint，以上一行处理后的实际字号为上限，禁止兜底反向放大。
                val currentSize = paint.textSize
                paint.textSize = minOf(currentSize, maxOf(6f, currentSize * ((maxWidth * 0.92f) / singleW)))
            }
            return if (paint.measureText(firstGlyph) <= maxWidth) firstGlyph else ""
        }
        return result
    }

    private fun drawSingleLineCentered(canvas: Canvas, text: String, cx: Float, cy: Float, paint: Paint) {
        paint.getFontMetrics(fontMetrics)
        val baselineY = cy - (fontMetrics.ascent + fontMetrics.descent) / 2.0f
        canvas.drawText(text, cx, baselineY, paint)
    }

    private fun drawTwoLinesCentered(
        canvas: Canvas,
        l1: String,
        l2: String,
        cx: Float,
        cy: Float,
        lineStep: Float,
        paint: Paint
    ) {
        paint.getFontMetrics(fontMetrics)
        val baseCenter = cy - (fontMetrics.ascent + fontMetrics.descent) / 2.0f
        canvas.drawText(l1, cx, baseCenter - lineStep / 2.0f, paint)
        canvas.drawText(l2, cx, baseCenter + lineStep / 2.0f, paint)
    }
}
