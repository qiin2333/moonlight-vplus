package com.limelight.binding.video

internal object PreciseSyncWake {
    // A missing 120 Hz timeline must not be mistaken for a 60 Hz display.
    fun eligible(fps: Int, nowNs: Long, sample60HzNs: Long, intervalNs: Long): Boolean =
        fps == 60 && sample60HzNs != 0L && nowNs - sample60HzNs in 0L..3 * intervalNs

    fun due(previousUs: Long, ptsUs: Long, targetNs: Long, submitNs: Long, intervalNs: Long): Long {
        if (previousUs < 0 || ptsUs - previousUs !in 12_000L..21_000L || targetNs <= 0L) {
            return Long.MAX_VALUE
        }
        return maxOf(targetNs, submitNs + intervalNs / 2)
    }
}
