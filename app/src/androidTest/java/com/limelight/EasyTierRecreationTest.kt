package com.limelight

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.SystemClock
import android.view.View
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class EasyTierRecreationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun autoStartedTunnelSurvivesRecreationAndStopsWhenActivityFinishes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assumeTrue("Requires VPN consent on the test emulator", VpnService.prepare(context) == null)
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        fun vpnNetwork() = connectivity.allNetworks.firstOrNull {
            connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        assumeTrue("Requires an idle VPN", vpnNetwork() == null)

        val prefs = context.getSharedPreferences("easytier_preferences", Context.MODE_PRIVATE)
        val autoStart = "auto_start_on_app_launch"
        val config = "toml_config_string"
        val previousAutoStart = prefs.all[autoStart] as? Boolean
        val previousConfig = prefs.getString(config, null)
        try {
            prefs.edit().putBoolean(autoStart, true).putString(config, """
                instance_name = "Default"
                ipv4 = "10.253.253.1/24"
                dhcp = false
                listeners = []
            """.trimIndent()).commit()
            ActivityScenario.launch(PcView::class.java).use { scenario ->
                await("VPN startup") { vpnNetwork() != null }
                val network = vpnNetwork()
                var owner: Any? = null
                scenario.onActivity { owner = it.onRetainNonConfigurationInstance() }
                assertNotNull(owner)
                scenario.recreate()
                scenario.onActivity { assertEquals(owner, it.onRetainNonConfigurationInstance()) }
                assertEquals(network, vpnNetwork())
                fun clickPanelAction(label: Int) {
                    var text = ""
                    scenario.onActivity {
                        text = it.getString(label)
                        it.findViewById<View>(R.id.easyTierControlButton).performClick()
                    }
                    compose.onNodeWithText(text).performClick()
                }
                clickPanelAction(R.string.dialog_button_stop)
                await("Stop must disconnect VPN while the home screen is open") { vpnNetwork() == null }
                clickPanelAction(R.string.dialog_button_start)
                await("VPN restart after manual stop") { vpnNetwork() != null }
            }
            await("VPN shutdown") { vpnNetwork() == null }
        } finally {
            prefs.edit().apply {
                if (previousAutoStart == null) remove(autoStart) else putBoolean(autoStart, previousAutoStart)
                putString(config, previousConfig)
            }.commit()
        }
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue(message, condition())
    }
}
