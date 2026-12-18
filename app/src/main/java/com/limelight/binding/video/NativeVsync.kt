package com.limelight.binding.video

import androidx.annotation.Keep
import androidx.annotation.RequiresApi

/** One registration per stream. The native callback owns this listener until it stops reposting. */
@Keep
@RequiresApi(33)
internal class NativeVsync(
    private val stopped: () -> Boolean,
    private val timelines: FrameTimelines,
    private val fallback: () -> Unit,
) {
    private val scratch = LongArray(128)

    private external fun start(buffer: LongArray): Boolean

    fun observe() {
        val started = try {
            start(scratch)
        } catch (_: LinkageError) {
            false
        }
        if (!started) fallback()
    }

    private fun publish(count: Int): Boolean {
        if (stopped()) return false
        if (count == 0) {
            fallback()
            return false
        }
        timelines.publish(scratch, count, System.nanoTime())
        return true
    }
}
