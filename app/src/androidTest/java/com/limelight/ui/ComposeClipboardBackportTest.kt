package com.limelight.ui

import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ComposeClipboardBackportTest {
    @Test fun hiddenViewComposesWithoutLookingUpClipboard() {
        val composed = CountDownLatch(1)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val context = object : ContextWrapper(activity) {
                    override fun getSystemService(name: String): Any? {
                        assertNotEquals("Clipboard queried during mount", Context.CLIPBOARD_SERVICE, name)
                        return super.getSystemService(name)
                    }
                }
                activity.setContentView(ComposeView(context).apply {
                    visibility = View.GONE
                    setContent { SideEffect { composed.countDown() } }
                })
            }
            assertTrue("Hidden view did not compose", composed.await(5, TimeUnit.SECONDS))
        }
    }
}
