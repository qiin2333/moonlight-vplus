@file:Suppress("DEPRECATION")

package com.limelight.utils

import android.app.Activity
import android.os.Build
import com.limelight.AppView
import com.limelight.BuildConfig
import com.limelight.LimeLog
import com.limelight.PcView
import com.limelight.preferences.StreamSettings
import java.io.File
import kotlin.math.abs

/** Temporary, default-off probe shared by every Honor #923 diagnostic build. */
internal object HonorRefreshProbe {
    internal fun apply(activity: Activity) {
        if (!BuildConfig.DEBUG || Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            UiHelper.isTvDevice(activity)
        ) return

        if (activity !is PcView && activity !is AppView && activity !is StreamSettings) return

        val isHonor = arrayOf(Build.MANUFACTURER, Build.BRAND).any {
            it.equals("honor", ignoreCase = true) || it.equals("hihonor", ignoreCase = true)
        }
        if (!isHonor) return

        val screen = activity.javaClass.simpleName
        if (!File(activity.filesDir, "honor923-ui-120").isFile) {
            // OFF deliberately leaves the window untouched. Restart the app after toggling.
            LimeLog.info("HONOR923_UI OFF activity=$screen")
            return
        }

        val display = activity.windowManager.defaultDisplay
        val current = display.mode
        val target = display.supportedModes.firstOrNull {
            it.physicalWidth == current.physicalWidth &&
                it.physicalHeight == current.physicalHeight &&
                abs(it.refreshRate - 120f) <= 0.5f
        }
        if (target == null) {
            LimeLog.warning(
                "HONOR923_UI NO_MATCH activity=$screen display=${display.displayId} " +
                    "size=${current.physicalWidth}x${current.physicalHeight} targetHz=120"
            )
            return
        }

        val attributes = activity.window.attributes
        attributes.preferredDisplayModeId = target.modeId
        activity.window.attributes = attributes
        // REQUESTED confirms only the window request, not the physical or render rate.
        LimeLog.info(
            "HONOR923_UI REQUESTED activity=$screen display=${display.displayId} " +
                "current=${current.modeId}@${current.refreshRate} " +
                "requested=${target.modeId}@${target.refreshRate} " +
                "size=${target.physicalWidth}x${target.physicalHeight}"
        )
    }
}
