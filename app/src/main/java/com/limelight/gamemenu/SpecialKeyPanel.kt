package com.limelight.gamemenu

import android.view.HapticFeedbackConstants
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limelight.CustomKeyData
import com.limelight.R
import com.limelight.ui.GridFocusDirection
import com.limelight.ui.GridFocusNavigator
import com.limelight.ui.gamepadFocusOutline
import com.limelight.utils.KeyCodeMapper
import com.limelight.utils.appAccentColor
import kotlin.math.roundToInt

/** 展示辅助：图块主标题 = 短标题 > 按键摘要 > 名称；副标题 = 名称。 */
internal object SpecialKeyLabeler {
    fun windowsHex(code: Short): String = String.format("0x%02X", code.toInt() and 0xFF)

    fun summary(keys: ShortArray): String {
        if (keys.isEmpty()) return ""
        return keys.joinToString("+") { code ->
            KeyCodeMapper.displayNameForWindowsCode(windowsHex(code)) ?: windowsHex(code)
        }
    }

    fun primaryLabel(key: CustomKeyData): String {
        key.shortLabel?.takeIf { it.isNotBlank() }?.let { return it }
        summary(key.keys).takeIf { it.isNotBlank() }?.let { return it }
        return key.name
    }

    fun secondaryLabel(key: CustomKeyData): String? =
        key.name.takeIf { it != primaryLabel(key) }
}

/** 纯函数，便于单测：竖屏窄面板 2~3 列，横屏大面板 4 列，少量按键收窄为 2 列。 */
internal fun specialKeyColumnCount(widthDp: Int, itemCount: Int): Int {
    val byWidth = when {
        widthDp < 300 -> 2
        widthDp < 560 -> 3
        else -> 4
    }
    val byCount = when {
        itemCount <= 4 -> 2
        itemCount <= 12 -> 3
        else -> 4
    }
    return minOf(byWidth, byCount).coerceAtLeast(2)
}

/** 触屏拖拽排序的目标格位计算：不跨行回绕，始终落在有效格内。 */
internal fun specialKeyDragTarget(
    startIndex: Int,
    itemCount: Int,
    columnCount: Int,
    rowDelta: Int,
    columnDelta: Int
): Int {
    if (itemCount <= 0 || startIndex !in 0 until itemCount || columnCount <= 0) return startIndex
    val columns = columnCount.coerceAtLeast(1)
    val lastRowIndex = (itemCount - 1) / columns
    val startRow = startIndex / columns
    val startColumn = startIndex % columns
    val targetRow = (startRow + rowDelta).coerceIn(0, lastRowIndex)
    val targetRowColumns = if (targetRow == lastRowIndex) {
        (itemCount - 1) % columns + 1
    } else {
        columns
    }
    val targetColumn = (startColumn + columnDelta).coerceIn(0, targetRowColumns - 1)
    return targetRow * columns + targetColumn
}

private val TILE_HEIGHT = 56.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpecialKeyPanel(
    state: GameMenuComposeUiState,
    callbacks: GameMenuCallbacks,
    specialKeys: SpecialKeyPanelCallbacks,
    initialFocusRequester: FocusRequester,
    initialFocusModifier: Modifier,
    modifier: Modifier = Modifier
) {
    var gridMode by rememberSaveable { mutableStateOf(true) }
    val keys = state.customKeys
    val reorderMode = state.specialKeyReorderMode
    val pickedIndex = state.specialKeyPickedIndex
    val selectMode = state.specialKeySelectMode
    val checkedIndexes = state.specialKeyCheckedIndexes

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = specialKeyColumnCount(
            widthDp = maxWidth.value.toInt(),
            itemCount = keys.size
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(GameMenuDimens.section)
        ) {
            if (reorderMode) {
                SpecialKeyReorderBar(
                    picked = pickedIndex >= 0,
                    onDone = specialKeys.onReorderToggle,
                    doneFocusModifier = initialFocusModifier,
                    doneFocusRequester = initialFocusRequester
                )
            } else if (selectMode) {
                SpecialKeySelectBar(
                    selectedCount = checkedIndexes.size,
                    totalCount = keys.size,
                    onSelectAll = specialKeys.onSelectAll,
                    onDelete = specialKeys.onDeleteChecked,
                    onCancel = specialKeys.onSelectToggle,
                    barFocusModifier = initialFocusModifier,
                    barFocusRequester = initialFocusRequester
                )
            } else {
                SpecialKeyToolbar(
                    gridMode = gridMode,
                    hasKeys = keys.isNotEmpty(),
                    initialFocusModifier = initialFocusModifier,
                    initialFocusRequester = initialFocusRequester.takeIf { gridMode },
                    onViewModeToggle = { gridMode = !gridMode },
                    onAdd = specialKeys.onAdd,
                    onDelete = specialKeys.onDelete,
                    onReorder = {
                        gridMode = true
                        specialKeys.onReorderToggle()
                    },
                    onImport = specialKeys.onImport,
                    onShare = specialKeys.onShare
                )
            }

            when {
                keys.isEmpty() -> SpecialKeyEmptyHint()
                gridMode -> SpecialKeyGrid(
                    keys = keys,
                    columns = columns,
                    reorderMode = reorderMode,
                    pickedIndex = pickedIndex,
                    selectMode = selectMode,
                    checkedIndexes = checkedIndexes,
                    onTileKey = specialKeysTileKeyHandler(
                        itemCount = keys.size,
                        columns = columns,
                        reorderMode = reorderMode,
                        selectMode = selectMode,
                        pickedIndex = pickedIndex,
                        specialKeys = specialKeys
                    ),
                    onTileClick = { index ->
                        when {
                            reorderMode -> specialKeys.onTileTap(index)
                            selectMode -> specialKeys.onCheck(index)
                            else -> specialKeys.onSend(index)
                        }
                    },
                    onTileLongClick = { index ->
                        if (selectMode) specialKeys.onCheck(index) else specialKeys.onEdit(index)
                    },
                    onPick = specialKeys.onPick,
                    onMove = specialKeys.onMove,
                    onDragEnd = { specialKeys.onPick(-1) }
                )
                else -> MenuOptionColumn(
                    options = state.options,
                    iconForOption = callbacks.iconForOption,
                    onOptionClick = callbacks.onOptionClick,
                    onInlineToggle = callbacks.onInlineToggle,
                    onSegmentClick = callbacks.onSegmentClick,
                    initialFocusRequester = initialFocusRequester,
                    initialFocusOptionKey = state.initialFocusOptionKey,
                    optionFocusModifier = initialFocusModifier,
                    stableFocusKeys = true
                )
            }
        }
    }
}

private fun specialKeysTileKeyHandler(
    itemCount: Int,
    columns: Int,
    reorderMode: Boolean,
    selectMode: Boolean,
    pickedIndex: Int,
    specialKeys: SpecialKeyPanelCallbacks
): (Int, KeyEvent) -> Boolean {
    return handler@{ index: Int, event ->
        val keyCode = event.nativeKeyEvent.keyCode
        if (reorderMode) {
            when (keyCode) {
                AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                AndroidKeyEvent.KEYCODE_ENTER,
                AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.type == KeyEventType.KeyUp) {
                        when {
                            pickedIndex == -1 -> specialKeys.onPick(index)
                            pickedIndex == index -> specialKeys.onPick(-1)
                            else -> specialKeys.onTileTap(index)
                        }
                    }
                    true
                }
                AndroidKeyEvent.KEYCODE_DPAD_UP -> movePickedKey(
                    pickedIndex, itemCount, columns, GridFocusDirection.UP, event, specialKeys
                )
                AndroidKeyEvent.KEYCODE_DPAD_DOWN -> movePickedKey(
                    pickedIndex, itemCount, columns, GridFocusDirection.DOWN, event, specialKeys
                )
                AndroidKeyEvent.KEYCODE_DPAD_LEFT -> movePickedKey(
                    pickedIndex, itemCount, columns, GridFocusDirection.LEFT, event, specialKeys
                )
                AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> movePickedKey(
                    pickedIndex, itemCount, columns, GridFocusDirection.RIGHT, event, specialKeys
                )
                else -> false
            }
        } else if (selectMode) {
            when (keyCode) {
                AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                AndroidKeyEvent.KEYCODE_ENTER,
                AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.type == KeyEventType.KeyUp) specialKeys.onCheck(index)
                    true
                }
                AndroidKeyEvent.KEYCODE_MENU -> {
                    if (event.type == KeyEventType.KeyUp) specialKeys.onCheck(index)
                    true
                }
                else -> false
            }
        } else {
            when (keyCode) {
                AndroidKeyEvent.KEYCODE_MENU -> {
                    if (event.type == KeyEventType.KeyUp) specialKeys.onEdit(index)
                    true
                }
                else -> false
            }
        }
    }
}

private fun movePickedKey(
    pickedIndex: Int,
    itemCount: Int,
    columns: Int,
    direction: GridFocusDirection,
    event: KeyEvent,
    specialKeys: SpecialKeyPanelCallbacks
): Boolean {
    if (pickedIndex == -1) return false
    if (event.type == KeyEventType.KeyUp) return true
    val target = GridFocusNavigator.nextIndex(pickedIndex, itemCount, columns, direction)
    if (target != GridFocusNavigator.CLOSE_TARGET && target != pickedIndex) {
        specialKeys.onMove(pickedIndex, target)
    }
    return true
}

@Composable
private fun SpecialKeyToolbar(
    gridMode: Boolean,
    hasKeys: Boolean,
    initialFocusModifier: Modifier,
    initialFocusRequester: FocusRequester?,
    onViewModeToggle: () -> Unit,
    onAdd: () -> Unit,
    onDelete: () -> Unit,
    onReorder: () -> Unit,
    onImport: () -> Unit,
    onShare: () -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(GameMenuDimens.compact),
        verticalArrangement = Arrangement.spacedBy(GameMenuDimens.compact)
    ) {
        SpecialKeyToolbarChip(
            label = stringResource(
                if (gridMode) R.string.special_key_action_list else R.string.special_key_action_grid
            ),
            onClick = onViewModeToggle
        )
        SpecialKeyToolbarChip(
            label = stringResource(R.string.special_key_action_add),
            onClick = onAdd,
            modifier = Modifier
                .then(initialFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
                .then(initialFocusModifier)
        )
        if (hasKeys) {
            SpecialKeyToolbarChip(
                label = stringResource(R.string.special_key_action_reorder),
                onClick = onReorder
            )
            SpecialKeyToolbarChip(
                label = stringResource(R.string.special_key_action_delete),
                onClick = onDelete,
                destructive = true
            )
            SpecialKeyToolbarChip(
                label = stringResource(R.string.special_key_action_share),
                onClick = onShare
            )
        }
        SpecialKeyToolbarChip(
            label = stringResource(R.string.special_key_action_import),
            onClick = onImport
        )
    }
}

@Composable
private fun SpecialKeyReorderBar(
    picked: Boolean,
    onDone: () -> Unit,
    doneFocusModifier: Modifier,
    doneFocusRequester: FocusRequester
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(GameMenuDimens.compact),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SpecialKeyToolbarChip(
            label = stringResource(R.string.special_key_action_done),
            onClick = onDone,
            emphasized = true,
            modifier = Modifier
                .focusRequester(doneFocusRequester)
                .then(doneFocusModifier)
        )
        Text(
            text = stringResource(
                if (picked) R.string.special_key_reorder_picked_hint
                else R.string.special_key_reorder_hint
            ),
            color = colorResource(R.color.game_menu_text_secondary),
            fontSize = 10.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SpecialKeyToolbarChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    destructive: Boolean = false
) {
    val shape = GameMenuControlShape
    val hapticFeedback = LocalGameMenuHapticFeedback.current
    val contentColor = if (destructive) {
        colorResource(R.color.game_menu_danger_text)
    } else {
        appAccentColor()
    }
    Text(
        text = label,
        color = contentColor,
        fontSize = 10.sp,
        fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        modifier = modifier
            .clip(shape)
            .background(contentColor.copy(alpha = if (emphasized) 0.18f else 0.08f))
            .border(GameMenuDimens.surfaceStroke, contentColor.copy(alpha = 0.22f), shape)
            .gamepadFocusOutline(shape)
            .clickable {
                hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    )
}

@Composable
private fun SpecialKeySelectBar(
    selectedCount: Int,
    totalCount: Int,
    onSelectAll: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
    barFocusModifier: Modifier,
    barFocusRequester: FocusRequester
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(GameMenuDimens.compact),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.special_key_selected_count, selectedCount),
            color = colorResource(R.color.game_menu_text_secondary),
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        SpecialKeyToolbarChip(
            label = stringResource(R.string.special_key_select_all),
            onClick = onSelectAll,
            modifier = Modifier
                .focusRequester(barFocusRequester)
                .then(barFocusModifier)
        )
        SpecialKeyToolbarChip(
            label = stringResource(R.string.special_key_action_delete),
            onClick = onDelete,
            destructive = true,
            emphasized = selectedCount > 0
        )
        SpecialKeyToolbarChip(
            label = stringResource(R.string.game_menu_cancel),
            onClick = onCancel
        )
    }
}

@Composable
private fun SpecialKeyEmptyHint() {
    Text(
        text = stringResource(R.string.special_key_empty_hint),
        color = colorResource(R.color.game_menu_text_secondary),
        fontSize = 11.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = GameMenuDimens.outer)
    )
}

@Composable
private fun SpecialKeyGrid(
    keys: List<CustomKeyData>,
    columns: Int,
    reorderMode: Boolean,
    pickedIndex: Int,
    selectMode: Boolean,
    checkedIndexes: Set<Int>,
    onTileKey: (Int, KeyEvent) -> Boolean,
    onTileClick: (Int) -> Unit,
    onTileLongClick: (Int) -> Unit,
    onPick: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onDragEnd: () -> Unit
) {
    var gridSize by remember { mutableStateOf(IntSize.Zero) }
    var dragActive by remember { mutableStateOf(false) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    val tileFocusRequesters = remember(keys.size) {
        List(keys.size.coerceAtLeast(1)) { FocusRequester() }
    }
    val latestPickedIndex by rememberUpdatedState(pickedIndex)
    val latestMove by rememberUpdatedState(onMove)
    val latestDragEnd by rememberUpdatedState(onDragEnd)
    val density = LocalDensity.current
    val spacingPx = with(density) { GameMenuDimens.tight.toPx() }
    val tileHeightPx = with(density) { TILE_HEIGHT.toPx() }
    val pitchX = if (columns > 0 && gridSize.width > 0) {
        (gridSize.width - spacingPx * (columns - 1)) / columns
    } else {
        0f
    }
    val pitchY = tileHeightPx + spacingPx

    // 手柄排序：移动后焦点跟随选中项，避免焦点环与高亮项分离。
    LaunchedEffect(pickedIndex, reorderMode) {
        if (!reorderMode || dragActive) return@LaunchedEffect
        if (pickedIndex !in keys.indices) return@LaunchedEffect
        runCatching { tileFocusRequesters[pickedIndex].requestFocus() }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { gridSize = it.size },
        verticalArrangement = Arrangement.spacedBy(GameMenuDimens.tight)
    ) {
        keys.chunked(columns).forEachIndexed { rowIndex, rowKeys ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(GameMenuDimens.tight)
            ) {
                rowKeys.forEachIndexed { columnIndex, key ->
                    val index = rowIndex * columns + columnIndex
                    val isDragged = dragActive && latestPickedIndex == index
                    SpecialKeyTile(
                        key = key,
                        picked = pickedIndex == index,
                        reorderMode = reorderMode,
                        selectMode = selectMode,
                        checked = index in checkedIndexes,
                        dragged = isDragged,
                        dragOffset = dragOffset,
                        onKeyEvent = { event -> onTileKey(index, event) },
                        onClick = { onTileClick(index) },
                        onLongClick = { onTileLongClick(index) },
                        onDragStart = {
                            dragActive = true
                            dragOffset = Offset.Zero
                            onPick(index)
                        },
                        onDrag = { amount ->
                            dragOffset += amount
                            if (pitchX > 0f && pitchY > 0f) {
                                val rowDelta = (dragOffset.y / pitchY).roundToInt()
                                val columnDelta = (dragOffset.x / pitchX).roundToInt()
                                if (rowDelta != 0 || columnDelta != 0) {
                                    val target = specialKeyDragTarget(
                                        startIndex = latestPickedIndex,
                                        itemCount = keys.size,
                                        columnCount = columns,
                                        rowDelta = rowDelta,
                                        columnDelta = columnDelta
                                    )
                                    if (target != latestPickedIndex) {
                                        dragOffset -= Offset(
                                            columnDelta * pitchX,
                                            rowDelta * pitchY
                                        )
                                        latestMove(latestPickedIndex, target)
                                    }
                                }
                            }
                        },
                        onDragFinished = {
                            dragActive = false
                            dragOffset = Offset.Zero
                            latestDragEnd()
                        },
                        tileFocusRequester = tileFocusRequesters[index],
                        modifier = Modifier.weight(1f)
                    )
                }
                repeat(columns - rowKeys.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpecialKeyTile(
    key: CustomKeyData,
    picked: Boolean,
    reorderMode: Boolean,
    selectMode: Boolean,
    checked: Boolean,
    dragged: Boolean,
    dragOffset: Offset,
    onKeyEvent: (KeyEvent) -> Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragFinished: () -> Unit,
    tileFocusRequester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val hapticFeedback = LocalGameMenuHapticFeedback.current
    val shape = GameMenuControlShape
    val borderColor = when {
        picked || checked -> appAccentColor()
        reorderMode || selectMode -> appAccentColor().copy(alpha = 0.40f)
        else -> appAccentColor().copy(alpha = 0.16f)
    }
    val primary = SpecialKeyLabeler.primaryLabel(key)
    val secondary = SpecialKeyLabeler.secondaryLabel(key)
    val interactionModifier = if (reorderMode) {
        Modifier
            .focusRequester(tileFocusRequester)
            .focusable()
            .onKeyEvent(onKeyEvent)
            .pointerInput(reorderMode) {
                detectTapGestures(
                    onTap = {
                        hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onClick()
                    }
                )
            }
            .pointerInput(reorderMode) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onDragStart()
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount)
                    },
                    onDragEnd = { onDragFinished() },
                    onDragCancel = { onDragFinished() }
                )
            }
    } else if (selectMode) {
        Modifier
            .focusable()
            .onKeyEvent(onKeyEvent)
            .pointerInput(selectMode) {
                detectTapGestures(
                    onTap = {
                        hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onClick()
                    },
                    onLongPress = {
                        hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onClick()
                    }
                )
            }
    } else {
        Modifier
            .onKeyEvent(onKeyEvent)
            .combinedClickable(
                onClick = {
                    hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onClick()
                },
                onLongClick = {
                    hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onLongClick()
                }
            )
    }
    Box(
        modifier = modifier
            .height(TILE_HEIGHT)
            .graphicsLayer {
                translationX = if (dragged) dragOffset.x else 0f
                translationY = if (dragged) dragOffset.y else 0f
                scaleX = if (dragged || picked) 1.03f else 1f
                scaleY = if (dragged || picked) 1.03f else 1f
            }
            .clip(shape)
            .background(appAccentColor().copy(alpha = if (picked || checked) 0.16f else 0.07f))
            .gamepadFocusOutline(shape)
            .then(interactionModifier)
            .border(GameMenuDimens.surfaceStroke, borderColor, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(verticalArrangement = Arrangement.Center) {
            Text(
                text = primary,
                color = colorResource(R.color.game_menu_text_primary),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (secondary != null) {
                Text(
                    text = secondary,
                    color = colorResource(R.color.game_menu_text_secondary),
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (checked) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(appAccentColor()),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "✓",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
