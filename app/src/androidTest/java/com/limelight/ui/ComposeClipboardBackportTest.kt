package com.limelight.ui

import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalClipboard
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposeClipboardBackportTest {
    @Test fun missingServiceDoesNotPreventHiddenComposition() = checkLookup(denied = false)
    @Test fun deniedServiceDoesNotPreventHiddenComposition() = checkLookup(denied = true)

    private fun checkLookup(denied: Boolean) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            var queries = 0
            var recovered = false
            lateinit var clipboard: Clipboard
            scenario.onActivity { activity ->
                val context = object : ContextWrapper(activity) {
                    override fun getSystemService(name: String): Any? {
                        if (name == Context.CLIPBOARD_SERVICE) {
                            queries++
                            if (!recovered) {
                                if (denied) throw SecurityException("clipboard denied")
                                return null
                            }
                        }
                        return super.getSystemService(name)
                    }
                }
                activity.setContentView(ComposeView(context).apply {
                    visibility = View.GONE
                    setContent {
                        val local = LocalClipboard.current
                        SideEffect { clipboard = local }
                    }
                })
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                assertEquals(0, queries)
                assertThrows(if (denied) SecurityException::class.java else NullPointerException::class.java) {
                    clipboard.nativeClipboard
                }
                assertEquals(1, queries)
                recovered = true
                val service = activity.getSystemService(Context.CLIPBOARD_SERVICE)
                repeat(2) { assertSame(service, clipboard.nativeClipboard) }
                assertEquals(2, queries)
            }
        }
    }
}
