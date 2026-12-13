package com.limelight.binding.input.advance_setting.ai

import android.content.Context
import androidx.core.content.edit
import java.util.Locale

/** Device-local associations for confirmed launchable games. The desktop/launcher decision is made by the caller. */
class CrownAiProfileMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("crown_ai_game_profiles", Context.MODE_PRIVATE)

    fun remember(hostUuid: String, appId: Int, configId: Long, canvasWidth: Int = 0, canvasHeight: Int = 0) {
        if (configId < 0) return
        val key = gameKey(hostUuid, appId) ?: return
        synchronized(lock) {
            prefs.edit {
                putLong(key, configId)
                if (canvasWidth > 0 && canvasHeight > 0) {
                    putString("$key.canvas", "${canvasWidth}x$canvasHeight")
                } else {
                    remove("$key.canvas")
                }
            }
        }
    }

    fun lookup(hostUuid: String, appId: Int, canvasWidth: Int = 0, canvasHeight: Int = 0): Long? {
        val key = gameKey(hostUuid, appId) ?: return null
        synchronized(lock) {
            if (canvasWidth != 0 || canvasHeight != 0) {
                if (canvasWidth <= 0 || canvasHeight <= 0 ||
                    prefs.getString("$key.canvas", null) != "${canvasWidth}x$canvasHeight") return null
            }
            return prefs.getLong(key, -1L).takeIf { it >= 0L }
        }
    }

    fun forget(hostUuid: String, appId: Int) {
        val key = gameKey(hostUuid, appId) ?: return
        synchronized(lock) {
            prefs.edit { remove(key).remove("$key.canvas") }
        }
    }

    internal fun forgetProfile(configId: Long) {
        synchronized(lock) {
            prefs.edit {
                for ((key, value) in prefs.all) {
                    if (value == configId) remove(key).remove("$key.canvas")
                }
            }
        }
    }

    private fun gameKey(hostUuid: String, appId: Int): String? {
        if (hostUuid.isBlank() || appId <= 0) return null
        return "${hostUuid.trim().lowercase(Locale.ROOT)}:$appId"
    }

    private companion object {
        val lock = Any()
    }
}
