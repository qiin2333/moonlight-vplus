package com.limelight.binding.video

import android.os.SystemClock

/** P99 frame interval over a rolling window. Never mix timestamps from different sources. */
class FrameIntervalTracker(private val capacity: Int = 600) {
    private val submitted = Window(capacity)
    private var rendered: Window? = null
    private var recovering = false

    private companion object {
        const val FEEDBACK_TIMEOUT_NS = 250_000_000L
        const val MIN_INTERVALS = 10
    }

    @Synchronized
    fun recordFrame() = submitted.append(SystemClock.uptimeMillis() * 1_000_000L)

    @Synchronized
    fun recordTarget(targetNs: Long, nowNs: Long = System.nanoTime()) {
        submitted.append(targetNs)
        val last = rendered?.last ?: return
        if (last != 0L && nowNs - last > FEEDBACK_TIMEOUT_NS) invalidateFeedback()
    }

    // Some codecs echo the future release timestamp. Allow a small lead.
    @Synchronized
    fun recordRendered(renderNs: Long, nowNs: Long = System.nanoTime()) {
        val window = rendered ?: Window(capacity).also { rendered = it }
        if (renderNs <= window.last ||
            renderNs !in (nowNs - FEEDBACK_TIMEOUT_NS)..(nowNs + FEEDBACK_TIMEOUT_NS)
        ) {
            invalidateFeedback()
            return
        }
        if (window.last == 0L && submitted.count >= MIN_INTERVALS) recovering = true
        window.append(renderNs)
        if (window.count == capacity) recovering = false
    }

    // A short replacement window overweights isolated stalls. Keep the warm target
    // window until we have a full set of consecutive feedback samples again.
    private fun invalidateFeedback() {
        rendered?.clear()
        recovering = true
    }

    fun getOnePercentLowFps(): Float {
        val snapshot = synchronized(this) {
            val window = rendered?.takeIf { !recovering && it.count >= MIN_INTERVALS } ?: submitted
            if (window.count < MIN_INTERVALS) return 0f
            window.intervals.copyOf(window.count)
        }
        snapshot.sort()
        val p99 = snapshot[(snapshot.size * 0.99).toInt()]
        return if (p99 > 0f) 1000f / p99 else 0f
    }

    @Synchronized
    fun clear() {
        submitted.clear()
        rendered?.clear()
        recovering = false
    }

    private class Window(capacity: Int) {
        val intervals = FloatArray(capacity)
        var count = 0
        var last = 0L
        private var index = 0

        fun append(now: Long) {
            if (now <= last) return
            if (last != 0L) {
                intervals[index] = (now - last) / 1_000_000f
                index = (index + 1) % intervals.size
                if (count < intervals.size) count++
            }
            last = now
        }

        fun clear() {
            count = 0
            index = 0
            last = 0L
        }
    }
}
