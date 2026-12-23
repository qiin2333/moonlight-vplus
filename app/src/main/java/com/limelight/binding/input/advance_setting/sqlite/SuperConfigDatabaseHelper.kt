package com.limelight.binding.input.advance_setting.sqlite

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSerializationContext
import com.google.gson.JsonSerializer
import com.google.gson.annotations.SerializedName
import com.limelight.binding.input.advance_setting.DirectConfigTransfer
import com.limelight.binding.input.advance_setting.ai.CrownAiProfileMemory
import com.limelight.binding.input.advance_setting.config.PageConfigController
import com.limelight.binding.input.advance_setting.element.CrownContexts
import com.limelight.binding.input.advance_setting.element.Element
import com.limelight.binding.input.advance_setting.element.mergeCrownContextRows
import com.limelight.binding.input.advance_setting.element.remapLayerActionTag
import com.limelight.binding.input.advance_setting.share.CrownCompatibleBindings
import com.limelight.binding.input.advance_setting.share.CrownProfileShareManager
import com.limelight.utils.ConfigurationSyncScheduler
import com.limelight.utils.MathUtils
import java.lang.reflect.Type
import java.util.regex.Pattern

class SuperConfigDatabaseHelper(context: Context?) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    private val appContext = requireNotNull(context).applicationContext
    private val writableDataBase = writableDatabase
    private val readableDataBase = readableDatabase

    private class ExportFile(
        @SerializedName("version") var version: Int,
        @SerializedName("settings") var settings: String,
        @SerializedName("elements") var elements: String,
        @SerializedName("md5") var md5: String = MathUtils.computeMD5(version.toString() + settings + elements)
    )

    inner class ContentValuesSerializer : JsonSerializer<ContentValues>, JsonDeserializer<ContentValues> {
        override fun serialize(src: ContentValues, typeOfSrc: Type, context: JsonSerializationContext): JsonElement =
            JsonObject().apply {
                for ((key, value) in src.valueSet()) {
                    when (value) {
                        is Int -> addProperty(key, value)
                        is Long -> addProperty(key, value)
                        is Double -> addProperty(key, value)
                        is String -> addProperty(key, value)
                        is ByteArray -> add(key, context.serialize(value))
                    }
                }
            }

        override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): ContentValues =
            ContentValues().apply {
                for ((key, value) in json.asJsonObject.entrySet()) {
                    when {
                        value.isJsonPrimitive -> {
                            val primitive = value.asJsonPrimitive
                            when {
                                primitive.isNumber -> {
                                    if (primitive.asString.contains('.')) put(key, primitive.asDouble)
                                    else put(key, primitive.asLong)
                                }
                                primitive.isString -> put(key, primitive.asString)
                            }
                        }
                        value.isJsonArray -> put(key, context.deserialize<ByteArray>(value, ByteArray::class.java))
                    }
                }
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS element (
                _id INTEGER PRIMARY KEY,
                element_id INTEGER,
                config_id INTEGER,
                element_type INTEGER,
                element_value TEXT,
                element_middle_value TEXT,
                element_up_value TEXT,
                element_down_value TEXT,
                element_left_value TEXT,
                element_right_value TEXT,
                element_layer INTEGER,
                element_mode INTEGER,
                element_sense INTEGER,
                element_central_x INTEGER,
                element_central_y INTEGER,
                element_width INTEGER,
                element_height INTEGER,
                element_area_width INTEGER,
                element_area_height INTEGER,
                element_text TEXT,
                element_click_text TEXT,
                element_background_icon TEXT,
                element_click_background_icon TEXT,
                element_radius INTEGER,
                element_opacity INTEGER,
                element_thick INTEGER,
                element_background_color INTEGER,
                element_color INTEGER,
                element_pressed_color INTEGER,
                ${Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR} INTEGER,
                ${Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR} INTEGER,
                ${Element.COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT} INTEGER,
                element_create_time INTEGER,
                ${Element.COLUMN_INT_ELEMENT_FLAG1} INTEGER DEFAULT 1,
                extra_attributes TEXT
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS config (
                _id INTEGER PRIMARY KEY,
                config_id INTEGER,
                config_name TEXT,
                touch_enable TEXT,
                touch_mode TEXT,
                touch_sense INTEGER,
                game_vibrator TEXT,
                button_vibrator TEXT,
                mouse_wheel_speed INTEGER,
                ${PageConfigController.COLUMN_APPLY_TOUCHPAD_SENSITIVITY} INTEGER DEFAULT 1,
                ${PageConfigController.COLUMN_APPLY_MOUSE_WHEEL_SPEED} INTEGER DEFAULT 1,
                ${PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH} TEXT DEFAULT 'false',
                ${PageConfigController.COLUMN_STRING_QUICK_ACTION_IDS} TEXT
            )
        """.trimIndent())
    }

    fun deleteTable(tableName: String) {
        writableDatabase.execSQL("DROP TABLE IF EXISTS $tableName")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // SQLiteOpenHelper wraps upgrades in a transaction. Check the actual schema
        // so partially migrated databases do not fail on duplicate columns.
        ensureMigratedColumns(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (db.isReadOnly) return

        // A current user_version does not guarantee that all older columns exist.
        // Repair the schema before the controller reads settings, preserving all rows.
        db.beginTransaction()
        try {
            ensureMigratedColumns(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun ensureMigratedColumns(db: SQLiteDatabase) {
        addMissingColumns(db, "config", CONFIG_MIGRATION_COLUMNS)
        addMissingColumns(db, "element", ELEMENT_MIGRATION_COLUMNS)
    }

    private fun addMissingColumns(db: SQLiteDatabase, table: String, definitions: List<Pair<String, String>>) {
        val existingColumns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) existingColumns.add(cursor.getString(nameIndex))
        }
        for ((name, definition) in definitions) {
            if (name !in existingColumns) db.execSQL("ALTER TABLE $table ADD COLUMN $name $definition")
        }
    }

    /** Upgrade imported JSON using the same historical defaults as database migrations. */
    private fun upgradeExportedConfig(exportFile: ExportFile, gson: Gson): Boolean {
        val version = exportFile.version
        if (version == DATABASE_VERSION) return true
        if (version !in 1..DATABASE_VERSION) return false

        val settingsJson = gson.fromJson(exportFile.settings, JsonObject::class.java)
        var elements = exportFile.elements
        if (version == 1) {
            elements = Pattern.compile("(\"element_type\":)\\s*51").matcher(elements).replaceAll("\$13")
        }
        val elementsJson = gson.fromJson(elements, JsonElement::class.java)
        if (version <= 2) {
            settingsJson.addProperty("game_vibrator", "false")
            settingsJson.addProperty("button_vibrator", "false")
        }
        if (version <= 3) settingsJson.addProperty("mouse_wheel_speed", 20)
        if (version <= 4) settingsJson.addProperty(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, "false")
        if (elementsJson.isJsonArray) {
            for (element in elementsJson.asJsonArray) {
                val attributes = element.asJsonObject
                if (version <= 5) attributes.addProperty(Element.COLUMN_INT_ELEMENT_FLAG1, 1)
                if (version <= 6) {
                    attributes.addProperty(Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR, -1)
                    attributes.addProperty(Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR, -3355444)
                    attributes.addProperty(Element.COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT, 25)
                }
                if (version <= 7) attributes.addProperty("extra_attributes", "{}")
            }
        }
        if (version <= 8) settingsJson.addProperty(PageConfigController.COLUMN_STRING_QUICK_ACTION_IDS, "")
        if (version <= 9) {
            settingsJson.addProperty(PageConfigController.COLUMN_APPLY_TOUCHPAD_SENSITIVITY, 1)
            settingsJson.addProperty(PageConfigController.COLUMN_APPLY_MOUSE_WHEEL_SPEED, 1)
        }
        exportFile.settings = gson.toJson(settingsJson)
        exportFile.elements = gson.toJson(elementsJson)
        exportFile.version = DATABASE_VERSION
        return true
    }

    fun insertElement(values: ContentValues) {
        writableDataBase.insert("element", null, values)
        notifyConfigSyncChanged()
    }

    fun deleteElement(configId: Long, elementId: Long) {
        writableDataBase.delete("element", "config_id = ? AND element_id = ?", arrayOf(configId.toString(), elementId.toString()))
        notifyConfigSyncChanged()
    }

    fun updateElement(configId: Long, elementId: Long, values: ContentValues) {
        writableDataBase.update("element", values, "config_id = ? AND element_id = ?", arrayOf(configId.toString(), elementId.toString()))
        notifyConfigSyncChanged()
    }

    internal fun snapshotElement(configId: Long, elementId: Long): ContentValues? =
        readableDataBase.query("element", null, "config_id = ? AND element_id = ?",
            arrayOf(configId.toString(), elementId.toString()), null, null, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.readContentValues(includeNulls = true) else null
        }

    internal fun snapshotElements(configId: Long): List<ContentValues> =
        readableDataBase.query("element", null, "config_id = ?", arrayOf(configId.toString()),
            null, null, "element_id + (element_layer * 281474976710656) ASC, _id ASC").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.readContentValues(includeNulls = true))
            }
        }

    internal fun restoreElement(configId: Long, elementId: Long, row: ContentValues): Boolean =
        writeConfigTransaction {
            check(configExists(configId))
            val rows = writableDataBase.update("element", row, "config_id = ? AND element_id = ?",
                arrayOf(configId.toString(), elementId.toString()))
            check(rows == 1) { "Expected one Crown element to restore, found $rows" }
        }

    /** Replaces only extra_attributes for a batch of elements in one transaction. */
    internal fun updateElementExtraAttributes(configId: Long, updates: Map<Long, String>): Boolean {
        if (updates.isEmpty()) return true
        return writeConfigTransaction {
            check(configExists(configId)) { "Crown config no longer exists" }
            for ((elementId, extraAttributes) in updates) {
                val values = ContentValues().apply {
                    put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extraAttributes)
                }
                val rows = writableDataBase.update(
                    "element", values, "config_id = ? AND element_id = ?",
                    arrayOf(configId.toString(), elementId.toString())
                )
                check(rows == 1) { "Expected one Crown element to update, found $rows" }
            }
        }
    }

    internal fun restoreElements(configId: Long, rows: List<ContentValues>): Boolean =
        writeConfigTransaction {
            check(configExists(configId))
            writableDataBase.delete("element", "config_id = ?", arrayOf(configId.toString()))
            for (row in rows) {
                val copy = ContentValues(row).apply { put(Element.COLUMN_LONG_CONFIG_ID, configId) }
                writableDataBase.insertOrThrow("element", null, copy)
            }
        }

    /** Runs one edit batch atomically; returning false or throwing rolls back every row. */
    internal fun runElementEditTransaction(configId: Long, edit: () -> Boolean): Boolean =
        writeConfigTransaction {
            check(configExists(configId)) { "Crown config no longer exists" }
            check(edit()) { "Crown element edit failed" }
        }

    fun queryAllElementIds(configId: Long): MutableList<Long> =
        readableDataBase.query("element", arrayOf("element_id", "element_layer"), "config_id = ?",
            arrayOf(configId.toString()), null, null, "element_id + (element_layer * 281474976710656) ASC").use { cursor ->
            mutableListOf<Long>().apply {
                val idIndex = cursor.getColumnIndexOrThrow("element_id")
                while (cursor.moveToNext()) add(cursor.getLong(idIndex))
            }
        }

    fun queryElementAttribute(configId: Long, elementId: Long, elementAttribute: String): Any? =
        queryAttribute("element", elementAttribute, "config_id = ? AND element_id = ?",
            arrayOf(configId.toString(), elementId.toString()))

    fun queryAllElementAttributes(configId: Long, elementId: Long): MutableMap<String, Any> =
        readableDataBase.query("element", null, "config_id = ? AND element_id = ?",
            arrayOf(configId.toString(), elementId.toString()), null, null, null).use { cursor ->
            hashMapOf<String, Any>().apply {
                if (cursor.moveToFirst()) {
                    for (index in 0 until cursor.columnCount) {
                        cursor.readValue(index)?.let { put(cursor.getColumnName(index), it) }
                    }
                }
            }
        }

    fun insertConfig(values: ContentValues) {
        applyNewConfigDefaults(values)
        if (writableDataBase.insert("config", null, values) != -1L) notifyConfigSyncChanged()
    }

    fun createConfig(values: ContentValues): Boolean = writeConfigTransaction {
        insertNewConfig(values)
    }

    /** Save one confirmed draft. Database IDs are assigned locally after the write lock is held. */
    fun createGeneratedConfig(name: String, elements: List<ContentValues>): Long? {
        if (name.isBlank() || elements.isEmpty()) return null
        val settings = ContentValues().apply {
            put(PageConfigController.COLUMN_STRING_CONFIG_NAME, name.trim())
            put(PageConfigController.COLUMN_BOOLEAN_TOUCH_ENABLE, true.toString())
            put(PageConfigController.COLUMN_BOOLEAN_TOUCH_MODE, true.toString())
            put(PageConfigController.COLUMN_INT_TOUCH_SENSE, 100)
        }
        var id: Long? = null
        val committed = writeConfigTransaction {
            val configId = insertNewConfig(settings)
            val copies = Array(elements.size) { index -> ContentValues(elements[index]) }
            insertImportedElements(configId, copies)
            id = configId
        }
        return if (committed) id else null
    }

    // Allocate the logical ID under the same write transaction as the insert.
    private fun insertNewConfig(values: ContentValues): Long {
        val existingIds = queryAllConfigIds().toSet()
        var id = System.currentTimeMillis()
        while (id in existingIds) id = incrementImportId(id)
        values.put(PageConfigController.COLUMN_LONG_CONFIG_ID, id)
        applyNewConfigDefaults(values)
        writableDataBase.insertOrThrow("config", null, values)
        return id
    }

    private fun applyNewConfigDefaults(values: ContentValues) {
        for (column in listOf(
            PageConfigController.COLUMN_APPLY_TOUCHPAD_SENSITIVITY,
            PageConfigController.COLUMN_APPLY_MOUSE_WHEEL_SPEED
        )) {
            if (!values.containsKey(column)) values.put(column, 0)
        }
    }

    fun deleteConfig(configId: Long) {
        val args = arrayOf(configId.toString())
        writableDataBase.delete("config", "config_id = ?", args)
        writableDataBase.delete("element", "config_id = ?", args)
        CrownAiProfileMemory(appContext).forgetProfile(configId)
        notifyConfigSyncChanged()
    }

    fun configExists(id: Long): Boolean =
        queryConfigAttribute(id, PageConfigController.COLUMN_LONG_CONFIG_ID, null) != null

    fun updateConfig(configId: Long, values: ContentValues): Boolean {
        val changed = writableDataBase.update("config", values, "config_id = ?", arrayOf(configId.toString()))
        if (changed == 0) return false
        notifyConfigSyncChanged()
        return true
    }

    private fun notifyConfigSyncChanged() {
        if (writableDataBase.inTransaction()) return
        ConfigurationSyncScheduler.requestSyncSoon(appContext)
    }

    fun queryAllConfigIds(): MutableList<Long> =
        readableDataBase.query("config", arrayOf("config_id"), null, null, null, null, "config_id ASC").use { cursor ->
            mutableListOf<Long>().apply {
                val idIndex = cursor.getColumnIndexOrThrow("config_id")
                while (cursor.moveToNext()) add(cursor.getLong(idIndex))
            }
        }

    fun queryConfigAttribute(configId: Long, configAttribute: String, defaultValue: Any?): Any? =
        queryAttribute("config", configAttribute, "config_id = ?", arrayOf(configId.toString())) ?: defaultValue

    private fun queryAttribute(table: String, attribute: String, selection: String, args: Array<String>): Any? =
        readableDataBase.query(table, arrayOf(attribute), selection, args, null, null, null).use { cursor ->
            var result: Any? = null
            val index = cursor.getColumnIndexOrThrow(attribute)
            while (cursor.moveToNext()) cursor.readValue(index)?.let { result = it }
            result
        }

    private fun Cursor.readValue(index: Int): Any? = when (getType(index)) {
        Cursor.FIELD_TYPE_INTEGER -> getLong(index)
        Cursor.FIELD_TYPE_FLOAT -> getDouble(index)
        Cursor.FIELD_TYPE_STRING -> getString(index)
        Cursor.FIELD_TYPE_BLOB -> getBlob(index)
        else -> null
    }

    private fun Cursor.readContentValues(includeNulls: Boolean = false): ContentValues = ContentValues().apply {
        for (index in 0 until columnCount) {
            val name = getColumnName(index)
            if (name == "_id") continue
            when (val value = readValue(index)) {
                null -> if (includeNulls) putNull(name)
                is Long -> put(name, value)
                is Double -> put(name, value)
                is String -> put(name, value)
                is ByteArray -> put(name, value)
            }
        }
    }

    private fun configGson(): Gson = GsonBuilder()
        .registerTypeAdapter(ContentValues::class.java, ContentValuesSerializer())
        .create()

    fun exportConfig(configId: Long): String {
        val args = arrayOf(configId.toString())
        val elements = readableDataBase.query("element", null, "config_id = ?", args, null, null, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.readContentValues())
            }
        }
        val settings = readableDataBase.query("config", null, "config_id = ?", args, null, null, null).use { cursor ->
            if (cursor.moveToFirst()) cursor.readContentValues() else ContentValues()
        }
        val gson = configGson()
        return gson.toJson(ExportFile(DATABASE_VERSION, gson.toJson(settings), gson.toJson(elements.toTypedArray())))
    }

    fun importConfig(configString: String): Int = importConfig(configString, false)

    fun importConfigForBackup(configString: String): Int {
        val restored = if (CrownCompatibleBindings.EXTENSION_KEY in configString) {
            try {
                CrownCompatibleBindings.decode(configString)
            } catch (_: CrownProfileShareManager.CrownProfileShareException) {
                return -1
            }
        } else configString
        return importConfig(restored, true)
    }

    /** Assign new IDs to the profile and elements, then repair group and wheel references. */
    private fun importConfig(configString: String, fromBackup: Boolean): Int {
        val gson = configGson()
        val exportFile = try {
            gson.fromJson(configString, ExportFile::class.java) ?: return -1
        } catch (_: Exception) {
            return -1
        }
        if (!hasValidChecksum(exportFile)) return -2
        val settings: ContentValues
        val elements: Array<ContentValues>
        try {
            if (!upgradeExportedConfig(exportFile, gson)) return -3
            settings = gson.fromJson(exportFile.settings, ContentValues::class.java) ?: return -1
            elements = gson.fromJson(exportFile.elements, Array<ContentValues>::class.java) ?: return -1
            sanitizeDirectConfigActions(elements, fromBackup)
        } catch (_: Exception) {
            return -1
        }
        val committed = writeConfigTransaction {
            val newConfigId = insertNewConfig(settings)
            insertImportedElements(newConfigId, elements)
        }
        return if (committed) 0 else -1
    }

    fun mergeConfig(configString: String, existConfigId: Long): Int {
        val gson = configGson()
        val exportFile = try {
            gson.fromJson(configString, ExportFile::class.java) ?: return -1
        } catch (_: Exception) {
            return -1
        }
        if (!hasValidChecksum(exportFile)) return -2
        val elements: Array<ContentValues>
        try {
            if (!upgradeExportedConfig(exportFile, gson)) return -3
            elements = gson.fromJson(exportFile.elements, Array<ContentValues>::class.java) ?: return -1
            sanitizeDirectConfigActions(elements, false)
        } catch (_: Exception) {
            return -1
        }
        val committed = writeConfigTransaction {
            check(existConfigId in queryAllConfigIds()) { "Crown merge target no longer exists" }
            val existingSnapshot = snapshotElements(existConfigId)
            insertImportedElements(existConfigId, elements)
            mergeImportedCrownContexts(existConfigId, existingSnapshot, elements)
        }
        return if (committed) 0 else -1
    }

    /** Notify sync only after the complete profile write commits. */
    private inline fun writeConfigTransaction(write: () -> Unit): Boolean {
        try {
            writableDataBase.beginTransaction()
            try {
                write()
                writableDataBase.setTransactionSuccessful()
            } finally {
                writableDataBase.endTransaction()
            }
        } catch (error: Exception) {
            Log.e("CrownConfig", "Failed to write Crown configuration", error)
            return false
        }
        if (!writableDataBase.inTransaction()) {
            notifyConfigSyncChanged()
        }
        return true
    }

    private fun mergeImportedCrownContexts(
        configId: Long,
        existingSnapshot: List<ContentValues>,
        importedElements: Array<ContentValues>
    ) {
        val existingRows = LinkedHashMap<Long, String?>()
        val rawExtras = HashMap<Long, String?>()
        for (row in existingSnapshot) {
            val elementId = row.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) ?: continue
            val rawExtra = row.get(Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as? String
            rawExtras[elementId] = rawExtra
            existingRows[elementId] = extractCrownContextsExtra(rawExtra)
        }
        val importedRows = LinkedHashMap<Long, String?>()
        for (element in importedElements) {
            val elementId = element.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) ?: continue
            val rawExtra = element.get(Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as? String
            rawExtras[elementId] = rawExtra
            importedRows[elementId] = extractCrownContextsExtra(rawExtra)
        }
        val mergeResult = mergeCrownContextRows(existingRows, importedRows) ?: return
        for ((elementId, encoded) in mergeResult.encodedByElementId) {
            val mergedExtras = mergeCrownContextsExtra(rawExtras[elementId], encoded)
            val values = ContentValues().apply {
                put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, mergedExtras)
            }
            val updated = writableDataBase.update(
                "element", values, "config_id = ? AND element_id = ?",
                arrayOf(configId.toString(), elementId.toString())
            )
            check(updated == 1) { "Unable to update merged Crown layer catalog" }
        }
        if (mergeResult.remappedLayerIds.isEmpty()) return
        for (element in importedElements) {
            val elementId = element.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) ?: continue
            val updates = ContentValues()
            for (field in DirectConfigTransfer.FIELDS) {
                val current = element.get(field) as? String ?: continue
                val remapped = remapCrownBindingValue(current, mergeResult.remappedLayerIds)
                if (remapped != current) updates.put(field, remapped)
            }
            if (updates.size() == 0) continue
            val updated = writableDataBase.update(
                "element", updates, "config_id = ? AND element_id = ?",
                arrayOf(configId.toString(), elementId.toString())
            )
            check(updated == 1) { "Unable to remap Crown layer actions" }
        }
    }

    private fun extractCrownContextsExtra(rawExtra: String?): String? {
        if (rawExtra.isNullOrBlank()) return null
        return try {
            val parsed = JsonParser.parseString(rawExtra)
            if (!parsed.isJsonObject) return null
            val value = parsed.asJsonObject.get(CrownContexts.EXTRA) ?: return null
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) return null
            value.asString.takeIf { it.isNotEmpty() && it != "null" }
        } catch (error: Exception) {
            Log.w("CrownConfig", "Failed to parse Crown extra attributes JSON", error)
            null
        }
    }

    private fun mergeCrownContextsExtra(rawExtra: String?, encoded: String): String {
        val root = if (rawExtra.isNullOrBlank()) {
            JsonObject()
        } else {
            try {
                val parsed = JsonParser.parseString(rawExtra)
                if (parsed.isJsonObject) parsed.asJsonObject else JsonObject()
            } catch (error: Exception) {
                Log.w("CrownConfig", "Failed to parse Crown extra attributes JSON", error)
                JsonObject()
            }
        }
        root.addProperty(CrownContexts.EXTRA, encoded)
        return JSON_GSON.toJson(root)
    }

    private fun remapCrownBindingValue(
        value: String,
        remappedLayerIds: Map<String, String>
    ): String {
        if (value.isEmpty()) return value
        if (!value.contains("@hold:") &&
            !value.contains("@toggle:") &&
            !value.contains("@switch:")
        ) {
            return value
        }
        return value.split(',').joinToString(",") { segment ->
            remapCrownBindingSegment(segment, remappedLayerIds)
        }
    }

    private fun remapCrownBindingSegment(
        segment: String,
        remappedLayerIds: Map<String, String>
    ): String {
        if (segment.isEmpty()) return segment
        val direct = remapLayerActionTag(segment, remappedLayerIds) ?: segment
        if (direct != segment) return direct
        val separator = segment.indexOf('|')
        val head = if (separator >= 0) segment.substring(0, separator) else segment
        val tail = if (separator >= 0) segment.substring(separator) else ""
        val remappedHead = remapCrownBindingHead(head, remappedLayerIds)
        return if (remappedHead == head) segment else remappedHead + tail
    }

    private fun remapCrownBindingHead(
        head: String,
        remappedLayerIds: Map<String, String>
    ): String {
        if (!head.contains('+')) return remapCrownBindingPart(head, remappedLayerIds)
        return head.split('+').joinToString("+") { part ->
            remapCrownBindingPart(part, remappedLayerIds)
        }
    }

    private fun remapCrownBindingPart(
        part: String,
        remappedLayerIds: Map<String, String>
    ): String {
        val exact = remapCrownBindingPartExact(part, remappedLayerIds)
        if (exact != part) return exact
        val trimmed = part.trim()
        if (trimmed.isEmpty() || trimmed == part) return part
        val trimmedMapped = remapCrownBindingPartExact(trimmed, remappedLayerIds)
        return if (trimmedMapped != trimmed) part.replace(trimmed, trimmedMapped) else part
    }

    private fun remapCrownBindingPartExact(
        part: String,
        remappedLayerIds: Map<String, String>
    ): String {
        val slash = part.indexOf('/')
        if (slash >= 0) {
            val action = part.substring(0, slash)
            val suffix = part.substring(slash)
            val mapped = remapLayerActionTag(action, remappedLayerIds) ?: action
            if (mapped != action) return mapped + suffix
        }
        return remapLayerActionTag(part, remappedLayerIds) ?: part
    }

    private fun insertImportedElements(configId: Long, elements: Array<ContentValues>) {
        val oldIdToObject = elements.filter { it.containsKey(Element.COLUMN_LONG_ELEMENT_ID) }
            .associateBy { it.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) }
        val existingElementIds = queryAllElementIds(configId).toHashSet()
        var nextElementId = System.currentTimeMillis()
        for (element in elements) {
            while (nextElementId in existingElementIds) nextElementId = incrementImportId(nextElementId)
            element.put(Element.COLUMN_LONG_ELEMENT_ID, nextElementId)
            existingElementIds.add(nextElementId)
            nextElementId = incrementImportId(nextElementId)
            element.put(Element.COLUMN_LONG_CONFIG_ID, configId)
            writableDataBase.insertOrThrow("element", null, element)
        }
        remapElementReferences(configId, elements, oldIdToObject)
    }

    private fun incrementImportId(value: Long): Long {
        check(value < Long.MAX_VALUE) { "No Crown ID available" }
        return value + 1
    }

    /** Both entry points resolve source IDs against the newly assigned profile-local IDs. */
    private fun remapElementReferences(
        configId: Long, elements: Array<ContentValues>, oldIdToObject: Map<Long, ContentValues>
    ) {
        val resolveId: (Long) -> Long? = { oldId -> oldIdToObject[oldId]?.getAsLong(Element.COLUMN_LONG_ELEMENT_ID) }
        for (element in elements) {
            val oldValue = element.getAsString(Element.COLUMN_STRING_ELEMENT_VALUE)
            val newValue = when (element.getAsLong(Element.COLUMN_INT_ELEMENT_TYPE)?.toInt()) {
                Element.ELEMENT_TYPE_GROUP_BUTTON -> ElementReferenceRemapper.group(oldValue, resolveId)
                Element.ELEMENT_TYPE_WHEEL_PAD -> {
                    if (oldValue.isNullOrEmpty()) continue
                    ElementReferenceRemapper.wheel(oldValue, resolveId)
                }
                else -> continue
            }
            element.put(Element.COLUMN_STRING_ELEMENT_VALUE, newValue)
            val updated = writableDataBase.update(
                "element", element, "config_id = ? AND element_id = ?",
                arrayOf(configId.toString(), element.getAsLong(Element.COLUMN_LONG_ELEMENT_ID).toString())
            )
            check(updated == 1) { "Unable to repair Crown element references" }
        }
    }

    private fun hasValidChecksum(exportFile: ExportFile): Boolean =
        exportFile.md5 == MathUtils.computeMD5(exportFile.version.toString() + exportFile.settings + exportFile.elements)

    private fun sanitizeDirectConfigActions(elements: Array<ContentValues>, fromBackup: Boolean) {
        for (element in elements) {
            for (field in DirectConfigTransfer.FIELDS) {
                val value = element.get(field) as? String ?: continue
                element.put(field, DirectConfigTransfer.forImport(value, fromBackup))
            }
        }
    }

    fun restoreDirectConfigActions(configId: Long, replacements: Map<Long, Long?>, profiles: Map<String, Long>) {
        // Most profiles have no cross-config actions. Do not scan every element on each sync.
        val filter = DirectConfigTransfer.FIELDS.joinToString(" OR ", "config_id = ? AND (", ")") { "$it LIKE '%DCS:%'" }
        val affectedIds = readableDataBase.query("element", arrayOf(Element.COLUMN_LONG_ELEMENT_ID), filter,
            arrayOf(configId.toString()), null, null, null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }
        for (elementId in affectedIds) {
            val element = queryAllElementAttributes(configId, elementId)
            val changes = ContentValues()
            for (field in DirectConfigTransfer.FIELDS) {
                val value = element[field] as? String ?: continue
                val restored = DirectConfigTransfer.restoreValue(value, replacements, profiles)
                if (restored != value) changes.put(field, restored)
            }
            if (changes.size() > 0) updateElement(configId, elementId, changes)
        }
    }

    private companion object {
        const val DATABASE_NAME = "super_config.db"
        // Version 10 adds independent input-parameter application flags.
        const val DATABASE_VERSION = 10
        val JSON_GSON = Gson()
        val CONFIG_MIGRATION_COLUMNS = listOf(
            PageConfigController.COLUMN_BOOLEAN_GAME_VIBRATOR to "TEXT DEFAULT 'false'",
            PageConfigController.COLUMN_BOOLEAN_BUTTON_VIBRATOR to "TEXT DEFAULT 'false'",
            "mouse_wheel_speed" to "INTEGER DEFAULT 20",
            PageConfigController.COLUMN_APPLY_TOUCHPAD_SENSITIVITY to "INTEGER DEFAULT 1",
            PageConfigController.COLUMN_APPLY_MOUSE_WHEEL_SPEED to "INTEGER DEFAULT 1",
            PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH to "TEXT DEFAULT 'false'",
            PageConfigController.COLUMN_STRING_QUICK_ACTION_IDS to "TEXT"
        )
        val ELEMENT_MIGRATION_COLUMNS = listOf(
            Element.COLUMN_INT_ELEMENT_FLAG1 to "INTEGER DEFAULT 1",
            Element.COLUMN_INT_ELEMENT_NORMAL_TEXT_COLOR to "INTEGER DEFAULT -1",
            Element.COLUMN_INT_ELEMENT_PRESSED_TEXT_COLOR to "INTEGER DEFAULT -3355444",
            Element.COLUMN_INT_ELEMENT_TEXT_SIZE_PERCENT to "INTEGER DEFAULT 25",
            "extra_attributes" to "TEXT"
        )
    }
}
