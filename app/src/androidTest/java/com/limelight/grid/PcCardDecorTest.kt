package com.limelight.grid

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.PcView
import com.limelight.R
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.PairingManager.PairState
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.utils.AppTheme
import com.limelight.utils.easytier.LanDirectConfig
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 24)
class PcCardDecorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences = context.getSharedPreferences("AppTheme", Context.MODE_PRIVATE)
    private var savedMode: String? = null

    // XML-only resource fields can be removed from R by debug R8; resolve their stable resource names.
    private fun resource(name: String, type: String): Int =
        context.resources.getIdentifier(name, type, context.packageName).also { check(it != 0) { name } }

    @Before fun saveMode() { savedMode = preferences.getString("theme_mode", null) }
    @After fun restoreMode() { preferences.edit().putString("theme_mode", savedMode).commit() }

    private fun configured(night: Boolean, density: Int = context.resources.configuration.densityDpi): Context {
        val configuration = Configuration(context.resources.configuration)
        configuration.uiMode = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        configuration.densityDpi = density
        return context.createConfigurationContext(configuration)
    }

    @Test fun explicitThemeUsesDesiredPaletteBeforePlatformConfigurationArrives() {
        // Exercise both directions repeatedly, including the first cache population.
        for (night in listOf(true, false, true, false)) {
            preferences.edit().putString("theme_mode", if (night) "dark" else "light").commit()
            val stale = configured(!night)
            val expected = configured(night)
            for (bucket in listOf(-1, 0, 6, 11)) {
                val staleCard = PcCardDecor.selector(stale, bucket).current as GradientDrawable
                val currentCard = PcCardDecor.selector(expected, bucket).current as GradientDrawable
                assertArrayEquals(currentCard.colors, staleCard.colors)
                assertEquals(ContextCompat.getColor(expected, resource("pc_item_text_primary", "color")), PcCardDecor.textColor(stale))
                assertEquals(ContextCompat.getColor(expected, resource("pc_item_text_disabled", "color")), PcCardDecor.textColor(stale, true))
            }
            val brandCard = PcCardDecor.selector(stale, -1).current as GradientDrawable
            assertEquals(ContextCompat.getColor(expected, resource("pc_item_surface_default_center", "color")), brandCard.colors!![1])
            val glow = PcCardDecor.glow(stale, -1) as GradientDrawable
            assertEquals(ContextCompat.getColor(expected, resource("pc_item_icon_glow_start", "color")), glow.colors!![0])
        }
    }

    @Test fun cachedDrawablesDoNotShareStateBoundsOrMutableColors() {
        preferences.edit().putString("theme_mode", "light").commit()
        for (bucket in listOf(-1, 0, 11)) {
            val first = PcCardDecor.selector(context, bucket) as StateListDrawable
            val second = PcCardDecor.selector(context, bucket) as StateListDrawable
            assertNotSame(first, second)
            val original = (second.current as GradientDrawable).colors!!.clone()
            first.setBounds(0, 0, 500, 100)
            (first.current as GradientDrawable).colors = intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt())
            first.state = intArrayOf(android.R.attr.state_pressed)
            assertTrue(second.bounds.isEmpty)
            assertTrue(second.state.isEmpty())
            assertArrayEquals(original, (second.current as GradientDrawable).colors)
            assertArrayEquals(original, (PcCardDecor.selector(context, bucket).current as GradientDrawable).colors)
        }
    }

    @Test fun recycledCardDistinguishesEnrollmentProbingAndVerifiedRoute() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val certificate = instrumentation.context.assets.open("enrollment/test-only-server-cert.pem").use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        instrumentation.runOnMainSync {
            val host = ComputerDetails().apply {
                uuid = "p2p-fixture"
                name = "Fixture host"
                serverCert = certificate
                pairState = PairState.PAIRED
                state = ComputerDetails.State.OFFLINE
            }
            val themed = ContextThemeWrapper(context, R.style.AppTheme).also { AppTheme.applyTo(it) }
            val adapter = PcGridAdapter(themed, PreferenceConfiguration.readPreferences(themed))
            adapter.addComputer(PcView.ComputerObject(host))
            val parent = FrameLayout(themed)
            val card = adapter.getView(0, null, parent)
            val badge = card.findViewById<View>(R.id.grid_p2p_badge)
            val footer = card.findViewById<View>(R.id.grid_card_footer)
            val icon = card.findViewById<View>(R.id.grid_remote_icon)
            val progress = card.findViewById<View>(R.id.grid_remote_probe)
            assertEquals(View.GONE, badge.visibility)

            adapter.setEnrolledHosts(mapOf("p2p-fixture" to certificate))
            adapter.getView(0, card, parent)
            assertEquals(View.VISIBLE, footer.visibility)
            assertEquals(View.VISIBLE, badge.visibility)
            assertEquals(View.VISIBLE, icon.visibility)
            assertEquals(View.GONE, progress.visibility)
            assertTrue(card.contentDescription.contains(context.getString(R.string.lan_direct_status_ready)))
            adapter.setProbingHost("p2p-fixture")
            adapter.getView(0, card, parent)
            assertEquals(View.VISIBLE, footer.visibility)
            assertEquals(View.VISIBLE, badge.visibility)
            assertEquals(View.VISIBLE, progress.visibility)
            assertEquals(View.GONE, icon.visibility)
            assertEquals(View.INVISIBLE, card.findViewById<View>(R.id.grid_spinner).visibility)
            assertTrue(card.contentDescription.contains(context.getString(R.string.lan_direct_probe_running)))
            host.uuid = "different-host"
            adapter.getView(0, card, parent)
            assertEquals(View.GONE, progress.visibility)
            assertEquals(View.GONE, badge.visibility)
            host.uuid = "p2p-fixture"
            adapter.setProbingHost(null)

            val loopback = ComputerDetails.AddressTuple(LanDirectConfig.LOOPBACK, 47989)
            adapter.setVerifiedDirectHost(ComputerDetails(host).apply {
                state = ComputerDetails.State.ONLINE
                activeAddress = loopback
            })
            adapter.getView(0, card, parent)
            assertEquals(View.VISIBLE, badge.visibility)
            assertEquals(View.VISIBLE, icon.visibility)
            assertEquals(View.GONE, progress.visibility)
            assertTrue(card.contentDescription.contains(context.getString(R.string.lan_direct_probe_ready)))

            host.uuid = "different-host"
            adapter.getView(0, card, parent)
            assertEquals(View.GONE, badge.visibility)
            host.uuid = "p2p-fixture"

            host.state = ComputerDetails.State.ONLINE
            adapter.getView(0, card, parent)
            assertTrue(card.contentDescription.contains(context.getString(R.string.lan_direct_status_ready)))
            adapter.setEnrolledHosts(emptyMap())
            val ordinaryAddresses = listOf(
                "192.168.1.42", // LAN discovery
                "198.51.100.42", // Public IPv4
                "2001:db8::42", // Public IPv6
                "sunshine.example", // Manually configured hostname
                loopback.address // Local forwarding outside the managed EasyTier instance
            )
            for (address in ordinaryAddresses) {
                host.activeAddress = ComputerDetails.AddressTuple(address, 47989)
                adapter.getView(0, card, parent)
                assertEquals(address, View.GONE, badge.visibility)
                assertFalse(address, card.contentDescription.contains(context.getString(R.string.lan_direct_active_route)))
            }

            host.pairState = PairState.NOT_PAIRED
            host.activeAddress = ComputerDetails.AddressTuple("192.168.1.42", 47989)
            adapter.getView(0, card, parent)
            assertEquals(View.GONE, badge.visibility)

            host.state = ComputerDetails.State.OFFLINE
            host.pairState = PairState.PAIRED
            adapter.setVerifiedDirectHost(null)
            adapter.getView(0, card, parent)
            assertEquals(View.GONE, badge.visibility)
            assertEquals(View.GONE, card.findViewById<View>(R.id.grid_card_footer).visibility)
        }
    }

    @Test fun cachedGradientsRebuildForDensityAndFollowSystemNightChanges() {
        preferences.edit().putString("theme_mode", "system").commit()
        val lowDensity = PcCardDecor.glow(configured(false, 160), 0) as GradientDrawable
        val highDensity = PcCardDecor.glow(configured(false, 320), 0) as GradientDrawable
        val cachedHighDensity = PcCardDecor.glow(configured(false, 320), 0) as GradientDrawable
        assertEquals(95f, lowDensity.gradientRadius, .01f)
        assertEquals(190f, highDensity.gradientRadius, .01f)
        assertEquals(highDensity.gradientRadius, cachedHighDensity.gradientRadius, .01f)
        val light = PcCardDecor.selector(configured(false), 0).current as GradientDrawable
        val dark = PcCardDecor.selector(configured(true), 0).current as GradientDrawable
        assertFalse(light.colors!!.contentEquals(dark.colors!!))
    }

    @Test fun wallpaperDecorRetainsOriginalGradientGeometryAndTransparency() {
        preferences.edit().putString("theme_mode", "light").commit()
        val originalGlow = PcCardDecor.glow(context, -1) as GradientDrawable
        val coloredGlow = PcCardDecor.glow(context, 0) as GradientDrawable
        assertEquals(originalGlow.gradientRadius, coloredGlow.gradientRadius, .01f)
        val states = listOf(intArrayOf(), intArrayOf(android.R.attr.state_pressed), intArrayOf(android.R.attr.state_focused))
        for (state in states) {
            val original = PcCardDecor.selector(context, -1).apply { this.state = state }.current as GradientDrawable
            val colored = PcCardDecor.selector(context, 0).apply { this.state = state }.current as GradientDrawable
            assertEquals(original.orientation, colored.orientation)
            assertEquals(original.cornerRadius, colored.cornerRadius, .01f)
            assertArrayEquals(original.colors!!.map { it ushr 24 }.toIntArray(), colored.colors!!.map { it ushr 24 }.toIntArray())
        }
    }
}
