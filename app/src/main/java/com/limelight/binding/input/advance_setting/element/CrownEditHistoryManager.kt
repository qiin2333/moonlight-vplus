package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import java.util.ArrayDeque

/**
 * Edit-session undo/redo history stack storing reversible DB snapshots for single elements
 * and batch/bundle operations.
 */
class CrownEditHistoryManager {

    sealed class HistoryEntry {
        data class SingleElement(
            val elementId: Long,
            val before: ContentValues,
            val after: ContentValues
        ) : HistoryEntry()

        data class FullConfig(
            val before: List<ContentValues>,
            val after: List<ContentValues>,
            val focusElementId: Long? = null
        ) : HistoryEntry()
    }

    data class ReplayResult(
        val focusElementId: Long?
    )

    private val undoStack = ArrayDeque<HistoryEntry>()
    private val redoStack = ArrayDeque<HistoryEntry>()

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    fun canRedo(): Boolean = redoStack.isNotEmpty()

    fun captureElementSnapshot(
        dbHelper: SuperConfigDatabaseHelper,
        configId: Long,
        elementId: Long?
    ): ContentValues? {
        if (elementId == null) return null
        val attrs = dbHelper.queryAllElementAttributes(configId, elementId)
        if (attrs.isEmpty()) return null
        return mapToContentValues(attrs)
    }

    fun captureConfigSnapshot(
        dbHelper: SuperConfigDatabaseHelper,
        configId: Long
    ): List<ContentValues> {
        val ids = dbHelper.queryAllElementIds(configId)
        val rows = ArrayList<ContentValues>(ids.size)
        for (id in ids) {
            val attrs = dbHelper.queryAllElementAttributes(configId, id)
            if (attrs.isNotEmpty()) {
                rows.add(mapToContentValues(attrs))
            }
        }
        return rows
    }

    fun commitSingleElement(elementId: Long?, before: ContentValues?, after: ContentValues?) {
        if (elementId == null || before == null || after == null) return
        if (contentValuesEqual(before, after)) return
        pushUndo(HistoryEntry.SingleElement(elementId, ContentValues(before), ContentValues(after)))
    }

    fun commitFullConfig(
        before: List<ContentValues>,
        after: List<ContentValues>,
        focusElementId: Long? = null
    ) {
        val clonedBefore = before.map { ContentValues(it) }
        val clonedAfter = after.map { ContentValues(it) }
        if (clonedBefore.size == clonedAfter.size &&
            clonedBefore.indices.all { contentValuesEqual(clonedBefore[it], clonedAfter[it]) }) {
            return
        }
        pushUndo(HistoryEntry.FullConfig(clonedBefore, clonedAfter, focusElementId))
    }

    fun undo(dbHelper: SuperConfigDatabaseHelper, configId: Long): ReplayResult? {
        if (undoStack.isEmpty()) return null
        val entry = undoStack.removeLast()
        redoStack.addLast(entry)
        return when (entry) {
            is HistoryEntry.SingleElement -> {
                val values = ContentValues(entry.before)
                dbHelper.updateElement(configId, entry.elementId, values)
                ReplayResult(entry.elementId)
            }
            is HistoryEntry.FullConfig -> {
                replaceConfigElements(dbHelper, configId, entry.before)
                ReplayResult(entry.focusElementId)
            }
        }
    }

    fun redo(dbHelper: SuperConfigDatabaseHelper, configId: Long): ReplayResult? {
        if (redoStack.isEmpty()) return null
        val entry = redoStack.removeLast()
        undoStack.addLast(entry)
        return when (entry) {
            is HistoryEntry.SingleElement -> {
                val values = ContentValues(entry.after)
                dbHelper.updateElement(configId, entry.elementId, values)
                ReplayResult(entry.elementId)
            }
            is HistoryEntry.FullConfig -> {
                replaceConfigElements(dbHelper, configId, entry.after)
                ReplayResult(entry.focusElementId)
            }
        }
    }

    private fun pushUndo(entry: HistoryEntry) {
        if (undoStack.size >= MAX_HISTORY) {
            undoStack.removeFirst()
        }
        undoStack.addLast(entry)
        redoStack.clear()
    }

    private fun replaceConfigElements(
        dbHelper: SuperConfigDatabaseHelper,
        configId: Long,
        targetRows: List<ContentValues>
    ) {
        val existingIds = dbHelper.queryAllElementIds(configId)
        for (id in existingIds) {
            dbHelper.deleteElement(configId, id)
        }
        for (row in targetRows) {
            val copy = ContentValues(row)
            copy.put(Element.COLUMN_LONG_CONFIG_ID, configId)
            dbHelper.insertElement(copy)
        }
    }

    private fun mapToContentValues(attrs: Map<String, Any>): ContentValues {
        val cv = ContentValues()
        for ((key, value) in attrs) {
            if (key == "_id") continue
            when (value) {
                is Long -> cv.put(key, value)
                is Int -> cv.put(key, value)
                is Double -> cv.put(key, value)
                is Float -> cv.put(key, value)
                is String -> cv.put(key, value)
                is ByteArray -> cv.put(key, value)
                is Boolean -> cv.put(key, if (value) 1 else 0)
            }
        }
        return cv
    }

    private fun contentValuesEqual(a: ContentValues, b: ContentValues): Boolean {
        val keysA = a.keySet()
        val keysB = b.keySet()
        if (keysA.size != keysB.size) return false
        for (key in keysA) {
            if (!b.containsKey(key)) return false
            val va = a.get(key)
            val vb = b.get(key)
            if (va == null && vb == null) continue
            if (va == null || vb == null) return false
            if (va is ByteArray && vb is ByteArray) {
                if (!va.contentEquals(vb)) return false
            } else if (va.toString() != vb.toString()) {
                return false
            }
        }
        return true
    }

    companion object {
        private const val MAX_HISTORY = 30
    }
}
