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
            val focusElementId: Long? = null,
            val themeBefore: String? = null,
            val themeAfter: String? = null
        ) : HistoryEntry()
    }

    data class ReplayResult(
        val focusElementId: Long?,
        val theme: String? = null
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
        return elementId?.let { dbHelper.snapshotElement(configId, it) }
    }

    fun captureConfigSnapshot(
        dbHelper: SuperConfigDatabaseHelper,
        configId: Long
    ): List<ContentValues> {
        return dbHelper.snapshotElements(configId)
    }

    fun commitSingleElement(elementId: Long?, before: ContentValues?, after: ContentValues?) {
        if (elementId == null || before == null || after == null) return
        if (contentValuesEqual(before, after)) return
        pushUndo(HistoryEntry.SingleElement(elementId, ContentValues(before), ContentValues(after)))
    }

    fun commitFullConfig(
        before: List<ContentValues>,
        after: List<ContentValues>,
        focusElementId: Long? = null,
        themeBefore: String? = null,
        themeAfter: String? = null
    ) {
        val clonedBefore = before.map { ContentValues(it) }
        val clonedAfter = after.map { ContentValues(it) }
        if (themeBefore == themeAfter && configSnapshotsEqual(clonedBefore, clonedAfter)) {
            return
        }
        pushUndo(HistoryEntry.FullConfig(clonedBefore, clonedAfter, focusElementId, themeBefore, themeAfter))
    }

    fun undo(dbHelper: SuperConfigDatabaseHelper, configId: Long): ReplayResult? {
        return replay(dbHelper, configId, undoStack, redoStack, undo = true)
    }

    fun redo(dbHelper: SuperConfigDatabaseHelper, configId: Long): ReplayResult? {
        return replay(dbHelper, configId, redoStack, undoStack, undo = false)
    }

    private fun replay(
        dbHelper: SuperConfigDatabaseHelper,
        configId: Long,
        source: ArrayDeque<HistoryEntry>,
        destination: ArrayDeque<HistoryEntry>,
        undo: Boolean
    ): ReplayResult? {
        val entry = source.peekLast() ?: return null
        val result = when (entry) {
            is HistoryEntry.SingleElement -> {
                val row = if (undo) entry.before else entry.after
                if (!dbHelper.restoreElement(configId, entry.elementId, row)) return null
                ReplayResult(entry.elementId)
            }
            is HistoryEntry.FullConfig -> {
                val rows = if (undo) entry.before else entry.after
                if (!dbHelper.restoreElements(configId, rows)) return null
                ReplayResult(entry.focusElementId, if (undo) entry.themeBefore else entry.themeAfter)
            }
        }
        source.removeLast()
        destination.addLast(entry)
        return result
    }

    private fun pushUndo(entry: HistoryEntry) {
        if (undoStack.size >= MAX_HISTORY) {
            undoStack.removeFirst()
        }
        undoStack.addLast(entry)
        redoStack.clear()
    }

    internal fun configSnapshotsEqual(before: List<ContentValues>, after: List<ContentValues>): Boolean {
        return before.size == after.size && before.indices.all { contentValuesEqual(before[it], after[it]) }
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
