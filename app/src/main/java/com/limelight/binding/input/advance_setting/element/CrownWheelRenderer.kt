package com.limelight.binding.input.advance_setting.element

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import com.limelight.R

/**
 * Appearance state shared by WheelPad and its renderer.
 *
 * Owns colors, stroke thickness, the three font-size percentages and the
 * reusable center text paint so both sides read and write one instance.
 */
internal class CrownWheelAppearance {
    var normalColor: Int = 0
    var pressedColor: Int = 0
    var backgroundColor: Int = 0
    var thick: Int = 0
    var normalTextColor: Int = 0
    var pressedTextColor: Int = 0
    var centerTextColor: Int = 0
    var textSizePercent: Int = 0
    var centerTextSizePercent: Int = 0
    var triggerTextSizePercent: Int = 0
    val paintCenterText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 60f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
}

/**
 * Per-instance renderer for [WheelPad]'s full wheel.
 *
 * Owns the wheel paints, gradient cache, animation progress state and one
 * per-instance [CrownWheelTextRenderer]. Nothing is shared globally, and no
 * state snapshot or scratch object is allocated per draw frame. All drawing
 * math, paint mutation order, animation timing and cache keys match the
 * original WheelPad code.
 */
internal class CrownWheelRenderer(
    private val displayNameForValue: (String?) -> String
) {
    private companion object {
        private const val GLASS_SEGMENT_GAP_DEG = 1.6f
    }

    val appearance = CrownWheelAppearance()
    private val textRenderer = CrownWheelTextRenderer()

    private val paintBackground = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 30f
        textAlign = Paint.Align.CENTER
    }
    private val paintGlassFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val paintGlassStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val paintAccentArc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val paintPointer = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val tempOuterRect = RectF()
    private val segmentPath = Path()

    // Gradient shader cache to avoid frequent GC.
    private var cachedNormalShader: Shader? = null
    private var cachedPressedShader: Shader? = null
    private var lastShaderCx = 0f
    private var lastShaderCy = 0f
    private var lastShaderInnerR = 0f
    private var lastShaderOuterR = 0f
    private var lastShaderBgColor = 0
    private var lastShaderPressedColor = 0

    // Animation transition state.
    private var popupAnimProgress = 1.0f
    private var segPopProgress = FloatArray(16)
    private var lastAnimTimestamp = 0L

    fun ensureSegmentCapacity(count: Int) {
        if (segPopProgress.size < count) {
            segPopProgress = segPopProgress.copyOf(Math.max(count, segPopProgress.size * 2))
        }
    }

    /** Resets the popup expansion animation and frame timing on activation. */
    fun onPopupActivated() {
        popupAnimProgress = 0.0f
        // Reset the timestamp or the first frame dt reaches the clamp and the
        // popup animation finishes in a single frame.
        lastAnimTimestamp = 0L
    }

    fun drawFittedCenterText(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        discRadius: Float,
        targetSize: Float
    ) {
        textRenderer.drawFittedCenterText(
            canvas, text, cx, cy, discRadius, targetSize, appearance.paintCenterText
        )
    }

    /**
     * Draws the full wheel and returns whether the next animation frame should
     * be scheduled by the owning view.
     */
    fun drawFullWheel(
        canvas: Canvas,
        view: View,
        mode: ElementController.Mode,
        isEditPreview: Boolean,
        diameter: Int,
        innerRadiusPercent: Int,
        isPopupMode: Boolean,
        alignSegmentEdge: Boolean,
        segmentCount: Int,
        segmentValues: List<String>,
        segmentNames: List<String>,
        activeIndex: Int,
        lastPointerAngleDeg: Float,
        isWheelActive: Boolean
    ): Boolean {
        val centerX = view.width / 2.0f
        val centerY = view.height / 2.0f
        val density = view.resources.displayMetrics.density

        // Wheel size always derives from diameter (decoupled from view trigger size).
        val wheelRadius = diameter / 2.0f
        val popOutMax = Math.min(12f, wheelRadius * 0.055f)
        val fillOuterRadius = Math.max(0f, wheelRadius - popOutMax - appearance.thick)
        val fillInnerRadius = fillOuterRadius * (innerRadiusPercent / 100.0f)

        // Smooth transition animation.
        val now = SystemClock.uptimeMillis()
        val dt = if (lastAnimTimestamp == 0L) 16f
                 else Math.min(32f, Math.max(1f, (now - lastAnimTimestamp).toFloat()))
        lastAnimTimestamp = now
        val step = Math.min(1f, dt * 0.022f)

        var needNextFrame = false
        val targetPopup = if (isEditPreview || !isPopupMode || isWheelActive) 1f else 0f
        if (isEditPreview) {
            popupAnimProgress = 1f
        } else if (Math.abs(targetPopup - popupAnimProgress) > 0.01f) {
            popupAnimProgress += (targetPopup - popupAnimProgress) * Math.min(1f, step * 1.4f)
            needNextFrame = true
        } else {
            popupAnimProgress = targetPopup
        }

        for (i in 0 until segmentCount) {
            val targetPop = if (i == activeIndex) 1f else 0f
            if (Math.abs(targetPop - segPopProgress[i]) > 0.01f) {
                segPopProgress[i] += (targetPop - segPopProgress[i]) * Math.min(1f, step * 1.6f)
                needNextFrame = true
            } else {
                segPopProgress[i] = targetPop
            }
        }

        val maxOuterForShader = fillOuterRadius + popOutMax
        if (cachedNormalShader == null || cachedPressedShader == null ||
            lastShaderCx != centerX || lastShaderCy != centerY ||
            lastShaderInnerR != fillInnerRadius || lastShaderOuterR != maxOuterForShader ||
            lastShaderBgColor != appearance.backgroundColor ||
            lastShaderPressedColor != appearance.pressedColor) {

            val bgA = Color.alpha(appearance.backgroundColor)
            val bgInner = Color.argb(Math.round(bgA * 0.55f),
                Color.red(appearance.backgroundColor), Color.green(appearance.backgroundColor),
                Color.blue(appearance.backgroundColor))
            val bgOuter = Color.argb(Math.round(bgA * 0.88f),
                Color.red(appearance.backgroundColor), Color.green(appearance.backgroundColor),
                Color.blue(appearance.backgroundColor))
            cachedNormalShader = RadialGradient(centerX, centerY, Math.max(1f, maxOuterForShader),
                intArrayOf(bgInner, bgOuter),
                floatArrayOf(Math.min(0.95f, fillInnerRadius / Math.max(1f, maxOuterForShader)), 1f),
                Shader.TileMode.CLAMP)

            val prA = Color.alpha(appearance.pressedColor)
            val prInner = Color.argb(Math.round(prA * 0.28f),
                Color.red(appearance.pressedColor), Color.green(appearance.pressedColor),
                Color.blue(appearance.pressedColor))
            val prOuter = Color.argb(Math.round(prA * 0.68f),
                Color.red(appearance.pressedColor), Color.green(appearance.pressedColor),
                Color.blue(appearance.pressedColor))
            cachedPressedShader = RadialGradient(centerX, centerY, Math.max(1f, maxOuterForShader),
                intArrayOf(prInner, prOuter),
                floatArrayOf(Math.min(0.95f, fillInnerRadius / Math.max(1f, maxOuterForShader)), 1f),
                Shader.TileMode.CLAMP)

            lastShaderCx = centerX
            lastShaderCy = centerY
            lastShaderInnerR = fillInnerRadius
            lastShaderOuterR = maxOuterForShader
            lastShaderBgColor = appearance.backgroundColor
            lastShaderPressedColor = appearance.pressedColor
        }

        canvas.save()
        val scale = 0.86f + 0.14f * popupAnimProgress
        canvas.scale(scale, scale, centerX, centerY)

        val sweepAngle = WheelPadGeometry.sweepAngleDegrees(segmentCount)
        val halfGap = GLASS_SEGMENT_GAP_DEG / 2.0f
        val drawSweep = Math.max(1f, sweepAngle - halfGap * 2f)
        val glassStroke = Math.max(1.2f, appearance.thick * 0.35f)

        // 1. Frosted glass annular sectors.
        for (i in 0 until segmentCount) {
            val pop = segPopProgress[i]
            val isAct = i == activeIndex
            val startAngle = WheelPadGeometry.segmentStartAngleDegrees(i, segmentCount, alignSegmentEdge) + halfGap
            val segInnerR = fillInnerRadius + 1.5f
            val segOuterR = fillOuterRadius + pop * (popOutMax * 0.65f)

            textRenderer.buildAnnularSectorPath(
                segmentPath, centerX, centerY, segInnerR, segOuterR, startAngle, drawSweep
            )

            paintGlassFill.shader = if (isAct) cachedPressedShader else cachedNormalShader
            canvas.drawPath(segmentPath, paintGlassFill)
            paintGlassFill.shader = null

            paintGlassStroke.strokeWidth = if (isAct) Math.max(1.8f, glassStroke * 1.4f) else glassStroke
            paintGlassStroke.color = if (isAct) scaleAlpha(appearance.pressedColor, 215)
            else scaleAlpha(appearance.normalColor, 130)
            canvas.drawPath(segmentPath, paintGlassStroke)

            if (pop > 0.05f) {
                val accentR = segOuterR + 2.5f
                tempOuterRect.set(centerX - accentR, centerY - accentR, centerX + accentR, centerY + accentR)
                val padDeg = Math.min(4f, drawSweep * 0.12f)
                paintAccentArc.strokeWidth = Math.max(2.5f, appearance.thick * 0.65f)
                paintAccentArc.color = Color.argb(Math.round(230 * pop), 255, 255, 255)
                paintAccentArc.setShadowLayer(8f * pop, 0f, 0f, appearance.pressedColor)
                canvas.drawArc(tempOuterRect, startAngle + padDeg,
                    Math.max(1f, drawSweep - padDeg * 2f), false, paintAccentArc)
                paintAccentArc.setShadowLayer(0f, 0f, 0f, 0)
            }
        }

        // 2. Translucent center disc.
        val innerDiscR = Math.max(0f, fillInnerRadius - 1.5f)
        paintBackground.setColor(0x5A0B0F17)
        canvas.drawCircle(centerX, centerY, innerDiscR, paintBackground)

        paintGlassStroke.strokeWidth = Math.max(1.2f, glassStroke)
        paintGlassStroke.color = if (activeIndex != -1) scaleAlpha(appearance.pressedColor, 190)
        else scaleAlpha(appearance.normalColor, 130)
        canvas.drawCircle(centerX, centerY, innerDiscR, paintGlassStroke)

        // 3. Center direction pointer.
        if (activeIndex != -1 && innerDiscR > 14f) {
            textRenderer.drawCenterDirectionPointer(
                canvas, centerX, centerY, innerDiscR, lastPointerAngleDeg, paintPointer, density,
                paintAccentArc, appearance.pressedColor
            )
        }

        // 4. Segment text (1-2 line adaptive layout fitted to radial space).
        val ringThickness = fillOuterRadius - fillInnerRadius
        val baseSegmentTextSize = ringThickness * (appearance.textSizePercent / 100.0f)
        paintText.setShadowLayer(3f, 0f, 1.5f, 0xAA000000.toInt())

        for (i in 0 until segmentCount) {
            if (i >= segmentValues.size) continue
            val pop = segPopProgress[i]
            val startAngle = WheelPadGeometry.segmentStartAngleDegrees(i, segmentCount, alignSegmentEdge) + halfGap
            val textAngle = WheelPadGeometry.segmentStartAngleDegrees(i, segmentCount, alignSegmentEdge) + sweepAngle / 2.0f

            val displayName = if (i < segmentNames.size && segmentNames[i].isNotEmpty()) {
                segmentNames[i]
            } else {
                displayNameForValue(segmentValues[i])
            }

            paintText.color = if (i == activeIndex) appearance.pressedTextColor else appearance.normalTextColor
            paintText.isFakeBoldText = (i == activeIndex)

            val drawInnerR = fillInnerRadius + 1.5f
            val drawOuterR = (fillOuterRadius + pop * (popOutMax * 0.65f)).coerceAtLeast(drawInnerR + 1f)
            // Padding scales with drawable band thickness so thin rings still fit.
            val radialInset = minOf(2.5f, (drawOuterR - drawInnerR) * 0.12f)
            val segInnerR = drawInnerR + radialInset
            val segOuterR = (drawOuterR - radialInset).coerceAtLeast(segInnerR + 0.5f)
            // Place on the ring centerline for symmetric inner/outer spacing.
            val textRadius = fillInnerRadius + ringThickness * 0.50f + pop * (popOutMax * 0.35f)
            val targetSize = baseSegmentTextSize + pop * 2.0f
            val maxHeight = ((segOuterR - segInnerR) * 0.90f).coerceAtLeast(2f)

            val textRad = Math.toRadians(textAngle.toDouble())
            val tx = (textRadius * Math.cos(textRad)).toFloat()
            val ty = (textRadius * Math.sin(textRad)).toFloat()

            textRenderer.drawAdaptiveSectorText(
                canvas, displayName, centerX, centerY, tx, ty,
                segInnerR, segOuterR, drawInnerR, drawOuterR,
                startAngle, drawSweep, targetSize, maxHeight, paintText
            )
        }

        // 5. Center preview text.
        val showCenterTextInNormalMode = isPopupMode && activeIndex != -1 &&
            mode === ElementController.Mode.Normal
        if (showCenterTextInNormalMode || isEditPreview) {
            val displayName: String
            if (showCenterTextInNormalMode && activeIndex < segmentValues.size) {
                if (activeIndex < segmentNames.size && segmentNames[activeIndex].isNotEmpty()) {
                    displayName = segmentNames[activeIndex]
                } else {
                    displayName = displayNameForValue(segmentValues[activeIndex])
                }
            } else {
                displayName = view.context.getString(R.string.crown_preview)
            }

            appearance.paintCenterText.setColor(appearance.centerTextColor)
            val centerTextSize = fillInnerRadius * 2f * (appearance.centerTextSizePercent / 100.0f)
            appearance.paintCenterText.setShadowLayer(Math.max(2f, centerTextSize * 0.06f), 0f,
                Math.max(1f, centerTextSize * 0.04f), 0x99000000.toInt())
            textRenderer.drawFittedCenterText(
                canvas, displayName, centerX, centerY, innerDiscR, centerTextSize,
                appearance.paintCenterText
            )
        }

        canvas.restore()

        return needNextFrame
    }

    /** Scales the glass stroke alpha with the selected color alpha. */
    private fun scaleAlpha(color: Int, targetOpaqueAlpha: Int): Int {
        val scaled = (Color.alpha(color) * targetOpaqueAlpha) / 255
        return Color.argb(scaled.coerceIn(0, 255),
            Color.red(color), Color.green(color), Color.blue(color))
    }
}
