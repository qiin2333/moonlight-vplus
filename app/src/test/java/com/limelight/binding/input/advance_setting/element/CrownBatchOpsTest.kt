package com.limelight.binding.input.advance_setting.element

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrownBatchOpsTest {

    private fun item(id: Long, x: Int, y: Int, w: Int = 60, h: Int = 60, type: Int = CrownBatchOps.TYPE_COMMON) =
        CrownBatchOps.Item(id, type, x, y, w, h)

    @Test
    fun visualOrderSortsByRowThenX() {
        val items = listOf(
            item(1, 400, 210),
            item(2, 100, 200),
            item(3, 200, 200),
            item(4, 150, 320)
        )
        val ordered = CrownBatchOps.visualOrder(items)
        assertEquals(listOf(2L, 3L, 1L, 4L), ordered.map { it.id })
    }

    @Test
    fun layoutRowKeepsItemsInsideCanvasAndSpaced() {
        val items = listOf(item(1, 100, 300), item(2, 400, 310), item(3, 700, 290))
        val placements = CrownBatchOps.layoutRow(items, canvasW = 800, canvasH = 600, gap = 20)
        assertEquals(3, placements.size)
        assertTrue(placements.all { it.centralX in 30..770 && it.centralY in 30..570 })
        val xs = placements.map { it.centralX }.sorted()
        assertTrue(xs[1] - xs[0] >= 60)
        assertTrue(xs[2] - xs[1] >= 60)
    }

    @Test
    fun layoutColumnKeepsItemsInsideCanvas() {
        val items = listOf(item(1, 100, 100), item(2, 110, 400), item(3, 90, 700))
        val placements = CrownBatchOps.layoutColumn(items, canvasW = 800, canvasH = 800, gap = 16)
        assertTrue(placements.all { it.centralX in 30..770 && it.centralY in 30..770 })
    }

    @Test
    fun layoutGridUsesCompactColumnsAndStaysInside() {
        val items = (1L..9L).map { item(it, 100 + (it % 3).toInt() * 50, 100 + (it / 3).toInt() * 50) }
        val placements = CrownBatchOps.layoutGrid(items, canvasW = 600, canvasH = 600, gap = 12)
        assertEquals(9, placements.size)
        assertTrue(placements.all { it.centralX in 30..570 && it.centralY in 30..570 })
    }

    @Test
    fun mirrorClampsToCanvasEdges() {
        val items = listOf(item(1, 10, 100), item(2, 590, 200), item(3, 300, 300))
        val placements = CrownBatchOps.mirrorX(items, canvasW = 600)
        assertTrue(placements.all { it.centralX in 30..570 })
    }

    @Test
    fun eligibilityFiltersMatchSpec() {
        assertTrue(CrownBatchOps.quickFillEligible(CrownBatchOps.TYPE_COMMON))
        assertTrue(CrownBatchOps.quickFillEligible(CrownBatchOps.TYPE_MOVABLE))
        assertFalse(CrownBatchOps.quickFillEligible(CrownBatchOps.TYPE_GROUP))
        assertFalse(CrownBatchOps.quickFillEligible(CrownBatchOps.TYPE_PAD))
        assertFalse(CrownBatchOps.quickFillEligible(CrownBatchOps.TYPE_WHEEL))

        assertTrue(CrownBatchOps.radiusEligible(CrownBatchOps.TYPE_COMMON))
        assertFalse(CrownBatchOps.radiusEligible(CrownBatchOps.TYPE_ANALOG))
        assertFalse(CrownBatchOps.radiusEligible(CrownBatchOps.TYPE_WHEEL))

        assertFalse(CrownBatchOps.materialEligible(CrownBatchOps.TYPE_PERFORMANCE))
        assertTrue(CrownBatchOps.materialEligible(CrownBatchOps.TYPE_COMMON))
    }

    @Test
    fun opacityRoundTripDoesNotDrift() {
        var normal = 0xCC9AA6B8.toInt()
        var background = 0x3C111622
        repeat(5) {
            val (newNormal, newBackground) = CrownBatchOps.applyOpacity(40, normal, background)
            normal = newNormal
            background = newBackground
            assertEquals(40, CrownBatchOps.opacityPercent(normal, background))
            assertTrue((background ushr 24) <= (normal ushr 24))
        }
    }

    @Test
    fun oversizedElementsStillClamp() {
        val wide = item(1, 10, 10, w = 2000, h = 2000)
        val placements = CrownBatchOps.layoutRow(listOf(wide), canvasW = 800, canvasH = 600, gap = 10)
        assertEquals(1, placements.size)
        assertTrue(placements.first().centralX >= 1000)
    }
}
