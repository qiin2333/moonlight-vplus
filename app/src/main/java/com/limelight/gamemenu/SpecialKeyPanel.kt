package com.limelight.gamemenu

import android.view.HapticFeedbackConstants
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import com.limelight.ui.expressivePressFeedback
import com.limelight.utils.KeyCodeMapper
import com.limelight.utils.appAccentColor
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 展示辅助：图块主标题 = 短标题 > 按键摘要 > 名称；副标题 = 名称。 */
internal object SpecialKeyLabeler {
    fun windowsHex(code: Short): String = String.format("0x%02X", code.toInt() and 0xFF)

    fun summary(keys: ShortArray): String {
        if (keys.isEmpty()) return ""
        return keys.joinToString("+") { code ->
            displayForWindowsCode(code)
        }
    }

    /** 面板展示统一左右修饰键为通用名（Ctrl/Shift/Alt/Win），编辑器仍保留精确键码。 */
    private fun displayForWindowsCode(code: Short): String {
        val name = KeyCodeMapper.displayNameForWindowsCode(windowsHex(code)) ?: windowsHex(code)
        return when (name) {
            "L-Shift", "R-Shift" -> "Shift"
            "L-Ctrl", "R-Ctrl" -> "Ctrl"
            "L-Alt", "R-Alt" -> "Alt"
            "L-Win", "R-Win" -> "Win"
            else -> name
        }
    }

    /** 语义名称：短标题优先，其次名称。真实组合固定由 secondaryLabel 展示。 */
    fun primaryLabel(key: CustomKeyData): String =
        key.shortLabel?.takeIf { it.isNotBlank() } ?: key.name

    /** 真实按键组合必须始终可见，避免短标题掩盖实际发送内容。 */
    fun secondaryLabel(key: CustomKeyData): String? =
        summary(key.keys).takeIf { it.isNotBlank() && it != primaryLabel(key) }

    /** 图块徽章字符：优先展示组合中的修饰键，否则用键盘图形。 */
    fun glyphFor(keys: ShortArray): String {
        keys.forEach { code ->
            when (code.toInt() and 0xFF) {
                0xA0, 0xA1, 0x10 -> return "⇧"
                0xA2, 0xA3, 0x11 -> return "⌃"
                0xA4, 0xA5, 0x12 -> return "⌥"
                0x5B, 0x5C -> return "⊞"
            }
        }
        return "⌨"
    }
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

/**
 * 编辑合并策略：无法反查的原始键码按原相对位置保留（通常是修饰键），
 * 可映射部分整体替换为用户新选的序列，保证编辑不会静默丢失原始键码。
 */
internal fun mergeUnmappedKeyCodes(original: ShortArray, newList: List<String>): ShortArray {
    val newCodes = newList.map { it.substring(2).toInt(16).toShort() }
    val isMappable: (Short) -> Boolean = { code ->
        KeyCodeMapper.androidKeyCodeForWindowsCode(SpecialKeyLabeler.windowsHex(code)) != null
    }
    val result = mutableListOf<Short>()
    var newInserted = false
    for (code in original) {
        if (isMappable(code)) {
            if (!newInserted) {
                result.addAll(newCodes)
                newInserted = true
            }
        } else {
            result.add(code)
        }
    }
    if (!newInserted) result.addAll(newCodes)
    return result.toShortArray()
}

private val TILE_HEIGHT = 64.dp
private val TILE_MEDALLION = 34.dp
private const val DRAG_SCALE = 1.05f
private const val SLIDE_MILLIS = 170

internal const val SPECIAL_KEY_ADD_FOCUS_KEY = "special-key-add"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpecialKeyPanel(
    state: GameMenuComposeUiState,
    specialKeys: SpecialKeyPanelCallbacks,
    initialFocusRequester: FocusRequester,
    initialFocusModifier: Modifier,
    modifier: Modifier = Modifier
) {
    var gridMode by rememberSaveable { mutableStateOf(true) }
    val keys = state.customKeys
    val editMode = state.specialKeyReorderMode
    val selectMode = state.specialKeySelectMode
    val checkedIndexes = state.specialKeyCheckedIndexes
    val scrollState = rememberScrollState()
    var viewportHeightPx by remember { mutableStateOf(0) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = specialKeyColumnCount(
            widthDp = maxWidth.value.toInt(),
            itemCount = keys.size
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { viewportHeightPx = it.height }
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(GameMenuDimens.section)
        ) {
            when {
                editMode -> SpecialKeyEditBar(
                    picked = state.specialKeyPickedIndex >= 0,
                    gridMode = gridMode,
                    onDone = specialKeys.onReorderToggle,
                    onBatchDelete = specialKeys.onSelectToggle,
                    barFocusModifier = initialFocusModifier,
                    barFocusRequester = initialFocusRequester
                )
                selectMode -> SpecialKeySelectBar(
                    selectedCount = checkedIndexes.size,
                    onSelectAll = specialKeys.onSelectAll,
                    onDelete = specialKeys.onDeleteChecked,
                    onCancel = specialKeys.onSelectToggle,
                    barFocusModifier = initialFocusModifier,
                    barFocusRequester = initialFocusRequester
                )
                else -> SpecialKeyToolbar(
                    gridMode = gridMode,
                    hasKeys = keys.isNotEmpty(),
                    initialFocusModifier = initialFocusModifier,
                    initialFocusRequester = initialFocusRequester,
                    onViewModeToggle = { gridMode = !gridMode },
                    onAdd = specialKeys.onAdd,
                    onEdit = specialKeys.onReorderToggle,
                    onImport = specialKeys.onImport,
                    onShare = specialKeys.onShare
                )
            }

            when {
                keys.isEmpty() -> SpecialKeyEmptyHint()
                gridMode -> SpecialKeyGrid(
                    keys = keys,
                    columns = columns,
                    editMode = editMode,
                    selectMode = selectMode,
                    pickedIndex = state.specialKeyPickedIndex,
                    checkedIndexes = checkedIndexes,
                    initialFocusRequester = initialFocusRequester,
                    scrollState = scrollState,
                    viewportHeightPx = viewportHeightPx,
                    onTileKey = specialKeysTileKeyHandler(
                        itemCount = keys.size,
                        columns = columns,
                        editMode = editMode,
                        selectMode = selectMode,
                        pickedIndex = state.specialKeyPickedIndex,
                        specialKeys = specialKeys
                    ),
                    onTileClick = { index ->
                        when {
                            editMode -> specialKeys.onEdit(index)
                            selectMode -> specialKeys.onCheck(index)
                            else -> specialKeys.onSend(index)
                        }
                    },
                    onRemoveBadge = specialKeys.onRemoveKey,
                    onPick = specialKeys.onPick,
                    onMove = specialKeys.onMove,
                    onDragEnd = { specialKeys.onDragCommit() }
                )
                else -> SpecialKeyGrid(
                    keys = keys,
                    columns = 1,
                    editMode = editMode,
                    selectMode = selectMode,
                    pickedIndex = state.specialKeyPickedIndex,
                    checkedIndexes = checkedIndexes,
                    initialFocusRequester = initialFocusRequester,
                    scrollState = scrollState,
                    viewportHeightPx = viewportHeightPx,
                    onTileKey = specialKeysTileKeyHandler(
                        itemCount = keys.size,
                        columns = 1,
                        editMode = editMode,
                        selectMode = selectMode,
                        pickedIndex = state.specialKeyPickedIndex,
                        specialKeys = specialKeys
                    ),
                    onTileClick = { index ->
                        when {
                            editMode -> specialKeys.onEdit(index)
                            selectMode -> specialKeys.onCheck(index)
                            else -> specialKeys.onSend(index)
                        }
                    },
                    onRemoveBadge = specialKeys.onRemoveKey,
                    onPick = specialKeys.onPick,
                    onMove = specialKeys.onMove,
                    onDragEnd = { specialKeys.onDragCommit() }
                )
            }
        }
    }
}

private fun specialKeysTileKeyHandler(
    itemCount: Int,
    columns: Int,
    editMode: Boolean,
    selectMode: Boolean,
    pickedIndex: Int,
    specialKeys: SpecialKeyPanelCallbacks
): (Int, KeyEvent) -> Boolean {
    return handler@{ index: Int, event ->
        val keyCode = event.nativeKeyEvent.keyCode
        if (editMode) {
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
                AndroidKeyEvent.KEYCODE_MENU -> {
                    if (event.type == KeyEventType.KeyUp) specialKeys.onEdit(index)
                    true
                }
                else -> false
            }
        } else if (selectMode) {
            when (keyCode) {
                AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                AndroidKeyEvent.KEYCODE_ENTER,
                AndroidKeyEvent.KEYCODE_NUMPAD_ENTER,
                AndroidKeyEvent.KEYCODE_MENU -> {
                    if (event.type == KeyEventType.KeyUp) specialKeys.onCheck(index)
                    true
                }
                else -> false
            }
        } else {
            when (keyCode) {
                AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                AndroidKeyEvent.KEYCODE_ENTER,
                AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.type == KeyEventType.KeyUp) specialKeys.onSend(index)
                    true
                }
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
    initialFocusRequester: FocusRequester,
    onViewModeToggle: () -> Unit,
    onAdd: () -> Unit,
    onEdit: () -> Unit,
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
                .then(
                    if (!hasKeys) {
                        Modifier.focusRequester(initialFocusRequester)
                    } else {
                        Modifier
                    }
                )
                .then(initialFocusModifier)
        )
        if (hasKeys) {
            SpecialKeyToolbarChip(
                label = stringResource(R.string.special_key_action_edit),
                onClick = onEdit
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
private fun SpecialKeyEditBar(
    picked: Boolean,
    gridMode: Boolean,
    onDone: () -> Unit,
    onBatchDelete: () -> Unit,
    barFocusModifier: Modifier,
    barFocusRequester: FocusRequester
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
                .focusRequester(barFocusRequester)
                .then(barFocusModifier)
        )
        // 批量删除依赖矩阵勾选手势，仅矩阵视图提供；列表用单行移除。
        if (gridMode) {
            SpecialKeyToolbarChip(
                label = stringResource(R.string.special_key_action_delete),
                onClick = onBatchDelete,
                destructive = true
            )
            Text(
                text = stringResource(
                    if (picked) R.string.special_key_reorder_picked_hint
                    else R.string.special_key_edit_mode_hint
                ),
                color = colorResource(R.color.game_menu_text_secondary),
                fontSize = 10.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        } else {
            Text(
                text = stringResource(R.string.special_key_edit_mode_hint),
                color = colorResource(R.color.game_menu_text_secondary),
                fontSize = 10.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SpecialKeySelectBar(
    selectedCount: Int,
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
private fun SpecialKeyToolbarChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    destructive: Boolean = false
) {
    val shape = GameMenuControlShape
    val hapticFeedback = LocalGameMenuHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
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
            .expressivePressFeedback(interaction, enabled = true)
            .clickable(interactionSource = interaction, indication = null) {
                hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    )
}

@Composable
private fun SpecialKeyEmptyHint() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = GameMenuDimens.outer * 2),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(GameMenuDimens.section)
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(GameMenuControlShape)
                .background(appAccentColor().copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "⌨",
                color = appAccentColor(),
                fontSize = 24.sp
            )
        }
        Text(
            text = stringResource(R.string.special_key_empty_hint),
            color = colorResource(R.color.game_menu_text_secondary),
            fontSize = 11.sp
        )
    }
}

@Composable
private fun SpecialKeyGrid(
    keys: List<CustomKeyData>,
    columns: Int,
    editMode: Boolean,
    selectMode: Boolean,
    pickedIndex: Int,
    checkedIndexes: Set<Int>,
    initialFocusRequester: FocusRequester,
    scrollState: androidx.compose.foundation.ScrollState,
    viewportHeightPx: Int,
    onTileKey: (Int, KeyEvent) -> Boolean,
    onTileClick: (Int) -> Unit,
    onRemoveBadge: (Int) -> Unit,
    onPick: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onDragEnd: () -> Unit
) {
    var gridSize by remember { mutableStateOf(IntSize.Zero) }
    var gridTopPx by remember { mutableStateOf(0f) }
    var dragActive by remember { mutableStateOf(false) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    val tileFocusRequesters = remember(keys.size) {
        List(keys.size.coerceAtLeast(1)) { FocusRequester() }
    }
    val slideAnims = remember {
        mutableMapOf<Int, Animatable<Offset, AnimationVector2D>>()
    }
    val scope = rememberCoroutineScope()
    val latestPickedIndex by rememberUpdatedState(pickedIndex)
    val latestMove by rememberUpdatedState(onMove)
    val latestDragEnd by rememberUpdatedState(onDragEnd)
    val latestItemCount by rememberUpdatedState(keys.size)
    val density = LocalDensity.current
    val spacingPx = with(density) { GameMenuDimens.tight.toPx() }
    val tileHeightPx = with(density) { TILE_HEIGHT.toPx() }
    val pitchX = if (columns > 0 && gridSize.width > 0) {
        (gridSize.width - spacingPx * (columns - 1)) / columns
    } else {
        0f
    }
    val pitchY = tileHeightPx + spacingPx

    fun cellTopLeft(index: Int): Offset =
        Offset((index % columns) * pitchX, (index / columns) * pitchY)

    fun queueSlide(position: Int, fromCell: Int) {
        if (position == fromCell || pitchX <= 0f) return
        val delta = cellTopLeft(fromCell) - cellTopLeft(position)
        val anim = slideAnims.getOrPut(position) {
            Animatable(Offset.Zero, Offset.VectorConverter)
        }
        scope.launch {
            anim.snapTo(delta)
            anim.animateTo(Offset.Zero, tween(SLIDE_MILLIS, easing = FastOutSlowInEasing))
        }
    }

    // 换位后，被挤开的邻居图块平滑滑动到新位置（拖拽中的图块跟随手指除外）。
    fun animateNeighbors(from: Int, to: Int) {
        if (from == to) return
        if (from < to) {
            for (p in from until to) queueSlide(p, p + 1)
        } else {
            for (p in (to + 1)..from) queueSlide(p, p - 1)
        }
    }

    fun moveDragged(from: Int, to: Int) {
        if (to == from) return
        animateNeighbors(from, to)
        latestMove(from, to)
    }

    // 手柄排序：移动后焦点跟随选中项，避免焦点环与高亮项分离。
    LaunchedEffect(pickedIndex, editMode) {
        if (!editMode || dragActive) return@LaunchedEffect
        if (pickedIndex !in keys.indices) return@LaunchedEffect
        runCatching { tileFocusRequesters[pickedIndex].requestFocus() }
    }

    // 拖拽靠近面板上下边缘时自动滚动（单层滚动，速度随深入程度加快）。
    LaunchedEffect(dragActive) {
        if (!dragActive || viewportHeightPx <= 0) return@LaunchedEffect
        val edge = with(density) { 44.dp.toPx() }
        val slow = with(density) { 8.dp.toPx() }
        val fast = with(density) { 16.dp.toPx() }
        while (true) {
            val picked = latestPickedIndex
            if (picked !in keys.indices) break
            val pointerY = gridTopPx +
                cellTopLeft(picked).y + dragOffset.y + tileHeightPx / 2f
            val top = scrollState.value
            val bottom = scrollState.value + viewportHeightPx
            val delta = when {
                pointerY < top + edge ->
                    -(if (pointerY < top + edge / 2f) fast else slow)
                pointerY > bottom - edge ->
                    if (pointerY > bottom - edge / 2f) fast else slow
                else -> 0f
            }
            if (delta != 0f) {
                val applied = scrollState.dispatchRawDelta(delta)
                dragOffset += Offset(0f, applied)
            }
            withFrameNanos { }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                gridSize = coordinates.size
                gridTopPx = coordinates.positionInParent().y
            },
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
                        editMode = editMode,
                        selectMode = selectMode,
                        checked = index in checkedIndexes,
                        dragged = isDragged,
                        dragOffset = dragOffset,
                        slide = slideAnims[index],
                        initialFocusRequester = initialFocusRequester,
                        attachInitialFocus = index == 0 && !editMode && !selectMode,
                        onKeyEvent = { event -> onTileKey(index, event) },
                        onClick = { onTileClick(index) },
                        onRemoveBadge = { onRemoveBadge(index) },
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
                                        itemCount = latestItemCount,
                                        columnCount = columns,
                                        rowDelta = rowDelta,
                                        columnDelta = columnDelta
                                    )
                                    if (target != latestPickedIndex) {
                                        // 补偿量必须使用实际落点的行列位移：
                                        // 请求位移在边界处会被钳制，直接使用会导致图块偏移。
                                        val from = latestPickedIndex
                                        val rowShift = target / columns - from / columns
                                        val columnShift = target % columns - from % columns
                                        dragOffset -= Offset(
                                            columnShift * pitchX,
                                            rowShift * pitchY
                                        )
                                        moveDragged(from, target)
                                    }
                                }
                            }
                        },
                        onDragFinished = {
                            dragActive = false
                            scope.launch {
                                val start = dragOffset
                                if (start != Offset.Zero) {
                                    animate(0f, 1f) { fraction, _ ->
                                        dragOffset = start * (1f - fraction)
                                    }
                                }
                                latestDragEnd()
                            }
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

@Composable
private fun SpecialKeyTile(
    key: CustomKeyData,
    picked: Boolean,
    editMode: Boolean,
    selectMode: Boolean,
    checked: Boolean,
    dragged: Boolean,
    dragOffset: Offset,
    slide: Animatable<Offset, AnimationVector2D>?,
    initialFocusRequester: FocusRequester,
    attachInitialFocus: Boolean,
    onKeyEvent: (KeyEvent) -> Boolean,
    onClick: () -> Unit,
    onRemoveBadge: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragFinished: () -> Unit,
    tileFocusRequester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val hapticFeedback = LocalGameMenuHapticFeedback.current
    val shape = GameMenuControlShape
    val interaction = remember { MutableInteractionSource() }
    val highlight = picked || checked
    val borderColor = when {
        highlight -> appAccentColor()
        editMode || selectMode -> appAccentColor().copy(alpha = 0.40f)
        else -> appAccentColor().copy(alpha = 0.16f)
    }
    val primary = SpecialKeyLabeler.primaryLabel(key)
    val secondary = SpecialKeyLabeler.secondaryLabel(key)
    val removeBadgeLabel = stringResource(R.string.special_key_remove_badge)

    val interactionModifier = when {
        selectMode -> Modifier
            .focusable(interactionSource = interaction)
            .onKeyEvent(onKeyEvent)
            .pointerInput(selectMode) {
                detectTapGestures(
                    onPress = { offset ->
                        val press = PressInteraction.Press(offset)
                        interaction.tryEmit(press)
                        try { awaitRelease() } finally {
                            interaction.tryEmit(PressInteraction.Release(press))
                        }
                    },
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
        editMode -> Modifier
            .focusRequester(tileFocusRequester)
            .focusable(interactionSource = interaction)
            .onKeyEvent(onKeyEvent)
            .pointerInput(editMode) {
                detectTapGestures(
                    onPress = { offset ->
                        val press = PressInteraction.Press(offset)
                        interaction.tryEmit(press)
                        try { awaitRelease() } finally {
                            interaction.tryEmit(PressInteraction.Release(press))
                        }
                    },
                    onTap = {
                        hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onClick()
                    }
                )
            }
            .pointerInput(editMode) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        hapticFeedback(HapticFeedbackConstants.LONG_PRESS)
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
        else -> Modifier
            .then(
                if (attachInitialFocus) {
                    Modifier.focusRequester(initialFocusRequester)
                } else {
                    Modifier
                }
            )
            .focusable(interactionSource = interaction)
            .onKeyEvent(onKeyEvent)
            .pointerInput(true) {
                detectTapGestures(
                    onPress = { offset ->
                        val press = PressInteraction.Press(offset)
                        interaction.tryEmit(press)
                        try { awaitRelease() } finally {
                            interaction.tryEmit(PressInteraction.Release(press))
                        }
                    },
                    onTap = {
                        hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onClick()
                    }
                )
            }
    }

    Box(
        modifier = modifier
            .height(TILE_HEIGHT)
            .shadow(
                elevation = if (dragged) 12.dp else 0.dp,
                shape = shape,
                clip = false
            )
            .graphicsLayer {
                val follow = if (dragged) dragOffset else (slide?.value ?: Offset.Zero)
                translationX = follow.x
                translationY = follow.y
                val scale = when {
                    dragged -> DRAG_SCALE
                    highlight -> 1.02f
                    else -> 1f
                }
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(appAccentColor().copy(alpha = if (highlight) 0.16f else 0.07f))
            .gamepadFocusOutline(shape)
            .then(interactionModifier)
            .semantics {
                role = Role.Button
                contentDescription = if (secondary != null) {
                    "$primary，$secondary"
                } else {
                    primary
                }
            }
            .border(GameMenuDimens.surfaceStroke, borderColor, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(GameMenuDimens.compact)
        ) {
            Box(
                modifier = Modifier
                    .size(TILE_MEDALLION)
                    .clip(GameMenuControlShape)
                    .background(appAccentColor().copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = SpecialKeyLabeler.glyphFor(key.keys),
                    color = appAccentColor(),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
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
                // 设置了短标题时，保留用户命名的原始名称作为第三行。
                if (secondary != null && key.shortLabel?.takeIf { it.isNotBlank() } != null) {
                    Text(
                        text = key.name,
                        color = colorResource(R.color.game_menu_text_secondary),
                        fontSize = 9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (editMode) {
                // 44dp 触控高度 + 40dp 触控宽度，视觉圆点仅 24dp，满足最小触控面积。
                Box(
                    modifier = Modifier
                        .size(width = 40.dp, height = 44.dp)
                        .clickable {
                            hapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onRemoveBadge()
                        }
                        .semantics { contentDescription = removeBadgeLabel },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(
                                colorResource(R.color.game_menu_danger_text).copy(alpha = 0.16f)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "−",
                            color = colorResource(R.color.game_menu_danger_text),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            } else if (checked) {
                Spacer(modifier = Modifier.width(18.dp))
            }
        }
        if (checked) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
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
