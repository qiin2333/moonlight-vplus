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
        val centerX = boundsCenter(sorted, Item::centralX, Item::width)
        var x = (centerX - totalWidth / 2f).roundToInt()
        val placements = sorted.map { item ->
            val cx = x + item.width / 2
            x += item.width + gap
            Placement(item.id, cx, centerY)
        }
        return fitLayout(sorted, placements, canvasW, canvasH)
    }

    fun layoutColumn(items: List<Item>, canvasW: Int, canvasH: Int, gap: Int): List<Placement> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedBy { it.centralY }
        val centerX = sorted.map { it.centralX }.average().roundToInt()
        val totalHeight = sorted.sumOf { it.height } + gap * (sorted.size - 1)
        val centerY = boundsCenter(sorted, Item::centralY, Item::height)
        var y = (centerY - totalHeight / 2f).roundToInt()
        val placements = sorted.map { item ->
            val cy = y + item.height / 2
            y += item.height + gap
            Placement(item.id, centerX, cy)
        }
        return fitLayout(sorted, placements, canvasW, canvasH)
    }

    fun layoutGrid(items: List<Item>, canvasW: Int, canvasH: Int, gap: Int): List<Placement> {
        if (items.isEmpty()) return emptyList()
        val sorted = visualOrder(items)
        val cols = ceil(sqrt(sorted.size.toDouble())).toInt()
        val rows = ceil(sorted.size / cols.toDouble()).toInt()
        val cellW = sorted.maxOf { it.width } + gap
        val cellH = sorted.maxOf { it.height } + gap
        val centerX = boundsCenter(sorted, Item::centralX, Item::width)
        val centerY = boundsCenter(sorted, Item::centralY, Item::height)
        val startX = (centerX - (cols - 1) * cellW / 2f).roundToInt()
        val startY = (centerY - (rows - 1) * cellH / 2f).roundToInt()
        val placements = sorted.mapIndexed { index, item ->
            val col = index % cols
            val row = index / cols
            Placement(
                item.id,
                startX + col * cellW,
                startY + row * cellH
            )
        }
        return fitLayout(sorted, placements, canvasW, canvasH)
    }

    fun mirrorX(items: List<Item>, canvasW: Int): List<Placement> {
        return items.map { item ->
            val mirroredX = canvasW - item.centralX - item.width % 2
            Placement(item.id, clampCenter(mirroredX, item.width, canvasW), item.centralY)
        }
    }

    private fun boundsCenter(items: List<Item>, center: (Item) -> Int, size: (Item) -> Int): Float {
        val start = items.minOf { center(it) - size(it) / 2 }
        val end = items.maxOf { center(it) - size(it) / 2 + size(it) }
        return (start + end) / 2f
    }

    private fun fitLayout(
        items: List<Item>, placements: List<Placement>, canvasW: Int, canvasH: Int
    ): List<Placement> {
        val left = items.indices.minOf { placements[it].centralX - items[it].width / 2 }
        val right = items.indices.maxOf { placements[it].centralX + (items[it].width + 1) / 2 }
        val top = items.indices.minOf { placements[it].centralY - items[it].height / 2 }
        val bottom = items.indices.maxOf { placements[it].centralY + (items[it].height + 1) / 2 }
        val fitsX = right - left <= canvasW
        val fitsY = bottom - top <= canvasH
        val dx = if (fitsX) 0.coerceIn(-left, canvasW - right) else 0
        val dy = if (fitsY) 0.coerceIn(-top, canvasH - bottom) else 0
        return placements.mapIndexed { index, placement ->
            placement.copy(
                centralX = if (fitsX) placement.centralX + dx else clampCenter(placement.centralX, items[index].width, canvasW),
                centralY = if (fitsY) placement.centralY + dy else clampCenter(placement.centralY, items[index].height, canvasH)
            )
        }
    }

    fun quickFillEligible(type: Int): Boolean {
        return type == TYPE_COMMON || type == TYPE_SWITCH || type == TYPE_MOVABLE || type == TYPE_COMBINE
    }

    fun radiusEligible(type: Int): Boolean {
        return type != TYPE_PAD && type != TYPE_ANALOG && type != TYPE_DIGITAL_STICK &&
            type != TYPE_INVISIBLE_ANALOG && type != TYPE_INVISIBLE_DIGITAL && type != TYPE_WHEEL
    }

    private fun clampCenter(value: Int, size: Int, canvasSize: Int): Int {
        if (size > canvasSize) return canvasSize / 2
        return value.coerceIn(size / 2, canvasSize - (size + 1) / 2)
    }
}
