package com.limelight.preferences

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.hasFocus
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.PenBinding
import com.limelight.PenSettings
import com.limelight.PenType
import com.limelight.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PenBindingsNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val settings = SettingsNavigationTestDriver(compose)
    private val store = PenSettings(ApplicationProvider.getApplicationContext<Context>())
    private val original = store.load()

    @Before fun open() {
        store.reset()
        settings.launch()
        settings.focusPreference("pen_side_bindings")
        settings.press(KeyEvent.KEYCODE_BUTTON_A)
    }

    @After fun close() {
        settings.close()
        original.forEachIndexed(store::save)
    }

    private fun choose() = settings.press(KeyEvent.KEYCODE_BUTTON_A)
    private fun down(count: Int) = repeat(count) { settings.press(KeyEvent.KEYCODE_DPAD_DOWN) }
    private fun back() = settings.press(KeyEvent.KEYCODE_BUTTON_B)

    @Test fun keyboardPickerCanBindWithoutOpeningCrown() {
        choose()
        down(1)
        choose()
        choose() // First key on the Crown main page
        assertEquals(PenBinding(PenType.KEY, "k68"), store.load().first())
        down(1)
        choose()
        down(2)
        choose()
        choose()
        assertEquals(PenBinding(PenType.MOUSE, "m1"), store.load().last())
        down(1)
        choose()
        back()
        onView(withText(R.string.pen_binding_test)).check(matches(hasFocus()))
        back()
        settings.assertFocusedPreference("pen_side_bindings")
    }

    @Test fun wheelEditsAreStagedUntilSaved() {
        choose()
        down(4)
        choose()
        choose()
        choose()
        choose()
        assertEquals(PenBinding(), store.load().first())
        onView(withText(R.string.pen_binding_save)).perform(scrollTo(), click())
        assertEquals(PenType.WHEEL, store.load().first().type)
        assertEquals("k68", store.load().first().sectors().first())
        assertEquals(PenBinding(), store.load().last())
    }

    @Test fun leavingAnUnfinishedCombinationKeepsPreviousBinding() {
        choose()
        down(3)
        choose()
        choose()
        choose()
        back()
        onView(withText(R.string.pen_binding_chord)).check(matches(hasFocus()))
        back()
        assertEquals(PenBinding(), store.load().first())
    }
}
