package com.limelight.computers

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.lifecycleScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.R
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class HostRouteFallbackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun directOnlyFallbackOffersSeparateOnceAndAutomaticActions() {
        assertEquals(HostRouteLauncher.FallbackChoice.Direct,
            choose(R.string.route_launch_try_direct, emptyList(), canTryDirect = true))
        assertEquals(HostRouteLauncher.FallbackChoice.Automatic,
            choose(R.string.host_route_restore_auto, emptyList(), canTryDirect = true))
    }

    @Test fun addingDirectFallbackStillLetsTheUserChooseAnExistingAddress() {
        val route = RouteProbeResult(HostRoute(RouteEndpoint("backup.example", 48989), label = "Backup"))
        val label = compose.activity.getString(R.string.route_launch_once, "Backup")
        assertEquals(HostRouteLauncher.FallbackChoice.Once(route), choose(label, listOf(route), canTryDirect = true))
    }

    private fun choose(label: Int, routes: List<RouteProbeResult>, canTryDirect: Boolean) =
        choose(compose.activity.getString(label), routes, canTryDirect)

    private fun choose(label: String, routes: List<RouteProbeResult>, canTryDirect: Boolean): HostRouteLauncher.FallbackChoice? {
        val result = AtomicReference<HostRouteLauncher.FallbackChoice?>()
        compose.runOnUiThread {
            val activity = compose.activity
            activity.lifecycleScope.launch {
                result.set(HostRouteLauncher.chooseFallback(activity, "Preferred", routes, canTryDirect))
            }
        }
        compose.onNodeWithText(label).performClick()
        compose.waitUntil(5_000) { result.get() != null }
        return result.get()
    }
}
