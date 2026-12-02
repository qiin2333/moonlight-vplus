package com.limelight.binding.input.advance_setting.ai

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.binding.input.advance_setting.element.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrownAiLayoutCompileTest {
    @Test fun hudBoundsUseTheActualVideoPositionAndDoNotBlockAnEntireTouchArea() {
        val control = CrownAiControl("Interact", "F", .82f, .22f, CrownAiEvidence.SUGGESTED, cue = null)
        val draft = CrownAiDraft("Game", listOf(control), listOf(CrownAiRegion(.77f, .12f, .92f, .33f)))
        val touch = Rect(0, 0, 1200, 675)
        val video = Rect(300, 100, 900, 500)
        val moved = CrownAiLayout.compile(draft, touch, 1f, video).single()
        val side = moved.getAsInteger(Element.COLUMN_INT_ELEMENT_WIDTH)
        val x = moved.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_X) - side / 2
        val y = moved.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_Y) - side / 2
        val hud = Rect(762, 148, 852, 232)
        assertFalse(Rect.intersects(Rect(x, y, x + side, y + side), hud))
        val plain = CrownAiLayout.compile(draft.copy(avoidRegions = emptyList()), touch, 1f, video).single()
        assertTrue(hud.contains(plain.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_X),
            plain.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_Y)))
        assertEquals(CrownAiLayout.compile(draft.copy(avoidRegions = emptyList()), touch, 1f, null),
            CrownAiLayout.compile(draft, touch, 1f, null))

        // This small touch area lies entirely inside a valid HUD box on a much larger video.
        val smallTouch = Rect(10, 10, 180, 100)
        val crowded = draft.copy(avoidRegions = listOf(CrownAiRegion(0f, 0f, .1f, .1f)))
        val fallback = CrownAiLayout.compile(crowded, smallTouch, 1f, Rect(0, 0, 2000, 1200)).single()
        assertTrue(smallTouch.contains(fallback.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_X),
            fallback.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_Y)))
    }

    @Test fun placementSearchIncludesTheLastLegalColumnAndRow() {
        val control = CrownAiControl("Interact", "F", .5f, .5f, CrownAiEvidence.SUGGESTED)
        val draft = CrownAiDraft("Game", listOf(control))
        val right = CrownAiLayout.compile(draft, Rect(3, 3, 197, 97), 1f,
            Rect(-418, -130, 582, 270)).single()
        assertEquals(188, right.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_X).toInt())
        val bottom = CrownAiLayout.compile(draft, Rect(3, 3, 97, 197), 1f,
            Rect(-452, -498, 548, 502)).single()
        assertEquals(188, bottom.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_Y).toInt())
    }

    @Test fun compilesNativeBindingsAndFitsCollidingControlsOnAnInsetOverlay() {
        val controls = listOf("F", "MouseRight", "PadA", "PadLT", "RightStick", "WASD").map {
            CrownAiControl(it, it, .5f, .5f, CrownAiEvidence.SUGGESTED, cue = null)
        }
        val area = Rect(41, 24, 1160, 650)
        val video = Rect(106, 24, 1094, 650)
        val rows = CrownAiLayout.compile(CrownAiDraft("Game", controls, emptyList()), area, 2f, video)
        val bounds = mutableListOf<Rect>()
        for (row in rows) {
            val side = row.getAsInteger(Element.COLUMN_INT_ELEMENT_WIDTH)
            val left = row.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_X) - side / 2
            val top = row.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_Y) - side / 2
            val rect = Rect(left, top, left + side, top + side)
            assertTrue(area.contains(rect))
            assertFalse(rect.contains(video.centerX(), video.centerY()))
            assertTrue(bounds.none { Rect.intersects(rect, it) })
            bounds.add(rect)
        }
        assertEquals(listOf("k34", "m3", "g4096", "lt", "RS"),
            rows.take(5).map { it.getAsString(Element.COLUMN_STRING_ELEMENT_VALUE) })
        assertEquals("g128", rows[4].getAsString(Element.COLUMN_STRING_ELEMENT_MIDDLE_VALUE))
        assertEquals(Element.ELEMENT_TYPE_DIGITAL_STICK, rows.last().getAsInteger(Element.COLUMN_INT_ELEMENT_TYPE).toInt())
        assertEquals("k51", rows.last().getAsString(Element.COLUMN_STRING_ELEMENT_UP_VALUE))
    }
}
