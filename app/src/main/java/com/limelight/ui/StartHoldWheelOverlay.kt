package com.limelight.ui

import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limelight.R
import com.limelight.binding.input.StartWheelAction
import com.limelight.binding.input.StartWheelLayout
import com.limelight.binding.input.StartWheelSnapshot
import com.limelight.utils.appAccentColor
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Live state of the features the Start wheel switches; each one is marked on its item. */
@Immutable
internal data class StartWheelFeatureState(
    val perfOverlayVisible: Boolean = false,
    val gyroEnabled: Boolean = false,
    val mouseEmulationActive: Boolean = false,
    val keyboardVisible: Boolean = false,
    /** Items whose feature is not set up on this device are left out, as in the game menu. */
    val unavailable: Set<StartWheelAction> = emptySet()
)

/** Everything the Start hold wheel overlay draws: the wheel itself, or a disconnect waiting to run. */
@Immutable
internal data class StartWheelUiState(
    val wheel: StartWheelSnapshot = StartWheelSnapshot(),
    val features: StartWheelFeatureState = StartWheelFeatureState(),
    /** True while a chosen disconnect waits out the window in which B can still call it off. */
    val disconnectCountdown: Boolean = false
) {
    val visible: Boolean get() = wheel.visible
}

/** How long a chosen disconnect waits before it runs, leaving time to call it off with B. */
internal const val START_WHEEL_DISCONNECT_COUNTDOWN_MS = 2000L

@Immutable
private data class WheelItemVisual(
    val title: String,
    @param:DrawableRes val icon: Int,
    /** What the item says about the feature it switches; shown as a small dot by its icon. */
    val state: ItemState = ItemState.NONE
)

private enum class ItemState { NONE, ON, OFF }

// The wheel takes after the app's moon-wheel icon (the Settings button): a dark disc, light lines
// and a single accent. Mint is the colour of every line, charcoal of the disc.
private val OverlayScrim = Color.Black.copy(alpha = 0.38f)
private val WheelText = Color(0xFFF4F8F6)
private val SliceFill = Color(0xB8393E46)
/** The fill of the small prompt that a disconnect is about to run. */
private val PromptFill = Color(0xF50E1216)
private val Mint = Color(0xFFDCF6FF)
private val WheelDanger = Color(0xFFFFB4A2)

private val WheelMaxSize = 460.dp
private val WheelMinSize = 200.dp
private val WheelCompactBelow = 340.dp

/** Room kept under the legend for the system navigation bar, so the key hints stay readable. */
private val FOOTER_SAFETY = 28.dp

/** The line round a key cap, and the room between the cap and the word for what the key does. */
private val KeyCapBorder = 1.dp
private val KeyHintGap = 7.dp

private val SECTOR_COUNT = StartWheelLayout.slotCount
private val SECTOR_DEGREES = 360f / SECTOR_COUNT

/** The rim is a ring with one opening, as in the Settings icon; it is the wheel's cursor. */
private const val OPENING_DEGREES = 34f

/** With nothing highlighted the opening looks down, where the Settings icon has it. */
private const val REST_POINTER_DEGREES = 180f

private const val POINTER_ANIMATION_MS = 220

/** Starts slowly and finishes fast, so an item that is being left looks held for most of its fade. */
private val HoldThenLetGo = CubicBezierEasing(0.42f, 0f, 1f, 1f)

/** How fast an item lights up when it is pointed at, and how fast any other one goes out. */
private const val SELECTION_MS = 150

private const val OPEN_ANIMATION_MS = 300

/** Fitted labels never shrink below this share of their normal size. */
private const val MIN_TEXT_SCALE = 0.55f

/** The disc never takes more than this share of the screen height, so the game stays in view. */
private const val WHEEL_MAX_HEIGHT_SHARE = 0.68f

/**
 * Share of the radius a label in one of the two lower diagonal sectors may be wide. Its text sits
 * between the cut on the well's side and the rim, where a horizontal line is short.
 */
private const val DIAGONAL_LABEL_WIDTH = 0.40f

/** Share of the available width a fitted label may claim. */
private const val FIT_SLACK = 0.94f

/** Text and icon sizes that shrink together on phones in landscape, where the wheel is smallest. */
private class WheelTypography(compact: Boolean) {
    val itemIcon = if (compact) 22.dp else 26.dp
    val itemTitle = if (compact) 12.sp else 13.sp
    val itemTitleLine = if (compact) 15.sp else 17.sp
    val hubIcon = if (compact) 28.dp else 34.dp
    val dot = if (compact) 5.dp else 6.dp
    val keyCap = if (compact) 9.sp else 10.sp
    val keyLabel = if (compact) 11.sp else 12.sp
    val keyCapPaddingH = if (compact) 5.dp else 6.dp
    val keyCapPaddingV = if (compact) 2.dp else 3.dp
    val legendGap = if (compact) 10.dp else 16.dp
    val legendRow = if (compact) 20.dp else 24.dp
}

/**
 * The Start hold wheel: one dark disc with a ring of eight sectors around a large well.
 *
 * Pushing a stick or a D-pad direction lights the sector it points at, and the light follows the
 * direction. Releasing Start runs what is lit; with nothing lit it only closes the wheel, which is
 * how a choice is called off. Back in the middle, or turned onto the cut between two sectors, the
 * item fades for a moment first, and releasing Start meanwhile still runs it. The disc is drawn the
 * way classic in-game wheels are, icons and names always visible, and it borrows its lines from the
 * app's own moon-wheel icon: the rim is a ring with one opening and a needle that turns towards
 * whatever is lit, and the well shows the icon itself while nothing would run. The line on the rim
 * of the well is the state of the choice: a hairline at rest, the accent while an item is held, and
 * draining away while the item fades.
 *
 * A disconnect does not ask first: it waits a moment while B can still call it off, and the same
 * overlay draws a small prompt for that time.
 */
@Composable
internal fun StartHoldWheelOverlay(state: StartWheelUiState, modifier: Modifier = Modifier) {
    when {
        state.wheel.visible -> StartWheelDisc(state, modifier)
        state.disconnectCountdown -> StartWheelDisconnectPrompt(modifier)
    }
}

@Composable
private fun StartWheelDisc(state: StartWheelUiState, modifier: Modifier = Modifier) {
    val wheel = state.wheel
    val itemVisuals = startWheelItemVisuals(state.features)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(OverlayScrim),
        contentAlignment = Alignment.Center
    ) {
        val compact = minOf(maxHeight * 0.84f, maxWidth * 0.86f, WheelMaxSize) < WheelCompactBelow
        val typography = remember(compact) { WheelTypography(compact) }
        // The disc gets what the legend below it leaves, plus a margin over the system navigation bar,
        // and never more than its share of the height.
        val footer = typography.legendGap + typography.legendRow + FOOTER_SAFETY
        val wheelSize = minOf(
            maxHeight * WHEEL_MAX_HEIGHT_SHARE,
            maxHeight - footer,
            maxWidth * 0.86f,
            WheelMaxSize
        ).coerceAtLeast(WheelMinSize)
        val legendWidth = maxWidth
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Wheel(wheelSize, wheel, itemVisuals, typography, compact)
            Spacer(Modifier.height(typography.legendGap))
            WheelLegend(typography, legendWidth)
        }
    }
}

/**
 * The window after choosing to disconnect. The game keeps the whole screen; only a small pill appears
 * over the bottom edge, counting down the time B still has to call the disconnect off.
 */
@Composable
private fun StartWheelDisconnectPrompt(modifier: Modifier = Modifier) {
    val remaining = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        remaining.animateTo(0f, tween(START_WHEEL_DISCONNECT_COUNTDOWN_MS.toInt(), easing = LinearEasing))
    }
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        val compact = minOf(maxHeight * 0.84f, maxWidth * 0.86f, WheelMaxSize) < WheelCompactBelow
        val typography = remember(compact) { WheelTypography(compact) }
        val shape = RoundedCornerShape(18.dp)
        Column(
            modifier = Modifier
                .padding(bottom = FOOTER_SAFETY + 16.dp)
                .clip(shape)
                .background(PromptFill)
                .border(1.dp, Mint.copy(alpha = 0.18f), shape)
                .padding(horizontal = 22.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(R.string.start_wheel_disconnecting),
                color = WheelText,
                fontSize = typography.itemTitle,
                lineHeight = typography.itemTitleLine,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Spacer(Modifier.height(8.dp))
            KeyHint("B", stringResource(R.string.start_wheel_control_cancel), emphasized = true, typography)
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .width(180.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(Mint.copy(alpha = 0.16f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(remaining.value)
                        .fillMaxHeight()
                        .align(Alignment.CenterStart)
                        .background(Mint)
                )
            }
        }
    }
}

/** The disc. Its parts draw with one [WheelSurface]; what a part adds, such as the sector it labels, is its own. */
@Composable
private fun Wheel(
    size: Dp,
    wheel: StartWheelSnapshot,
    itemVisuals: Map<StartWheelAction, WheelItemVisual>,
    typography: WheelTypography,
    compact: Boolean
) {
    val surface = rememberWheelSurface(size, typography, compact)
    val fills = surface.fills
    val ring = surface.ring
    val pointer = surface.pointer

    // The wheel grows out of its hub when it appears; the labels follow a moment later, clockwise.
    val open = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        open.animateTo(1f, tween(OPEN_ANIMATION_MS, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(wheel.slot, wheel.returning, wheel.returnDeadlineMs) {
        val slot = wheel.slot
        // The deadline is part of the key, so a fade that begins again is a new one even when the slot
        // and the flag are what they were.
        val deadlineMs = wheel.returnDeadlineMs
        fills.forEachIndexed { sector, fill ->
            launch {
                when {
                    sector != slot -> fill.animateTo(0f, tween(SELECTION_MS))
                    // The light holds on, then lets go: thumbs letting go of Start and the stick
                    // together never leave in the same instant. A press and its release can land in
                    // one frame, before the light ever came on, so what fades is lit first.
                    wheel.returning -> fill.goOutBy(deadlineMs, HoldThenLetGo)
                    else -> fill.animateTo(1f, tween(SELECTION_MS))
                }
            }
        }
        launch {
            when {
                slot < 0 -> ring.animateTo(0f, tween(SELECTION_MS))
                // The ring is the clock: it drains evenly, so it says when the item is really gone.
                wheel.returning -> ring.goOutBy(deadlineMs, LinearEasing)
                else -> ring.animateTo(1f, tween(SELECTION_MS))
            }
        }
    }
    // The opening in the rim faces the lit sector, so it is the wheel's cursor.
    val pointerTarget = if (wheel.slot >= 0) wheel.slot * SECTOR_DEGREES else REST_POINTER_DEGREES
    LaunchedEffect(pointerTarget) {
        // Take the short way round the rim.
        var shortest = (pointerTarget - pointer.value).mod(360f)
        if (shortest > 180f) shortest -= 360f
        pointer.animateTo(pointer.value + shortest, tween(POINTER_ANIMATION_MS, easing = FastOutSlowInEasing))
    }

    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        // A soft ring of moonlight hugging the rim.
        Box(
            modifier = Modifier
                .requiredSize(size * 1.3f)
                .graphicsLayer { alpha = open.value }
                .drawBehind {
                    val reach = surface.geometry.wheelEdge * 1.3f
                    drawCircle(
                        Brush.radialGradient(
                            0f to Color.Transparent,
                            0.70f to Color.Transparent,
                            0.765f to Mint.copy(alpha = 0.10f),
                            1f to Color.Transparent,
                            center = center,
                            radius = reach
                        ),
                        radius = reach
                    )
                }
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scale = 0.88f + 0.12f * open.value
                    scaleX = scale
                    scaleY = scale
                    alpha = open.value
                }
        ) {
            WheelDisc(surface)
            for ((sector, item) in StartWheelLayout.items.withIndex()) {
                val visual = itemVisuals[item.action] ?: continue
                SectorLabel(
                    surface = surface,
                    sector = sector,
                    danger = item.danger,
                    visual = visual,
                    alpha = { ((open.value - sector * 0.04f) / 0.7f).coerceIn(0f, 1f) }
                )
            }
            WheelLines(surface, wheel)
            WheelHub(
                surface = surface,
                highlighted = wheel.highlighted?.let(itemVisuals::get),
                fill = { if (wheel.slot >= 0) fills[wheel.slot].value else 0f },
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

/**
 * Takes the light from fully on to out along [easing], in step with [deadlineMs]: the moment the item
 * stops being runnable. How far the fade has got is read off the clock on every frame instead of run
 * as a tween, so it ends exactly at the deadline whatever the system's animation scale is, a frame
 * that comes late shows the fade where it really is, and a light that never had a frame to come on
 * is on before it goes out. With no deadline to follow, as in a preview, it simply takes its time.
 */
private suspend fun Animatable<Float, AnimationVector1D>.goOutBy(deadlineMs: Long, easing: Easing) {
    if (deadlineMs <= 0L) {
        snapTo(1f)
        animateTo(0f, tween(StartWheelLayout.RETURN_MS.toInt(), easing = easing))
        return
    }
    val fadeMs = StartWheelLayout.RETURN_MS
    while (true) {
        // Where the fade is right now, set at once: a light that has to come on first is on in the
        // frame this starts in rather than the one after.
        val now = SystemClock.uptimeMillis()
        val gone = ((now - (deadlineMs - fadeMs)).toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
        snapTo(1f - easing.transform(gone))
        if (now >= deadlineMs) return
        withFrameNanos { }
    }
}

/** The disc itself: the ring of sectors, the collar that joins it to the well, and the well. */
@Composable
private fun WheelDisc(surface: WheelSurface) {
    val geometry = surface.geometry
    val fills = surface.fills
    val accent = surface.accent
    val accentBright = surface.accentBright
    val radius = geometry.radius
    val centre = Offset(radius, radius)
    // Light from above and a darker lower edge make the flat fills read as one glassy disc.
    val sheen = remember(geometry) {
        Brush.linearGradient(
            0f to Color.White.copy(alpha = 0.085f),
            0.42f to Color.Transparent,
            1f to Color.Black.copy(alpha = 0.19f),
            start = Offset(radius, 0f),
            end = Offset(radius * 1.35f, radius * 2f)
        )
    }
    val accentFill = remember(geometry, accent, accentBright) {
        Brush.linearGradient(
            0f to accentBright,
            1f to lerp(accent, Color.Black, 0.08f),
            start = Offset(radius, 0f),
            end = Offset(radius * 0.75f, radius * 2f)
        )
    }
    // The well is lit from above too, and casts a soft shadow just outside itself.
    val well = remember(geometry) {
        Brush.radialGradient(
            0f to Color(0xFF1A2026),
            1f to Color(0xFF090C0F),
            center = Offset(radius, radius - geometry.hubRadius * 0.28f),
            radius = geometry.hubRadius * 1.55f
        )
    }
    val shade = remember(geometry) {
        Brush.radialGradient(
            0f to Color.Transparent,
            0.73f to Color.Transparent,
            0.79f to Color.Black.copy(alpha = 0.27f),
            0.97f to Color.Transparent,
            center = centre,
            radius = geometry.bandInner
        )
    }
    Canvas(modifier = Modifier.fillMaxSize()) {
        // The collar is the same material as the sectors and has no cuts, so the disc stays in one piece.
        drawCircle(SliceFill, geometry.bandInner, centre)
        drawCircle(sheen, geometry.bandInner, centre)
        for (sector in 0 until SECTOR_COUNT) {
            val path = geometry.sectorPath(sector)
            drawPath(path, SliceFill)
            val fill = fills[sector].value
            if (fill > 0.002f) drawPath(path, accentFill, alpha = fill)
            drawPath(path, sheen)
        }
        // The cuts are never drawn, so the game shows through them.
        drawCircle(shade, geometry.bandInner, centre)
        drawCircle(well, geometry.hubRadius, centre)
    }
}

/**
 * Everything drawn as a line: the cuts, the fine lines, the ring on the well, the rim and the needle.
 *
 * The rim follows the Settings icon, a ring with one opening and an accent tick outside it. The
 * opening faces the lit sector, which makes it the wheel's cursor.
 */
@Composable
private fun WheelLines(surface: WheelSurface, wheel: StartWheelSnapshot) {
    val geometry = surface.geometry
    val fills = surface.fills
    val ring = surface.ring
    val accent = surface.accent
    val accentBright = surface.accentBright
    val inkOnAccent = surface.inkOnAccent
    Canvas(modifier = Modifier.fillMaxSize()) {
        val degrees = surface.pointer.value
        val centre = Offset(size.width / 2f, size.height / 2f)
        val lit = if (wheel.slot >= 0) fills[wheel.slot].value else 0f

        // Cuts run from the collar out to the rim, with a hair of light down the middle of each.
        val cutColor = WheelText.copy(alpha = 0.13f)
        for (boundary in 0 until SECTOR_COUNT) {
            val (start, end) = geometry.cutLine(boundary, geometry.cutInner, geometry.wheelEdge - geometry.hairPx)
            drawLine(cutColor, start, end, strokeWidth = geometry.hairPx, cap = StrokeCap.Round)
        }
        // Two fine lines answer each other: one just inside the rim, one on the lip of the well.
        val fine = Stroke(geometry.hairPx * 0.8f)
        drawCircle(WheelText.copy(alpha = 0.22f), geometry.wheelEdge - geometry.lipInset, centre, style = fine)
        drawCircle(WheelText.copy(alpha = 0.09f), geometry.hubRadius - geometry.lipInset * 2f, centre, style = fine)
        drawCircle(Mint.copy(alpha = 0.46f), geometry.hubRadius, centre, style = Stroke(geometry.hairPx * 1.3f))

        val held = ring.value
        if (held > 0.002f) {
            drawArc(
                color = accentBright,
                // Canvas angles start at three o'clock; the ring drains from the top, clockwise.
                startAngle = -90f,
                sweepAngle = 360f * held,
                useCenter = false,
                topLeft = Offset(centre.x - geometry.hubRadius, centre.y - geometry.hubRadius),
                size = Size(geometry.hubRadius * 2f, geometry.hubRadius * 2f),
                style = Stroke(geometry.ringPx, cap = StrokeCap.Round)
            )
        }

        drawOpenRing(
            geometry.wheelEdge, geometry.rimPx, Mint.copy(alpha = 0.66f),
            OPENING_DEGREES, degrees, centre
        )
        // The needle is the accent tick of the icon. Beside the accent-lit sector it turns to ink.
        val onAccent = if (wheel.slot >= 0 && !wheel.emptySlot) {
            ((lit - 0.5f) / 0.2f).coerceIn(0f, 1f)
        } else {
            0f
        }
        drawNeedle(
            geometry.wheelEdge, geometry.rimPx,
            lerp(accent, inkOnAccent, onAccent),
            degrees, centre, geometry
        )
    }
}

/** A ring with one opening of [openingDegrees] centred on [pointerDegrees] (clockwise from twelve). */
private fun DrawScope.drawOpenRing(
    radius: Float,
    width: Float,
    color: Color,
    openingDegrees: Float,
    pointerDegrees: Float,
    centre: Offset
) {
    drawArc(
        color = color,
        // Canvas angles start at three o'clock.
        startAngle = pointerDegrees - 90f + openingDegrees / 2f,
        sweepAngle = 360f - openingDegrees,
        useCenter = false,
        topLeft = Offset(centre.x - radius, centre.y - radius),
        size = Size(radius * 2f, radius * 2f),
        style = Stroke(width, cap = StrokeCap.Round)
    )
}

/** A short radial tick outside the rim's opening: the accent tick of the Settings icon, the wheel's cursor. */
private fun DrawScope.drawNeedle(
    ringRadius: Float,
    ringWidth: Float,
    color: Color,
    degrees: Float,
    centre: Offset,
    geometry: WheelGeometry
) {
    val tail = ringRadius + ringWidth * 1.5f
    val angle = Math.toRadians(degrees.toDouble())
    val towardsX = sin(angle).toFloat()
    val towardsY = -cos(angle).toFloat()
    drawLine(
        color = color,
        start = Offset(centre.x + towardsX * tail, centre.y + towardsY * tail),
        end = Offset(
            centre.x + towardsX * (tail + geometry.needleLengthPx),
            centre.y + towardsY * (tail + geometry.needleLengthPx)
        ),
        strokeWidth = geometry.needlePx,
        cap = StrokeCap.Round
    )
}

/** Icon and name of one sector, centred in the ring where the sector lies. */
@Composable
private fun SectorLabel(
    surface: WheelSurface,
    sector: Int,
    danger: Boolean,
    visual: WheelItemVisual,
    alpha: () -> Float
) {
    val geometry = surface.geometry
    val typography = surface.typography
    val fills = surface.fills
    val inkOnAccent = surface.inkOnAccent
    val icon = visual.icon
    val title = visual.title
    val state = visual.state
    val density = LocalDensity.current
    val center = geometry.labelCenter(sector)
    val maxLine = with(density) {
        (geometry.radius * if (sector == 3 || sector == 5) DIAGONAL_LABEL_WIDTH else 0.47f).toDp()
    }
    val titleSize = fittedFontSize(
        text = title,
        base = typography.itemTitle,
        fontWeight = FontWeight.Medium,
        maxWidth = maxLine,
        density = density
    )
    // Only the moments of lighting up and going out are read here, not every frame in between.
    val lit by remember(sector) { derivedStateOf { fills[sector].value > 0.6f } }
    val receding by remember(sector) {
        derivedStateOf { fills.any { it.value > 0.08f } && fills[sector].value < 0.08f }
    }
    val ink by animateColorAsState(
        targetValue = if (lit) inkOnAccent else if (danger) WheelDanger else WheelText,
        animationSpec = tween(SELECTION_MS),
        label = "startWheelInk"
    )
    // While one item is held the others step back a little.
    val presence by animateFloatAsState(
        targetValue = if (receding) 0.74f else 1f,
        animationSpec = tween(SELECTION_MS),
        label = "startWheelPresence"
    )
    Layout(
        content = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box {
                    Icon(
                        painter = painterResource(icon),
                        contentDescription = null,
                        tint = ink,
                        modifier = Modifier.size(typography.itemIcon)
                    )
                    if (state != ItemState.NONE) {
                        // A filled dot for on, a hollow one for off: the item's state without a word.
                        val dot = typography.dot
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = dot / 3, y = -dot / 3)
                                .size(dot)
                                .clip(CircleShape)
                                .background(if (state == ItemState.ON) ink else Color.Transparent)
                                .border(1.dp, ink, CircleShape)
                        )
                    }
                }
                Text(
                    text = title,
                    color = ink,
                    fontSize = titleSize,
                    lineHeight = typography.itemTitleLine,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha() * presence }
    ) { measurables, constraints ->
        // Placed in the canvas coordinates of the disc, which layout direction never mirrors.
        val label = measurables.first().measure(
            Constraints(maxWidth = (geometry.radius * 0.9f).roundToInt(), maxHeight = Constraints.Infinity)
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            label.place(
                (center.x - label.width / 2f).roundToInt(),
                (center.y - label.height / 2f).roundToInt()
            )
        }
    }
}

/** The well: the moon-wheel icon while nothing would run, otherwise the item that would. */
@Composable
private fun WheelHub(
    surface: WheelSurface,
    /** The item releasing Start would run, or null to show the mark instead. */
    highlighted: WheelItemVisual?,
    fill: () -> Float,
    modifier: Modifier = Modifier
) {
    val geometry = surface.geometry
    val typography = surface.typography
    val accentBright = surface.accentBright
    // A sector with no item lights up like any other, but nothing would run from it, so the mark stays.
    val markAlpha by animateFloatAsState(
        targetValue = if (highlighted != null) 0f else 1f,
        animationSpec = tween(SELECTION_MS),
        label = "startWheelMarkAlpha"
    )
    val density = LocalDensity.current
    val size = with(density) { (geometry.hubRadius * 2).toDp() }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape),
        contentAlignment = Alignment.Center
    ) {
        run {
            MoonWheelMark(
                accent = accentBright,
                modifier = Modifier
                    .fillMaxSize(0.83f)
                    .graphicsLayer {
                        alpha = markAlpha
                        val scale = 0.8f + 0.2f * markAlpha
                        scaleX = scale
                        scaleY = scale
                    }
            )
        }
        if (highlighted != null) {
            Icon(
                painter = painterResource(highlighted.icon),
                contentDescription = null,
                tint = accentBright,
                modifier = Modifier
                    .graphicsLayer {
                        val lit = fill()
                        alpha = lit
                        val scale = 0.84f + 0.16f * lit
                        scaleX = scale
                        scaleY = scale
                    }
                    .size(typography.hubIcon)
            )
        }
    }
}

/**
 * The app's moon-wheel icon, the one on the Settings button: eight spokes inside a ring that opens
 * downwards, with a tick in the accent where it opens. Drawn to its own proportions.
 */
@Composable
private fun MoonWheelMark(accent: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val centre = Offset(size.width / 2f, size.height / 2f)
        val ring = size.minDimension / 2f * 0.70f
        drawArc(
            color = WheelText,
            startAngle = 112.5f,
            sweepAngle = 315f,
            useCenter = false,
            topLeft = Offset(centre.x - ring, centre.y - ring),
            size = Size(ring * 2f, ring * 2f),
            style = Stroke(ring * 0.18f, cap = StrokeCap.Round)
        )
        for (index in 0 until 8) {
            val angle = Math.toRadians((index * 45f - 90f).toDouble())
            // The bottom spoke stops short and carries the accent out towards the opening.
            val length = ring * if (index == 4) 0.467f else 0.722f
            drawLine(
                color = WheelText,
                start = centre,
                end = Offset(centre.x + cos(angle).toFloat() * length, centre.y + sin(angle).toFloat() * length),
                strokeWidth = ring * 0.158f,
                cap = StrokeCap.Round
            )
        }
        drawLine(
            color = accent,
            start = Offset(centre.x, centre.y + ring * 0.467f),
            end = Offset(centre.x, centre.y + ring * 0.9f),
            strokeWidth = ring * 0.19f,
            cap = StrokeCap.Round
        )
    }
}

/**
 * The key that runs an item, and how a choice is called off. Only the hint grows with the language
 * and the font scale, so it is the one that gives way to keep the legend on one line.
 */
@Composable
private fun WheelLegend(typography: WheelTypography, maxWidth: Dp) {
    val runLabel = stringResource(R.string.start_wheel_control_run)
    val hint = stringResource(R.string.start_wheel_hint_cancel)
    val hintSize = fittedFontSize(
        text = hint,
        base = typography.keyLabel,
        fontWeight = FontWeight.Medium,
        maxWidth = maxWidth - keyHintWidth("START", runLabel, typography) - typography.legendGap,
        density = LocalDensity.current
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(typography.legendGap)
    ) {
        KeyHint("START", runLabel, emphasized = true, typography)
        Text(
            text = hint,
            color = WheelText.copy(alpha = 0.55f),
            fontSize = hintSize,
            lineHeight = typography.itemTitleLine,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

/** A key cap and the short word for what pressing it does. */
@Composable
private fun KeyHint(
    key: String,
    label: String,
    emphasized: Boolean,
    typography: WheelTypography
) {
    val capShape = RoundedCornerShape(6.dp)
    val ink = WheelText.copy(alpha = if (emphasized) 0.96f else 0.80f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KeyHintGap)
    ) {
        Text(
            text = key,
            modifier = Modifier
                .clip(capShape)
                .border(KeyCapBorder, ink.copy(alpha = if (emphasized) 0.9f else 0.55f), capShape)
                .padding(horizontal = typography.keyCapPaddingH, vertical = typography.keyCapPaddingV),
            color = ink,
            fontSize = typography.keyCap,
            lineHeight = (typography.keyCap.value + 2f).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Text(
            text = label,
            color = ink,
            fontSize = typography.keyLabel,
            lineHeight = typography.itemTitleLine,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

/**
 * Width [KeyHint] takes for [key] and [label]. The legend measures it to know how much is left for
 * the hint beside it; the border, the padding and the gap are the ones [KeyHint] lays out with.
 */
@Composable
private fun keyHintWidth(key: String, label: String, typography: WheelTypography): Dp {
    val density = LocalDensity.current
    val surrounding = LocalTextStyle.current
    val textMeasurer = rememberTextMeasurer()
    return remember(textMeasurer, key, label, typography, density, surrounding) {
        fun width(text: String, size: TextUnit, weight: FontWeight): Float = textMeasurer.measure(
            text = AnnotatedString(text),
            style = surrounding.merge(TextStyle(fontSize = size, fontWeight = weight)),
            density = density,
            softWrap = false,
            maxLines = 1
        ).size.width.toFloat()

        val text = width(key, typography.keyCap, FontWeight.Bold) +
            width(label, typography.keyLabel, FontWeight.Medium)
        with(density) {
            text.toDp() + (typography.keyCapPaddingH + KeyCapBorder) * 2 + KeyHintGap
        }
    }
}

/** Names and icons of every wheel item, following the live state of the feature each one switches. */
@Composable
private fun startWheelItemVisuals(features: StartWheelFeatureState): Map<StartWheelAction, WheelItemVisual> {
    val items = LinkedHashMap<StartWheelAction, WheelItemVisual>()
    for (item in StartWheelLayout.items) {
        if (item.action in features.unavailable) continue
        items[item.action] = WheelItemVisual(
            // The stats item is named after what using it will do, not after what it is.
            title = stringResource(
                when {
                    item.action != StartWheelAction.PERFORMANCE_TOGGLE -> item.titleRes
                    features.perfOverlayVisible -> R.string.start_wheel_item_perf_hide
                    else -> R.string.start_wheel_item_perf_show
                }
            ),
            icon = item.iconRes,
            state = itemState(item.action, features)
        )
    }
    return items
}

private fun itemState(action: StartWheelAction, features: StartWheelFeatureState): ItemState = when (action) {
    StartWheelAction.GYRO -> if (features.gyroEnabled) ItemState.ON else ItemState.OFF
    StartWheelAction.MOUSE -> if (features.mouseEmulationActive) ItemState.ON else ItemState.OFF
    StartWheelAction.KEYBOARD -> if (features.keyboardVisible) ItemState.ON else ItemState.OFF
    StartWheelAction.PERFORMANCE_TOGGLE -> if (features.perfOverlayVisible) ItemState.ON else ItemState.OFF
    else -> ItemState.NONE
}


/**
 * Largest size at which [text] stays on one line within [maxWidth]. A label that would otherwise run
 * out of its sector gives up size down to a floor.
 */
@Composable
private fun fittedFontSize(
    text: String,
    base: TextUnit,
    fontWeight: FontWeight,
    maxWidth: Dp,
    density: Density
): TextUnit {
    val textMeasurer = rememberTextMeasurer()
    // Measured the way the text is drawn: on top of whatever style the surroundings provide.
    val surrounding = LocalTextStyle.current
    return remember(textMeasurer, text, base, fontWeight, maxWidth, density, surrounding) {
        val allowed = with(density) { maxWidth.toPx() }
        val measured = textMeasurer.measure(
            text = AnnotatedString(text),
            style = surrounding.merge(TextStyle(fontSize = base, fontWeight = fontWeight)),
            density = density,
            softWrap = false,
            maxLines = 1
        ).size.width.toFloat()
        if (measured <= allowed * FIT_SLACK || measured == 0f) {
            base
        } else {
            (base.value * (allowed * FIT_SLACK / measured).coerceAtLeast(MIN_TEXT_SCALE)).sp
        }
    }
}

/**
 * Ink that stays readable on the accent. Both brand accents are light pinks, and so is almost
 * anything a wallpaper-derived accent turns out to be, so dark ink is the default.
 */
private fun Color.contentInk(): Color = if (luminance() > ACCENT_INK_LUMINANCE) Color(0xFF12161B) else Color.White

private const val ACCENT_INK_LUMINANCE = 0.30f

/** Pixel geometry of the wheel. Distances are fractions of the wheel's radius unless noted. */
private class WheelGeometry(
    val radius: Float,
    val hairPx: Float,
    val rimPx: Float,
    val ringPx: Float,
    val needleLengthPx: Float,
    val needlePx: Float
) {
    /** The well in the middle of the disc: dark, and large enough to pull the stick back into. */
    val hubRadius = radius * 0.305f
    /** Where the sectors start. Between this and the well lies a collar of the same material. */
    val bandInner = radius * 0.40f
    val wheelEdge = radius - rimPx
    val cutInner = bandInner + hairPx
    val labelRadius = radius * 0.71f
    val lipInset = maxOf(hairPx * 1.8f, radius * 0.011f)

    private val sectors = Array(SECTOR_COUNT) { buildSector(it) }

    fun sectorPath(sector: Int): Path = sectors[sector]

    /** Centre of a sector's label. */
    fun labelCenter(sector: Int): Offset = polar(labelRadius, sector * SECTOR_DEGREES)

    /** The cut between two neighbouring sectors, between two distances from the centre. */
    fun cutLine(boundary: Int, from: Float, to: Float): Pair<Offset, Offset> {
        val degrees = SECTOR_DEGREES / 2f + boundary * SECTOR_DEGREES
        return polar(from, degrees) to polar(to, degrees)
    }

    /** A sector is a wedge of the ring, stopping short of its neighbours by half a cut on each side. */
    private fun buildSector(sector: Int): Path {
        val start = sector * SECTOR_DEGREES - (SECTOR_DEGREES - StartWheelLayout.CUT_DEGREES) / 2f
        val end = sector * SECTOR_DEGREES + (SECTOR_DEGREES - StartWheelLayout.CUT_DEGREES) / 2f
        val innerStart = polar(bandInner, start)
        val outerStart = polar(wheelEdge, start)
        val innerEnd = polar(bandInner, end)
        val path = Path()
        path.moveTo(innerStart.x, innerStart.y)
        path.lineTo(outerStart.x, outerStart.y)
        path.arcTo(
            rect = Rect(radius - wheelEdge, radius - wheelEdge, radius + wheelEdge, radius + wheelEdge),
            startAngleDegrees = start - 90f,
            sweepAngleDegrees = end - start,
            forceMoveTo = false
        )
        path.lineTo(innerEnd.x, innerEnd.y)
        path.arcTo(
            rect = Rect(radius - bandInner, radius - bandInner, radius + bandInner, radius + bandInner),
            startAngleDegrees = end - 90f,
            sweepAngleDegrees = -(end - start),
            forceMoveTo = false
        )
        path.close()
        return path
    }

    private fun polar(distance: Float, degrees: Float): Offset {
        val angle = Math.toRadians(degrees.toDouble())
        return Offset(
            x = radius + sin(angle).toFloat() * distance,
            y = radius - cos(angle).toFloat() * distance
        )
    }
}

/**
 * What every part of the disc draws with: its geometry, colours and type, and its lights. The lights
 * are read while drawing, so no frame of them recomposes anything, and they outlive the rest: a disc
 * that is resized or recoloured keeps what it shows.
 */
private class WheelSurface(
    val geometry: WheelGeometry,
    val typography: WheelTypography,
    val accent: Color,
    /** The accent lifted towards white, for what has to stand out from a lit sector. */
    val accentBright: Color,
    val inkOnAccent: Color,
    /** How lit each sector is, plain at 0 and the accent at 1. */
    val fills: List<Animatable<Float, AnimationVector1D>>,
    /** How much of the ring on the well is left. It drains evenly, so it is the clock of a fade. */
    val ring: Animatable<Float, AnimationVector1D>,
    /** Where the opening in the rim looks, in degrees clockwise from up: the wheel's cursor. */
    val pointer: Animatable<Float, AnimationVector1D>
)

@Composable
private fun rememberWheelSurface(size: Dp, typography: WheelTypography, compact: Boolean): WheelSurface {
    val fills = remember { List(SECTOR_COUNT) { Animatable(0f) } }
    val ring = remember { Animatable(0f) }
    val pointer = remember { Animatable(REST_POINTER_DEGREES) }
    val accent = appAccentColor()
    val density = LocalDensity.current
    return remember(size, typography, compact, density, accent) {
        with(density) {
            WheelSurface(
                geometry = WheelGeometry(
                    radius = (size / 2).toPx(),
                    hairPx = 0.75f.dp.toPx(),
                    rimPx = (if (compact) 1.5.dp else 1.75.dp).toPx(),
                    ringPx = 1.45f.dp.toPx(),
                    needleLengthPx = (if (compact) 7.dp else 9.dp).toPx(),
                    needlePx = (if (compact) 2.dp else 2.4.dp).toPx()
                ),
                typography = typography,
                accent = accent,
                accentBright = lerp(accent, Color.White, 0.18f),
                inkOnAccent = accent.contentInk(),
                fills = fills, ring = ring, pointer = pointer
            )
        }
    }
}
