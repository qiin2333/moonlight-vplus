package com.limelight.gamemenu

import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.limelight.Game
import com.limelight.R
import com.limelight.StreamOverlay
import com.limelight.gamemenu.GameMenu.InlineControl
import com.limelight.gamemenu.GameMenu.MenuOption
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.ui.FloatBallPreferences

internal class OverlayControlMenu(private val game: Game) {
    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(game)

    fun entry(onOpen: () -> Unit): MenuOption {
        val enabled = buildList {
            if (game.prefConfig.enableFloatBall) add(game.getString(StreamOverlay.BALL.title))
            if (game.isCrownFeatureEnabled) add(game.getString(StreamOverlay.CROWN.title))
            if (game.virtualController != null) add(game.getString(StreamOverlay.GAMEPAD.title))
        }
        val summary = if (enabled.isEmpty()) game.getString(R.string.game_menu_option_disabled)
            else game.getString(R.string.overlay_enabled_modules, enabled.joinToString(" · "))
        return MenuOption(game.getString(R.string.overlay_center_title), false, Runnable(onOpen),
            "overlay_center", true, true, subtitle = summary, showChevron = true,
            focusKey = GameMenuPageLayout.OVERLAY_CENTER.name, tintIcon = true)
    }

    fun modules(open: (GameMenuPageLayout) -> Unit): List<MenuOption> {
        val ballEnabled = game.prefConfig.enableFloatBall
        val ballVisible = ballEnabled && game.floatBallHandler.isRequestedVisible()
        val crown = game.controllerManager.takeIf { game.isCrownFeatureEnabled }
        val crownVisible = crown?.isVisible() == true && crown.elementsRequestedVisible
        val pad = game.virtualController
        val padVisible = game.isVirtualControllerVisible()

        fun module(page: GameMenuPageLayout, icon: String, status: String,
                   visible: Boolean?, toggle: () -> Unit): MenuOption {
            val overlay = requireNotNull(page.overlay)
            val title = game.getString(overlay.title)
            return MenuOption(
                label = title, isWithGameFocus = false, runnable = Runnable { open(page) },
                iconKey = icon, isShowIcon = true, isKeepDialog = true, showChevron = true,
                subtitle = game.getString(overlay.purpose) + "\n" + status,
                subtitleMaxLines = 4, focusKey = page.name,
                tintIcon = page == GameMenuPageLayout.OVERLAY_BALL,
                inlineControl = visible?.let {
                    InlineControl.Toggle(it, Runnable(toggle), game.getString(R.string.overlay_show_module, title))
                }
            )
        }
        fun status(enabled: Boolean, visible: Boolean): String = game.getString(when {
            !enabled -> R.string.game_menu_option_disabled
            visible -> R.string.overlay_shown
            else -> R.string.perf_overlay_hidden
        })

        val ballStatus = if (ballVisible) game.getString(R.string.overlay_ball_on_return)
            else status(ballEnabled, false)
        val crownStatus = if (crownVisible && crown?.elementsSuppressedByKeyboard == true)
            game.getString(R.string.overlay_keyboard_hidden) else status(crown != null, crownVisible)
        val padStatus = when {
            pad == null && nextStreamGamepadEnabled() -> game.getString(R.string.overlay_enable_next_stream)
            pad?.keyboardSuppressed == true && pad.isVisibilityRequested -> game.getString(R.string.overlay_keyboard_hidden)
            else -> status(pad != null, padVisible)
        }
        val profile = crown?.pageConfigController?.getCurrentConfigName()
        val padLayout = pad?.let { game.resources.getStringArray(R.array.osc_layout_names)[it.layoutStyle.ordinal] }

        return listOf(
            module(GameMenuPageLayout.OVERLAY_BALL, "overlay_ball", ballStatus, ballVisible.takeIf { ballEnabled }) {
                game.floatBallHandler.toggleVisibility()
            },
            module(GameMenuPageLayout.OVERLAY_CROWN, "crown_function_menu",
                listOfNotNull(crownStatus, profile).joinToString(" · "),
                crownVisible.takeIf { crown != null && !crown.elementsSuppressedByKeyboard }) {
                game.toggleVirtualControllerVisibility()
            },
            module(GameMenuPageLayout.OVERLAY_GAMEPAD, "game_menu_toggle_virtual_controller",
                listOfNotNull(padStatus, padLayout).joinToString(" · "), padVisible.takeIf { pad != null && !pad.keyboardSuppressed }) {
                game.toggleVirtualController()
            }
        )
    }

    fun crownSwitch(toggle: () -> Unit): MenuOption {
        val config = game.controllerManager.takeIf { game.isCrownFeatureEnabled }?.pageConfigController
        val summary = config?.let {
            game.getString(if (it.isTouchEnabled()) R.string.toast_touch_enabled_short else R.string.toast_touch_disabled_short)
        }
        return sessionSwitch(game.isCrownFeatureEnabled, summary, toggle)
    }

    fun ballOptions(choose: (String, String, (String) -> Unit) -> Unit): List<MenuOption> = buildList {
        val config = game.prefConfig
        val enabled = config.enableFloatBall
        val appearance = if (enabled) FloatBallPreferences(game).appearanceSummary(config.floatBallAutoHideDelay) else null
        add(sessionSwitch(enabled, appearance) { game.floatBallHandler.setEnabledForSession(!enabled) })
        if (!enabled) return@buildList

        val values = game.resources.getStringArray(R.array.float_ball_action_values)
        val labels = game.resources.getStringArray(R.array.float_ball_action_names)
        fun gesture(titleId: Int, key: String, current: String, update: (String) -> Unit) {
            val title = game.getString(titleId)
            add(MenuOption(title, false, Runnable {
                choose(title, current) { id ->
                    prefs.edit { putString(key, id) }
                    update(id)
                }
            }, null, false, true, subtitle = labels.getOrNull(values.indexOf(current)) ?: current,
                showChevron = true, focusKey = key))
        }
        gesture(R.string.title_float_ball_single_click_action, PreferenceConfiguration.FLOAT_BALL_SINGLE_CLICK_ACTION_PREF_STRING,
            config.floatBallSingleClickAction) { config.floatBallSingleClickAction = it }
        gesture(R.string.title_float_ball_double_click_action, PreferenceConfiguration.FLOAT_BALL_DOUBLE_CLICK_ACTION_PREF_STRING,
            config.floatBallDoubleClickAction) { config.floatBallDoubleClickAction = it }
        gesture(R.string.title_float_ball_long_click_action, PreferenceConfiguration.FLOAT_BALL_LONG_CLICK_ACTION_PREF_STRING,
            config.floatBallLongClickAction) { config.floatBallLongClickAction = it }
        gesture(R.string.title_float_ball_swipe_up_action, PreferenceConfiguration.FLOAT_BALL_SWIPE_UP_ACTION_PREF_STRING,
            config.floatBallSwipeUpAction) { config.floatBallSwipeUpAction = it }
        gesture(R.string.title_float_ball_swipe_down_action, PreferenceConfiguration.FLOAT_BALL_SWIPE_DOWN_ACTION_PREF_STRING,
            config.floatBallSwipeDownAction) { config.floatBallSwipeDownAction = it }
        gesture(R.string.title_float_ball_swipe_left_action, PreferenceConfiguration.FLOAT_BALL_SWIPE_LEFT_ACTION_PREF_STRING,
            config.floatBallSwipeLeftAction) { config.floatBallSwipeLeftAction = it }
        gesture(R.string.title_float_ball_swipe_right_action, PreferenceConfiguration.FLOAT_BALL_SWIPE_RIGHT_ACTION_PREF_STRING,
            config.floatBallSwipeRightAction) { config.floatBallSwipeRightAction = it }
    }

    private fun sessionSwitch(enabled: Boolean, summary: String?, toggle: () -> Unit) =
        MenuOption(game.getString(R.string.overlay_enable_session), false, Runnable(toggle),
            null, false, true, subtitle = summary, inlineControl = InlineControl.Toggle(enabled))

    private fun nextStreamGamepadEnabled() =
        prefs.getBoolean(PreferenceConfiguration.ONSCREEN_CONTROLLER_PREF_STRING, false)

    // Gamepad presence is negotiated at stream startup. Leave this session's input mask intact.
    fun gamepadSetup(): MenuOption {
        val next = nextStreamGamepadEnabled()
        return MenuOption(game.getString(R.string.overlay_enable_next_stream), false, Runnable {
            prefs.edit { putBoolean(PreferenceConfiguration.ONSCREEN_CONTROLLER_PREF_STRING, !next) }
        }, null, false, true, inlineControl = InlineControl.Toggle(next))
    }
}
