package com.limelight.gamemenu

import com.limelight.CustomKeyData

internal const val SPECIAL_KEY_ADD_FOCUS_KEY = "special-key-add"

internal fun buildSpecialKeyMenuOptions(
    keys: List<CustomKeyData>,
    onItemClick: (Int) -> Unit,
): List<GameMenu.MenuOption> = buildList {
    keys.forEachIndexed { index, key ->
        add(GameMenu.MenuOption(
            label = key.name,
            isWithGameFocus = false,
            // 列表视图点击行为跟随模式：浏览=发送，编辑=打开编辑器。
            runnable = Runnable { onItemClick(index) },
            iconKey = null,
            isShowIcon = false,
            isKeepDialog = true,
            focusKey = "special-key-$index"
        ))
    }
}
