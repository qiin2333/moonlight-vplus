package com.limelight.binding.input.advance_setting.element

import android.content.ContentValues
import android.widget.FrameLayout
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.R
import com.limelight.binding.input.advance_setting.sqlite.SuperConfigDatabaseHelper
import com.limelight.preferences.CrownEditorActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrownOfflineEditorTest {
    @Test fun performancePreviewLoadsResizesAndPersistsWithoutAStream() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profileId = -System.currentTimeMillis()
        SuperConfigDatabaseHelper(context).use { database ->
            database.insertConfig(ContentValues().apply {
                put("config_id", profileId)
                put("config_name", "Preview")
            })
            try {
                database.insertElement(SimplifyPerformance.getInitialInfo(context).apply {
                    put("config_id", profileId)
                    put("element_id", 1L)
                    put(Element.COLUMN_STRING_ELEMENT_TEXT, "##fps##")
                })
                val template = "Offline performance preview: ##fps##"
                ActivityScenario.launch<CrownEditorActivity>(
                    CrownEditorActivity.createIntent(context, profileId)
                ).use { scenario ->
                    scenario.onActivity { activity ->
                        val layer = activity.findViewById<FrameLayout>(R.id.layer_2_element)
                        val preview = layer.children.filterIsInstance<SimplifyPerformance>().single()
                        val initialWidth = preview.getElementWidth()
                        preview.setElementPreParseText("N/A")
                        assertEquals(initialWidth, preview.getElementWidth())
                        preview.setElementPreParseText(template)
                        assertTrue(preview.getElementWidth() > initialWidth)
                        preview.save()
                    }
                    scenario.recreate()
                    scenario.onActivity { activity ->
                        val layer = activity.findViewById<FrameLayout>(R.id.layer_2_element)
                        val preview = layer.children.filterIsInstance<SimplifyPerformance>().single()
                        val restoredWidth = preview.getElementWidth()
                        preview.setElementPreParseText("N/A")
                        assertTrue(preview.getElementWidth() < restoredWidth)
                    }
                }
            } finally {
                database.deleteConfig(profileId)
            }
        }
    }
}
