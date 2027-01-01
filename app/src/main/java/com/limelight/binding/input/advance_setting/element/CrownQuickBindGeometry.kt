package com.limelight.binding.input.advance_setting.element

import kotlin.math.abs

internal data class QuickBindRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun intersects(other: QuickBindRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun inflate(delta: Int): QuickBindRect =
        QuickBindRect(left - delta, top - delta, right + delta, bottom + delta)
}

internal data class QuickBindPlacement(
    val left: Int,
    val top: Int,
    val lifted: Boolean
)

/**
 * Pure layout math for the compact quick-bind bar.
 *
 * The bar first tries to stay flush with the bottom edge. If the selected
 * control (already expanded for corner handles by the caller) blocks the
 * centred position, it slides left/right along the bottom first. Only when no
 * bottom slot works does it lift above the selected control while staying
 * below the top toolbar inset.
 */
internal object CrownQuickBindGeometry {

    /**
     * Greedy left-to-right pagination that never drops or reorders items.
     * A single item wider than [availableWidth] still gets its own page.
     * If the width is not known yet, all items stay on one page so nothing
     * disappears before the first real measure pass.
     */
    fun paginate(
        widths: IntArray,
        availableWidth: Int,
        gap: Int,
        maxPerPage: Int = Int.MAX_VALUE
    ): List<IntRange> {
        if (widths.isEmpty()) return emptyList()
        val safeGap = gap.coerceAtLeast(0)
        val safeMax = if (maxPerPage <= 0) Int.MAX_VALUE else maxPerPage
        if (availableWidth <= 0) {
            return chunkIndices(widths.size, safeMax)
        }
        val pages = ArrayList<IntRange>()
        var pageStart = 0
        var used = 0
        var count = 0
        for (i in widths.indices) {
            val width = widths[i].coerceAtLeast(0)
            val needed = if (count == 0) width else used + safeGap + width
            if (count > 0 && (needed > availableWidth || count >= safeMax)) {
                pages.add(pageStart until i)
                pageStart = i
                used = width
                count = 1
            } else {
                used = needed
                count++
            }
        }
        if (pageStart < widths.size) pages.add(pageStart until widths.size)
        return pages
    }

    private fun chunkIndices(total: Int, maxPerPage: Int): List<IntRange> {
        val result = ArrayList<IntRange>()
        var start = 0
        while (start < total) {
            val end = minOf(total, start + maxPerPage)
            result.add(start until end)
            start = end
        }
        return result
    }

    fun clampPage(page: Int, pageCount: Int): Int {
        if (pageCount <= 0) return 0
        return page.coerceIn(0, pageCount - 1)
    }

    /**
     * Expands a control's bounds by the handle inset so the bar avoids both
     * the control and its corner handles (frame expand + glow).
     */
    fun elementObstacle(
        centerX: Int,
        centerY: Int,
        width: Int,
        height: Int,
        handleInset: Int
    ): QuickBindRect {
        val halfW = width / 2
        val halfH = height / 2
        val left = centerX - halfW - handleInset
        val top = centerY - halfH - handleInset
        val right = centerX + (width - halfW) + handleInset
        val bottom = centerY + (height - halfH) + handleInset
        return QuickBindRect(left, top, right, bottom)
    }

    fun resolvePlacement(
        hostWidth: Int,
        hostHeight: Int,
        barWidth: Int,
        barHeight: Int,
        obstacle: QuickBindRect?,
        topInset: Int,
        sideMargin: Int,
        gap: Int
    ): QuickBindPlacement {
        if (hostWidth <= 0 || hostHeight <= 0 || barWidth <= 0 || barHeight <= 0) {
            return QuickBindPlacement(0, 0, false)
        }
        val bottomTop = (hostHeight - barHeight).coerceAtLeast(0)
        val maxLeft = (hostWidth - barWidth).coerceAtLeast(0)
        val side = sideMargin.coerceIn(0, maxLeft / 2)
        val minX = side
        val rightMost = (hostWidth - barWidth - side).coerceAtLeast(minX)
        val centeredX = ((hostWidth - barWidth) / 2).coerceIn(minX, rightMost)
        if (obstacle == null) {
            return QuickBindPlacement(centeredX, bottomTop, false)
        }

        val safeGap = gap.coerceAtLeast(0)
        val blocked = obstacle.inflate(safeGap)
        val candidateXs = linkedSetOf(
            centeredX,
            minX,
            rightMost,
            blocked.left - barWidth,
            blocked.right
        ).map { it.coerceIn(minX, rightMost) }
            .distinct()
            .sortedWith(compareBy<Int> { abs(it - centeredX) }.thenBy { it })

        for (x in candidateXs) {
            if (!barRect(x, bottomTop, barWidth, barHeight).intersects(blocked)) {
                return QuickBindPlacement(x, bottomTop, false)
            }
        }

        val minTop = topInset.coerceIn(0, bottomTop)
        val desiredTop = (blocked.top - barHeight).coerceIn(minTop, bottomTop)
        for (x in candidateXs) {
            if (!barRect(x, desiredTop, barWidth, barHeight).intersects(blocked)) {
                return QuickBindPlacement(x, desiredTop, desiredTop != bottomTop)
            }
        }
        return QuickBindPlacement(centeredX, desiredTop, desiredTop != bottomTop)
    }

    private fun barRect(left: Int, top: Int, width: Int, height: Int): QuickBindRect =
        QuickBindRect(left, top, left + width, top + height)
}
