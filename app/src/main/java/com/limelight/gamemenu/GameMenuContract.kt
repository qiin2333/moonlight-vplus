package com.limelight.gamemenu

import androidx.annotation.DrawableRes
import com.limelight.CustomKeyData

internal data class GameMenuQuickAction(
    val id: String,
    val label: String,
    @param:DrawableRes val iconRes: Int,
    val iconText: String? = null,
    val enabled: Boolean = true
)

internal data class GameMenuOpacityAnchor(
    val centerX: Int,
    val bottomY: Int
)

internal data class DesktopMouseSpeedState(val percent: Int, val enabled: Boolean)

internal data class GameMenuComposeUiState(
    val title: String,
    val options: List<GameMenu.MenuOption>,
    val superOptions: List<GameMenu.MenuOption>,
    val appName: String,
    val crownToggleText: String,
    val gameMenuOpacity: Int,
    val deviceQuickOptions: List<GameMenu.MenuOption>,
    val quickActions: List<GameMenuQuickAction>,
    val visibleCards: GameMenuVisibleCards,
    val bitrate: BitrateCardState,
    val audioHaptics: AudioHapticsCardState,
    val waveformHaptics: WaveformHapticsCardState,
    val gyro: GyroCardState,
    val touchPointerSensitivity: TouchPointerSensitivityState,
    val customKeys: List<CustomKeyData>,
    val microphone: MicrophoneMenuState = MicrophoneMenuState(),
    val restoreMicrophoneEntry: Boolean = false,
    val touchpadSensitivity: TouchpadSensitivityState = TouchpadSensitivityState(),
    val desktopMouseSpeed: DesktopMouseSpeedState? = null,
    val quickEditMode: Boolean = false,
    val specialKeyReorderMode: Boolean = false,
    val specialKeyPickedIndex: Int = -1,
    val specialKeySelectMode: Boolean = false,
    val specialKeyCheckedIndexes: Set<Int> = emptySet(),
    val usbForwardingEnabled: Boolean = false,
    val isSubmenu: Boolean = false,
    val pageLayout: GameMenuPageLayout = GameMenuPageLayout.STANDARD,
    val pageGeneration: Int = 0,
    val pageFocusRequest: Int = 0,
    val initialFocusOptionKey: String? = null,
    val controllerNavigationActive: Boolean = false
)

internal enum class GameMenuPageLayout {
    STANDARD,
    SPECIAL_KEYS,
    TOUCH_MODE,
    MICROPHONE,
    PERF_OVERLAY,
    PERF_METRICS
}

/** 特殊按键矩阵面板与 GameMenu 之间的事件契约。 */
internal data class SpecialKeyPanelCallbacks(
    val onSend: (Int) -> Unit = {},
    val onAdd: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onEdit: (Int) -> Unit = {},
    val onReorderToggle: () -> Unit = {},
    val onPick: (Int) -> Unit = {},
    val onMove: (Int, Int) -> Unit = { _, _ -> },
    val onTileTap: (Int) -> Unit = {},
    val onSelectToggle: () -> Unit = {},
    val onCheck: (Int) -> Unit = {},
    val onSelectAll: () -> Unit = {},
    val onDeleteChecked: () -> Unit = {},
    val onRemoveKey: (Int) -> Unit = {},
    val onDragCommit: () -> Unit = {},
    val onImport: () -> Unit = {},
    val onShare: () -> Unit = {}
)

enum class GameMenuOptionPresentation {
    DEFAULT,
    PRIMARY_MODE,
    COMPATIBLE_ACTION
}

internal fun gameMenuChildDialogOption(
    label: String,
    action: Runnable,
    focusKey: String? = null
) = GameMenu.MenuOption(
    label = label,
    isWithGameFocus = false,
    runnable = action,
    iconKey = null,
    isShowIcon = false,
    isKeepDialog = true,
    focusKey = focusKey
)

internal fun threeFingerPanZoomOption(
    label: String,
    checked: Boolean,
    toggle: Runnable,
    reset: Runnable,
    resetContentDescription: String
) = GameMenu.MenuOption(
    label = label,
    isWithGameFocus = false,
    runnable = toggle,
    iconKey = "game_menu_enable_three_finger_pan_zoom",
    isShowIcon = true,
    isKeepDialog = true,
    inlineControl = GameMenu.InlineControl.ResetToggle(
        checked = checked,
        toggleAction = toggle,
        resetAction = reset,
        resetContentDescription = resetContentDescription
    ),
    presentation = GameMenuOptionPresentation.COMPATIBLE_ACTION
)

internal class GameMenuGuideDismissController {
    private var dismissAction: (() -> Unit)? = null

    fun register(action: () -> Unit) {
        dismissAction = action
    }

    fun clear() {
        dismissAction = null
    }

    fun dismissIfShowing(): Boolean {
        val action = dismissAction ?: return false
        dismissAction = null
        action()
        return true
    }
}

internal data class GameMenuVisibleCards(
    val bitrate: Boolean,
    val display: Boolean,
    val audioHaptics: Boolean,
    val gyro: Boolean,
    val shortcuts: Boolean,
    val waveformHaptics: Boolean
)

internal data class GameMenuCallbacks(
    val onDismiss: () -> Unit,
    val onUsbDevices: () -> Unit = {},
    val onHapticFeedback: (Int) -> Unit,
    val iconForOption: (String?) -> Int,
    val onBack: () -> Unit,
    val onCrownToggle: () -> Unit,
    val onEditOpacity: (GameMenuOpacityAnchor) -> Unit,
    val onOptionClick: (GameMenu.MenuOption) -> Unit,
    val onTouchInteraction: () -> Unit = {},
    val onInlineToggle: (GameMenu.InlineControl.Toggle) -> Unit,
    val onSegmentClick: (GameMenu.SegmentOption) -> Unit,
    val onEmptySuperCommandClick: () -> Unit,
    val onQuickAction: (String) -> Unit,
    val onToggleQuickEdit: () -> Unit,
    val onAddQuickAction: () -> Unit,
    val onRemoveQuickAction: (String) -> Unit,
    val onMoveQuickAction: (String, String) -> Unit,
    val onEditCards: () -> Unit,
    val onBitrateProgress: (Float) -> Boolean,
    val onBitrateApply: () -> Unit,
    val onBitrateAdaptive: (Boolean) -> Unit,
    val onAbrMode: (String) -> Unit,
    val onBitrateHapticMode: () -> Unit,
    val onDisplaySettingsInfo: () -> Unit = {},
    val onAdaptiveBitrateInfo: () -> Unit = {},
    val onOpenResolutionSheet: () -> Unit = {},
    val onOpenFrameRateSheet: () -> Unit = {},
    val onOpenScreenModeSheet: () -> Unit = {},
    val onSetDisplayScale: (Int) -> Unit = {},
    val onRefreshDisplayScale: () -> Unit = {},
    val onAudioHapticsEnabled: (Boolean) -> Unit,
    val onAudioHapticsStrength: (Float) -> Boolean,
    val onAudioHapticsStrengthFinished: () -> Unit,
    val onAudioHapticsMode: (String) -> Unit,
    val onAudioHapticsScene: (Int) -> Unit,
    val onAudioHapticsReset: () -> Unit,
    val onGyroEnabled: (Boolean) -> Unit,
    val onGyroMouseMode: (Boolean) -> Unit,
    val onGyroActivationKey: () -> Unit,
    val onGyroSensitivity: (Float) -> Unit,
    val onGyroSensitivityFinished: () -> Unit,
    val onGyroInvertX: (Boolean) -> Unit,
    val onGyroInvertY: (Boolean) -> Unit,
    val onTouchPointerSensitivity: (Float) -> Boolean,
    val onTouchPointerSensitivityFinished: () -> Unit,
    val onSaveTouchPointerSensitivityPreset: () -> Unit,
    val onApplyTouchPointerSensitivityPreset: (String) -> Unit,
    val onManageTouchPointerSensitivityPresets: () -> Unit,
    val onCustomKey: (CustomKeyData) -> Unit,
    val onWaveformTest: (Int, Boolean) -> Unit = { _, _ -> },
    val onMicrophoneInput: (String) -> Unit = {},
    val onMicrophoneScrollReady: (((Float) -> Unit)?) -> Unit = {},
    val onTouchpadSensitivity: (TouchpadPresetField, Float) -> Boolean = { _, _ -> false },
    val onTouchpadSensitivityFinished: () -> Unit = {},
    val onDesktopMouseSpeed: (Int) -> Unit = {},
    val onDesktopMouseSpeedFinished: () -> Unit = {},
    val onSaveTouchpadPreset: () -> Unit = {},
    val onApplyTouchpadPreset: (String) -> Unit = {},
    val onManageTouchpadPresets: () -> Unit = {}
)
