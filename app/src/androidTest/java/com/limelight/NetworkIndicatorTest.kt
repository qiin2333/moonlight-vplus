package com.limelight

import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class NetworkIndicatorTest {
    @Test fun warningCollapsesThenRecoveryHidesTheLamp() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var indicator: FrameLayout
            lateinit var content: FrameLayout
            lateinit var label: View
            lateinit var manager: NotificationOverlayManager
            val elapsed = CountDownLatch(1)
            scenario.onActivity {
                indicator = FrameLayout(it)
                content = FrameLayout(it).apply { setPadding(3, 3, 3, 3) }
                label = View(it)
                content.addView(label)
                indicator.addView(content)
                it.setContentView(indicator)
                manager = NotificationOverlayManager(indicator, content, label)
                manager.show()
                assertEquals(View.VISIBLE, label.visibility)
                val expanded = (8 * it.resources.displayMetrics.density).roundToInt()
                assertEquals(expanded, content.paddingStart)
                assertEquals(expanded, content.paddingEnd)
                indicator.postDelayed({ elapsed.countDown() }, 5100)
            }
            check(elapsed.await(10, TimeUnit.SECONDS))
            scenario.onActivity {
                assertEquals(View.GONE, label.visibility)
                assertEquals(View.VISIBLE, indicator.visibility)
                assertEquals(3, content.paddingStart)
                assertEquals(3, content.paddingEnd)
                manager.onConnectionRecovered()
                assertEquals(View.GONE, indicator.visibility)
                manager.show()
                assertEquals(View.VISIBLE, indicator.visibility)
                assertEquals(View.GONE, label.visibility)
                manager.reset()
                manager.show()
                assertEquals(View.VISIBLE, label.visibility)
                manager.setHiding(true)
                assertEquals(View.GONE, indicator.visibility)
                manager.setHiding(false)
                assertEquals(View.GONE, label.visibility)
                assertEquals(View.VISIBLE, indicator.visibility)
                assertEquals(3, content.paddingStart)
                assertEquals(3, content.paddingEnd)
                manager.reset()
                assertEquals(View.GONE, indicator.visibility)
            }
        }
    }
}
