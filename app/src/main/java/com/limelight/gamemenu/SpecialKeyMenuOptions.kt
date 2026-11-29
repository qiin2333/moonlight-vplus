package com.limelight.gamemenu

import com.limelight.CustomKeyData

internal const val SPECIAL_KEY_ADD_FOCUS_KEY = "special-key-add"

internal fun buildSpecialKeyMenuOptions(
    keys: List<CustomKeyData>,
    onSend: (ShortArray) -> Unit,
): List<GameMenu.MenuOption> = buildList {
    keys.forEachIndexed { index, key ->
        add(GameMenu.MenuOption(
            label = key.name,
            isWithGameFocus = false,
            runnable = Runnable { onSend(key.keys) },
            iconKey = null,
            isShowIcon = false,
            isKeepDialog = true,
            focusKey = "special-key-$index"
        ))
    }
}
