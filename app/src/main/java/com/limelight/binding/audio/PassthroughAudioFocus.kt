package com.limelight.binding.audio

/** Coordinates audio focus callbacks with the single writer of an encoded track. */
internal class PassthroughAudioFocus(
    private val pauseAndFlush: () -> Unit,
    private val resumeAtPacketBoundary: () -> Unit
) {
    private class Playback(val muted: Boolean)

    @Volatile
    private var playback = Playback(muted = false)
    private var writerPlayback = playback

    @Synchronized
    fun setMuted(muted: Boolean) {
        if (playback.muted == muted) return
        playback = Playback(muted)
        if (muted) pauseAndFlush()
    }

    // Called only by the audio writer. Resume here so an in-flight blocking
    // write can return before the buffer is flushed and the next packet starts.
    fun prepareWrite(): Boolean {
        val current = playback
        if (current.muted) return false
        if (current !== writerPlayback) {
            synchronized(this) {
                if (current !== playback) return false
                resumeAtPacketBoundary()
                writerPlayback = current
            }
        }
        return true
    }

    fun canWrite(): Boolean = playback === writerPlayback
}
