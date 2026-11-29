package com.limelight.gamemenu

import com.limelight.CustomKeyData
import org.junit.Assert.assertEquals
import org.junit.Test

class SpecialKeyPanelLogicTest {

    @Test
    fun columnCountFollowsWidthAndCount() {
        assertEquals(2, specialKeyColumnCount(widthDp = 280, itemCount = 20))
        assertEquals(2, specialKeyColumnCount(widthDp = 400, itemCount = 4))
        assertEquals(3, specialKeyColumnCount(widthDp = 400, itemCount = 12))
        assertEquals(3, specialKeyColumnCount(widthDp = 500, itemCount = 30))
        assertEquals(4, specialKeyColumnCount(widthDp = 700, itemCount = 30))
    }

    @Test
    fun dragTargetStaysInsideGrid() {
        // 4 列、7 个条目（最后一行 3 个）
        assertEquals(0, specialKeyDragTarget(0, 7, 4, rowDelta = 0, columnDelta = -1))
        assertEquals(3, specialKeyDragTarget(0, 7, 4, rowDelta = 0, columnDelta = 3))
        assertEquals(3, specialKeyDragTarget(0, 7, 4, rowDelta = 0, columnDelta = 5))
        assertEquals(4, specialKeyDragTarget(0, 7, 4, rowDelta = 1, columnDelta = 0))
        assertEquals(6, specialKeyDragTarget(3, 7, 4, rowDelta = 1, columnDelta = 2))
        assertEquals(6, specialKeyDragTarget(6, 7, 4, rowDelta = 1, columnDelta = 1))
        assertEquals(0, specialKeyDragTarget(4, 7, 4, rowDelta = -3, columnDelta = -3))
    }

    @Test
    fun dragTargetSupportsSingleColumnList() {
        assertEquals(1, specialKeyDragTarget(0, 3, 1, rowDelta = 1, columnDelta = 0))
        assertEquals(2, specialKeyDragTarget(1, 3, 1, rowDelta = 5, columnDelta = 0))
        assertEquals(0, specialKeyDragTarget(2, 3, 1, rowDelta = -5, columnDelta = 0))
    }

    @Test
    fun dragTargetIgnoresInvalidInput() {
        assertEquals(2, specialKeyDragTarget(2, 0, 4, rowDelta = 1, columnDelta = 1))
        assertEquals(1, specialKeyDragTarget(1, 5, 0, rowDelta = 1, columnDelta = 1))
    }

    @Test
    fun labelerShowsSemanticNameWithRealComboAlwaysVisible() {
        val withLabel = CustomKeyData(
            name = "粘贴",
            keys = shortArrayOf(0xA2, 0x56),
            shortLabel = "Ctrl+V"
        )
        assertEquals("Ctrl+V", SpecialKeyLabeler.primaryLabel(withLabel))
        // 组合经左右修饰键归一化后与标题相同 → 不重复展示。
        assertEquals(null, SpecialKeyLabeler.secondaryLabel(withLabel))

        val differentLabel = CustomKeyData(
            name = "粘贴任务",
            keys = shortArrayOf(0xA2, 0x56),
            shortLabel = "粘贴"
        )
        assertEquals("粘贴", SpecialKeyLabeler.primaryLabel(differentLabel))
        // 真实按键组合必须始终可见，不因短标题而消失。
        assertEquals("Ctrl+V", SpecialKeyLabeler.secondaryLabel(differentLabel))

        val summaryOnly = CustomKeyData(name = "RTSS", keys = shortArrayOf(0x12, 0x24))
        assertEquals("RTSS", SpecialKeyLabeler.primaryLabel(summaryOnly))
        assertEquals("Alt+Home", SpecialKeyLabeler.secondaryLabel(summaryOnly))

        val nameOnly = CustomKeyData(name = "F11", keys = shortArrayOf(0x7A))
        assertEquals("F11", SpecialKeyLabeler.primaryLabel(nameOnly))
        assertEquals(null, SpecialKeyLabeler.secondaryLabel(nameOnly))
    }

    @Test
    fun glyphPrefersModifierKeyInCombo() {
        assertEquals("⌃", SpecialKeyLabeler.glyphFor(shortArrayOf(0x56, 0xA2)))
        assertEquals("⇧", SpecialKeyLabeler.glyphFor(shortArrayOf(0xA0, 0x09)))
        assertEquals("⊞", SpecialKeyLabeler.glyphFor(shortArrayOf(0x5B, 0x44)))
        assertEquals("⌨", SpecialKeyLabeler.glyphFor(shortArrayOf(0x7A)))
        assertEquals("⌨", SpecialKeyLabeler.glyphFor(shortArrayOf()))
    }

    @Test
    fun labelerKeepsUnknownCodeAsHex() {
        val key = CustomKeyData(name = "未知", keys = shortArrayOf(0xCD))
        assertEquals("0xCD", SpecialKeyLabeler.summary(key.keys))
    }
}

