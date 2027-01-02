package com.limelight.binding.input.advance_setting

import android.preference.PreferenceManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.CompoundButton
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.KeyboardTestScenario
import com.limelight.R
import com.limelight.binding.input.advance_setting.config.PageConfigController
import com.limelight.binding.input.advance_setting.element.AnalogStick
import com.limelight.binding.input.advance_setting.element.DigitalMovableButton
import com.limelight.binding.input.advance_setting.element.ElementController
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrownPointerSettingsTest {
    @Test fun syncTransfersOverridesIndependentlyOfSelectionAndCleansUpDeletedProfiles() {
        val context = InstrumentationRegistry.getInstrumentation().context
        val prefs = context.getSharedPreferences("crown_pointer_replacement_test", 0)
        try {
            prefs.edit {
                clear()
                putLong("current_config_id", 1L)
                putString("crown_pointer_mode_1", "OFF")
                putString("crown_pointer_mode_2", "ON")
                putString("crown_pointer_mode_5", "ON")
                putString("crown_pointer_mode_11", "ON")
                putString("crown_pointer_mode_14", "OFF")
                putString("crown_pointer_mode_15", "OFF")
            }
            PageConfigController.replaceLocalProfile(prefs, 2L, 12L)
            assertEquals(1L, prefs.getLong("current_config_id", -1L))
            assertEquals("ON", prefs.getString("crown_pointer_mode_12", null))
            assertFalse(prefs.contains("crown_pointer_mode_2"))
            PageConfigController.replaceLocalProfile(prefs, 1L, 11L)
            assertEquals(11L, prefs.getLong("current_config_id", -1L))
            assertEquals("ON", prefs.getString("crown_pointer_mode_11", null))
            assertFalse(prefs.contains("crown_pointer_mode_1"))
            PageConfigController.replaceLocalProfile(prefs, 5L, 15L)
            assertEquals("OFF", prefs.getString("crown_pointer_mode_15", null))
            assertFalse(prefs.contains("crown_pointer_mode_5"))
            assertEquals(11L, prefs.getLong("current_config_id", -1L))
            PageConfigController.replaceLocalProfile(prefs, 3L, 13L)
            assertFalse(prefs.contains("crown_pointer_mode_13"))
            PageConfigController.replaceLocalProfile(prefs, 4L, 14L)
            assertEquals("OFF", prefs.getString("crown_pointer_mode_14", null))
            PageConfigController.replaceLocalProfile(prefs, 11L, null)
            assertEquals(0L, prefs.getLong("current_config_id", -1L))
            assertFalse(prefs.contains("crown_pointer_mode_11"))
            assertEquals("ON", prefs.getString("crown_pointer_mode_12", null))
        } finally {
            prefs.edit { clear() }
        }
    }

    @Test fun handleVariantMovesOnlyFromHandle() = checkReposition(useHandle = true)

    @Test fun centerVariantMovesFromCenter() = checkReposition(useHandle = false)

    private fun checkReposition(useHandle: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        SuperConfigDatabaseHelper(instrumentation.targetContext).use { db ->
            val profile = requireNotNull(db.createGeneratedConfig("Move",
                listOf(DigitalMovableButton.mouseStickInfo(120, useHandle = useHandle))))
            try {
                KeyboardTestScenario.launch().use { scenario ->
                    scenario.onActivity { game ->
                        game.isCrownFeatureEnabled = true
                        assertTrue(game.controllerManager!!.pageConfigController!!.switchToSessionConfig(profile))
                    }
                    instrumentation.waitForIdleSync()
                    val stored = db.snapshotElements(profile)
                    var downTime = 0L
                    var startX = 0f
                    var startY = 0f
                    var touchHandle = false
                    fun send(action: Int, dx: Float) {
                        scenario.onActivity { game ->
                            val layer = game.findViewById<View>(R.id.layer_2_element)
                            val stick = game.controllerManager!!.elementController!!.elements.single()
                            val now = SystemClock.uptimeMillis()
                            if (action == MotionEvent.ACTION_DOWN) {
                                downTime = now
                                startX = stick.x + stick.width / 2f
                                startY = stick.y + stick.height / 2f
                            }
                            val offset = if (touchHandle) minOf(stick.width, stick.height) * 0.38f else 0f
                            val event = MotionEvent.obtain(downTime, now, action, startX + offset + dx, startY - offset, 0)
                            try {
                                assertTrue(layer.dispatchTouchEvent(event))
                            } finally {
                                event.recycle()
                            }
                            if (action == MotionEvent.ACTION_DOWN) assertTrue(stick.isPressed)
                        }
                    }
                    fun holdAndDrag(dx: Float) {
                        send(MotionEvent.ACTION_DOWN, 0f)
                        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
                        send(MotionEvent.ACTION_MOVE, dx)
                        scenario.onActivity { game ->
                            val stick = game.controllerManager!!.elementController!!.elements.single()
                            assertEquals(startX + dx, stick.x + stick.width / 2f, 1f)
                        }
                    }
                    if (useHandle) {
                        send(MotionEvent.ACTION_DOWN, 0f)
                        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
                        send(MotionEvent.ACTION_MOVE, 40f)
                        send(MotionEvent.ACTION_UP, 40f)
                        scenario.onActivity { game ->
                            assertEquals(0f, game.controllerManager!!.elementController!!.elements.single().translationX, 0f)
                        }
                        touchHandle = true
                    }
                    holdAndDrag(100f)
                    send(MotionEvent.ACTION_UP, 100f)
                    holdAndDrag(-50f)
                    send(MotionEvent.ACTION_CANCEL, -50f)
                    scenario.onActivity { game ->
                        val elements = game.controllerManager!!.elementController!!
                        val stick = elements.elements.single()
                        assertFalse(stick.isPressed)
                        assertEquals(100f, stick.translationX, 1f)
                        elements.changeMode(ElementController.Mode.Edit)
                        assertEquals(0f, stick.translationX, 0f)
                    }
                    assertEquals(stored, db.snapshotElements(profile))
                }
            } finally {
                db.deleteConfig(profile)
            }
        }
    }

    @Test fun desktopBundleAddsIndependentMouseControlsAndUndoPreservesGameStick() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SuperConfigDatabaseHelper(context).use { db ->
            val id = requireNotNull(db.createGeneratedConfig("Desktop", listOf(AnalogStick.getInitialInfo())))
            try {
                KeyboardTestScenario.launch().use { scenario ->
                    scenario.onActivity { game ->
                        game.isCrownFeatureEnabled = true
                        val manager = requireNotNull(game.controllerManager)
                        assertTrue(manager.pageConfigController!!.switchToSessionConfig(id))
                        val elements = requireNotNull(manager.elementController)
                        elements.changeMode(ElementController.Mode.Edit)
                        val pages = requireNotNull(manager.superPagesController)
                        if (pages.pageNow !== pages.pageNull) pages.openNewPage(pages.pageNull)
                        elements.toggleAddDrawer()
                        pages.pageNow.endAnimator()
                        val drawer = pages.pageNow
                        val centerButton = drawer.findViewById<View>(R.id.page_edit_add_mouse_stick_center)
                        assertTrue(centerButton.isClickable)
                        assertTrue(drawer.findViewById<View>(R.id.page_edit_add_mouse_stick).isClickable)
                        assertTrue(drawer.findViewById<View>(R.id.page_edit_add_mouse_pad).isClickable)
                        centerButton.performClick()
                        fun checkCenterStick() {
                            val stick = elements.elements.filterIsInstance<DigitalMovableButton>().single()
                            assertEquals(game.getString(R.string.crown_mouse_stick_center), stick.getCrownInspectorTitle())
                            assertFalse(stick.supportsPrimaryKeyBinding())
                        }
                        checkCenterStick()
                        elements.undo()
                        assertTrue(elements.elements.single() is AnalogStick)
                        elements.redo()
                        checkCenterStick()
                        elements.undo()
                        elements.toggleAddDrawer()
                        pages.pageNow.endAnimator()
                        drawer.findViewById<View>(R.id.page_edit_bundle_desktop).performClick()
                        fun checkControls() {
                            assertEquals(1, elements.elements.filterIsInstance<AnalogStick>().size)
                            val mouse = elements.elements.filterIsInstance<DigitalMovableButton>()
                            assertEquals(2, mouse.size)
                            assertEquals(setOf(game.getString(R.string.crown_mouse_stick),
                                game.getString(R.string.crown_mouse_pad)), mouse.map { it.getCrownInspectorTitle() }.toSet())
                            assertTrue(mouse.all { !it.supportsPrimaryKeyBinding() && it.getPrimaryKeyValue() == "m1" })
                        }
                        checkControls()
                        elements.undo()
                        assertTrue(elements.elements.single() is AnalogStick)
                        elements.redo()
                        checkControls()
                        elements.changeMode(ElementController.Mode.Normal)
                        assertEquals(View.VISIBLE, game.findViewById<View>(R.id.crown_pointer).visibility)
                    }
                }
            } finally {
                db.deleteConfig(id)
            }
        }
    }

    @Test fun pointerFollowsDedicatedControlsAndRespectsProfileOverride() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SuperConfigDatabaseHelper(context).use { db ->
            val first = requireNotNull(db.createGeneratedConfig("Pointer1",
                listOf(DigitalMovableButton.mouseStickInfo(190), AnalogStick.getInitialInfo())))
            val second = requireNotNull(db.createGeneratedConfig("Pointer2",
                listOf(AnalogStick.getInitialInfo())))
            try {
                KeyboardTestScenario.launch().use { scenario ->
                    scenario.onActivity { game ->
                        game.isCrownFeatureEnabled = true
                        val manager = requireNotNull(game.controllerManager)
                        val profiles = requireNotNull(manager.pageConfigController)
                        val pointer = game.findViewById<View>(R.id.crown_pointer)
                        assertTrue(profiles.switchToSessionConfig(first))
                        profiles.open()
                        val panel = requireNotNull(manager.superPagesController).pageNow
                        panel.endAnimator()
                        panel.findViewById<View>(R.id.crown_config_segment_touch).performClick()
                        val toggle = panel.findViewById<CompoundButton>(R.id.crown_pointer_enabled)
                        val stick = manager.elementController!!.elements.filterIsInstance<DigitalMovableButton>().single()
                        assertFalse(stick.supportsPrimaryKeyBinding())
                        assertEquals("m1", stick.getPrimaryKeyValue())
                        assertEquals(game.getString(R.string.crown_mouse_stick), stick.getCrownInspectorTitle())
                        assertTrue(toggle.isChecked)
                        assertEquals(View.VISIBLE, pointer.visibility)
                        assertFalse(pointer.isClickable || pointer.isFocusable)
                        assertTrue(profiles.switchToSessionConfig(second))
                        assertFalse(toggle.isChecked)
                        assertEquals(View.GONE, pointer.visibility)
                        assertTrue(profiles.switchToSessionConfig(first))
                        assertTrue(toggle.isChecked)
                        val elements = requireNotNull(manager.elementController)
                        elements.changeMode(ElementController.Mode.Edit)
                        assertEquals(View.GONE, pointer.visibility)
                        elements.changeMode(ElementController.Mode.Normal)
                        assertEquals(View.VISIBLE, pointer.visibility)
                        toggle.performClick()
                        manager.refreshLayout()
                        assertFalse(toggle.isChecked)
                        assertEquals(View.GONE, pointer.visibility)
                    }
                }
            } finally {
                PreferenceManager.getDefaultSharedPreferences(context).edit {
                    remove("crown_pointer_mode_$first")
                    remove("crown_pointer_mode_$second")
                }
                db.deleteConfig(first)
                db.deleteConfig(second)
            }
        }
    }
}
