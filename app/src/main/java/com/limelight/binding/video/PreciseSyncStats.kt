package com.limelight.binding.video

/** Counts pacing opportunities, not decoder drops or confirmed SurfaceFlinger presents. */
internal class PreciseSyncStats {
    @Volatile var submitted = 0
        private set
    @Volatile var skipped = 0
        private set
    private var previousSlot = 0L
    private var pendingMiss = false

    fun discontinuity() {
        previousSlot = 0L
        pendingMiss = false
    }

    // Only a scheduled legacy tick can miss. An event-driven empty queue is normal.
    fun emptyPoll() {
        previousSlot = 0L
        pendingMiss = true
    }

    fun finishPoll() {
        if (pendingMiss) skipped++
        pendingMiss = false
    }

    fun submitted(slot: Long, period: Long, fps: Int) {
        pendingMiss = false
        if (slot > previousSlot && previousSlot > 0L && period > 0L) {
            // Round to refreshes first. A three-refresh gap at 60/120 is jitter,
            // not a whole additional source frame.
            val refreshes = (slot - previousSlot + period / 2) / period
            val stride = if (fps == 60) 2 else 1
            skipped += (refreshes / stride - 1).coerceAtLeast(0L).toInt()
        }
        previousSlot = slot
        submitted++
    }

    fun skipRate(): Float {
        val missed = skipped
        val total = submitted + missed
        return if (total == 0) 0f else 100f * missed / total
    }
}
