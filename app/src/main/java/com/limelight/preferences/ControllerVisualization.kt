package com.limelight.preferences

import android.content.res.Configuration
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limelight.R
import com.limelight.gamemenu.GameMenuCardShape
import com.limelight.gamemenu.GameMenuDimens
import com.limelight.nvstream.input.ControllerPacket
import com.limelight.ui.gamepadFocusOutline
import com.limelight.utils.appAccentColor
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 「可视化」标签页的手柄映射示意图：HUD 网格与取景框内绘制线稿手柄，
 * 待机控件为细描边，按下/偏移时点亮主题强调色，并附带摇杆与扳机数值读数。
 */
@Composable
internal fun GamepadSilhouetteVisualization(
    state: ShortcutSimulatorUiState,
    testPhase: ShortcutTestPhase
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val accent = appAccentColor()
    val panelBackground = colorResource(R.color.game_menu_dialog_background)
    val cardBackground = colorResource(R.color.game_menu_card_background)
    val outlineColor = colorResource(R.color.controller_diag_outline)
    val controlSurface = colorResource(R.color.controller_diag_control_surface)
    val secondaryText = colorResource(R.color.game_menu_text_secondary)
    val primaryText = colorResource(R.color.game_menu_text_primary)
    val darkOnAccent = Color(0xFF14151B)
    val accentLuminance = accent.luminance()
    val onAccent = if (
        (accentLuminance + 0.05f) / (darkOnAccent.luminance() + 0.05f) >=
        1.05f / (accentLuminance + 0.05f)
    ) darkOnAccent else Color.White
    val shape = if (isLandscape) RectangleShape else GameMenuCardShape
    val visualizationModifier = if (isLandscape) {
        Modifier
            .fillMaxWidth()
            .height((configuration.screenHeightDp.dp - 120.dp).coerceIn(180.dp, 360.dp))
    } else {
        Modifier
            .fillMaxWidth()
            .aspectRatio(1.5f)
    }
    val live = testPhase == ShortcutTestPhase.ACTIVE
    val hudTitle = stringResource(R.string.controller_diag_visual_hud_title)
    val statusIdle = stringResource(R.string.controller_diag_visual_status_idle)
    val statusLinking = stringResource(R.string.controller_diag_visual_status_linking)
    val statusLive = stringResource(R.string.controller_diag_visual_status_live)
    val statusReleasing = stringResource(R.string.controller_diag_visual_status_releasing)
    val pathSystem = stringResource(R.string.controller_diag_visual_path_system)
    val pathUsb = stringResource(R.string.controller_diag_visual_path_usb)
    val pathToken = when (state.inputPath) {
        ControllerDiagnostics.InputPath.SYSTEM -> pathSystem
        ControllerDiagnostics.InputPath.USB_TAKEOVER -> pathUsb
        else -> null
    }
    val statusLiveFormatted = stringResource(R.string.controller_diag_visual_status_live_path, pathToken.orEmpty())
    val statusLiveText = if (pathToken != null) statusLiveFormatted else statusLive
    val livePulse by rememberInfiniteTransition(label = "controllerLivePulse").animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(850), RepeatMode.Reverse),
        label = "controllerLivePulseAlpha"
    )

    Surface(
        color = panelBackground,
        shape = shape,
        border = BorderStroke(GameMenuDimens.surfaceStroke, outlineColor.copy(alpha = 0.38f)),
        modifier = visualizationModifier
            .gamepadFocusOutline(shape)
            .focusable()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                fun drawHudText(
                    text: String,
                    anchor: Offset,
                    color: Color,
                    sizePx: Float,
                    mono: Boolean = true,
                    bold: Boolean = true,
                    align: android.graphics.Paint.Align = android.graphics.Paint.Align.LEFT,
                    letterSpacingEm: Float = 0f
                ): Float {
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        this.color = color.toArgb()
                        textSize = sizePx
                        setTextAlign(align)
                        typeface = android.graphics.Typeface.create(
                            if (mono) android.graphics.Typeface.MONOSPACE else android.graphics.Typeface.DEFAULT,
                            if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                        )
                        this.letterSpacing = letterSpacingEm
                    }
                    val baseline = anchor.y - (paint.ascent() + paint.descent()) / 2f
                    drawContext.canvas.nativeCanvas.drawText(text, anchor.x, baseline, paint)
                    return paint.measureText(text)
                }

                val hairline = 1.dp.toPx()
                val inset = 10.dp.toPx()
                val headerCenterY = 18.dp.toPx()
                val gridStep = 26.dp.toPx()
                val gridColor = outlineColor.copy(alpha = 0.055f)

                // HUD grid
                var gridX = gridStep
                while (gridX < size.width) {
                    drawLine(gridColor, Offset(gridX, 0f), Offset(gridX, size.height), hairline)
                    gridX += gridStep
                }
                var gridY = gridStep
                while (gridY < size.height) {
                    drawLine(gridColor, Offset(0f, gridY), Offset(size.width, gridY), hairline)
                    gridY += gridStep
                }

                val headerBottom = 30.dp.toPx()
                val horizontalPadding = 6.dp.toPx()
                val availableWidth = size.width - horizontalPadding * 2f
                val availableHeight = size.height - headerBottom - 4.dp.toPx()
                val scale = minOf(availableWidth / 1000f, availableHeight / 590f)
                val originX = (size.width - 1000f * scale) / 2f
                val originY = headerBottom + (availableHeight - 590f * scale) / 2f
                fun px(x: Float) = originX + x * scale
                fun py(y: Float) = originY + y * scale
                fun point(x: Float, y: Float) = Offset(px(x), py(y))
                fun scaledSize(width: Float, height: Float) = Size(width * scale, height * scale)

                fun drawDesignText(
                    text: String,
                    anchor: Offset,
                    color: Color,
                    designSize: Float,
                    mono: Boolean = false,
                    align: android.graphics.Paint.Align = android.graphics.Paint.Align.CENTER
                ) = drawHudText(text, anchor, color, designSize * scale, mono = mono, align = align)

                val idleStroke = outlineColor.copy(alpha = 0.45f)
                val idleLabel = secondaryText.copy(alpha = 0.92f)
                val dimLabel = secondaryText.copy(alpha = 0.72f)

                // --- Controller silhouette ---
                val bodyPath = Path().apply {
                    moveTo(px(500f), py(124f))
                    cubicTo(px(430f), py(108f), px(340f), py(108f), px(276f), py(134f))
                    cubicTo(px(214f), py(158f), px(184f), py(228f), px(158f), py(308f))
                    cubicTo(px(130f), py(396f), px(112f), py(494f), px(152f), py(544f))
                    cubicTo(px(192f), py(588f), px(252f), py(548f), px(296f), py(478f))
                    cubicTo(px(338f), py(414f), px(416f), py(442f), px(500f), py(442f))
                    cubicTo(px(584f), py(442f), px(662f), py(414f), px(704f), py(478f))
                    cubicTo(px(748f), py(548f), px(808f), py(588f), px(848f), py(544f))
                    cubicTo(px(888f), py(494f), px(870f), py(396f), px(842f), py(308f))
                    cubicTo(px(816f), py(228f), px(786f), py(158f), px(724f), py(134f))
                    cubicTo(px(660f), py(108f), px(570f), py(108f), px(500f), py(124f))
                    close()
                }
                drawPath(bodyPath, cardBackground)
                drawPath(bodyPath, controlSurface.copy(alpha = 0.42f))
                drawPath(
                    bodyPath,
                    Brush.verticalGradient(
                        colors = listOf(outlineColor.copy(alpha = 0.10f), Color.Transparent),
                        startY = py(110f),
                        endY = py(340f)
                    )
                )
                drawPath(
                    bodyPath,
                    outlineColor.copy(alpha = 0.50f),
                    style = Stroke(width = 2.2f * scale, join = StrokeJoin.Round)
                )
                drawLine(
                    outlineColor.copy(alpha = 0.10f),
                    point(500f, 136f),
                    point(500f, 430f),
                    strokeWidth = 1.2f * scale,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * scale, 6f * scale))
                )
                drawRoundRect(
                    if (live) accent.copy(alpha = livePulse) else outlineColor.copy(alpha = 0.4f),
                    point(478f, 116f),
                    scaledSize(44f, 5f),
                    CornerRadius(2.5f * scale, 2.5f * scale)
                )

                fun drawGlowRoundRect(topLeft: Offset, rectSize: Size, corner: CornerRadius) {
                    drawRoundRect(accent.copy(alpha = 0.08f), topLeft, rectSize, corner, style = Stroke(width = 14f * scale))
                    drawRoundRect(accent.copy(alpha = 0.20f), topLeft, rectSize, corner, style = Stroke(width = 6f * scale))
                }

                // Shared keycap renderer; triggers overwrite the fill with a tinted analog style.
                fun drawKeyBox(
                    x: Float,
                    y: Float,
                    width: Float,
                    height: Float,
                    cornerRadius: Float,
                    active: Boolean,
                    solidActive: Boolean = true,
                    glow: Boolean = true,
                    idleFillAlpha: Float = 1f,
                    idleBorder: Color = idleStroke,
                    idleBorderWidth: Float = 1.6f,
                    dashedIdle: Boolean = false
                ) {
                    val topLeft = point(x, y)
                    val rectSize = scaledSize(width, height)
                    val corner = CornerRadius(cornerRadius * scale, cornerRadius * scale)
                    if (active) {
                        if (glow) drawGlowRoundRect(topLeft, rectSize, corner)
                        if (solidActive) {
                            drawRoundRect(accent, topLeft, rectSize, corner)
                        } else {
                            drawRoundRect(accent.copy(alpha = 0.16f), topLeft, rectSize, corner)
                            drawRoundRect(accent, topLeft, rectSize, corner, style = Stroke(width = 2f * scale))
                        }
                    } else {
                        drawRoundRect(controlSurface.copy(alpha = idleFillAlpha), topLeft, rectSize, corner)
                        drawRoundRect(
                            idleBorder,
                            topLeft,
                            rectSize,
                            corner,
                            style = Stroke(
                                width = idleBorderWidth * scale,
                                pathEffect = if (dashedIdle) {
                                    PathEffect.dashPathEffect(floatArrayOf(5f * scale, 4f * scale))
                                } else null
                            )
                        )
                    }
                }

                // --- Triggers (analog) ---
                fun drawTrigger(
                    x: Float,
                    y: Float,
                    width: Float,
                    height: Float,
                    label: String,
                    value: Float,
                    readoutOnLeft: Boolean
                ) {
                    val clamped = value.coerceIn(0f, 1f)
                    val active = clamped > ANALOG_ACTIVE_THRESHOLD
                    drawKeyBox(x, y, width, height, cornerRadius = 14f, active = active, solidActive = false)
                    drawDesignText(
                        label,
                        point(x + width / 2f, y + 19f),
                        if (active) primaryText else idleLabel,
                        21f
                    )
                    val trackX = x + 16f
                    val trackY = y + height - 14f
                    val trackWidth = width - 32f
                    val trackHeight = 5f
                    val trackCorner = CornerRadius(2.5f * scale, 2.5f * scale)
                    drawRoundRect(
                        outlineColor.copy(alpha = 0.18f),
                        point(trackX, trackY),
                        scaledSize(trackWidth, trackHeight),
                        trackCorner
                    )
                    if (trackWidth * clamped > 1f) {
                        drawRoundRect(
                            accent,
                            point(trackX, trackY),
                            scaledSize(trackWidth * clamped, trackHeight),
                            trackCorner
                        )
                    }
                    drawDesignText(
                        "${(clamped * 100f).roundToInt()}%",
                        point(if (readoutOnLeft) x - 10f else x + width + 10f, y + height / 2f),
                        if (active) primaryText else dimLabel,
                        17f,
                        mono = true,
                        align = if (readoutOnLeft) android.graphics.Paint.Align.RIGHT
                        else android.graphics.Paint.Align.LEFT
                    )
                }
                drawTrigger(178f, 54f, 152f, 48f, "LT", state.leftTrigger, readoutOnLeft = true)
                drawTrigger(670f, 54f, 152f, 48f, "RT", state.rightTrigger, readoutOnLeft = false)

                // --- Bumpers ---
                fun drawBumper(x: Float, y: Float, width: Float, height: Float, label: String, active: Boolean) {
                    drawKeyBox(x, y, width, height, cornerRadius = 12f, active = active)
                    drawDesignText(
                        label,
                        point(x + width / 2f, y + height / 2f),
                        if (active) onAccent else idleLabel,
                        21f
                    )
                }
                drawBumper(206f, 112f, 138f, 40f, "LB", isPressed(state, ControllerPacket.LB_FLAG))
                drawBumper(656f, 112f, 138f, 40f, "RB", isPressed(state, ControllerPacket.RB_FLAG))

                // --- Face buttons ---
                fun drawFaceButton(cx: Float, cy: Float, label: String, active: Boolean) {
                    val radius = 29f
                    val center = point(cx, cy)
                    if (active) {
                        drawCircle(accent.copy(alpha = 0.20f), (radius + 6f) * scale, center, style = Stroke(width = 6f * scale))
                        drawCircle(accent, radius * scale, center)
                    } else {
                        drawCircle(controlSurface, radius * scale, center)
                        drawCircle(idleStroke, radius * scale, center, style = Stroke(width = 1.6f * scale))
                    }
                    drawDesignText(label, center, if (active) onAccent else idleLabel, 30f)
                }
                drawFaceButton(730f, 200f, "Y", isPressed(state, ControllerPacket.Y_FLAG))
                drawFaceButton(780f, 250f, "B", isPressed(state, ControllerPacket.B_FLAG))
                drawFaceButton(730f, 300f, "A", isPressed(state, ControllerPacket.A_FLAG))
                drawFaceButton(680f, 250f, "X", isPressed(state, ControllerPacket.X_FLAG))

                // --- D-pad ---
                val dpadCx = 268f
                val dpadCy = 356f
                val armHalfLength = 54f
                val armHalfThickness = 15f
                val dpadCorner = CornerRadius(7f * scale, 7f * scale)
                fun dpadArmPath(horizontal: Boolean) = Path().apply {
                    val halfX = if (horizontal) armHalfLength else armHalfThickness
                    val halfY = if (horizontal) armHalfThickness else armHalfLength
                    addRoundRect(
                        RoundRect(
                            Rect(px(dpadCx - halfX), py(dpadCy - halfY), px(dpadCx + halfX), py(dpadCy + halfY)),
                            dpadCorner
                        )
                    )
                }
                val dpadPath = Path().apply { op(dpadArmPath(true), dpadArmPath(false), PathOperation.Union) }
                val dpadArms = listOf(
                    Triple(0f, -1f, ControllerPacket.UP_FLAG),
                    Triple(0f, 1f, ControllerPacket.DOWN_FLAG),
                    Triple(-1f, 0f, ControllerPacket.LEFT_FLAG),
                    Triple(1f, 0f, ControllerPacket.RIGHT_FLAG)
                )
                val dpadPressed = dpadArms.map { isPressed(state, it.third) }
                val dpadAny = dpadPressed.any { it }
                drawPath(dpadPath, controlSurface)
                if (dpadAny) {
                    drawPath(
                        dpadPath,
                        accent.copy(alpha = 0.20f),
                        style = Stroke(width = 7f * scale, join = StrokeJoin.Round)
                    )
                }
                dpadArms.forEachIndexed { index, (dx, dy, _) ->
                    if (!dpadPressed[index]) return@forEachIndexed
                    val left = dpadCx - armHalfThickness + minOf(dx, 0f) * (armHalfLength - armHalfThickness)
                    val top = dpadCy - armHalfThickness + minOf(dy, 0f) * (armHalfLength - armHalfThickness)
                    val width = if (dx != 0f) armHalfLength + armHalfThickness else armHalfThickness * 2f
                    val height = if (dy != 0f) armHalfLength + armHalfThickness else armHalfThickness * 2f
                    drawRoundRect(accent, point(left, top), scaledSize(width, height), CornerRadius(5f * scale, 5f * scale))
                }
                drawPath(
                    dpadPath,
                    if (dpadAny) accent else idleStroke,
                    style = Stroke(width = 1.8f * scale, join = StrokeJoin.Round)
                )
                dpadArms.forEachIndexed { index, (dx, dy, _) ->
                    val tip = point(dpadCx + dx * (armHalfLength - 9f), dpadCy + dy * (armHalfLength - 9f))
                    val baseX = dpadCx + dx * (armHalfLength - 21f)
                    val baseY = dpadCy + dy * (armHalfLength - 21f)
                    val baseA = point(baseX - dy * 6f, baseY + dx * 6f)
                    val baseB = point(baseX + dy * 6f, baseY - dx * 6f)
                    val arrow = Path().apply {
                        moveTo(tip.x, tip.y)
                        lineTo(baseA.x, baseA.y)
                        lineTo(baseB.x, baseB.y)
                        close()
                    }
                    drawPath(arrow, if (dpadPressed[index]) onAccent else dimLabel)
                }

                // --- Sticks ---
                fun drawStick(
                    cx: Float,
                    cy: Float,
                    axisX: Float,
                    axisY: Float,
                    pressed: Boolean,
                    badgeLabel: String,
                    readoutOnLeft: Boolean
                ) {
                    val ringRadius = 54f
                    val knobRadius = 30f
                    val clampedX = axisX.coerceIn(-1f, 1f)
                    val clampedY = axisY.coerceIn(-1f, 1f)
                    val deflected = kotlin.math.abs(clampedX) > 0.04f || kotlin.math.abs(clampedY) > 0.04f
                    val active = pressed || deflected
                    val center = point(cx, cy)
                    drawCircle(controlSurface.copy(alpha = 0.55f), ringRadius * scale, center)
                    val guideColor = outlineColor.copy(alpha = 0.14f)
                    drawCircle(guideColor, 8f * scale, center, style = Stroke(width = 1f * scale))
                    drawLine(guideColor, point(cx - ringRadius, cy), point(cx + ringRadius, cy), strokeWidth = 1f * scale)
                    drawLine(guideColor, point(cx, cy - ringRadius), point(cx, cy + ringRadius), strokeWidth = 1f * scale)
                    listOf(1f to 0f, -1f to 0f, 0f to -1f, 0f to 1f).forEach { (dx, dy) ->
                        drawLine(
                            outlineColor.copy(alpha = 0.45f),
                            point(cx + dx * (ringRadius + 5f), cy + dy * (ringRadius + 5f)),
                            point(cx + dx * (ringRadius + 13f), cy + dy * (ringRadius + 13f)),
                            strokeWidth = 1.8f * scale,
                            cap = StrokeCap.Round
                        )
                    }
                    drawCircle(
                        if (active) accent else idleStroke,
                        ringRadius * scale,
                        center,
                        style = Stroke(width = (if (active) 2f else 1.6f) * scale)
                    )
                    val travel = ringRadius - knobRadius
                    val knobCenter = point(cx + clampedX * travel, cy + clampedY * travel)
                    if (active) {
                        drawCircle(accent.copy(alpha = 0.20f), (knobRadius + 6f) * scale, knobCenter, style = Stroke(width = 6f * scale))
                        drawCircle(accent, knobRadius * scale, knobCenter)
                    } else {
                        drawCircle(controlSurface, knobRadius * scale, knobCenter)
                        drawCircle(idleStroke, knobRadius * scale, knobCenter, style = Stroke(width = 1.5f * scale))
                    }
                    // Knob travel (max 24) fits inside the knob radius (30), so the vector must sit on top.
                    if (deflected) {
                        drawLine(onAccent, center, knobCenter, strokeWidth = 2.2f * scale, cap = StrokeCap.Round)
                        drawCircle(onAccent, 3.2f * scale, center)
                    }
                    val badgeCenterY = cy + ringRadius + 22f
                    drawKeyBox(
                        cx - 23f, badgeCenterY - 11f, 46f, 22f,
                        cornerRadius = 11f, active = pressed, glow = false,
                        idleFillAlpha = 0.8f, idleBorderWidth = 1.3f
                    )
                    drawDesignText(
                        badgeLabel,
                        point(cx, badgeCenterY),
                        if (pressed) onAccent else dimLabel,
                        16f,
                        mono = true
                    )
                    val readoutAnchorX = if (readoutOnLeft) cx - ringRadius - 16f else cx + ringRadius + 16f
                    val readoutAlign = if (readoutOnLeft) android.graphics.Paint.Align.RIGHT
                    else android.graphics.Paint.Align.LEFT
                    val readoutColor = if (active) primaryText else dimLabel.copy(alpha = 0.78f)
                    listOf("X" to clampedX, "Y" to clampedY).forEachIndexed { index, (axis, value) ->
                        drawDesignText(
                            String.format(Locale.US, "%s %+.2f", axis, value),
                            point(readoutAnchorX, cy + if (index == 0) -8f else 9f),
                            readoutColor,
                            15f,
                            mono = true,
                            align = readoutAlign
                        )
                    }
                }
                drawStick(
                    346f, 210f, state.leftStickX, state.leftStickY,
                    isPressed(state, ControllerPacket.LS_CLK_FLAG),
                    "L3", readoutOnLeft = true
                )
                drawStick(
                    646f, 350f, state.rightStickX, state.rightStickY,
                    isPressed(state, ControllerPacket.RS_CLK_FLAG),
                    "R3", readoutOnLeft = false
                )

                // --- Meta buttons ---
                fun drawMetaButton(
                    x: Float,
                    y: Float,
                    width: Float,
                    height: Float,
                    label: String,
                    active: Boolean,
                    designFontSize: Float = 19f
                ) {
                    drawKeyBox(
                        x, y, width, height,
                        cornerRadius = height / 2f, active = active,
                        idleFillAlpha = 0.8f,
                        idleBorder = outlineColor.copy(alpha = 0.38f),
                        idleBorderWidth = 1.4f
                    )
                    drawDesignText(
                        label,
                        point(x + width / 2f, y + height / 2f),
                        if (active) onAccent else idleLabel,
                        designFontSize,
                        mono = true
                    )
                }
                drawMetaButton(408f, 222f, 82f, 34f, "Select", isPressed(state, ControllerPacket.BACK_FLAG))
                drawMetaButton(510f, 222f, 82f, 34f, "Start", isPressed(state, ControllerPacket.PLAY_FLAG))
                drawMetaButton(398f, 276f, 78f, 32f, "Share", isPressed(state, ControllerPacket.MISC_FLAG), 17f)
                drawMetaButton(524f, 276f, 78f, 32f, "Touch", isPressed(state, ControllerPacket.TOUCHPAD_FLAG), 17f)
                drawMetaButton(461f, 328f, 78f, 32f, "Home", isPressed(state, ControllerPacket.SPECIAL_BUTTON_FLAG), 17f)

                // --- Back paddles (dashed = on the back side until pressed) ---
                fun drawPaddle(x: Float, y: Float, label: String, active: Boolean) {
                    val width = 56f
                    val height = 30f
                    drawKeyBox(
                        x, y, width, height,
                        cornerRadius = 10f, active = active,
                        idleFillAlpha = 0.55f,
                        idleBorder = outlineColor.copy(alpha = 0.55f),
                        idleBorderWidth = 1.4f,
                        dashedIdle = true
                    )
                    drawDesignText(
                        label,
                        point(x + width / 2f, y + height / 2f),
                        if (active) onAccent else dimLabel.copy(alpha = 0.82f),
                        18f,
                        mono = true
                    )
                }
                drawPaddle(150f, 428f, "P1", isPressed(state, ControllerPacket.PADDLE1_FLAG))
                drawPaddle(206f, 476f, "P2", isPressed(state, ControllerPacket.PADDLE2_FLAG))
                drawPaddle(738f, 476f, "P3", isPressed(state, ControllerPacket.PADDLE3_FLAG))
                drawPaddle(794f, 428f, "P4", isPressed(state, ControllerPacket.PADDLE4_FLAG))

                // --- HUD chrome on top ---
                val bracketLength = 18.dp.toPx()
                val bracketStroke = 1.6.dp.toPx()
                val bracketColor = accent.copy(alpha = 0.55f)
                fun drawCornerBracket(corner: Offset, dx: Float, dy: Float) {
                    drawLine(bracketColor, corner, corner + Offset(dx * bracketLength, 0f), bracketStroke, StrokeCap.Round)
                    drawLine(bracketColor, corner, corner + Offset(0f, dy * bracketLength), bracketStroke, StrokeCap.Round)
                }
                drawCornerBracket(Offset(inset, inset), 1f, 1f)
                drawCornerBracket(Offset(size.width - inset, inset), -1f, 1f)
                drawCornerBracket(Offset(inset, size.height - inset), 1f, -1f)
                drawCornerBracket(Offset(size.width - inset, size.height - inset), -1f, -1f)

                val markerHeight = 11.dp.toPx()
                drawRoundRect(
                    accent.copy(alpha = if (live) 1f else 0.65f),
                    topLeft = Offset(18.dp.toPx(), headerCenterY - markerHeight / 2f),
                    size = Size(3.dp.toPx(), markerHeight),
                    cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
                )
                drawHudText(
                    hudTitle,
                    Offset(27.dp.toPx(), headerCenterY),
                    secondaryText,
                    10.sp.toPx(),
                    letterSpacingEm = 0.12f
                )
                val (statusText, statusColor, statusDotColor) = when (testPhase) {
                    ShortcutTestPhase.IDLE ->
                        Triple(statusIdle, secondaryText, secondaryText.copy(alpha = 0.62f))
                    ShortcutTestPhase.STARTING ->
                        Triple(statusLinking, primaryText, accent)
                    ShortcutTestPhase.ACTIVE ->
                        Triple(statusLiveText, primaryText, accent.copy(alpha = livePulse))
                    ShortcutTestPhase.STOPPING ->
                        Triple(statusReleasing, secondaryText, secondaryText.copy(alpha = 0.62f))
                }
                val statusRight = size.width - 24.dp.toPx()
                val statusWidth = drawHudText(
                    statusText,
                    Offset(statusRight, headerCenterY),
                    statusColor,
                    10.sp.toPx(),
                    align = android.graphics.Paint.Align.RIGHT,
                    letterSpacingEm = 0.12f
                )
                drawCircle(
                    statusDotColor,
                    3.dp.toPx(),
                    Offset(statusRight - statusWidth - 7.dp.toPx(), headerCenterY)
                )
            }
            if (testPhase == ShortcutTestPhase.IDLE) {
                Text(
                    text = stringResource(R.string.controller_diag_visual_idle_hint),
                    color = secondaryText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(start = 96.dp, end = 96.dp, top = 11.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
