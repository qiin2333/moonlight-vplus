package com.easytier.jni

import androidx.test.ext.junit.runners.AndroidJUnit4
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

    private fun instances(): JSONObject = JSONObject(requireNotNull(StrictEasyTierJNI.listInstances(256)))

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
        assumeTrue(LanDirectRuntime.isFeatureEnabled())
        assertEquals(1, StrictEasyTierJNI.strictDataVersion())
        val snapshot = StrictEasyTierJNI.collectNetworkInfos(256)
        assertNotNull(JSONObject(requireNotNull(snapshot)))
    }

    @Test
    fun deletingOneInstanceKeepsTheOtherRunning() {
        assumeTrue(LanDirectRuntime.isFeatureEnabled())
        val suffix = UUID.randomUUID().toString().replace("-", "")
        val first = "probe-a-$suffix"
        val second = "probe-b-$suffix"
        try {
            assertEquals(0, StrictEasyTierJNI.runNetworkInstance(config(first, "10.198.40.1")))
            assertEquals(0, StrictEasyTierJNI.runNetworkInstance(config(second, "10.198.41.1")))
            waitUntil("Both instances must start") { instances().has(first) && instances().has(second) }
            assertEquals(0, StrictEasyTierJNI.deleteNetworkInstance(first))
            waitUntil("Only the requested instance must stop") { !instances().has(first) && instances().has(second) }
            val remaining = instances()
            assertFalse(remaining.has(first))
            assertTrue(remaining.has(second))
        } finally {
            runCatching { StrictEasyTierJNI.deleteNetworkInstance(first) }
            runCatching { StrictEasyTierJNI.deleteNetworkInstance(second) }
        }
    }

    @Test
    fun stoppingTheManualRuntimeKeepsTheStrictInstance() {
        assumeTrue(LanDirectRuntime.isFeatureEnabled())
        val suffix = UUID.randomUUID().toString().replace("-", "")
        val manual = "manual-$suffix"
        val strict = "strict-$suffix"
        try {
            assertEquals(0, EasyTierJNI.runNetworkInstance(config(manual, "10.198.40.1")))
            assertEquals(0, StrictEasyTierJNI.runNetworkInstance(config(strict, "10.198.41.1")))
            waitUntil("The manual and strict instances must start in their own runtimes") {
                val manualInstances = JSONObject(EasyTierJNI.collectNetworkInfos()).optJSONObject("map")
                manualInstances?.has(manual) == true && !manualInstances.has(strict) &&
                        instances().has(strict) && !instances().has(manual)
            }
            assertEquals(0, EasyTierJNI.stopAllInstances())
            assertTrue(instances().has(strict))
        } finally {
            runCatching { EasyTierJNI.stopAllInstances() }
            runCatching { StrictEasyTierJNI.deleteNetworkInstance(strict) }
        }
    }
}
