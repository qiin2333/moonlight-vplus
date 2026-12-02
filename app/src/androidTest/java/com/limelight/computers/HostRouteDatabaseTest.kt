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

    @Test fun legacyImportAndStalePollKeepUserSettingsAcrossColdStart() {
        context.openOrCreateDatabase("computers3.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE Computers(uuid TEXT, name TEXT, addresses TEXT, mac TEXT, cert BLOB)")
            db.execSQL("INSERT INTO Computers VALUES ('pc', 'Desk', '10.0.0.1_4010;;office.example_4800;', NULL, NULL)")
        }
        val alias = RouteEndpoint("another.example", 47800)
        val writer = ComputerDatabaseManager(context)
        try {
            assertEquals(2, writer.getComputerByUUID("pc")!!.knownRoutes().size)
            assertTrue(writer.addManualRoute("pc", alias, "Old name"))
            val firstPort = RoutePortChange(alias, 0, 48010)
            assertEquals(listOf(firstPort), writer.recordObservedRoutes("pc", listOf(firstPort)))
            val stale = writer.getComputerByUUID("pc")!!
            val other = ComputerDatabaseManager(context)
            try {
                assertTrue(other.addManualRoute("pc", alias, "VPN"))
                assertTrue(other.setPreferredRoute("pc", alias))
                assertTrue(other.setIpv6Disabled("pc", true))
                val newPort = RoutePortChange(alias, 48010, 48110)
                assertEquals(listOf(newPort), other.recordObservedRoutes("pc", listOf(newPort)))
                assertFalse(other.setPreferredRoute("pc", RouteEndpoint("unknown.example", 3000)))
            } finally {
                other.close()
            }
            stale.activeAddress = stale.localAddress
            stale.httpsPort = 4080
            assertTrue(writer.updateComputer(stale, allowInsert = false))
        } finally {
            writer.close()
        }
        val reader = ComputerDatabaseManager(context)
        try {
            val restored = reader.getComputerByUUID("pc")!!
            assertEquals(alias, restored.preferredRoute)
            assertTrue(restored.ipv6Disabled)
            assertEquals("VPN", restored.knownRoutes().single { it.endpoint == alias }.label)
            assertEquals(48110, restored.knownRoutes().single { it.endpoint == alias }.httpsPort)
            assertEquals(4080, restored.knownRoutes().single { it.endpoint.httpPort == 4010 }.httpsPort)
            assertEquals(3, restored.knownRoutes().size)
            assertTrue(reader.setPreferredRoute("pc", null))
            assertNull(reader.getComputerByUUID("pc")!!.preferredRoute)
            reader.deleteComputer(restored)
            assertFalse(reader.updateComputer(restored, allowInsert = false))
            assertTrue(reader.recordObservedRoutes("pc", listOf(RoutePortChange(alias, 48110, 41000))).isEmpty())
        } finally {
            reader.close()
        }
    }

    @Test fun delayedProbeCannotOverwriteANewerPortInAPartiallyStaleBatch() {
        val active = RouteEndpoint("desk.example", 4800)
        val other = RouteEndpoint("vpn.example", 4900)
        val writer = ComputerDatabaseManager(context)
        val competing = ComputerDatabaseManager(context)
        try {
            val session = ComputerDetails().apply {
                uuid = "pc"
                name = "Desk"
                activeAddress = active.asTuple()
                recordRoute(HostRoute(other, label = "VPN"))
            }
            assertTrue(writer.updateComputer(session, allowInsert = true))
            val delayed = listOf(RoutePortChange(active, 0, 4810), RoutePortChange(other, 0, 4910))
            val latest = listOf(RoutePortChange(active, 0, 4830))
            assertEquals(latest, competing.recordObservedRoutes("pc", latest))
            session.applyObservedRoutePorts(latest)

            val accepted = writer.recordObservedRoutes("pc", delayed)
            assertEquals(listOf(delayed.last()), accepted)
            session.applyObservedRoutePorts(accepted)
            assertTrue(session.applyObservedRoutePorts(delayed).isEmpty())

            val stored = competing.getComputerByUUID("pc")!!
            for (host in listOf(stored, session)) {
                assertEquals(4830, host.httpsPort)
                val routes = host.knownRoutes().associateBy { it.endpoint }
                assertEquals(4830, routes.getValue(active).httpsPort)
                assertEquals(4910, routes.getValue(other).httpsPort)
                assertEquals("VPN", routes.getValue(other).label)
            }
        } finally {
            competing.close()
            writer.close()
        }
    }

    @Test fun backgroundRediscoveryKeepsAPortPublishedWhileItWasInFlight() {
        val active = RouteEndpoint("desk.example", 4800)
        val other = RouteEndpoint("vpn.example", 4900)
        val db = ComputerDatabaseManager(context)
        try {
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
            val detached = reply.withCurrentPollPorts(expected, canonical, emptyMap())
            stored.update(detached)
            assertTrue(db.updateComputer(stored, allowInsert = false))

            val persisted = db.getComputerByUUID("pc")!!
            assertEquals(4830, persisted.httpsPort)
            val routes = persisted.knownRoutes().associate { it.endpoint to it.httpsPort }
            assertEquals(4830, routes[active])
            assertEquals(4910, routes[other])

            // Pair verification can update the live port before the next successful database write.
            canonical.httpsPort = 4850
            reply.httpsPort = 4850
            reply.recordRoute(HostRoute(active, httpsPort = 4850))
            val nextExpected = canonical.knownRoutes().associate { it.endpoint to it.httpsPort }
            persisted.update(reply.withCurrentPollPorts(nextExpected, canonical, emptyMap()))
            assertTrue(db.updateComputer(persisted, allowInsert = false))
            assertEquals(4850, db.getComputerByUUID("pc")!!.httpsPort)
        } finally {
            db.close()
        }
    }

    @Test fun originalDatabaseCanBeMigratedInPlace() {
        context.openOrCreateDatabase("computers.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE Computers(ComputerName TEXT PRIMARY KEY, UUID TEXT, LocalIp BLOB, RemoteIp BLOB, Mac TEXT)")
            db.execSQL("INSERT INTO Computers VALUES ('Desk', 'pc', X'0A000001', X'CB00710A', NULL)")
        }
        val manager = ComputerDatabaseManager(context)
        try {
            val details = manager.getComputerByUUID("pc")!!
            assertEquals("Desk", details.name)
            assertEquals(setOf("10.0.0.1", "203.0.113.10"), details.knownRoutes().map { it.endpoint.host }.toSet())
            assertNull(details.preferredRoute)
        } finally {
            manager.close()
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
        val manager = ComputerDatabaseManager(context)
        try {
            val existing = manager.getComputerByUUID("missing")!!
            assertEquals(RouteEndpoint("office.example", 4800), existing.preferredRoute)
            assertEquals(300L, existing.routeSettingsUpdatedAt)
            assertEquals(0L, manager.getComputerByUUID("zero")!!.routeSettingsUpdatedAt)
            assertEquals(300L, prefs.getLong("config_sync_pairing_state_updated_at", 0L))
        } finally {
            manager.close()
        }
        assertTrue(prefs.edit().putLong("config_sync_pairing_state_updated_at", 500L).commit())
        val reopened = ComputerDatabaseManager(context)
        try {
            assertEquals(300L, reopened.getComputerByUUID("missing")!!.routeSettingsUpdatedAt)
        } finally {
            reopened.close()
        }
    }

    @Test fun retryingPartialMigrationDoesNotRecreateADeletedHost() {
        context.openOrCreateDatabase("computers3.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE Computers(uuid TEXT, name TEXT, addresses TEXT, mac TEXT, cert BLOB)")
            db.execSQL("INSERT INTO Computers VALUES ('one', 'First', 'office.example_4800', NULL, NULL)")
            db.execSQL("INSERT INTO Computers VALUES ('two', 'Second', 'home.example_bad', NULL, NULL)")
        }
        val initial = ComputerDatabaseManager(context)
        try {
            initial.deleteComputer(initial.getComputerByUUID("one")!!)
            assertNull(initial.getComputerByUUID("two"))
        } finally {
            initial.close()
        }
        assertTrue(context.getDatabasePath("computers3.db").isFile)
        context.openOrCreateDatabase("computers3.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE Computers SET addresses='home.example_4801' WHERE uuid='two'")
        }
        val retry = ComputerDatabaseManager(context)
        try {
            assertNull(retry.getComputerByUUID("one"))
            assertEquals(RouteEndpoint("home.example", 4801), retry.getComputerByUUID("two")!!.knownRoutes().single().endpoint)
            assertFalse(context.getDatabasePath("computers3.db").exists())
        } finally {
            retry.close()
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
        val manager = ComputerDatabaseManager(context)
        try {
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
        } finally {
            manager.close()
        }
    }
}
