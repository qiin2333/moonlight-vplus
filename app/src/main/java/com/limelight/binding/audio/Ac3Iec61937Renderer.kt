package com.limelight.binding.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import com.limelight.LimeLog
import com.limelight.nvstream.av.audio.AudioRenderer
import com.limelight.nvstream.jni.MoonBridge

/** Opt-in AC3 carrier for devices whose raw ENCODING_AC3 route decodes to PCM. */
class Ac3Iec61937Renderer(private val encodedBufferBytes: Int) : AudioRenderer {
    private var track: AudioTrack? = null
    private var trackAudioAttributes: AudioAttributes? = null
    private var audioFocus: PassthroughAudioFocus? = null
    private val packetizer = Ac3Iec61937Packetizer()
    private var failed = false
    override val focusAudioAttributes: AudioAttributes?
        get() = trackAudioAttributes

    private val sink = Ac3Iec61937Packetizer.Sink { words ->
        val focus = audioFocus ?: return@Sink
        val output = track ?: throw IllegalStateException("IEC61937 track is closed")
        var offset = 0
        while (offset < words.size && focus.canWrite()) {
            // The API 1 short[] overload is blocking, matching WRITE_BLOCKING.
            val written = output.write(words, offset, words.size - offset)
            if (!focus.canWrite()) return@Sink
            check(written > 0) { "IEC61937 AudioTrack.write returned $written" }
            offset += written
        }
    }

    override fun setup(audioConfiguration: MoonBridge.AudioConfiguration, sampleRate: Int,
                       samplesPerFrame: Int, codec: Int, bitrate: Int): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N ||
            codec != MoonBridge.AUDIO_CODEC_AC3 || sampleRate != 48000 ||
            audioConfiguration.channelCount !in 1..6) {
            LimeLog.severe("IEC61937 compatibility mode requires Android 7+, 48 kHz AC3, 1-6 channels")
            return -1
        }
        cleanup()
        failed = false
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        trackAudioAttributes = attributes
        return try {
            val mask = AudioFormat.CHANNEL_OUT_STEREO // carrier, NOT content layout
            val min = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_IEC61937)
            check(min > 0) { "IEC61937 unsupported on this route (min=$min)" }
            // Preferences are encoded bytes. Convert to whole 32 ms carrier bursts.
            val frameBytes = if (bitrate > 0) (bitrate.toLong() * Ac3Iec61937Packetizer.SAMPLES_PER_FRAME / sampleRate / 8).coerceIn(128, 2560).toInt() else 2560
            val preferredBursts = ((encodedBufferBytes.coerceAtLeast(0).toLong() + frameBytes - 1) / frameBytes).coerceIn(4, 16).toInt()
            val minBursts = (min.toLong() + Ac3Iec61937Packetizer.BURST_BYTES - 1) / Ac3Iec61937Packetizer.BURST_BYTES
            val buffer = maxOf(preferredBursts.toLong(), minBursts) * Ac3Iec61937Packetizer.BURST_BYTES
            check(buffer <= Int.MAX_VALUE)
            val builder = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_IEC61937)
                    .setSampleRate(sampleRate).setChannelMask(mask).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(buffer.toInt())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            track = builder.build()
            check(track!!.state == AudioTrack.STATE_INITIALIZED)
            val output = track!!
            output.pause()
            output.flush()
            output.play()
            audioFocus = PassthroughAudioFocus(
                pauseAndFlush = { output.pause(); output.flush() },
                resumeAtPacketBoundary = {
                    packetizer.reset()
                    output.flush()
                    output.play()
                }
            )
            LimeLog.info("Ac3Iec61937Renderer: 48 kHz AC3 ${audioConfiguration.channelCount}ch; IEC61937 stereo carrier, buffer=$buffer bytes (${buffer / 192} ms)")
            0
        } catch (e: Exception) {
            LimeLog.severe("IEC61937 setup failed: ${e.message}; select raw AC3 to revert")
            cleanup()
            -2
        }
    }

    override fun start() {}
    override fun playDecodedAudio(audioData: ShortArray) {}
    override fun playEncodedAudio(audioData: ByteArray, length: Int) {
        if (failed) return
        val focus = audioFocus ?: return
        try {
            if (!focus.prepareWrite()) return
            packetizer.append(audioData, length, sink)
        } catch (e: Exception) {
            if (!focus.canWrite()) return
            // Do not resume halfway through a burst or silently switch to lossy PCM.
            failed = true
            LimeLog.severe("IEC61937 stopped: ${e.message}; reconnect or select raw AC3")
            stop()
        }
    }

    override fun setFocusMuted(muted: Boolean) {
        try {
            audioFocus?.setMuted(muted)
        } catch (e: Exception) {
            LimeLog.warning("Ac3Iec61937Renderer: failed to apply audio focus mute: ${e.message}")
        }
    }

    override fun stop() {
        setFocusMuted(true)
    }
    override fun cleanup() {
        stop()
        packetizer.reset()
        try { track?.release() } catch (_: Exception) {}
        track = null
        audioFocus = null
        trackAudioAttributes = null
    }
}
