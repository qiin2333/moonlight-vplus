package com.limelight.binding.input.advance_setting.element

import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.children
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.Game
import com.limelight.R
import com.limelight.binding.PlatformBinding
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.input.MouseButtonPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CrownEditorNavigationTest {
    @get:Rule val activity = ActivityScenarioRule(ComponentActivity::class.java)

    private fun assertEditorLayers(elements: FrameLayout, editing: Boolean) {
        val expected = if (editing) 1 else 0
        assertEquals("Grid layer", expected, elements.children.count { it is EditGridView })
        assertEquals("Resize layer", expected, elements.children.count { it is CrownResizeOverlayView })
    }

    /** A real Crown controller hosted without starting a streaming connection. */
    @Suppress("DEPRECATION")
    private fun createController(host: ComponentActivity): Triple<Game, ControllerManager, FrameLayout> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val intent = Intent(host, Game::class.java)
        val game = instrumentation.newActivity(
            Game::class.java, host, host.window.decorView.windowToken, host.application, intent,
            host.packageManager.getActivityInfo(intent.component!!, 0), "Crown navigation test",
            null, null, null
        ) as Game
        game.setTheme(R.style.StreamTheme)
        val elements = FrameLayout(game).apply {
            id = R.id.layer_2_element
            addView(View(game).apply { id = R.id.element_touch_view })
        }
        val root = FrameLayout(game).apply {
            id = R.id.advance_setting_view
            addView(elements)
            addView(FrameLayout(game).apply { id = R.id.super_pages_box })
        }
        host.setContentView(root)
        val manager = ControllerManager(root, game)
        game.controllerManager = manager
        return Triple(game, manager, elements)
    }

    private class MouseRecorder(game: Game) : NvConnection(game,
        ComputerDetails.AddressTuple("127.0.0.1", 1), 1, "test", "test", StreamConfiguration.Builder().build(),
        PlatformBinding.getCryptoProvider(game), null, game.windowManager.defaultDisplay, null, false, false, false,
        resumeIfRunning = false) {
        val events = mutableListOf<Pair<Byte, Boolean>>()
        override fun sendMouseButtonDown(mouseButton: Byte) { events.add(mouseButton to true) }
        override fun sendMouseButtonUp(mouseButton: Byte) { events.add(mouseButton to false) }
    }

    @Test fun enteringEditorReleasesSharedMouseAndStopsRetriesBeforeConnectionReplacement() {
        val connection = Game::class.java.getDeclaredField("conn").apply { isAccessible = true }
        val drained = CountDownLatch(1)
        lateinit var replacement: MouseRecorder
        lateinit var fixture: Triple<Game, ControllerManager, FrameLayout>
        activity.scenario.onActivity { host ->
            fixture = createController(host)
            val (game, manager) = fixture
            val editor = manager.elementController!!
            val recorder = MouseRecorder(game)
            replacement = MouseRecorder(game)
            connection.set(game, recorder)
            val first = editor.getSendEventHandler("m1")!!
            val second = editor.getSendEventHandler("m1")!!
            val left = MouseButtonPacket.BUTTON_LEFT
            first.sendEvent(true)
            second.sendEvent(true)
            first.sendEvent(false)
            assertEquals(listOf(left to true), recorder.events)
            editor.enterEditMode()
            assertEquals(listOf(left to true, left to false), recorder.events)
            connection.set(game, replacement)
            second.sendEvent(false)
            // Run after both scheduled retransmission deadlines on the input queue.
            editor.getHandler().postDelayed({ drained.countDown() }, 100L)
        }
        try {
            assertTrue(drained.await(5, TimeUnit.SECONDS))
            activity.scenario.onActivity {
                assertTrue("New connection received a stale mouse event: ${replacement.events}", replacement.events.isEmpty())
            }
        } finally {
            activity.scenario.onActivity {
                fixture.second.elementController?.dispose()
                fixture.second.superConfigDatabaseHelper?.close()
                connection.set(fixture.first, null)
            }
        }
    }

    @Test fun editingFromGameMenuReturnsOnceWithoutOpeningCrownSidebar() {
        lateinit var game: Game
        lateinit var manager: ControllerManager
        lateinit var elements: FrameLayout
        var returnedToGameMenu = 0
        activity.scenario.onActivity { host ->
            val fixture = createController(host)
            game = fixture.first
            manager = fixture.second
            elements = fixture.third
            game.setcurrentBackKeyMenu(Game.BackKeyMenuMode.NO_MENU)
            val editor = manager.elementController!!
            val pages = manager.superPagesController!!
            editor.enterEditMode { returnedToGameMenu++ }
            assertEditorLayers(elements, editing = true)
            pages.returnOperation()
            pages.pageNow.endAnimator()
            assertNotNull(pages.pageNow.findViewById<View>(R.id.page_edit_exit_edit_mode))

            // Hiding and reopening the editor while editing must retain its origin.
            editor.open()
            pages.pageNow.endAnimator()
            pages.returnOperation()
            pages.pageNow.endAnimator()
            val exit = pages.pageNow.findViewById<View>(R.id.page_edit_exit_edit_mode)
            exit.performClick()
            exit.performClick() // A repeated input must not reopen the menu twice.
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        activity.scenario.onActivity {
            val pages = manager.superPagesController!!
            assertEquals(1, returnedToGameMenu)
            assertEquals(Game.BackKeyMenuMode.GAME_MENU, game.getCurrentBackKeyMenuMode())
            assertEditorLayers(elements, editing = false)
            assertEquals(pages.pageNull, pages.pageNow)
            assertNull(pages.pageNow.findViewById<View>(R.id.page_super_menu_edit_mode))
            manager.superConfigDatabaseHelper?.close()
        }
    }

    @Test fun editingFromCrownSidebarReturnsToCrownSidebar() {
        lateinit var game: Game
        lateinit var manager: ControllerManager
        lateinit var elements: FrameLayout
        activity.scenario.onActivity { host ->
            val fixture = createController(host)
            game = fixture.first
            manager = fixture.second
            elements = fixture.third
            game.setcurrentBackKeyMenu(Game.BackKeyMenuMode.CROWN_MODE)
            val pages = manager.superPagesController!!
            manager.pageSuperMenuController!!.open()
            pages.returnOperation()
            pages.pageNow.endAnimator()
            pages.pageNow.findViewById<View>(R.id.page_super_menu_edit_mode).performClick()
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        activity.scenario.onActivity {
            val pages = manager.superPagesController!!
            pages.pageNow.endAnimator()
            val editPage: SuperPageLayout = pages.pageNow
            assertNotNull(editPage.findViewById<View>(R.id.page_edit_exit_edit_mode))
            assertEditorLayers(elements, editing = true)
            editPage.findViewById<View>(R.id.page_edit_exit_edit_mode).performClick()
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        activity.scenario.onActivity {
            val pages = manager.superPagesController!!
            pages.pageNow.endAnimator()
            assertNotNull(pages.pageNow.findViewById<View>(R.id.page_super_menu_edit_mode))
            assertEquals(Game.BackKeyMenuMode.CROWN_MODE, game.getCurrentBackKeyMenuMode())
            assertEditorLayers(elements, editing = false)
            manager.superConfigDatabaseHelper?.close()
        }
    }
}
