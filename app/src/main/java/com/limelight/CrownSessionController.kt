package com.limelight

import android.widget.Toast
import com.limelight.binding.input.advance_setting.ControllerManager

class CrownSessionController(
    private val game: Game,
    private val controllerManagerProvider: () -> ControllerManager?
) {
    var backKeyMenuMode: Game.BackKeyMenuMode = Game.BackKeyMenuMode.GAME_MENU
        private set

    fun setBackKeyMenuMode(mode: Game.BackKeyMenuMode) {
        backKeyMenuMode = mode
    }

    fun toggleElementsVisibility() {
        val manager = controllerManagerProvider() ?: return
        val visible = !manager.elementsRequestedVisible
        manager.setElementsVisible(visible)
        Toast.makeText(game, if (visible) R.string.toast_elements_visible else R.string.toast_elements_hidden,
            Toast.LENGTH_SHORT).show()
    }

    fun toggleBackKeyMenuType() {
        when (backKeyMenuMode) {
            Game.BackKeyMenuMode.GAME_MENU -> enterCrownMode()
            Game.BackKeyMenuMode.CROWN_MODE -> exitCrownMode()
            Game.BackKeyMenuMode.NO_MENU, Game.BackKeyMenuMode.NO_MENU_LOCKED -> backKeyMenuMode = Game.BackKeyMenuMode.GAME_MENU
        }
    }

    private fun enterCrownMode() {
        backKeyMenuMode = Game.BackKeyMenuMode.CROWN_MODE
        controllerManagerProvider()?.setElementsVisible(true)
        Toast.makeText(game, game.getString(R.string.toast_back_key_menu_switch_2), Toast.LENGTH_SHORT).show()
    }

    private fun exitCrownMode() {
        backKeyMenuMode = Game.BackKeyMenuMode.GAME_MENU
        Toast.makeText(game, game.getString(R.string.toast_back_key_menu_switch_1), Toast.LENGTH_SHORT).show()
    }
}
