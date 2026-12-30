package com.limelight.computers

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.HostRouteJson
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import com.limelight.nvstream.http.mergeHostRoutes
import com.limelight.utils.ConfigurationSyncManager
import com.limelight.utils.easytier.isTemporaryDirectEndpoint

import org.json.JSONException
import org.json.JSONObject

import java.io.ByteArrayInputStream
import java.security.cert.CertificateEncodingException
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.LinkedList

internal data class RoutePortChange(val endpoint: RouteEndpoint, val expectedPort: Int, val observedPort: Int)

internal fun ComputerDetails.applyObservedRoutePorts(changes: List<RoutePortChange>): List<RoutePortChange> {
    val known = knownRoutes().associateBy { it.endpoint }
    val active = RouteEndpoint.fromLegacy(activeAddress)
    val accepted = changes.filter { change ->
        change.observedPort in 1..65535 && known[change.endpoint]?.httpsPort == change.expectedPort
    }
    for (change in accepted) {
        recordRoute(known.getValue(change.endpoint).copy(httpsPort = change.observedPort))
        if (change.endpoint == active) httpsPort = change.observedPort
    }
    return accepted
}

/**
 * Database manager for computer information.
 * Uses SQLiteOpenHelper for proper version management and migration handling.
 */
class ComputerDatabaseManager(c: Context) {
    private val context: Context = c.applicationContext

    private interface AddressFields {
        companion object {
            const val LOCAL = "local"
            const val REMOTE = "remote"
            const val REMOTE_FROM_STUN = "remoteAddressFromStun"
            const val MANUAL = "manual"
            const val IPv6 = "ipv6"
            const val IPv6_DISABLED = "ipv6Disabled"
            const val ADDRESS = "address"
            const val PORT = "port"
            // 持久化最后一次成功探测到的 HTTPS 端口 + 对应的 active 地址。
            // 冷启动 first-poll 之前 details.state == UNKNOWN 且 activeAddress 为 null，
            // 原本会触发 NvHTTP 走"明文 serverinfo 拿端口 → 再 HTTPS"的两次往返。
            // 把上次成功值持久化到同一 JSON blob 里（无需 schema migration），让首次
            // poll 的端口守卫命中、直接走 HTTPS。
            const val HTTPS_PORT = "httpsPort"
            const val LAST_ACTIVE = "lastActive"
        }
    }

    private val dbHelper: ComputerDatabaseHelper = ComputerDatabaseHelper(c)
    private val computerDb: SQLiteDatabase = dbHelper.writableDatabase

    init {
        dbHelper.migrateLegacyData(computerDb) { legacy ->
            val existing = getComputerByUUID(legacy.uuid!!)
            if (existing == null) {
                writeComputer(legacy, null)
            } else {
                // Keep newer pairing settings while recovering routes from older database files.
                val merged = ComputerDetails(existing)
                merged.savedRoutes = mergeHostRoutes(legacy.knownRoutes(), existing.knownRoutes())
                writeComputer(merged, existing)
            }
        }
    }

    fun close() {
        computerDb.close()
        dbHelper.close()
    }

    fun deleteComputer(details: ComputerDetails): Boolean {
        val deleted = computerDb.delete(COMPUTER_TABLE_NAME, "$COMPUTER_UUID_COLUMN_NAME=?", arrayOf(details.uuid))
        if (deleted > 0) {
            ConfigurationSyncManager.recordPairingStateChanged(context)
        }
        return deleted > 0
    }

    // Network and pairing updates may originate from a stale snapshot. Read settings inside
    // the SQLite write transaction, which also serializes writers using a different manager.
    fun updateComputer(details: ComputerDetails, allowInsert: Boolean): Boolean =
        persistComputer(details, restore = false, hasRouteSettings = false, allowInsert = allowInsert)

    fun restoreComputer(details: ComputerDetails, hasRouteSettings: Boolean): Boolean =
        persistComputer(details, restore = true, hasRouteSettings = hasRouteSettings, allowInsert = true)

    private fun persistComputer(details: ComputerDetails, restore: Boolean, hasRouteSettings: Boolean, allowInsert: Boolean): Boolean =
        transaction {
            val uuid = details.uuid ?: return@transaction false
            val previous = getComputerByUUID(uuid)
            if (previous == null && !allowInsert) return@transaction false
            val merged = ComputerDetails(details)
            if (previous != null && !restore) merged.ipv6Disabled = previous.ipv6Disabled
            if (previous != null && !hasRouteSettings && (!restore || sameCertificate(previous, merged))) {
                val previousRoutes = previous.knownRoutes()
                val previousByEndpoint = previousRoutes.associateBy { it.endpoint }
                val staleSettings = !restore && !allowInsert && merged.routeSettingsUpdatedAt < previous.routeSettingsUpdatedAt
                if (staleSettings) {
                    merged.knownRoutes().filter {
                        RouteSource.MANUAL in it.sources &&
                            previousByEndpoint[it.endpoint]?.sources?.contains(RouteSource.MANUAL) != true
                    }.forEach { merged.forgetManualRoute(it) }
                }
                merged.preferredRoute = previous.preferredRoute
                merged.routeSettingsUpdatedAt = previous.routeSettingsUpdatedAt
                val contacted = merged.availableAddresses.mapNotNull(RouteEndpoint::fromLegacy).toSet() +
                        listOfNotNull(RouteEndpoint.fromLegacy(merged.activeAddress))
                val incoming = merged.knownRoutes().map { route ->
                    val existing = previousByEndpoint[route.endpoint]
                    route.copy(
                        label = if (staleSettings) existing?.label else existing?.label ?: route.label,
                        httpsPort = if (existing != null && route.endpoint !in contacted) existing.httpsPort else route.httpsPort
                    )
                }
                merged.savedRoutes = mergeHostRoutes(previousRoutes, incoming)
            }
            // Adding a PC by address can also add a manual route to an existing host.
            if (!restore && merged.manualAddress != null && merged.manualAddress != previous?.manualAddress &&
                previous?.knownRoutes()?.any {
                    it.endpoint == RouteEndpoint.fromLegacy(merged.manualAddress) && RouteSource.MANUAL in it.sources
                } != true) {
                advanceRouteClock(merged)
            }
            writeComputer(merged, previous)
        }

    fun setPreferredRoute(uuid: String, endpoint: RouteEndpoint?): Boolean = updatePreferredRoute(uuid, endpoint, null)

    fun clearPreferredRoute(uuid: String, expected: RouteEndpoint): Boolean = updatePreferredRoute(uuid, null, expected)

    private fun updatePreferredRoute(uuid: String, endpoint: RouteEndpoint?, expected: RouteEndpoint?): Boolean = editRoutes(uuid) { details ->
        if (expected != null && details.preferredRoute != expected) return@editRoutes false
        if (endpoint != null && (details.isTemporaryDirectEndpoint(endpoint) ||
            details.knownRoutes().none { it.endpoint == endpoint })) return@editRoutes false
        if (details.preferredRoute != endpoint) {
            details.preferredRoute = endpoint
            advanceRouteClock(details)
        }
        true
    }

    fun setIpv6Disabled(uuid: String, disabled: Boolean): Boolean = editRoutes(uuid) { details ->
        details.ipv6Disabled = disabled
        true
    }

    fun addManualRoute(uuid: String, endpoint: RouteEndpoint, label: String?): Boolean = editRoutes(uuid) { details ->
        if (details.isTemporaryDirectEndpoint(endpoint)) return@editRoutes false
        val before = details.knownRoutes().firstOrNull { it.endpoint == endpoint }
        val newLabel = label?.trim()?.takeIf { it.isNotEmpty() }
        if (before == null || RouteSource.MANUAL !in before.sources || (newLabel != null && before.label != newLabel)) {
            details.recordRoute(HostRoute(endpoint, newLabel, sources = setOf(RouteSource.MANUAL)))
            advanceRouteClock(details)
        }
        true
    }

    fun updateManualRoute(uuid: String, previous: RouteEndpoint, endpoint: RouteEndpoint, label: String?): Boolean =
        editRoutes(uuid) { details ->
            val routes = details.knownRoutes()
            val route = routes.firstOrNull { it.endpoint == previous && RouteSource.MANUAL in it.sources }
                ?: return@editRoutes false
            if (details.isTemporaryDirectEndpoint(endpoint) ||
                (previous != endpoint && routes.any { it.endpoint == endpoint })) return@editRoutes false
            val newLabel = label?.trim()?.takeIf { it.isNotEmpty() }
            if (previous == endpoint) {
                if (route.label == newLabel) return@editRoutes true
                details.savedRoutes = routes.map { if (it.endpoint == previous) it.copy(label = newLabel) else it }
            } else {
                details.forgetManualRoute(route)
                details.recordRoute(HostRoute(endpoint, newLabel, sources = setOf(RouteSource.MANUAL)))
                if (details.preferredRoute == previous) details.preferredRoute = endpoint
            }
            advanceRouteClock(details)
            true
        }

    fun removeManualRoute(uuid: String, endpoint: RouteEndpoint): Boolean = editRoutes(uuid) { details ->
        val route = details.knownRoutes().firstOrNull { it.endpoint == endpoint && RouteSource.MANUAL in it.sources }
            ?: return@editRoutes false
        details.forgetManualRoute(route)
        if (details.preferredRoute == endpoint) details.preferredRoute = null
        advanceRouteClock(details)
        true
    }

    private fun ComputerDetails.forgetManualRoute(route: HostRoute) {
        val endpoint = route.endpoint
        if (RouteEndpoint.fromLegacy(manualAddress) == endpoint) manualAddress = null
        val discoveredSources = route.sources - RouteSource.MANUAL - RouteSource.LAST_ACTIVE
        val remaining = knownRoutes().filterNot { it.endpoint == endpoint }
        savedRoutes = if (discoveredSources.isNotEmpty()) {
            remaining + route.copy(label = null, sources = route.sources - RouteSource.MANUAL)
        } else {
            // Cached reachability alone must not keep a removed manual address in automatic selection.
            availableAddresses.removeAll { RouteEndpoint.fromLegacy(it) == endpoint }
            if (RouteEndpoint.fromLegacy(activeAddress) == endpoint) {
                activeAddress = null
                httpsPort = 0
            }
            remaining
        }
    }

    private fun advanceRouteClock(details: ComputerDetails) {
        val next = details.routeSettingsUpdatedAt.coerceAtMost(Long.MAX_VALUE - 1) + 1
        details.routeSettingsUpdatedAt = maxOf(System.currentTimeMillis(), next)
    }

    internal fun recordObservedRoutes(uuid: String, changes: List<RoutePortChange>): List<RoutePortChange> = transaction {
        val stored = getComputerByUUID(uuid) ?: return@transaction emptyList()
        val updated = ComputerDetails(stored)
        val accepted = updated.applyObservedRoutePorts(changes)
        if (accepted.isNotEmpty() && writeComputer(updated, stored)) accepted else emptyList()
    }

    private fun editRoutes(uuid: String, edit: (ComputerDetails) -> Boolean): Boolean = transaction {
        val previous = getComputerByUUID(uuid) ?: return@transaction false
        val updated = ComputerDetails(previous)
        edit(updated) && (!hasPersistentComputerChanged(previous, updated) || writeComputer(updated, previous))
    }

    private inline fun <T> transaction(block: () -> T): T {
        computerDb.beginTransaction()
        try {
            val result = block()
            computerDb.setTransactionSuccessful()
            return result
        } finally {
            computerDb.endTransaction()
        }
    }

    private fun writeComputer(incoming: ComputerDetails, previousDetails: ComputerDetails?): Boolean {
        val details = ComputerDetails(incoming).apply {
            if (RouteEndpoint.fromLegacy(activeAddress)?.let(::isTemporaryDirectEndpoint) == true) {
                activeAddress = previousDetails?.activeAddress
                httpsPort = previousDetails?.httpsPort ?: 0
            }
            preferredRoute = preferredRoute?.takeUnless(::isTemporaryDirectEndpoint)
            savedRoutes = savedRoutes.filterNot { isTemporaryDirectEndpoint(it.endpoint) }
            availableAddresses.removeAll { address ->
                RouteEndpoint.fromLegacy(address)?.let(::isTemporaryDirectEndpoint) == true
            }
        }
        val values = ContentValues()
        values.put(COMPUTER_UUID_COLUMN_NAME, details.uuid)
        values.put(COMPUTER_NAME_COLUMN_NAME, details.name)

        try {
            val addresses = JSONObject()
            addresses.put(AddressFields.LOCAL, tupleToJson(details.localAddress))
            addresses.put(AddressFields.REMOTE, tupleToJson(details.remoteAddress))
            if (details.remoteAddress != null && details.remoteAddressFromStun) {
                addresses.put(AddressFields.REMOTE_FROM_STUN, true)
            }
            addresses.put(AddressFields.MANUAL, tupleToJson(details.manualAddress))
            addresses.put(AddressFields.IPv6, tupleToJson(details.ipv6Address))
            addresses.put(AddressFields.IPv6_DISABLED, details.ipv6Disabled)
            // 仅持久化非默认值，保持 JSON 紧凑；读取端会 fallback 到 0/null。
            if (details.httpsPort != 0) addresses.put(AddressFields.HTTPS_PORT, details.httpsPort)
            tupleToJson(details.activeAddress)?.let { addresses.put(AddressFields.LAST_ACTIVE, it) }
            HostRouteJson.write(addresses, details.knownRoutes(), details.preferredRoute)
            addresses.put(HostRouteJson.UPDATED_AT, details.routeSettingsUpdatedAt)
            values.put(ADDRESSES_COLUMN_NAME, addresses.toString())
        } catch (e: JSONException) {
            throw RuntimeException(e)
        }

        values.put(MAC_ADDRESS_COLUMN_NAME, details.macAddress)
        try {
            if (details.serverCert != null) {
                values.put(SERVER_CERT_COLUMN_NAME, details.serverCert!!.encoded)
            } else {
                values.put(SERVER_CERT_COLUMN_NAME, null as ByteArray?)
            }
        } catch (e: CertificateEncodingException) {
            values.put(SERVER_CERT_COLUMN_NAME, null as ByteArray?)
            e.printStackTrace()
        }
        val updated = -1L != computerDb.insertWithOnConflict(
            COMPUTER_TABLE_NAME, null, values, SQLiteDatabase.CONFLICT_REPLACE
        )
        if (updated && hasPersistentComputerChanged(previousDetails, details)) {
            ConfigurationSyncManager.recordPairingStateChanged(context)
        }
        return updated
    }

    private fun hasPersistentComputerChanged(previous: ComputerDetails?, current: ComputerDetails): Boolean {
        if (previous == null) return true
        return previous.uuid != current.uuid ||
                previous.name != current.name ||
                previous.localAddress != current.localAddress ||
                previous.remoteAddress != current.remoteAddress ||
                previous.remoteAddressFromStun != current.remoteAddressFromStun ||
                previous.manualAddress != current.manualAddress ||
                previous.ipv6Address != current.ipv6Address ||
                previous.ipv6Disabled != current.ipv6Disabled ||
                previous.activeAddress != current.activeAddress ||
                previous.httpsPort != current.httpsPort ||
                previous.preferredRoute != current.preferredRoute ||
                previous.routeSettingsUpdatedAt != current.routeSettingsUpdatedAt ||
                previous.knownRoutes().associateBy { it.endpoint } != current.knownRoutes().associateBy { it.endpoint } ||
                previous.macAddress != current.macAddress ||
                !sameCertificate(previous, current)
    }

    private fun sameCertificate(left: ComputerDetails, right: ComputerDetails): Boolean {
        val leftBytes = encodedCertificate(left)
        val rightBytes = encodedCertificate(right)
        return when {
            leftBytes == null && rightBytes == null -> true
            leftBytes == null || rightBytes == null -> false
            else -> leftBytes.contentEquals(rightBytes)
        }
    }

    private fun encodedCertificate(details: ComputerDetails): ByteArray? {
        return try {
            details.serverCert?.encoded
        } catch (_: CertificateEncodingException) {
            null
        }
    }

    private fun getComputerFromCursor(c: android.database.Cursor): ComputerDetails {
        val details = ComputerDetails()

        details.uuid = c.getString(0)
        details.name = c.getString(1)
        try {
            val addresses = JSONObject(c.getString(2))
            details.localAddress = tupleFromJson(addresses, AddressFields.LOCAL)
            details.remoteAddress = tupleFromJson(addresses, AddressFields.REMOTE)
            details.remoteAddressFromStun = details.remoteAddress != null &&
                addresses.optBoolean(AddressFields.REMOTE_FROM_STUN, false)
            details.manualAddress = tupleFromJson(addresses, AddressFields.MANUAL)
            details.ipv6Address = tupleFromJson(addresses, AddressFields.IPv6)
            details.ipv6Disabled = addresses.optBoolean(AddressFields.IPv6_DISABLED, false)
            // 旧记录没有这两个字段，fallback 到 0 / null 让 first-poll 走原本的慢路径，
            // 然后 updateComputer 会把新值写回，下次冷启动起就能命中快路径。
            details.httpsPort = addresses.optInt(AddressFields.HTTPS_PORT, 0)
            details.activeAddress = tupleFromJson(addresses, AddressFields.LAST_ACTIVE)
            details.savedRoutes = HostRouteJson.routes(addresses)
            details.savedRoutes = details.savedRoutes.filterNot { details.isTemporaryDirectEndpoint(it.endpoint) }
            details.preferredRoute = HostRouteJson.preferred(addresses)?.takeUnless(details::isTemporaryDirectEndpoint)
            if (RouteEndpoint.fromLegacy(details.activeAddress)?.let(details::isTemporaryDirectEndpoint) == true) {
                details.activeAddress = null
                details.httpsPort = 0
            }
            details.routeSettingsUpdatedAt = addresses.optLong(HostRouteJson.UPDATED_AT, 0L)
        } catch (e: JSONException) {
            throw RuntimeException(e)
        }

        details.externalPort = details.remoteAddress?.port ?: NvHTTP.DEFAULT_HTTP_PORT
        details.macAddress = c.getString(3)

        try {
            val derCertData = c.getBlob(4)
            if (derCertData != null) {
                details.serverCert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(derCertData)) as X509Certificate
                details.pairState = PairingManager.PairState.PAIRED
            }
        } catch (_: CertificateException) {
        }

        details.state = ComputerDetails.State.UNKNOWN

        return details
    }

    fun getAllComputers(): List<ComputerDetails> {
        computerDb.rawQuery("SELECT * FROM $COMPUTER_TABLE_NAME", null).use { c ->
            val computerList = LinkedList<ComputerDetails>()
            while (c.moveToNext()) {
                computerList.add(getComputerFromCursor(c))
            }
            return computerList
        }
    }

    fun getComputerByName(name: String): ComputerDetails? {
        computerDb.query(
            COMPUTER_TABLE_NAME, null, "$COMPUTER_NAME_COLUMN_NAME=?",
            arrayOf(name), null, null, null
        ).use { c ->
            if (!c.moveToFirst()) {
                return null
            }
            return getComputerFromCursor(c)
        }
    }

    fun getComputerByUUID(uuid: String): ComputerDetails? {
        computerDb.query(
            COMPUTER_TABLE_NAME, null, "$COMPUTER_UUID_COLUMN_NAME=?",
            arrayOf(uuid), null, null, null
        ).use { c ->
            if (!c.moveToFirst()) {
                return null
            }
            return getComputerFromCursor(c)
        }
    }

    companion object {
        private const val COMPUTER_TABLE_NAME = "Computers"
        private const val COMPUTER_UUID_COLUMN_NAME = "UUID"
        private const val COMPUTER_NAME_COLUMN_NAME = "ComputerName"
        private const val ADDRESSES_COLUMN_NAME = "Addresses"
        private const val MAC_ADDRESS_COLUMN_NAME = "MacAddress"
        private const val SERVER_CERT_COLUMN_NAME = "ServerCert"

        @Throws(JSONException::class)
        fun tupleToJson(tuple: ComputerDetails.AddressTuple?): JSONObject? {
            if (tuple == null) {
                return null
            }
            val json = JSONObject()
            json.put(AddressFields.ADDRESS, tuple.address)
            json.put(AddressFields.PORT, tuple.port)
            return json
        }

        @Throws(JSONException::class)
        fun tupleFromJson(json: JSONObject, name: String): ComputerDetails.AddressTuple? {
            val address = json.optJSONObject(name) ?: return null
            val host = address.optString(AddressFields.ADDRESS).takeIf { it.isNotBlank() } ?: return null
            val port = address.optInt(AddressFields.PORT).takeIf { it in 1..65535 } ?: return null
            return ComputerDetails.AddressTuple(host, port)
        }
    }
}
