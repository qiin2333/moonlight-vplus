package com.limelight.grid

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.longClick
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.PcView
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.preferences.PreferenceConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PcGridAvatarNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var grid: PcGridView
    private lateinit var hosts: PcGridAdapter
    private lateinit var firstHost: PcView.ComputerObject
    private var highlightId = 0
    private var avatarId = 0
    private val quickStarts = mutableListOf<String?>()
    private val cardClicks = mutableListOf<String?>()
    private val longClicks = mutableListOf<String?>()

    @Before
    fun showHosts() {
        rule.runOnUiThread {
            val activity = rule.activity
            // Debug APKs are minified, so resolve resources from the installed APK.
            fun resource(name: String, type: String) =
                activity.resources.getIdentifier(name, type, activity.packageName).also { check(it != 0) { name } }
            activity.setTheme(resource("AppTheme", "style"))
            highlightId = resource("grid_avatar_highlight", "id")
            avatarId = resource("grid_image", "id")
            firstHost = host("alpha", "Alpha")
            hosts = PcGridAdapter(activity, PreferenceConfiguration()).apply {
                onAvatarClick = { quickStarts.add(it.uuid) }
                addComputer(firstHost)
                addComputer(host("beta", "Beta"))
                addComputer(host(PcGridAdapter.ADD_COMPUTER_UUID, "Add host"))
            }
            grid = (activity.layoutInflater.inflate(resource("pc_grid_view", "layout"), null) as PcGridView).apply {
                numColumns = 1
                columnWidth = resources.displayMetrics.widthPixels - paddingStart - paddingEnd
                adapter = hosts
                setOnItemClickListener { _, _, position, _ ->
                    cardClicks.add((hosts.getItem(position) as PcView.ComputerObject).details.uuid)
                }
                setOnItemLongClickListener { _, _, position, _ ->
                    longClicks.add((hosts.getItem(position) as PcView.ComputerObject).details.uuid)
                    true
                }
            }
            activity.setContentView(grid)
        }
        rule.waitUntil(5_000) {
            var ready = false
            rule.runOnUiThread { ready = grid.hasWindowFocus() && grid.childCount > 0 }
            ready
        }
        rule.runOnUiThread {
            assertTrue(grid.requestFocus())
        }
        // A real navigation event leaves system touch mode after a prior Espresso test.
        // Up also keeps the first item selected if a selection is already present.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        rule.waitUntil(5_000) {
            var ready = false
            rule.runOnUiThread { ready = grid.selectedItemPosition == 0 && grid.selectedView != null }
            ready
        }
    }

    @Test
    fun keyboardRemoteAndGamepadConfirmOnlyTheSelectedAction() {
        rule.runOnUiThread {
            tap(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(listOf("alpha"), cardClicks)
            tap(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(highlight().isActivated)
            for (key in intArrayOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_BUTTON_A)) {
                val expected = quickStarts.size + 1
                val down = press(key)
                assertTrue(highlight().isPressed)
                assertEquals(expected - 1, quickStarts.size)
                release(down)
                assertFalse(highlight().isPressed)
                assertEquals(expected, quickStarts.size)
            }
            assertEquals(listOf("alpha", "alpha", "alpha"), quickStarts)
            assertEquals(listOf("alpha"), cardClicks)
            tap(KeyEvent.KEYCODE_DPAD_LEFT)
            assertFalse(highlight().isActivated)
            tap(KeyEvent.KEYCODE_BUTTON_A)
            assertEquals(listOf("alpha", "alpha"), cardClicks)
        }
    }

    @Test
    fun canceledConfirmAndMovingAwayWhileHeldDoNotClick() {
        rule.runOnUiThread {
            tap(KeyEvent.KEYCODE_DPAD_RIGHT)
            release(press(KeyEvent.KEYCODE_DPAD_CENTER), KeyEvent.FLAG_CANCELED)
            assertFalse(highlight().isPressed)
            val down = press(KeyEvent.KEYCODE_BUTTON_A)
            tap(KeyEvent.KEYCODE_DPAD_LEFT)
            release(down)
            assertTrue(quickStarts.isEmpty())
            assertTrue(cardClicks.isEmpty())
        }
    }

    @Test
    fun refreshKeepsAvatarOnTheSameHostAndDoesNotClickAnOldRow() {
        rule.runOnUiThread {
            tap(KeyEvent.KEYCODE_DPAD_RIGHT)
            val down = press(KeyEvent.KEYCODE_DPAD_CENTER)
            firstHost.details.name = "Gamma"
            hosts.resort()
            hosts.notifyDataSetChanged()
            release(down)
            assertTrue(quickStarts.isEmpty())
        }
        rule.waitUntil(5_000) {
            var moved = false
            rule.runOnUiThread { moved = grid.selectedItemPosition == 1 && highlight().isActivated }
            moved
        }
        rule.runOnUiThread {
            tap(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(listOf("alpha"), quickStarts)
        }
    }

    @Test
    fun addHostCardHasOnlyTheCardAction() {
        rule.runOnUiThread {
            tap(KeyEvent.KEYCODE_DPAD_DOWN)
            tap(KeyEvent.KEYCODE_DPAD_DOWN)
            tap(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertFalse(highlight().isActivated)
            tap(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(listOf(PcGridAdapter.ADD_COMPUTER_UUID), cardClicks)
            assertTrue(quickStarts.isEmpty())
        }
    }

    @Test
    fun avatarTouchLongPressOpensCardActionsAndDoesNotQuickStart() {
        lateinit var avatarDescription: String
        rule.runOnUiThread {
            avatarDescription = grid.selectedView.findViewById<View>(avatarId).contentDescription.toString()
        }
        val avatar = onView(withContentDescription(avatarDescription))
        avatar.perform(longClick())
        rule.runOnUiThread {
            assertEquals(listOf("alpha"), longClicks)
            assertTrue(quickStarts.isEmpty())
            assertTrue(cardClicks.isEmpty())
        }
        avatar.perform(click())
        rule.runOnUiThread {
            assertEquals(listOf("alpha"), quickStarts)
            assertTrue(cardClicks.isEmpty())
        }
    }

    private fun host(id: String, title: String) = PcView.ComputerObject(ComputerDetails().apply {
        uuid = id
        name = title
    })

    private fun highlight(): View = grid.selectedView.findViewById(highlightId)

    private fun tap(key: Int) = release(press(key))

    private fun press(key: Int): KeyEvent {
        val time = SystemClock.uptimeMillis()
        return KeyEvent(time, time, KeyEvent.ACTION_DOWN, key, 0).also(grid::dispatchKeyEvent)
    }

    private fun release(down: KeyEvent, flags: Int = 0) {
        grid.dispatchKeyEvent(KeyEvent.changeFlags(KeyEvent.changeAction(down, KeyEvent.ACTION_UP), flags))
    }
}
