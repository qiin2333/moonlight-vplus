package com.limelight.binding.video

/** One UI-thread producer and one pacing-thread consumer. Neither retains the other's scratch. */
internal class FrameTimelines {
    @Volatile var last60HzNs = 0L
        private set
    @Volatile private var published = LongArray(0)
    private var local = LongArray(0)

    val available get() = published.isNotEmpty()

    @Synchronized
    fun clear() {
        last60HzNs = 0L
        published = LongArray(0)
    }

    @Synchronized
    fun publish(times: LongArray, count: Int, now: Long) {
        val period = if (count >= 2) times[3] - times[1] else 0L
        last60HzNs = if (period in 16_000_000L..17_000_000L) now else 0L
        val size = if (PreciseSyncTimeline.supported(period)) count * 2 else 0
        if (published.size != size) published = LongArray(size)
        times.copyInto(published, endIndex = size)
    }

    // Never hold the publication lock while planning, waiting or calling MediaCodec.
    @Synchronized
    fun snapshot(): LongArray {
        if (local.size != published.size) local = LongArray(published.size)
        return published.copyInto(local)
    }
}
