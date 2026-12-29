package com.limelight.binding.audio

import android.annotation.TargetApi
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.limelight.LimeLog

/** Owns the system audio focus request for the lifetime of the stream's audio. */
internal class StreamingAudioFocus(private val context: Context) {
    // The native stream thread requests/releases focus, and Android delivers
    // focus changes on the main thread. Serialize them and reject old callbacks.
    private val state = AudioFocusState()
    private var session: Session? = null

    private class Session(val setMuted: (Boolean) -> Unit) {
        var abandon: (() -> Unit)? = null
    }

    @Synchronized
    fun start(attributes: AudioAttributes, setMuted: (Boolean) -> Unit) {
        if (session != null) return
        val current = Session(setMuted)
        session = current
        val listener = AudioManager.OnAudioFocusChangeListener { onFocusChange(current, it) }
        val result = try {
            val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (manager == null) {
                AudioManager.AUDIOFOCUS_REQUEST_FAILED
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                requestFocus(manager, attributes, listener, current)
            } else {
                requestLegacyFocus(manager, listener, current)
            }
        } catch (e: RuntimeException) {
            LimeLog.warning("Audio focus request failed: ${e.message}")
            AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }

        when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> state.onRequestGranted()
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> state.onRequestDelayed()
            else -> {
                state.onPermanentLoss()
                abandon(current)
                LimeLog.warning("Audio focus unavailable; stream audio remains muted")
            }
        }
        current.setMuted(state.isMuted)
    }

    @TargetApi(Build.VERSION_CODES.O)
    private fun requestFocus(
        manager: AudioManager,
        attributes: AudioAttributes,
        listener: AudioManager.OnAudioFocusChangeListener,
        current: Session
    ): Int {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper()))
            .build()
        current.abandon = { manager.abandonAudioFocusRequest(request) }
        return manager.requestAudioFocus(request)
    }

    @Suppress("DEPRECATION")
    private fun requestLegacyFocus(
        manager: AudioManager,
        listener: AudioManager.OnAudioFocusChangeListener,
        current: Session
    ): Int {
        current.abandon = { manager.abandonAudioFocus(listener) }
        return manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
    }

    @Synchronized
    private fun onFocusChange(current: Session, change: Int) {
        if (session !== current) return

        val wasMuted = state.isMuted
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> state.onGain()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> state.onTransientLoss()
            AudioManager.AUDIOFOCUS_LOSS -> state.onPermanentLoss()
        }
        if (state.isMuted != wasMuted) {
            current.setMuted(state.isMuted)
            LimeLog.info("Audio focus changed ($change); stream audio muted=${state.isMuted}")
        }
        if (change == AudioManager.AUDIOFOCUS_LOSS) abandon(current)
    }

    @Synchronized
    fun stop() {
        val current = session ?: return
        session = null
        state.reset()
        abandon(current)
    }

    private fun abandon(current: Session) {
        val release = current.abandon ?: return
        current.abandon = null
        try {
            release()
        } catch (e: RuntimeException) {
            LimeLog.warning("Audio focus release failed: ${e.message}")
        }
    }
}
