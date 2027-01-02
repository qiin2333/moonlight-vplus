package com.easytier.jni

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.BuildConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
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

    private fun strictConfig(name: String, ip: String) = config(name, ip) + "\n" + """
        p2p_only = true
        enable_encryption = true
        disable_relay_data = true
        [secure_mode]
        enabled = true
        [experimental_strict_data]
        advertise_v1 = true
        require_v1 = true
        expected_peer_keys = ["0:${"5a".repeat(32)}"]
    """.trimIndent()

    private fun instances(): JSONObject = JSONObject(requireNotNull(StrictEasyTierJNI.listInstances(256)))

    private fun manualInstances(): JSONObject = JSONObject(EasyTierJNI.collectNetworkInfos()).optJSONObject("map") ?: JSONObject()

    private fun assumeArm64Jni() {
        val translatedArm64 = InstrumentationRegistry.getArguments().getString("translatedArm64") == "true"
        assumeTrue(Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" || translatedArm64)
    }

    private fun assumeStrictJni() {
        assumeArm64Jni()
        assumeTrue(BuildConfig.LAN_STRICT_EASYTIER_SHA256.isNotEmpty())
    }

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
        assumeStrictJni()
        assertEquals(1, StrictEasyTierJNI.strictDataVersion())
        val snapshot = StrictEasyTierJNI.collectNetworkInfos(256)
        assertNotNull(JSONObject(requireNotNull(snapshot)))
    }

    @Test
    fun deletingOneInstanceKeepsTheOtherRunning() {
        assumeStrictJni()
        val suffix = UUID.randomUUID().toString().replace("-", "")
        val first = "probe-a-$suffix"
        val second = "probe-b-$suffix"
        try {
            assertEquals(0, StrictEasyTierJNI.runNetworkInstance(strictConfig(first, "10.198.40.1")))
            assertEquals(0, StrictEasyTierJNI.runNetworkInstance(strictConfig(second, "10.198.41.1")))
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
    fun strictRuntimeRejectsAConfigWithoutItsTransportRequirements() {
        assumeStrictJni()
        val name = "no-strict-policy-${UUID.randomUUID()}"
        val transportError = "Strict direct transport requires encryption, no TUN, and no relay"

        fun assertRejected(config: String, expectedMessage: String) {
            val error = assertThrows(RuntimeException::class.java) {
                StrictEasyTierJNI.runNetworkInstance(config)
            }
            assertEquals(expectedMessage, error.message)
            assertFalse(instances().has(name))
        }

        try {
            assertRejected(config(name, "10.198.40.1"), transportError)
            val directConfig = strictConfig(name, "10.198.40.1")
            for (flag in listOf("no_tun", "p2p_only", "enable_encryption", "disable_relay_data")) {
                assertRejected(directConfig.replace("$flag = true", "$flag = false"), transportError)
            }
            for (flag in listOf("advertise_v1", "require_v1")) {
                assertRejected(
                    directConfig.replace("$flag = true", "$flag = false"),
                    "Strict direct transport requires v1 and enrolled peer keys",
                )
            }
        } finally {
            runCatching { StrictEasyTierJNI.deleteNetworkInstance(name) }
        }
    }

    @Test
    fun manualRuntimeStartsAndStopsThroughTheStockJniFacade() {
        assumeArm64Jni()
        val name = "manual-${UUID.randomUUID()}"
        val manualConfig = config(name, "10.198.40.1")
        try {
            assertEquals(0, EasyTierJNI.parseConfig(manualConfig))
            assertEquals(0, EasyTierJNI.runNetworkInstance(manualConfig))
            waitUntil("The manual instance must publish its IPv4 network") {
                val instance = manualInstances().optJSONObject(name)
                instance?.optBoolean("running") == true &&
                    instance.optJSONObject("my_node_info")?.optJSONObject("virtual_ipv4") != null
            }
            val snapshot = manualInstances().getJSONObject(name)
            val ipv4 = snapshot.getJSONObject("my_node_info").getJSONObject("virtual_ipv4")
            assertEquals(0x0AC62801, ipv4.getJSONObject("address").getInt("addr"))
            assertEquals(24, ipv4.getInt("network_length"))
            assertEquals(0, snapshot.getJSONArray("routes").length())
            assertEquals(0, snapshot.getJSONArray("peers").length())

            assertEquals(0, EasyTierJNI.stopAllInstances())
            waitUntil("The manual instance must stop") { !manualInstances().has(name) }
            assertEquals(0, JSONObject(EasyTierJNI.collectNetworkInfos()).getJSONObject("map").length())
        } finally {
            runCatching { EasyTierJNI.stopAllInstances() }
        }
    }

    @Test
    fun stoppingEitherModeKeepsTheOtherSameNamedInstanceRunning() {
        assumeStrictJni()
        val name = "shared-name-${UUID.randomUUID()}"
        val directConfig = strictConfig(name, "10.198.41.1")
        try {
            assertEquals(0, EasyTierJNI.runNetworkInstance(config(name, "10.198.40.1")))
            assertEquals(0, StrictEasyTierJNI.runNetworkInstance(directConfig))
            waitUntil("Both independent instances with the same name must start") {
                manualInstances().has(name) && instances().has(name)
            }

            assertEquals(0, StrictEasyTierJNI.deleteNetworkInstance(name))
            waitUntil("Stopping strict direct must leave the same-named manual instance running") {
                !instances().has(name) && manualInstances().has(name)
            }

            assertEquals(0, StrictEasyTierJNI.runNetworkInstance(directConfig))
            waitUntil("The strict instance must restart") { instances().has(name) }
            assertEquals(0, EasyTierJNI.stopAllInstances())
            waitUntil("Stopping manual instances must leave the same-named strict instance running") {
                !manualInstances().has(name) && instances().has(name)
            }
        } finally {
            runCatching { EasyTierJNI.stopAllInstances() }
            runCatching { StrictEasyTierJNI.deleteNetworkInstance(name) }
        }
    }
}
