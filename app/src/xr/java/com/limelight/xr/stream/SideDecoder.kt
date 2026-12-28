package com.limelight.xr.stream

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.limelight.nvstream.av.video.VideoDecoderRenderer
import com.limelight.nvstream.jni.MoonBridge
import kotlin.concurrent.thread

/** Only the auxiliary process uses this SDR AVC path. Decode all reference frames,
 * throttle presentation before the Surface queue so stale buffers cannot block GL. */
internal class SideDecoder(private val output: Surface, private val failed: () -> Unit) : VideoDecoderRenderer() {
    @Volatile var fps = 24
    @Volatile private var running = false
    private var codec: MediaCodec? = null
    private var drain: Thread? = null
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null

    override fun setup(format: Int, width: Int, height: Int, redrawRate: Int): Int {
        if (format != MoonBridge.VIDEO_FORMAT_H264) return -1
        return try {
            val config = MediaFormat.createVideoFormat("video/avc", width, height)
            config.setInteger(MediaFormat.KEY_PRIORITY, 1)
            val decoder = MediaCodec.createDecoderByType("video/avc")
            codec = decoder
            decoder.configure(config, output, null, 0)
            decoder.start()
            0
        } catch (e: Exception) {
            cleanup()
            -1
        }
    }

    override fun start() {
        val decoder = checkNotNull(codec)
        running = true
        drain = thread(name = "XR-SideOutput") {
            val info = MediaCodec.BufferInfo()
            var last = 0L
            try {
                while (running) {
                    val index = decoder.dequeueOutputBuffer(info, 10000)
                    if (index < 0) continue
                    val now = System.nanoTime()
                    val show = now - last >= 1_000_000_000L / fps - 2_000_000L
                    decoder.releaseOutputBuffer(index, show)
                    if (show) last = now
                }
            } catch (e: Exception) {
                if (running) failed()
            }
        }
    }

    override fun submitDecodeUnit(
        decodeUnitData: ByteArray, decodeUnitLength: Int, decodeUnitType: Int,
        frameNumber: Int, frameType: Int, frameHostProcessingLatency: Char,
        receiveTimeUs: Long, enqueueTimeUs: Long, hostPresentationTimeUs: Long, hasSenderTimestamp: Boolean
    ): Int {
        try {
            when (decodeUnitType) {
                MoonBridge.BUFFER_TYPE_SPS -> sps = decodeUnitData.copyOf(decodeUnitLength)
                MoonBridge.BUFFER_TYPE_PPS -> pps = decodeUnitData.copyOf(decodeUnitLength)
                MoonBridge.BUFFER_TYPE_PICDATA -> {
                    val decoder = codec ?: return MoonBridge.DR_NEED_IDR
                    val index = decoder.dequeueInputBuffer(20000)
                    if (index < 0) return MoonBridge.DR_NEED_IDR
                    val buffer = checkNotNull(decoder.getInputBuffer(index))
                    sps?.let { buffer.put(it) }
                    pps?.let { buffer.put(it) }
                    sps = null
                    pps = null
                    buffer.put(decodeUnitData, 0, decodeUnitLength)
                    decoder.queueInputBuffer(index, 0, buffer.position(), System.nanoTime() / 1000, 0)
                }
            }
            return MoonBridge.DR_OK
        } catch (e: Exception) {
            if (running) failed()
            return MoonBridge.DR_NEED_IDR
        }
    }

    override fun stop() {
        running = false
        drain?.join()
        drain = null
    }
    override fun cleanup() {
        stop()
        codec?.release()
        codec = null
    }
    override fun getCapabilities() = 0
    override fun setHdrMode(enabled: Boolean, hdrMetadata: ByteArray?) {}
}
