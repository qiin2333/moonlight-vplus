package com.limelight

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RouteAddressEditorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun invalidAndDuplicateInputsStayInTheFormAndAnotherPortCanBeSaved() {
        val original = HostRoute(RouteEndpoint("host.example", 47989))
        val saved = mutableListOf<Pair<RouteEndpoint, String?>>()
        compose.setContent {
            MaterialTheme {
                RouteAddressEditor(remember { FocusRequester() }, false, listOf(original), {}) { endpoint, label ->
                    saved.add(endpoint to label)
                }
            }
        }
        val add = compose.onNodeWithText(compose.activity.getString(R.string.host_route_submit))
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("host.example:65536")
        add.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.host_route_invalid)).assertIsDisplayed()
        fields[0].performTextReplacement("[fe80::1%wlan0]:47989")
        add.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.host_route_ipv6_zone)).assertIsDisplayed()
        fields[0].performTextReplacement("HOST.EXAMPLE:47989")
        add.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.host_route_duplicate)).assertIsDisplayed()
        fields[0].performTextReplacement("host.example")
        fields[1].performTextReplacement("50000")
        fields[2].performTextReplacement("  VPN  ")
        add.performClick()
        compose.runOnIdle { assertEquals(listOf(RouteEndpoint("host.example", 50000) to "VPN"), saved) }
    }

    @Test fun typingIpv6KeepsTheExistingSeparatePort() {
        val original = HostRoute(RouteEndpoint("host.example", 50000))
        val saved = mutableListOf<RouteEndpoint>()
        compose.setContent {
            MaterialTheme {
                RouteAddressEditor(remember { FocusRequester() }, false, listOf(original), {}, original) { endpoint, _ ->
                    saved.add(endpoint)
                }
            }
        }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("2001:8")
        fields[0].performTextReplacement("2001:8::1")
        compose.onNodeWithText(compose.activity.getString(R.string.host_route_submit)).performClick()
        compose.runOnIdle { assertEquals(listOf(RouteEndpoint("2001:8::1", 50000)), saved) }
    }
}
