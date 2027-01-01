package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.KeyEvent
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrownDisplaySettingsTest {
    @get:Rule val activity = ActivityScenarioRule(ComponentActivity::class.java)

    @Test fun bothEditorPanelsStayInSyncAndRememberIndependentChoices() {
        activity.scenario.onActivity { host ->
            val prefs = host.getSharedPreferences("crown_display_test", Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
            try {
                var redraws = 0
                val settings = CrownDisplaySettings(prefs) { redraws++ }
                fun panel() = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    host.layoutInflater.inflate(R.layout.crown_display_switches, this, true)
                    settings.bind(this)
                }
                val toolbar = panel()
                val sidebar = panel()
                host.setContentView(toolbar)
                val badge = toolbar.findViewById<SwitchCompat>(R.id.crown_show_combo_badge)
                val cap = sidebar.findViewById<SwitchCompat>(R.id.crown_show_hidden_stick_cap)
                assertTrue(badge.isChecked && cap.isChecked)
                assertTrue(badge.requestFocusFromTouch())
                badge.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A))
                assertEquals(0, redraws)
                badge.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A))
                assertEquals(1, redraws)
                assertTrue(badge.hasFocus())
                assertFalse(sidebar.findViewById<SwitchCompat>(R.id.crown_show_combo_badge).isChecked)
                assertTrue(cap.isChecked)
                val restored = CrownDisplaySettings(prefs) {}
                assertFalse(restored.showComboBadge)
                assertTrue(restored.showHiddenStickCap)
                cap.performClick()
                assertEquals(2, redraws)
                assertFalse(toolbar.findViewById<SwitchCompat>(R.id.crown_show_hidden_stick_cap).isChecked)
                assertFalse(CrownDisplaySettings(prefs) {}.showHiddenStickCap)
            } finally {
                prefs.edit().clear().apply()
            }
        }
    }

    @Test fun transparentBadgeDoesNotLeaveCirclesOnTheCanvas() {
        val renderer = CrownSurfaceRenderer()
        val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        val blank = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        renderer.drawCombineBadge(canvas, 80f, 80f, 2f, 0x00FFFFFF)
        assertTrue(blank.sameAs(bitmap))
        renderer.drawCombineBadge(canvas, 80f, 80f, 2f, Color.WHITE)
        assertFalse(blank.sameAs(bitmap))
    }

    @Test fun transparentSticksLeaveNoPixelsDuringDragAndCapsCanBeHiddenSeparately() {
        val renderer = CrownSurfaceRenderer()
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fun render(theme: CrownMaterialTheme?, color: Int, showCap: Boolean, editing: Boolean = false) {
            bitmap.eraseColor(Color.TRANSPARENT)
            renderer.drawHiddenStick(
                canvas, 64f, 64f, 84f, 64f, 48f, 12f, 14f, 2f, 1f,
                color, color, 0x000000FF, 0.88f, editing, showCap, theme
            )
        }
        val blank = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        for (theme in CrownMaterialTheme.values().toList() + null) {
            render(theme, 0x00FFFFFF, showCap = true)
            assertTrue("Residual pixels for $theme", blank.sameAs(bitmap))
            render(theme, 0x00FFFFFF, showCap = false, editing = true)
            assertFalse("Missing edit guides for $theme", blank.sameAs(bitmap))
        }
        render(null, Color.WHITE, showCap = false)
        assertFalse(blank.sameAs(bitmap))
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(84, 64))
        render(null, Color.WHITE, showCap = true)
        assertTrue(Color.alpha(bitmap.getPixel(84, 64)) > 0)
    }
}
