package com.limelight.binding.video

/**
 * One optional spare codec buffer for a stream that repeatedly starves and then overflows.
 * The decoder output thread owns the policy. The pacing thread only publishes empty polls.
 */
internal class PreciseSyncBurstQueue private constructor() {
    private var lastEmptyNs = Long.MIN_VALUE
    private var lastOfferNs = Long.MIN_VALUE
    private var lastHostUs = -1L
    private var validIntervals = 0
    private var gapNs = Long.MIN_VALUE
    private var lastBurstNs = Long.MIN_VALUE
    private var hasExtraFrame = false
    private var expanded = false
    var expansions = 0
        private set

    fun onEmptyPoll(nowNs: Long) {
        lastEmptyNs = nowNs
    }

    // Drop timing history on codec resets and sender timestamp discontinuities.
    fun reset() {
        lastEmptyNs = Long.MIN_VALUE
        lastOfferNs = Long.MIN_VALUE
        lastHostUs = -1L
        validIntervals = 0
        gapNs = Long.MIN_VALUE
        lastBurstNs = Long.MIN_VALUE
        hasExtraFrame = false
        expanded = false
    }

    fun limitForOffer(nowNs: Long, periodNs: Long, queued: Int, hostPtsUs: Long): Int {
        // The queue may drain between offers without the consumer ever polling an empty queue.
        if (queued == 0) hasExtraFrame = false
        val hostIntervalUs = hostPtsUs - lastHostUs
        val nominalUs = periodNs / 1000
        if (hostPtsUs < 0 || lastHostUs < 0 || hostIntervalUs !in (nominalUs / 4)..(4 * nominalUs)) {
            // Missing, repeated, restarted or wrapped timestamps invalidate all burst evidence.
            val limit = recoveryLimit(queued)
            reset()
            lastHostUs = hostPtsUs
            lastOfferNs = nowNs
            return limit
        }
        lastHostUs = hostPtsUs
        val interval = nowNs - lastOfferNs
        lastOfferNs = nowNs
        if (validIntervals < 3) {
            validIntervals++
            return BASE_LIMIT
        }
        // A gap already present in the sender timestamps does not indicate late delivery.
        if (interval >= periodNs + periodNs / 2 &&
            interval - hostIntervalUs * 1000 >= periodNs / 2
        ) {
            gapNs = nowNs
        }

        if (expanded && nowNs - lastBurstNs > RECOVERY_NS) {
            expanded = false
            lastBurstNs = Long.MIN_VALUE
            return recoveryLimit(queued)
        }

        // Count a group once, only when there is a real collision with the configured limit.
        if (queued >= BASE_LIMIT && interval in 0..periodNs / 2 &&
            gapNs != Long.MIN_VALUE && nowNs - gapNs <= 2 * periodNs
        ) {
            gapNs = Long.MIN_VALUE
            val emptyNs = lastEmptyNs
            if (expanded || (emptyNs != Long.MIN_VALUE && nowNs - emptyNs in 0..3 * periodNs)) {
                lastEmptyNs = Long.MIN_VALUE // Each empty poll can confirm at most one burst.
                if (!expanded && lastBurstNs != Long.MIN_VALUE && nowNs - lastBurstNs <= CONFIRM_NS) {
                    expanded = true
                    expansions++
                }
                lastBurstNs = nowNs
            }
        }
        if (expanded && queued >= BASE_LIMIT) hasExtraFrame = true
        return if (expanded) BASE_LIMIT + 1 else BASE_LIMIT
    }

    private fun recoveryLimit(queued: Int): Int {
        val limit = if (hasExtraFrame) minOf(queued, BASE_LIMIT) else BASE_LIMIT
        hasExtraFrame = false
        return limit
    }

    companion object {
        private const val BASE_LIMIT = 2
        private const val CONFIRM_NS = 1_000_000_000L
        private const val RECOVERY_NS = 2_000_000_000L

        fun baseLimit(setting: Int): Int = if (setting == 0) BASE_LIMIT else setting.coerceIn(1, 5)

        fun forSetting(setting: Int, preciseSync: Boolean): PreciseSyncBurstQueue? =
            if (setting == 0 && preciseSync) PreciseSyncBurstQueue() else null
    }
}
