package com.limelight.utils.easytier

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LanEnrollmentStoreFormatTest {
    private val hostKey = "85".repeat(32)
    private val primary = "udp://discovery.example:11010"
    private val backups = listOf("tcp://discovery.example:11010", "udp://backup.example:11010")

    private fun stored(configuration: JSONObject, earlierList: JSONArray? = null) = JSONObject()
        .put("configuration", configuration)
        .also { record -> earlierList?.let { record.put("discovery_peers", it) } }

    private fun baseConfiguration() = JSONObject()
        .put("version", 1).put("network_name", "remote-123").put("host_public_key", hostKey)
        .put("host_virtual_ipv4", "100.100.10.1").put("client_virtual_ipv4", "100.100.10.2")
        .put("http_port", 47989)

    private fun configuration(vararg peers: Pair<String, Any>) = baseConfiguration()
        .put("client_public_key", "34".repeat(32)).put("client_private_key", "")
        .also { configuration -> peers.forEach { (key, value) -> configuration.put(key, value) } }

    @Test
    fun readsTheListThisVersionSaves() {
        val list = JSONArray(listOf(primary) + backups)
        assertEquals(listOf(primary) + backups,
            LanEnrollmentStore.storedConfiguration(stored(configuration("discovery_peers" to list))).discoveryPeers)
    }

    @Test
    fun migratesClientKeyAndDiscoveryPeersFromPreUpgradeRecord() {
        val clientKey = "42".repeat(32)
        val peers = listOf(primary) + backups
        val record = stored(baseConfiguration().put("discovery_peer", primary), JSONArray(peers))
            .put("version", 2).put("state", "active")
            .put("host_uuid", "legacy-host")
            .put("host_certificate_sha256", "11".repeat(32))
            .put("client_certificate_sha256", "22".repeat(32))
            .put("client_public_key", clientKey)

        val migrated = LanEnrollmentStore.storedConfiguration(record)
        assertEquals(clientKey, migrated.clientPublicKeyHex)
        assertEquals("", migrated.clientPrivateKeyHex)
        assertEquals(peers, migrated.discoveryPeers)
    }

    @Test
    fun readsWhatAnEarlierVersionSaved() {
        // The first peer was in the configuration, the backups beside it.
        assertEquals(listOf(primary),
            LanEnrollmentStore.storedConfiguration(stored(configuration("discovery_peer" to primary))).discoveryPeers)
        assertEquals(listOf(primary) + backups, LanEnrollmentStore.storedConfiguration(
            stored(configuration("discovery_peer" to primary), JSONArray(listOf(primary) + backups))).discoveryPeers)
        // A list that does not start with the configured peer was never used by that version.
        assertEquals(listOf(primary), LanEnrollmentStore.storedConfiguration(
            stored(configuration("discovery_peer" to primary), JSONArray(listOf(backups.first(), primary)))).discoveryPeers)
    }

    @Test
    fun rejectsAConfigurationNoVersionCouldHaveSaved() {
        val invalid = listOf(
            stored(configuration()),
            stored(configuration("discovery_peer" to primary, "discovery_peers" to JSONArray(listOf(primary)))),
            stored(configuration("discovery_peer" to "wss://discovery.example:11010")),
            stored(configuration("discovery_peer" to primary), JSONArray(listOf(primary))),
            stored(configuration("discovery_peer" to primary), JSONArray(listOf(primary, backups.first(), backups.last(), "udp://x.example:1"))),
            stored(configuration("discovery_peer" to primary), JSONArray(listOf(primary, 47989))),
            stored(configuration("discovery_peers" to JSONArray(listOf(primary, primary)))),
            stored(configuration("discovery_peers" to JSONArray())),
            stored(configuration("discovery_peers" to primary)),
        )
        for (record in invalid) {
            assertThrows(IllegalArgumentException::class.java) { LanEnrollmentStore.storedConfiguration(record) }
        }
    }
}
