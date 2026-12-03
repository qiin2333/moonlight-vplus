package com.easytier.jni

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.utils.easytier.LanDirectRuntime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class EasyTierInstanceLifecycleTest {
    private fun config(name: String, ip: String) = """
        instance_name = "$name"
        hostname = "$name"
        ipv4 = "$ip/24"
        dhcp = false
        listeners = []
        stun_servers = []
        stun_servers_v6 = []
        [network_identity]
        network_name = "$name"
        network_secret = "disposable-lifecycle-test"
        [flags]
        no_tun = true
        disable_upnp = true
        enable_ipv6 = false
    """.trimIndent()

    private fun instances(): JSONObject = JSONObject(requireNotNull(EasyTierJNI.listInstances(256)))

    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(200)
        }
        throw AssertionError(message)
    }

    @Test
    fun strictRuntimeExposesTheExpectedJniVersionAndSnapshot() {
        assumeTrue(LanDirectRuntime.isFeatureEnabled(InstrumentationRegistry.getInstrumentation().targetContext))
        assertEquals(1, EasyTierJNI.strictDataVersion())
        val snapshot = EasyTierJNI.collectNetworkInfos(256)
        assertNotNull(JSONObject(requireNotNull(snapshot)))
    }

    @Test
    fun deletingOneInstanceKeepsTheOtherRunning() {
        assumeTrue(LanDirectRuntime.isFeatureEnabled(InstrumentationRegistry.getInstrumentation().targetContext))
        val suffix = UUID.randomUUID().toString().replace("-", "")
        val first = "probe-a-$suffix"
        val second = "probe-b-$suffix"
        try {
            assertEquals(0, EasyTierJNI.runNetworkInstance(config(first, "10.198.40.1")))
            assertEquals(0, EasyTierJNI.runNetworkInstance(config(second, "10.198.41.1")))
            waitUntil("Both instances must start") { instances().has(first) && instances().has(second) }
            assertEquals(0, EasyTierJNI.deleteNetworkInstance(first))
            waitUntil("Only the requested instance must stop") { !instances().has(first) && instances().has(second) }
            val remaining = instances()
            assertFalse(remaining.has(first))
            assertTrue(remaining.has(second))
        } finally {
            runCatching { EasyTierJNI.deleteNetworkInstance(first) }
            runCatching { EasyTierJNI.deleteNetworkInstance(second) }
        }
    }

}
