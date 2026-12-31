package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.preferences.CrownEditorActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicLong

/** SQLite rollback and edit-history evidence for Crown element edit transactions. */
@RunWith(AndroidJUnit4::class)
class CrownEditTransactionDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun newProfileId(): Long = profileIds.decrementAndGet()

    private fun insertButton(
        db: SuperConfigDatabaseHelper,
        profileId: Long,
        elementId: Long,
        text: String,
        key: String,
        x: Int,
        y: Int
    ) {
        db.insertElement(DigitalCommonButton.getInitialInfo().apply {
            put(Element.COLUMN_LONG_CONFIG_ID, profileId)
            put(Element.COLUMN_LONG_ELEMENT_ID, elementId)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, text)
            put(Element.COLUMN_STRING_ELEMENT_VALUE, key)
            put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, x)
            put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, y)
            put(Element.COLUMN_INT_ELEMENT_WIDTH, 100)
            put(Element.COLUMN_INT_ELEMENT_HEIGHT, 100)
        })
    }

    private fun withEditor(
        seed: (SuperConfigDatabaseHelper, Long) -> Unit,
        test: (ActivityScenario<CrownEditorActivity>, SuperConfigDatabaseHelper, Long) -> Unit
    ) {
        val profileId = newProfileId()
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                db.insertConfig(ContentValues().apply {
                    put("config_id", profileId)
                    put("config_name", "Edit transaction regression")
                    put("touch_enable", "true")
                })
                seed(db, profileId)
                ActivityScenario.launch<CrownEditorActivity>(
                    CrownEditorActivity.createIntent(context, profileId)
                ).use { scenario ->
                    scenario.awaitEditorWindow()
                    test(scenario, db, profileId)
                }
            } finally {
                db.deleteConfig(profileId)
            }
        }
    }

    private fun controller(activity: CrownEditorActivity): ElementController {
        val element = activity.findViewById<FrameLayout>(R.id.layer_2_element)
            .children.filterIsInstance<Element>().firstOrNull()
            ?: throw AssertionError("Editor has no loaded element to resolve its controller")
        return Element::class.java.getDeclaredField("elementController").apply { isAccessible = true }
            .get(element) as ElementController
    }

    private fun ElementController.database(): SuperConfigDatabaseHelper {
        val manager = ElementController::class.java.getDeclaredField("controllerManager")
            .apply { isAccessible = true }.get(this) as ControllerManager
        return requireNotNull(manager.superConfigDatabaseHelper)
    }

    private fun ElementController.clearHistory() {
        val history = ElementController::class.java.getDeclaredField("historyManager")
            .apply { isAccessible = true }.get(this) as CrownEditHistoryManager
        history.clear()
    }

    private fun SuperConfigDatabaseHelper.createAbortUpdateTrigger(
        name: String,
        profileId: Long,
        elementId: Long
    ) {
        writableDatabase.execSQL("""
            CREATE TEMP TRIGGER $name BEFORE UPDATE ON element
            WHEN OLD.config_id = $profileId AND OLD.element_id = $elementId
            BEGIN SELECT RAISE(ABORT, 'reject test element update'); END
        """.trimIndent())
    }

    private fun SuperConfigDatabaseHelper.createAbortValueUpdateTrigger(
        name: String,
        profileId: Long,
        elementId: Long
    ) {
        writableDatabase.execSQL("""
            CREATE TEMP TRIGGER $name BEFORE UPDATE ON element
            WHEN OLD.config_id = $profileId AND OLD.element_id = $elementId
                AND NEW.element_value IS NOT OLD.element_value
            BEGIN SELECT RAISE(ABORT, 'reject test element value update'); END
        """.trimIndent())
    }

    private fun SuperConfigDatabaseHelper.dropTrigger(name: String) {
        writableDatabase.execSQL("DROP TRIGGER IF EXISTS $name")
    }

    private fun snapshotRows(db: SuperConfigDatabaseHelper, profileId: Long): Map<Long, MutableMap<String, Any>> =
        db.queryAllElementIds(profileId).associateWith { db.queryAllElementAttributes(profileId, it) }

    private fun insertWheel(
        db: SuperConfigDatabaseHelper,
        profileId: Long,
        elementId: Long,
        value: String,
        names: List<String>,
        x: Int,
        y: Int
    ) {
        val info = WheelPad.getInitialInfo()
        val extras = JSONObject(requireNotNull(info.getAsString(Element.COLUMN_STRING_EXTRA_ATTRIBUTES)))
        val nameArray = JSONArray()
        names.forEach { nameArray.put(it) }
        extras.put("segmentNames", nameArray)
        info.put(Element.COLUMN_LONG_CONFIG_ID, profileId)
        info.put(Element.COLUMN_LONG_ELEMENT_ID, elementId)
        info.put(Element.COLUMN_STRING_ELEMENT_VALUE, value)
        info.put(Element.COLUMN_INT_ELEMENT_MODE, names.size)
        info.put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, x)
        info.put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, y)
        info.put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extras.toString())
        db.insertElement(info)
    }

    private fun executableActions(value: String?): List<String> =
        value.orEmpty().split('+').map { it.trim() }.filter { it.isNotEmpty() && it != "null" }

    private fun WheelPad.liveSegmentValues(): List<String> =
        (WheelPad::class.java.getDeclaredField("segmentValues").apply { isAccessible = true }
            .get(this) as List<String>).toList()

    private fun segmentNamesFromExtras(extras: String?): List<String> {
        val array = JSONObject(requireNotNull(extras)).getJSONArray("segmentNames")
        return (0 until array.length()).map { array.getString(it) }
    }

    @Test
    fun elementEditTransactionRollsBackFalseThrowAndTriggerAndCommitsSuccess() {
        val profileId = newProfileId()
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                db.insertConfig(ContentValues().apply {
                    put("config_id", profileId)
                    put("config_name", "Edit transaction helper")
                })
                fun insertRow(id: Long, text: String) {
                    db.writableDatabase.insertOrThrow("element", null, ContentValues().apply {
                        put("config_id", profileId)
                        put("element_id", id)
                        put("element_layer", 0)
                        put("element_text", text)
                    })
                }
                insertRow(1L, "one")
                insertRow(2L, "two")

                assertFalse(db.runElementEditTransaction(profileId) {
                    db.deleteElement(profileId, 1L)
                    false
                })
                assertEquals(listOf(1L, 2L), db.queryAllElementIds(profileId))
                assertEquals("one", db.queryElementAttribute(profileId, 1L, "element_text"))
                assertEquals("two", db.queryElementAttribute(profileId, 2L, "element_text"))

                assertFalse(db.runElementEditTransaction(profileId) {
                    db.updateElement(profileId, 1L, ContentValues().apply {
                        put("element_text", "thrown")
                    })
                    throw IllegalStateException("test edit failure")
                })
                assertEquals(listOf(1L, 2L), db.queryAllElementIds(profileId))
                assertEquals("one", db.queryElementAttribute(profileId, 1L, "element_text"))

                try {
                    db.createAbortUpdateTrigger("crown_reject_edit_tx", profileId, 2L)
                    assertFalse(db.runElementEditTransaction(profileId) {
                        db.deleteElement(profileId, 1L)
                        db.updateElement(profileId, 2L, ContentValues().apply {
                            put("element_text", "two-changed")
                        })
                        true
                    })
                } finally {
                    db.dropTrigger("crown_reject_edit_tx")
                }
                assertEquals(listOf(1L, 2L), db.queryAllElementIds(profileId))
                assertEquals("one", db.queryElementAttribute(profileId, 1L, "element_text"))
                assertEquals("two", db.queryElementAttribute(profileId, 2L, "element_text"))

                var editCalls = 0
                assertTrue(db.runElementEditTransaction(profileId) {
                    editCalls++
                    db.deleteElement(profileId, 1L)
                    db.updateElement(profileId, 2L, ContentValues().apply {
                        put("element_text", "two-committed")
                    })
                    db.updateElementExtraAttributes(profileId, mapOf(2L to """{"committed":true}"""))
                    true
                })
                assertEquals(1, editCalls)
                assertEquals(listOf(2L), db.queryAllElementIds(profileId))
                assertEquals("two-committed", db.queryElementAttribute(profileId, 2L, "element_text"))
                assertEquals("""{"committed":true}""",
                    db.queryElementAttribute(profileId, 2L, Element.COLUMN_STRING_EXTRA_ATTRIBUTES))
            } finally {
                db.deleteConfig(profileId)
            }
        }
    }

    @Test
    fun contextDeleteTransactionRollsBackThenSucceedsWithOneUndo() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础一", "k62", 200, 200)
                insertButton(db, profileId, 2L, "基础二", "k61", 400, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "层A")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层专属")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = owned.elementId!!
                ctrl.setSelectedElement(owned)
                ctrl.clearHistory()
                val beforeRows = snapshotRows(db, profileId)
                val editorDb = ctrl.database()
                try {
                    editorDb.createAbortUpdateTrigger("crown_reject_ctx_delete", profileId, 2L)
                    assertFalse("Layer delete must fail when extras update aborts", ctrl.deleteActionLayer(layerId))
                } finally {
                    editorDb.dropTrigger("crown_reject_ctx_delete")
                }
                assertEquals("Context delete plus extras update must roll back together",
                    beforeRows, snapshotRows(db, profileId))
                assertNotNull(ctrl.findElementById(ownedId))
                assertEquals(layerId, ctrl.contexts.editingLayerId)
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(ownedId))
                assertEquals(ownedId, ctrl.getSelectedElement()?.elementId)
                assertFalse("Failed context delete must not add undo history", ctrl.canUndo())
                assertFalse(ctrl.canRedo())
                assertEquals(View.VISIBLE, ctrl.findElementById(1L)!!.visibility)
                assertEquals(View.VISIBLE, ctrl.findElementById(ownedId)!!.visibility)

                assertTrue(ctrl.deleteActionLayer(layerId))
                assertNull(ctrl.findElementById(ownedId))
                assertFalse(requireNotNull(ctrl.contexts.currentSet).layers.any { it.id == layerId })
                assertTrue("Successful context delete must record one undo step", ctrl.canUndo())
                ctrl.undo()
                assertNotNull(ctrl.findElementById(ownedId))
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(ownedId))
                assertEquals(View.VISIBLE, ctrl.findElementById(1L)!!.visibility)
                assertFalse("Failure plus one successful delete must leave exactly one undo step", ctrl.canUndo())
            }
        }
    }

    @Test
    fun multiSelectDeleteFailureRollsBackAndSuccessCommitsOneUndo() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础一", "k62", 200, 200)
                insertButton(db, profileId, 2L, "基础二", "k61", 400, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "层A")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层专属")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = owned.elementId!!
                ctrl.setSelectedElement(owned)
                ctrl.toggleMultiSelectMode()
                ctrl.handleElementTapInEditMode(ctrl.findElementById(1L)!!)
                ctrl.handleElementTapInEditMode(ctrl.findElementById(2L)!!)
                ctrl.setSelectedElement(owned)
                assertTrue(ctrl.isMultiSelectMode())
                for (id in listOf(1L, 2L, ownedId)) {
                    assertTrue(ctrl.isInMultiSelection(ctrl.findElementById(id)!!))
                }
                ctrl.clearHistory()
                val beforeRows = snapshotRows(db, profileId)
                val editorDb = ctrl.database()
                try {
                    editorDb.createAbortUpdateTrigger("crown_reject_multi_delete", profileId, 2L)
                    ctrl.deleteMultiSelection()
                } finally {
                    editorDb.dropTrigger("crown_reject_multi_delete")
                }
                assertEquals("Multi-delete plus extras update must roll back together",
                    beforeRows, snapshotRows(db, profileId))
                assertNotNull(ctrl.findElementById(ownedId))
                assertNotNull(ctrl.findElementById(1L))
                assertNotNull(ctrl.findElementById(2L))
                assertEquals(layerId, ctrl.contexts.editingLayerId)
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(ownedId))
                assertTrue(ctrl.isMultiSelectMode())
                for (id in listOf(1L, 2L, ownedId)) {
                    assertTrue("Failed multi-delete must restore selected id $id",
                        ctrl.isInMultiSelection(ctrl.findElementById(id)!!))
                }
                assertEquals(ownedId, ctrl.getSelectedElement()?.elementId)
                assertFalse(ctrl.contexts.model.isHiddenInLayer(1L, layerId))
                assertFalse(ctrl.contexts.model.isHiddenInLayer(2L, layerId))
                assertEquals(View.VISIBLE, ctrl.findElementById(1L)!!.visibility)
                assertEquals(View.VISIBLE, ctrl.findElementById(2L)!!.visibility)
                assertFalse("Failed multi-delete must not add undo history", ctrl.canUndo())
                assertFalse(ctrl.canRedo())

                ctrl.deleteMultiSelection()
                assertNull(ctrl.findElementById(ownedId))
                assertFalse(db.queryAllElementIds(profileId).contains(ownedId))
                assertNotNull(ctrl.findElementById(1L))
                assertNotNull(ctrl.findElementById(2L))
                assertTrue(ctrl.contexts.model.isHiddenInLayer(1L, layerId))
                assertTrue(ctrl.contexts.model.isHiddenInLayer(2L, layerId))
                assertEquals(View.INVISIBLE, ctrl.findElementById(1L)!!.visibility)
                assertEquals(View.INVISIBLE, ctrl.findElementById(2L)!!.visibility)
                assertTrue("Successful multi-delete must record one undo step", ctrl.canUndo())
                ctrl.undo()
                assertNotNull(ctrl.findElementById(ownedId))
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(ownedId))
                assertFalse(ctrl.contexts.model.isHiddenInLayer(1L, layerId))
                assertFalse(ctrl.contexts.model.isHiddenInLayer(2L, layerId))
                assertEquals(View.VISIBLE, ctrl.findElementById(1L)!!.visibility)
                assertEquals(View.VISIBLE, ctrl.findElementById(2L)!!.visibility)
                assertFalse("Failure plus one successful multi-delete must leave exactly one undo step", ctrl.canUndo())
            }
        }
    }

    @Test
    fun layerOwnedHiddenGroupDeleteRestoresSurvivingChildVisibility() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "子键", "k62", 200, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "组层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val group = ctrl.addElement(GroupButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "组")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "-1,1")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 500)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 500)
                }) as GroupButton
                val groupId = group.elementId!!
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(groupId))
                assertEquals(listOf(1L), group.getChildIds())
                group.triggerAction()
                val child = requireNotNull(ctrl.findElementById(1L))
                assertTrue(group.areChildrenHidden())
                assertTrue(child.groupHidden)
                assertEquals(View.INVISIBLE, child.visibility)

                ctrl.deleteGroupWithChildren(group)
                assertNull(ctrl.findElementById(groupId))
                assertNull(db.queryElementAttribute(profileId, groupId, Element.COLUMN_INT_ELEMENT_TYPE))
                assertFalse(ctrl.contexts.model.elementMeta.containsKey(groupId))
                val survivor = requireNotNull(ctrl.findElementById(1L))
                assertFalse("Deleting layer-owned group must clear surviving child groupHidden", survivor.groupHidden)
                assertTrue(ctrl.contexts.model.isHiddenInLayer(1L, layerId))
                assertEquals(View.INVISIBLE, survivor.visibility)
                ctrl.contexts.setEditingLayer("")
                assertEquals(View.VISIBLE, survivor.visibility)
            }
        }
    }

    @Test
    fun explicitSaveRepairsStaleContextCatalogWithoutAddingHistory() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础一", "k62", 200, 200)
                insertButton(db, profileId, 2L, "基础二", "k61", 400, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "修复层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.clearHistory()
                db.updateElement(profileId, 1L, ContentValues().apply {
                    put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, """{"stale":true}""")
                })
                assertTrue("Explicit save must repair stale element context extras",
                    ctrl.contexts.save(ctrl.contexts.model))
                val repaired = db.queryElementAttribute(
                    profileId, 1L, Element.COLUMN_STRING_EXTRA_ATTRIBUTES
                ) as String
                val root = JSONObject(repaired)
                assertTrue("Existing extra keys must survive context repair", root.getBoolean("stale"))
                val decoded = CrownContexts.decode(mapOf(1L to root.getString(CrownContexts.EXTRA)))
                assertEquals(layerId, decoded.sets.single().layers.single().id)
                assertFalse("Explicit no-change save repair must not add undo history", ctrl.canUndo())
            }
        }
    }

    @Test
    fun layerOwnedGroupStaleInspectorRollbackClosesPageAndLiveDeleteUndoes() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "子键", "k62", 200, 200)
            }
        ) { scenario, db, profileId ->
            var oldGroupRef: GroupButton? = null
            var layerIdRef = ""
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "组层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val oldGroup = ctrl.addElement(GroupButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "组")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "-1,1")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 500)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 500)
                }) as GroupButton
                val groupId = oldGroup.elementId!!
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(groupId))
                assertEquals(listOf(1L), oldGroup.getChildIds())
                ctrl.setSelectedElement(oldGroup)
                val oldPage = oldGroup.getInfoPage()
                ctrl.toggleInfoPage(oldPage)
                oldPage.endAnimator()
                assertSame(oldGroup, oldPage.getTag(R.id.crown_auto_color_owner))
                oldGroupRef = oldGroup
                layerIdRef = layerId
            }
            instrumentation.waitForIdleSync()
            val oldGroup = requireNotNull(oldGroupRef)
            val layerId = layerIdRef
            val groupId = requireNotNull(oldGroup.elementId)
            val beforeRows = snapshotRows(db, profileId)

            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val pages = ctrl.superPagesController
                val oldPage = pages.pageNow
                assertSame("Opened inspector page must be owned by the old group",
                    oldGroup, oldPage.getTag(R.id.crown_auto_color_owner))
                ctrl.clearHistory()
                val editorDb = ctrl.database()
                try {
                    editorDb.createAbortUpdateTrigger(
                        "crown_reject_stale_inspector_delete", profileId, 1L
                    )
                    val confirm = oldPage.findViewById<EditText>(R.id.page_group_button_delete_edittext)
                    confirm.setText("DELETE")
                    val delete = oldPage.findViewById<Button>(R.id.page_group_button_delete)
                    assertTrue("Original group DELETE action is clickable", delete.performClick())
                } finally {
                    editorDb.dropTrigger("crown_reject_stale_inspector_delete")
                }
            }
            instrumentation.waitForIdleSync()

            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val pages = ctrl.superPagesController
                assertEquals("Failed mixed hide/delete must roll back every element row",
                    beforeRows, snapshotRows(db, profileId))
                assertEquals("Failed delete must keep the editing layer",
                    layerId, ctrl.contexts.editingLayerId)
                assertTrue("Failed delete must keep the layer in the current set",
                    ctrl.contexts.currentSet?.layers?.any { it.id == layerId } == true)
                val liveGroup = requireNotNull(ctrl.findElementById(groupId)) as GroupButton
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(groupId))
                assertFalse("Failed rollback must not leave the base child hidden",
                    ctrl.contexts.model.isHiddenInLayer(1L, layerId))
                assertEquals(View.VISIBLE, ctrl.findElementById(1L)!!.visibility)
                assertNotSame("Rollback reloads a fresh group instance", oldGroup, liveGroup)
                assertSame("Rollback selects the live reloaded group", liveGroup, ctrl.getSelectedElement())
                assertFalse("Failed delete must not record undo history", ctrl.canUndo())
                assertFalse(ctrl.canRedo())
                assertSame("Stale detached inspector page must be closed", pages.pageNull, pages.pageNow)

                val livePage = liveGroup.getInfoPage()
                ctrl.toggleInfoPage(livePage)
                livePage.endAnimator()
                assertSame("Reopened inspector page must belong to the live group",
                    liveGroup, livePage.getTag(R.id.crown_auto_color_owner))
                assertSame(livePage, pages.pageNow)
            }
            instrumentation.waitForIdleSync()

            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val pages = ctrl.superPagesController
                val livePage = pages.pageNow
                val confirm = livePage.findViewById<EditText>(R.id.page_group_button_delete_edittext)
                confirm.setText("DELETE")
                val delete = livePage.findViewById<Button>(R.id.page_group_button_delete)
                assertTrue("Live group DELETE action is clickable", delete.performClick())
            }
            instrumentation.waitForIdleSync()

            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val pages = ctrl.superPagesController
                assertNull("Successful delete removes the layer-owned group", ctrl.findElementById(groupId))
                assertNull("Deleted group row must be gone",
                    db.queryElementAttribute(profileId, groupId, Element.COLUMN_INT_ELEMENT_TYPE))
                val child = requireNotNull(ctrl.findElementById(1L))
                assertTrue("Surviving base child stays hidden in the editing layer",
                    ctrl.contexts.model.isHiddenInLayer(1L, layerId))
                assertEquals(View.INVISIBLE, child.visibility)
                assertEquals("Successful delete keeps the editing layer",
                    layerId, ctrl.contexts.editingLayerId)
                assertSame("Successful delete closes the live inspector page", pages.pageNull, pages.pageNow)
                assertTrue("Successful delete records one undo step", ctrl.canUndo())
                ctrl.undo()
                assertNotNull("One undo restores the deleted group", ctrl.findElementById(groupId))
                assertNotNull("One undo keeps the surviving child", ctrl.findElementById(1L))
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(groupId))
                assertFalse("One undo clears layer hiding on the surviving child",
                    ctrl.contexts.model.isHiddenInLayer(1L, layerId))
                assertEquals(View.VISIBLE, ctrl.findElementById(1L)!!.visibility)
                assertFalse("Failure plus one successful delete leaves exactly one undo step", ctrl.canUndo())
            }
        }
    }

    @Test
    fun mixedQuickFillRecordsContextAndBodyChangesInOneUndo() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础", "k62", 200, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层内")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = requireNotNull(owned.elementId)
                val baseElement = requireNotNull(ctrl.findElementById(1L))
                ctrl.setSelectedElement(owned)
                ctrl.toggleMultiSelectMode()
                ctrl.handleElementTapInEditMode(baseElement)
                assertTrue(ctrl.isInMultiSelection(baseElement))
                assertTrue(ctrl.isInMultiSelection(owned))
                val slot = Element.COLUMN_STRING_ELEMENT_VALUE
                ctrl.clearHistory()

                ctrl.applyQuickFillToSelection(listOf("k33" to "E"))

                val setId = ctrl.contexts.setId
                assertEquals("k33", ctrl.contexts.model.get(1L, setId, layerId, slot)?.tag)
                assertEquals("k62", db.queryElementAttribute(profileId, 1L, slot))
                assertEquals("k33", db.queryElementAttribute(profileId, ownedId, slot))
                assertNull(ctrl.contexts.model.get(ownedId, setId, layerId, slot))
                assertTrue("Mixed quick fill must be undoable", ctrl.canUndo())

                ctrl.undo()

                assertNull("One undo clears the layer override",
                    ctrl.contexts.model.get(1L, setId, layerId, slot))
                assertEquals("k62", db.queryElementAttribute(profileId, 1L, slot))
                assertEquals("k45", db.queryElementAttribute(profileId, ownedId, slot))
                assertFalse("Mixed quick fill must record one undo step", ctrl.canUndo())
                assertTrue("Mixed quick fill undo must be redoable", ctrl.canRedo())

                ctrl.redo()

                assertEquals("One redo restores the layer override",
                    "k33", ctrl.contexts.model.get(1L, setId, layerId, slot)?.tag)
                assertEquals("k62", db.queryElementAttribute(profileId, 1L, slot))
                assertEquals("k33", db.queryElementAttribute(profileId, ownedId, slot))
                assertNull(ctrl.contexts.model.get(ownedId, setId, layerId, slot))
                assertTrue(ctrl.canUndo())
                assertFalse(ctrl.canRedo())
            }
        }
    }

    @Test
    fun mixedQuickFillFailureDoesNotRecordEmptyHistory() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础", "k62", 200, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层内")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = requireNotNull(owned.elementId)
                ctrl.setSelectedElement(owned)
                ctrl.toggleMultiSelectMode()
                val slot = Element.COLUMN_STRING_ELEMENT_VALUE
                ctrl.clearHistory()
                val editorDb = ctrl.database()
                try {
                    editorDb.createAbortValueUpdateTrigger(
                        "crown_reject_quickfill_value", profileId, ownedId
                    )
                    ctrl.applyQuickFillToSelection(listOf("k33" to "E"))
                } finally {
                    editorDb.dropTrigger("crown_reject_quickfill_value")
                }
                assertNull(ctrl.contexts.model.get(1L, ctrl.contexts.setId, layerId, slot))
                assertEquals("k62", db.queryElementAttribute(profileId, 1L, slot))
                assertEquals("k45", db.queryElementAttribute(profileId, ownedId, slot))
                assertEquals("k45", requireNotNull(ctrl.findElementById(ownedId)).getPrimaryKeyValue())
                assertFalse("Failed quick fill must not record empty undo history", ctrl.canUndo())
                assertFalse(ctrl.canRedo())
            }
        }
    }

    @Test
    fun mixedQuickFillKeepsHistoryForPersistedContextWhenBodyUpdateFails() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础", "k62", 200, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层内")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = requireNotNull(owned.elementId)
                val baseElement = requireNotNull(ctrl.findElementById(1L))
                ctrl.setSelectedElement(owned)
                ctrl.toggleMultiSelectMode()
                ctrl.handleElementTapInEditMode(baseElement)
                val slot = Element.COLUMN_STRING_ELEMENT_VALUE
                val setId = ctrl.contexts.setId
                ctrl.clearHistory()
                val editorDb = ctrl.database()
                try {
                    editorDb.createAbortValueUpdateTrigger(
                        "crown_reject_quickfill_body", profileId, ownedId
                    )
                    ctrl.applyQuickFillToSelection(listOf("k33" to "E"))
                } finally {
                    editorDb.dropTrigger("crown_reject_quickfill_body")
                }
                assertEquals("Persisted context override must survive body failure",
                    "k33", ctrl.contexts.model.get(1L, setId, layerId, slot)?.tag)
                assertEquals("Failed body row stays unchanged",
                    "k45", db.queryElementAttribute(profileId, ownedId, slot))
                assertEquals("Failed body row must reload in memory",
                    "k45", requireNotNull(ctrl.findElementById(ownedId)).getPrimaryKeyValue())
                assertTrue("Persisted context change must keep its undo entry", ctrl.canUndo())
                ctrl.undo()
                assertNull(ctrl.contexts.model.get(1L, setId, layerId, slot))
                assertEquals("k62", db.queryElementAttribute(profileId, 1L, slot))
                assertFalse(ctrl.canUndo())
            }
        }
    }

    @Test
    fun multiDuplicateSkipsInheritedSelectionAndNoOpsWhenNothingIsDuplicable() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础", "k62", 200, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层内")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = requireNotNull(owned.elementId)
                val baseElement = requireNotNull(ctrl.findElementById(1L))
                assertFalse(ctrl.layerEditPolicy.canDuplicate(baseElement))
                assertTrue(ctrl.layerEditPolicy.canDuplicate(owned))
                ctrl.clearHistory()

                ctrl.setSelectedElement(baseElement)
                ctrl.toggleMultiSelectMode()
                assertTrue(ctrl.isInMultiSelection(baseElement))
                val beforeNoOp = ctrl.elements.mapNotNull { it.elementId }.toSet()
                ctrl.duplicateMultiSelection()
                assertEquals("Empty duplicable selection must not add elements",
                    beforeNoOp, ctrl.elements.mapNotNull { it.elementId }.toSet())
                assertTrue("Empty duplicable selection must stay selected",
                    ctrl.isInMultiSelection(baseElement))
                assertEquals(baseElement.elementId, ctrl.getSelectedElement()?.elementId)
                assertFalse("No-op duplicate must not add undo history", ctrl.canUndo())

                ctrl.toggleMultiSelectMode()
                ctrl.setSelectedElement(owned)
                ctrl.toggleMultiSelectMode()
                ctrl.handleElementTapInEditMode(baseElement)
                assertTrue(ctrl.isInMultiSelection(baseElement))
                assertTrue(ctrl.isInMultiSelection(owned))
                ctrl.duplicateMultiSelection()
                val copies = ctrl.elements.filter {
                    it.elementId != 1L && it.elementId != ownedId
                }
                assertEquals("Only the owned editable element is duplicated", 1, copies.size)
                assertEquals(setOf(copies.single().elementId),
                    ctrl.elements.filter { ctrl.isInMultiSelection(it) }
                        .mapNotNull { it.elementId }.toSet())
                assertTrue(ctrl.canUndo())
                ctrl.undo()
                assertEquals(setOf(1L, ownedId),
                    ctrl.elements.mapNotNull { it.elementId }.toSet())
                assertFalse(ctrl.canUndo())
            }
        }
    }

    @Test
    fun snapshotComparisonAndSafeReadCoverReadFailureAndChange() {
        val base = ContentValues().apply {
            put(Element.COLUMN_LONG_ELEMENT_ID, 1L)
            put(Element.COLUMN_STRING_ELEMENT_TEXT, "A")
        }
        val same = ContentValues(base)
        val changed = ContentValues(base).apply { put(Element.COLUMN_STRING_ELEMENT_TEXT, "B") }
        val history = CrownEditHistoryManager()
        assertTrue(history.configSnapshotsEqual(listOf(base), listOf(same)))
        assertFalse(history.configSnapshotsEqual(listOf(base), listOf(changed)))
        assertFalse(history.configSnapshotsEqual(listOf(base), emptyList()))
        assertNull(readCrownSnapshotOrNull { throw IllegalStateException("read failed") })
        assertEquals(listOf(base), readCrownSnapshotOrNull { listOf(base) })
    }

    @Test
    fun quickFillWithNoEffectiveChangeKeepsExistingHistoryOnly() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础", "k62", 200, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层内")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = requireNotNull(owned.elementId)
                ctrl.setSelectedElement(owned)
                ctrl.toggleMultiSelectMode()
                ctrl.clearHistory()
                val slot = Element.COLUMN_STRING_ELEMENT_VALUE

                ctrl.applyQuickFillToSelection(listOf("k46" to "F"))
                assertEquals("k46", db.queryElementAttribute(profileId, ownedId, slot))
                assertTrue(ctrl.canUndo())

                ctrl.applyQuickFillToSelection(listOf("k46" to "F"))
                ctrl.undo()

                assertEquals("k45", db.queryElementAttribute(profileId, ownedId, slot))
                assertEquals("k45", requireNotNull(ctrl.findElementById(ownedId)).getPrimaryKeyValue())
                assertFalse("No-change quick fill must not add another undo entry", ctrl.canUndo())
            }
        }
    }

    @Test
    fun mixedQuickFillPartialFailureWithExistingHistoryRecordsOneMoreUndo() {
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "基础", "k62", 200, 200)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层内")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = requireNotNull(owned.elementId)
                val baseElement = requireNotNull(ctrl.findElementById(1L))
                val slot = Element.COLUMN_STRING_ELEMENT_VALUE
                val setId = ctrl.contexts.setId
                ctrl.setSelectedElement(owned)
                ctrl.toggleMultiSelectMode()
                ctrl.handleElementTapInEditMode(baseElement)
                ctrl.clearHistory()

                ctrl.applyQuickFillToSelection(listOf("k33" to "E"))
                assertEquals("k33", ctrl.contexts.model.get(1L, setId, layerId, slot)?.tag)
                assertEquals("k33", db.queryElementAttribute(profileId, ownedId, slot))
                assertTrue(ctrl.canUndo())

                val editorDb = ctrl.database()
                try {
                    editorDb.createAbortValueUpdateTrigger(
                        "crown_reject_quickfill_old_history", profileId, ownedId
                    )
                    ctrl.applyQuickFillToSelection(listOf("k34" to "F"))
                } finally {
                    editorDb.dropTrigger("crown_reject_quickfill_old_history")
                }

                assertEquals("Partially persisted context must remain after body failure",
                    "k34", ctrl.contexts.model.get(1L, setId, layerId, slot)?.tag)
                assertEquals("Failed body row stays at the previous edit",
                    "k33", db.queryElementAttribute(profileId, ownedId, slot))
                assertEquals("k33", requireNotNull(ctrl.findElementById(ownedId)).getPrimaryKeyValue())
                assertTrue(ctrl.canUndo())

                ctrl.undo()
                assertEquals("First undo reverts only the partially saved quick fill",
                    "k33", ctrl.contexts.model.get(1L, setId, layerId, slot)?.tag)
                assertEquals("k33", db.queryElementAttribute(profileId, ownedId, slot))
                assertTrue("Older history entry must survive the partial quick fill", ctrl.canUndo())

                ctrl.undo()
                assertNull(ctrl.contexts.model.get(1L, setId, layerId, slot))
                assertEquals("k45", db.queryElementAttribute(profileId, ownedId, slot))
                assertFalse(ctrl.canUndo())
            }
        }
    }

    @Test
    fun deleteLayerCleansButtonAndWheelRawBindingsPreservingUnrelatedNamesAndOrder() {
        val buttonValue = "@switch:layer-2|k48"
        val keptButtonValue = "@hold:layer-1|k61"
        val plainButtonValue = "k62"
        val wheelValue = "@hold:layer-1/k61+@switch:layer-2/k48+k51," +
            "@toggle:layer-2|k45,," +
            "k52|快捷名"
        val wheelNames = listOf("扇区A", "扇区B", "", "扇区D")
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "普通键", buttonValue, 200, 200)
                insertButton(db, profileId, 2L, "无关键", keptButtonValue, 400, 200)
                insertButton(db, profileId, 4L, "纯键", plainButtonValue, 200, 400)
                insertWheel(db, profileId, 3L, wheelValue, wheelNames, 600, 400)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(
                    ctrl.contexts.model.addLayer(base, "保留层").addLayer(base, "删除层")
                ))
                val layers = requireNotNull(ctrl.contexts.currentSet).layers
                val deletedLayerId = layers.single { it.name == "删除层" }.id
                val keptLayerId = layers.single { it.name == "保留层" }.id
                ctrl.contexts.setEditingLayer(deletedLayerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层专属")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = requireNotNull(owned.elementId)
                ctrl.setSelectedElement(owned)
                ctrl.clearHistory()
                val beforeRows = snapshotRows(db, profileId)
                val liveWheelBefore = (requireNotNull(ctrl.findElementById(3L)) as WheelPad).liveSegmentValues()

                assertTrue(ctrl.deleteActionLayer(deletedLayerId))
                assertNull(ctrl.findElementById(ownedId))
                val remainingLayers = requireNotNull(ctrl.contexts.currentSet).layers
                assertFalse(remainingLayers.any { it.id == deletedLayerId })
                assertTrue(remainingLayers.any { it.id == keptLayerId })

                val cleanedButton = requireNotNull(
                    db.queryElementAttribute(profileId, 1L, Element.COLUMN_STRING_ELEMENT_VALUE)
                ) as String
                assertNotEquals(buttonValue, cleanedButton)
                assertTrue("Deleted layer action must not remain in button binding: $cleanedButton",
                    executableActions(cleanedButton).none {
                        CrownContexts.parseLayerAction(it)?.layerId == deletedLayerId
                    })
                val liveButton = requireNotNull(ctrl.findElementById(1L)) as DigitalCommonButton
                assertEquals("Live button binding must match persisted cleanup",
                    cleanedButton, liveButton.getPrimaryKeyValue())
                assertEquals(keptButtonValue,
                    db.queryElementAttribute(profileId, 2L, Element.COLUMN_STRING_ELEMENT_VALUE))
                assertEquals(plainButtonValue,
                    db.queryElementAttribute(profileId, 4L, Element.COLUMN_STRING_ELEMENT_VALUE))
                assertEquals("普通键",
                    db.queryElementAttribute(profileId, 1L, Element.COLUMN_STRING_ELEMENT_TEXT))
                assertEquals("无关键",
                    db.queryElementAttribute(profileId, 2L, Element.COLUMN_STRING_ELEMENT_TEXT))

                val cleanedWheel = requireNotNull(
                    db.queryElementAttribute(profileId, 3L, Element.COLUMN_STRING_ELEMENT_VALUE)
                ) as String
                assertNotEquals(wheelValue, cleanedWheel)
                val loaded = WheelPadBindings.load(cleanedWheel, null, 4)
                assertEquals(4, loaded.values.size)
                assertEquals(listOf("@hold:layer-1|k61", "k51"),
                    executableActions(loaded.values[0]))
                assertTrue("Sector that only referenced the deleted layer must be cleared",
                    executableActions(loaded.values[1]).isEmpty())
                assertTrue("Empty wheel slot must stay in place", loaded.values[2] in setOf("", "null"))
                assertEquals("k52", loaded.values[3])
                assertEquals("快捷名", loaded.names[3])
                assertTrue("No wheel action may still reference the deleted layer",
                    loaded.values.flatMap(::executableActions).none {
                        CrownContexts.parseLayerAction(it)?.layerId == deletedLayerId
                    })
                assertEquals(wheelNames, segmentNamesFromExtras(
                    db.queryElementAttribute(profileId, 3L, Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as String
                ))

                val liveWheel = requireNotNull(ctrl.findElementById(3L)) as WheelPad
                val liveWheelAfter = liveWheel.liveSegmentValues()
                assertEquals(4, liveWheelAfter.size)
                assertEquals(listOf("@hold:layer-1|k61", "k51"),
                    executableActions(liveWheelAfter[0]))
                assertTrue(liveWheelAfter.flatMap(::executableActions).none {
                    CrownContexts.parseLayerAction(it)?.layerId == deletedLayerId
                })
                assertEquals("k52", liveWheelAfter[3])
                assertNotEquals(liveWheelBefore, liveWheelAfter)

                assertTrue(ctrl.canUndo())
                ctrl.undo()
                assertEquals("One undo restores layer, owned row, and every raw binding",
                    beforeRows.mapValues { (_, row) -> row.filterKeys { it != "_id" } },
                    snapshotRows(db, profileId).mapValues { (_, row) -> row.filterKeys { it != "_id" } })
                assertNotNull(ctrl.findElementById(ownedId))
                assertEquals(deletedLayerId, ctrl.contexts.model.ownerLayer(ownedId))
                assertEquals(buttonValue,
                    (requireNotNull(ctrl.findElementById(1L)) as DigitalCommonButton).getPrimaryKeyValue())
                val restoredWheel = requireNotNull(ctrl.findElementById(3L)) as WheelPad
                assertEquals(liveWheelBefore, restoredWheel.liveSegmentValues())
                assertFalse(ctrl.canUndo())

                assertTrue(ctrl.deleteActionLayer(deletedLayerId))
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "重建层")))
                val rebuiltLayer = requireNotNull(ctrl.contexts.currentSet).layers
                    .single { it.name == "重建层" }
                assertEquals("New layer must reuse the deleted layer id", deletedLayerId, rebuiltLayer.id)
                val rebuiltButton = requireNotNull(
                    db.queryElementAttribute(profileId, 1L, Element.COLUMN_STRING_ELEMENT_VALUE)
                ) as String
                assertTrue("Old button binding must not target the rebuilt layer",
                    executableActions(rebuiltButton).none {
                        CrownContexts.parseLayerAction(it)?.layerId == rebuiltLayer.id
                    })
                val rebuiltWheel = WheelPadBindings.load(
                    requireNotNull(
                        db.queryElementAttribute(profileId, 3L, Element.COLUMN_STRING_ELEMENT_VALUE)
                    ) as String,
                    null, 4
                )
                assertTrue("Old wheel binding must not target the rebuilt layer",
                    rebuiltWheel.values.flatMap(::executableActions).none {
                        CrownContexts.parseLayerAction(it)?.layerId == rebuiltLayer.id
                    })
                assertEquals(listOf("@hold:layer-1|k61", "k51"),
                    executableActions(rebuiltWheel.values[0]))
                assertEquals(wheelNames, segmentNamesFromExtras(
                    db.queryElementAttribute(profileId, 3L, Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as String
                ))
            }
        }
    }

    @Test
    fun deleteLayerBindingCleanupFailureRollsBackSurvivorsLayerAndHistory() {
        val buttonValue = "@switch:layer-1|k48"
        val wheelValue = "@hold:layer-2/k61+@toggle:layer-1/k45,k51"
        val wheelNames = listOf("一", "二")
        withEditor(
            seed = { db, profileId ->
                insertButton(db, profileId, 1L, "普通键", buttonValue, 200, 200)
                insertWheel(db, profileId, 2L, wheelValue, wheelNames, 500, 300)
            }
        ) { scenario, db, profileId ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val base = ctrl.contexts.setId
                assertTrue(ctrl.contexts.save(ctrl.contexts.model.addLayer(base, "删除层")))
                val layerId = requireNotNull(ctrl.contexts.currentSet).layers.single().id
                ctrl.contexts.setEditingLayer(layerId)
                val owned = ctrl.addElement(DigitalCommonButton.getInitialInfo().apply {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "层专属")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k45")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 600)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 300)
                })
                val ownedId = requireNotNull(owned.elementId)
                ctrl.setSelectedElement(owned)
                ctrl.clearHistory()
                val beforeRows = snapshotRows(db, profileId)
                val liveWheelBefore = (requireNotNull(ctrl.findElementById(2L)) as WheelPad).liveSegmentValues()
                val editorDb = ctrl.database()
                try {
                    editorDb.createAbortValueUpdateTrigger(
                        "crown_reject_layer_binding_cleanup", profileId, 1L
                    )
                    assertFalse("Layer delete must fail when survivor binding cleanup aborts",
                        ctrl.deleteActionLayer(layerId))
                } finally {
                    editorDb.dropTrigger("crown_reject_layer_binding_cleanup")
                }
                assertEquals("Failed cleanup must roll back deletes, extras, and bindings",
                    beforeRows, snapshotRows(db, profileId))
                assertNotNull(ctrl.findElementById(ownedId))
                assertEquals(layerId, ctrl.contexts.editingLayerId)
                assertEquals(layerId, ctrl.contexts.model.ownerLayer(ownedId))
                assertTrue(requireNotNull(ctrl.contexts.currentSet).layers.any { it.id == layerId })
                assertEquals(ownedId, ctrl.getSelectedElement()?.elementId)
                assertFalse("Failed delete must not add undo history", ctrl.canUndo())
                assertFalse(ctrl.canRedo())
                val button = requireNotNull(ctrl.findElementById(1L)) as DigitalCommonButton
                assertEquals(buttonValue, button.getPrimaryKeyValue())
                val wheel = requireNotNull(ctrl.findElementById(2L)) as WheelPad
                assertEquals(liveWheelBefore, wheel.liveSegmentValues())
                assertEquals(buttonValue,
                    db.queryElementAttribute(profileId, 1L, Element.COLUMN_STRING_ELEMENT_VALUE))
                assertEquals(wheelValue,
                    db.queryElementAttribute(profileId, 2L, Element.COLUMN_STRING_ELEMENT_VALUE))
                assertEquals(wheelNames, segmentNamesFromExtras(
                    db.queryElementAttribute(profileId, 2L, Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as String
                ))
            }
        }
    }

    private companion object {
        val profileIds = AtomicLong(-System.currentTimeMillis() * 1000L)
    }
}
