package com.limelight.binding.audio

/** Playback permission for one stream's audio focus request. */
internal class AudioFocusState {
    private enum class State { REQUESTING, FOCUSED, WAITING_FOR_GAIN, LOST }

    private var state = State.REQUESTING
    val isMuted: Boolean get() = state != State.FOCUSED

    fun onRequestGranted() {
        if (state == State.REQUESTING) state = State.FOCUSED
    }

    fun onRequestDelayed() {
        if (state == State.REQUESTING) state = State.WAITING_FOR_GAIN
    }

    fun onTransientLoss() {
        if (state != State.LOST) state = State.WAITING_FOR_GAIN
    }

    fun onGain() {
        if (state == State.WAITING_FOR_GAIN) state = State.FOCUSED
    }

    fun onPermanentLoss() {
        state = State.LOST
    }

    fun reset() {
        state = State.REQUESTING
    }
}
