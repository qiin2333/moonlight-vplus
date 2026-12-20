package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.preferences.CrownEditorActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Real standalone editor entry. Only the temporary test profile is created/deleted. */
@RunWith(AndroidJUnit4::class)
class CrownWorkbenchRevisionTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    // A stored anchor basis prevents unrelated first-load anchor initialization from
    // rewriting the raw historical extras before the test explicitly edits a key.
    private val ordinaryExtras = """{"refW":1280,"refH":720,"anchorX":0.3,"anchorY":0.5,"relW":0.12,"relH":0.12}"""
    private val historicalExtras = """{"refW":1280,"refH":720,"anchorX":0.65,"anchorY":0.55,"relW":0.12,"relH":0.12,"crownActionSetId":"vehicle","crownOutlineHidden":true,"crownOutlineLocked":true}"""

    private fun withEditor(test: (ActivityScenario<CrownEditorActivity>, SuperConfigDatabaseHelper, Long) -> Unit) {
        val context = instrumentation.targetContext
        val profileId = -System.currentTimeMillis()
        SuperConfigDatabaseHelper(context).use { db ->
            try {
                db.insertConfig(ContentValues().apply { put("config_id", profileId); put("config_name", "Revision test") })
                db.insertElement(DigitalCommonButton.getInitialInfo().apply {
                    put("config_id", profileId); put("element_id", 1L)
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k51")
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "W")
                    put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, ordinaryExtras)
                })
                db.insertElement(DigitalCommonButton.getInitialInfo().apply {
                    put("config_id", profileId); put("element_id", 2L)
                    put(Element.COLUMN_STRING_ELEMENT_VALUE, "k29")
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "A")
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_X, 832)
                    put(Element.COLUMN_INT_ELEMENT_CENTRAL_Y, 396)
                    put(Element.COLUMN_STRING_EXTRA_ATTRIBUTES, historicalExtras)
                })
                ActivityScenario.launch<CrownEditorActivity>(CrownEditorActivity.createIntent(context, profileId)).use {
                    instrumentation.waitForIdleSync()
                    test(it, db, profileId)
                }
            } finally { db.deleteConfig(profileId) }
        }
    }

    private fun elements(activity: CrownEditorActivity): List<Element> =
        activity.findViewById<FrameLayout>(R.id.layer_2_element).children.filterIsInstance<Element>().toList()

    private fun element(activity: CrownEditorActivity): Element = elements(activity).single { it.elementId == 1L }

    private fun controller(element: Element): ElementController =
        Element::class.java.getDeclaredField("elementController").apply { isAccessible = true }.get(element) as ElementController

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) view.children.forEach { addAll(views(it)) }
    }

    private fun assertBothKeysVisible(activity: CrownEditorActivity) {
        val keys = elements(activity)
        assertEquals("Both ordinary keys load in the same canvas", setOf(1L, 2L), keys.map { it.elementId }.toSet())
        assertEquals(2, keys.size)
        keys.forEach { key ->
            assertTrue(key is DigitalCommonButton)
            assertEquals("Key ${key.elementId} remains visible", View.VISIBLE, key.visibility)
            assertTrue("Key ${key.elementId} is shown in the real editor", key.isShown)
        }
    }

    private fun assertHistoricalExtrasUnchanged(db: SuperConfigDatabaseHelper, profile: Long) {
        assertEquals("Opening or changing modes must not rewrite the historical extras", historicalExtras,
            db.queryElementAttribute(profile, 2L, Element.COLUMN_STRING_EXTRA_ATTRIBUTES))
    }

    private fun assertNoRetiredLayerEntry(root: View) {
        val retiredLabel = Regex("layers?|outline|切层|切層|图层|圖層|大纲|大綱", RegexOption.IGNORE_CASE)
        assertFalse("No retired layer/outline tab or entry", views(root).any {
            if (it.tag == "crown_contexts_chip") return@any false
            retiredLabel.containsMatchIn((it as? TextView)?.text?.toString().orEmpty()) ||
                retiredLabel.containsMatchIn(it.contentDescription?.toString().orEmpty())
        })
    }

    private fun findTextView(root: View, text: String): TextView =
        views(root).filterIsInstance<TextView>().firstOrNull { it.text.toString() == text }
            ?: throw AssertionError("Missing TextView with text: $text")

    private fun click(view: View) {
        var target = view
        while (!target.isClickable && target.parent is View) target = target.parent as View
        assertTrue("Click target must be shown: $view", view.isShown && target.isShown)
        assertTrue("View is not clickable: $view", target.isClickable)
        assertTrue("Click was not handled: $view", target.performClick())
    }

    private fun overlayChildOf(activity: CrownEditorActivity, descendant: View): View {
        val host = activity.findViewById<ViewGroup>(R.id.advance_setting_view)
        var overlay: View = descendant
        while (overlay.parent is View && overlay.parent !== host) overlay = overlay.parent as View
        assertTrue("View is inside the editor overlay", overlay is ViewGroup && overlay.parent === host)
        var child: View = descendant
        while (child.parent !== overlay) {
            child = child.parent as? View ?: throw AssertionError("View is not below the editor overlay")
        }
        return child
    }

    private fun assertShownWithRect(view: View, message: String) {
        assertTrue("$message is attached", view.isAttachedToWindow)
        assertTrue("$message is shown", view.isShown)
        assertTrue("$message has a laid-out size", view.width > 0 && view.height > 0)
        val rect = Rect()
        assertTrue("$message has a visible rect", view.getGlobalVisibleRect(rect))
        assertTrue("$message visible rect is non-empty", rect.width() > 0 && rect.height() > 0)
    }

    private fun assertOnlyPopupVisible(activity: CrownEditorActivity, activeRes: Int?) {
        val markers = listOf(
            R.string.crown_theme_section,
            R.string.crown_multi_align_left,
            R.string.crown_multi_same_size,
            R.string.crown_multi_sync_style,
            R.string.crown_fill_qwer
        )
        for (res in markers) {
            val text = activity.getString(res)
            val marker = findTextView(activity.window.decorView, text)
            if (res == activeRes) {
                assertShownWithRect(overlayChildOf(activity, marker), "$text popup")
                assertShownWithRect(marker, "$text action")
            } else {
                assertFalse("$text popup must not stay visible", marker.isShown)
            }
        }
    }

    private fun clickAfterLayout(scenario: ActivityScenario<CrownEditorActivity>, action: (CrownEditorActivity) -> Unit) {
        val layout = CountDownLatch(1)
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            decor.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    decor.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    layout.countDown()
                }
            })
            action(activity)
        }
        assertTrue("Click did not trigger a layout pass", layout.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun drawingOrderAndSelectionSurviveLayerHistoryAndProfileSwitch() = withEditor { scenario, db, profile ->
        val other = profile - 1L
        db.insertConfig(ContentValues().apply { put("config_id", other); put("config_name", "Empty") })
        try {
            scenario.onActivity { activity ->
                val first = element(activity)
                val ctrl = controller(first)
                fun checkOrder(vararg ids: Long) {
                    val canvas = elements(activity)
                    assertEquals(ids.toList(), canvas.map { it.elementId })
                    assertEquals(canvas, ctrl.elements)
                }
                checkOrder(1L, 2L)
                ctrl.setSelectedElement(first)
                ctrl.toggleMultiSelectMode()
                val before = ctrl.captureSnapshot(first)
                first.setElementLayer(first.layer + 1)
                first.save()
                ctrl.commitElementChange(first, before)
                checkOrder(2L, 1L)
                ctrl.undo()
                checkOrder(1L, 2L)
                assertNotSame(first, element(activity))
                assertSame(element(activity), ctrl.getSelectedElement())
                assertTrue(ctrl.isInMultiSelection(element(activity)))
                assertFalse(ctrl.isInMultiSelection(first))
                ctrl.redo()
                checkOrder(2L, 1L)
                assertTrue(ctrl.isInMultiSelection(element(activity)))
                ctrl.loadAllElement(other)
                checkOrder()
                assertFalse(ctrl.canUndo())
                assertFalse(ctrl.canRedo())
                assertFalse(ctrl.isMultiSelectMode())
                assertNull(ctrl.getSelectedElement())
                ctrl.loadAllElement(profile)
                checkOrder(2L, 1L)
            }
        } finally {
            db.deleteConfig(other)
        }
    }

    @Test
    fun iconPopoverEditsOnlyCurrentSelectionAndRecordsOneUndoPerChoice() = withEditor { scenario, _, _ ->
        scenario.awaitEditorWindow()
        fun choose(id: Long, icon: String) {
            clickAfterLayout(scenario) { activity ->
                val key = elements(activity).single { it.elementId == id }
                controller(key).setSelectedElement(key)
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_ctx_icon)))
            }
            scenario.onActivity { activity ->
                val title = findTextView(activity.window.decorView, activity.getString(R.string.crown_icon_title))
                val popup = overlayChildOf(activity, title)
                val chip = views(popup).single { it.contentDescription == icon }
                assertShownWithRect(chip, icon)
                click(chip)
                click(findTextView(popup, activity.getString(R.string.crown_back)))
                assertFalse(popup.isShown)
            }
        }
        choose(1L, CrownSurfaceRenderer.ICON_CROSSHAIR)
        choose(2L, CrownSurfaceRenderer.ICON_JUMP)
        scenario.onActivity { activity ->
            val ctrl = controller(element(activity))
            fun icons() = elements(activity).sortedBy { it.elementId }.map { it.crownIconId() }
            val both = listOf(CrownSurfaceRenderer.ICON_CROSSHAIR, CrownSurfaceRenderer.ICON_JUMP)
            assertEquals(both, icons())
            ctrl.undo()
            assertEquals(listOf(both.first(), null), icons())
            ctrl.undo()
            assertEquals(listOf(null, null), icons())
            assertFalse(ctrl.canUndo())
            ctrl.redo()
            ctrl.redo()
            assertEquals(both, icons())
        }
    }

    private fun tapElement(element: Element) {
        val downTime = SystemClock.uptimeMillis()
        val x = element.getElementWidth() / 2f
        val y = element.getElementHeight() / 2f
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 16L, MotionEvent.ACTION_UP, x, y, 0)
        try {
            assertTrue(element.onTouchEvent(down))
            assertTrue(element.onTouchEvent(up))
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    @Test fun realEditorKeepsFixedWidthsAndAllChromeHidesForGestures() = withEditor { scenario, _, _ ->
        scenario.onActivity { activity ->
            val ctrl = controller(element(activity))
            val collapse = views(activity.window.decorView).first {
                it.contentDescription == activity.getString(R.string.crown_collapse_toolbar)
            }
            val top = collapse.parent as View
            assertNoRetiredLayerEntry(top)
            val density = activity.resources.displayMetrics.density
            assertTrue("Top toolbar is between 34 and 44dp", top.height in (34*density).toInt()..(44*density).toInt())
            ctrl.setEditorGestureActive("marquee", true)
            assertFalse("All chrome hidden during marquee", top.isShown)
            assertEquals(0f, ctrl.superPagesController.chromeAlpha, .001f)
            ctrl.setEditorGestureActive("add", true)
            ctrl.setEditorGestureActive("marquee", false)
            assertFalse("Nested add still suppresses chrome", top.isShown)
            ctrl.setEditorGestureActive("add", false)
            assertTrue("Chrome restored", top.isShown)
            assertEquals(1f, ctrl.superPagesController.chromeAlpha, .001f)
            ctrl.toggleAddDrawer()
            ctrl.superPagesController.pageNow.endAnimator()
            val page = ctrl.superPagesController.pageNow
            assertEquals((320*density).toInt().coerceAtMost(activity.findViewById<View>(R.id.super_pages_box).width), page.layoutParams.width)
            assertNotNull(page.findViewById<View>(R.id.page_edit_add_digital_common_button))
            ctrl.toggleAddDrawer()
            ctrl.superPagesController.pageNow.endAnimator()
            ctrl.setSelectedElement(element(activity))
            ctrl.toggleInfoPage(element(activity).getInfoPage())
            ctrl.superPagesController.pageNow.endAnimator()
            val inspector = ctrl.superPagesController.pageNow
            assertEquals((320*density).toInt().coerceAtMost(activity.findViewById<View>(R.id.super_pages_box).width), inspector.layoutParams.width)
            assertNotNull(inspector.findViewById<View>(R.id.crown_inspector_preview_view))
        }
    }

    @Test fun quickBarAvoidsSelectedBottomKeyAndAdvancesAfterBinding() = withEditor { scenario, _, _ ->
        scenario.onActivity { activity ->
            val key = element(activity)
            val ctrl = controller(key)
            val canvas = activity.findViewById<View>(R.id.layer_2_element)
            key.setElementCentralX(canvas.width / 2)
            key.setElementCentralY(canvas.height - key.height / 2)
            ctrl.setSelectedElement(key)
            ctrl.toggleTapToBindMode()
        }
        instrumentation.waitForIdleSync()
        scenario.onActivity { activity ->
            val key = element(activity)
            val ctrl = controller(key)
            val exit = views(activity.window.decorView).filterIsInstance<TextView>().single {
                it.isShown && it.text == activity.getString(R.string.crown_quick_bind_exit)
            }
            val bar = exit.parent.parent as ViewGroup
            val barRect = Rect()
            val keyRect = Rect()
            assertTrue(bar.getGlobalVisibleRect(barRect))
            assertTrue(key.getGlobalVisibleRect(keyRect))
            assertFalse("Quick bar $barRect covers key $keyRect", Rect.intersects(barRect, keyRect))
            val row = bar.getChildAt(1) as ViewGroup
            assertTrue(row.childCount in 1..8)
            row.children.filterIsInstance<TextView>().first { it.text == "D" }.performClick()
            assertEquals("k32", key.getPrimaryKeyValue())
            assertEquals(2L, ctrl.getSelectedElement()?.elementId)
            exit.performClick()
            assertFalse(ctrl.isTapToBindMode())
        }
    }

    @Test fun pressedPreviewChangesPixelsWithoutInputOrPersistence() = withEditor { scenario, db, profile ->
        val before = db.exportConfig(profile)
        scenario.onActivity { activity ->
            val key = element(activity)
            fun render(progress: Float): IntArray {
                val bitmap = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.scale(180f / key.width, 180f / key.height)
                key.drawInspectorPreview(canvas, progress)
                return IntArray(180*180).also { bitmap.getPixels(it, 0, 180, 0, 0, 180, 180); bitmap.recycle() }
            }
            val idle = render(0f)
            val pressed = render(1f)
            assertFalse("Pressed state visibly changes", idle.contentEquals(pressed))
            assertTrue("Restoring progress restores same pixels", idle.contentEquals(render(0f)))
            assertFalse("Live key never pressed", key.isPressed)
        }
        assertEquals("Preview never saves", before, db.exportConfig(profile))
    }

    @Test fun historicalExtrasDoNotHideOrLockOrdinaryKeysInTheRealEditor() = withEditor { scenario, db, profile ->
        val before = db.exportConfig(profile)
        assertHistoricalExtrasUnchanged(db, profile)
        scenario.onActivity { activity ->
            val ctrl = controller(element(activity))
            assertEquals(ElementController.Mode.Edit, ctrl.getMode())
            assertBothKeysVisible(activity)
            ctrl.changeMode(ElementController.Mode.Normal)
            assertBothKeysVisible(activity)
            ctrl.changeMode(ElementController.Mode.Edit)
            ctrl.enterPlaytest()
            try {
                assertTrue(ctrl.isPlaytestMode())
                assertBothKeysVisible(activity)
            } finally { ctrl.exitPlaytest() }
            assertBothKeysVisible(activity)
            assertHistoricalExtrasUnchanged(db, profile)
            assertEquals("Loading and changing modes never saves the profile", before, db.exportConfig(profile))

            // Exercise the real touch-edit path, including the old locked key. A direct
            // setter would bypass a leftover lock guard and could give a false pass.
            ctrl.setDragEditEnabled(false)
            for (key in elements(activity)) {
                ctrl.setSelectedElement(key)
                assertSame(key, ctrl.getSelectedElement())
                val startX = key.getElementCentralX()
                val startY = key.getElementCentralY()
                val downTime = SystemClock.uptimeMillis()
                val x = key.width / 2f
                val y = key.height / 2f
                val delta = 48f * activity.resources.displayMetrics.density
                fun touch(action: Int, offset: Float, elapsed: Long) {
                    val event = MotionEvent.obtain(downTime, downTime + elapsed, action, x + offset, y, 0)
                    try { assertTrue(key.onTouchEvent(event)) } finally { event.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN, 0f, 0L)
                touch(MotionEvent.ACTION_MOVE, delta, 16L)
                assertTrue("Key ${key.elementId} can be moved despite historical lock extras",
                    startX != key.getElementCentralX() || startY != key.getElementCentralY())
                touch(MotionEvent.ACTION_UP, delta, 32L)
                assertEquals(key.getElementCentralX().toLong(),
                    (db.queryElementAttribute(profile, key.elementId!!, Element.COLUMN_INT_ELEMENT_CENTRAL_X) as Number).toLong())
            }
            val savedExtras = JSONObject(db.queryElementAttribute(profile, 2L, Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as String)
            assertEquals("vehicle", savedExtras.getString("crownActionSetId"))
            assertTrue(savedExtras.getBoolean("crownOutlineHidden"))
            assertTrue(savedExtras.getBoolean("crownOutlineLocked"))
        }
    }

    @Test fun inspectorTabsKeepBindingsAndReturnToTheSamePageAfterPicking() = withEditor { scenario, db, profile ->
        scenario.onActivity { activity ->
            val key = element(activity)
            val ctrl = controller(key)
            ctrl.setSelectedElement(key)
            ctrl.toggleInfoPage(key.getInfoPage())
            val page = ctrl.superPagesController.pageNow
            page.endAnimator()
            val value = page.findViewById<TextView>(R.id.page_digital_common_button_value)
            val advanced = page.findViewWithTag<View>("crown_inspector_tabs_advanced_content")
            assertTrue(value.isShown)
            assertFalse(advanced.isShown)
            page.findViewWithTag<View>("crown_inspector_tabs_tab_advanced").performClick()
            assertTrue(advanced.isShown)
            assertFalse(value.isShown)
            assertTrue(page.findViewById<View>(R.id.crown_inspector_preview_view).isShown)
            page.findViewWithTag<View>("crown_inspector_tabs_tab_normal").performClick()
            value.performClick()
            assertTrue(CrownUnifiedActionPicker.isShowing())
            val host = activity.findViewById<FrameLayout>(R.id.advance_setting_view)
            val modal = host.getChildAt(host.childCount - 1)
            modal.findViewWithTag<View>("k32").performClick()
            assertFalse(CrownUnifiedActionPicker.isShowing())
            assertSame(page, ctrl.superPagesController.pageNow)
            assertEquals("k32", db.queryElementAttribute(profile, 1L, Element.COLUMN_STRING_ELEMENT_VALUE))
            assertEquals("k29", db.queryElementAttribute(profile, 2L, Element.COLUMN_STRING_ELEMENT_VALUE))
        }
    }

    @Test fun modalHasFiveTabsAndBindsOrdinaryActionsImmediately() = withEditor { scenario, _, _ ->
        scenario.onActivity { activity ->
            val host = activity.findViewById<FrameLayout>(R.id.advance_setting_view)
            var selectedTag: String? = null
            CrownUnifiedActionPicker.show(host, onSelected = { tag, _ -> selectedTag = tag })
            try {
                val modal = host.getChildAt(host.childCount - 1)
                fun labelViews() = views(modal).filterIsInstance<TextView>()
                val keyboardTab = labelViews().first { it.text == activity.getString(R.string.crown_picker_tab_keyboard) }
                val tabs = (keyboardTab.parent as ViewGroup).children.filterIsInstance<TextView>().toList()
                assertEquals(listOf(
                    R.string.crown_picker_tab_keyboard, R.string.crown_picker_tab_gamepad,
                    R.string.crown_picker_tab_macro, R.string.crown_picker_tab_mouse, R.string.crown_picker_tab_system
                ).map { activity.getString(it) }, tabs.map { it.text.toString() })
                assertNoRetiredLayerEntry(modal)
                assertFalse(labelViews().any { it.hint == activity.getString(R.string.crown_picker_search_hint) })
                assertFalse(labelViews().any { it.text == activity.getString(R.string.crown_picker_tap_bind) })
                assertTrue("Keyboard bindings remain available", labelViews().any { it.tag == "k51" })
                assertFalse(labelViews().any { it.tag == "m1" || it.text == activity.getString(R.string.crown_picker_bind) })
                tabs[3].performClick()
                assertTrue(labelViews().any { it.tag == "m1" })
                labelViews().first { it.text == activity.getString(R.string.crown_picker_tab_gamepad) }.performClick()
                assertTrue("Gamepad bindings remain available", labelViews().any { it.tag == "g4096" })
                labelViews().first { it.text == activity.getString(R.string.crown_picker_tab_system) }.performClick()
                assertTrue("Original function list", labelViews().any { it.tag == "MMS" })
                assertTrue("Full configuration switch remains available", labelViews().any { it.tag == "DCS" })
                labelViews().first { it.text == activity.getString(R.string.crown_picker_tab_macro) }.performClick()
                assertFalse("Function list does not leak into macro page", labelViews().any { it.tag == "MMS" })
                assertNoRetiredLayerEntry(modal)
                labelViews().first { it.text == activity.getString(R.string.crown_picker_tab_system) }.performClick()
                labelViews().first { it.tag == "MMS" }.performClick()
                assertFalse(CrownUnifiedActionPicker.isShowing())
                assertEquals("System action can still be bound", "MMS", selectedTag)
            } finally { CrownUnifiedActionPicker.dismiss() }
        }
    }

    @Test fun macroPickerCanCreateAndReopenAHoldWithNoReleaseStep() = withEditor { scenario, _, _ ->
        scenario.onActivity { activity ->
            val host = activity.findViewById<FrameLayout>(R.id.advance_setting_view)
            var saved: String? = null
            fun open(tag: String?): View {
                CrownUnifiedActionPicker.show(host, initialTag = tag, onSelected = { value, _ -> saved = value })
                val modal = host.getChildAt(host.childCount - 1)
                findTextView(modal, activity.getString(R.string.crown_picker_tab_macro)).performClick()
                return modal
            }
            try {
                val modal = open(null)
                val mode = findTextView(modal, activity.getString(R.string.crown_picker_macro_mode_once))
                mode.performClick()
                assertEquals(activity.getString(R.string.crown_picker_macro_mode_loop), mode.text.toString())
                mode.performClick()
                assertEquals(activity.getString(R.string.crown_hold_macro_mode), mode.text.toString())
                val save = findTextView(modal, activity.getString(R.string.crown_picker_bind))
                assertFalse(save.isEnabled)
                findTextView(modal, activity.getString(R.string.crown_picker_macro_press)).performClick()
                views(modal).first { it.tag == "k51" }.performClick()
                assertTrue(save.isEnabled)
                save.performClick()
                assertFalse(CrownUnifiedActionPicker.isShowing())
                val parsed = CrownBindingActions.parseMacro(requireNotNull(saved))
                assertTrue(parsed.isValid && parsed.hold && !parsed.repeat)
                assertEquals(listOf(CrownBindingActions.Step.Input("k51", true)), parsed.steps)
                val reopened = open(saved)
                assertTrue(findTextView(reopened, activity.getString(R.string.crown_hold_macro_mode)).isSelected)
                assertTrue(findTextView(reopened, activity.getString(R.string.crown_picker_bind)).isEnabled)
            } finally { CrownUnifiedActionPicker.dismiss() }
        }
    }

    @Test fun backgroundingEditorReleasesPlaytestWithoutLosingTheBinding() = withEditor { scenario, db, profile ->
        scenario.onActivity { activity ->
            val button = element(activity)
            controller(button).enterPlaytest()
            val time = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, button.width / 2f, button.height / 2f, 0)
            try { assertTrue(button.onTouchEvent(down)) } finally { down.recycle() }
            assertTrue(button.isPressed)
        }
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        scenario.onActivity { activity ->
            val button = element(activity)
            assertTrue(controller(button).isPlaytestMode())
            assertFalse(button.isPressed)
            assertEquals("k51", db.queryElementAttribute(profile, 1L, Element.COLUMN_STRING_ELEMENT_VALUE))
            controller(button).exitPlaytest()
        }
    }

    @Test fun retiredLayerBindingsAreNoOpsDuringPlaytestAndLateRelease() = withEditor { scenario, db, profile ->
        val before = db.exportConfig(profile)
        scenario.onActivity { activity ->
            val ctrl = controller(element(activity))
            assertBothKeysVisible(activity)
            val geometry = elements(activity).map { listOf(it.elementId, it.getElementCentralX(), it.getElementCentralY(), it.getElementWidth(), it.getElementHeight()) }
            val lateReleases = mutableListOf<() -> Unit>()
            ctrl.enterPlaytest()
            try {
                assertTrue(ctrl.isPlaytestMode())
                for (tag in listOf("CLYR:vehicle", "CHLD:vehicle", "CLYR:missing", "CHLD:missing")) {
                    val handler = ctrl.getSendEventHandler(tag)
                    assertNotNull("Retired tag has a safe empty handler: $tag", handler)
                    handler!!.sendEvent(true)
                    lateReleases += { handler.sendEvent(false) }
                    assertBothKeysVisible(activity)
                    handler.sendEvent(32767, -32767)
                    handler.sendEvent(false)
                    handler.sendEvent(true)
                    ctrl.cancelActiveInput()
                    handler.sendEvent(false)
                    assertBothKeysVisible(activity)
                    assertTrue("Retired binding never presses a live key", elements(activity).none { it.isPressed })
                }
            } finally { ctrl.exitPlaytest() }
            lateReleases.forEach { it() }
            assertEquals(ElementController.Mode.Edit, ctrl.getMode())
            assertBothKeysVisible(activity)
            assertEquals("Empty bindings do not move or resize controls", geometry,
                elements(activity).map { listOf(it.elementId, it.getElementCentralX(), it.getElementCentralY(), it.getElementWidth(), it.getElementHeight()) })
        }
        assertHistoricalExtrasUnchanged(db, profile)
        assertEquals("Retired bindings and playtest never save the profile", before, db.exportConfig(profile))
    }

    @Suppress("DEPRECATION")
    @Test fun multiSelectPopupsSwitchApplyAndReopen() = withEditor { scenario, db, profile ->
        val context = instrumentation.targetContext
        val preferences = android.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val themeKey = "crown_material_theme_v2"
        val savedThemeId = preferences.getString(themeKey, null)
        val originalTheme = CrownMaterialTheme.current(context)
        val targetTheme = CrownMaterialTheme.values().first { it != originalTheme }
        try {
            scenario.onActivity { activity ->
                val first = elements(activity).first { it.elementId == 1L }
                tapElement(first)
                assertSame(first, controller(first).getSelectedElement())
            }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_toolbar_theme)))
            }
            scenario.onActivity { activity ->
                assertOnlyPopupVisible(activity, R.string.crown_theme_section)
                val header = findTextView(activity.window.decorView, activity.getString(R.string.crown_theme_section))
                val option = findTextView(overlayChildOf(activity, header), activity.getString(targetTheme.labelRes))
                assertShownWithRect(option, "Theme option")
                click(option)
            }
            scenario.onActivity { activity ->
                elements(activity).forEach { key ->
                    val id = key.elementId!!
                    assertEquals(targetTheme.id, key.crownMaterialPresetId())
                    assertEquals(targetTheme.defaultNormalColor, key.getCrownStyle()?.normalColor)
                    assertEquals(targetTheme.defaultNormalColor,
                        (db.queryElementAttribute(profile, id, Element.COLUMN_INT_ELEMENT_NORMAL_COLOR) as Number).toInt())
                    val extras = JSONObject(db.queryElementAttribute(profile, id, Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as String)
                    assertEquals(targetTheme.id, extras.optString(Element.CROWN_EXTRA_MATERIAL_PRESET))
                }
                assertOnlyPopupVisible(activity, R.string.crown_theme_section)
            }
            scenario.onActivity { activity ->
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_toolbar_theme)))
                assertOnlyPopupVisible(activity, null)
            }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_toolbar_theme)))
            }
            scenario.onActivity { activity -> assertOnlyPopupVisible(activity, R.string.crown_theme_section) }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_toolbar_multiselect)))
            }
            scenario.onActivity { activity ->
                val ctrl = controller(elements(activity).first())
                assertTrue(ctrl.isMultiSelectMode())
                assertEquals(1, ctrl.getMultiSelectionCount())
                assertOnlyPopupVisible(activity, null)
                tapElement(elements(activity).first { it.elementId == 2L })
                val keys = elements(activity)
                assertEquals(2, ctrl.getMultiSelectionCount())
                assertTrue(ctrl.isInMultiSelection(keys.first { it.elementId == 1L }))
                assertTrue(ctrl.isInMultiSelection(keys.first { it.elementId == 2L }))
                assertTrue(findTextView(activity.window.decorView, activity.getString(R.string.crown_multi_count, 2)).isShown)
            }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_popup_align) + " ▴"))
            }
            scenario.onActivity { activity -> assertOnlyPopupVisible(activity, R.string.crown_multi_align_left) }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_toolbar_theme)))
            }
            scenario.onActivity { activity -> assertOnlyPopupVisible(activity, R.string.crown_theme_section) }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_popup_align) + " ▴"))
            }
            scenario.onActivity { activity ->
                assertOnlyPopupVisible(activity, R.string.crown_multi_align_left)
                val keys = elements(activity)
                val beforeLefts = keys.associate { it.elementId!! to it.getElementCentralX() - it.getElementWidth() / 2 }
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_multi_align_left)))
                assertOnlyPopupVisible(activity, null)
                val targetLeft = beforeLefts.values.min()
                keys.forEach { key ->
                    val left = key.getElementCentralX() - key.getElementWidth() / 2
                    assertEquals("Aligned left edge", targetLeft, left)
                    val id = key.elementId!!
                    val dbX = (db.queryElementAttribute(profile, id, Element.COLUMN_INT_ELEMENT_CENTRAL_X) as Number).toInt()
                    val dbW = (db.queryElementAttribute(profile, id, Element.COLUMN_INT_ELEMENT_WIDTH) as Number).toInt()
                    assertEquals(left, dbX - dbW / 2)
                }
                assertTrue("Align moved at least one key", keys.any {
                    beforeLefts.getValue(it.elementId!!) != it.getElementCentralX() - it.getElementWidth() / 2
                })
            }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_popup_align) + " ▴"))
            }
            scenario.onActivity { activity -> assertOnlyPopupVisible(activity, R.string.crown_multi_align_left) }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_popup_size) + " ▴"))
            }
            scenario.onActivity { activity ->
                assertOnlyPopupVisible(activity, R.string.crown_multi_same_size)
                val keys = elements(activity)
                val before = keys.associate { it.elementId!! to Pair(it.getElementWidth(), it.getElementHeight()) }
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_multi_scale_up)))
                assertOnlyPopupVisible(activity, null)
                keys.forEach { key ->
                    val (width, height) = before.getValue(key.elementId!!)
                    val expectedWidth = (width * 1.10f).roundToInt()
                    val expectedHeight = (height * 1.10f).roundToInt()
                    assertTrue("Scale changed width", key.getElementWidth() > width)
                    assertEquals(expectedWidth, key.getElementWidth())
                    assertEquals(expectedHeight, key.getElementHeight())
                    val id = key.elementId!!
                    assertEquals(expectedWidth,
                        (db.queryElementAttribute(profile, id, Element.COLUMN_INT_ELEMENT_WIDTH) as Number).toInt())
                    assertEquals(expectedHeight,
                        (db.queryElementAttribute(profile, id, Element.COLUMN_INT_ELEMENT_HEIGHT) as Number).toInt())
                }
            }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_popup_size) + " ▴"))
            }
            scenario.onActivity { activity -> assertOnlyPopupVisible(activity, R.string.crown_multi_same_size) }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_popup_appearance) + " ▴"))
            }
            scenario.onActivity { activity ->
                assertOnlyPopupVisible(activity, R.string.crown_multi_sync_style)
                val appearance = overlayChildOf(activity,
                    findTextView(activity.window.decorView, activity.getString(R.string.crown_multi_sync_style)))
                val iconMode = findTextView(appearance, activity.getString(R.string.crown_content_mode_icon))
                assertShownWithRect(iconMode, "Icon content mode")
                click(iconMode)
                assertOnlyPopupVisible(activity, R.string.crown_multi_sync_style)
                elements(activity).forEach { key ->
                    assertEquals(Element.CROWN_CONTENT_MODE_ICON, key.crownContentMode())
                    assertNotNull(key.crownIconId())
                    val extras = JSONObject(db.queryElementAttribute(profile, key.elementId!!,
                        Element.COLUMN_STRING_EXTRA_ATTRIBUTES) as String)
                    assertEquals(Element.CROWN_CONTENT_MODE_ICON, extras.optInt(Element.CROWN_EXTRA_CONTENT_MODE, -1))
                    assertFalse(extras.optString(Element.CROWN_EXTRA_ICON).isEmpty())
                }
            }
            scenario.onActivity { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_popup_appearance) + " ▴"))
                assertOnlyPopupVisible(activity, null)
            }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_popup_appearance) + " ▴"))
            }
            scenario.onActivity { activity -> assertOnlyPopupVisible(activity, R.string.crown_multi_sync_style) }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_fill_short) + " ▴"))
            }
            scenario.onActivity { activity ->
                assertOnlyPopupVisible(activity, R.string.crown_fill_qwer)
                val before = elements(activity).associate { it.elementId!! to it.getPrimaryKeyValue() }
                click(findTextView(activity.window.decorView, activity.getString(R.string.crown_fill_qwer)))
                assertOnlyPopupVisible(activity, null)
                val keys = elements(activity)
                val values = keys.associate { it.elementId!! to it.getPrimaryKeyValue() }
                assertEquals(setOf("k45", "k51"), values.values.toSet())
                assertTrue("Quick fill changed the bound keys", before.values.toSet() != values.values.toSet())
                keys.forEach { key ->
                    assertEquals(key.getPrimaryKeyValue(),
                        db.queryElementAttribute(profile, key.elementId!!, Element.COLUMN_STRING_ELEMENT_VALUE))
                }
            }
            clickAfterLayout(scenario) { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_fill_short) + " ▴"))
            }
            scenario.onActivity { activity -> assertOnlyPopupVisible(activity, R.string.crown_fill_qwer) }
            scenario.onActivity { activity ->
                click(findTextView(activity.window.decorView,
                    activity.getString(R.string.crown_multi_fill_short) + " ▴"))
                assertOnlyPopupVisible(activity, null)
            }
        } finally {
            // SharedPreferences removes the key when its original value was absent.
            preferences.edit().putString(themeKey, savedThemeId).apply()
        }
    }
}
