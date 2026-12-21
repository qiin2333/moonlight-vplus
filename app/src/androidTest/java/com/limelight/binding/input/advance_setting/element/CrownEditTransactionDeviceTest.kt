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

    private fun SuperConfigDatabaseHelper.dropTrigger(name: String) {
        writableDatabase.execSQL("DROP TRIGGER IF EXISTS $name")
    }

    private fun snapshotRows(db: SuperConfigDatabaseHelper, profileId: Long): Map<Long, MutableMap<String, Any>> =
        db.queryAllElementIds(profileId).associateWith { db.queryAllElementAttributes(profileId, it) }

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

    private companion object {
        val profileIds = AtomicLong(-System.currentTimeMillis() * 1000L)
    }
}
