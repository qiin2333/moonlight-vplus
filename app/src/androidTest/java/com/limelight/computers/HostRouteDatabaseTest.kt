package com.limelight.computers

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.nvstream.http.RouteSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate

@RunWith(AndroidJUnit4::class)
class HostRouteDatabaseTest {
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        private val prefix = "host-routes-test-${System.nanoTime()}-"
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = baseContext.getDatabasePath(prefix + name)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
            baseContext.openOrCreateDatabase(prefix + name, mode, factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
            baseContext.openOrCreateDatabase(prefix + name, mode, factory, errorHandler)
        override fun deleteDatabase(name: String) = baseContext.deleteDatabase(prefix + name)
        override fun getSharedPreferences(name: String, mode: Int) = baseContext.getSharedPreferences(prefix + name, mode)
    }

    @After fun cleanup() {
        context.deleteDatabase("computers.db")
        context.deleteDatabase("computers3.db")
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
    }

    private fun withDatabase(block: (ComputerDatabaseManager) -> Unit) {
        val db = ComputerDatabaseManager(context)
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    @Test fun editingAndRemovingPreferredManualAddressSurvivesReloadAndStalePoll() {
        val legacy = RouteEndpoint("old.example", 47989)
        val edited = RouteEndpoint("backup.example", 49089)
        val local = RouteEndpoint("desk.local", 47989)
        val cert = KeyStore.getInstance("AndroidCAStore").apply { load(null) }.let { roots ->
            roots.getCertificate(roots.aliases().nextElement()) as X509Certificate
        }
        withDatabase { manager ->
            val host = ComputerDetails().apply {
                uuid = "pc"
                name = "Desk"
                serverCert = cert
                manualAddress = legacy.asTuple()
                localAddress = local.asTuple()
                activeAddress = legacy.asTuple()
                httpsPort = 47984
            }
            assertTrue(manager.updateComputer(host, allowInsert = true))
            assertTrue(manager.setPreferredRoute("pc", legacy))
            assertFalse(manager.updateManualRoute("pc", legacy, local, "Duplicate"))
            assertTrue(manager.updateManualRoute("pc", legacy, edited, "Backup"))
            val current = manager.getComputerByUUID("pc")!!
            assertEquals(edited, current.preferredRoute)
            assertFalse(manager.clearPreferredRoute("pc", legacy))
            assertNull(current.manualAddress)
            assertNull(current.activeAddress)
            assertEquals(setOf(edited, local), current.knownRoutes().map { it.endpoint }.toSet())
            assertTrue(manager.updateManualRoute("pc", edited, edited, null))
            val stale = manager.getComputerByUUID("pc")!!
            assertNull(stale.knownRoutes().first { it.endpoint == edited }.label)
            stale.activeAddress = edited.asTuple()
            assertTrue(manager.removeManualRoute("pc", edited))
            assertTrue(manager.updateComputer(stale, allowInsert = false))
        }
        withDatabase { manager ->
            val host = manager.getComputerByUUID("pc")!!
            assertEquals(cert, host.serverCert)
            assertNull(host.preferredRoute)
            assertEquals(listOf(local), host.knownRoutes().map { it.endpoint })
        }
    }

    @Test fun delayedPollKeepsTheRediscoveredAddressAfterDatabaseReload() {
        val old = RouteEndpoint("192.168.1.2", 47989)
        val next = RouteEndpoint("192.168.1.3", 47989)
        withDatabase { manager ->
            val host = ComputerDetails().apply {
                uuid = "pc"
                name = "Desk"
                localAddress = old.asTuple()
                activeAddress = localAddress
            }
            assertTrue(manager.updateComputer(host, allowInsert = true))
            val live = manager.getComputerByUUID("pc")!!
            val tuple = PollingTuple(live, null)
            val key = pollKeyFor(live, tuple, 1)
            val delayed = ComputerDetails(live)
            val newer = ComputerDetails(live).apply {
                localAddress = next.asTuple()
                activeAddress = localAddress
            }
            assertTrue(manager.updateComputer(newer, allowInsert = true))
            tuple.publishRediscovery(newer)
            val updated = ComputerDetails(live).apply { update(key.reconcileReply(delayed, live)) }
            val stored = manager.getComputerByUUID("pc")!!.apply { update(updated) }
            assertTrue(manager.updateComputer(stored, allowInsert = false))
        }
        withDatabase { manager ->
            val reloaded = manager.getComputerByUUID("pc")!!
            assertEquals(next.asTuple(), reloaded.localAddress)
            assertEquals(listOf(next), reloaded.savedRoutes.map { it.endpoint })
        }
    }

    @Test fun changingDiscoveredAddressesDoesNotAccumulateRoutesAcrossReloads() {
        val manual = RouteEndpoint("office.example", 47989)
        withDatabase { manager ->
            val host = ComputerDetails().apply {
                uuid = "pc"
                name = "Desk"
                localAddress = RouteEndpoint("192.168.1.2", 47989).asTuple()
                remoteAddress = RouteEndpoint("203.0.113.2", 47989).asTuple()
                activeAddress = localAddress
            }
            assertTrue(manager.updateComputer(host, allowInsert = true))
            assertTrue(manager.addManualRoute("pc", manual, "Office"))
            for (n in 3..7) {
                val updated = manager.getComputerByUUID("pc")!!
                updated.localAddress = RouteEndpoint("192.168.1.$n", 47989).asTuple()
                updated.remoteAddress = RouteEndpoint("203.0.113.$n", 47989).asTuple()
                updated.activeAddress = updated.localAddress
                assertTrue(manager.updateComputer(updated, allowInsert = false))
            }
        }
        withDatabase { manager ->
            val stored = manager.getComputerByUUID("pc")!!.savedRoutes.associateBy { it.endpoint }
            assertEquals(setOf(manual, RouteEndpoint("192.168.1.7", 47989), RouteEndpoint("203.0.113.7", 47989)), stored.keys)
            assertEquals("Office", stored.getValue(manual).label)
        }
    }

    @Test fun removingManualAliasKeepsIndependentDiscovery() {
        val endpoint = RouteEndpoint("desk.local", 47989)
        withDatabase { manager ->
            val host = ComputerDetails().apply {
                uuid = "pc"
                name = "Desk"
                manualAddress = endpoint.asTuple()
                localAddress = endpoint.asTuple()
                recordRoute(HostRoute(endpoint, "Backup", sources = setOf(RouteSource.MANUAL, RouteSource.MDNS)))
            }
            assertTrue(manager.updateComputer(host, allowInsert = true))
            assertTrue(manager.setPreferredRoute("pc", endpoint))
            assertTrue(manager.removeManualRoute("pc", endpoint))
            val updated = manager.getComputerByUUID("pc")!!
            assertNull(updated.manualAddress)
            assertNull(updated.preferredRoute)
            val discovered = updated.knownRoutes().single()
            assertEquals(endpoint, discovered.endpoint)
            assertEquals(setOf(RouteSource.MDNS, RouteSource.LOCAL), discovered.sources)
            assertNull(discovered.label)
        }
    }

    @Test fun legacyImportAndStalePollKeepUserSettingsAcrossColdStart() {
        context.openOrCreateDatabase("computers3.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE Computers(uuid TEXT, name TEXT, addresses TEXT, mac TEXT, cert BLOB)")
            db.execSQL("INSERT INTO Computers VALUES ('pc', 'Desk', '10.0.0.1_4010;;office.example_4800;', NULL, NULL)")
        }
        val alias = RouteEndpoint("another.example", 47800)
        withDatabase { writer ->
            assertEquals(2, writer.getComputerByUUID("pc")!!.knownRoutes().size)
            assertTrue(writer.addManualRoute("pc", alias, "Old name"))
            val firstPort = RoutePortChange(alias, 0, 48010)
            assertEquals(listOf(firstPort), writer.recordObservedRoutes("pc", listOf(firstPort)))
            val stale = writer.getComputerByUUID("pc")!!
            withDatabase { other ->
                assertTrue(other.addManualRoute("pc", alias, "VPN"))
                assertTrue(other.setPreferredRoute("pc", alias))
                assertTrue(other.setIpv6Disabled("pc", true))
                val newPort = RoutePortChange(alias, 48010, 48110)
                assertEquals(listOf(newPort), other.recordObservedRoutes("pc", listOf(newPort)))
                assertFalse(other.setPreferredRoute("pc", RouteEndpoint("unknown.example", 3000)))
            }
            stale.activeAddress = stale.localAddress
            stale.httpsPort = 4080
            assertTrue(writer.updateComputer(stale, allowInsert = false))
        }
        withDatabase { reader ->
            val restored = reader.getComputerByUUID("pc")!!
            assertEquals(alias, restored.preferredRoute)
            assertTrue(restored.ipv6Disabled)
            val routes = restored.knownRoutes().associateBy { it.endpoint }
            assertEquals("VPN", routes.getValue(alias).label)
            assertEquals(48110, routes.getValue(alias).httpsPort)
            assertEquals(4080, routes.getValue(RouteEndpoint("10.0.0.1", 4010)).httpsPort)
            assertEquals(3, routes.size)
            assertTrue(reader.setPreferredRoute("pc", null))
            assertNull(reader.getComputerByUUID("pc")!!.preferredRoute)
            assertTrue(reader.deleteComputer(restored))
            assertFalse(reader.deleteComputer(restored))
            assertFalse(reader.updateComputer(restored, allowInsert = false))
            assertTrue(reader.recordObservedRoutes("pc", listOf(RoutePortChange(alias, 48110, 41000))).isEmpty())
        }
    }

    @Test fun delayedProbeCannotOverwriteANewerPortInAPartiallyStaleBatch() {
        val active = RouteEndpoint("desk.example", 4800)
        val other = RouteEndpoint("vpn.example", 4900)
        withDatabase { writer ->
            val host = ComputerDetails().apply {
                uuid = "pc"
                name = "Desk"
                activeAddress = active.asTuple()
                recordRoute(HostRoute(other, label = "VPN"))
            }
            assertTrue(writer.updateComputer(host, allowInsert = true))
            val delayed = listOf(RoutePortChange(active, 0, 4810), RoutePortChange(other, 0, 4910))
            val latest = listOf(RoutePortChange(active, 0, 4830))
            withDatabase { competing ->
                assertEquals(latest, competing.recordObservedRoutes("pc", latest))
                assertEquals(listOf(delayed.last()), writer.recordObservedRoutes("pc", delayed))
                assertTrue(writer.recordObservedRoutes("pc", delayed).isEmpty())

                val stored = competing.getComputerByUUID("pc")!!
                val routes = stored.knownRoutes().associateBy { it.endpoint }
                assertEquals(4830, stored.httpsPort)
                assertEquals(4910, routes.getValue(other).httpsPort)
                assertEquals("VPN", routes.getValue(other).label)
            }
        }
    }

    @Test fun backgroundRediscoveryKeepsAPortPublishedWhileItWasInFlight() {
        val active = RouteEndpoint("desk.example", 4800)
        val other = RouteEndpoint("vpn.example", 4900)
        withDatabase { db ->
            val canonical = ComputerDetails().apply {
                uuid = "pc"
                name = "Desk"
                activeAddress = active.asTuple()
                recordRoute(HostRoute(other))
            }
            assertTrue(db.updateComputer(canonical, allowInsert = true))
            val expected = canonical.knownRoutes().associate { it.endpoint to it.httpsPort }
            val reply = ComputerDetails(canonical).apply {
                state = ComputerDetails.State.ONLINE
                httpsPort = 4810
                recordRoute(HostRoute(active, httpsPort = 4810))
                recordRoute(HostRoute(other, httpsPort = 4910))
                addAvailableAddress(other.asTuple())
            }
            val change = RoutePortChange(active, 0, 4830)
            assertEquals(listOf(change), db.recordObservedRoutes("pc", listOf(change)))
            canonical.applyObservedRoutePorts(listOf(change))
            val stored = db.getComputerByUUID("pc")!!
            stored.update(reply.withCurrentPollPorts(expected, canonical, emptyMap()))
            assertTrue(db.updateComputer(stored, allowInsert = false))

            val persisted = db.getComputerByUUID("pc")!!
            assertEquals(4830, persisted.httpsPort)
            assertEquals(4910, persisted.knownRoutes().single { it.endpoint == other }.httpsPort)

            // Pair verification can update the live port before the next successful database write.
            canonical.httpsPort = 4850
            val nextRead = ComputerDetails(canonical)
            val nextExpected = nextRead.knownRoutes().associate { it.endpoint to it.httpsPort }
            val nextReply = ComputerDetails(nextRead).apply {
                state = ComputerDetails.State.ONLINE
                recordRoute(HostRoute(active, httpsPort = 4850))
            }
            persisted.update(nextReply.withCurrentPollPorts(nextExpected, canonical, nextRead.routePortVersions))
            assertTrue(db.updateComputer(persisted, allowInsert = false))
            assertEquals(4850, db.getComputerByUUID("pc")!!.httpsPort)
        }
    }

    @Test fun originalDatabaseCanBeMigratedInPlace() {
        context.openOrCreateDatabase("computers.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE Computers(ComputerName TEXT PRIMARY KEY, UUID TEXT, LocalIp BLOB, RemoteIp BLOB, Mac TEXT)")
            db.execSQL("INSERT INTO Computers VALUES ('Desk', 'pc', X'0A000001', X'CB00710A', NULL)")
        }
        withDatabase { manager ->
            val details = manager.getComputerByUUID("pc")!!
            assertEquals("Desk", details.name)
            assertEquals(setOf("10.0.0.1", "203.0.113.10"), details.knownRoutes().map { it.endpoint.host }.toSet())
            assertNull(details.preferredRoute)
        }
    }

    @Test fun upgradingPreClockRoutesPreservesSectionOrderingAndAnExplicitZero() {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        assertTrue(prefs.edit().putLong("config_sync_pairing_state_updated_at", 300L).commit())
        val endpoint = JSONObject().put("address", "office.example").put("port", 4800)
        val addresses = JSONObject().put("routes", JSONArray().put(endpoint)).put("preferredRoute", endpoint)
        context.openOrCreateDatabase("computers.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE Computers(UUID TEXT PRIMARY KEY, ComputerName TEXT, Addresses TEXT, MacAddress TEXT, ServerCert BLOB)")
            db.execSQL("INSERT INTO Computers VALUES ('missing', 'Missing', ?, NULL, NULL)", arrayOf(addresses.toString()))
            addresses.put("routeSettingsUpdatedAt", 0L)
            db.execSQL("INSERT INTO Computers VALUES ('zero', 'Zero', ?, NULL, NULL)", arrayOf(addresses.toString()))
            db.version = 4
        }
        withDatabase { manager ->
            val existing = manager.getComputerByUUID("missing")!!
            assertEquals(RouteEndpoint("office.example", 4800), existing.preferredRoute)
            assertEquals(300L, existing.routeSettingsUpdatedAt)
            assertEquals(0L, manager.getComputerByUUID("zero")!!.routeSettingsUpdatedAt)
            assertEquals(300L, prefs.getLong("config_sync_pairing_state_updated_at", 0L))
        }
        assertTrue(prefs.edit().putLong("config_sync_pairing_state_updated_at", 500L).commit())
        withDatabase { reopened ->
            assertEquals(300L, reopened.getComputerByUUID("missing")!!.routeSettingsUpdatedAt)
        }
    }

    @Test fun retryingPartialMigrationDoesNotRecreateADeletedHost() {
        context.openOrCreateDatabase("computers3.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE Computers(uuid TEXT, name TEXT, addresses TEXT, mac TEXT, cert BLOB)")
            db.execSQL("INSERT INTO Computers VALUES ('one', 'First', 'office.example_4800', NULL, NULL)")
            db.execSQL("INSERT INTO Computers VALUES ('two', 'Second', 'home.example_bad', NULL, NULL)")
        }
        withDatabase { initial ->
            initial.deleteComputer(initial.getComputerByUUID("one")!!)
            assertNull(initial.getComputerByUUID("two"))
        }
        assertTrue(context.getDatabasePath("computers3.db").isFile)
        context.openOrCreateDatabase("computers3.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE Computers SET addresses='home.example_4801' WHERE uuid='two'")
        }
        withDatabase { retry ->
            assertNull(retry.getComputerByUUID("one"))
            assertEquals(RouteEndpoint("home.example", 4801), retry.getComputerByUUID("two")!!.knownRoutes().single().endpoint)
            assertFalse(context.getDatabasePath("computers3.db").exists())
        }
    }

    @Test fun legacyBackupOnlyInheritsRouteSettingsForTheSameServerCertificate() {
        val roots = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val certificates = roots.aliases().asSequence().map { roots.getCertificate(it) }
            .filterIsInstance<X509Certificate>().distinct().take(2).toList()
        val fixed = RouteEndpoint("old.example", 4800)
        val legacy = ComputerDetails().apply {
            uuid = "pc"
            name = "Desk"
            manualAddress = RouteEndpoint("restored.example", 4801).asTuple()
            serverCert = certificates.first()
        }
        withDatabase { manager ->
            assertTrue(manager.updateComputer(legacy, allowInsert = true))
            assertTrue(manager.addManualRoute("pc", fixed, "Old VPN"))
            assertTrue(manager.setPreferredRoute("pc", fixed))
            assertTrue(manager.restoreComputer(legacy, hasRouteSettings = false))
            assertEquals(fixed, manager.getComputerByUUID("pc")!!.preferredRoute)

            legacy.serverCert = certificates[1]
            assertTrue(manager.restoreComputer(legacy, hasRouteSettings = false))
            val restored = manager.getComputerByUUID("pc")!!
            assertNull(restored.preferredRoute)
            assertEquals(listOf(legacy.manualAddress), restored.knownRoutes().map { it.endpoint.asTuple() })
        }
    }
}
