package com.limelight.binding.input.advance_setting

import android.view.KeyEvent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.ListView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.pressImeActionButton
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isCompletelyDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withResourceName
import androidx.test.espresso.matcher.ViewMatchers.withTagValue
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.Game
import com.limelight.KeyboardTestScenario
import com.limelight.R
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.binding.input.advance_setting.element.DigitalCommonButton
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import com.limelight.binding.input.advance_setting.superpage.SuperPagesController
import com.limelight.nvstream.input.ControllerPacket
import com.limelight.services.KeyboardAccessibilityService
import org.hamcrest.Matchers.equalTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrownProfileCreationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val input = withResourceName("window_edittext")

    private fun openProfiles(scenario: ActivityScenario<Game>) {
        scenario.onActivity { game ->
            game.isCrownFeatureEnabled = true
            game.controllerManager!!.pageConfigController!!.open()
            game.controllerManager!!.superPagesController!!.pageNow.endAnimator()
        }
    }

    @Test fun sessionProfileSurvivesRefreshAndReleasesHeldInputWithoutChangingGlobalDefault() {
        val prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val key = "current_config_id"
        val previous = if (prefs.contains(key)) prefs.getLong(key, 0L) else null
        SuperConfigDatabaseHelper(context).use { db ->
            val ordinary = requireNotNull(db.createGeneratedConfig("Ordinary", listOf(DigitalCommonButton.getInitialInfo())))
            val generated = requireNotNull(db.createGeneratedConfig("Generated", listOf(DigitalCommonButton.getInitialInfo())))
            try {
                prefs.edit().putLong(key, ordinary).apply()
                KeyboardTestScenario.launch().use { scenario ->
                    scenario.onActivity { it.isCrownFeatureEnabled = true }
                    instrumentation.waitForIdleSync()
                    scenario.onActivity { game ->
                        val manager = requireNotNull(game.controllerManager)
                        val page = requireNotNull(manager.pageConfigController)
                        assertEquals(ordinary, page.currentConfigId)
                        val layer = game.findViewById<View>(R.id.layer_2_element)
                        val button = requireNotNull(manager.elementController).elements.single()
                        val time = SystemClock.uptimeMillis()
                        val down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN,
                            button.x + button.width / 2f, button.y + button.height / 2f, 0)
                        try {
                            layer.dispatchTouchEvent(down)
                        } finally {
                            down.recycle()
                        }
                        assertTrue(button.isPressed)
                        assertTrue(page.switchToSessionConfig(generated))
                        assertFalse(button.isPressed)
                        manager.refreshLayout()
                        assertEquals(generated, page.currentConfigId)
                        assertEquals("Generated", page.getCurrentConfigName())
                        assertEquals(ordinary, prefs.getLong(key, 0L))
                        assertFalse(page.switchToSessionConfig(-1L))
                        page.switchDirectlyToConfig(ordinary)
                        assertEquals(ordinary, page.currentConfigId)
                        assertEquals(null, page.sessionConfigId)
                    }
                }
            } finally {
                if (previous == null) prefs.edit().remove(key).apply() else prefs.edit().putLong(key, previous).apply()
                db.deleteConfig(ordinary)
                db.deleteConfig(generated)
            }
        }
    }

    @Test fun saveFailureRetainsNameAndRetryCreatesOneSelectableProfile() {
        val name = "QA" + System.currentTimeMillis().toString().takeLast(8)
        SuperConfigDatabaseHelper(context).use { database ->
            fun createdIds() = database.queryAllConfigIds().filter {
                database.queryConfigAttribute(it, "config_name", null) == name
            }
            try {
                KeyboardTestScenario.launch().use { scenario ->
                    openProfiles(scenario)
                    onView(withResourceName("add_config_button")).perform(scrollTo(), click())
                    onView(input).perform(click(), typeText(name))
                    assertFalse(KeyboardAccessibilityService.interceptingEnabled)

                    // Reject this test profile only, without changing any existing rows.
                    database.writableDatabase.execSQL("CREATE TRIGGER crown_test_fail_create BEFORE INSERT ON config " +
                        "WHEN NEW.config_name = '$name' BEGIN SELECT RAISE(ABORT, 'test insert failure'); END")
                    try {
                        onView(input).perform(pressImeActionButton())
                        onView(input).check(matches(withText(name)))
                        onView(withText(R.string.config_save_failed)).check(matches(isCompletelyDisplayed()))
                        assertTrue(createdIds().isEmpty())
                    } finally {
                        database.writableDatabase.execSQL("DROP TRIGGER crown_test_fail_create")
                    }

                    // Tap the positive button while the landscape keyboard is still up.
                    onView(withId(android.R.id.button1)).check(matches(isCompletelyDisplayed())).perform(click())
                    val createdId = createdIds().single()
                    onView(withResourceName("config_profile_picker")).perform(scrollTo(), click())
                    onView(withTagValue(equalTo("crown_picker_list"))).check { view, error ->
                        if (error != null) throw error
                        val adapter = (view as ListView).adapter
                        assertTrue((0 until adapter.count).map { adapter.getItem(it) as CrownConfigChoice }
                            .any { it.configId == createdId && it.name == name && it.isSelectable })
                    }
                }
            } finally {
                createdIds().forEach(database::deleteConfig)
            }
        }
    }

    @Test fun narrowLeftPanelSupportsGamepadCreationAndReleasesInputOnCancel() {
        KeyboardTestScenario.launch().use { scenario ->
            openProfiles(scenario)
            scenario.onActivity { game ->
                val pages = game.controllerManager!!.superPagesController!!
                val box = game.findViewById<View>(R.id.super_pages_box)
                box.layoutParams = box.layoutParams.apply { width = (300 * game.resources.displayMetrics.density).toInt() }
                pages.setPosition(SuperPagesController.BoxPosition.Left)
                pages.pageNow.endAnimator()
            }
            onView(withResourceName("add_config_button")).perform(scrollTo()).check(matches(isCompletelyDisplayed()))
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            scenario.onActivity { game ->
                assertEquals(R.id.add_config_button, game.currentFocus?.id)
                val handler = game.controllerHandler
                handler.handleButtonDown(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_L1, 0, 0, 0, 0))
                assertTrue(handler.defaultContext.inputMap and ControllerPacket.LB_FLAG != 0)
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            onView(input).inRoot(isDialog()).check(matches(isCompletelyDisplayed()))
            scenario.onActivity { game ->
                assertEquals(0, game.controllerHandler.defaultContext.inputMap)
                assertTrue(game.dispatchUsbControllerMenuAxes(1, 1f, 0f, 0f, 0f))
                assertTrue(game.dispatchUsbControllerMenuKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
                assertTrue(game.dispatchUsbControllerMenuKey(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { game ->
                assertFalse(game.controllerHandler.defaultContext.isLocalInputCaptureActive())
                assertFalse(game.dispatchUsbControllerMenuAxes(1, 0f, 0f, 0f, 0f))
            }
            onView(withResourceName("config_profile_picker")).perform(scrollTo(), click())
            onView(withTagValue(equalTo("crown_picker_list"))).inRoot(isDialog()).check(matches(isCompletelyDisplayed()))
            pressBack()
            lateinit var panel: SuperPageLayout
            scenario.onActivity { game -> panel = game.controllerManager!!.superPagesController!!.pageNow }
            onView(withResourceName("exit_crown_config_button")).perform(click())
            scenario.onActivity { game ->
                panel.endAnimator()
                game.controllerManager!!.superPagesController!!.pageNull.endAnimator()
            }
            instrumentation.waitForIdleSync()
            assertTrue(KeyboardAccessibilityService.interceptingEnabled)
        }
    }
}
