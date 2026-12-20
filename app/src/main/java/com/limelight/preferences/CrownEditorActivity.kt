package com.limelight.preferences

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.limelight.R
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.element.CrownUnifiedActionPicker
import com.limelight.utils.UiHelper

/**
 * Standalone Crown layout editor. Hosts the same overlay hierarchy as the in-stream
 * editor so a saved profile can be rearranged without connecting to a host.
 */
class CrownEditorActivity : Activity() {

    companion object {
        const val EXTRA_CONFIG_ID = "crown_editor_config_id"

        fun createIntent(context: Context, configId: Long): Intent =
            Intent(context, CrownEditorActivity::class.java).putExtra(EXTRA_CONFIG_ID, configId)
    }

    private var controllerManager: ControllerManager? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiHelper.setLocale(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Match the stream window so the canvas keeps the same anchor basis with cutouts.
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContentView(R.layout.activity_crown_editor)

        val configId = intent.getLongExtra(EXTRA_CONFIG_ID, 0L)
        val manager = ControllerManager(findViewById(R.id.crown_editor_root), this)
        val database = manager.superConfigDatabaseHelper
        if (database == null || !database.configExists(configId)) {
            database?.close()
            finish()
            return
        }
        controllerManager = manager
        manager.pageConfigController!!.currentConfigId = configId
        val elementController = manager.elementController!!
        elementController.loadAllElement(configId)
        elementController.enterEditMode { finish() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (CrownUnifiedActionPicker.isShowing()) {
            CrownUnifiedActionPicker.dismiss()
            return
        }
        val pages = controllerManager?.superPagesController
        if (pages != null) {
            // Same as the in-stream Crown behavior: back navigates the side pages only.
            pages.returnOperation()
            return
        }
        super.onBackPressed()
    }

    override fun onPause() {
        controllerManager?.elementController?.takeIf { it.isPlaytestMode() }?.cancelActiveInput()
        super.onPause()
    }

    override fun onDestroy() {
        controllerManager?.elementController?.dispose()
        controllerManager?.superConfigDatabaseHelper?.close()
        controllerManager = null
        super.onDestroy()
    }
}
