package com.limelight.computers

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

import com.limelight.LimeLog
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRouteJson
import com.limelight.nvstream.http.NvHTTP
import com.limelight.utils.ConfigurationSyncManager

import org.json.JSONException
import org.json.JSONObject

import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale

/**
 * SQLiteOpenHelper implementation for managing computer database with proper version management.
 * This class consolidates all legacy database migrations into a single upgrade path.
 *
 * Database Version History:
 * - Version 1 (computers.db): Original schema with byte blob addresses
 * - Version 2 (computers2.db): Added serverCert, separate address fields
 * - Version 3 (computers3.db): Combined addresses with delimiters, added IPv6
 * - Version 4: JSON format for addresses
 * - Version 5: Preserve the original ordering of route settings from pre-clock databases
 */
class ComputerDatabaseHelper(private val context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(String.format(null as Locale?,
            "CREATE TABLE IF NOT EXISTS %s(%s TEXT PRIMARY KEY, %s TEXT NOT NULL, %s TEXT NOT NULL, %s TEXT, %s BLOB)",
            TABLE_NAME, COL_UUID, COL_NAME, COL_ADDRESSES, COL_MAC, COL_CERT))
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        LimeLog.info("Upgrading database from version $oldVersion to $newVersion")
        if (oldVersion == 4 && !hasLegacyColumns(db)) {
            val updatedAt = ConfigurationSyncManager(context).preservePairingClockForUpgrade()
            db.rawQuery("SELECT $COL_UUID, $COL_ADDRESSES FROM $TABLE_NAME", null).use { rows ->
                while (rows.moveToNext()) {
                    val addresses = try { JSONObject(rows.getString(1)) } catch (_: JSONException) { continue }
                    if (!addresses.has(HostRouteJson.ROUTES) || !addresses.isNull(HostRouteJson.UPDATED_AT)) continue
                    addresses.put(HostRouteJson.UPDATED_AT, updatedAt)
                    db.execSQL("UPDATE $TABLE_NAME SET $COL_ADDRESSES=? WHERE $COL_UUID=?",
                        arrayOf(addresses.toString(), rows.getString(0)))
                }
            }
        }
    }

    /** Upgrade the original table in place, keeping external source files until after commit. */
    fun migrateLegacyData(db: SQLiteDatabase, save: (ComputerDetails) -> Boolean) {
        val external = listOf(
            "computers4.db" to ::parseV4Cursor,
            "computers3.db" to ::parseV3Cursor,
            "computers2.db" to ::parseV2Cursor
        ).filter { (name, _) -> context.getDatabasePath(name).isFile }
        if (external.isEmpty() && !hasLegacyColumns(db) && !hasLegacyTable(db)) return

        val importedFiles = mutableListOf<String>()
        db.beginTransaction()
        try {
            // Keep row progress in the destination transaction while a legacy source needs a retry.
            // A later retry must not restore a host that the user has since deleted.
            db.execSQL("CREATE TABLE IF NOT EXISTS $IMPORT_PROGRESS(source TEXT, sourceRow INTEGER, PRIMARY KEY(source, sourceRow))")
            if (hasLegacyColumns(db)) {
                db.execSQL("ALTER TABLE $TABLE_NAME RENAME TO $LEGACY_V1_TABLE")
                onCreate(db)
            }
            for ((name, parse) in external) {
                val file = context.getDatabasePath(name)
                val source = try {
                    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
                } catch (e: android.database.sqlite.SQLiteException) {
                    LimeLog.warning("Could not open legacy host database $name: ${e.message}")
                    continue
                }
                source.use { if (importRows(db, it, TABLE_NAME, name, parse, save)) importedFiles.add(name) }
            }
            if (hasLegacyTable(db) && importRows(db, db, LEGACY_V1_TABLE, DATABASE_NAME, ::parseV1Cursor, save)) {
                db.execSQL("DROP TABLE $LEGACY_V1_TABLE")
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        importedFiles.forEach { context.deleteDatabase(it) }
        if (external.none { context.getDatabasePath(it.first).exists() } && !hasLegacyTable(db)) {
            db.execSQL("DROP TABLE IF EXISTS $IMPORT_PROGRESS")
        }
    }

    private fun hasLegacyColumns(db: SQLiteDatabase) =
        db.rawQuery("PRAGMA table_info($TABLE_NAME)", null).use { columns ->
            val names = buildSet { while (columns.moveToNext()) add(columns.getString(1).lowercase(Locale.ROOT)) }
            ("computername" in names || "name" in names) && "addresses" !in names
        }

    private fun hasLegacyTable(db: SQLiteDatabase) = db.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(LEGACY_V1_TABLE)
    ).use { it.moveToFirst() }

    private fun importRows(
        target: SQLiteDatabase, source: SQLiteDatabase, table: String, sourceName: String,
        parse: (Cursor) -> ComputerDetails?, save: (ComputerDetails) -> Boolean
    ): Boolean {
        var complete = true
        val imported = target.rawQuery("SELECT sourceRow FROM $IMPORT_PROGRESS WHERE source=?", arrayOf(sourceName)).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }
        val rows = try {
            source.rawQuery("SELECT *, rowid FROM $table", null).also { it.count }
        } catch (e: android.database.sqlite.SQLiteException) {
            LimeLog.warning("Could not read legacy host table $table: ${e.message}")
            return false
        }
        rows.use {
            while (it.moveToNext()) {
                val sourceRow = it.getLong(it.columnCount - 1)
                if (sourceRow in imported) continue
                val details = parse(it)
                if (details?.uuid == null || !save(details)) {
                    complete = false
                } else {
                    target.execSQL(
                        "INSERT INTO $IMPORT_PROGRESS (source, sourceRow) VALUES (?, ?)",
                        arrayOf<Any>(sourceName, sourceRow)
                    )
                }
            }
        }
        return complete
    }

    // ======================== Cursor Parsers ========================

    private fun parseV1Cursor(c: Cursor): ComputerDetails? {
        return try {
            ComputerDetails().apply {
                name = c.getString(0)
                uuid = c.getString(1)
                localAddress = parseV1Address(c, 2, name!!, "local")
                remoteAddress = parseV1Address(c, 3, name!!, "remote")
                manualAddress = remoteAddress
                macAddress = c.getString(4)
                state = ComputerDetails.State.UNKNOWN
            }
        } catch (e: Exception) {
            LimeLog.severe("Failed to parse V1 computer: ${e.message}")
            null
        }
    }

    private fun parseV1Address(c: Cursor, col: Int, name: String, type: String): ComputerDetails.AddressTuple? {
        if (c.getType(col) == Cursor.FIELD_TYPE_BLOB) {
            try {
                val blob = c.getBlob(col)
                val addr = InetAddress.getByAddress(blob).hostAddress ?: return null
                LimeLog.warning("DB: Legacy $type address (blob) for $name")
                return ComputerDetails.AddressTuple(addr, NvHTTP.DEFAULT_HTTP_PORT)
            } catch (_: UnknownHostException) {
                return null
            }
        }

        val str = c.getString(col)
        if (str != null && str.startsWith(V1_ADDRESS_PREFIX)) {
            val host = str.removePrefix(V1_ADDRESS_PREFIX).takeUnless { it.isBlank() || it == "null" } ?: return null
            return ComputerDetails.AddressTuple(host, NvHTTP.DEFAULT_HTTP_PORT)
        }
        return null
    }

    private fun parseV2Cursor(c: Cursor): ComputerDetails? {
        return try {
            ComputerDetails().apply {
                uuid = c.getString(0)
                name = c.getString(1)
                localAddress = tupleFromString(c.getString(2))
                remoteAddress = tupleFromString(c.getString(3))
                manualAddress = tupleFromString(c.getString(4))
                macAddress = c.getString(5)
                serverCert = parseCertificate(c, 6)
                state = ComputerDetails.State.UNKNOWN
            }
        } catch (e: Exception) {
            LimeLog.severe("Failed to parse V2 computer: ${e.message}")
            null
        }
    }

    private fun parseV3Cursor(c: Cursor): ComputerDetails? {
        return try {
            val details = ComputerDetails()
            details.uuid = c.getString(0)
            details.name = c.getString(1)

            val addrs = c.getString(2).split(V3_ADDR_DELIM)
            details.localAddress = parseV3Address(addrs, 0)
            details.remoteAddress = parseV3Address(addrs, 1)
            details.manualAddress = parseV3Address(addrs, 2)
            details.ipv6Address = parseV3Address(addrs, 3)

            details.externalPort = details.remoteAddress?.port ?: NvHTTP.DEFAULT_HTTP_PORT
            details.macAddress = c.getString(3)
            details.serverCert = parseCertificate(c, 4)
            details.state = ComputerDetails.State.UNKNOWN
            details
        } catch (e: Exception) {
            LimeLog.severe("Failed to parse V3 computer: ${e.message}")
            null
        }
    }

    private fun parseV3Address(addrs: List<String>, index: Int): ComputerDetails.AddressTuple? {
        if (index >= addrs.size || addrs[index].isEmpty()) return null
        val field = addrs[index]
        val delimiter = field.lastIndexOf(V3_PORT_DELIM)
        if (delimiter < 0) return ComputerDetails.AddressTuple(field, NvHTTP.DEFAULT_HTTP_PORT)
        return ComputerDetails.AddressTuple(field.substring(0, delimiter), field.substring(delimiter + 1).toInt())
    }

    private fun parseV4Cursor(c: Cursor): ComputerDetails? {
        return try {
            val details = ComputerDetails()
            details.uuid = c.getString(0)
            details.name = c.getString(1)

            val addrs = JSONObject(c.getString(2))
            details.localAddress = tupleFromJson(addrs, AddressFields.LOCAL)
            details.remoteAddress = tupleFromJson(addrs, AddressFields.REMOTE)
            details.manualAddress = tupleFromJson(addrs, AddressFields.MANUAL)
            details.ipv6Address = tupleFromJson(addrs, AddressFields.IPv6)

            details.externalPort = details.remoteAddress?.port ?: NvHTTP.DEFAULT_HTTP_PORT
            details.macAddress = c.getString(3)
            details.serverCert = parseCertificate(c, 4)
            details.state = ComputerDetails.State.UNKNOWN
            details
        } catch (e: Exception) {
            LimeLog.severe("Failed to parse V4 computer: ${e.message}")
            null
        }
    }

    // ======================== Common Utilities ========================

    private fun tupleFromString(addr: String?): ComputerDetails.AddressTuple? {
        return if (addr.isNullOrEmpty()) null
        else ComputerDetails.AddressTuple(addr, NvHTTP.DEFAULT_HTTP_PORT)
    }

    private fun parseCertificate(c: Cursor, col: Int): X509Certificate? {
        if (c.columnCount <= col) return null
        return try {
            val certData = c.getBlob(col)
            if (certData != null) {
                CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(certData)) as X509Certificate
            } else null
        } catch (e: Exception) {
            LimeLog.warning("Failed to parse certificate: ${e.message}")
            null
        }
    }

    companion object {
        private const val DATABASE_NAME = "computers.db"
        private const val DATABASE_VERSION = 5

        private const val TABLE_NAME = "Computers"
        private const val COL_UUID = "UUID"
        private const val COL_NAME = "ComputerName"
        private const val COL_ADDRESSES = "Addresses"
        private const val COL_MAC = "MacAddress"
        private const val COL_CERT = "ServerCert"

        private const val LEGACY_V1_TABLE = "ComputersLegacyV1"
        private const val IMPORT_PROGRESS = "LegacyHostImports"

        private const val V1_ADDRESS_PREFIX = "ADDRESS_PREFIX__"
        private const val V3_ADDR_DELIM = ';'
        private const val V3_PORT_DELIM = '_'

        interface AddressFields {
            companion object {
                const val LOCAL = "local"
                const val REMOTE = "remote"
                const val MANUAL = "manual"
                const val IPv6 = "ipv6"
                const val ADDRESS = "address"
                const val PORT = "port"
            }
        }

        @Throws(JSONException::class)
        fun tupleFromJson(json: JSONObject, name: String): ComputerDetails.AddressTuple? {
            if (!json.has(name) || json.isNull(name)) return null
            val addr = json.getJSONObject(name)
            return ComputerDetails.AddressTuple(
                addr.getString(AddressFields.ADDRESS),
                addr.getInt(AddressFields.PORT)
            )
        }
    }
}
