package com.limelight.binding.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM coverage for the state machine used by the stream audio-focus
 * controller. Android AudioManager callbacks are deliberately kept out of
 * these tests so callback ordering can be exercised deterministically.
 */
class AudioFocusStateTest {
    @Test
    fun startsMutedUntilFocusRequestIsGranted() {
        val state = AudioFocusState()

        assertTrue(state.isMuted)
        state.onRequestGranted()
        assertFalse(state.isMuted)
    }

    @Test
    fun requestGrantedOnlyUnmutesThePendingState() {
        val state = AudioFocusState()
        state.onTransientLoss()

        state.onRequestGranted()

        assertTrue(state.isMuted)
    }

    @Test
    fun transientLossMutesAndGainRestoresAudio() {
        val state = AudioFocusState()
        state.onRequestGranted()

        state.onTransientLoss()
        assertTrue(state.isMuted)

        state.onGain()
        assertFalse(state.isMuted)
    }

    @Test
    fun repeatedTransientLossRemainsMuted() {
        val state = AudioFocusState()
        state.onRequestGranted()

        state.onTransientLoss()
        state.onTransientLoss()

        assertTrue(state.isMuted)
    }

    @Test
    fun gainAfterTransientLossCanRestoreBeforeRequestSuccessCallback() {
        val state = AudioFocusState()

        state.onTransientLoss()
        state.onGain()

        assertFalse(state.isMuted)
    }

    @Test
    fun permanentLossStaysMutedUntilReset() {
        val state = AudioFocusState()
        state.onRequestGranted()

        state.onPermanentLoss()
        state.onGain()

        assertTrue(state.isMuted)

        state.reset()
        assertTrue(state.isMuted)
        state.onRequestGranted()
        assertFalse(state.isMuted)
    }

    @Test
    fun gainInPendingStateIsIgnored() {
        val state = AudioFocusState()

        state.onGain()

        assertTrue(state.isMuted)
    }

    @Test
    fun gainAfterResetIsIgnoredUntilFocusIsGrantedAgain() {
        val state = AudioFocusState()
        state.onRequestGranted()
        state.reset()

        state.onGain()

        assertTrue(state.isMuted)
    }

    @Test
    fun delayedFocusRequestStaysMutedUntilGain() {
        val state = AudioFocusState()

        state.onRequestDelayed()
        assertTrue(state.isMuted)

        state.onGain()
        assertFalse(state.isMuted)
    }
}
