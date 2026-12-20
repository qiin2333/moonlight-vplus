package com.limelight.binding.input.advance_setting.element

import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.preferences.CrownEditorActivity

/** ActivityScenario can resume during the transition from the portrait launcher. */
internal fun ActivityScenario<CrownEditorActivity>.awaitEditorWindow() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val deadline = SystemClock.uptimeMillis() + 5000L
    var lastSize: Pair<Int, Int>? = null
    do {
        instrumentation.waitForIdleSync()
        var readySize: Pair<Int, Int>? = null
        onActivity { activity ->
            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            if (activity.hasWindowFocus() && canvas.isShown && !canvas.isLayoutRequested &&
                canvas.width >= canvas.height && canvas.height > 0) {
                readySize = canvas.width to canvas.height
            }
        }
        if (readySize != null && readySize == lastSize) return
        lastSize = readySize
        SystemClock.sleep(16L)
    } while (SystemClock.uptimeMillis() < deadline)
    throw AssertionError("Editor did not acquire focus with a stable landscape canvas")
}
