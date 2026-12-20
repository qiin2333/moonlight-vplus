package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import com.limelight.preferences.CrownEditorActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

/** Standalone editor regressions for inspector persistence and group entry points. */
@RunWith(AndroidJUnit4::class)
class CrownInspectorPersistenceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun newProfileId(): Long = profileIds.decrementAndGet()
    private fun newElementId(): Long = elementIds.incrementAndGet()

    private fun insertElement(
        db: SuperConfigDatabaseHelper,
        profileId: Long,
        elementId: Long,
        template: ContentValues,
        customize: ContentValues.() -> Unit = {}
    ) {
        val values = ContentValues(template)
        values.put("config_id", profileId)
        values.put("element_id", elementId)
        values.apply(customize)
        db.insertElement(values)
    }

    private fun withEditor(
        seed: (SuperConfigDatabaseHelper, Long) -> Unit,
        test: (ActivityScenario<CrownEditorActivity>, SuperConfigDatabaseHelper, Long) -> Unit
    ) {
        val context = instrumentation.targetContext
        val profileId = newProfileId()
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                db.insertConfig(ContentValues().apply {
                    put("config_id", profileId)
                    put("config_name", "Persistence regression")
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

    private fun elements(activity: CrownEditorActivity): List<Element> =
        activity.findViewById<FrameLayout>(R.id.layer_2_element)
            .children.filterIsInstance<Element>().toList()

    private fun controller(activity: CrownEditorActivity): ElementController {
        val element = elements(activity).firstOrNull()
            ?: throw AssertionError("Editor has no loaded element to resolve its controller")
        val field = Element::class.java.getDeclaredField("elementController").apply { isAccessible = true }
        return field.get(element) as ElementController
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) view.children.forEach { addAll(views(it)) }
    }

    private fun click(view: View) {
        var target = view
        while (!target.isClickable && target.parent is View) target = target.parent as View
        assertTrue("Click target must be shown: $view", view.isShown && target.isShown)
        assertTrue("View is not clickable: $view", target.isClickable)
        assertTrue("Click was not handled: $view", target.performClick())
    }

    private fun openInspector(scenario: ActivityScenario<CrownEditorActivity>, elementId: Long): SuperPageLayout {
        lateinit var page: SuperPageLayout
        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val element = requireNotNull(ctrl.findElementById(elementId)) {
                "Missing element $elementId"
            }
            ctrl.setSelectedElement(element)
            page = element.getInfoPage()
            ctrl.toggleInfoPage(page)
            page.endAnimator()
        }
        instrumentation.waitForIdleSync()
        return page
    }

    private fun openAdvancedTab(page: SuperPageLayout): View {
        val tab = requireNotNull(page.findViewWithTag<View>("crown_inspector_tabs_tab_advanced")) {
            "Inspector advanced tab was not installed"
        }
        tab.performClick()
        return tab
    }

    private fun findLayerSeekbar(page: SuperPageLayout): NumberSeekbar =
        views(page).filterIsInstance<NumberSeekbar>().singleOrNull { bar ->
            runCatching {
                page.resources.getResourceEntryName(bar.id).endsWith("_layer")
            }.getOrDefault(false)
        } ?: throw AssertionError("Inspector page has no layer NumberSeekbar")

    private fun clickNodeByText(expected: String, timeoutMs: Long = 5000L) {
        val automation = instrumentation.uiAutomation
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var seenTexts: List<String> = emptyList()
        while (SystemClock.uptimeMillis() < deadline) {
            val roots = ArrayList<AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let { roots.add(it) }
            runCatching { automation.windows }.getOrNull()?.forEach { window ->
                val root = runCatching { window.root }.getOrNull()
                if (root != null && roots.none { it.windowId == root.windowId }) roots.add(root)
            }
            val texts = ArrayList<String>()
            for (root in roots) {
                val matched = findAccessibilityNode(root, expected, texts)
                if (matched != null && clickAccessibilityNode(matched)) return
            }
            if (texts.isNotEmpty()) seenTexts = texts
            SystemClock.sleep(50L)
        }
        fail("Could not click '$expected' through UiAutomation; visible texts: $seenTexts")
    }

    private fun findAccessibilityNode(
        root: AccessibilityNodeInfo,
        expected: String,
        seenTexts: MutableList<String>
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val text = node.text?.toString()?.trim().orEmpty()
            val description = node.contentDescription?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) seenTexts.add(text)
            if (text.equals(expected, ignoreCase = true) ||
                description.equals(expected, ignoreCase = true)) {
                return node
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun clickAccessibilityNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isEnabled && node.isClickable &&
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.width() > 0 && bounds.height() > 0) {
            val now = SystemClock.uptimeMillis()
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
            val up = MotionEvent.obtain(now, now + 40L, MotionEvent.ACTION_UP, x, y, 0)
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            val injected = try {
                instrumentation.uiAutomation.injectInputEvent(down, true) &&
                    instrumentation.uiAutomation.injectInputEvent(up, true)
            } finally {
                down.recycle()
                up.recycle()
            }
            if (injected) return true
        }
        var candidate: AccessibilityNodeInfo? = node.parent
        while (candidate != null) {
            if (candidate.isEnabled && candidate.isClickable &&
                candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            candidate = candidate.parent
        }
        return false
    }

    @Test
    fun nineControlLayerSeekbarsSaveThroughRealKeyboardInput() = withEditor(
        seed = { db, profileId ->
            val templates = listOf(
                DigitalCommonButton.getInitialInfo(),
                DigitalSwitchButton.getInitialInfo(),
                DigitalMovableButton.getInitialInfo(),
                DigitalCombineButton.getInitialInfo(),
                DigitalPad.getInitialInfo(),
                AnalogStick.getInitialInfo(),
                DigitalStick.getInitialInfo(),
                InvisibleAnalogStick.getInitialInfo(),
                InvisibleDigitalStick.getInitialInfo()
            )
            for (template in templates) {
                insertElement(db, profileId, newElementId(), template)
            }
        }
    ) { scenario, db, profile ->
        val expectedLayers = LinkedHashMap<Long, Int>()
        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val ids = elements(activity).mapNotNull { it.elementId }
            assertEquals("Nine Crown control types are loaded", 9, ids.size)
            for (id in ids) {
                val element = requireNotNull(ctrl.findElementById(id))
                ctrl.setSelectedElement(element)
                val page = element.getInfoPage()
                ctrl.toggleInfoPage(page)
                page.endAnimator()
                openAdvancedTab(page)
                val layerBar = findLayerSeekbar(page)
                assertTrue("Layer slider is shown for ${element::class.java.simpleName}", layerBar.isShown)
                val before = layerBar.value
                val slider = layerBar.findViewById<SeekBar>(R.id.number_seekbar_seekbar)
                assertTrue("Layer slider accepts focus for ${element::class.java.simpleName}",
                    slider.requestFocus())
                slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
                val after = layerBar.value
                assertTrue("Keyboard input changes layer for ${element::class.java.simpleName}: $before -> $after",
                    after > before)
                assertEquals("Layer save stores the slider value for ${element::class.java.simpleName}",
                    after,
                    (db.queryElementAttribute(profile, id, Element.COLUMN_INT_ELEMENT_LAYER) as Number).toInt())
                expectedLayers[id] = after
                page.pageReturn()
                page.endAnimator()
            }
        }

        assertEquals(9, expectedLayers.size)
        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            ctrl.loadAllElement(profile)
        }
        instrumentation.waitForIdleSync()
        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            for ((id, expected) in expectedLayers) {
                val element = requireNotNull(ctrl.findElementById(id))
                assertEquals("Reloaded element layer for ${element::class.java.simpleName}",
                    expected, element.layer)
                ctrl.setSelectedElement(element)
                val reopened = element.getInfoPage()
                ctrl.toggleInfoPage(reopened)
                reopened.endAnimator()
                openAdvancedTab(reopened)
                assertEquals("Reopened layer slider for ${element::class.java.simpleName}",
                    expected, findLayerSeekbar(reopened).value)
                reopened.pageReturn()
                reopened.endAnimator()
            }
        }
    }

    @Test
    fun originalCopyActionsKeepSwitchComboAndTrackpadFields() {
        val templates = listOf(
            DigitalSwitchButton.getInitialInfo().apply {
                put(Element.COLUMN_STRING_ELEMENT_VALUE, "k60")
            } to R.id.page_digital_switch_button_copy,
            DigitalCombineButton.getInitialInfo().apply {
                put(Element.COLUMN_STRING_ELEMENT_VALUE, "k59")
                put(Element.COLUMN_STRING_ELEMENT_UP_VALUE, "k31")
                put(Element.COLUMN_STRING_ELEMENT_DOWN_VALUE, "k32")
                put(Element.COLUMN_STRING_ELEMENT_LEFT_VALUE, "m1")
                put(Element.COLUMN_STRING_ELEMENT_RIGHT_VALUE, "k33")
            } to R.id.page_digital_combine_button_copy,
            DigitalMovableButton.getInitialInfo().apply {
                put(Element.COLUMN_INT_ELEMENT_SENSE, 123)
                put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, """{"isTrackpadMode":true,"custom":"keep"}""")
            } to R.id.page_digital_movable_button_copy
        ).associateBy { newElementId() }
        withEditor(seed = { db, profile ->
            templates.forEach { (id, pair) ->
                insertElement(db, profile, id, pair.first) {
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 300)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 260)
                    put(Element.COLUMN_INT_ELEMENT_WIDTH, 120)
                    put(Element.COLUMN_INT_ELEMENT_HEIGHT, 110)
                    put(Element.COLUMN_INT_ELEMENT_LAYER, 42)
                }
            }
        }) { scenario, db, profile ->
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                for ((id, pair) in templates) {
                    val (template, action) = pair
                    val source = requireNotNull(ctrl.findElementById(id))
                    val before = db.queryAllElementIds(profile).toSet()
                    // Exercise the per-control action before the workbench promotes its shared footer.
                    assertTrue(source.getInfoPage().findViewById<View>(action).performClick())
                    val copyId = (db.queryAllElementIds(profile).toSet() - before).single()
                    val row = db.queryAllElementAttributes(profile, copyId)
                    val original = db.queryAllElementAttributes(profile, id)
                    for (column in template.keySet() - setOf(Element.COLUMN_INT_ELEMENT_CENTRAL_X, Element.COLUMN_STRING_EXTRA_ATTRIBUTES)) {
                        assertEquals("${source.javaClass.simpleName} $column", original[column], row[column])
                    }
                    assertEquals(420L, row[Element.COLUMN_INT_ELEMENT_CENTRAL_X])
                    if (source is DigitalMovableButton) {
                        val extras = JSONObject(row[Element.COLUMN_STRING_EXTRA_ATTRIBUTES] as String)
                        assertTrue(extras.getBoolean("isTrackpadMode"))
                        assertEquals("keep", extras.getString("custom"))
                    }
                }
            }
        }
    }

    @Test
    fun inspectorCopyPreservesExtrasAndClosesTheOldPage() {
        val sourceId = newElementId()
        withEditor(
            seed = { db, profileId ->
                val extras = JSONObject().apply {
                    put(Element.CROWN_EXTRA_MATERIAL_PRESET, CrownMaterialTheme.CYBER_GLOW.id)
                    put(Element.CROWN_EXTRA_ICON, "test_icon_marker")
                    put(Element.CROWN_EXTRA_CONTENT_MODE, Element.CROWN_CONTENT_MODE_ICON_TEXT)
                    put("persistenceUnknownText", "keep-$profileId")
                    put("persistenceUnknownNumber", 73)
                    put("persistenceUnknownFlag", true)
                }
                insertElement(db, profileId, sourceId, DigitalCommonButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "COPYME")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k29")
                    put(Element.COLUMN_INT_ELEMENT_WIDTH, 110)
                    put(Element.COLUMN_INT_ELEMENT_HEIGHT, 110)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 300)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 240)
                    put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, extras.toString())
                }
            }
        ) { scenario, db, profile ->
        val page = openInspector(scenario, sourceId)
        val sourceX = (db.queryElementAttribute(profile, sourceId, Element.COLUMN_INT_ELEMENT_CENTRAL_X) as Number).toInt()
        val sourceExtras = JSONObject(
            db.queryElementAttribute(profile, sourceId, Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as String
        )

        scenario.onActivity { activity ->
            val actionBar = requireNotNull(page.findViewWithTag<View>("crown_detail_action_bar")) {
                "Inspector action bar was not promoted"
            }
            val copyLabel = activity.getString(R.string.layout_capability_diagnostic_text_79d3a)
            val copyText = views(actionBar).filterIsInstance<TextView>().singleOrNull {
                it.text.toString() == copyLabel
            } ?: throw AssertionError("Inspector copy action is missing")
            assertTrue("Inspector copy action is visible", copyText.isShown)
            click(copyText)
        }
        instrumentation.waitForIdleSync()

        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val pages = ctrl.superPagesController
            val loaded = elements(activity)
            assertEquals("Copy adds exactly one element", 2, loaded.size)
            val duplicate = loaded.single { it.elementId != sourceId }
            val duplicateId = requireNotNull(duplicate.elementId)
            assertNotEquals(sourceId, duplicateId)
            assertSame("The copy becomes the selected element", duplicate, ctrl.getSelectedElement())
            assertSame("Copy closes the old inspector page", pages.pageNull, pages.pageNow)

            val dupX = (db.queryElementAttribute(profile, duplicateId, Element.COLUMN_INT_ELEMENT_CENTRAL_X) as Number).toInt()
            val dupY = (db.queryElementAttribute(profile, duplicateId, Element.COLUMN_INT_ELEMENT_CENTRAL_Y) as Number).toInt()
            assertNotEquals("Duplicate is repositioned from its source", sourceX, dupX)
            assertEquals("COPYME",
                db.queryElementAttribute(profile, duplicateId, Element.COLUMN_STRING_ELEMENT_TEXT))
            assertEquals("k29",
                db.queryElementAttribute(profile, duplicateId, Element.COLUMN_STRING_ELEMENT_VALUE))
            assertEquals((db.queryElementAttribute(profile, sourceId, Element.COLUMN_INT_ELEMENT_LAYER) as Number).toInt(),
                (db.queryElementAttribute(profile, duplicateId, Element.COLUMN_INT_ELEMENT_LAYER) as Number).toInt())
            assertEquals(110,
                (db.queryElementAttribute(profile, duplicateId, Element.COLUMN_INT_ELEMENT_WIDTH) as Number).toInt())
            assertEquals(110,
                (db.queryElementAttribute(profile, duplicateId, Element.COLUMN_INT_ELEMENT_HEIGHT) as Number).toInt())

            val dupExtras = JSONObject(
                db.queryElementAttribute(profile, duplicateId, Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as String
            )
            for (key in listOf(
                Element.CROWN_EXTRA_MATERIAL_PRESET,
                Element.CROWN_EXTRA_ICON,
                Element.CROWN_EXTRA_CONTENT_MODE,
                "persistenceUnknownText",
                "persistenceUnknownNumber",
                "persistenceUnknownFlag"
            )) {
                assertEquals("Copy preserves extra '$key'",
                    sourceExtras.get(key).toString(), dupExtras.get(key).toString())
            }
            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            assertTrue("Plugin canvas must be laid out", canvas.width > 0 && canvas.height > 0)
            assertEquals(canvas.width, dupExtras.getInt(Element.CROWN_EXTRA_REF_WIDTH))
            assertEquals(canvas.height, dupExtras.getInt(Element.CROWN_EXTRA_REF_HEIGHT))
            assertEquals("Copy recomputes anchorX",
                dupX.toFloat() / canvas.width, dupExtras.getDouble(Element.CROWN_EXTRA_ANCHOR_X).toFloat(), 0.002f)
            assertEquals("Copy recomputes anchorY",
                dupY.toFloat() / canvas.height, dupExtras.getDouble(Element.CROWN_EXTRA_ANCHOR_Y).toFloat(), 0.002f)
        }
        }
    }

    @Test
    fun wheelCanEnterExistingGroupInspectorAndReturnToTheWheel() {
        val groupId = newElementId()
        val wheelId = newElementId()
        withEditor(
            seed = { db, profileId ->
                insertElement(db, profileId, groupId, GroupButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "ExistingGroup")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "-1")
                }
                insertElement(db, profileId, wheelId, WheelPad.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k51,k32,k47,k29,k45,k33,k46,k31")
                }
            }
        ) { scenario, db, profile ->
        var wheelPage: SuperPageLayout? = null
        lateinit var addGroupLabel: String
        lateinit var groupLabel: String
        lateinit var groupActionLabel: String

        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val wheel = requireNotNull(ctrl.findElementById(wheelId)) as WheelPad
            val group = requireNotNull(ctrl.findElementById(groupId)) as GroupButton
            addGroupLabel = activity.getString(R.string.wheel_add_group_key)
            groupLabel = "${group.getText()} (ID: ${group.elementId})"
            groupActionLabel = activity.getString(
                R.string.wheel_group_button_action,
                activity.getString(R.string.wheel_value_group, group.getText())
            )
            ctrl.setSelectedElement(wheel)
            val page = wheel.getInfoPage()
            ctrl.toggleInfoPage(page)
            page.endAnimator()
            wheelPage = page
            val valueText = page.findViewById<LinearLayout>(R.id.page_wheel_pad_values_container)
                .getChildAt(0).findViewById<TextView>(R.id.item_key_value_value)
            assertTrue("Sector value opens the wheel combination dialog", valueText.performClick())
        }
        instrumentation.waitForIdleSync()
        clickNodeByText(addGroupLabel)
        instrumentation.waitForIdleSync()
        clickNodeByText(groupLabel)
        instrumentation.waitForIdleSync()

        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val pages = ctrl.superPagesController
            val savedValue = db.queryElementAttribute(
                profile, wheelId, Element.COLUMN_STRING_ELEMENT_VALUE
            ) as String
            assertEquals("Wheel sector stores the existing group id", "gb$groupId", savedValue.split(",").first())
            assertSame("Wheel inspector stays open after choosing an existing group",
                wheelPage, pages.pageNow)
            val page = requireNotNull(wheelPage)
            val valueText = page.findViewById<LinearLayout>(R.id.page_wheel_pad_values_container)
                .getChildAt(0).findViewById<TextView>(R.id.item_key_value_value)
            assertTrue("Saved group sector reopens the combination dialog", valueText.performClick())
        }
        instrumentation.waitForIdleSync()
        clickNodeByText(groupActionLabel)
        instrumentation.waitForIdleSync()

        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val pages = ctrl.superPagesController
            val group = requireNotNull(ctrl.findElementById(groupId)) as GroupButton
            val wheel = requireNotNull(ctrl.findElementById(wheelId)) as WheelPad
            val groupPage = requireNotNull(pages.pageNow as? SuperPageLayout)
            assertSame("Entering from a wheel selects the existing group", group, ctrl.getSelectedElement())
            assertSame("Entering from a wheel opens that group's inspector page",
                group.getInfoPage(), pages.pageNow)
            assertNotNull("Inspector tabs are installed on the existing group page",
                groupPage.findViewWithTag<View>("crown_inspector_tabs_tab_advanced"))
            assertNotNull("Inspector preview is installed on the existing group page",
                groupPage.findViewById<View>(R.id.crown_inspector_preview_view))
            assertEquals("Inspector title reflects the existing group",
                group.getCrownInspectorTitle(),
                groupPage.findViewById<TextView>(R.id.crown_page_title_text).text.toString())
            assertEquals("No extra group is created for an existing selection",
                1, ctrl.elements.count { it is GroupButton })

            groupPage.pageReturn()
            groupPage.endAnimator()
            assertSame("Returning restores the wheel inspector page", wheelPage, pages.pageNow)
            assertSame("Returning restores wheel selection", wheel, ctrl.getSelectedElement())
        }
        }
    }

    @Test
    fun groupInspectorDeletesGroupAndChildrenWithUndo() {
        lateinit var fixture: GroupFixture
        withEditor(
            seed = { db, profileId ->
                val unrelatedId = newElementId()
                val child1Id = newElementId()
                val child2Id = newElementId()
                val groupId = newElementId()
                fixture = GroupFixture(unrelatedId, groupId, child1Id, child2Id)
                insertElement(db, profileId, unrelatedId, DigitalCommonButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "KEEP")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 700)
                }
                insertElement(db, profileId, child1Id, DigitalCommonButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "C1")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 360)
                }
                insertElement(db, profileId, child2Id, DigitalCommonButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "C2")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 460)
                }
                insertElement(db, profileId, groupId, GroupButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "DELETE GROUP")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "-1,$child1Id,$child2Id")
                }
            }
        ) { scenario, db, profile ->
        val allIds = listOf(fixture.unrelatedId, fixture.groupId, fixture.child1Id, fixture.child2Id)
        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val group = requireNotNull(ctrl.findElementById(fixture.groupId)) as GroupButton
            assertEquals("Both recorded children are linked",
                setOf(fixture.child1Id, fixture.child2Id), group.getChildIds().toSet())
            ctrl.setSelectedElement(group)
            val page = group.getInfoPage()
            ctrl.toggleInfoPage(page)
            page.endAnimator()
        }
        instrumentation.waitForIdleSync()
        val before = allIds.associateWith { db.queryAllElementAttributes(profile, it) }

        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val page = requireNotNull(ctrl.superPagesController.pageNow as? SuperPageLayout)
            val actionBar = requireNotNull(page.findViewWithTag<View>("crown_detail_action_bar"))
            val onlyGroupLabel = activity.getString(R.string.crown_inspector_delete_group_only)
            val onlyGroupAction = views(actionBar).filterIsInstance<TextView>().singleOrNull {
                it.text.toString() == onlyGroupLabel
            } ?: throw AssertionError("Delete-group-only footer action is missing")
            click(onlyGroupAction)
            assertNull("Footer action deletes the group only", ctrl.findElementById(fixture.groupId))
            assertNotNull("Footer action keeps first child", ctrl.findElementById(fixture.child1Id))
            assertNotNull("Footer action keeps second child", ctrl.findElementById(fixture.child2Id))
            assertTrue("Footer delete is undoable", ctrl.canUndo())
            ctrl.undo()
            assertNotNull("Undo restores the group only deletion", ctrl.findElementById(fixture.groupId))
            assertNotNull(ctrl.findElementById(fixture.child1Id))
            assertNotNull(ctrl.findElementById(fixture.child2Id))

            val restoredGroup = requireNotNull(ctrl.findElementById(fixture.groupId)) as GroupButton
            ctrl.setSelectedElement(restoredGroup)
            val restoredPage = restoredGroup.getInfoPage()
            ctrl.toggleInfoPage(restoredPage)
            restoredPage.endAnimator()
        }
        instrumentation.waitForIdleSync()

        scenario.onActivity { activity ->
            val ctrl = controller(activity)
            val page = requireNotNull(ctrl.superPagesController.pageNow as? SuperPageLayout)
            val deleteButton = page.findViewById<Button>(R.id.page_group_button_delete)
            assertTrue("Original DELETE area remains visible in the group inspector",
                deleteButton.visibility == View.VISIBLE)
            assertTrue("Group DELETE button is shown", deleteButton.isShown)
            val confirm = page.findViewById<EditText>(R.id.page_group_button_delete_edittext)
            confirm.setText("DELETE")
            assertTrue("Original DELETE action is clickable", deleteButton.performClick())
            assertNull("Original DELETE removes the group", ctrl.findElementById(fixture.groupId))
            assertNull("Original DELETE removes the first child", ctrl.findElementById(fixture.child1Id))
            assertNull("Original DELETE removes the second child", ctrl.findElementById(fixture.child2Id))
            assertNotNull("Original DELETE keeps unrelated elements",
                ctrl.findElementById(fixture.unrelatedId))
            assertEquals("Only the unrelated element remains",
                setOf(fixture.unrelatedId), elements(activity).mapNotNull { it.elementId }.toSet())
            assertTrue("Deleting group and children records one undo step", ctrl.canUndo())
            ctrl.undo()
            assertEquals("One undo restores the group, both children and unrelated element",
                setOf(fixture.groupId, fixture.child1Id, fixture.child2Id, fixture.unrelatedId),
                elements(activity).mapNotNull { it.elementId }.toSet())
        }
        instrumentation.waitForIdleSync()
        assertEquals("Undo restores all element rows exactly",
            before, allIds.associateWith { db.queryAllElementAttributes(profile, it) })
        }
    }

    @Test
    fun simplifyPerformanceInspectorShowsMultilineTemplateReadableTextAndPersistsBorderColor() {
        val perfId = newElementId()
        val expectedBorderColor = 0xCC33AAFF.toInt()
        withEditor(
            seed = { db, profileId ->
                insertElement(db, profileId, perfId, SimplifyPerformance.getInitialInfo()) {
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 360)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 220)
                }
            }
        ) { scenario, db, profile ->
            val page = openInspector(scenario, perfId)
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                val edit = page.findViewById<EditText>(R.id.page_simplify_performance_text)
                assertNotNull("Template EditText must exist", edit)
                assertTrue("Template EditText must allow multiline editing", edit.maxLines >= 8)
                assertTrue(
                    "Template EditText must have sufficient height to avoid 2-line clipping",
                    edit.minHeight >= (100f * density).toInt()
                )
                assertNotNull(
                    "Border color picker row must exist",
                    page.findViewById<View>(R.id.page_simplify_performance_border_color)
                )

                val nightMask = activity.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK
                if (nightMask != android.content.res.Configuration.UI_MODE_NIGHT_YES) {
                    val whiteHelpTexts = views(page).filterIsInstance<TextView>().filter { tv ->
                        tv.isShown && tv.text.isNotBlank() && tv !is Button &&
                            (tv.currentTextColor and 0x00FFFFFF) == 0x00FFFFFF &&
                            android.graphics.Color.alpha(tv.currentTextColor) > 200
                    }
                    assertTrue(
                        "Light-mode inspector must not leave white-on-white TextViews: ${whiteHelpTexts.map { it.text }}",
                        whiteHelpTexts.isEmpty()
                    )
                }

                val ctrl = controller(activity)
                val perf = requireNotNull(ctrl.findElementById(perfId)) as SimplifyPerformance
                val style = requireNotNull(perf.getCrownStyle())
                perf.applyCrownStyle(style.copy(normalColor = expectedBorderColor))
                perf.save()
                assertEquals(expectedBorderColor, perf.getCrownStyle()?.normalColor)
            }
            instrumentation.waitForIdleSync()
            val savedBorder = (db.queryElementAttribute(
                profile, perfId, Element.COLUMN_INT_ELEMENT_PRESSED_COLOR
            ) as Number).toInt()
            assertEquals("Border color must persist to COLUMN_INT_ELEMENT_PRESSED_COLOR", expectedBorderColor, savedBorder)
        }
    }

    @Test
    fun groupButtonQuickToolbarDeleteDialogRestoresHiddenChildAndSupportsWithChildren() {
        val keepId = newElementId()
        val childId = newElementId()
        val groupId = newElementId()
        withEditor(
            seed = { db, profileId ->
                insertElement(db, profileId, keepId, DigitalCommonButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "KEEP")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 700)
                }
                insertElement(db, profileId, childId, DigitalCommonButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "HID")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 360)
                }
                insertElement(db, profileId, groupId, GroupButton.getInitialInfo()) {
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "GRP")
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "-1,$childId")
                }
            }
        ) { scenario, _, _ ->
            lateinit var onlyGroupLabel: String
            lateinit var withChildrenLabel: String
            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                val group = requireNotNull(ctrl.findElementById(groupId)) as GroupButton
                val child = requireNotNull(ctrl.findElementById(childId))
                child.setGroupHidden(true)
                assertEquals(View.INVISIBLE, child.visibility)

                onlyGroupLabel = activity.getString(R.string.crown_group_delete_only_group)
                withChildrenLabel = activity.getString(R.string.crown_group_delete_with_children, 1)
                ctrl.setSelectedElement(group)
                val deleteLabel = activity.getString(R.string.crown_ctx_delete)
                val quickDelete = views(activity.window.decorView).filterIsInstance<TextView>()
                    .firstOrNull { it.isShown && it.text.toString() == deleteLabel }
                    ?: throw AssertionError("Quick toolbar delete button not found")
                click(quickDelete)
            }
            instrumentation.waitForIdleSync()
            clickNodeByText(onlyGroupLabel)
            instrumentation.waitForIdleSync()

            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                assertNull("Only-group choice removes the group", ctrl.findElementById(groupId))
                val survivingChild = requireNotNull(ctrl.findElementById(childId))
                assertEquals("Hidden child must be restored to VISIBLE when group is deleted",
                    View.VISIBLE, survivingChild.visibility)
                assertTrue(ctrl.canUndo())
                ctrl.undo()
                val restoredGroup = requireNotNull(ctrl.findElementById(groupId)) as GroupButton
                ctrl.setSelectedElement(restoredGroup)
                val deleteLabel = activity.getString(R.string.crown_ctx_delete)
                val quickDelete = views(activity.window.decorView).filterIsInstance<TextView>()
                    .firstOrNull { it.isShown && it.text.toString() == deleteLabel }
                    ?: throw AssertionError("Quick toolbar delete button not found after undo")
                click(quickDelete)
            }
            instrumentation.waitForIdleSync()
            clickNodeByText(withChildrenLabel)
            instrumentation.waitForIdleSync()

            scenario.onActivity { activity ->
                val ctrl = controller(activity)
                assertNull("With-children choice removes the group", ctrl.findElementById(groupId))
                assertNull("With-children choice removes its child", ctrl.findElementById(childId))
                assertNotNull("Unrelated element must remain", ctrl.findElementById(keepId))
            }
        }
    }

    private data class GroupFixture(
        val unrelatedId: Long,
        val groupId: Long,
        val child1Id: Long,
        val child2Id: Long
    )

    private companion object {
        val profileIds = AtomicLong(-System.currentTimeMillis() * 1000L)
        val elementIds = AtomicLong(10_000L)
    }
}
