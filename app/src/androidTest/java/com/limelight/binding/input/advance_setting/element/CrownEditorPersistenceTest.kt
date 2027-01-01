package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.SeekBar
import androidx.activity.ComponentActivity
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isNotChecked
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.Game
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class CrownEditorPersistenceTest {
    @get:Rule val activity = ActivityScenarioRule(ComponentActivity::class.java)

    @Suppress("DEPRECATION")
    private fun createManager(host: ComponentActivity): ControllerManager {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(host, Game::class.java)
        val game = instrumentation.newActivity(Game::class.java, host, host.window.decorView.windowToken,
            host.application, intent, host.packageManager.getActivityInfo(intent.component!!, 0),
            "Crown test", null, null, null) as Game
        game.setTheme(host.resources.getIdentifier("StreamTheme", "style", host.packageName))
        fun id(name: String) = host.resources.getIdentifier(name, "id", host.packageName)
        val root = FrameLayout(game).apply {
            this.id = id("advance_setting_view")
            addView(FrameLayout(game).apply { this.id = id("layer_2_element") })
            addView(FrameLayout(game).apply { this.id = id("super_pages_box") })
        }
        host.setContentView(root)
        return ControllerManager(root, game)
    }

    @Test fun togglingNestedGroupsOnSmallerCanvasPreservesStoredLayoutAcrossReloads() {
        activity.scenario.onActivity { host ->
            val manager = createManager(host)
            val db = requireNotNull(manager.superConfigDatabaseHelper)
            val controller = requireNotNull(manager.elementController)
            val profile = -System.currentTimeMillis()
            try {
                db.insertConfig(ContentValues().apply { put("config_id", profile); put("config_name", "按键组回归") })
                for (id in 1L..2L) {
                    db.insertElement(GroupButton.getInitialInfo().apply {
                        put("config_id", profile)
                        put("element_id", id)
                        put("element_value", if (id == 1L) "-1,2" else "-1")
                        put("element_width", 120)
                        put("element_height", 90)
                        put("element_central_x", 200)
                        put("element_central_y", 150)
                        put("extra_attributes", """{"refW":400,"refH":300,"anchorX":0.5,"anchorY":0.5,"relW":0.4,"relH":0.3,"userHasManuallySet":${id == 2L},"materialPreset":"stealth_outline"}""")
                    })
                }
                repeat(4) { index ->
                    controller.loadAllElement(profile)
                    val groups = controller.elements.filterIsInstance<GroupButton>()
                    assertEquals(2, groups.size)
                    for (group in groups) {
                        group.applyStoredCrownAnchor(400, 300)
                        assertEquals(120, group.getElementWidth())
                        assertEquals(90, group.getElementHeight())
                        assertEquals(200, group.getElementCentralX())
                        assertEquals(150, group.getElementCentralY())
                        group.applyStoredCrownAnchor(320, 200)
                        assertEquals(80, group.getElementWidth())
                        assertEquals(60, group.getElementHeight())
                    }
                    groups.single { it.elementId == 1L }.triggerAction()
                    for (id in 1L..2L) {
                        val row = db.queryAllElementAttributes(profile, id)
                        assertEquals(120L, row["element_width"])
                        assertEquals(90L, row["element_height"])
                        assertEquals(200L, row["element_central_x"])
                        assertEquals(150L, row["element_central_y"])
                        val visibility = if (index % 2 == 0) View.INVISIBLE else View.VISIBLE
                        assertEquals(visibility.toLong(), row["element_sense"])
                        val extras = JSONObject(row["extra_attributes"] as String)
                        assertEquals(id == 1L, extras.getBoolean("userHasManuallySet"))
                        assertEquals("stealth_outline", extras.getString("materialPreset"))
                        assertEquals(400, extras.getInt("refW"))
                        assertEquals(0.4, extras.getDouble("relW"), 0.00001)
                    }
                }
            } finally {
                db.deleteConfig(profile)
                db.close()
            }
        }
    }

    @Test fun normalDragRollsBackOnCancelAndOnlyCommitsPositionsOnRelease() {
        val profile = -System.currentTimeMillis()
        lateinit var controller: ElementController
        lateinit var db: SuperConfigDatabaseHelper
        lateinit var parent: GroupButton
        fun touch(action: Int, x: Float) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, x, 20f, 0)
            try { parent.onTouchEvent(event) } finally { event.recycle() }
        }
        activity.scenario.onActivity { host ->
            val manager = createManager(host)
            controller = requireNotNull(manager.elementController)
            db = requireNotNull(manager.superConfigDatabaseHelper)
        }
        try {
            activity.scenario.onActivity {
                db.insertConfig(ContentValues().apply { put("config_id", profile); put("config_name", "拖动回归") })
                for (id in 1L..2L) {
                    db.insertElement(GroupButton.getInitialInfo().apply {
                        put("config_id", profile)
                        put("element_id", id)
                        put("element_value", if (id == 1L) "-1,2" else "-1")
                        put("element_width", 120)
                        put("element_height", 90)
                        put("element_central_x", 200)
                        put("element_central_y", 150)
                        put("extra_attributes", """{"refW":400,"refH":300,"anchorX":0.5,"anchorY":0.5,"relW":0.4,"relH":0.3,"movableInNormalMode":true}""")
                    })
                }
                controller.loadAllElement(profile)
                parent = controller.elements.single { it.elementId == 1L } as GroupButton
                (parent.parent as FrameLayout).layoutParams = FrameLayout.LayoutParams(320, 200)
            }
            for (end in listOf(MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP)) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                activity.scenario.onActivity {
                    assertEquals(160, parent.getElementCentralX())
                    touch(MotionEvent.ACTION_DOWN, 20f)
                }
                SystemClock.sleep(350)
                activity.scenario.onActivity {
                    touch(MotionEvent.ACTION_MOVE, 40f)
                    controller.elements.forEach { assertEquals(180, it.getElementCentralX()) }
                    touch(end, 40f)
                    val committed = end == MotionEvent.ACTION_UP
                    for (element in controller.elements) {
                        assertEquals(if (committed) 180 else 160, element.getElementCentralX())
                        val row = db.queryAllElementAttributes(profile, element.elementId!!)
                        assertEquals(if (committed) 230L else 200L, row["element_central_x"])
                        assertEquals(150L, row["element_central_y"])
                        assertEquals(120L, row["element_width"])
                        assertEquals(90L, row["element_height"])
                        assertEquals(0L, row["element_sense"])
                    }
                }
            }
            activity.scenario.onActivity {
                controller.loadAllElement(profile)
                for (element in controller.elements) {
                    element.applyStoredCrownAnchor(320, 200)
                    assertEquals(180, element.getElementCentralX())
                    assertEquals(80, element.getElementWidth())
                    element.applyStoredCrownAnchor(400, 300)
                    assertEquals(230, element.getElementCentralX())
                    assertEquals(120, element.getElementWidth())
                }
            }
        } finally {
            activity.scenario.onActivity { db.deleteConfig(profile); db.close() }
        }
    }

    @Test fun groupSwitchAndWidthSurviveClosingAndReloadingTheEditor() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val profile = -System.currentTimeMillis()
        var database: SuperConfigDatabaseHelper? = null
        lateinit var manager: ControllerManager
        lateinit var page: SuperPageLayout
        var before = 0
        try {
            activity.scenario.onActivity { host ->
                manager = createManager(host)
                database = manager.superConfigDatabaseHelper
                database!!.insertConfig(ContentValues().apply { put("config_id", profile); put("config_name", "控件回归") })
                database!!.insertElement(GroupButton.getInitialInfo().apply { put("config_id", profile); put("element_id", 1L) })
            }
            val context = instrumentation.targetContext
            fun id(name: String) = context.resources.getIdentifier(name, "id", context.packageName)
            // Page placement depends on the host viewport; wait for its first layout.
            onView(withId(id("advance_setting_view"))).check(matches(isDisplayed()))
            activity.scenario.onActivity {
                manager.elementController!!.loadAllElement(profile)
                page = (manager.elementController!!.elements.single() as GroupButton).getInfoPage()
                manager.elementController!!.toggleInfoPage(page)
                // Espresso does not wait for the editor's native entrance animator.
                page.endAnimator()
            }
            instrumentation.waitForIdleSync()
            val switchId = id("page_group_button_child_visible")
            activity.scenario.onActivity {
                val toggle = page.findViewById<CompoundButton>(switchId)
                var parent = toggle.parent
                while (parent !is ScrollView) parent = requireNotNull(parent.parent)
                val bounds = Rect()
                toggle.getDrawingRect(bounds)
                parent.offsetDescendantRectToMyCoords(toggle, bounds)
                // API 22's rectangle reveal can leave the target under the padding.
                val viewport = parent.height - parent.paddingTop - parent.paddingBottom
                parent.scrollTo(parent.scrollX, bounds.centerY() - parent.paddingTop - viewport / 2)
            }
            // Inject through the window: performClick() also toggles non-clickable switches.
            onView(withId(switchId)).perform(click()).check(matches(isNotChecked()))
            // Use window input so API 22 also leaves touch mode before requesting focus.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            instrumentation.waitForIdleSync()
            activity.scenario.onActivity { host ->
                fun id(name: String) = host.resources.getIdentifier(name, "id", host.packageName)
                assertTrue("Crown switch must accept controller focus",
                    page.findViewById<CompoundButton>(switchId).requestFocus())
                val width = page.findViewById<NumberSeekbar>(id("page_group_button_width"))
                before = width.value
                val slider = width.findViewById<SeekBar>(id("number_seekbar_seekbar"))
                assertTrue("Crown slider must accept controller focus: enabled=${slider.isEnabled}, " +
                    "focusable=${slider.isFocusable}, touchMode=${slider.isInTouchMode}, " +
                    "shown=${slider.isShown}, size=${slider.width}x${slider.height}", slider.requestFocus())
            }
            // Allow ScrollView to bring the newly focused slider into the viewport.
            onView(withId(id("page_group_button_width"))).check(matches(isDisplayed()))
            activity.scenario.onActivity {
                val width = page.findViewById<NumberSeekbar>(id("page_group_button_width"))
                val slider = width.findViewById<SeekBar>(id("number_seekbar_seekbar"))
                assertTrue(slider.isFocused)
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    slider.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_RIGHT))
                }
                val changedWidth = width.value
                assertTrue("Controller input must change the visible width", changedWidth > before)
                page.pageReturn()
                manager.elementController!!.loadAllElement(profile)
                val reopened = (manager.elementController!!.elements.single() as GroupButton).getInfoPage()
                manager.elementController!!.toggleInfoPage(reopened)
                assertFalse(reopened.findViewById<CompoundButton>(id("page_group_button_child_visible")).isChecked)
                assertEquals(changedWidth, reopened.findViewById<NumberSeekbar>(id("page_group_button_width")).value)
            }
        } finally {
            activity.scenario.onActivity { database?.deleteConfig(profile); database?.close() }
        }
    }
}
