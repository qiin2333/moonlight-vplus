package com.limelight.ui

import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limelight.R
import com.limelight.ui.theme.AppShapes
import com.limelight.utils.AppSwitch
import com.limelight.utils.LastSettingsSummary
import com.limelight.utils.appAccentColor
import com.limelight.utils.appAccentSoftColor

@Composable
internal fun LastSettingsPanel(
    summary: LastSettingsSummary,
    expanded: Boolean,
    reuse: Boolean,
    onToggleDetails: () -> Unit,
    onReuseChanged: (Boolean) -> Unit,
    onReturnToApp: () -> Unit
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val surface = colorResource(R.color.appview_panel_surface)
    val primary = colorResource(R.color.ui_shell_text_primary)
    val secondary = colorResource(R.color.ui_shell_text_secondary)
    val outline = colorResource(R.color.ui_shell_outline)
    val accent = appAccentColor()
    val accentSoft = appAccentSoftColor()
    val title = stringResource(R.string.app_last_settings_title)
    val description = stringResource(
        R.string.app_last_settings_pill_description, summary.metricsLine, summary.timeLabel
    )
    val detailsAction = stringResource(
        if (expanded) R.string.app_last_settings_collapse else R.string.app_last_settings_expand
    )
    val switchDescription = stringResource(R.string.app_last_settings_reuse_description)
    var pillFocused by remember { mutableStateOf(false) }
    var switchFocused by remember { mutableStateOf(false) }
    val focused = pillFocused || switchFocused
    val pillInteractionSource = remember { MutableInteractionSource() }
    val switchInteractionSource = remember { MutableInteractionSource() }
    val rotation by animateFloatAsState(
        if (expanded) 180f else 0f, tween(160), label = "lastSettingsChevron"
    )

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier
                .then(if (landscape) Modifier.widthIn(max = 420.dp) else Modifier)
                .fillMaxWidth()
        ) {
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(160), expandFrom = Alignment.Bottom) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(130), shrinkTowards = Alignment.Bottom) + fadeOut(tween(130))
            ) {
                Column(
                    Modifier
                        .padding(bottom = 8.dp)
                        .fillMaxWidth()
                        .background(surface, AppShapes.large)
                        .border(1.dp, outline, AppShapes.large)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        }
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title, Modifier.weight(1f), color = primary, fontSize = 13.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1
                        )
                        Text(summary.timeLabel, color = secondary, fontSize = 11.sp, maxLines = 1)
                    }
                    Spacer(Modifier.padding(top = 10.dp).fillMaxWidth().height(1.dp).background(outline))
                    summary.rows.forEach { (label, value) ->
                        Row(Modifier.padding(top = 7.dp).fillMaxWidth()) {
                            Text(label, Modifier.width(60.dp), color = secondary, fontSize = 11.sp)
                            Text(
                                value, Modifier.weight(1f), color = secondary, fontSize = 11.5.sp,
                                lineHeight = 15.sp
                            )
                        }
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(surface)
                    .border(
                        width = 1.dp,
                        color = if (focused) accent.copy(alpha = 0.45f) else outline,
                        shape = CircleShape
                    )
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (pillFocused) accentSoft else Color.Transparent, CircleShape)
                        .then(
                            if (pillFocused) Modifier.border(1.5.dp, accent, CircleShape)
                            else Modifier
                        )
                        .onFocusChanged { pillFocused = it.isFocused }
                        .lastSettingsController(
                            onClick = onToggleDetails,
                            onReturnToApp = onReturnToApp,
                            consumeLeft = true,
                            consumeDown = true
                        )
                        .clickable(
                            interactionSource = pillInteractionSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onToggleDetails
                        )
                        .padding(start = 12.dp, end = 10.dp)
                        .clearAndSetSemantics {
                            contentDescription = description
                            stateDescription = detailsAction
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppViewPanelIcon(R.drawable.ic_appview_preset_history, secondary, Modifier.size(15.dp))
                        Text(
                            title, Modifier.padding(start = 6.dp), color = primary, fontSize = 13.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1
                        )
                        Spacer(Modifier.padding(horizontal = 9.dp).width(1.dp).height(16.dp).background(outline))
                        Text(
                            summary.metricsLine, Modifier.weight(1f), color = secondary, fontSize = 11.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        val chevronColor = if (expanded) accent else secondary
                        Box(
                            Modifier
                                .padding(start = 8.dp)
                                .size(20.dp)
                                .background(
                                    if (expanded) accentSoft else colorResource(R.color.ui_shell_surface_pressed),
                                    CircleShape
                                )
                                .border(1.dp, if (expanded) accent else outline, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            AppViewPanelIcon(
                                R.drawable.ic_appview_preset_chevron, chevronColor,
                                Modifier.size(12.dp).rotate(rotation)
                            )
                        }
                    }
                }
                Spacer(Modifier.width(4.dp))
                Row(
                    Modifier
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (switchFocused) accentSoft else Color.Transparent, CircleShape)
                        .then(
                            if (switchFocused) Modifier.border(1.5.dp, accent, CircleShape)
                            else Modifier
                        )
                        .onFocusChanged { switchFocused = it.isFocused }
                        .lastSettingsController(
                            onClick = { onReuseChanged(!reuse) },
                            onReturnToApp = onReturnToApp,
                            consumeRight = true,
                            consumeDown = true
                        )
                        .toggleable(
                            value = reuse,
                            interactionSource = switchInteractionSource,
                            indication = null,
                            role = Role.Switch,
                            onValueChange = onReuseChanged
                        )
                        .padding(start = 10.dp, end = 6.dp)
                        .clearAndSetSemantics { contentDescription = switchDescription },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.app_last_settings_reuse),
                        Modifier.padding(end = 5.dp),
                        color = secondary, fontSize = 11.sp, maxLines = 1
                    )
                    Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                        AppSwitch(checked = reuse, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

private fun Modifier.lastSettingsController(
    onClick: () -> Unit,
    onReturnToApp: () -> Unit,
    consumeLeft: Boolean = false,
    consumeRight: Boolean = false,
    consumeDown: Boolean = false
): Modifier =
    onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        when (key.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> {
                if (key.action == KeyEvent.ACTION_UP && !key.isCanceled) onClick()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (key.action == KeyEvent.ACTION_DOWN) onReturnToApp()
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> consumeLeft
            KeyEvent.KEYCODE_DPAD_RIGHT -> consumeRight
            KeyEvent.KEYCODE_DPAD_DOWN -> consumeDown
            else -> false
        }
    }
