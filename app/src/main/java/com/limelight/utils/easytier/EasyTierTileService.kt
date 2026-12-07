package com.limelight.utils.easytier

import android.app.Activity
import android.app.StatusBarManager
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.limelight.R
import com.easytier.jni.EasyTierVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

@RequiresApi(24)
class EasyTierTileService : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            EasyTierVpnService.requested.collect { token ->
                qsTile?.apply {
                    state = if (token != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { toggleSession() } else toggleSession()
    }

    private fun toggleSession() {
        if (!EasyTierController.tileEnabled(this)) return
        if (EasyTierVpnService.isRequested) {
            EasyTierVpnService.stop()
        } else {
            EasyTierVpnService.requestStart(this)
        }
    }

    companion object {
        fun offerTile(activity: Activity) {
            fun showHint() = Toast.makeText(activity, R.string.easytier_tile_hint, Toast.LENGTH_LONG).show()
            if (Build.VERSION.SDK_INT < 33) return showHint()
            fun unavailable() = Toast.makeText(activity, R.string.easytier_tile_unavailable, Toast.LENGTH_LONG).show()
            try {
                val statusBar = activity.getSystemService(StatusBarManager::class.java) ?: return unavailable()
                statusBar.requestAddTileService(
                        EasyTierController.tileComponent(activity), activity.getString(R.string.easytier_tile_name),
                        Icon.createWithResource(activity, R.drawable.ic_easytier_tile), activity.mainExecutor) { result ->
                    when (result) {
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED,
                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED,
                        StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS -> Unit
                        StatusBarManager.TILE_ADD_REQUEST_ERROR_NO_STATUS_BAR_SERVICE -> unavailable()
                        else -> showHint()
                    }
                }
            } catch (failure: RuntimeException) {
                android.util.Log.w("EasyTierTile", "System tile request unavailable", failure)
                unavailable()
            }
        }
    }
}
