package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownQuickBindGeometryTest {

    @Test
    fun catalogCoversEveryLegacyQuickKeyTag() {
        val expected = linkedMapOf(
            "k51" to "W",
            "k29" to "A",
            "k47" to "S",
            "k32" to "D",
            "k62" to "Space",
            "k59" to "Shift",
            "k113" to "Ctrl",
            "k57" to "Alt",
            "k33" to "E",
            "k34" to "F",
            "k46" to "R",
            "k45" to "Q",
            "k31" to "C",
            "k61" to "Tab",
            "k111" to "Esc",
            "m1" to "LMB",
            "m3" to "RMB",
            "m2" to "MMB",
            "SU" to "Wheel↑",
            "SD" to "Wheel↓",
            "g4096" to "GP A",
            "g8192" to "GP B",
            "g16384" to "GP X",
            "g32768" to "GP Y",
            "g256" to "LB",
            "g512" to "RB",
            "lt" to "LT",
            "rt" to "RT",
            "g1" to "↑",
            "g2" to "↓",
            "g4" to "←",
            "g8" to "→",
            "g16" to "Start",
            "g32" to "Back",
            "g64" to "LS",
            "g128" to "RS",
            "PKS" to "KB"
        )
        val all = QuickBindGroup.values().flatMap { CrownQuickBindCatalog.keys(it) }
        assertEquals(expected.size, all.size)
        assertEquals(expected.size, all.map { it.tag }.distinct().size)
        assertEquals(expected.keys, all.map { it.tag }.toSet())
        for ((tag, label) in expected) {
            assertEquals(label, all.first { it.tag == tag }.label)
        }
        assertEquals(16, CrownQuickBindCatalog.keys(QuickBindGroup.KEYBOARD).size)
        assertEquals(5, CrownQuickBindCatalog.keys(QuickBindGroup.MOUSE).size)
        assertEquals(16, CrownQuickBindCatalog.keys(QuickBindGroup.GAMEPAD).size)
        assertEquals(
            listOf("k51", "k29", "k47", "k32", "k62", "k59", "k113", "k57"),
            CrownQuickBindCatalog.keys(QuickBindGroup.KEYBOARD).take(8).map { it.tag }
        )
        assertEquals("PKS", CrownQuickBindCatalog.keys(QuickBindGroup.KEYBOARD).last().tag)
    }

    @Test
    fun paginationKeepsOrderAndNeverDropsKeys() {
        val widths = intArrayOf(40, 40, 40, 40, 40)
        val pages = CrownQuickBindGeometry.paginate(widths, availableWidth = 100, gap = 4)
        assertEquals(listOf(0..1, 2..3, 4..4), pages)
        assertEquals((0..4).toList(), pages.flatMap { it.toList() })
        // Same inputs give same page count (idempotent; safe inside onMeasure).
        assertEquals(pages, CrownQuickBindGeometry.paginate(widths, 100, 4))
    }

    @Test
    fun paginationKeepsOversizedSingleKeyAndUnknownWidth() {
        val pages = CrownQuickBindGeometry.paginate(intArrayOf(300, 80), availableWidth = 200, gap = 4)
        assertEquals(listOf(0..0, 1..1), pages)
        assertEquals(listOf(0..2), CrownQuickBindGeometry.paginate(intArrayOf(10, 10, 10), 0, 4))
        val capped = CrownQuickBindGeometry.paginate(intArrayOf(10, 10, 10, 10), 500, 4, maxPerPage = 2)
        assertEquals(listOf(0..1, 2..3), capped)
        assertTrue(CrownQuickBindGeometry.paginate(IntArray(0), 100, 4).isEmpty())
    }

    @Test
    fun clampsPagesForWidthAndGroupChanges() {
        assertEquals(0, CrownQuickBindGeometry.clampPage(-3, 3))
        assertEquals(2, CrownQuickBindGeometry.clampPage(9, 3))
        assertEquals(0, CrownQuickBindGeometry.clampPage(2, 0))
    }

    @Test
    fun obstacleIncludesCornerHandles() {
        val obstacle = CrownQuickBindGeometry.elementObstacle(
            centerX = 500,
            centerY = 300,
            width = 100,
            height = 80,
            handleInset = 16
        )
        assertEquals(QuickBindRect(434, 244, 566, 356), obstacle)
        assertEquals(132, obstacle.width)
        assertEquals(112, obstacle.height)
    }

    @Test
    fun placementDocksBottomCenteredWithoutSelection() {
        val placement = CrownQuickBindGeometry.resolvePlacement(
            hostWidth = 1200,
            hostHeight = 600,
            barWidth = 300,
            barHeight = 72,
            obstacle = null,
            topInset = 46,
            sideMargin = 8,
            gap = 8
        )
        assertEquals(450, placement.left)
        assertEquals(528, placement.top)
        assertFalse(placement.lifted)
        assertEquals(600, placement.top + 72) // flush with the bottom edge
    }

    @Test
    fun bottomOffsetAvoidsSelectedKeyAndHandles() {
        val obstacle = CrownQuickBindGeometry.elementObstacle(
            centerX = 600,
            centerY = 560,
            width = 180,
            height = 60,
            handleInset = 16
        )
        val placement = CrownQuickBindGeometry.resolvePlacement(
            hostWidth = 1200,
            hostHeight = 600,
            barWidth = 300,
            barHeight = 72,
            obstacle = obstacle,
            topInset = 46,
            sideMargin = 8,
            gap = 8
        )
        assertFalse(placement.lifted)
        assertEquals(528, placement.top)
        assertEquals(600, placement.top + 72)
        assertEquals(186, placement.left)
        val bar = QuickBindRect(
            placement.left,
            placement.top,
            placement.left + 300,
            placement.top + 72
        )
        assertFalse(bar.intersects(obstacle.inflate(8)))
    }

    @Test
    fun bottomOffsetPrefersSmallestHorizontalShift() {
        val obstacle = CrownQuickBindGeometry.elementObstacle(
            centerX = 440,
            centerY = 560,
            width = 180,
            height = 60,
            handleInset = 16
        )
        val blocked = obstacle.inflate(8)
        val placement = CrownQuickBindGeometry.resolvePlacement(
            hostWidth = 1200,
            hostHeight = 600,
            barWidth = 300,
            barHeight = 72,
            obstacle = obstacle,
            topInset = 46,
            sideMargin = 8,
            gap = 8
        )
        assertFalse(placement.lifted)
        assertEquals(blocked.right, placement.left)
        assertTrue(placement.left + 300 <= blocked.left || placement.left >= blocked.right)
    }

    @Test
    fun liftsAboveSelectedWhenBottomHasNoRoom() {
        val obstacle = QuickBindRect(0, 450, 1200, 600)
        val placement = CrownQuickBindGeometry.resolvePlacement(
            hostWidth = 1200,
            hostHeight = 600,
            barWidth = 300,
            barHeight = 72,
            obstacle = obstacle,
            topInset = 46,
            sideMargin = 8,
            gap = 8
        )
        assertTrue(placement.lifted)
        assertEquals(450, placement.left)
        assertEquals(442 - 72, placement.top)
        val bar = QuickBindRect(
            placement.left,
            placement.top,
            placement.left + 300,
            placement.top + 72
        )
        assertFalse(bar.intersects(obstacle.inflate(8)))
    }

    @Test
    fun secondPositionNeverCoversTopToolbar() {
        val obstacle = QuickBindRect(0, 20, 1200, 600)
        val placement = CrownQuickBindGeometry.resolvePlacement(
            hostWidth = 1200,
            hostHeight = 600,
            barWidth = 300,
            barHeight = 72,
            obstacle = obstacle,
            topInset = 46,
            sideMargin = 8,
            gap = 8
        )
        assertTrue(placement.lifted)
        assertEquals(46, placement.top)
        assertTrue(placement.top >= 46)
    }

    @Test
    fun shortAndNarrowHostStayInBounds() {
        val narrow = CrownQuickBindGeometry.resolvePlacement(
            hostWidth = 200,
            hostHeight = 600,
            barWidth = 300,
            barHeight = 72,
            obstacle = null,
            topInset = 46,
            sideMargin = 8,
            gap = 8
        )
        assertEquals(0, narrow.left)
        assertEquals(528, narrow.top)
        assertFalse(narrow.lifted)

        val shortHost = CrownQuickBindGeometry.resolvePlacement(
            hostWidth = 400,
            hostHeight = 90,
            barWidth = 300,
            barHeight = 72,
            obstacle = QuickBindRect(0, 30, 400, 90),
            topInset = 46,
            sideMargin = 8,
            gap = 8
        )
        assertTrue(shortHost.top in 0..18)
        assertEquals(18, shortHost.top)
    }
}
