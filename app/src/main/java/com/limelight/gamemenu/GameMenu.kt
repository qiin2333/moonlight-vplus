package com.limelight.gamemenu

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentValues
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.Gravity
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.net.Uri
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.doOnLayout
import androidx.preference.PreferenceManager
import com.google.gson.JsonArray
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.integration.android.IntentIntegrator
import com.google.zxing.qrcode.QRCodeWriter
import com.limelight.CustomKeyData
import com.limelight.CustomKeyRepository
import com.limelight.Game
import com.limelight.LimeLog
import com.limelight.QuickActionRegistry
import com.limelight.R
import com.limelight.StreamActionExecutor
import com.limelight.binding.input.GameInputDevice
import com.limelight.binding.input.MenuAxisNavigationState
import com.limelight.binding.input.advance_setting.KeyboardKeyPickerController
import com.limelight.binding.input.advance_setting.config.PageConfigController
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.http.NvApp
import com.limelight.perfhud.PerfHudDensity
import com.limelight.preferences.CustomFrameRatesStore
import com.limelight.preferences.PerfOverlayDisplayItemsPreference
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.preferences.MouseCaptureMode
import com.limelight.preferences.TouchModePreset
import com.limelight.ui.UiDismissKeyHandler
import com.limelight.ui.isGamepadNavigationSource
import com.limelight.ui.showAppInfoSheet
import com.limelight.utils.AppActionSheet
import com.limelight.utils.AppDialogStyler
import com.limelight.utils.KeyCodeMapper
import com.limelight.utils.UiHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque

/** Int → Short 快捷转换 */
private fun Int.s(): Short = this.toShort()

// Diagonal D-pad key codes were added in API 24. Keep protocol values for minSdk 22.
internal const val GAME_MENU_KEYCODE_DPAD_UP_LEFT = 268
internal const val GAME_MENU_KEYCODE_DPAD_UP_RIGHT = 269
internal const val GAME_MENU_KEYCODE_DPAD_DOWN_LEFT = 270
internal const val GAME_MENU_KEYCODE_DPAD_DOWN_RIGHT = 271

internal const val PERF_ENTRY_FOCUS_KEY = "perf_entry"
internal const val FRAMEGEN_ENTRY_FOCUS_KEY = "framegen_mode_entry"
internal const val PERF_STYLE_FOCUS_KEY = "perf_style"
internal const val PERF_MODE_FOCUS_KEY = "perf_mode"
internal const val PERF_METRICS_FOCUS_KEY = "perf_metrics"
internal const val PERF_POSITION_RESET_FOCUS_KEY = "perf_position_reset"

internal fun GameMenuPageLayout.isPerformancePage(): Boolean =
    this == GameMenuPageLayout.PERF_OVERLAY ||
    this == GameMenuPageLayout.PERF_METRICS

internal fun performancePageFocusKey(from: GameMenuPageLayout, to: GameMenuPageLayout): String? =
    when {
        from == GameMenuPageLayout.PERF_METRICS && to == GameMenuPageLayout.PERF_OVERLAY -> PERF_METRICS_FOCUS_KEY
        from == GameMenuPageLayout.PERF_OVERLAY && to == GameMenuPageLayout.STANDARD -> PERF_ENTRY_FOCUS_KEY
        to == GameMenuPageLayout.PERF_OVERLAY -> PERF_STYLE_FOCUS_KEY
        else -> null
    }

internal fun performanceMetricEntries(
    names: List<CharSequence>,
    values: List<CharSequence>,
    hasBattery: Boolean
): List<Pair<CharSequence, String>> = names.zip(values)
    .map { (name, value) -> name to value.toString() }
    .filter { (_, value) -> hasBattery || value != "battery" }

internal fun togglePerformanceMetric(current: Set<String>, value: String): Set<String> =
    if (value in current) current - value else current + value

internal fun mapGameMenuConfirmKeyCode(keyCode: Int): Int {
    return when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_DPAD_CENTER
        GAME_MENU_KEYCODE_DPAD_UP_LEFT,
        GAME_MENU_KEYCODE_DPAD_UP_RIGHT -> KeyEvent.KEYCODE_DPAD_UP
        GAME_MENU_KEYCODE_DPAD_DOWN_LEFT,
        GAME_MENU_KEYCODE_DPAD_DOWN_RIGHT -> KeyEvent.KEYCODE_DPAD_DOWN
        else -> keyCode
    }
}

internal fun isGameMenuNavigationKey(keyCode: Int): Boolean {
    return keyCode == KeyEvent.KEYCODE_DPAD_UP ||
        keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
        keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_UP_LEFT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_UP_RIGHT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_DOWN_LEFT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_DOWN_RIGHT ||
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == KeyEvent.KEYCODE_ENTER ||
        keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
        keyCode == KeyEvent.KEYCODE_BUTTON_A ||
        keyCode == KeyEvent.KEYCODE_TAB
}

internal fun resolveCustomKeyName(enteredName: String, selectedKeysName: String): String {
    return enteredName.trim().ifEmpty { selectedKeysName.trim() }
}

internal fun createGameMenuBackOption(
    label: String,
    focusKey: String? = null,
    onBack: () -> Unit
) = GameMenu.MenuOption(
    label = label,
    isWithGameFocus = false,
    runnable = Runnable(onBack),
    iconKey = null,
    isShowIcon = false,
    isKeepDialog = true,
    focusKey = focusKey
)

internal fun isGameMenuDirectionalKey(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_DPAD_UP ||
        keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
        keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_UP_LEFT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_UP_RIGHT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_DOWN_LEFT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_DOWN_RIGHT

internal fun shouldIgnoreGameMenuDirectionalRepeat(
    action: Int,
    repeatCount: Int,
    alreadyHeld: Boolean
): Boolean = action == KeyEvent.ACTION_DOWN && repeatCount > 0 && alreadyHeld

internal fun canActivateGameMenuAxisSource(
    activeSourceId: Int?,
    reportingSourceId: Int
): Boolean = activeSourceId == null || activeSourceId == reportingSourceId

private fun isGameMenuDiagonalKey(keyCode: Int): Boolean =
    keyCode == GAME_MENU_KEYCODE_DPAD_UP_LEFT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_UP_RIGHT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_DOWN_LEFT ||
        keyCode == GAME_MENU_KEYCODE_DPAD_DOWN_RIGHT

private fun mapGameMenuConfirmKeyEvent(event: KeyEvent): KeyEvent {
    val mappedKeyCode = mapGameMenuConfirmKeyCode(event.keyCode)
    return if (mappedKeyCode != event.keyCode) {
        KeyEvent(
            event.downTime,
            event.eventTime,
            event.action,
            mappedKeyCode,
            event.repeatCount,
            event.metaState,
            event.deviceId,
            event.scanCode,
            event.flags,
            event.source
        )
    } else {
        event
    }
}

/**
 * 提供游戏流媒体进行中的选项菜单
 * 在游戏活动中按返回键时显示
 */
class GameMenu(
    private val game: Game,
    private val app: NvApp,
    private val conn: NvConnection,
    private val device: GameInputDevice?,
    private val onDismiss: (GameMenu) -> Unit = {}
) {
    // 当前激活的对话框（如果有）
    private var activeDialog: ComponentDialog? = null
    private var activeChildDialog: Dialog? = null
    private var activeChildDismissKeyHandler: ((KeyEvent) -> Boolean)? = null
    private var activeComposeView: ComposeView? = null
    private var parentFocusRestoreRequestState: MutableIntState? = null
    private var hardwareFocusRequestState: MutableIntState? = null
    private var composeUiState: MutableState<GameMenuComposeUiState>? = null
    // 编辑模式下拖动的顺序暂存：未提交前不落盘，退出编辑/松手时统一提交。
    private var pendingSpecialKeys: List<CustomKeyData>? = null
    private val guideDismissController = GameMenuGuideDismissController()
    // 标志：上一次运行的选项是否打开了子菜单（由 showSubMenu 设置）
    private var lastActionOpenedSubmenu = false
    // 菜单历史栈，用于二级/多级菜单的回退
    private val menuStack: ArrayDeque<MenuPage> = ArrayDeque()
    private val handler = Handler(Looper.getMainLooper())
    private data class HeldControllerDirection(
        val targetDialog: Dialog,
        val downEvent: KeyEvent
    )

    private val axisNavigationStates = mutableMapOf<Int, MenuAxisNavigationState>()
    private val axisSourcesAwaitingNeutral = mutableSetOf<Int>()
    private val heldControllerDirections = linkedMapOf<Pair<Int, Int>, HeldControllerDirection>()
    private val controllerDirectionsAwaitingRelease = mutableSetOf<Pair<Int, Int>>()
    private var repeatingControllerDirection: Pair<Int, Int>? = null
    private var controllerDirectionRepeatCount = 0
    private val controllerDirectionRepeatRunnable = object : Runnable {
        override fun run() {
            val identity = repeatingControllerDirection ?: return
            val held = heldControllerDirections[identity] ?: return
            if (!held.targetDialog.isShowing) {
                repeatingControllerDirection = null
                controllerDirectionRepeatCount = 0
                return
            }

            controllerDirectionRepeatCount++
            held.targetDialog.dispatchKeyEvent(
                KeyEvent.changeTimeRepeat(
                    held.downEvent,
                    SystemClock.uptimeMillis(),
                    controllerDirectionRepeatCount
                )
            )
            handler.postDelayed(this, AXIS_REPEAT_INTERVAL_MS)
        }
    }
    private var activeAxisSourceId: Int? = null
    private var activeAxisKeyCode: Int? = null
    private var activeAxisTargetDialog: Dialog? = null
    private var activeAxisDownTime = 0L
    private var activeAxisRepeatCount = 0
    private val axisRepeatRunnable = object : Runnable {
        override fun run() {
            val keyCode = activeAxisKeyCode ?: return
            val dialog = activeAxisTargetDialog ?: return
            if (!dialog.isShowing) return
            activeAxisRepeatCount++
            val now = SystemClock.uptimeMillis()
            dialog.dispatchKeyEvent(
                KeyEvent(
                    activeAxisDownTime,
                    now,
                    KeyEvent.ACTION_DOWN,
                    keyCode,
                    activeAxisRepeatCount,
                    0,
                    activeAxisSourceId ?: 0,
                    0,
                    0,
                    InputDevice.SOURCE_JOYSTICK
                )
            )
            handler.postDelayed(this, AXIS_REPEAT_INTERVAL_MS)
        }
    }
    private val gameFocusActionRunner = GameFocusActionRunner(
        canRun = { !game.isFinishing },
        hasGameFocus = game::hasWindowFocus,
        scheduleRetry = { action -> handler.postDelayed(action, GAME_FOCUS_RETRY_DELAY_MS) }
    )
    private val actionExecutor = StreamActionExecutor(
        game, { conn }, handler, toggleVirtualKeyboard = game.virtualKeyboardMenuAction(),
    )
    private val bitrateCardController = game.getBitrateCardController(conn)
    private val audioHapticsCardController = AudioHapticsCardController(game)
    private val waveformHapticsCardController = WaveformHapticsCardController(game)
    private val gyroCardController = GyroCardController(game)
    private val touchPointerSensitivityController = TouchPointerSensitivityController(game)
    private val microphoneMenuController = MicrophoneMenuController(game)
    private var microphoneScrollBy: ((Float) -> Unit)? = null
    private val microphoneScrollSources = mutableMapOf<Int, MenuAxisNavigationState>()
    private var microphoneScrollSource: Int? = null
    private var microphoneScrollTime = 0L
    private val microphoneScroll = object : Runnable {
        override fun run() {
            if (!usesMicrophoneInput() || activeDialog?.window?.decorView?.hasWindowFocus() != true) return
            val key = microphoneScrollSources[microphoneScrollSource]?.activeKeyCode ?: return
            val now = SystemClock.uptimeMillis()
            val delta = (now - microphoneScrollTime).coerceIn(0, 50) * game.resources.displayMetrics.density * 0.4f
            microphoneScrollTime = now
            microphoneScrollBy?.invoke(if (key == KeyEvent.KEYCODE_DPAD_UP) -delta else delta)
            handler.postDelayed(this, 16L)
        }
    }
    private val touchpadSensitivityController = TouchpadSensitivityController(game)
    private var pendingDesktopMouseSpeed: Int? = null
    private val renderingProfile = GameMenuRenderingProfile.from(game)
    private val systemHapticsEnabled = Settings.System.getInt(
        game.contentResolver,
        HAPTIC_FEEDBACK_SETTING,
        1
    ) != 0

    init {
        showMenu()
    }

    fun dismiss() {
        activeDialog?.dismiss()
    }

    fun isShowing(): Boolean {
        return activeDialog?.isShowing == true
    }

    fun dispatchControllerKeyEvent(event: KeyEvent): Boolean {
        val mappedEvent = mapGameMenuConfirmKeyEvent(event)
        if (isGameMenuDirectionalKey(mappedEvent.keyCode)) {
            return dispatchControllerDirectionKeyEvent(mappedEvent)
        }
        return dispatchControllerKeyEventToCurrentOwner(mappedEvent)
    }

    private fun dispatchControllerDirectionKeyEvent(event: KeyEvent): Boolean {
        val identity = event.deviceId to event.keyCode
        if (identity in controllerDirectionsAwaitingRelease) {
            if (event.action == KeyEvent.ACTION_UP) {
                controllerDirectionsAwaitingRelease.remove(identity)
            }
            return true
        }
        val held = heldControllerDirections[identity]
        if (shouldIgnoreGameMenuDirectionalRepeat(event.action, event.repeatCount, held != null)) {
            return true
        }
        val target = when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (held == null) {
                    val currentTarget = currentInputDialog() ?: return false
                    heldControllerDirections[identity] = HeldControllerDirection(
                        targetDialog = currentTarget,
                        downEvent = KeyEvent(event).apply {
                            source = event.source
                        }
                    )
                    startControllerDirectionRepeat(identity)
                    currentTarget
                } else {
                    held.targetDialog
                }
            }
            KeyEvent.ACTION_UP -> {
                val released = heldControllerDirections.remove(identity)
                if (repeatingControllerDirection == identity) {
                    stopControllerDirectionRepeat()
                    heldControllerDirections.keys.lastOrNull()?.let(::startControllerDirectionRepeat)
                }
                released?.targetDialog ?: return true
            }
            else -> return true
        }

        return dispatchControllerKeyEventToOwner(target, event)
    }

    private fun startControllerDirectionRepeat(identity: Pair<Int, Int>) {
        handler.removeCallbacks(controllerDirectionRepeatRunnable)
        repeatingControllerDirection = identity
        controllerDirectionRepeatCount = 0
        handler.postDelayed(controllerDirectionRepeatRunnable, AXIS_REPEAT_INITIAL_DELAY_MS)
    }

    private fun stopControllerDirectionRepeat() {
        handler.removeCallbacks(controllerDirectionRepeatRunnable)
        repeatingControllerDirection = null
        controllerDirectionRepeatCount = 0
    }

    private fun dispatchControllerKeyEventToCurrentOwner(event: KeyEvent): Boolean {
        val dialog = currentInputDialog() ?: return false
        return dispatchControllerKeyEventToOwner(dialog, event)
    }

    private fun dispatchControllerKeyEventToOwner(dialog: Dialog, event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) rememberControllerNavigation(event)
        if (dialog === activeChildDialog) {
            if (!dialog.isShowing) return true
            if (activeChildDismissKeyHandler?.invoke(event) == true) return true
            if (UiDismissKeyHandler.handle(event.action, event.keyCode) {
                    prepareForInputOwnerChange()
                    dialog.cancel()
                }
            ) {
                return true
            }
            dialog.dispatchKeyEvent(event)
            return true
        }

        if (dialog === activeDialog) {
            if (!dialog.isShowing) return false
            dialog.dispatchKeyEvent(event)
            return activeDialog === dialog && dialog.isShowing
        }

        // Direction releases stay with the Dialog that received their DOWN instead of
        // leaking into whichever child surface is currently top-most.
        if (event.action == KeyEvent.ACTION_UP) {
            dialog.dispatchKeyEvent(event)
        }
        return activeDialog?.isShowing == true
    }

    fun dispatchControllerAxes(
        sourceId: Int,
        axisPairs: List<Pair<Float, Float>>,
        rightStickY: Float = 0f
    ): Boolean {
        val dialog = currentInputDialog() ?: return false
        if (!dialog.isShowing) return false
        val state = axisNavigationStates.getOrPut(sourceId) { MenuAxisNavigationState() }

        if (usesMicrophoneInput()) {
            val scrollState = microphoneScrollSources.getOrPut(sourceId) { MenuAxisNavigationState() }
            if (sourceId !in axisSourcesAwaitingNeutral && dialog.window?.decorView?.hasWindowFocus() == true) {
                val update = scrollState.update(listOf(0f to rightStickY))
                if (update.changed && update.pressedKeyCode != null) {
                    microphoneScrollSource = sourceId
                    microphoneScrollTime = SystemClock.uptimeMillis()
                    handler.removeCallbacks(microphoneScroll)
                    handler.post(microphoneScroll)
                }
            }
        }

        if (sourceId in axisSourcesAwaitingNeutral) {
            state.reset()
            if (state.isNeutral(axisPairs) && kotlin.math.abs(rightStickY) < 0.35f) {
                axisSourcesAwaitingNeutral.remove(sourceId)
            }
            return true
        }

        val transition = state.update(axisPairs)
        if (!transition.changed) return true

        if (transition.pressedKeyCode != null &&
            canActivateGameMenuAxisSource(activeAxisSourceId, sourceId)
        ) {
            rememberControllerNavigationForNavigation()
            activateAxisSource(sourceId, transition.pressedKeyCode, dialog)
        } else if (activeAxisSourceId == sourceId) {
            releaseActiveAxisKey()
            activateFallbackAxisSource(dialog)
        }
        return true
    }

    fun releaseControllerAxisSource(sourceId: Int) {
        microphoneScrollSources.remove(sourceId)
        if (microphoneScrollSource == sourceId) {
            microphoneScrollSource = null
            handler.removeCallbacks(microphoneScroll)
        }
        axisSourcesAwaitingNeutral.remove(sourceId)
        axisNavigationStates.remove(sourceId)
        controllerDirectionsAwaitingRelease.removeAll { it.first == sourceId }
        val removedDirectionIds = heldControllerDirections.keys.filter { it.first == sourceId }
        removedDirectionIds.forEach { identity ->
            heldControllerDirections.remove(identity)?.let(::releaseHeldControllerDirection)
        }
        if (repeatingControllerDirection?.first == sourceId) {
            stopControllerDirectionRepeat()
            heldControllerDirections.keys.lastOrNull()?.let(::startControllerDirectionRepeat)
        }
        if (activeAxisSourceId == sourceId) {
            releaseActiveAxisKey()
            currentInputDialog()?.takeIf(Dialog::isShowing)?.let(::activateFallbackAxisSource)
        }
    }

    private fun activateAxisSource(sourceId: Int, keyCode: Int, dialog: Dialog) {
        if (activeAxisSourceId == sourceId &&
            activeAxisKeyCode == keyCode &&
            activeAxisTargetDialog === dialog
        ) {
            return
        }
        releaseActiveAxisKey()
        activeAxisSourceId = sourceId
        activeAxisKeyCode = keyCode
        activeAxisTargetDialog = dialog
        activeAxisDownTime = SystemClock.uptimeMillis()
        activeAxisRepeatCount = 0
        dialog.dispatchKeyEvent(
            KeyEvent(
                activeAxisDownTime,
                activeAxisDownTime,
                KeyEvent.ACTION_DOWN,
                keyCode,
                0,
                0,
                sourceId,
                0,
                0,
                InputDevice.SOURCE_JOYSTICK
            )
        )
        handler.postDelayed(axisRepeatRunnable, AXIS_REPEAT_INITIAL_DELAY_MS)
    }

    private fun activateFallbackAxisSource(dialog: Dialog) {
        val fallback = axisNavigationStates.entries.firstOrNull { (sourceId, state) ->
            sourceId !in axisSourcesAwaitingNeutral && state.activeKeyCode != null
        } ?: return
        activateAxisSource(fallback.key, fallback.value.activeKeyCode!!, dialog)
    }

    private fun releaseActiveAxisKey() {
        handler.removeCallbacks(axisRepeatRunnable)
        val keyCode = activeAxisKeyCode
        val targetDialog = activeAxisTargetDialog
        if (keyCode != null && targetDialog != null) {
            val now = SystemClock.uptimeMillis()
            targetDialog.dispatchKeyEvent(
                KeyEvent(activeAxisDownTime, now, KeyEvent.ACTION_UP, keyCode, 0)
            )
        }
        activeAxisSourceId = null
        activeAxisKeyCode = null
        activeAxisTargetDialog = null
        activeAxisRepeatCount = 0
    }

    private fun prepareForInputOwnerChange() {
        microphoneScrollSources.filterValues { it.activeKeyCode != null }.keys.let(axisSourcesAwaitingNeutral::addAll)
        stopMicrophoneScroll()
        releaseHeldControllerDirections(awaitForPhysicalRelease = true)
        axisNavigationStates.forEach { (sourceId, state) ->
            if (state.activeKeyCode != null) {
                axisSourcesAwaitingNeutral.add(sourceId)
            }
            state.reset()
        }
        releaseActiveAxisKey()
    }

    private fun resetAxisNavigation() {
        releaseHeldControllerDirections(awaitForPhysicalRelease = false)
        controllerDirectionsAwaitingRelease.clear()
        releaseActiveAxisKey()
        axisNavigationStates.clear()
        axisSourcesAwaitingNeutral.clear()
    }

    private fun releaseHeldControllerDirections(awaitForPhysicalRelease: Boolean) {
        stopControllerDirectionRepeat()
        val heldSnapshot = heldControllerDirections.toMap()
        heldControllerDirections.clear()
        heldSnapshot.forEach { (identity, held) ->
            releaseHeldControllerDirection(held)
            if (awaitForPhysicalRelease) {
                controllerDirectionsAwaitingRelease.add(identity)
            }
        }
    }

    private fun releaseHeldControllerDirection(held: HeldControllerDirection) {
        val down = held.downEvent
        val now = SystemClock.uptimeMillis()
        held.targetDialog.dispatchKeyEvent(
            KeyEvent(
                down.downTime,
                now,
                KeyEvent.ACTION_UP,
                down.keyCode,
                0,
                down.metaState,
                down.deviceId,
                down.scanCode,
                down.flags,
                down.source
            )
        )
    }

    private fun currentInputDialog(): Dialog? {
        return activeChildDialog?.takeIf(Dialog::isShowing)
            ?: activeDialog?.takeIf(ComponentDialog::isShowing)
    }

    private fun onMenuWindowFocusLost(dialog: Dialog) {
        // Switching between the menu and its sheets keeps the same controller capture.
        if (currentInputDialog() !== dialog) return
        prepareForInputOwnerChange()
        game.controllerHandler.onGameMenuFocusLost()
    }

    /**
     * 菜单选项类
     */
    class MenuOption(
        val label: String,
        val isWithGameFocus: Boolean,
        val runnable: Runnable?,
        val iconKey: String?,
        val isShowIcon: Boolean,
        val isKeepDialog: Boolean,
        val subtitle: String? = null,
        val isCrownControl: Boolean = false,
        val showChevron: Boolean = false,
        val inlineControl: InlineControl? = null,
        val selected: Boolean = false,
        val presentation: GameMenuOptionPresentation = GameMenuOptionPresentation.DEFAULT,
        val focusKey: String? = null,
        val tintIcon: Boolean = false
    ) {
        constructor(label: String, runnable: Runnable?) :
                this(label, false, runnable, null, true, false)

        constructor(label: String, withGameFocus: Boolean, runnable: Runnable?) :
                this(label, withGameFocus, runnable, null, true, false)

        constructor(label: String, withGameFocus: Boolean, runnable: Runnable?, iconKey: String?) :
                this(label, withGameFocus, runnable, iconKey, true, false)

        constructor(label: String, withGameFocus: Boolean, runnable: Runnable?, iconKey: String?, showIcon: Boolean) :
                this(label, withGameFocus, runnable, iconKey, showIcon, false)
    }

    sealed interface InlineControl {
        data class Toggle(
            val checked: Boolean,
            val toggleAction: Runnable? = null
        ) : InlineControl
        data class ResetToggle(
            val checked: Boolean,
            val toggleAction: Runnable,
            val resetAction: Runnable,
            val resetContentDescription: String
        ) : InlineControl
        data class Segmented(
            val segments: List<SegmentOption>,
            val maxWidth: Dp? = null
        ) : InlineControl
    }

    data class SegmentOption(
        val label: String,
        val selected: Boolean,
        val runnable: Runnable,
        val subtitle: String? = null
    )

    /**
     * 菜单状态，用于回退
     */
    private data class MenuPage(
        val title: String,
        val options: List<MenuOption>,
        val layout: GameMenuPageLayout = GameMenuPageLayout.STANDARD,
        val generation: Int = 0
    )

    /**
     * 获取字符串资源
     */
    private fun getString(id: Int): String = game.resources.getString(id)

    /**
     * 断开连接并退出
     */
    private fun disconnectAndQuit() {
        actionExecutor.disconnectAndQuit()
    }

    /**
     * 发送键盘按键序列
     */
    private fun sendKeys(keys: ShortArray) {
        actionExecutor.sendKeys(keys)
    }

    /**
     * 执行菜单选项
     */
    private fun run(option: MenuOption?) {
        if (option?.runnable == null) return

        if (option.isWithGameFocus) {
            gameFocusActionRunner.run(option.runnable)
        } else {
            option.runnable.run()
        }
    }

    /**
     * 显示触控模式菜单
     */
    private fun framegenModeLabelRes(mode: String): Int = when (mode) {
        com.limelight.preferences.FramegenSettings.MULTIPLIER_2X -> R.string.game_menu_framegen_2x
        com.limelight.preferences.FramegenSettings.MULTIPLIER_3X -> R.string.game_menu_framegen_3x
        com.limelight.preferences.FramegenSettings.MULTIPLIER_4X -> R.string.game_menu_framegen_4x
        com.limelight.preferences.FramegenSettings.MULTIPLIER_ADAPTIVE -> R.string.game_menu_framegen_adaptive
        else -> R.string.game_menu_framegen_off
    }

    private fun showFramegenModeSheet() {
        val state = game.getFramegenMenuState()
        if (!state.available && state.activeMode == com.limelight.framegen.FramegenRuntimePlanner.MODE_OFF) {
            state.unavailableReasonRes?.let { resId ->
                android.widget.Toast.makeText(game, resId, android.widget.Toast.LENGTH_LONG).show()
            }
            return
        }

        val modes = com.limelight.framegen.FramegenRuntimePlanner.MENU_MODES
        val current = state.activeMode
        val actions = modes.mapIndexed { index, mode ->
            AppActionSheet.Action(
                id = index,
                title = getString(framegenModeLabelRes(mode)),
                checked = mode == current
            )
        }
        registerChildDialog(
            AppActionSheet.show(
                context = game,
                title = getString(R.string.game_menu_framegen_mode),
                actions = actions,
                initialActionId = com.limelight.framegen.FramegenRuntimePlanner.menuModeIndex(current),
                singleChoice = true,
                onAction = { action ->
                    val chosen = modes.getOrNull(action.id) ?: return@show
                    val applied = if (chosen == com.limelight.framegen.FramegenRuntimePlanner.MODE_OFF) {
                        game.setFramegenLiveMode(enabled = false, multiplierMode = null)
                    } else {
                        game.setFramegenLiveMode(enabled = true, multiplierMode = chosen)
                    }
                    if (applied) {
                        // Refresh the parent menu immediately after the sheet dismisses so the
                        // "current mode" subtitle reflects the live runtime state.
                        rebuildAndReplaceMenu(focusOptionKey = FRAMEGEN_ENTRY_FOCUS_KEY)
                    }
                }
            )
        )
    }

    private fun showTouchModeMenu() {
        refreshDesktopMouseSpeed()
        touchpadSensitivityController.refresh()
        // While the DS5 pad captures zone touches the trackpad-specific options
        // below are inert, so treat trackpad mode as inactive.
        val isTouchscreenTrackpad = game.prefConfig.touchscreenTrackpad &&
            !game.prefConfig.screenDs5Touchpad
        val touchModeOptionsList = buildTouchModeSegments().mapTo(mutableListOf()) { segment ->
            MenuOption(
                label = segment.label,
                isWithGameFocus = false,
                runnable = segment.runnable,
                iconKey = null,
                isShowIcon = false,
                isKeepDialog = true,
                subtitle = segment.subtitle,
                selected = segment.selected,
                presentation = GameMenuOptionPresentation.PRIMARY_MODE
            )
        }

        if (game.prefConfig.enableNativeMousePointer && game.prefConfig.supportsDesktopMouseMode &&
            !game.prefConfig.screenDs5Touchpad) {
            val toggleDesktopMode = Runnable {
                game.setExternalMouseDesktopMode(!game.prefConfig.absoluteMouseMode)
            }
            touchModeOptionsList.add(
                MenuOption(
                    label = getString(R.string.title_checkbox_absolute_mouse_mode),
                    isWithGameFocus = false,
                    runnable = toggleDesktopMode,
                    iconKey = null,
                    isShowIcon = false,
                    isKeepDialog = true,
                    subtitle = getString(R.string.game_menu_external_mouse_desktop_summary),
                    inlineControl = InlineControl.Toggle(game.prefConfig.absoluteMouseMode, toggleAction = toggleDesktopMode),
                    presentation = GameMenuOptionPresentation.COMPATIBLE_ACTION
                )
            )
            if (game.prefConfig.absoluteMouseMode && game.supportsAbsoluteMouseLock) {
                val names = game.resources.getStringArray(R.array.mouse_capture_names)
                touchModeOptionsList.add(MenuOption(
                    label = getString(R.string.absolute_mouse_lock),
                    subtitle = names[game.prefConfig.mouseCaptureMode.ordinal],
                    isWithGameFocus = false, runnable = Runnable { showMouseCaptureSheet() }, isKeepDialog = true,
                    iconKey = null, isShowIcon = false, showChevron = true,
                    presentation = GameMenuOptionPresentation.COMPATIBLE_ACTION
                ))
            }
        }

        if (game.prefConfig.screenDs5Touchpad) {
            val toggleSingleTap = Runnable {
                game.screenDs5Touchpad.setSingleTapToClick(!game.prefConfig.screenDs5SingleTapToClick)
            }
            touchModeOptionsList.add(
                MenuOption(
                    label = getString(R.string.title_ds5_single_tap_to_click),
                    isWithGameFocus = false,
                    runnable = toggleSingleTap,
                    iconKey = null,
                    isShowIcon = false,
                    isKeepDialog = true,
                    subtitle = getString(R.string.summary_ds5_single_tap_to_click),
                    inlineControl = InlineControl.Toggle(
                        checked = game.prefConfig.screenDs5SingleTapToClick,
                        toggleAction = toggleSingleTap,
                    ),
                    presentation = GameMenuOptionPresentation.COMPATIBLE_ACTION,
                )
            )
        }

        //触控板双击功能
        if (isTouchscreenTrackpad) {
            touchModeOptionsList.add(
                MenuOption(
                    getString(R.string.game_menu_trackpad_double_click_drag),
                    false,
                    {
                        game.prefConfig.enableDoubleClickDrag =
                            !game.prefConfig.enableDoubleClickDrag
                        Toast.makeText(
                            game,
                            if (game.prefConfig.enableDoubleClickDrag) getString(R.string.toast_double_click_drag_enabled) else getString(
                                R.string.toast_double_click_drag_disabled
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    null,
                    false,
                    true,
                    if (game.prefConfig.enableDoubleClickDrag) {
                        getString(R.string.game_menu_option_enabled)
                    } else {
                        getString(R.string.game_menu_option_disabled)
                    },
                    presentation = GameMenuOptionPresentation.COMPATIBLE_ACTION
                )
            )
        }

        if (isTouchscreenTrackpad) {
            val localCursorToggleAction = Runnable { toggleLocalCursorRendering() }
            touchModeOptionsList.add(
                MenuOption(
                    label = getString(R.string.game_menu_local_cursor_rendering),
                    isWithGameFocus = false,
                    runnable = localCursorToggleAction,
                    iconKey = null,
                    isShowIcon = false,
                    isKeepDialog = true,
                    subtitle = getString(R.string.summary_local_cursor_rendering),
                    inlineControl = InlineControl.Toggle(
                        checked = game.prefConfig.enableLocalCursorRendering,
                        toggleAction = localCursorToggleAction
                    ),
                    presentation = GameMenuOptionPresentation.COMPATIBLE_ACTION
                )
            )
        }

        touchModeOptionsList.add(
            MenuOption(
                label = getString(R.string.game_menu_toggle_remote_mouse),
                isWithGameFocus = false,
                runnable = Runnable { actionExecutor.execute("toggle_remote_mouse") },
                iconKey = null,
                isShowIcon = false,
                isKeepDialog = true,
                subtitle = getString(R.string.game_menu_toggle_remote_mouse_summary),
                presentation = GameMenuOptionPresentation.COMPATIBLE_ACTION
            )
        )

        //触控板仅移动
        if (isTouchscreenTrackpad) {
            touchModeOptionsList.add(
                MenuOption(
                    getString(R.string.game_menu_trackpad_tap_behavior),
                    false,
                    {
                        game.toggleMouseMoveOnly()
                        Toast.makeText(
                            game,
                            if (game.isMouseMoveOnlyEnabled) getString(R.string.layout_page_device_text_mmo_true_text) else getString(
                                R.string.layout_page_device_text_mmo_false_text
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    null,
                    false,
                    true,
                    if (game.isMouseMoveOnlyEnabled) {
                        getString(R.string.layout_page_device_text_mmo_true_text)
                    } else {
                        getString(R.string.layout_page_device_text_mmo_false_text)
                    },
                    presentation = GameMenuOptionPresentation.COMPATIBLE_ACTION
                )
            )
        }

        val title = getString(R.string.game_menu_switch_touch_mode)
        if (composeUiState?.value?.pageLayout == GameMenuPageLayout.TOUCH_MODE) {
            showMenuPage(MenuPage(title, touchModeOptionsList, GameMenuPageLayout.TOUCH_MODE))
        } else {
            showSubMenu(
                title,
                touchModeOptionsList.toTypedArray(),
                GameMenuPageLayout.TOUCH_MODE
            )
        }
    }

    private fun toggleLocalCursorRendering() {
        game.prefConfig.enableLocalCursorRendering =
            !game.prefConfig.enableLocalCursorRendering
        game.cursorServiceManager.refreshCursorMode()
        game.prefConfig.writePreferences(game)
        Toast.makeText(
            game,
            getString(
                if (game.prefConfig.enableLocalCursorRendering) {
                    R.string.toast_local_cursor_enabled
                } else {
                    R.string.toast_local_cursor_disabled
                }
            ),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun buildTouchModeSegments(compactLabels: Boolean = false): List<SegmentOption> {
        val isEnhancedTouch = game.prefConfig.enableEnhancedTouch
        val isTrackpad = game.prefConfig.touchscreenTrackpad
        val isNativePointer = game.prefConfig.enableNativeMousePointer
        val isDs5Pad = game.prefConfig.screenDs5Touchpad

        val segments = mutableListOf(
            SegmentOption(
                label = getString(if (compactLabels) R.string.game_menu_touch_mode_enhanced_short else R.string.game_menu_touch_mode_enhanced),
                selected = isEnhancedTouch && !isTrackpad && !isNativePointer && !isDs5Pad,
                runnable = Runnable {
                    game.screenDs5Touchpad.setEnabled(false)
                    game.prefConfig.enableEnhancedTouch = true
                    game.prefConfig.enableNativeMousePointer = false
                    game.enableNativeMousePointer(false)
                    game.setTouchMode(false)
                    updateEnhancedTouchSetting(true)
                    updateTouchModeSetting(false)
                    persistTouchModeSelection(TouchModePreset.ENHANCED)
                },
                subtitle = getString(R.string.game_menu_touch_mode_enhanced_summary)
            ),
            SegmentOption(
                label = getString(if (compactLabels) R.string.game_menu_touch_mode_classic_short else R.string.game_menu_touch_mode_classic),
                selected = !isEnhancedTouch && !isTrackpad && !isNativePointer && !isDs5Pad,
                runnable = Runnable {
                    game.screenDs5Touchpad.setEnabled(false)
                    game.prefConfig.enableEnhancedTouch = false
                    game.prefConfig.enableNativeMousePointer = false
                    game.enableNativeMousePointer(false)
                    game.setTouchMode(false)
                    updateEnhancedTouchSetting(false)
                    updateTouchModeSetting(false)
                    persistTouchModeSelection(TouchModePreset.CLASSIC)
                },
                subtitle = getString(R.string.game_menu_touch_mode_classic_summary)
            ),
            SegmentOption(
                label = getString(if (compactLabels) R.string.game_menu_touch_mode_trackpad_short else R.string.game_menu_touch_mode_trackpad),
                selected = isTrackpad && !isNativePointer && !isDs5Pad,
                runnable = Runnable {
                    game.screenDs5Touchpad.setEnabled(false)
                    game.prefConfig.enableEnhancedTouch = false
                    game.prefConfig.enableNativeMousePointer = false
                    game.enableNativeMousePointer(false)
                    game.setTouchMode(true)
                    updateEnhancedTouchSetting(false)
                    updateTouchModeSetting(true)
                    persistTouchModeSelection(TouchModePreset.TRACKPAD)
                },
                subtitle = getString(R.string.game_menu_touch_mode_trackpad_summary)
            ),
            SegmentOption(
                label = getString(if (compactLabels) R.string.game_menu_touch_mode_native_mouse_short else R.string.game_menu_touch_mode_native_mouse),
                selected = isNativePointer && !isDs5Pad,
                runnable = Runnable {
                    game.screenDs5Touchpad.setEnabled(false)
                    game.prefConfig.enableNativeMousePointer = true
                    game.prefConfig.enableEnhancedTouch = false
                    game.setTouchMode(false)
                    game.enableNativeMousePointer(true)
                    updateEnhancedTouchSetting(false)
                    updateTouchModeSetting(false)
                    persistTouchModeSelection(TouchModePreset.NATIVE)
                },
                subtitle = getString(R.string.game_menu_touch_mode_native_mouse_summary)
            )
        )

        // Only offer the segment on touchscreen devices, unless the host already
        // rejected controller touch this stream and the feature is off; keep it
        // visible when enabled so it can be turned off. Unsupported hosts are
        // surfaced by a one-time toast instead.
        val hasTouchscreen = game.packageManager.hasSystemFeature(
            PackageManager.FEATURE_TOUCHSCREEN
        )
        if (hasTouchscreen &&
            (isDs5Pad ||
                game.screenDs5TouchpadHostSupport != Game.ScreenDs5HostSupport.UNSUPPORTED)
        ) {
            segments.add(
                SegmentOption(
                    label = getString(if (compactLabels) R.string.game_menu_touch_mode_ds5_short else R.string.game_menu_touch_mode_ds5),
                    selected = isDs5Pad,
                    runnable = Runnable {
                        // setEnabled normalizes the touch mode (zone interior is the
                        // pad, the rest is plain multi-touch) and persists it.
                        game.screenDs5Touchpad.setEnabled(true)
                        touchPointerSensitivityController.refreshApplicability()
                        touchpadSensitivityController.refresh()
                    },
                    subtitle = getString(R.string.game_menu_touch_mode_ds5_summary)
                )
            )
        }
        return segments
    }

    private fun updateTouchModeSetting(isTrackpadMode: Boolean) {
        val controllerManager = game.controllerManager ?: run {
            LimeLog.warning("ControllerManager is null, cannot update touch mode setting")
            return
        }

        val contentValues = ContentValues()
        val currentConfigId = controllerManager.pageConfigController?.currentConfigId ?: return

        contentValues.put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, isTrackpadMode.toString())
        controllerManager.superConfigDatabaseHelper?.updateConfig(currentConfigId, contentValues)
    }

    private fun updateEnhancedTouchSetting(isEnabled: Boolean) {
        val controllerManager = game.controllerManager ?: run {
            LimeLog.warning("ControllerManager is null, cannot update touch mode setting")
            return
        }

        val contentValues = ContentValues()
        val currentConfigId = controllerManager.pageConfigController?.currentConfigId ?: return

        contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, isEnabled.toString())
        controllerManager.superConfigDatabaseHelper?.updateConfig(currentConfigId, contentValues)
    }

    private fun persistTouchModeSelection(preset: TouchModePreset) {
        game.prefConfig.writePreferences(game)
        PreferenceManager.getDefaultSharedPreferences(game).edit {
            putString(
                PreferenceConfiguration.NATIVE_MOUSE_MODE_PRESET_PREF_STRING,
                preset.preferenceValue
            )
        }
        touchPointerSensitivityController.refreshApplicability()
        touchpadSensitivityController.refresh()
    }

    /**
     * 切换王冠功能并即时刷新菜单内容
     */
    private fun toggleCrownFeature() {
        setCrownFeatureEnabled(!game.isCrownFeatureEnabled)
        rebuildAndReplaceMenu()
    }

    private fun getCrownToggleText(): String {
        return if (game.isCrownFeatureEnabled)
            getString(R.string.crown_switch_to_normal)
        else
            getString(R.string.crown_switch_to_crown)
    }

    private fun rebuildAndReplaceMenu(focusOptionKey: String? = null) {
        activeDialog ?: return

        menuStack.clear()

        val normalOptions = mutableListOf<MenuOption>()
        buildNormalMenuOptions(normalOptions)
        composeUiState?.let { state ->
            state.value = state.value.copy(
                title = getString(R.string.game_menu_title),
                options = normalOptions,
                deviceQuickOptions = device?.getGameMenuQuickOptions().orEmpty(),
                crownToggleText = getCrownToggleText(),
                isSubmenu = false,
                pageLayout = GameMenuPageLayout.STANDARD,
                initialFocusOptionKey = focusOptionKey
            )
        }
    }

    private fun refreshCurrentMenuPage() {
        when (composeUiState?.value?.pageLayout) {
            GameMenuPageLayout.MICROPHONE -> return
            GameMenuPageLayout.SPECIAL_KEYS -> refreshComposeCustomKeys()
            GameMenuPageLayout.TOUCH_MODE -> showTouchModeMenu()
            GameMenuPageLayout.PERF_OVERLAY -> refreshPerformancePage()
            GameMenuPageLayout.PERF_METRICS -> refreshPerformanceMetricsPage()
            else -> rebuildAndReplaceMenu()
        }
    }

    /**
     * 显示"王冠功能"的二级菜单
     */
    internal fun showCrownFunctionMenu() {
        if (!game.isCrownFeatureEnabled) return
        showSubMenu(
            getString(R.string.game_menu_crown_function_title),
            buildEnabledCrownFunctionOptions(game.controllerManager)
        )
    }

    private fun createCrownOption(
        label: String,
        iconKey: String,
        subtitle: String,
        keepMenu: Boolean = false,
        action: () -> Unit
    ): MenuOption {
        return MenuOption(
            label = label,
            isWithGameFocus = false,
            runnable = Runnable { action() },
            iconKey = iconKey,
            isShowIcon = true,
            isKeepDialog = keepMenu,
            subtitle = subtitle,
            isCrownControl = true
        )
    }

    private fun setCrownFeatureEnabled(enabled: Boolean) {
        game.isCrownFeatureEnabled = enabled
        val message = if (game.isCrownFeatureEnabled) {
            getString(R.string.crown_mode_crown)
        } else {
            getString(R.string.crown_mode_normal)
        }
        Toast.makeText(game, message, Toast.LENGTH_SHORT).show()
    }

    private fun buildEnabledCrownFunctionOptions(controllerManager: com.limelight.binding.input.advance_setting.ControllerManager?): Array<MenuOption> {
        return listOfNotNull(
            createCrownOption(
                getString(R.string.game_menu_toggle_elements_visibility),
                "crown_visibility",
                getString(R.string.crown_control_visibility_subtitle)
            ) {
                game.toggleVirtualControllerVisibility()
            },
            createCrownOption(
                getString(R.string.game_menu_toggle_touch),
                "crown_touch",
                getString(R.string.crown_control_touch_subtitle)
            ) {
                val enabled = controllerManager?.pageConfigController?.toggleTouchEnabled() ?: return@createCrownOption
                Toast.makeText(
                    game,
                    if (enabled) getString(R.string.toast_touch_enabled) else getString(R.string.toast_touch_disabled),
                    Toast.LENGTH_SHORT
                ).show()
            },
            createCrownOption(
                getString(R.string.game_menu_configure_settings),
                "crown_profiles",
                getString(R.string.crown_control_profiles_subtitle)
            ) {
                controllerManager?.let { cm ->
                    game.setcurrentBackKeyMenu(Game.BackKeyMenuMode.NO_MENU_LOCKED)
                    cm.pageConfigController?.open()
                }
            },
            createCrownOption(
                getString(R.string.game_menu_edit_mode),
                "crown_layout",
                getString(R.string.crown_control_layout_subtitle)
            ) {
                controllerManager?.let { cm ->
                    game.toggleBackKeyMenuType()
                    game.setcurrentBackKeyMenu(Game.BackKeyMenuMode.NO_MENU)
                    val sourceGame = game
                    val sourceDevice = device
                    cm.elementController?.enterEditMode {
                        sourceGame.reopenCrownGameMenu(sourceDevice)
                    }
                    cm.superPagesController?.let { spc ->
                        if (spc.pageNow === spc.pageNull) {
                            spc.returnOperation()
                        }
                    }
                }
            },
            createCrownOption(
                getString(R.string.crown_ai_title),
                "crown_ai_layout",
                getString(R.string.crown_ai_subtitle),
                keepMenu = true
            ) {
                showCrownAiLayout()
            },
            if (game.canUndoCrownAiProfile()) createCrownOption(
                getString(R.string.crown_ai_undo),
                "crown_profiles",
                getString(R.string.crown_ai_undo_summary)
            ) {
                game.undoCrownAiProfile()
            } else null,
            if (game.hasRememberedCrownAiProfile()) createCrownOption(
                getString(R.string.crown_ai_forget),
                "crown_profiles",
                getString(R.string.crown_ai_forget_summary)
            ) {
                game.forgetCrownAiProfile()
            } else null,
            if (CrownAiLayoutSheet.hasFramePermission(game)) createCrownOption(
                getString(R.string.crown_ai_revoke_capture),
                "crown_ai_layout",
                getString(R.string.crown_ai_revoke_summary)
            ) {
                CrownAiLayoutSheet.clearFramePermission(game)
                Toast.makeText(game, R.string.crown_ai_revoked, Toast.LENGTH_SHORT).show()
            } else null,
            createCrownOption(
                getString(R.string.game_menu_configure_crown_function),
                "crown_back_key",
                getString(R.string.crown_control_back_key_subtitle)
            ) {
                game.toggleBackKeyMenuType()
            }
        ).toTypedArray()
    }

    private fun showCrownAiLayout() {
        val parent = activeDialog?.takeIf { it.isShowing } ?: return
        if (activeChildDialog?.isShowing == true) return
        val flow = CrownAiLayoutSheet(
            game,
            isMenuOpen = { activeDialog === parent && parent.isShowing },
            onUseExisting = {
                parent.dismiss()
                game.setcurrentBackKeyMenu(Game.BackKeyMenuMode.NO_MENU_LOCKED)
                game.controllerManager?.pageConfigController?.open()
            },
            onApplied = { name ->
                parent.dismiss()
                Toast.makeText(game, game.getString(R.string.crown_ai_applied, name), Toast.LENGTH_LONG).show()
            }
        )
        val dialog = flow.show()
        val dismissKey = { event: KeyEvent ->
            UiDismissKeyHandler.handle(event.action, event.keyCode) {
                if (!flow.handleBack()) dialog.cancel()
            }
        }
        dialog.setOnKeyListener { _, _, event -> dismissKey(event) }
        registerChildDialog(dialog, onDismiss = flow::close, onDismissKey = dismissKey)
        flow.start()
    }

    /** Routes menu touch feedback through the non-blocking phone-vibration coordinator. */
    private fun dispatchHapticFeedback(feedbackConstant: Int) {
        if (!systemHapticsEnabled) return

        val (motor, durationMs) = when (feedbackConstant) {
            HapticFeedbackConstants.LONG_PRESS -> 0x4800.toShort() to 35
            HapticFeedbackConstants.CLOCK_TICK -> 0x1800.toShort() to 12
            else -> 0x2800.toShort() to 20
        }
        game.controllerHandler.playDeviceTouchHaptic(motor, motor, durationMs)
    }

    private fun desktopMouseSpeed(): DesktopMouseSpeedState? {
        val prefs = game.prefConfig
        if (!prefs.usesSystemMousePointer || prefs.screenDs5Touchpad || !game.supportsAbsoluteMouseLock) return null
        // Opening the menu suspends capture until the stream regains focus.
        return DesktopMouseSpeedState(prefs.desktopMouseSpeedPercent, game.absoluteMouseLockEnabled)
    }

    internal fun refreshDesktopMouseSpeed() {
        val ui = composeUiState ?: return
        val speed = desktopMouseSpeed()
        if (ui.value.desktopMouseSpeed != speed) ui.value = ui.value.copy(desktopMouseSpeed = speed)
    }

    private fun previewDesktopMouseSpeed(percent: Int) {
        val ui = composeUiState ?: return
        val speed = ui.value.desktopMouseSpeed ?: return
        if (!speed.enabled || percent == speed.percent) return
        game.prefConfig.desktopMouseSpeedPercent = percent
        pendingDesktopMouseSpeed = percent
        ui.value = ui.value.copy(desktopMouseSpeed = speed.copy(percent = percent))
    }

    private fun persistDesktopMouseSpeed() {
        val percent = pendingDesktopMouseSpeed ?: return
        pendingDesktopMouseSpeed = null
        PreferenceManager.getDefaultSharedPreferences(game).edit {
            putInt(PreferenceConfiguration.DESKTOP_MOUSE_SPEED_PREF_STRING, percent)
        }
    }

    private fun showMouseCaptureSheet() {
        val names = game.resources.getStringArray(R.array.mouse_capture_names)
        val descriptions = game.resources.getStringArray(R.array.mouse_capture_descriptions)
        val selected = game.prefConfig.mouseCaptureMode
        registerChildDialog(AppActionSheet.show(
            context = game,
            title = getString(R.string.absolute_mouse_lock),
            supportingText = getString(R.string.absolute_mouse_lock_summary),
            actions = MouseCaptureMode.entries.map { mode ->
                AppActionSheet.Action(
                    id = mode.ordinal, title = names[mode.ordinal],
                    description = descriptions[mode.ordinal], checked = mode == selected
                )
            },
            initialActionId = selected.ordinal,
            singleChoice = true,
            onAction = { action ->
                game.setMouseCaptureMode(MouseCaptureMode.entries[action.id])
                refreshCurrentMenuPage()
            }
        ))
    }

    private fun showDisplayChoiceSheet(
        title: String,
        choices: List<DisplayChoice>,
        showAllLabel: String? = null,
        onShowAll: (() -> Unit)? = null,
        onSelected: (DisplayChoice) -> Unit
    ) {
        val availableChoices = choices.filter { it.enabled }
        if (availableChoices.isEmpty()) return
        val showAllId = availableChoices.size
        val actions = availableChoices.mapIndexed { index, choice ->
            AppActionSheet.Action(
                id = index,
                title = choice.label,
                description = choice.subLabel,
                checked = choice.selected,
                emphasized = choice.emphasized
            )
        } + listOfNotNull(showAllLabel?.takeIf { onShowAll != null }?.let {
            AppActionSheet.Action(id = showAllId, title = it, sectionStart = true, opensSubmenu = true)
        })
        registerChildDialog(
            AppActionSheet.show(
                context = game,
                title = title,
                supportingText = getString(R.string.display_settings_switch_hint),
                actions = actions,
                initialActionId = availableChoices.indexOfFirst { it.selected }.takeIf { it >= 0 },
                singleChoice = true,
                onAction = { action ->
                    if (action.id == showAllId && onShowAll != null) onShowAll()
                    else availableChoices.getOrNull(action.id)?.let(onSelected)
                }
            )
        )
    }

    private fun showInfoSheet(titleRes: Int, messageRes: Int) {
        registerChildDialog(
            showAppInfoSheet(game, getString(titleRes), getString(messageRes))
        )
    }

    private fun showResolutionSheet() {
        val state = bitrateCardController.snapshot()
        showDisplayChoiceSheet(
            title = getString(R.string.title_resolution_list),
            choices = state.resolutions,
            onSelected = {
                bitrateCardController.stageResolution(it.value)
                bitrateCardController.applyDisplayDraft()
            }
        )
    }

    private fun showFrameRateSheet() {
        val state = bitrateCardController.snapshot()
        val onSelected: (DisplayChoice) -> Unit = {
            bitrateCardController.stageFrameRate(it.value)
            bitrateCardController.applyDisplayDraft()
        }
        // 常用帧率只影响展示：当前值始终保留，未配置时展示全部
        val favorites = CustomFrameRatesStore.loadFavorites(game)
        val shown = if (favorites.isNullOrEmpty()) state.frameRates
        else state.frameRates.filter { it.value in favorites || it.selected }
        val title = getString(R.string.title_fps_list)
        if (shown.size < state.frameRates.size) {
            showDisplayChoiceSheet(
                title = title,
                choices = shown,
                showAllLabel = getString(R.string.frame_rate_show_all),
                onShowAll = {
                    showDisplayChoiceSheet(title = title, choices = state.frameRates, onSelected = onSelected)
                },
                onSelected = onSelected
            )
        } else {
            showDisplayChoiceSheet(title = title, choices = state.frameRates, onSelected = onSelected)
        }
    }

    private fun showScreenModeSheet() {
        val state = bitrateCardController.snapshot()
        showDisplayChoiceSheet(
            title = getString(R.string.title_screen_combination_mode),
            choices = state.screenModes,
            onSelected = {
                bitrateCardController.stageScreenMode(it.value)
                bitrateCardController.applyDisplayDraft()
            }
        )
    }

    /**
     * 显示菜单对话框
     */
    private fun showMenuDialog(
        title: String,
        normalOptions: Array<MenuOption>,
        superOptions: Array<MenuOption>,
        pageLayout: GameMenuPageLayout = GameMenuPageLayout.STANDARD
    ) {
        if (game.prefConfig.screenDs5Touchpad) {
            game.screenDs5Touchpad.cancelGesture()
        }
        lateinit var dialog: ComponentDialog

        val state = mutableStateOf(
            GameMenuComposeUiState(
                title = title,
                options = normalOptions.toList(),
                superOptions = superOptions.toList(),
                appName = getAppNameDisplay(),
                crownToggleText = getCrownToggleText(),
                gameMenuOpacity = game.prefConfig.gameMenuOpacity,
                deviceQuickOptions = device?.getGameMenuQuickOptions().orEmpty(),
                quickActions = buildComposeQuickActions(),
                visibleCards = readVisibleCards(),
                bitrate = bitrateCardController.snapshot(),
                audioHaptics = audioHapticsCardController.snapshot(),
                waveformHaptics = waveformHapticsCardController.snapshot(),
                gyro = gyroCardController.snapshot(),
                touchPointerSensitivity = touchPointerSensitivityController.snapshot(),
                touchpadSensitivity = touchpadSensitivityController.snapshot(),
                desktopMouseSpeed = desktopMouseSpeed(),
                customKeys = getSavedCustomKeys(),
                usbForwardingEnabled = true, // Keep setup and unavailable reasons discoverable.
                pageLayout = pageLayout,
                initialFocusOptionKey = SPECIAL_KEY_ADD_FOCUS_KEY.takeIf {
                    pageLayout == GameMenuPageLayout.SPECIAL_KEYS
                }
            )
        )
        val hardwareFocusRequest = mutableIntStateOf(0)
        val parentFocusRestoreRequest = mutableIntStateOf(0)
        composeUiState = state
        hardwareFocusRequestState = hardwareFocusRequest
        parentFocusRestoreRequestState = parentFocusRestoreRequest
        val bitrateMenuGeneration = bitrateCardController.start { bitrate ->
            composeUiState?.let { state ->
                state.value = state.value.copy(bitrate = bitrate)
            }
        }
        audioHapticsCardController.start { audioHaptics ->
            composeUiState?.let { it.value = it.value.copy(audioHaptics = audioHaptics) }
        }
        waveformHapticsCardController.start { waveformHaptics ->
            composeUiState?.let { it.value = it.value.copy(waveformHaptics = waveformHaptics) }
        }
        gyroCardController.start { gyro ->
            composeUiState?.let { it.value = it.value.copy(gyro = gyro) }
        }
        touchPointerSensitivityController.start { sensitivity ->
            composeUiState?.let {
                it.value = it.value.copy(touchPointerSensitivity = sensitivity)
            }
        }
        touchpadSensitivityController.start { sensitivity ->
            composeUiState?.let { it.value = it.value.copy(touchpadSensitivity = sensitivity) }
        }

        val callbacks = GameMenuCallbacks(
            onDismiss = { handleDismissRequest(dialog) },
            onUsbDevices = {
                game.showUsbForwarding { childDialog -> registerChildDialog(childDialog) }
            },
            onHapticFeedback = ::dispatchHapticFeedback,
            iconForOption = ::getIconForMenuOption,
            onBack = { navigateBack() },
            onCrownToggle = ::toggleCrownFeature,
            onEditOpacity = ::showOpacityDialog,
            onOptionClick = { handleComposeOptionClick(it, dialog) },
            onTouchInteraction = ::rememberTouchNavigation,
            onInlineToggle = ::handleInlineToggle,
            onSegmentClick = ::handleInlineSegmentClick,
            onEmptySuperCommandClick = ::showSuperCommandHint,
            onQuickAction = ::runComposeQuickAction,
            onToggleQuickEdit = ::toggleComposeQuickEdit,
            onAddQuickAction = ::showQuickButtonEditor,
            onRemoveQuickAction = ::removeComposeQuickAction,
            onMoveQuickAction = ::moveComposeQuickAction,
            onEditCards = ::showCardEditorDialog,
            onBitrateProgress = bitrateCardController::previewProgress,
            onBitrateApply = bitrateCardController::applySelectedBitrate,
            onBitrateAdaptive = bitrateCardController::setAdaptiveBitrate,
            onAbrMode = bitrateCardController::setAbrMode,
            onBitrateHapticMode = bitrateCardController::cycleHapticMode,
            onDisplaySettingsInfo = {
                showInfoSheet(R.string.game_menu_display_settings, R.string.display_settings_help)
            },
            onAdaptiveBitrateInfo = {
                showInfoSheet(R.string.title_adaptive_bitrate, R.string.game_menu_adaptive_bitrate_tip)
            },
            onOpenResolutionSheet = ::showResolutionSheet,
            onOpenFrameRateSheet = ::showFrameRateSheet,
            onOpenScreenModeSheet = ::showScreenModeSheet,
            onSetDisplayScale = bitrateCardController::setDisplayScale,
            onRefreshDisplayScale = bitrateCardController::refreshDisplayScale,
            onAudioHapticsEnabled = audioHapticsCardController::setEnabled,
            onAudioHapticsStrength = audioHapticsCardController::previewStrength,
            onAudioHapticsStrengthFinished = audioHapticsCardController::persistStrength,
            onAudioHapticsMode = audioHapticsCardController::setMode,
            onAudioHapticsScene = audioHapticsCardController::setScene,
            onAudioHapticsReset = audioHapticsCardController::resetTuning,
            onWaveformTest = waveformHapticsCardController::toggleWaveformTest,
            onGyroEnabled = gyroCardController::setEnabled,
            onGyroMouseMode = gyroCardController::setMouseMode,
            onGyroActivationKey = {
                registerChildDialog(gyroCardController.showActivationKeySheet())
            },
            onGyroSensitivity = gyroCardController::previewSensitivity,
            onGyroSensitivityFinished = gyroCardController::persistSensitivity,
            onGyroInvertX = gyroCardController::setInvertX,
            onGyroInvertY = gyroCardController::setInvertY,
            onTouchPointerSensitivity = touchPointerSensitivityController::preview,
            onTouchPointerSensitivityFinished = touchPointerSensitivityController::persist,
            onSaveTouchPointerSensitivityPreset = { showTouchPointerPresetEditor() },
            onApplyTouchPointerSensitivityPreset = { id ->
                val preset = touchPointerSensitivityController.preset(id)
                if (touchPointerSensitivityController.applyPreset(id) && preset != null) {
                    Toast.makeText(
                        game,
                        game.getString(R.string.toast_preset_applied, preset.name),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onMicrophoneInput = { key ->
                if (!microphoneMenuController.select(key)) {
                    Toast.makeText(game, R.string.mic_input_failed, Toast.LENGTH_SHORT).show()
                }
            },
            onMicrophoneScrollReady = { microphoneScrollBy = it },
            onManageTouchPointerSensitivityPresets = { showTouchPointerSensitivityPresetManager() },
            onTouchpadSensitivity = touchpadSensitivityController::preview,
            onTouchpadSensitivityFinished = touchpadSensitivityController::persist,
            onDesktopMouseSpeed = ::previewDesktopMouseSpeed,
            onDesktopMouseSpeedFinished = ::persistDesktopMouseSpeed,
            onSaveTouchpadPreset = { showTouchpadPresetEditor() },
            onManageTouchpadPresets = { showTouchPointerSensitivityPresetManager(touchpad = true) },
            onApplyTouchpadPreset = { id ->
                if (touchpadSensitivityController.applyPreset(id)) {
                    Toast.makeText(game, game.getString(R.string.toast_preset_applied,
                        touchpadSensitivityController.preset(id)?.name.orEmpty()), Toast.LENGTH_SHORT).show()
                }
            },
            onCustomKey = { sendKeys(it.keys) }
        )

        val composeView = ComposeView(game).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                defaultFocusHighlightEnabled = false
            }
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                CompositionLocalProvider(
                    LocalGameMenuHapticFeedback provides callbacks.onHapticFeedback
                ) {
                    GameMenuScreen(
                        state = state.value,
                        callbacks = callbacks,
                        specialKeyCallbacks = buildSpecialKeyPanelCallbacks(),
                        useFabricTexture = renderingProfile.useFabricTexture,
                        hardwareFocusRequestToken = hardwareFocusRequest.intValue,
                        restoreFocusRequestToken = parentFocusRestoreRequest.intValue,
                        guideDismissController = guideDismissController
                    )
                }
            }
        }
        dialog = object : ComponentDialog(game, R.style.GameMenuDialogStyle) {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                super.onWindowFocusChanged(hasFocus)
                if (!hasFocus) onMenuWindowFocusLost(this)
            }
            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
                if (event.source and InputDevice.SOURCE_CLASS_JOYSTICK != 0) {
                    val axisPairs = game.controllerHandler.getGameMenuNavigationAxisPairs(event, includeRightStick = !usesMicrophoneInput())
                    val rightY = if (usesMicrophoneInput()) game.controllerHandler.getMenuRightStickY(event) else 0f
                    if (axisPairs != null && dispatchControllerAxes(event.deviceId, axisPairs, rightY)) {
                        return true
                    }
                }
                return super.dispatchGenericMotionEvent(event)
            }
        }.apply {
            setContentView(composeView)
            setCanceledOnTouchOutside(true)
        }
        this.activeDialog = dialog
        this.activeComposeView = composeView

        setupDialogProperties(dialog)

        dialog.onBackPressedDispatcher.addCallback(dialog, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleDismissRequest(dialog)
            }
        })

        dialog.setOnShowListener {
            composeView.doOnLayout {
                if (dialog.isShowing) {
                    composeView.requestFocus()
                    hardwareFocusRequest.intValue++
                }
            }
        }

        // 返回键监听器
        dialog.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                rememberControllerNavigation(event)
            }
            // 排序模式内 B/Back 只取消选中或退出排序，不直接关闭页面。
            if (state.value.specialKeyReorderMode &&
                UiDismissKeyHandler.handle(
                    event.action,
                    keyCode,
                    onDismiss = ::cancelSpecialKeyReorderPick,
                    dismissOnBack = false
                )
            ) {
                return@setOnKeyListener true
            }
            // 勾选删除模式内 B/Back 先清空勾选，再退出勾选模式。
            if (state.value.specialKeySelectMode &&
                UiDismissKeyHandler.handle(
                    event.action,
                    keyCode,
                    onDismiss = ::cancelSpecialKeySelect,
                    dismissOnBack = false
                )
            ) {
                return@setOnKeyListener true
            }
            if (event.action == KeyEvent.ACTION_DOWN &&
                isGameMenuNavigationKey(keyCode) &&
                !composeView.hasFocus()
            ) {
                hardwareFocusRequest.intValue++
            }
            if (UiDismissKeyHandler.handle(
                    event.action,
                    keyCode,
                    onDismiss = { handleDismissRequest(dialog) },
                    dismissOnBack = false
                )
            ) {
                return@setOnKeyListener true
            }
            if (mapGameMenuConfirmKeyCode(keyCode) != keyCode) {
                dialog.dispatchKeyEvent(mapGameMenuConfirmKeyEvent(event))
                return@setOnKeyListener true
            }
            false
        }

        // 关闭时清理状态
        dialog.setOnDismissListener {
            commitSpecialKeys()
            prepareForInputOwnerChange()
            activeChildDialog?.dismiss()
            activeChildDialog = null
            activeChildDismissKeyHandler = null
            resetAxisNavigation()
            if (this.activeDialog == dialog) this.activeDialog = null
            if (this.activeComposeView === composeView) this.activeComposeView = null
            if (this.hardwareFocusRequestState === hardwareFocusRequest) {
                this.hardwareFocusRequestState = null
            }
            if (this.parentFocusRestoreRequestState === parentFocusRestoreRequest) {
                this.parentFocusRestoreRequestState = null
            }
            this.composeUiState = null
            guideDismissController.clear()
            bitrateCardController.stop(bitrateMenuGeneration)
            audioHapticsCardController.dispose()
            waveformHapticsCardController.dispose()
            gyroCardController.dispose()
            touchPointerSensitivityController.dispose()
            microphoneMenuController.stop()
            stopMicrophoneScroll()
            touchpadSensitivityController.dispose()
            persistDesktopMouseSpeed()
            menuStack.clear()
            onDismiss(this)
            // A zone switch made under this menu is only visible once it closes.
            game.screenDs5Touchpad.revealPending()
        }

        dialog.show()
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        applyDialogSize(dialog)
    }

    private fun handleDismissRequest(dialog: ComponentDialog) {
        // 手势返回与硬件 B 在排序/勾选模式内一致：先取消选中，再退出模式。
        if (composeUiState?.value?.specialKeyReorderMode == true) {
            cancelSpecialKeyReorderPick()
            return
        }
        if (composeUiState?.value?.specialKeySelectMode == true) {
            cancelSpecialKeySelect()
            return
        }
        if (guideDismissController.dismissIfShowing()) return
        if (!navigateBack()) dialog.cancel()
    }

    private fun handleComposeOptionClick(option: MenuOption, dialog: ComponentDialog) {
        lastActionOpenedSubmenu = false

        // Focus-dependent actions must wait until the dialog has released the game window.
        // Dismissing first also preserves the interaction order of the legacy menu.
        if (option.isWithGameFocus && !option.isKeepDialog) {
            val action = option.runnable
            if (action != null) {
                gameFocusActionRunner.dismissThenRun(Runnable(dialog::dismiss), action)
            } else {
                dialog.dismiss()
            }
            return
        }

        run(option)
        val shouldKeep = option.isKeepDialog || lastActionOpenedSubmenu
        if (!shouldKeep) dialog.dismiss()
        if (option.inlineControl is InlineControl.Toggle &&
            option.inlineControl.toggleAction == null &&
            dialog.isShowing
        ) {
            refreshCurrentMenuPage()
        } else if (option.presentation != GameMenuOptionPresentation.DEFAULT &&
            dialog.isShowing
        ) {
            refreshCurrentMenuPage()
        }
        lastActionOpenedSubmenu = false
    }

    private fun handleInlineSegmentClick(segment: SegmentOption) {
        if (segment.selected) return
        segment.runnable.run()
        refreshCurrentMenuPage()
    }

    private fun handleInlineToggle(toggle: InlineControl.Toggle) {
        val action = toggle.toggleAction ?: return
        action.run()
        refreshCurrentMenuPage()
    }

    private fun showSuperCommandHint() {
        Toast.makeText(
            game,
            getString(R.string.layout_game_menu_super_empty_text_fac9d),
            Toast.LENGTH_LONG
        ).show()
    }

    private fun getAppNameDisplay(): String {
        return try {
            val version = conn.serverVersion?.takeIf { it.isNotBlank() }
            if (version != null) {
                game.getString(R.string.game_menu_server_version, app.appName, version)
            } else {
                app.appName
            }
        } catch (_: Exception) {
            "Moonlight V+"
        }
    }

    private fun readVisibleCards(): GameMenuVisibleCards {
        return GameMenuVisibleCards(
            bitrate = game.prefConfig.showBitrateCard,
            display = game.prefConfig.showDisplaySettingsCard,
            audioHaptics = game.prefConfig.showAudioHapticsCard,
            gyro = game.prefConfig.showGyroCard,
            shortcuts = game.prefConfig.showQuickKeyCard,
            waveformHaptics = game.prefConfig.showWaveformHapticsCard
        )
    }

    private fun showCardEditorDialog() {
        registerChildDialog(
            GameMenuCardVisibilityEditor.show(
                game,
                game.prefConfig,
                forceInitialFocus = true
            ) {
                composeUiState?.let { state ->
                    state.value = state.value.copy(
                        visibleCards = readVisibleCards(),
                        customKeys = getSavedCustomKeys()
                    )
                }
            }
        )
    }

    private fun showOpacityDialog(anchor: GameMenuOpacityAnchor) {
        val currentOpacity = game.prefConfig.gameMenuOpacity.coerceIn(
            PreferenceConfiguration.MIN_GAME_MENU_OPACITY,
            PreferenceConfiguration.MAX_GAME_MENU_OPACITY
        )
        var pendingOpacity = currentOpacity
        var persistedOpacity = currentOpacity

        registerChildDialog(
            GameMenuOpacityEditor.show(
                context = game,
                anchor = anchor,
                initialOpacity = currentOpacity,
                onOpacityChange = { opacity ->
                    pendingOpacity = opacity
                    previewGameMenuOpacity(opacity)
                },
                onOpacityChangeFinished = { opacity ->
                    pendingOpacity = opacity
                    persistGameMenuOpacity(opacity)
                    persistedOpacity = opacity
                }
            ),
            onDismiss = {
                if (pendingOpacity != persistedOpacity) {
                    persistGameMenuOpacity(pendingOpacity)
                }
            }
        )
    }

    private fun previewGameMenuOpacity(opacity: Int) {
        val boundedOpacity = opacity.coerceIn(
            PreferenceConfiguration.MIN_GAME_MENU_OPACITY,
            PreferenceConfiguration.MAX_GAME_MENU_OPACITY
        )
        game.prefConfig.gameMenuOpacity = boundedOpacity
        composeUiState?.let { state ->
            state.value = state.value.copy(gameMenuOpacity = boundedOpacity)
        }
        activeDialog?.window?.let { window ->
            val layoutParams = window.attributes
            layoutParams.alpha = renderingProfile.windowAlpha(boundedOpacity)
            window.attributes = layoutParams
        }
    }

    private fun persistGameMenuOpacity(opacity: Int) {
        previewGameMenuOpacity(opacity)
        game.prefConfig.writePreferences(game)
    }

    private fun showTouchPointerSensitivityPresetManager(touchpad: Boolean = false) {
        val presets = if (touchpad) touchpadSensitivityController.snapshot().pointer.presets
            else touchPointerSensitivityController.snapshot().presets
        if (presets.isEmpty()) return

        registerChildDialog(
            AppActionSheet.show(
                context = game,
                title = getString(R.string.game_menu_touch_pointer_manage_presets),
                actions = presets.mapIndexed { index, preset ->
                    AppActionSheet.Action(
                        id = index,
                        title = preset.name,
                        opensSubmenu = true,
                        trailingText = game.getString(
                            R.string.game_menu_touch_pointer_preset_field_count,
                            preset.values.keys.count { key ->
                                if (touchpad) TouchpadPresetField.entries.any { it.key == key }
                                else TouchPointerPresetField.entries.any { it.storageKey == key }
                            }
                        )
                    )
                } + AppActionSheet.Action(
                    id = DELETE_PRESETS_ACTION_ID,
                    title = getString(R.string.game_menu_touch_pointer_delete_presets),
                    destructive = true
                ),
                onAction = { action ->
                    game.window.decorView.post {
                        if (action.id == DELETE_PRESETS_ACTION_ID) {
                            showTouchPointerPresetDeleteDialog(touchpad)
                        } else {
                            presets.getOrNull(action.id)?.let { preset ->
                                if (touchpad) showTouchpadPresetEditor(preset.id)
                                else showTouchPointerPresetEditor(preset.id)
                            }
                        }
                    }
                }
            )
        )
    }

    private fun showTouchPointerPresetEditor(presetId: String? = null) {
        val preset = presetId?.let(touchPointerSensitivityController::preset)
        val selectedFields = if (preset == null) {
            TouchPointerPresetField.entries
                .filterNotTo(linkedSetOf()) { it == TouchPointerPresetField.POINTER_ZONE_SIDE }
        } else {
            touchPointerSensitivityController.selectedFields(preset)
        }
        val fields = TouchPointerPresetField.entries.map { field ->
            TouchPointerPresetEditor.FieldOption(
                field = field,
                label = touchPointerPresetFieldLabel(field),
                value = touchPointerSensitivityController.fieldValue(field, preset),
                checked = field in selectedFields
            )
        }
        val inputState = TouchPointerPresetEditor.InputState()
        registerChildDialog(
            TouchPointerPresetEditor.show(
                context = game,
                title = getString(
                    if (preset == null) R.string.game_menu_touch_pointer_create_preset
                    else R.string.game_menu_touch_pointer_edit_preset
                ),
                initialName = preset?.name ?: touchPointerSensitivityController.defaultName(),
                fields = fields,
                inputState = inputState,
                onSave = { name, values ->
                    touchPointerSensitivityController.savePreset(preset?.id, name, values)
                }
            ),
            onDismissKey = inputState::handleDismissKey
        )
    }

    private fun showTouchPointerPresetDeleteDialog(touchpad: Boolean = false) {
        val presets = if (touchpad) touchpadSensitivityController.snapshot().pointer.presets
            else touchPointerSensitivityController.snapshot().presets
        if (presets.isEmpty()) return
        registerChildDialog(
            AppActionSheet.showMultiSelect(
                context = game,
                title = getString(R.string.game_menu_touch_pointer_delete_presets),
                actions = presets.mapIndexed { index, preset ->
                    AppActionSheet.Action(index, preset.name, checked = false, destructive = true)
                },
                confirmLabel = getString(R.string.dialog_button_delete),
                cancelLabel = getString(R.string.dialog_button_cancel),
                minimumSelectionCount = 1,
                forceInitialFocus = true,
                onConfirm = { selected ->
                    val ids = selected.mapNotNullTo(linkedSetOf()) { index ->
                        presets.getOrNull(index)?.id
                    }
                    val removed = if (touchpad) touchpadSensitivityController.removePresets(ids)
                        else touchPointerSensitivityController.removePresets(ids)
                    if (removed > 0) {
                        Toast.makeText(
                            game,
                            game.getString(
                                R.string.game_menu_touch_pointer_presets_deleted,
                                removed
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        )
    }

    private fun touchPointerPresetFieldLabel(field: TouchPointerPresetField): String = getString(
        when (field) {
            TouchPointerPresetField.POINTER_SPEED -> R.string.title_pointer_velocity_factor
            TouchPointerPresetField.INITIAL_STABLE_ZONE ->
                R.string.title_seekbar_long_press_flat_region
            TouchPointerPresetField.ZONE_DIVIDER -> R.string.title_enhanced_touch_zone_divider
            TouchPointerPresetField.POINTER_ZONE_SIDE ->
                R.string.game_menu_touch_pointer_zone_position
        }
    )

    private fun showTouchpadPresetEditor(presetId: String? = null) {
        val preset = presetId?.let(touchpadSensitivityController::preset)
        val inputState = TouchPointerPresetEditor.InputState()
        registerChildDialog(
            TouchPointerPresetEditor.show(
                context = game,
                title = getString(if (preset == null) R.string.game_menu_touch_pointer_create_preset
                    else R.string.game_menu_touch_pointer_edit_preset),
                initialName = preset?.name ?: touchpadSensitivityController.defaultName(),
                fields = TouchpadPresetField.entries.map { field ->
                    TouchPointerPresetEditor.FieldOption(
                        field, getString(field.label),
                        touchpadSensitivityController.fieldValue(field, preset),
                        preset == null || field.key in preset.values,
                        TouchPointerPresetEditor.NumericSpec(1, field.max, 10,
                            R.string.game_menu_touch_pointer_speed_value)
                    )
                },
                inputState = inputState,
                onSave = { name, values -> touchpadSensitivityController.savePreset(preset?.id, name, values) }
            ),
            onDismissKey = inputState::handleDismissKey
        )
    }

    private fun rememberControllerNavigation(event: KeyEvent) {
        // 游戏菜单里键盘也触发导航态;对话框内键盘是文本输入,由调用方只用 isGamepadNavigationSource
        if (!event.isGamepadNavigationSource() &&
            event.source and InputDevice.SOURCE_KEYBOARD == 0
        ) return
        rememberControllerNavigationForNavigation()
    }

    private fun controllerNavigationIsCurrent(): Boolean {
        return composeUiState?.value?.controllerNavigationActive == true
    }

    private fun rememberTouchNavigation() {
        composeUiState?.let { state ->
            state.value = state.value.copy(controllerNavigationActive = false)
        }
    }

    private fun rememberControllerNavigationForNavigation() {
        val wasActive = composeUiState?.value?.controllerNavigationActive == true
        composeUiState?.let { state ->
            if (!wasActive) {
                state.value = state.value.copy(controllerNavigationActive = true)
            }
        }
        if (!wasActive) {
            hardwareFocusRequestState?.let { request -> request.intValue++ }
        }
    }

    private fun registerChildDialog(
        dialog: Dialog,
        onDismiss: () -> Unit = {},
        onDismissKey: ((KeyEvent) -> Boolean)? = null
    ) {
        activeChildDialog?.takeIf { it !== dialog && it.isShowing }?.dismiss()
        prepareForInputOwnerChange()
        activeChildDialog = dialog
        activeChildDismissKeyHandler = onDismissKey

        val decorView = dialog.window?.decorView
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (!hasFocus) onMenuWindowFocusLost(dialog)
        }
        decorView?.viewTreeObserver?.addOnWindowFocusChangeListener(focusListener)
        decorView?.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                rememberControllerNavigation(event)
            }
            if (activeChildDialog === dialog && dialog.isShowing &&
                isGameMenuDiagonalKey(keyCode)
            ) {
                dialog.dispatchKeyEvent(mapGameMenuConfirmKeyEvent(event))
                true
            } else {
                false
            }
        }
        decorView?.setOnGenericMotionListener { _, event ->
            if (activeChildDialog !== dialog || !dialog.isShowing ||
                event.source and InputDevice.SOURCE_CLASS_JOYSTICK == 0
            ) {
                false
            } else {
                val axisPairs = game.controllerHandler.getGameMenuNavigationAxisPairs(event)
                axisPairs != null && dispatchControllerAxes(event.deviceId, axisPairs)
            }
        }

        dialog.setOnDismissListener {
            decorView?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusListener)
            finishChildDialog(dialog, onDismiss)
        }
    }

    private fun finishChildDialog(dialog: Dialog, onDismiss: () -> Unit) {
        val wasActive = activeChildDialog === dialog
        if (wasActive) {
            prepareForInputOwnerChange()
            activeChildDialog = null
            activeChildDismissKeyHandler = null
        }
        val decorView = dialog.window?.decorView
        decorView?.setOnKeyListener(null)
        decorView?.setOnGenericMotionListener(null)
        onDismiss()
        if (!wasActive) return
        val parentDialog = activeDialog
        val parentComposeView = activeComposeView
        parentComposeView?.post {
            if (parentDialog?.isShowing == true && activeChildDialog == null) {
                parentComposeView.requestFocus()
                parentFocusRestoreRequestState?.let { request ->
                    request.intValue++
                }
            }
        }
    }

    // --- 简单的按键数据模型 ---
    /**
     * 从存储或默认资源中获取解析好的按键数据列表
     */
    private fun getSavedCustomKeys(): List<CustomKeyData> {
        return CustomKeyRepository.load(game, showErrorToast = true)
    }

    private fun refreshComposeCustomKeys() {
        composeUiState?.let { state ->
            val keys = getSavedCustomKeys()
            val current = state.value
            state.value = current.copy(customKeys = keys)
        }
    }


    /** 解析 action id → Triple(label, iconRes, iconText)，无效返回 null。 */
    private fun resolveAction(id: String): Triple<String, Int, String?>? {
        val action = QuickActionRegistry.getBuiltin(id)
        return when {
            action != null -> {
                val label = if (action.labelRes != 0) getString(action.labelRes) else action.label
                Triple(label, action.iconRes, action.iconText)
            }
            id.startsWith("custom_") -> Triple(id.substring("custom_".length), 0, null)
            else -> null
        }
    }

    private fun buildComposeQuickActions(): List<GameMenuQuickAction> {
        return QuickActionRegistry.loadConfig(game).mapNotNull { id ->
            val (label, iconRes, iconText) = resolveAction(id) ?: return@mapNotNull null
            GameMenuQuickAction(
                id = id,
                label = label,
                iconRes = if (id == "toggle_mic" && !game.prefConfig.enableMic) {
                    QuickActionRegistry.getBuiltin(id)?.iconDisabledRes ?: iconRes
                } else {
                    iconRes
                },
                iconText = iconText,
                enabled = id != "toggle_mic" || game.prefConfig.enableMic
            )
        }
    }

    private fun refreshComposeQuickActions(editMode: Boolean? = null) {
        composeUiState?.let { state ->
            state.value = state.value.copy(
                quickActions = buildComposeQuickActions(),
                quickEditMode = editMode ?: state.value.quickEditMode
            )
        }
    }

    private fun runComposeQuickAction(id: String) {
        if (id == "toggle_mic" && !game.prefConfig.enableMic) {
            Toast.makeText(game, getString(R.string.toast_enable_mic_redirect), Toast.LENGTH_SHORT).show()
            return
        }

        if (QuickActionRegistry.getBuiltin(id)?.isWithGameFocus == true) {
            gameFocusActionRunner.dismissThenRun(
                dismiss = Runnable { activeDialog?.dismiss() },
                action = Runnable { actionExecutor.execute(id) }
            )
            return
        }

        actionExecutor.execute(id)
    }

    private fun toggleComposeQuickEdit() {
        val state = composeUiState ?: return
        state.value = state.value.copy(quickEditMode = !state.value.quickEditMode)
    }

    private fun removeComposeQuickAction(id: String) {
        val ids = QuickActionRegistry.loadConfig(game).toMutableList()
        if (ids.size <= 1 || !ids.remove(id)) return
        QuickActionRegistry.saveConfig(game, ids)
        refreshComposeQuickActions()
    }

    private fun moveComposeQuickAction(id: String, targetId: String) {
        val ids = QuickActionRegistry.loadConfig(game).toMutableList()
        val from = ids.indexOf(id)
        val target = ids.indexOf(targetId)
        if (from < 0 || target < 0 || from == target) return
        ids.add(target.coerceAtMost(ids.size), ids.removeAt(from))
        composeUiState?.let { state ->
            val actionsById = state.value.quickActions.associateBy(GameMenuQuickAction::id)
            state.value = state.value.copy(
                quickActions = ids.mapNotNull(actionsById::get)
            )
        }
        QuickActionRegistry.saveConfig(game, ids)
    }

    /**
     * 快捷按钮配置编辑器
     */
    private fun showQuickButtonEditor() {
        val currentIds = QuickActionRegistry.loadConfig(game)
        val customKeys = getSavedCustomKeys()
        val customKeyPairs = customKeys.map { arrayOf(it.name, "") }

        val allActions = QuickActionRegistry.getAllActions(customKeyPairs)

        val allIds = allActions.keys.toTypedArray()
        val allLabels = allIds.map { id ->
            val a = allActions[id]!!
            if (a.labelRes != 0) getString(a.labelRes) else a.label
        }.toTypedArray()
        registerChildDialog(AppActionSheet.showMultiSelect(
            context = game,
            title = getString(R.string.quick_button_editor_title),
            actions = allLabels.mapIndexed { index, label ->
                AppActionSheet.Action(index, label, checked = allIds[index] in currentIds)
            },
            confirmLabel = getString(R.string.game_menu_ok).trim(),
            cancelLabel = getString(R.string.game_menu_cancel).trim(),
            resetLabel = getString(R.string.quick_button_reset_default).trim(),
            minimumSelectionCount = 1,
            onConfirm = { selectedPositions ->
                val selectedIds = selectedPositions.mapTo(linkedSetOf()) { allIds[it] }
                val newIds = currentIds.filterTo(mutableListOf()) { it in selectedIds }
                allIds.filterTo(newIds) { it in selectedIds && it !in newIds }
                if (newIds.isEmpty()) newIds.add("quit")
                QuickActionRegistry.saveConfig(game, newIds)
                refreshComposeQuickActions()
            },
            onReset = {
                QuickActionRegistry.saveConfig(game, QuickActionRegistry.defaultIds(game))
                refreshComposeQuickActions()
            },
            forceInitialFocus = true
        ))
    }

    private fun currentMenuPage(): MenuPage? {
        return composeUiState?.value?.let {
            MenuPage(it.title, it.options, it.pageLayout, it.pageGeneration)
        }
    }

    private fun showMenuPage(page: MenuPage, pushCurrent: Boolean = false, replaceCurrent: Boolean = false) {
        val state = composeUiState ?: return
        commitSpecialKeys()
        val previousLayout = state.value.pageLayout
        val performanceTransition = previousLayout != page.layout &&
            (previousLayout.isPerformancePage() || page.layout.isPerformancePage())
        if (performanceTransition) prepareForInputOwnerChange()
        if (state.value.pageLayout == GameMenuPageLayout.MICROPHONE && page.layout != GameMenuPageLayout.MICROPHONE) {
            microphoneMenuController.stop()
            if (!performanceTransition) prepareForInputOwnerChange()
        }
        val restoreMicrophoneEntry = state.value.pageLayout == GameMenuPageLayout.MICROPHONE &&
            page.layout == GameMenuPageLayout.STANDARD
        if (pushCurrent && !replaceCurrent) currentMenuPage()?.let(menuStack::push)
        state.value = state.value.copy(
            title = page.title,
            options = page.options,
            isSubmenu = menuStack.isNotEmpty(),
            restoreMicrophoneEntry = restoreMicrophoneEntry,
            pageLayout = page.layout,
            // 页面切换时统一退出特殊按键的编辑/勾选状态，避免状态跨页面残留。
            specialKeyReorderMode = false,
            specialKeyPickedIndex = -1,
            specialKeySelectMode = false,
            specialKeyCheckedIndexes = emptySet(),
            pageGeneration = if (pushCurrent && !replaceCurrent) {
                state.value.pageGeneration + 1
            } else {
                page.generation
            },
            initialFocusOptionKey = if (page.layout == GameMenuPageLayout.SPECIAL_KEYS) {
                SPECIAL_KEY_ADD_FOCUS_KEY
            } else {
                performancePageFocusKey(previousLayout, page.layout)
            },
            pageFocusRequest = if (performanceTransition && state.value.controllerNavigationActive) {
                state.value.pageFocusRequest + 1
            } else state.value.pageFocusRequest
        )
        if (controllerNavigationIsCurrent()) {
            hardwareFocusRequestState?.let { request -> request.intValue++ }
        }
    }

    private fun navigateBack(): Boolean {
        if (menuStack.isEmpty()) return false
        val page = menuStack.pop()
        val currentLayout = composeUiState?.value?.pageLayout
        val freshPage = when {
            currentLayout == GameMenuPageLayout.PERF_METRICS &&
                page.layout == GameMenuPageLayout.PERF_OVERLAY ->
                page.copy(options = buildPerformancePageOptions())
            page.layout == GameMenuPageLayout.STANDARD &&
                (currentLayout == GameMenuPageLayout.PERF_OVERLAY ||
                    currentLayout == GameMenuPageLayout.TOUCH_MODE) ->
                page.copy(options = mutableListOf<MenuOption>().also(::buildNormalMenuOptions))
            else -> page
        }
        showMenuPage(freshPage)
        return true
    }

    // Game routes USB axes through this existing capability check. Performance pages
    // use the same right-stick scrolling contract as the microphone list.
    fun usesMicrophoneInput(): Boolean = activeChildDialog == null &&
        (composeUiState?.value?.pageLayout == GameMenuPageLayout.MICROPHONE ||
            composeUiState?.value?.pageLayout?.isPerformancePage() == true)

    private fun stopMicrophoneScroll() {
        handler.removeCallbacks(microphoneScroll)
        microphoneScrollSources.clear()
        microphoneScrollSource = null
    }

    private fun showMicrophoneMenu() {
        if (!game.prefConfig.enableMic || game.microphoneManager == null) {
            Toast.makeText(game, R.string.toast_enable_mic_redirect, Toast.LENGTH_SHORT).show()
            return
        }
        prepareForInputOwnerChange()
        microphoneMenuController.start { microphone ->
            composeUiState?.let { it.value = it.value.copy(microphone = microphone) }
        }
        showSubMenu(getString(R.string.mic_button),
            arrayOf(MenuOption(getString(R.string.mic_input_default), null)), GameMenuPageLayout.MICROPHONE)
    }

    /**
     * 在当前打开的 dialog 中显示一个子菜单
     */
    private fun showSubMenu(
        title: String,
        subOptions: Array<MenuOption>,
        pageLayout: GameMenuPageLayout = GameMenuPageLayout.STANDARD,
        replaceCurrent: Boolean = false,
        pageGeneration: Int = 0
    ) {
        val dialog = activeDialog
        if (dialog != null && dialog.isShowing) {
            lastActionOpenedSubmenu = true
            showMenuPage(
                MenuPage(title, subOptions.toList(), pageLayout, pageGeneration),
                pushCurrent = true,
                replaceCurrent = replaceCurrent
            )
        } else {
            showMenuDialog(title, subOptions, emptyArray(), pageLayout)
        }
    }

    @Suppress("DEPRECATION")
    private fun setupDialogProperties(dialog: ComponentDialog) {
        dialog.window?.let { window ->
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            WindowCompat.setDecorFitsSystemWindows(window, false)
            // Mirror immersive flags before the dialog can take focus and reveal system bars.
            window.decorView.systemUiVisibility = game.window.decorView.systemUiVisibility
            if (game.window.attributes.flags and
                WindowManager.LayoutParams.FLAG_FULLSCREEN != 0
            ) {
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }
            val layoutParams = window.attributes
            layoutParams.alpha = renderingProfile.windowAlpha(game.prefConfig.gameMenuOpacity)
            layoutParams.dimAmount = DIALOG_DIM_AMOUNT
            layoutParams.width = WindowManager.LayoutParams.MATCH_PARENT
            layoutParams.height = WindowManager.LayoutParams.MATCH_PARENT
            layoutParams.gravity = android.view.Gravity.FILL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            window.attributes = layoutParams
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            )
            window.setWindowAnimations(renderingProfile.dialogAnimationStyle)
        }
    }

    private fun applyDialogSize(dialog: ComponentDialog) {
        dialog.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )
    }

    /**
     * 显示特殊按键菜单
     */
    private fun showSpecialKeysMenu() {
        showSubMenu(
            getString(R.string.game_menu_send_keys),
            emptyArray(),
            GameMenuPageLayout.SPECIAL_KEYS
        )
    }

    private fun buildSpecialKeyPanelCallbacks() = SpecialKeyPanelCallbacks(
        onSend = { index ->
            // 发送读取当前预览列表，避免拖拽暂存期间索引与磁盘数据错位。
            composeUiState?.value?.customKeys?.getOrNull(index)?.let { sendKeys(it.keys) }
        },
        onAdd = { showAddCustomKeyDialog() },
        onDelete = ::showDeleteKeysDialog,
        onEdit = ::editSpecialKey,
        onReorderToggle = ::toggleSpecialKeyReorderMode,
        onPick = ::pickSpecialKey,
        onMove = ::moveSpecialKey,
        onTileTap = ::specialKeyTileTap,
        onSelectToggle = ::toggleSpecialKeySelectMode,
        onCheck = ::toggleSpecialKeyCheck,
        onSelectAll = ::selectAllSpecialKeys,
        onDeleteChecked = ::deleteCheckedSpecialKeys,
        onRemoveKey = ::removeSpecialKeyAt,
        onDragCommit = {
            commitSpecialKeys()
            pickSpecialKey(-1)
        },
        onImport = ::showSpecialKeyImportDialog,
        onShare = { showSpecialKeyShareSelection(getSavedCustomKeys()) }
    )

    private fun toggleSpecialKeyReorderMode() {
        composeUiState?.let { state ->
            val current = state.value
            val entering = !current.specialKeyReorderMode
            if (entering) {
                // 编辑模式与勾选互斥，进入编辑同时退出勾选。
                commitSpecialKeys()
                state.value = current.copy(
                    specialKeyReorderMode = true,
                    specialKeySelectMode = false,
                    specialKeyCheckedIndexes = emptySet()
                )
                return@let
            }
            commitSpecialKeys()
            state.value = current.copy(
                specialKeyReorderMode = !current.specialKeyReorderMode,
                specialKeyPickedIndex = -1
            )
        }
    }

    private fun cancelSpecialKeyReorderPick() {
        composeUiState?.let { state ->
            val current = state.value
            state.value = if (current.specialKeyPickedIndex != -1) {
                current.copy(specialKeyPickedIndex = -1)
            } else {
                current.copy(specialKeyReorderMode = false)
            }
        }
        commitSpecialKeys()
    }

    private fun toggleSpecialKeySelectMode() {
        composeUiState?.let { state ->
            val current = state.value
            val entering = !current.specialKeySelectMode
            if (entering) {
                // 勾选与编辑模式互斥：进入勾选先提交排序暂存并退出编辑。
                commitSpecialKeys()
                state.value = current.copy(
                    specialKeySelectMode = true,
                    specialKeyCheckedIndexes = emptySet(),
                    specialKeyReorderMode = false,
                    specialKeyPickedIndex = -1
                )
                return@let
            }
            state.value = current.copy(
                specialKeySelectMode = !current.specialKeySelectMode,
                specialKeyCheckedIndexes = emptySet()
            )
        }
    }

    private fun cancelSpecialKeySelect() {
        composeUiState?.let { state ->
            val current = state.value
            if (current.specialKeyCheckedIndexes.isNotEmpty()) {
                state.value = current.copy(specialKeyCheckedIndexes = emptySet())
            } else {
                state.value = current.copy(specialKeySelectMode = false)
            }
        }
    }

    private fun toggleSpecialKeyCheck(index: Int) {
        composeUiState?.let { state ->
            val current = state.value
            val checked = current.specialKeyCheckedIndexes
            val next = if (index in checked) checked - index else checked + index
            state.value = current.copy(specialKeyCheckedIndexes = next)
        }
    }

    private fun selectAllSpecialKeys() {
        composeUiState?.let { state ->
            val current = state.value
            val keys = current.customKeys
            val checked = current.specialKeyCheckedIndexes
            val next = if (keys.isNotEmpty() && checked.size == keys.size) {
                emptySet()
            } else {
                keys.indices.toSet()
            }
            state.value = current.copy(specialKeyCheckedIndexes = next)
        }
    }

    private fun deleteCheckedSpecialKeys() {
        composeUiState?.let { state ->
            val current = state.value
            val checked = current.specialKeyCheckedIndexes
            if (checked.isEmpty()) return@let
            val updated = current.customKeys
                .filterIndexed { index, _ -> index !in checked }
                .toMutableList()
            if (persistSpecialKeys(updated)) {
                // persist 内部已刷新 state，必须基于最新状态清除勾选，否则会复活已删除项。
                state.value = state.value.copy(
                    specialKeySelectMode = false,
                    specialKeyCheckedIndexes = emptySet()
                )
                Toast.makeText(
                    game,
                    game.getString(R.string.special_key_delete_success, checked.size),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun pickSpecialKey(index: Int) {
        composeUiState?.let { state ->
            state.value = state.value.copy(specialKeyPickedIndex = index)
        }
    }

    private fun moveSpecialKey(from: Int, to: Int) {
        val keys = composeUiState?.value?.customKeys ?: return
        if (from !in keys.indices || to !in keys.indices || from == to) return
        val updated = keys.toMutableList().apply { add(to, removeAt(from)) }
        // 拖动过程只更新内存预览，松手/放置后统一落盘（commitSpecialKeys）。
        // 拾取索引必须跟随到新位置，否则下一次换位会从旧格子起算导致瞬移。
        previewSpecialKeys(updated)
        composeUiState?.let { state ->
            state.value = state.value.copy(specialKeyPickedIndex = to)
        }
    }

    private fun specialKeyTileTap(index: Int) {
        composeUiState?.let { state ->
            val current = state.value
            if (!current.specialKeyReorderMode) return@let
            val picked = current.specialKeyPickedIndex
            when {
                picked == -1 -> state.value = current.copy(specialKeyPickedIndex = index)
                picked == index -> state.value = current.copy(specialKeyPickedIndex = -1)
                else -> {
                    moveSpecialKey(picked, index)
                    state.value = state.value.copy(specialKeyPickedIndex = index)
                }
            }
        }
    }

    private fun persistSpecialKeys(updated: List<CustomKeyData>): Boolean {
        pendingSpecialKeys = null
        if (!CustomKeyRepository.save(game, updated)) {
            Toast.makeText(game, R.string.toast_save_failed, Toast.LENGTH_SHORT).show()
            return false
        }
        refreshComposeCustomKeys()
        return true
    }

    /** 拖动期间的顺序只改内存预览，由 commitSpecialKeys 统一落盘。 */
    private fun previewSpecialKeys(updated: List<CustomKeyData>) {
        pendingSpecialKeys = updated
        composeUiState?.let { state ->
            state.value = state.value.copy(customKeys = updated)
        }
    }

    private fun commitSpecialKeys() {
        val pending = pendingSpecialKeys ?: return
        pendingSpecialKeys = null
        if (!CustomKeyRepository.save(game, pending)) {
            Toast.makeText(game, R.string.toast_save_failed, Toast.LENGTH_SHORT).show()
        }
        refreshComposeCustomKeys()
    }

    private fun editSpecialKey(index: Int) {
        commitSpecialKeys()
        val key = getSavedCustomKeys().getOrNull(index) ?: return
        showAddCustomKeyDialog(existingIndex = index, existing = key)
    }

    private fun removeSpecialKeyAt(index: Int) {
        commitSpecialKeys()
        val keys = getSavedCustomKeys()
        val key = keys.getOrNull(index) ?: return
        val updated = keys.toMutableList().apply { removeAt(index) }
        if (persistSpecialKeys(updated)) {
            Toast.makeText(
                game,
                game.getString(R.string.special_key_key_removed, key.name),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /** 将编辑对话框收集的 Android 键码 tag 映射为 Windows 键码串；任一键码无法映射时返回 null。 */
    private fun mapAndroidTagToWindows(tag: String): String? {
        val rawParts = tag.split(",").filter { it.isNotBlank() }
        if (rawParts.isEmpty()) return null
        val mapped = mutableListOf<String>()
        for (part in rawParts) {
            val code = part.trim().toIntOrNull() ?: return null
            val windowsCode = KeyCodeMapper.getWindowsKeyCode(code) ?: return null
            mapped.add(windowsCode)
        }
        return mapped.joinToString(",")
    }

    private fun parseWindowsKeyCodes(windowsCodes: String): ShortArray =
        windowsCodes.split(",")
            .filter { it.isNotBlank() }
            .map { it.trim().substring(2).toInt(16).toShort() }
            .toShortArray()

    private fun appendSpecialKey(name: String, shortLabel: String?, keys: ShortArray) {
        val updated = getSavedCustomKeys().toMutableList()
        updated.add(CustomKeyData(name, keys, shortLabel))
        if (persistSpecialKeys(updated)) {
            Toast.makeText(game, game.getString(R.string.toast_custom_key_saved, name), Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateSpecialKey(index: Int, name: String, shortLabel: String?, keys: ShortArray) {
        val updated = getSavedCustomKeys().toMutableList()
        if (index !in updated.indices) return
        updated[index] = CustomKeyData(name, keys, shortLabel)
        if (persistSpecialKeys(updated)) {
            Toast.makeText(game, game.getString(R.string.toast_custom_key_saved, name), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAddCustomKeyDialog(
        existingIndex: Int = -1,
        existing: CustomKeyData? = null
    ) {
        val builder = AlertDialog.Builder(game, R.style.VirtualKeyboardDialogStyle)

        val dialogView = LayoutInflater.from(game).inflate(R.layout.dialog_add_custom_key, null)
        builder.setView(dialogView)

        val dialogContent = dialogView.findViewById<LinearLayout>(R.id.dialog_content)
        val nameInput = dialogView.findViewById<EditText>(R.id.edit_text_key_name)
        val shortLabelInput = dialogView.findViewById<EditText>(R.id.edit_text_key_short_label)
        val keysDisplay = dialogView.findViewById<TextView>(R.id.text_view_key_codes)
        val clearButton = dialogView.findViewById<Button>(R.id.button_clear_keys)
        val closeButton = dialogView.findViewById<Button>(R.id.button_close_dialog)
        val saveButton = dialogView.findViewById<Button>(R.id.button_save_key)
        val nameEditor = CustomKeyNameEditor(nameInput)

        val dialog = builder.create()
        dialog.window?.apply {
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0f)
            decorView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }

        dialog.setOnKeyListener { _, keyCode, event ->
            val editingDismissKey = keyCode == KeyEvent.KEYCODE_BACK ||
                keyCode == KeyEvent.KEYCODE_ESCAPE ||
                keyCode == KeyEvent.KEYCODE_BUTTON_B
            if (nameEditor.isEditing && editingDismissKey) {
                if (event.action == KeyEvent.ACTION_UP) nameEditor.leave()
                event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP
            } else if (UiDismissKeyHandler.handle(event.action, keyCode, dialog::cancel)) {
                true
            } else if (mapGameMenuConfirmKeyCode(keyCode) != keyCode) {
                dialog.dispatchKeyEvent(mapGameMenuConfirmKeyEvent(event))
                true
            } else {
                false
            }
        }

        closeButton?.setOnClickListener { dialog.dismiss() }

        // 点击背景关闭对话框
        if (dialogView is FrameLayout) {
            dialogView.setOnClickListener { dialog.dismiss() }

            // 防止内容区域的点击事件传播到背景
            val contentArea = dialogView.getChildAt(0) // ScrollView
            contentArea?.setOnClickListener { /* block propagation */ }
        }

        // 初始化 TextView 的数据存储 (tag) 和显示 (text)
        keysDisplay.tag = ""
        keysDisplay.text = ""
        keysDisplay.setHint(R.string.dialog_hint_key_codes)
        var keysClearedByUser = false

        // 编辑模式：回填名称、短标题和按键显示；无法反查的键码通过保留机制原样持久化。
        var preservedKeys: ShortArray? = null
        var initialTag = ""
        if (existing != null) {
            nameInput.setText(existing.name)
            shortLabelInput?.setText(existing.shortLabel.orEmpty())
            val tagParts = existing.keys.map { code ->
                KeyCodeMapper.androidKeyCodeForWindowsCode(SpecialKeyLabeler.windowsHex(code))
                    ?.toString()
            }.filterNotNull()
            initialTag = tagParts.joinToString(",")
            keysDisplay.tag = initialTag
            keysDisplay.text = existing.keys.joinToString(" + ") { code ->
                val hex = SpecialKeyLabeler.windowsHex(code)
                KeyCodeMapper.displayNameForWindowsCode(hex) ?: hex
            }
            preservedKeys = existing.keys
            dialogView.findViewById<TextView>(R.id.text_view_custom_key_title)?.setText(
                R.string.dialog_title_edit_custom_key
            )
            // 二次编辑提示：不修改按键组合时，原有键码原样保留。
            dialogView.findViewById<TextView>(R.id.text_view_custom_key_hint)?.setText(
                R.string.special_key_edit_hint
            )
        }

        // 清空按钮
        clearButton?.setOnClickListener {
            keysDisplay.tag = ""
            keysDisplay.text = ""
            if (existing != null) keysClearedByUser = true
        }

        val keyboardDrawing = dialogView.findViewById<ViewGroup>(R.id.keyboard_drawing)
        val keyboardPickerController = KeyboardKeyPickerController(
            root = keyboardDrawing,
            onKeySelected = { key ->
                val androidKeyCode = key.tag.toString().removePrefix("k")
                val currentCodes = keysDisplay.tag.toString()
                keysDisplay.tag = if (currentCodes.isEmpty()) {
                    androidKeyCode
                } else {
                    "$currentCodes,$androidKeyCode"
                }

                val displayName = androidKeyCode.toIntOrNull()
                    ?.let(KeyCodeMapper::getDisplayName)
                    ?: key.text.toString()
                val currentText = keysDisplay.text.toString()
                keysDisplay.text = if (currentText.isEmpty()) {
                    displayName
                } else {
                    "$currentText + $displayName"
                }
            },
            externalViews = listOfNotNull(saveButton, closeButton, nameInput, clearButton, shortLabelInput),
            editableView = nameInput,
            isEditing = { nameEditor.isEditing },
            onEnterEditing = nameEditor::enter
        )

        // 保存按钮事件
        saveButton?.setOnClickListener {
            val name = resolveCustomKeyName(
                nameInput.text.toString(),
                keysDisplay.text.toString()
            )
            val shortLabel = shortLabelInput?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val tag = keysDisplay.tag.toString()

            if (name.isEmpty() || (tag.isBlank() && preservedKeys == null)) {
                Toast.makeText(game, R.string.toast_name_and_codes_cannot_be_empty, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (existing != null && preservedKeys != null && tag == initialTag) {
                // 按键组合未修改：保留原始键码（包括无法反查的键码）。
                updateSpecialKey(existingIndex, name, shortLabel, preservedKeys)
                dialog.dismiss()
                return@setOnClickListener
            }

            val windowsCodes = mapAndroidTagToWindows(tag)
            if (windowsCodes == null) {
                Toast.makeText(game, game.getString(R.string.error_invalid_key_code), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val newWindowsList = windowsCodes.split(",").filter { it.isNotBlank() }
            val keys = if (existing != null && preservedKeys != null && !keysClearedByUser) {
                // 用户修改组合时，无法反查的原始键码按原位置保留，
                // 可映射部分整体替换为用户新选的序列。
                mergeUnmappedKeyCodes(preservedKeys, newWindowsList)
            } else {
                parseWindowsKeyCodes(windowsCodes)
            }
            if (existing != null) {
                updateSpecialKey(existingIndex, name, shortLabel, keys)
            } else {
                appendSpecialKey(name, shortLabel, keys)
            }
            dialog.dismiss()
        }

        dialog.show()
        registerChildDialog(dialog)
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialogContent?.minimumHeight = game.resources.displayMetrics.heightPixels
        keyboardPickerController.requestInitialFocus()
    }

    private fun showDeleteKeysDialog() {
        commitSpecialKeys()
        val keys = getSavedCustomKeys()
        if (keys.isEmpty()) {
            Toast.makeText(game, R.string.toast_no_custom_keys_to_delete, Toast.LENGTH_SHORT).show()
            return
        }

        registerChildDialog(AppActionSheet.showMultiSelect(
            context = game,
            title = getString(R.string.dialog_title_select_keys_to_delete),
            actions = keys.mapIndexed { index, key ->
                AppActionSheet.Action(id = index, title = key.name, checked = false)
            },
            confirmLabel = getString(R.string.dialog_button_delete),
            cancelLabel = getString(R.string.dialog_button_cancel),
            minimumSelectionCount = 1,
            onConfirm = { selected ->
                val updated = keys.filterIndexed { index, _ -> index !in selected }.toMutableList()
                persistSpecialKeys(updated)
                Toast.makeText(game, R.string.toast_selected_keys_deleted, Toast.LENGTH_SHORT).show()
            },
            forceInitialFocus = true
        ))
    }

    // --- 特殊按键导入 / 分享 ---

    private fun showSpecialKeyImportDialog() {
        registerChildDialog(AppActionSheet.show(
            context = game,
            title = getString(R.string.special_key_import_title),
            actions = listOf(
                AppActionSheet.Action(
                    id = SPECIAL_KEY_IMPORT_SCAN_ID,
                    title = getString(R.string.special_key_import_scan)
                ),
                AppActionSheet.Action(
                    id = SPECIAL_KEY_IMPORT_IMAGE_ID,
                    title = getString(R.string.special_key_import_gallery)
                ),
                AppActionSheet.Action(
                    id = SPECIAL_KEY_IMPORT_PASTE_ID,
                    title = getString(R.string.special_key_import_paste)
                )
            ),
            onAction = { action ->
                when (action.id) {
                    SPECIAL_KEY_IMPORT_SCAN_ID -> startSpecialKeyQrScan()
                    SPECIAL_KEY_IMPORT_IMAGE_ID -> startSpecialKeyImagePick()
                    SPECIAL_KEY_IMPORT_PASTE_ID -> showSpecialKeyPasteDialog()
                }
            }
        ))
    }

    private fun startSpecialKeyQrScan() {
        try {
            val integrator = IntentIntegrator(game)
            integrator.setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            integrator.setPrompt(getString(R.string.qr_scan_prompt))
            integrator.setBeepEnabled(false)
            integrator.setOrientationLocked(false)
            integrator.initiateScan()
        } catch (e: Exception) {
            LimeLog.warning("Failed to start special key QR scan: ${e.message}")
            Toast.makeText(game, R.string.special_key_import_invalid, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startSpecialKeyImagePick() {
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            game.startActivityForResult(intent, SPECIAL_KEY_IMAGE_PICK_REQUEST)
        } catch (e: Exception) {
            LimeLog.warning("Failed to start special key image pick: ${e.message}")
            Toast.makeText(game, R.string.special_key_import_invalid, Toast.LENGTH_SHORT).show()
        }
    }

    /** Game.onActivityResult 转发入口：处理扫码与相册选图的导入结果。 */
    fun handleExternalActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode == IntentIntegrator.REQUEST_CODE) {
            val result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
            val contents = result?.contents
            if (!contents.isNullOrEmpty()) {
                importSpecialKeyPack(contents)
            }
            return true
        }
        if (requestCode == SPECIAL_KEY_IMAGE_PICK_REQUEST) {
            data?.data?.let { decodeSpecialKeyQrFromImage(it) }
            return true
        }
        return false
    }

    private fun decodeSpecialKeyQrFromImage(uri: Uri) {
        Thread {
            val text = runCatching { decodeQrTextFromUri(uri) }
                .onFailure { LimeLog.warning("Failed to decode special key QR image: ${it.message}") }
                .getOrNull()
            handler.post {
                if (text.isNullOrEmpty()) {
                    Toast.makeText(game, R.string.special_key_import_invalid, Toast.LENGTH_SHORT).show()
                } else {
                    importSpecialKeyPack(text)
                }
            }
        }.start()
    }

    private fun decodeQrTextFromUri(uri: Uri): String? {
        val resolver = game.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // inJustDecodeBounds 下 decodeStream 返回 null 属正常行为，
        // 必须区分“输入流不存在”与“仅读取尺寸”。
        val boundsStream = resolver.openInputStream(uri) ?: return null
        boundsStream.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > 1024 || bounds.outHeight / sampleSize > 1024) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val source = com.google.zxing.RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        val reader = MultiFormatReader()
        val hints = mapOf(DecodeHintType.TRY_HARDER to true)
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: NotFoundException) {
            try {
                reader.decode(BinaryBitmap(HybridBinarizer(source.rotateCounterClockwise())), hints).text
            } catch (_: NotFoundException) {
                null
            }
        } finally {
            reader.reset()
        }
    }

    private fun showSpecialKeyPasteDialog() {
        val input = EditText(game).apply {
            hint = getString(R.string.special_key_import_paste_hint)
            minLines = 3
            setSingleLine(false)
        }
        val container = FrameLayout(game).apply {
            setPadding(48, 24, 48, 12)
            addView(input)
        }
        val dialog = AlertDialog.Builder(game, R.style.VirtualKeyboardDialogStyle)
            .setTitle(R.string.special_key_import_paste)
            .setView(container)
            .setPositiveButton(R.string.game_menu_ok) { _, _ ->
                importSpecialKeyPack(input.text.toString())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener { AppDialogStyler.styleAlertDialog(dialog, game) }
        dialog.show()
        registerChildDialog(dialog)
    }

    fun importSpecialKeyPack(text: String) {
        when (val result = SpecialKeyShareCodec.decode(text)) {
            is SpecialKeyShareCodec.DecodeResult.Success ->
                showSpecialKeyImportPreview(result.pack)
            is SpecialKeyShareCodec.DecodeResult.Failure ->
                Toast.makeText(game, result.errorMessageRes, Toast.LENGTH_LONG).show()
        }
    }

    private fun showSpecialKeyImportPreview(pack: SpecialKeyShareCodec.SharePack) {
        val previewActions = pack.items.mapIndexed { index, item ->
            AppActionSheet.Action(
                id = index,
                title = item.name,
                description = specialKeyItemSummary(item),
                enabled = false
            )
        }
        // 预览与导入方式合并在同一个弹层，减少弹窗层级。
        registerChildDialog(AppActionSheet.show(
            context = game,
            title = pack.name.ifBlank { getString(R.string.special_key_import_preview_title) },
            subtitle = game.getString(R.string.special_key_import_preview_count, pack.items.size),
            actions = previewActions + listOf(
                AppActionSheet.Action(
                    id = SPECIAL_KEY_IMPORT_MERGE_ID,
                    title = getString(R.string.special_key_import_merge),
                    description = getString(R.string.special_key_import_merge_description)
                ),
                AppActionSheet.Action(
                    id = SPECIAL_KEY_IMPORT_UPDATE_ID,
                    title = getString(R.string.special_key_import_update),
                    description = getString(R.string.special_key_import_update_description)
                ),
                AppActionSheet.Action(
                    id = SPECIAL_KEY_IMPORT_DUPLICATE_ID,
                    title = getString(R.string.special_key_import_duplicate),
                    description = getString(R.string.special_key_import_duplicate_description)
                ),
                AppActionSheet.Action(
                    id = SPECIAL_KEY_IMPORT_REPLACE_ID,
                    title = getString(R.string.special_key_import_replace),
                    description = getString(R.string.special_key_import_replace_description),
                    destructive = true
                )
            ),
            onAction = { action ->
                when (action.id) {
                    SPECIAL_KEY_IMPORT_MERGE_ID -> applySpecialKeyPack(pack, SPECIAL_KEY_IMPORT_MERGE_ID)
                    SPECIAL_KEY_IMPORT_UPDATE_ID -> applySpecialKeyPack(pack, SPECIAL_KEY_IMPORT_UPDATE_ID)
                    SPECIAL_KEY_IMPORT_DUPLICATE_ID -> applySpecialKeyPack(pack, SPECIAL_KEY_IMPORT_DUPLICATE_ID)
                    SPECIAL_KEY_IMPORT_REPLACE_ID -> showSpecialKeyReplaceConfirm(pack)
                }
            }
        ))
    }

    private fun specialKeyItemSummary(item: SpecialKeyShareCodec.ShareItem): String {
        val summary = item.keys.joinToString("+") { code ->
            KeyCodeMapper.displayNameForWindowsCode(code) ?: code
        }
        return item.shortLabel?.takeIf { it.isNotBlank() } ?: summary
    }

    private fun showSpecialKeyReplaceConfirm(pack: SpecialKeyShareCodec.SharePack) {
        registerChildDialog(AppActionSheet.show(
            context = game,
            title = getString(R.string.special_key_import_replace_confirm_title),
            actions = listOf(
                AppActionSheet.Action(
                    id = SPECIAL_KEY_IMPORT_REPLACE_ID,
                    title = getString(R.string.special_key_import_replace_confirm),
                    destructive = true
                )
            ),
            onAction = { action ->
                if (action.id == SPECIAL_KEY_IMPORT_REPLACE_ID) {
                    applySpecialKeyPack(pack, SPECIAL_KEY_IMPORT_REPLACE_ID)
                }
            }
        ))
    }

    private fun applySpecialKeyPack(pack: SpecialKeyShareCodec.SharePack, strategy: Int) {
        val existing = getSavedCustomKeys().toMutableList()
        val converted = pack.items.map { item ->
            CustomKeyData(
                name = item.name,
                keys = ShortArray(item.keys.size) { index ->
                    item.keys[index].substring(2).toInt(16).toShort()
                },
                shortLabel = item.shortLabel
            )
        }

        fun signature(key: CustomKeyData): String =
            key.name.lowercase() + ":" + key.keys.joinToString(",") {
                SpecialKeyLabeler.windowsHex(it)
            }

        var added = 0
        var updatedCount = 0
        when (strategy) {
            SPECIAL_KEY_IMPORT_MERGE_ID -> {
                converted.forEach { item ->
                    if (existing.none { signature(it) == signature(item) }) {
                        existing.add(item)
                        added++
                    }
                }
            }
            SPECIAL_KEY_IMPORT_UPDATE_ID -> {
                converted.forEach { item ->
                    val index = existing.indexOfFirst { signature(it) == signature(item) }
                    if (index >= 0) {
                        existing[index] = item
                        updatedCount++
                    } else {
                        existing.add(item)
                        added++
                    }
                }
            }
            SPECIAL_KEY_IMPORT_DUPLICATE_ID -> {
                existing.addAll(converted)
                added = converted.size
            }
            SPECIAL_KEY_IMPORT_REPLACE_ID -> {
                existing.clear()
                existing.addAll(converted)
                added = converted.size
            }
        }
        if (!CustomKeyRepository.save(game, existing)) {
            Toast.makeText(game, R.string.toast_save_failed, Toast.LENGTH_SHORT).show()
            return
        }
        refreshComposeCustomKeys()
        Toast.makeText(
            game,
            game.getString(R.string.special_key_import_result, added, updatedCount),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showSpecialKeyShareSelection(keys: List<CustomKeyData>) {
        if (keys.isEmpty()) {
            Toast.makeText(game, R.string.special_key_empty_hint, Toast.LENGTH_SHORT).show()
            return
        }
        if (keys.size > SpecialKeyShareCodec.MAX_ITEMS) {
            // 超出分享包容量时禁止导出，避免导出后无法导入。
            Toast.makeText(game, R.string.special_key_import_invalid_count, Toast.LENGTH_LONG).show()
            return
        }
        // 直接进入勾选（默认全选），确认后生成二维码，减少一层弹窗。
        registerChildDialog(AppActionSheet.showMultiSelect(
            context = game,
            title = getString(R.string.special_key_share_selected),
            actions = keys.mapIndexed { index, key ->
                AppActionSheet.Action(id = index, title = key.name, checked = true)
            },
            confirmLabel = getString(R.string.game_menu_ok).trim(),
            cancelLabel = getString(R.string.game_menu_cancel).trim(),
            minimumSelectionCount = 1,
            onConfirm = { selected ->
                if (selected.size > SpecialKeyShareCodec.MAX_ITEMS) {
                    Toast.makeText(game, R.string.special_key_import_invalid_count, Toast.LENGTH_LONG).show()
                    return@showMultiSelect
                }
                val chosen = keys.filterIndexed { index, _ -> index in selected }
                showSpecialKeyQrDialog(specialKeyPackFor(chosen))
            },
            forceInitialFocus = true
        ))
    }

    private fun specialKeyPackFor(keys: List<CustomKeyData>): SpecialKeyShareCodec.SharePack =
        SpecialKeyShareCodec.SharePack(
            name = getString(R.string.special_key_pack_default_name),
            items = keys.map { key ->
                SpecialKeyShareCodec.ShareItem(
                    name = key.name,
                    shortLabel = key.shortLabel,
                    keys = key.keys.map { SpecialKeyLabeler.windowsHex(it) }
                )
            }
        )

    private fun showSpecialKeyQrDialog(pack: SpecialKeyShareCodec.SharePack) {
        val uri = SpecialKeyShareCodec.toQrUri(pack)
        if (uri == null) {
            copySpecialKeyImportText(pack)
            Toast.makeText(game, R.string.special_key_share_qr_too_large, Toast.LENGTH_LONG).show()
            return
        }
        val bitmap = createSpecialKeyQrBitmap(uri)
        val metrics = game.resources.displayMetrics
        val qrSizePx = minOf(
            metrics.widthPixels - (96 * metrics.density).toInt(),
            (260 * metrics.density).toInt()
        ).coerceAtLeast((200 * metrics.density).toInt())
        val image = ImageView(game).apply {
            layoutParams = LinearLayout.LayoutParams(
                qrSizePx,
                qrSizePx
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(bitmap)
            contentDescription = getString(R.string.special_key_share_qr_title)
        }

        fun actionButton(labelRes: Int, onClick: () -> Unit) = Button(game).apply {
            setText(labelRes)
            setBackgroundResource(R.drawable.app_button_background)
            setTextColor(android.graphics.Color.WHITE)
            isAllCaps = false
            setOnClickListener { onClick() }
        }

        val buttons = LinearLayout(game).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(0, 24, 0, 0)
            addView(
                actionButton(R.string.special_key_save_image) {
                    SpecialKeyQrSaver(game, bitmap).save()
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                actionButton(R.string.special_key_share_image) {
                    shareSpecialKeyQrImage(bitmap)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                actionButton(R.string.special_key_copy_text) {
                    copySpecialKeyImportText(pack)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
        }
        val content = LinearLayout(game).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
            addView(image)
            addView(buttons)
        }
        val dialog = AlertDialog.Builder(game, R.style.AppDialogStyle)
            .setTitle(R.string.special_key_share_qr_title)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener { AppDialogStyler.styleAlertDialog(dialog, game) }
        dialog.show()
        registerChildDialog(dialog)
    }

    private fun createSpecialKeyQrBitmap(content: String): Bitmap {
        val size = SPECIAL_KEY_QR_SIZE_PX
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val offset = y * size
            for (x in 0 until size) {
                pixels[offset + x] =
                    if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
        }
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, size, 0, 0, size, size)
        }
    }

    private fun shareSpecialKeyQrImage(bitmap: Bitmap) {
        try {
            val shareDir = java.io.File(game.cacheDir, "special_keys")
            if (!shareDir.exists()) shareDir.mkdirs()
            val imageFile = java.io.File(
                shareDir,
                "special-keys-qr-${System.currentTimeMillis()}.png"
            )
            imageFile.outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(
                game,
                "${game.packageName}.special_key_fileprovider",
                imageFile
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            game.startActivity(Intent.createChooser(intent, getString(R.string.special_key_share_image)))
        } catch (e: Exception) {
            LimeLog.warning("Failed to share special key QR: ${e.message}")
            Toast.makeText(game, R.string.special_key_qr_save_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copySpecialKeyImportText(pack: SpecialKeyShareCodec.SharePack) {
        try {
            val clipboard = game.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(
                ClipData.newPlainText("special_keys", SpecialKeyShareCodec.encodeJson(pack))
            )
            Toast.makeText(game, R.string.special_key_text_copied, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            LimeLog.warning("Failed to copy special key pack: ${e.message}")
        }
    }

    /**
     * 显示主菜单
     */
    private fun showMenu() {
        val normalOptions = mutableListOf<MenuOption>()
        val superOptions = mutableListOf<MenuOption>()

        buildNormalMenuOptions(normalOptions)
        buildSuperMenuOptions(superOptions)

        showMenuDialog(getString(R.string.game_menu_title), normalOptions.toTypedArray(), superOptions.toTypedArray())
    }

    /**
     * 构建普通菜单选项
     */
    private fun buildNormalMenuOptions(normalOptions: MutableList<MenuOption>) {
        normalOptions.add(MenuOption(getString(R.string.game_menu_toggle_keyboard), true,
            { game.toggleKeyboard() }, "game_menu_toggle_keyboard", true))

        normalOptions.add(MenuOption(getString(R.string.game_menu_toggle_host_keyboard), true,
            { actionExecutor.execute("toggle_host_keyboard") },
            "game_menu_toggle_host_keyboard", true))

        normalOptions.add(MenuOption(getString(R.string.game_menu_send_keys),
            false, { showSpecialKeysMenu() }, "game_menu_send_keys", isShowIcon = true, isKeepDialog = true,
            showChevron = true
        ))

        normalOptions.add(MenuOption(
            label = getString(R.string.game_menu_control).trim(),
            isWithGameFocus = false,
            runnable = Runnable { showTouchModeMenu() },
            iconKey = "mouse_mode",
            isShowIcon = true,
            isKeepDialog = true,
            showChevron = true,
            inlineControl = InlineControl.Segmented(buildTouchModeSegments(compactLabels = true))
        ))

        // Manual pan/zoom can still be switched on from Crown mappings. Keep its menu
        // switch visible only while it is on, so the user always has a way to turn it off.
        if (game.getisTouchOverrideEnabled()) {
            normalOptions.add(MenuOption(
                label = getString(R.string.game_menu_enable_pan_zoom).trim(),
                isWithGameFocus = false,
                runnable = Runnable {
                    Toast.makeText(game,
                        if (game.getisTouchOverrideEnabled()) getString(R.string.toast_pan_zoom_disabled) else getString(R.string.toast_pan_zoom_enabled),
                        Toast.LENGTH_SHORT).show()
                    game.setisTouchOverrideEnabled(!game.getisTouchOverrideEnabled())
                },
                iconKey = "game_menu_pan_zoom",
                isShowIcon = true,
                isKeepDialog = true,
                inlineControl = InlineControl.Toggle(game.getisTouchOverrideEnabled())
            ))
        }

        // Row and checkbox share the action and both refresh the persisted state.
        val threeFingerPanZoomToggle = Runnable {
            val enabled = !game.prefConfig.enableThreeFingerPanZoom
            game.prefConfig.enableThreeFingerPanZoom = enabled
            // Manual pan/zoom owns every contact, so leave it for the gesture that was just enabled.
            if (enabled) game.setisTouchOverrideEnabled(false)
            PreferenceManager.getDefaultSharedPreferences(game).edit {
                putBoolean(PreferenceConfiguration.THREE_FINGER_PAN_ZOOM_PREF_STRING, enabled)
            }
            Toast.makeText(game,
                if (enabled) getString(R.string.toast_three_finger_pan_zoom_enabled)
                else getString(R.string.toast_three_finger_pan_zoom_disabled),
                Toast.LENGTH_SHORT).show()
        }
        normalOptions.add(threeFingerPanZoomOption(
            label = getString(R.string.game_menu_enable_three_finger_pan_zoom).trim(),
            checked = game.prefConfig.enableThreeFingerPanZoom,
            toggle = threeFingerPanZoomToggle,
            reset = Runnable { game.resetThreeFingerPanZoomTransform() },
            resetContentDescription = getString(R.string.game_menu_pan_zoom_reset)
        ))

        val framegenState = game.getFramegenMenuState()
        val framegenSubtitle = if (!framegenState.available &&
            framegenState.activeMode == com.limelight.framegen.FramegenRuntimePlanner.MODE_OFF
        ) {
            framegenState.unavailableReasonRes?.let { getString(it) }
                ?: getString(R.string.game_menu_framegen_unavailable_generic)
        } else {
            game.getString(
                R.string.game_menu_framegen_current,
                getString(framegenModeLabelRes(framegenState.activeMode))
            )
        }
        normalOptions.add(MenuOption(
            label = getString(R.string.game_menu_framegen_mode).trim(),
            isWithGameFocus = false,
            runnable = Runnable { showFramegenModeSheet() },
            iconKey = "game_menu_toggle_performance_overlay",
            isShowIcon = true,
            isKeepDialog = true,
            subtitle = framegenSubtitle,
            showChevron = framegenState.available ||
                framegenState.activeMode != com.limelight.framegen.FramegenRuntimePlanner.MODE_OFF,
            focusKey = FRAMEGEN_ENTRY_FOCUS_KEY
        ))

        // 王冠功能
        val crownEnabled = game.isCrownFeatureEnabled
        normalOptions.add(MenuOption(
            label = getString(R.string.game_menu_crown_function),
            isWithGameFocus = false,
            runnable = if (crownEnabled) Runnable { showCrownFunctionMenu() } else null,
            iconKey = "crown_function_menu",
            isShowIcon = true,
            isKeepDialog = true,
            showChevron = crownEnabled,
            inlineControl = InlineControl.Toggle(
                checked = crownEnabled,
                toggleAction = Runnable { setCrownFeatureEnabled(!game.isCrownFeatureEnabled) }
            )
        ))

        // 性能显示
        normalOptions.add(MenuOption(
            label = getString(R.string.game_menu_toggle_performance_overlay).trim(),
            isWithGameFocus = false,
            runnable = Runnable { showPerformancePage() },
            iconKey = "game_menu_toggle_performance_overlay",
            isShowIcon = true,
            isKeepDialog = true,
            showChevron = true,
            focusKey = PERF_ENTRY_FOCUS_KEY,
            inlineControl = InlineControl.Segmented(buildPerformanceOverlaySegments())
        ))

        if (game.prefConfig.onscreenController) {
            normalOptions.add(MenuOption(
                label = getString(R.string.game_menu_toggle_virtual_controller).trim(),
                isWithGameFocus = false,
                runnable = Runnable { game.toggleVirtualController() },
                iconKey = "game_menu_toggle_virtual_controller",
                isShowIcon = true,
                isKeepDialog = true,
                inlineControl = InlineControl.Toggle(game.isVirtualControllerVisible())
            ))
        }

        if (game.prefConfig.enableMic) {
            normalOptions.add(MenuOption(getString(R.string.mic_button), false,
                { showMicrophoneMenu() }, "microphone_input", isShowIcon = true, isKeepDialog = true,
                showChevron = true))
        }

        normalOptions.add(MenuOption(getString(R.string.game_menu_disconnect), true,
            { game.disconnect() }, "game_menu_disconnect", true))

        normalOptions.add(MenuOption(getString(R.string.game_menu_disconnect_and_quit), true,
            { disconnectAndQuit() }, "game_menu_disconnect_and_quit", true))
    }

    private fun buildPerformanceOverlaySegments(): List<SegmentOption> {
        val currentMode = game.performanceOverlayMode
        return listOf(
            performanceOverlaySegment(
                label = getString(R.string.perf_overlay_hidden),
                mode = Game.PerformanceOverlayMode.HIDDEN,
                currentMode = currentMode
            ),
            performanceOverlaySegment(
                label = getString(R.string.perf_overlay_floating),
                mode = Game.PerformanceOverlayMode.FLOATING,
                currentMode = currentMode
            ),
            performanceOverlaySegment(
                label = getString(R.string.perf_overlay_locked),
                mode = Game.PerformanceOverlayMode.LOCKED,
                currentMode = currentMode
            )
        )
    }

    private fun performanceOverlaySegment(
        label: String,
        mode: Game.PerformanceOverlayMode,
        currentMode: Game.PerformanceOverlayMode
    ) = SegmentOption(
        label = label,
        selected = mode == currentMode,
        runnable = Runnable { game.setPerformanceOverlayMode(mode) }
    )

    private fun buildPerfOverlayStyleSegments(): List<SegmentOption> {
        val current = game.perfOverlayStyle
        return listOf(
            PerfHudDensity.MINI to R.string.perf_overlay_style_mini,
            PerfHudDensity.STANDARD to R.string.perf_overlay_style_standard,
            PerfHudDensity.DETAILED to R.string.perf_overlay_style_detailed,
            PerfHudDensity.CLASSIC to R.string.perf_overlay_style_classic
        ).map { (style, labelRes) ->
            SegmentOption(
                label = getString(labelRes),
                selected = style == current,
                runnable = Runnable { game.setPerfOverlayStyle(style) }
            )
        }
    }

    internal fun showPerformancePage() {
        showSubMenu(
            getString(R.string.game_menu_toggle_performance_overlay),
            buildPerformancePageOptions().toTypedArray(),
            GameMenuPageLayout.PERF_OVERLAY
        )
    }

    private fun showPerformanceMetricsPage() {
        showSubMenu(
            getString(R.string.game_menu_perf_metrics),
            buildPerformanceMetricsOptions().toTypedArray(),
            GameMenuPageLayout.PERF_METRICS
        )
    }

    private fun refreshPerformancePage() {
        composeUiState?.let { state ->
            state.value = state.value.copy(options = buildPerformancePageOptions())
        }
    }

    private fun refreshPerformanceMetricsPage() {
        composeUiState?.let { state ->
            state.value = state.value.copy(options = buildPerformanceMetricsOptions())
        }
    }

    private fun buildPerformancePageOptions(): List<MenuOption> {
        val gestureMode = game.perfOverlayGestureMode
        return listOfNotNull(
            MenuOption(
                label = getString(R.string.game_menu_toggle_performance_overlay).trim(),
                isWithGameFocus = false,
                runnable = null,
                iconKey = "game_menu_toggle_performance_overlay",
                isShowIcon = true,
                isKeepDialog = true,
                tintIcon = true,
                inlineControl = InlineControl.Segmented(
                    buildPerformanceOverlaySegments(),
                    maxWidth = 320.dp
                ),
                focusKey = PERF_MODE_FOCUS_KEY
            ),
            MenuOption(
                label = getString(R.string.game_menu_perf_overlay_style),
                isWithGameFocus = false,
                runnable = null,
                iconKey = "game_menu_perf_overlay_style",
                isShowIcon = true,
                isKeepDialog = true,
                tintIcon = true,
                inlineControl = InlineControl.Segmented(
                    buildPerfOverlayStyleSegments(),
                    maxWidth = 320.dp
                ),
                focusKey = PERF_STYLE_FOCUS_KEY
            ),
            MenuOption(
                label = getString(R.string.game_menu_perf_gestures),
                isWithGameFocus = false,
                runnable = null,
                iconKey = "game_menu_perf_gestures",
                isShowIcon = true,
                isKeepDialog = true,
                tintIcon = true,
                subtitle = if (gestureMode == com.limelight.perfhud.PerfOverlayGestures.CUSTOM)
                    getString(R.string.game_menu_perf_gestures_custom) else null,
                inlineControl = InlineControl.Segmented(
                    listOf(
                        com.limelight.perfhud.PerfOverlayGestures.FULL to R.string.game_menu_perf_gestures_full,
                        com.limelight.perfhud.PerfOverlayGestures.LONG_ONLY to R.string.game_menu_perf_gestures_long_only
                    ).map { (value, label) ->
                        SegmentOption(getString(label), value == gestureMode,
                            Runnable { game.setPerfOverlayGestureMode(value) })
                    },
                    maxWidth = 320.dp
                )
            ),
            MenuOption(
                label = getString(R.string.game_menu_perf_metrics),
                isWithGameFocus = false,
                runnable = Runnable { showPerformanceMetricsPage() },
                iconKey = "game_menu_perf_metrics",
                isShowIcon = true,
                isKeepDialog = true,
                tintIcon = true,
                showChevron = true,
                focusKey = PERF_METRICS_FOCUS_KEY
            ),
            if (game.isPerfOverlayMovable && game.hasCustomPerfOverlayPosition) MenuOption(
                label = getString(R.string.game_menu_perf_position_reset),
                isWithGameFocus = false,
                runnable = Runnable {
                    game.resetPerfOverlayPosition()
                    composeUiState?.let { state ->
                        state.value = state.value.copy(
                            options = buildPerformancePageOptions(),
                            initialFocusOptionKey = PERF_METRICS_FOCUS_KEY,
                            pageFocusRequest = state.value.pageFocusRequest + 1
                        )
                    }
                },
                iconKey = "game_menu_perf_reset",
                isShowIcon = true,
                isKeepDialog = true,
                tintIcon = true,
                focusKey = PERF_POSITION_RESET_FOCUS_KEY
            ) else null
        )
    }

    private fun buildPerformanceMetricsOptions(): List<MenuOption> {
        val selected = PerfOverlayDisplayItemsPreference.getSelectedItems(game)?.toSet()
            ?: PerfOverlayDisplayItemsPreference.getDefaultDisplayItems(game)
        val names = game.resources.getTextArray(R.array.perf_overlay_display_items_names)
        val values = game.resources.getTextArray(R.array.perf_overlay_display_items_values)
        val metricOrder = listOf("resolution", "decoder", "render_fps", "one_percent_low",
            "network_latency", "packet_loss", "decode_latency", "host_latency", "battery", "clock", "health")
        return performanceMetricEntries(names.toList(), values.toList(), UiHelper.hasDisplayableBattery(game))
            .sortedBy { (_, value) -> metricOrder.indexOf(value).let { if (it < 0) Int.MAX_VALUE else it } }
            .map { (name, value) ->
                MenuOption(
                    label = com.limelight.perfhud.PerfHudSheetText.splitIcon(name.toString()).second,
                    isWithGameFocus = false,
                    runnable = Runnable {
                        val current = PerfOverlayDisplayItemsPreference.getSelectedItems(game)?.toSet()
                            ?: PerfOverlayDisplayItemsPreference.getDefaultDisplayItems(game)
                        game.setPerfOverlayDisplayItems(togglePerformanceMetric(current, value))
                    },
                    iconKey = "perf_metric_$value",
                    isShowIcon = true,
                    isKeepDialog = true,
                    tintIcon = true,
                    inlineControl = InlineControl.Toggle(value in selected),
                    focusKey = value
                )
            }
    }

    /**
     * 构建超级菜单选项
     */
    private fun buildSuperMenuOptions(superOptions: MutableList<MenuOption>) {
        val cmdList: JsonArray? = app.cmdList
        if (cmdList != null) {
            for (i in 0 until cmdList.size()) {
                val cmd = cmdList[i].asJsonObject
                superOptions.add(MenuOption(cmd["name"].asString, true, {
                    try {
                        conn.sendSuperCmd(cmd["id"].asString)
                    } catch (e: Exception) {
                        Toast.makeText(game, game.getString(R.string.toast_super_command_error, e.message), Toast.LENGTH_SHORT).show()
                    }
                }, null, false))
            }
        }
    }

    companion object {
        private const val GAME_FOCUS_RETRY_DELAY_MS = 10L
        private const val AXIS_REPEAT_INITIAL_DELAY_MS = 350L
        private const val AXIS_REPEAT_INTERVAL_MS = 90L
        private const val DELETE_PRESETS_ACTION_ID = -1
        private const val DIALOG_DIM_AMOUNT = 0.0f
        private const val HAPTIC_FEEDBACK_SETTING = "haptic_feedback_enabled"
        private const val SPECIAL_KEY_IMAGE_PICK_REQUEST = 9302
        private const val SPECIAL_KEY_QR_SIZE_PX = 512
        private const val SPECIAL_KEY_IMPORT_SCAN_ID = 1
        private const val SPECIAL_KEY_IMPORT_IMAGE_ID = 2
        private const val SPECIAL_KEY_IMPORT_PASTE_ID = 3
        private const val SPECIAL_KEY_IMPORT_MERGE_ID = 101
        private const val SPECIAL_KEY_IMPORT_UPDATE_ID = 102
        private const val SPECIAL_KEY_IMPORT_DUPLICATE_ID = 103
        private const val SPECIAL_KEY_IMPORT_REPLACE_ID = 104

        private val ICON_MAP = mapOf(
            "game_menu_perf_gestures" to R.drawable.ic_touch_settings,
            "game_menu_perf_metrics" to R.drawable.phc_perf_monitor,
            "game_menu_perf_reset" to R.drawable.phc_action_reset,
            "perf_metric_resolution" to R.drawable.phc_perf_resolution,
            "perf_metric_decoder" to R.drawable.phc_perf_monitor,
            "perf_metric_render_fps" to R.drawable.phc_perf_gauge,
            "perf_metric_packet_loss" to R.drawable.phc_perf_signal,
            "perf_metric_network_latency" to R.drawable.phc_perf_wifi,
            "perf_metric_decode_latency" to R.drawable.phc_perf_timer,
            "perf_metric_host_latency" to R.drawable.phc_perf_timer,
            "perf_metric_battery" to R.drawable.phc_perf_battery,
            "perf_metric_one_percent_low" to R.drawable.phc_perf_gauge,
            "perf_metric_clock" to R.drawable.phc_perf_timer,
            "perf_metric_health" to R.drawable.phc_moon,
            "microphone_input" to R.drawable.ic_mic_gm,
            "game_menu_change_resolution" to R.drawable.ic_resolution_cute,
            "game_menu_toggle_keyboard" to R.drawable.ic_candy_keyboard,
            "game_menu_toggle_performance_overlay" to R.drawable.ic_candy_performance,
            "game_menu_perf_overlay_style" to R.drawable.phc_layers,
            "game_menu_toggle_virtual_controller" to R.drawable.ic_candy_controller,
            "game_menu_disconnect" to R.drawable.ic_disconnect_cute,
            "game_menu_send_keys" to R.drawable.ic_candy_send_keys,
            "game_menu_toggle_host_keyboard" to R.drawable.ic_host_keyboard,
            "game_menu_disconnect_and_quit" to R.drawable.ic_candy_quit,
            "game_menu_cancel" to R.drawable.ic_cancel_cute,
            "mouse_mode" to R.drawable.ic_candy_mouse,
            "game_menu_mouse_emulation" to R.drawable.ic_mouse_emulation_cute,
            "game_menu_enable_three_finger_pan_zoom" to R.drawable.ic_pan_zoom_cute,
            "game_menu_pan_zoom" to R.drawable.ic_pan_zoom_cute,
            "crown_function_menu" to R.drawable.ic_super_crown,
            "crown_visibility" to R.drawable.ic_ui_settings,
            "crown_touch" to R.drawable.ic_touch_settings,
            "crown_profiles" to R.drawable.ic_change,
            "crown_layout" to R.drawable.phc_action_edit,
            "crown_ai_layout" to R.drawable.ic_add_host_scan,
            "crown_back_key" to R.drawable.ic_candy_keyboard,
            "game_menu_test_local_rumble" to R.drawable.ic_rumble_cute
        )

        fun getIconForMenuOption(iconKey: String?): Int {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                return ICON_MAP.getOrDefault(iconKey, R.drawable.ic_menu_item_default)
            }
            // Compose's painterResource() rejects negative resource IDs. Older
            // Android versions intentionally hide these vector menu icons.
            return 0
        }
    }
}
