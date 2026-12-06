package com.limelight.binding.input.advance_setting.element

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

object CrownBatchOps {

    const val TYPE_COMMON = 0
    const val TYPE_SWITCH = 1
    const val TYPE_MOVABLE = 2
    const val TYPE_COMBINE = 3
    const val TYPE_GROUP = 4
    const val TYPE_PAD = 20
    const val TYPE_ANALOG = 30
    const val TYPE_DIGITAL_STICK = 31
    const val TYPE_INVISIBLE_ANALOG = 32
    const val TYPE_INVISIBLE_DIGITAL = 33
    const val TYPE_PERFORMANCE = 50
    const val TYPE_WHEEL = 54

    data class Item(
        val id: Long,
        val type: Int,
        val centralX: Int,
        val centralY: Int,
        val width: Int,
        val height: Int
    )

    data class Placement(val id: Long, val centralX: Int, val centralY: Int)

    fun visualOrder(items: List<Item>, rowHeight: Float = 48f): List<Item> {
        return items.sortedWith(
            compareBy({ (it.centralY / rowHeight).roundToInt() }, { it.centralX })
        )
    }

    fun layoutRow(items: List<Item>, canvasW: Int, canvasH: Int, gap: Int): List<Placement> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedBy { it.centralX }
        val centerY = sorted.map { it.centralY }.average().roundToInt()
        val totalWidth = sorted.sumOf { it.width } + gap * (sorted.size - 1)
        val visualCenter = (sorted.minOf { it.centralX - it.width / 2f } +
            sorted.maxOf { it.centralX + it.width / 2f }) / 2f
        var x = (visualCenter - totalWidth / 2f).roundToInt()
        return sorted.map { item ->
            val cx = clampCenter(x + item.width / 2, item.width, canvasW)
            x += item.width + gap
            Placement(item.id, cx, clampCenter(centerY, item.height, canvasH))
        }
    }

    fun layoutColumn(items: List<Item>, canvasW: Int, canvasH: Int, gap: Int): List<Placement> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedBy { it.centralY }
        val centerX = sorted.map { it.centralX }.average().roundToInt()
        val totalHeight = sorted.sumOf { it.height } + gap * (sorted.size - 1)
        val visualTop = sorted.minOf { it.centralY - it.height / 2f }
        val visualBottom = sorted.maxOf { it.centralY + it.height / 2f }
        val visualCenter = visualTop + (visualBottom - visualTop) / 2f
        var y = (visualCenter - totalHeight / 2f).roundToInt()
        return sorted.map { item ->
            val cy = clampCenter(y + item.height / 2, item.height, canvasH)
            y += item.height + gap
            Placement(item.id, clampCenter(centerX, item.width, canvasW), cy)
        }
    }

    fun layoutGrid(items: List<Item>, canvasW: Int, canvasH: Int, gap: Int): List<Placement> {
        if (items.isEmpty()) return emptyList()
        val sorted = visualOrder(items)
        val cols = max(2, ceil(sqrt(sorted.size.toDouble())).toInt())
        val rows = ceil(sorted.size / cols.toDouble()).toInt()
        val cellW = sorted.maxOf { it.width } + gap
        val cellH = sorted.maxOf { it.height } + gap
        val centerX = (sorted.minOf { it.centralX - it.width / 2f } +
            sorted.maxOf { it.centralX + it.width / 2f }) / 2f
        val centerY = (sorted.minOf { it.centralY - it.height / 2f } +
            sorted.maxOf { it.centralY + it.height / 2f }) / 2f
        val startX = (centerX - cols * cellW / 2f).roundToInt()
        val startY = (centerY - rows * cellH / 2f).roundToInt()
        return sorted.mapIndexed { index, item ->
            val col = index % cols
            val row = index / cols
            Placement(
                item.id,
                clampCenter(startX + col * cellW + cellW / 2, item.width, canvasW),
                clampCenter(startY + row * cellH + cellH / 2, item.height, canvasH)
            )
        }
    }

    fun mirrorX(items: List<Item>, canvasW: Int): List<Placement> {
        return items.map { item ->
            Placement(item.id, clampCenter(canvasW - item.centralX, item.width, canvasW), item.centralY)
        }
    }

    fun quickFillEligible(type: Int): Boolean {
        return type == TYPE_COMMON || type == TYPE_SWITCH || type == TYPE_MOVABLE || type == TYPE_COMBINE
    }

    fun radiusEligible(type: Int): Boolean {
        return type != TYPE_PAD && type != TYPE_ANALOG && type != TYPE_DIGITAL_STICK &&
            type != TYPE_INVISIBLE_ANALOG && type != TYPE_INVISIBLE_DIGITAL && type != TYPE_WHEEL
    }

    fun materialEligible(type: Int): Boolean = type != TYPE_PERFORMANCE

    fun opacityPercent(normalColor: Int, backgroundColor: Int): Int {
        val alpha = max(normalColor ushr 24, backgroundColor ushr 24)
        return ((alpha * 100 + 127) / 255).coerceIn(10, 100)
    }

    fun applyOpacity(percent: Int, normalColor: Int, backgroundColor: Int): Pair<Int, Int> {
        val p = percent.coerceIn(10, 100)
        val borderAlpha = ((255 * p + 50) / 100).coerceIn(26, 255)
        val bgAlpha = if ((backgroundColor ushr 24) == 0) {
            0
        } else {
            (0.32f * 255 * p / 100).roundToInt().coerceAtMost(borderAlpha)
        }
        val rgbNormal = normalColor and 0x00FFFFFF
        val rgbBackground = backgroundColor and 0x00FFFFFF
        return Pair(
            rgbNormal or (borderAlpha shl 24),
            rgbBackground or (bgAlpha shl 24)
        )
    }

    private fun clampCenter(value: Int, size: Int, canvasSize: Int): Int {
        val half = size / 2
        val maxCenter = max(half, canvasSize - half)
        return value.coerceIn(half.coerceAtMost(maxCenter), maxCenter)
    }
}
