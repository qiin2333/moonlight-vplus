package com.limelight.binding.video

import com.limelight.R
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodec.BufferInfo
import android.media.MediaCodec.CodecException
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import com.limelight.BuildConfig
import com.limelight.LimeLog
import com.limelight.framegen.FramegenInterceptor
import com.limelight.nvstream.HdrModePolicy
import com.limelight.nvstream.PyrowaveDynamicHdrPolicy
import com.limelight.nvstream.ColorRangePolicy
import com.limelight.nvstream.av.video.VideoDecoderRenderer
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.PreferenceConfiguration
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MediaCodecDecoderRenderer(
    activity: Activity,
    private val prefs: PreferenceConfiguration,
    private val crashListener: CrashListener,
    private val consecutiveCrashCount: Int,
    meteredData: Boolean,
    private var requestedHdr: Boolean,
    initialHdr10PlusRequested: Boolean,
    private val glRenderer: String,
    private val perfListener: PerfOverlayListener,
    private val pyrowaveFailureListener: (String) -> Unit,
) : VideoDecoderRenderer() {

    companion object {
        private const val USE_FRAME_RENDER_TIME = true
        private const val FRAME_RENDER_TIME_ONLY = USE_FRAME_RENDER_TIME && false

        private const val CR_MAX_TRIES = 10
        private const val CR_RECOVERY_TYPE_NONE = 0
        private const val CR_RECOVERY_TYPE_FLUSH = 1
        private const val CR_RECOVERY_TYPE_RESTART = 2
        private const val CR_RECOVERY_TYPE_RESET = 3
        // Terminal state for a decoder retired by pause or stop.
        private const val CR_RECOVERY_TYPE_STOPPED = 4
        private const val MAX_DECODER_CONFIGURATION_TRIES = 8

        // Dolby Vision Profile 8 (DvheSt). Deliberately NOT DvheDtb, which is
        // Profile 7.
        @SuppressLint("InlinedApi")
        private const val DV_PROFILE_DVHE_ST =
            MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheSt
        private const val DV_COLOR_MODE_KEY = "feature-oplus-dolby-vision-color-mode"
        // Each thread that touches the MediaCodec object or any associated buffers must have a flag
        // here and must call doCodecRecoveryIfRequired() on a regular basis.
        private const val CR_FLAG_INPUT_THREAD = 0x1
        private const val CR_FLAG_RENDER_THREAD = 0x2
        const val CR_FLAG_CHOREOGRAPHER = 0x4
        private const val CR_FLAG_ALL = CR_FLAG_INPUT_THREAD or CR_FLAG_RENDER_THREAD or CR_FLAG_CHOREOGRAPHER

        private const val EXCEPTION_REPORT_DELAY_MS = 3000
        private const val FRAMEGEN_SURFACE_SWITCH_MAX_RETRIES = 20
        private const val FRAMEGEN_SURFACE_SWITCH_RETRY_DELAY_MS = 50L
        // Vendor codecs expose far fewer input buffers in practice. The generous fixed capacity
        // keeps the steady-state queue allocation-free without risking normal callback loss.
        private const val ASYNC_INPUT_BUFFER_QUEUE_CAPACITY = 256

    }

    // Used on versions < 5.0
    @Suppress("unused")
    private var legacyInputBuffers: Array<ByteBuffer>? = null

    private val avcDecoder: MediaCodecInfo?
    private val hevcDecoder: MediaCodecInfo?
    private val dolbyVisionDecoder: MediaCodecInfo?
    private val av1Decoder: MediaCodecInfo?

    private val vpsBuffers = ArrayList<ByteArray>()
    private val spsBuffers = ArrayList<ByteArray>()
    private val ppsBuffers = ArrayList<ByteArray>()
    private var submittedCsd = false
    private var currentHdrMetadata: ByteArray? = null
    private var pyrowaveTargetPeakNits = 500f
    private var pyrowaveNegotiatedDynamicHdr = MoonBridge.NEGOTIATED_DYNAMIC_HDR_NONE
    private var hdrDataSpace = 0 // Configured DataSpace for HDR content, re-applied after format changes

    @Volatile
    private var requiredInputBufferSize = 0

    private val context: Context = activity
    private val activity: Activity = activity
    @Volatile
    private var videoDecoder: MediaCodec? = null
    @Volatile
    private var dolbyVisionRoutingActive = false
    @Volatile
    private var dolbyVisionInputTrimActive = false
    private val loggedVendorParamsKeys = HashSet<String>()
    private var rendererThread: Thread? = null
    private var needsSpsBitstreamFixup = false
    private var isExynos4 = false
    private var adaptivePlayback = false
    private var directSubmit = false
    private var fusedIdrFrame = false
    private var constrainedHighProfile = false
    private var refFrameInvalidationAvc = false
    private var refFrameInvalidationHevc = false
    private var refFrameInvalidationAv1 = false
    private var requestedHdr10Plus = false
    private val hdr10PlusOutputObserver = Hdr10PlusOutputObserver()
    private val hdrProfileSelector = HdrDecoderProfileSelector(
        width = prefs.width,
        height = prefs.height,
        frameRate = prefs.fps,
        fullRange = prefs.fullRange,
    )
    private val hevcHdr10PlusFormatSupported by lazy {
        hdrProfileSelector.supportsHdr10PlusFormat(
            hevcDecoder,
            HdrDecoderProfileSelector.MIME_HEVC,
        )
    }
    private val av1Hdr10PlusFormatSupported by lazy {
        hdrProfileSelector.supportsHdr10PlusFormat(
            av1Decoder,
            HdrDecoderProfileSelector.MIME_AV1,
        )
    }
    private val hevcHdr10PlusEligible: Boolean
        get() = requestedHdr10Plus && hevcHdr10PlusFormatSupported
    private val av1Hdr10PlusEligible: Boolean
        get() = requestedHdr10Plus && av1Hdr10PlusFormatSupported
    private val optimalSlicesPerFrame: Byte
    private var refFrameInvalidationActive = false

    /**
     * 首帧解码完成后只触发一次的回调（线程不固定，调用方需自行切换 UI 线程）。
     * 用于让上层（progress overlay）在视频真正开始出画时再隐藏 loading，而不是凭
     * connectionStarted 这种连接级回调（首帧通常还没解码出来）。
     */
    @Volatile
    var firstFrameCallback: (() -> Unit)? = null

    private class PendingResolutionFrame(
        val tracker: ResolutionFrameTracker,
        val callback: (Int, Int) -> Unit
    )
    @Volatile private var pendingResolutionFrame: PendingResolutionFrame? = null

    fun awaitResolutionFrame(width: Int, height: Int, callback: (Int, Int) -> Unit) {
        pendingResolutionFrame = PendingResolutionFrame(ResolutionFrameTracker(width, height), callback)
    }

    fun cancelResolutionFrameWait() { pendingResolutionFrame = null }

    /** Encoded output geometry can differ from the host desktop reported on the control stream. */
    fun decodedOutputSize(): Pair<Int, Int>? {
        if (videoFormat == MoonBridge.VIDEO_FORMAT_PYROWAVE) return pyrowaveDecoder.lastPresentedSize
        return outputFormat?.decodedSize()
    }

    private fun MediaFormat.decodedSize(): Pair<Int, Int>? = try {
        val width = if (containsKey("crop-right") && containsKey("crop-left"))
            getInteger("crop-right") - getInteger("crop-left") + 1
        else getInteger(MediaFormat.KEY_WIDTH)
        val height = if (containsKey("crop-bottom") && containsKey("crop-top"))
            getInteger("crop-bottom") - getInteger("crop-top") + 1
        else getInteger(MediaFormat.KEY_HEIGHT)
        (width to height).takeIf { width > 0 && height > 0 }
    } catch (_: RuntimeException) { null }

    private fun recordResolutionOutput(codec: MediaCodec, index: Int, pts: Long) {
        val pending = pendingResolutionFrame ?: return
        try {
            val (width, height) = codec.getOutputFormat(index).decodedSize() ?: return
            pending.tracker.decoded(codec, pts, width, height)
        } catch (_: RuntimeException) {
            // A codec which cannot report output geometry uses the bounded reconnect fallback.
        }
    }

    private fun resolutionFramePresented(codec: MediaCodec, pts: Long) {
        val pending = pendingResolutionFrame ?: return
        if (codec === videoDecoder && pending.tracker.presented(codec, pts)) {
            if (pendingResolutionFrame === pending) pendingResolutionFrame = null
            pending.callback(pending.tracker.width, pending.tracker.height)
        }
    }
    @Volatile
    private var firstFrameDelivered = false
    @Volatile
    private var initialWidth = 0
    @Volatile
    private var initialHeight = 0
    private var videoFormat = 0
    private var renderTarget: SurfaceHolder? = null
    private val pyrowaveDecoder = PyrowaveDecoderSession(
        gpuNative = FramegenPyrowaveNativeApi,
        onFatalFailure = { reason -> failPyrowaveSession(reason) },
    )
    @Volatile
    private var pyrowavePreflightAvailable = false
    private var pyrowaveProbeConfigEpoch = -1L
    private val pyrowaveStopPosted = AtomicBoolean(false)

    private val pyrowaveDecoderActive: Boolean
        get() = pyrowaveDecoder.isActive
    /**
     * 阶段 3 framegen 注入点：非 null 时，MediaCodec.configure() 用该 Surface 替代
     * renderTarget.surface，把解码帧导向 ImageReader 而不是直接上屏。null 表示走原路径。
     * 仅在 decoder 未配置（[configureAndStartDecoder] 调用前）期间设置才生效；
     * 运行中切换需要先 [pauseProcessing] / [resumeProcessing]。
     */
    @Volatile
    var framegenSurface: Surface? = null
    @Volatile
    private var framegenOutputSwitchPending = false
    private val framegenOutputSwitchReady = AtomicBoolean(false)
    private val framegenOutputSwitchRequested = AtomicBoolean(false)
    private val framegenOutputSwitchRetryCount = AtomicInteger(0)
    @Volatile
    private var stopping = false
    private var reportedCrash = false
    private var foreground = true
    @Volatile
    private var isProcessingPaused = false
    private var needsIdrOnResume = false

    // Workers keep their generation across blocking calls. Extreme Resume starts a new
    // generation, so a retired worker cannot consume or cache its input buffers.
    private class CodecGeneration {
        // Retired pacing workers keep writing to their own generation after Extreme Resume.
        @Volatile var intervals = FrameIntervalTracker()
        val recoveryType = AtomicInteger(CR_RECOVERY_TYPE_NONE)
        val availableInputBuffers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ArrayBlockingQueue<Int>(ASYNC_INPUT_BUFFER_QUEUE_CAPACITY)
        } else null
        var nextInputBufferIndex = -1
        var nextInputBuffer: ByteBuffer? = null
    }

    @Volatile
    private var codecGeneration = CodecGeneration()
    private val codecRecoveryMonitor = Any()
    private var codecRecoveryThreadQuiescedFlags = 0
    private var codecRecoveryAttempts = 0

    private var inputFormat: MediaFormat? = null
    private var outputFormat: MediaFormat? = null
    private val stableOutputFormatTracker = StableOutputFormatTracker()
    private var configuredFormat: MediaFormat? = null
    private val decoderConfigurationLock = Any()
    private val decoderConfigurationTracker = DecoderConfigurationTracker()
    @Volatile
    private var decoderConfigurationDirty = false

    private var initialException: RendererException? = null
    private var initialExceptionTimestamp: Long = 0

    private val activeWindowVideoStats = VideoStats()
    private val lastWindowVideoStats = VideoStats()
    private val globalVideoStats = VideoStats()

    private var lastTimestampUs: Long = 0
    private var lastFrameNumber = 0
    private var pyrowavePendingDiscardedFrames = 0
    private var refreshRate = 0

    // Fixed primitive ring: local codec PTS -> enqueue time and host cadence PTS.
    // This metadata is bounded by codec in-flight buffers and accessed across input/output threads.
    private val frameTimestampTracker = FrameTimestampTracker()

    // 本地单调 timestampUs(送入 MediaCodec 的 PTS) -> host 节奏 PTS(presentationTimeUs, 微秒)
    // host PTS 源自主机捕获时刻(见 common-c RtpVideoQueue.c: packet->timestamp * 1000 / PTS_DIVISOR)，
    // 是三端同源的呈现节奏基准。之前在 JNI 边界被丢弃，现打通供 host-cadence pacing 使用。
    // ---- host-cadence 去抖呈现时钟(alpha-beta / PI 时钟恢复，移植自鸿蒙 native_render，已离线仿真验证) ----
    // 默认关闭：置 true 前，全部走原有 pacing，行为零变化。开启后在偏平滑档用 host PTS 复现主机出帧节奏，
    // 消除"本地 vsync 网格 vs 主机节奏"错拍造成的微判抖；代价是自适应缓冲延迟(净 LAN≈1ms，抖动网络更大)。
    // TODO(on-device): 接入设置项/按网络自适应开启，并在真机上标定 Kp/Ki/cushion。
    private val useHostCadencePacing = false
    // Both codec paths can check the sender cadence for bursts. Host-timed presentation
    // itself is supported only by the async output path.
    private val needsHostPtsMapping: Boolean
        get() = framePacingController.burstBufferEnabled ||
            (asyncModeEnabled && (useHostCadencePacing || framePacingController.isHostCadencePreciseSyncActive()))
    // 直渲染档(MAX_SMOOTHNESS/CAP_FPS)无 vsync snap 兜底：一帧迟到即可见 hitch，故用较大 cushion
    // (3×MAD, floor 1ms)覆盖抖动分布。PRECISE_SYNC 路径(有 snap)将另建低 cushion 实例。
    private val hostCadenceClock =
        HostCadenceClock(cushionMul = 3.0, cushionFloorNs = 1_000_000L, enableDebugStats = BuildConfig.DEBUG)

    // Frame pacing and performance management (extracted)
    @Volatile private var framePacingController: FramePacingController
    private val perfBoostManager: PerformanceBoostManager

    // H.264 SPS patching (extracted)
    private var spsPatcher: SpsPatcher? = null

    // Async codec mode (API 30+): eliminates polling overhead for input/output buffers
    private var asyncModeEnabled = false
    private var codecCallbackThread: HandlerThread? = null
    private var codecCallbackHandler: Handler? = null

    // LinearBlock zero-copy input (API 30+)
    private var linearBlockEnabled = false
    private var codecNameArray: Array<String>? = null

    private var numSpsIn = 0
    private var numPpsIn = 0
    private var numVpsIn = 0
    private var numFramesIn = 0
    private var numFramesOut = 0

    private fun findAvcDecoder(): MediaCodecInfo? {
        var decoder = MediaCodecHelper.findProbableSafeDecoder("video/avc", MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
        if (decoder == null) {
            decoder = MediaCodecHelper.findFirstDecoder("video/avc")
        }
        return decoder
    }

    private fun decoderCanMeetPerformancePoint(caps: MediaCodecInfo.VideoCapabilities, prefs: PreferenceConfiguration): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val targetPerfPoint = MediaCodecInfo.VideoCapabilities.PerformancePoint(prefs.width, prefs.height, prefs.fps)
            val perfPoints = caps.supportedPerformancePoints
            if (perfPoints != null) {
                for (perfPoint in perfPoints) {
                    // If we find a performance point that covers our target, we're good to go
                    if (perfPoint.covers(targetPerfPoint)) {
                        return true
                    }
                }

                // We had performance point data but none met the specified streaming settings
                return false
            }

            // Fall-through to try the Android M API if there's no performance point data
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                // We'll ask the decoder what it can do for us at this resolution and see if our
                // requested frame rate falls below or inside the range of achievable frame rates.
                val fpsRange = caps.getAchievableFrameRatesFor(prefs.width, prefs.height)
                if (fpsRange != null) {
                    return prefs.fps <= fpsRange.upper
                }

                // Fall-through to try the Android L API if there's no performance point data
            } catch (e: IllegalArgumentException) {
                // Video size not supported at any frame rate
                return false
            }
        }

        // As a last resort, we will use areSizeAndRateSupported() which is explicitly NOT a
        // performance metric, but it can work at least for the purpose of determining if
        // the codec is going to die when given a stream with the specified settings.
        return caps.areSizeAndRateSupported(prefs.width, prefs.height, prefs.fps.toDouble())
    }

    private fun decoderCanMeetPerformancePointWithHevcAndNotAvc(
        hevcDecoderInfo: MediaCodecInfo,
        avcDecoderInfo: MediaCodecInfo,
        prefs: PreferenceConfiguration
    ): Boolean {
        val avcCaps = avcDecoderInfo.getCapabilitiesForType("video/avc").videoCapabilities ?: return false
        val hevcCaps = hevcDecoderInfo.getCapabilitiesForType("video/hevc").videoCapabilities ?: return false
        return !decoderCanMeetPerformancePoint(avcCaps, prefs) && decoderCanMeetPerformancePoint(hevcCaps, prefs)
    }

    private fun decoderCanMeetPerformancePointWithAv1AndNotHevc(
        av1DecoderInfo: MediaCodecInfo,
        hevcDecoderInfo: MediaCodecInfo,
        prefs: PreferenceConfiguration
    ): Boolean {
        val av1Caps = av1DecoderInfo.getCapabilitiesForType("video/av01").videoCapabilities ?: return false
        val hevcCaps = hevcDecoderInfo.getCapabilitiesForType("video/hevc").videoCapabilities ?: return false
        return !decoderCanMeetPerformancePoint(hevcCaps, prefs) && decoderCanMeetPerformancePoint(av1Caps, prefs)
    }

    private fun decoderCanMeetPerformancePointWithAv1AndNotAvc(
        av1DecoderInfo: MediaCodecInfo,
        avcDecoderInfo: MediaCodecInfo,
        prefs: PreferenceConfiguration
    ): Boolean {
        val avcCaps = avcDecoderInfo.getCapabilitiesForType("video/avc").videoCapabilities ?: return false
        val av1Caps = av1DecoderInfo.getCapabilitiesForType("video/av01").videoCapabilities ?: return false
        return !decoderCanMeetPerformancePoint(avcCaps, prefs) && decoderCanMeetPerformancePoint(av1Caps, prefs)
    }

    private fun findHevcDecoder(prefs: PreferenceConfiguration, meteredNetwork: Boolean, requestedHdr: Boolean): MediaCodecInfo? {
        // Don't return anything if H.264 is forced
        if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_H264) {
            return null
        }

        // In auto mode, we should still prepare HEVC as a fallback even if AV1 is available
        // The server will negotiate the final codec choice based on what it supports
        if (prefs.videoFormat == PreferenceConfiguration.FormatOption.AUTO) {
            val av1DecoderInfo = MediaCodecHelper.findProbableSafeDecoder("video/av01", -1)
            if (av1DecoderInfo != null && MediaCodecHelper.isDecoderWhitelistedForAv1(av1DecoderInfo)) {
                LimeLog.info("AV1 decoder available in auto mode, but still preparing HEVC as fallback")
                // Continue to prepare HEVC decoder instead of returning null
            }
        }

        // We don't try the first HEVC decoder. We'd rather fall back to hardware accelerated AVC instead
        //
        // We need HEVC Main profile, so we could pass that constant to findProbableSafeDecoder, however
        // some decoders (at least Qualcomm's Snapdragon 805) don't properly report support
        // for even required levels of HEVC.
        val hevcDecoderInfo = MediaCodecHelper.findProbableSafeDecoder("video/hevc", -1)
        if (hevcDecoderInfo != null) {
            if (!MediaCodecHelper.decoderIsWhitelistedForHevc(hevcDecoderInfo)) {
                LimeLog.info("Found HEVC decoder, but it's not whitelisted - " + hevcDecoderInfo.name)

                // Force HEVC enabled if the user asked for it
                if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_HEVC) {
                    LimeLog.info("Forcing HEVC enabled despite non-whitelisted decoder")
                }
                // HDR implies HEVC forced on, since HEVCMain10HDR10 is required for HDR.
                else if (requestedHdr) {
                    LimeLog.info("Forcing HEVC enabled for HDR streaming")
                }
                // > 4K streaming also requires HEVC, so force it on there too.
                else if (prefs.width > 4096 || prefs.height > 4096) {
                    LimeLog.info("Forcing HEVC enabled for over 4K streaming")
                }
                // Use HEVC if the H.264 decoder is unable to meet the performance point
                else if (avcDecoder != null && decoderCanMeetPerformancePointWithHevcAndNotAvc(hevcDecoderInfo, avcDecoder, prefs)) {
                    LimeLog.info("Using non-whitelisted HEVC decoder to meet performance point")
                } else {
                    return null
                }
            }
        }

        return hevcDecoderInfo
    }

    private fun findAv1Decoder(prefs: PreferenceConfiguration): MediaCodecInfo? {
        // Use AV1 if explicitly requested or in auto mode
        if (prefs.videoFormat != PreferenceConfiguration.FormatOption.FORCE_AV1 &&
            prefs.videoFormat != PreferenceConfiguration.FormatOption.AUTO
        ) {
            return null
        }

        val decoderInfo = MediaCodecHelper.findProbableSafeDecoder("video/av01", -1)
        if (decoderInfo != null) {
            if (!MediaCodecHelper.isDecoderWhitelistedForAv1(decoderInfo)) {
                LimeLog.info("Found AV1 decoder, but it's not whitelisted - " + decoderInfo.name)

                // Force AV1 enabled if the user asked for it
                if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_AV1) {
                    LimeLog.info("Forcing AV1 enabled despite non-whitelisted decoder")
                }
                // Use AV1 if the HEVC decoder is unable to meet the performance point
                else if (hevcDecoder != null && decoderCanMeetPerformancePointWithAv1AndNotHevc(decoderInfo, hevcDecoder, prefs)) {
                    LimeLog.info("Using non-whitelisted AV1 decoder to meet performance point")
                }
                // Use AV1 if the H.264 decoder is unable to meet the performance point and we have no HEVC decoder
                else if (hevcDecoder == null && avcDecoder != null && decoderCanMeetPerformancePointWithAv1AndNotAvc(decoderInfo, avcDecoder!!, prefs)) {
                    LimeLog.info("Using non-whitelisted AV1 decoder to meet performance point")
                } else {
                    return null
                }
            }
        }

        return decoderInfo
    }

    fun isPyrowaveSupported(width: Int, height: Int, hdrMode: Int = pyrowaveHdrMode()): Boolean {
        // The Vulkan/Surface decoder lives in the arm64-only framegen
        // library; FramegenInterceptor reports it unavailable on 32-bit
        // devices. Every packaged ABI carries libpyrowave-shared.so, so SDR
        // streams can still use the CPU staging bridge there.
        val currentEpoch = FramegenInterceptor.getVulkanDriverConfigEpoch()
        if (currentEpoch != pyrowaveProbeConfigEpoch) {
            pyrowaveProbeConfigEpoch = currentEpoch
            pyrowavePreflightAvailable = false
        }
        val gpuAvailable = FramegenInterceptor.isPyrowaveAvailableFor(width, height, hdrMode)
        // HDR has no safe CPU fallback. SDR can use the CPU bring-up path on
        // devices without the Vulkan Surface library.
        return gpuAvailable || (hdrMode == 0 && MoonBridge.pyrowaveIsAvailableFor(width, height))
    }

    override fun canInitializePyrowave(width: Int, height: Int, hdrMode: Int, fullRange: Boolean): Boolean {
        val surface = renderTarget?.surface
        return surface != null && surface.isValid &&
            isPyrowaveSupported(width, height, hdrMode) &&
            pyrowaveDecoder.canCreate(width, height, hdrMode, fullRange,
                dynamicHdrFormat = if (hdrMode != 0) PyrowaveDynamicHdrPolicy.formatForSelection(prefs.hdrMode) else 0,
                targetPeakNits = pyrowaveTargetPeakNits)
    }

    override fun setPyrowavePreflightResult(available: Boolean) {
        pyrowavePreflightAvailable = available
    }

    private fun pyrowaveHdrMode(): Int =
        if (requestedHdr) HdrModePolicy.toProtocolMode(prefs.hdrMode) else 0

    fun setPyrowaveTargetPeak(peakNits: Float) {
        if (peakNits.isFinite() && peakNits in 1f..10000f) pyrowaveTargetPeakNits = peakNits
    }

    fun setPyrowaveFramegenEnabled(enabled: Boolean): Boolean =
        pyrowaveDecoder.setFramegenEnabled(enabled)

    fun isPyrowaveActive(): Boolean = pyrowaveDecoderActive

    fun isPyrowaveNativeVividActive(): Boolean {
        val hdr = pyrowaveHdrMode()
        return hdr != 0 && PyrowaveDynamicHdrPolicy.formatForSelection(prefs.hdrMode).let {
            it == MoonBridge.NEGOTIATED_DYNAMIC_HDR_VIVID_PQ ||
                it == MoonBridge.NEGOTIATED_DYNAMIC_HDR_VIVID_HLG
        }
    }

    // The stream builder uses this same preference for StreamConfig.colorRange;
    // keep the decoder contract aligned without rewriting the saved setting.
    private fun pyrowaveFullRange(): Boolean =
        ColorRangePolicy.isFullRange(getPreferredColorRange())

    private fun pyrowaveHdrMetadataForCreate(): ByteArray? {
        return currentHdrMetadata?.copyOf()
    }

    override fun setRenderTarget(renderTarget: SurfaceHolder?) {
        this.renderTarget = renderTarget
        pyrowaveDecoder.setSurface(renderTarget?.surface)
    }

    private fun destroyPyrowaveDecoder() {
        pyrowaveDecoder.destroy()
    }

    private fun recreatePyrowaveDecoder(width: Int = initialWidth, height: Int = initialHeight): Boolean {
        val hdrMode = pyrowaveHdrMode()
        return pyrowaveDecoder.create(
            width,
            height,
            hdrMode,
            pyrowaveFullRange(),
            hdrEnabled = hdrMode != 0,
            hdrMetadata = pyrowaveHdrMetadataForCreate(),
            dynamicHdrFormat = pyrowaveNegotiatedDynamicHdr,
            targetPeakNits = pyrowaveTargetPeakNits,
        )
    }

    /** Apply the final HDR decision before common-c queries renderer capabilities. */
    fun setStreamHdrRequested(enabled: Boolean) {
        requestedHdr = enabled
    }

    private fun failPyrowaveSession(reason: String) {
        destroyPyrowaveDecoder()
        val shouldNotifyConnectionFailure = !stopping && pyrowaveStopPosted.compareAndSet(false, true)
        stopping = true
        if (shouldNotifyConnectionFailure) {
            // Let the existing connection callback path serialize NvConnection
            // shutdown, UI error reporting, and resource cleanup. The callback
            // performs its network stop work off the main thread.
            //
            // Deliberately not routed through crashListener: pyrowaveFailureListener
            // owns PyroWave termination (and crash accounting), so a fatal PyroWave
            // failure ends the stream exactly once.
            Thread {
                try {
                    pyrowaveFailureListener(reason)
                } catch (e: RuntimeException) {
                    LimeLog.warning("Failed to report PyroWave connection failure: ${e.message}")
                }
            }.apply { name = "PyroWaveFailure" }.start()
        }
    }

    private fun recoverPyrowaveDecoder(reason: String): Int {
        val fatal = pyrowaveDecoder.noteRecoveryFailure(reason)
        LimeLog.warning("PyroWave decoder recovery ${if (fatal) "failed" else "scheduled"}: $reason")
        return MoonBridge.DR_NEED_IDR
    }

    fun setFramegenCaptureSwitchReady(ready: Boolean) {
        framegenOutputSwitchReady.set(ready)
        if (ready) {
            requestFramegenOutputSurfaceSwitch("framegen prewarm ready")
        }
    }

    /**
     * Arms a live switch from the direct SurfaceView onto [captureSurface] once
     * [setFramegenCaptureSwitchReady] is called with true.
     */
    fun armLiveFramegenCaptureSwitch(captureSurface: Surface) {
        framegenSurface = captureSurface
        framegenOutputSwitchReady.set(false)
        framegenOutputSwitchRequested.set(false)
        framegenOutputSwitchRetryCount.set(0)
        framegenOutputSwitchPending = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
    }

    fun isDolbyVisionActive(): Boolean = dolbyVisionRoutingActive || dolbyVisionInputTrimActive

    private val liveDisableInFlight = AtomicBoolean(false)

    fun isLiveDisableInFlight(): Boolean = liveDisableInFlight.get()

    /**
     * Immediately switches the running decoder back to the direct SurfaceView so
     * the caller can safely release FramegenCapture without leaking images or crashing.
     *
     * If the switch runnable has already started running and outlives the wait window
     * (or the caller is interrupted while it is running), this returns `false` and
     * delegates the final outcome to [onLateComplete] exactly once via [LiveDisableHandoff].
     * The callback receives an idempotent `releaseInFlight` action that keeps
     * [isLiveDisableInFlight] true until late teardown finishes (or fails to dispatch).
     */
    fun switchToDirectOutputSurfaceLive(
        onLateComplete: ((succeeded: Boolean, releaseInFlight: () -> Unit) -> Unit)? = null
    ): Boolean {
        if (!liveDisableInFlight.compareAndSet(false, true)) {
            LimeLog.warning("Framegen live disable already in flight; ignoring overlapping request")
            return false
        }

        val prevSurface = framegenSurface
        val prevPending = framegenOutputSwitchPending
        val prevRequested = framegenOutputSwitchRequested.get()
        val prevReady = framegenOutputSwitchReady.get()
        val prevRetry = framegenOutputSwitchRetryCount.get()
        val restoreFramegenState = {
            framegenSurface = prevSurface
            framegenOutputSwitchRequested.set(prevRequested)
            framegenOutputSwitchReady.set(prevReady)
            framegenOutputSwitchRetryCount.set(prevRetry)
            framegenOutputSwitchPending = prevPending
        }

        framegenOutputSwitchPending = false
        framegenOutputSwitchRequested.set(false)
        framegenOutputSwitchReady.set(false)
        framegenOutputSwitchRetryCount.set(0)
        framegenSurface = null

        val decoder = videoDecoder
        if (decoder == null || stopping) {
            liveDisableInFlight.set(false)
            return true
        }
        val directSurface = renderTarget?.surface
        if (directSurface == null || !directSurface.isValid) {
            restoreFramegenState()
            liveDisableInFlight.set(false)
            LimeLog.warning("Framegen live disable: direct surface unavailable")
            return false
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            restoreFramegenState()
            liveDisableInFlight.set(false)
            return false
        }

        val handler = codecCallbackHandler
        if (handler == null || handler.looper == android.os.Looper.myLooper()) {
            return try {
                applyHdrDataSpace(directSurface, "framegen live disable")
                decoder.setOutputSurface(directSurface)
                LimeLog.info("Framegen live disabled: switched back to direct SurfaceView")
                true
            } catch (t: Throwable) {
                restoreFramegenState()
                LimeLog.warning("Framegen live disable failed: ${t.javaClass.simpleName}: ${t.message}")
                false
            } finally {
                liveDisableInFlight.set(false)
            }
        }

        val latch = java.util.concurrent.CountDownLatch(1)
        val handoff = LiveDisableHandoff()
        val switchRunnable = Runnable {
            if (!handoff.tryStartRunnable()) {
                latch.countDown()
                return@Runnable
            }
            var result = false
            try {
                val activeDecoder = videoDecoder
                val target = renderTarget?.surface
                if (activeDecoder == null || stopping) {
                    result = true
                    LimeLog.info("Framegen live disable: decoder already stopping or null")
                } else if (target == null || !target.isValid) {
                    restoreFramegenState()
                    LimeLog.warning("Framegen live disable failed: direct SurfaceView unavailable or invalid")
                } else {
                    applyHdrDataSpace(target, "framegen live disable")
                    activeDecoder.setOutputSurface(target)
                    result = true
                    LimeLog.info("Framegen live disabled: switched back to direct SurfaceView")
                }
            } catch (t: Throwable) {
                restoreFramegenState()
                LimeLog.warning("Framegen live disable failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                val shouldNotifyLate = handoff.finishRunnable(result)
                val shouldDelegateClear = shouldNotifyLate && onLateComplete != null
                if (!shouldDelegateClear) {
                    liveDisableInFlight.set(false)
                }
                latch.countDown()
                if (shouldDelegateClear) {
                    val released = AtomicBoolean(false)
                    val releaseInFlight = {
                        if (released.compareAndSet(false, true)) {
                            liveDisableInFlight.set(false)
                        }
                    }
                    try {
                        onLateComplete.invoke(result, releaseInFlight)
                    } catch (t: Throwable) {
                        LimeLog.warning(
                            "Framegen live disable late callback threw: ${t.javaClass.simpleName}: ${t.message}"
                        )
                        releaseInFlight()
                    }
                }
            }
        }
        try {
            if (!handler.post(switchRunnable)) {
                restoreFramegenState()
                liveDisableInFlight.set(false)
                LimeLog.warning("Framegen live disable: failed to post switch runnable")
                return false
            }
        } catch (t: Throwable) {
            restoreFramegenState()
            liveDisableInFlight.set(false)
            LimeLog.warning("Framegen live disable post failed: ${t.javaClass.simpleName}: ${t.message}")
            return false
        }
        return try {
            if (latch.await(300L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                handoff.didSucceed()
            } else if (handoff.tryCancelPending()) {
                handler.removeCallbacks(switchRunnable)
                restoreFramegenState()
                liveDisableInFlight.set(false)
                LimeLog.warning("Framegen live disable timed out before execution; cancelled switch")
                false
            } else if (latch.await(500L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                handoff.didSucceed()
            } else {
                // Runnable is still RUNNING past the wait budget; hand completion off atomically
                // so a late success triggers teardown rather than silently freezing framegenView.
                val settledResult = handoff.delegateOrTakeResult()
                if (settledResult != null) {
                    settledResult
                } else {
                    LimeLog.warning("Framegen live disable still running after timeout; delegating late completion")
                    false
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            if (handoff.tryCancelPending()) {
                handler.removeCallbacks(switchRunnable)
                restoreFramegenState()
                liveDisableInFlight.set(false)
                false
            } else {
                handoff.delegateOrTakeResult() ?: false
            }
        }
    }

    private fun requestFramegenOutputSurfaceSwitch(reason: String) {
        if (!framegenOutputSwitchPending || stopping) {
            return
        }
        if (!framegenOutputSwitchReady.get()) {
            return
        }
        if (!framegenOutputSwitchRequested.compareAndSet(false, true)) {
            return
        }

        val switchAction = Runnable {
            val targetSurface = framegenSurface
            val decoder = videoDecoder
            if (!framegenOutputSwitchPending || stopping || targetSurface == null || decoder == null) {
                framegenOutputSwitchPending = false
                framegenOutputSwitchRetryCount.set(0)
                return@Runnable
            }

            val startMs = SystemClock.uptimeMillis()
            try {
                applyHdrDataSpace(targetSurface, "framegen capture")
                decoder.setOutputSurface(targetSurface)
                framegenOutputSwitchPending = false
                framegenOutputSwitchRetryCount.set(0)
                LimeLog.info(
                    "Framegen delayed capture switch to ImageReader after $reason " +
                        "elapsed=${SystemClock.uptimeMillis() - startMs}ms"
                )
            } catch (t: Throwable) {
                val retry = framegenOutputSwitchRetryCount.incrementAndGet()
                if (!stopping && retry <= FRAMEGEN_SURFACE_SWITCH_MAX_RETRIES) {
                    framegenOutputSwitchRequested.set(false)
                    LimeLog.warning(
                        "Framegen delayed capture switch retry $retry/" +
                            "$FRAMEGEN_SURFACE_SWITCH_MAX_RETRIES after $reason: " +
                            "${t.javaClass.simpleName}: ${t.message}"
                    )
                    val retryAction = Runnable {
                        requestFramegenOutputSurfaceSwitch("$reason retry")
                    }
                    codecCallbackHandler?.postDelayed(
                        retryAction,
                        FRAMEGEN_SURFACE_SWITCH_RETRY_DELAY_MS
                    ) ?: retryAction.run()
                    return@Runnable
                }
                framegenOutputSwitchPending = false
                framegenOutputSwitchRetryCount.set(0)
                LimeLog.warning(
                    "Framegen delayed capture switch failed after $reason: " +
                        "${t.javaClass.simpleName}: ${t.message}; staying on direct SurfaceView"
                )
            }
        }

        codecCallbackHandler?.post(switchAction) ?: switchAction.run()
    }

    private fun applyHdrDataSpace(surface: Surface, reason: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || hdrDataSpace == 0) {
            return
        }

        val result = MoonBridge.nativeSetSurfaceDataSpace(surface, hdrDataSpace)
        LimeLog.info(
            "Surface DataSpace ($reason): 0x${Integer.toHexString(hdrDataSpace)} result=$result"
        )
    }

    private fun reapplyHdrDataSpaceIfChanged(surface: Surface, reason: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || hdrDataSpace == 0) {
            return
        }

        val currentDataSpace = MoonBridge.nativeGetSurfaceDataSpace(surface)
        if (currentDataSpace != hdrDataSpace) {
            applyHdrDataSpace(surface, reason)
        }
    }

    private fun newFramePacingController(recovery: CodecGeneration) =
        FramePacingController(object : FramePacingController.Callbacks {
            override fun onFrameRendered(targetNs: Long) {
                activeWindowVideoStats.totalFramesRendered++
                if (targetNs > 0L) {
                    recovery.intervals.recordTarget(targetNs)
                } else {
                    recovery.intervals.recordFrame()
                }
            }

            override fun onDecoderException(e: IllegalStateException): Boolean {
                return handleDecoderException(e, recovery)
            }

            override fun onCodecRecoveryCheck(flag: Int): Boolean {
                return doCodecRecoveryIfRequired(flag, recovery)
            }
        }, prefs, activity)

    init {
        //dumpDecoders()

        perfBoostManager = PerformanceBoostManager(activity)
        framePacingController = newFramePacingController(codecGeneration)

        avcDecoder = findAvcDecoder()
        if (avcDecoder != null) {
            LimeLog.info("Selected AVC decoder: " + avcDecoder.name)
        } else {
            LimeLog.warning("No AVC decoder found")
        }

        hevcDecoder = findHevcDecoder(prefs, meteredData, requestedHdr)
        if (hevcDecoder != null) {
            LimeLog.info("Selected HEVC decoder: " + hevcDecoder.name)
        } else {
            LimeLog.info("No HEVC decoder found")
        }

        // Presence-only probe; the strict resolution/fps validation happened in
        // Game.kt before the DV capability bit was ever reported to the host.
        dolbyVisionDecoder = MediaCodecHelper.findProbableSafeDecoder(
            "video/dolby-vision", DV_PROFILE_DVHE_ST)
        if (dolbyVisionDecoder != null) {
            LimeLog.info("Selected Dolby Vision decoder: " + dolbyVisionDecoder.name)
        } else {
            LimeLog.info("No Dolby Vision decoder found")
        }

        av1Decoder = findAv1Decoder(prefs)
        if (av1Decoder != null) {
            LimeLog.info("Selected AV1 decoder: " + av1Decoder.name)
        } else {
            LimeLog.info("No AV1 decoder found")
        }

        setHdr10PlusRequested(initialHdr10PlusRequested)

        // Set attributes that are queried in getCapabilities(). This must be done here
        // because getCapabilities() may be called before setup() in current versions of the common
        // library. The limitation of this is that we don't know whether we're using HEVC or AVC.
        var avcOptimalSlicesPerFrame: Byte = 0
        var hevcOptimalSlicesPerFrame: Byte = 0
        if (avcDecoder != null) {
            directSubmit = MediaCodecHelper.decoderCanDirectSubmit(avcDecoder.name)
            refFrameInvalidationAvc = MediaCodecHelper.decoderSupportsRefFrameInvalidationAvc(avcDecoder.name, prefs.height)
            avcOptimalSlicesPerFrame = MediaCodecHelper.getDecoderOptimalSlicesPerFrame(avcDecoder.name)

            if (directSubmit) {
                LimeLog.info("Decoder " + avcDecoder.name + " will use direct submit")
            }
            if (refFrameInvalidationAvc) {
                LimeLog.info("Decoder " + avcDecoder.name + " will use reference frame invalidation for AVC")
            }
            LimeLog.info("Decoder " + avcDecoder.name + " wants " + avcOptimalSlicesPerFrame + " slices per frame")
        }

        if (hevcDecoder != null) {
            refFrameInvalidationHevc = MediaCodecHelper.decoderSupportsRefFrameInvalidationHevc(hevcDecoder)
            hevcOptimalSlicesPerFrame = MediaCodecHelper.getDecoderOptimalSlicesPerFrame(hevcDecoder.name)

            if (refFrameInvalidationHevc) {
                LimeLog.info("Decoder " + hevcDecoder.name + " will use reference frame invalidation for HEVC")
            }

            LimeLog.info("Decoder " + hevcDecoder.name + " wants " + hevcOptimalSlicesPerFrame + " slices per frame")
        }

        if (av1Decoder != null) {
            refFrameInvalidationAv1 = MediaCodecHelper.decoderSupportsRefFrameInvalidationAv1(av1Decoder)

            if (refFrameInvalidationAv1) {
                LimeLog.info("Decoder " + av1Decoder.name + " will use reference frame invalidation for AV1")
            }
        }

        // Use the larger of the two slices per frame preferences
        optimalSlicesPerFrame = maxOf(avcOptimalSlicesPerFrame, hevcOptimalSlicesPerFrame)
        LimeLog.info("Requesting $optimalSlicesPerFrame slices per frame")

        if (consecutiveCrashCount % 2 == 1) {
            refFrameInvalidationAvc = false
            refFrameInvalidationHevc = false
            LimeLog.warning("Disabling RFI due to previous crash")
        }
    }

    fun isHevcSupported(): Boolean = hevcDecoder != null

    fun isAvcSupported(): Boolean = avcDecoder != null

    fun isHevcMain10Supported(): Boolean = hdrProfileSelector.supportsHevcMain10(hevcDecoder)

    fun isHevcMain10Hdr10Supported(): Boolean = hdrProfileSelector.supportsHevcHdr10(hevcDecoder)

    fun isHevcMain10Hdr10PlusSupported(): Boolean =
        hdrProfileSelector.supportsHevcHdr10Plus(hevcDecoder)

    internal fun isHevcHdr10PlusEligible(): Boolean = hevcHdr10PlusEligible

    /** Reconciles the HDR10+ request with the final stream negotiation before capability query. */
    internal fun setHdr10PlusRequested(enabled: Boolean) {
        if (requestedHdr10Plus == enabled) return

        val wasRequested = requestedHdr10Plus
        requestedHdr10Plus = enabled
        if (enabled) {
            LimeLog.info(
                "HDR10+ eligibility: HEVC=$hevcHdr10PlusEligible AV1=$av1Hdr10PlusEligible " +
                    "(API=${Build.VERSION.SDK_INT})"
            )
        } else if (wasRequested) {
            LimeLog.info("HDR10+ request cleared after final HDR negotiation fallback")
        }
    }

    fun isAv1Supported(): Boolean = av1Decoder != null

    fun isAv1Main10Supported(): Boolean = hdrProfileSelector.supportsAv1Main10(av1Decoder)

    fun isAv1Main10Hdr10Supported(): Boolean = hdrProfileSelector.supportsAv1Hdr10(av1Decoder)

    fun isAv1Main10Hdr10PlusSupported(): Boolean =
        hdrProfileSelector.supportsAv1Hdr10Plus(av1Decoder)

    internal fun isAv1Hdr10PlusEligible(): Boolean = av1Hdr10PlusEligible

    private fun handleOutputFormatChanged(format: MediaFormat, source: String) {
        outputFormat = format

        if (!stableOutputFormatTracker.record(format)) return

        LimeLog.info("Output format changed ($source): $format")
        renderTarget?.surface?.let {
            reapplyHdrDataSpaceIfChanged(it, "$source format change")
        }
    }

    fun getPreferredColorSpace(): Int {
        // Default to Rec 709 which is probably better supported on modern devices.
        //
        // We are sticking to Rec 601 on older devices unless the device has an HEVC decoder
        // to avoid possible regressions (and they are < 5% of installed devices). If we have
        // an HEVC decoder, we will use Rec 709 (even for H.264) since we can't choose a
        // colorspace by codec (and it's probably safe to say a SoC with HEVC decoding is
        // plenty modern enough to handle H.264 VUI colorspace info).
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || hevcDecoder != null || av1Decoder != null) {
            MoonBridge.COLORSPACE_REC_709
        } else {
            MoonBridge.COLORSPACE_REC_601
        }
    }

    fun getPreferredColorRange(): Int {
        return ColorRangePolicy.fromPreference(prefs.fullRange)
    }

    fun notifyVideoForeground() {
        foreground = true
    }

    fun notifyVideoBackground() {
        foreground = false
    }

    fun getActiveVideoFormat(): Int = videoFormat

    fun pauseProcessing() {
        if (isProcessingPaused) {
            return
        }

        LimeLog.info("Pausing video processing and releasing decoder")
        isProcessingPaused = true

        // 停止渲染线程和相关的 handle
        prepareForStop()

        // 释放 MediaCodec 资源
        cleanup()

        // 标记下次恢复时需要 IDR 帧
        needsIdrOnResume = true
    }

    fun resumeProcessing() {
        if (!isProcessingPaused) {
            return
        }

        LimeLog.info("Resuming video processing")

        // Extreme Resume does not join the retired worker on the UI thread.
        // Keep its queues, waits and recovery requests with the old decoder.
        codecGeneration = CodecGeneration()
        framePacingController = newFramePacingController(codecGeneration)
        stopping = false

        // 重新创建异步回调线程（如果需要）
        if (asyncModeEnabled && codecCallbackThread == null) {
            codecCallbackThread = HandlerThread("Video - Codec", Process.THREAD_PRIORITY_DISPLAY)
            codecCallbackThread!!.start()
            codecCallbackHandler = Handler(codecCallbackThread!!.looper)
            LimeLog.info("MediaCodec async mode re-enabled after resume")
        }

        // 重新初始化解码器
        // 注意：initialWidth, initialHeight 等变量依然保留着
        if (videoFormat == MoonBridge.VIDEO_FORMAT_PYROWAVE) {
            if (recreatePyrowaveDecoder()) {
                isProcessingPaused = false
            } else {
                isProcessingPaused = false
                recoverPyrowaveDecoder("resume")
            }
            return
        }
        val err = initializeDecoder(false)
        if (err != 0) {
            // 所有解码器配置都失败时 videoDecoder 为 null，不能当作已恢复继续送帧；
            // 走正常的渲染器失败回调结束串流，而不是在输入线程 NPE 闪退。
            LimeLog.severe("Failed to reinitialize decoder on resume: $err")
            stopping = true
            isProcessingPaused = false
            notifyCrashOnce(IllegalStateException("Decoder reinitialization on resume failed: $err"))
            return
        }

        // 重新启动渲染线程等
        start()

        isProcessingPaused = false
    }

    private fun decoderDefaultInputSize(decoderInfo: MediaCodecInfo, mimeType: String): Int? =
        try {
            val defaultFormat = decoderInfo.getCapabilitiesForType(mimeType).defaultFormat
            if (defaultFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                defaultFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).takeIf { it > 0 }
            } else null
        } catch (_: RuntimeException) {
            null
        }

    private data class InputSizingPlan(
        val requestedSize: Int?,
        val overrideAttempts: BooleanArray,
    )

    private fun inputSizingPlan(
        decoderInfo: MediaCodecInfo,
        mimeType: String,
        configuration: DecoderConfigurationSnapshot,
    ): InputSizingPlan {
        val requestedSize = DecoderInputBufferSizing.requestedInputSize(
            prefs.decoderInputBufferMode,
            mimeType,
            configuration.width,
            configuration.height,
            prefs.bitrate,
            if (refreshRate > 0) refreshRate else prefs.fps,
            decoderDefaultInputSize(decoderInfo, mimeType),
        )
        return InputSizingPlan(
            requestedSize,
            DecoderInputBufferSizing.overrideAttempts(prefs.decoderInputBufferMode, requestedSize),
        )
    }

    private fun createBaseMediaFormat(
        mimeType: String,
        inputSizeOverride: Int?,
        configuration: DecoderConfigurationSnapshot,
    ): MediaFormat {
        val videoFormat = MediaFormat.createVideoFormat(
            mimeType,
            configuration.width,
            configuration.height,
        )

        if (inputSizeOverride != null) {
            videoFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, inputSizeOverride)
            LimeLog.info("Decoder MediaFormat: KEY_MAX_INPUT_SIZE=$inputSizeOverride")
        }

        // Avoid setting KEY_FRAME_RATE on Lollipop and earlier to reduce compatibility risk
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            videoFormat.setInteger(MediaFormat.KEY_FRAME_RATE, refreshRate)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            videoFormat.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 1)
            LimeLog.info("Decoder MediaFormat: KEY_ALLOW_FRAME_DROP enabled")
        }

        // Populate keys for adaptive playback
        if (adaptivePlayback) {
            videoFormat.setInteger(MediaFormat.KEY_MAX_WIDTH, configuration.width)
            videoFormat.setInteger(MediaFormat.KEY_MAX_HEIGHT, configuration.height)
        }

        // Android 7.0 adds color options to the MediaFormat
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // Match the range requested from the host. HLG and PQ describe transfer
            // functions, not quantization ranges, so neither overrides this preference.
            val useFullRange = ColorRangePolicy.isFullRange(getPreferredColorRange())
            videoFormat.setInteger(
                MediaFormat.KEY_COLOR_RANGE,
                if (useFullRange) MediaFormat.COLOR_RANGE_FULL else MediaFormat.COLOR_RANGE_LIMITED
            )

            if (requestedHdr && (getActiveVideoFormat() and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0) {
                // HDR 10-bit: set BT.2020 color standard and transfer function.
                // Many decoders fail to auto-detect from VUI/SEI, causing dark/crushed colors.
                videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                if (prefs.hdrMode == MoonBridge.HDR_MODE_HLG) {
                    videoFormat.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                    // Request pass-through to prevent internal tone-mapping on some decoders
                    videoFormat.setInteger("color-transfer-request", MediaFormat.COLOR_TRANSFER_HLG)
                } else {
                    videoFormat.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_ST2084)
                    videoFormat.setInteger("color-transfer-request", MediaFormat.COLOR_TRANSFER_ST2084)
                }
            } else {
                // SDR mode: set color format keys since they won't change
                videoFormat.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                when (getPreferredColorSpace()) {
                    MoonBridge.COLORSPACE_REC_601 ->
                        videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
                    MoonBridge.COLORSPACE_REC_709 ->
                        videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                    MoonBridge.COLORSPACE_REC_2020 ->
                        videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                }
            }
        }

        return videoFormat
    }

    private fun getDecoderProfileCandidates(
        mimeType: String,
        selectedDecoderInfo: MediaCodecInfo,
        configuration: DecoderConfigurationSnapshot,
    ): List<Int?> {
        val activeHdr10PlusEligible = if (mimeType == HdrDecoderProfileSelector.MIME_HEVC ||
            mimeType == HdrDecoderProfileSelector.MIME_AV1
        ) {
            val activeFullRange = ColorRangePolicy.isFullRange(getPreferredColorRange())
            val activeSelector = hdrProfileSelector.forStreamParameters(
                width = configuration.width,
                height = configuration.height,
                frameRate = if (refreshRate > 0) refreshRate else prefs.fps,
                fullRange = activeFullRange,
            )
            requestedHdr10Plus &&
                HdrModePolicy.isHdr10PlusMode(prefs.hdrMode) &&
                (getActiveVideoFormat() and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0 &&
                activeSelector.supportsHdr10PlusFormat(selectedDecoderInfo, mimeType)
        } else {
            false
        }

        return hdrProfileSelector.buildCandidates(
            mimeType = mimeType,
            decoderInfo = selectedDecoderInfo,
            isTenBit = (getActiveVideoFormat() and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0,
            isPqHdr = requestedHdr && HdrModePolicy.isPqMode(prefs.hdrMode),
            hdr10PlusEligible = activeHdr10PlusEligible,
        )
    }

    private fun configureAndStartDecoder(format: MediaFormat) {
        setupAsyncCallback()
        hdr10PlusOutputObserver.restartCodecConfiguration()
        stableOutputFormatTracker.reset()

        // Keep the observed access-unit requirement across restarts, resets, and full rebuilds.
        // Configuration fallbacks must not revert to buffers that already proved too small.
        if (requiredInputBufferSize > 0) {
            val requestedSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            } else 0
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(requestedSize, requiredInputBufferSize))
        }

        // Set HDR metadata if present
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (currentHdrMetadata != null) {
                val hdrStaticInfo = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN)
                val hdrMetadata = ByteBuffer.wrap(currentHdrMetadata!!).order(ByteOrder.LITTLE_ENDIAN)

                // Create a HDMI Dynamic Range and Mastering InfoFrame as defined by CTA-861.3
                hdrStaticInfo.put(0.toByte()) // Metadata type
                hdrStaticInfo.putShort(hdrMetadata.short) // RX
                hdrStaticInfo.putShort(hdrMetadata.short) // RY
                hdrStaticInfo.putShort(hdrMetadata.short) // GX
                hdrStaticInfo.putShort(hdrMetadata.short) // GY
                hdrStaticInfo.putShort(hdrMetadata.short) // BX
                hdrStaticInfo.putShort(hdrMetadata.short) // BY
                hdrStaticInfo.putShort(hdrMetadata.short) // White X
                hdrStaticInfo.putShort(hdrMetadata.short) // White Y
                hdrStaticInfo.putShort(hdrMetadata.short) // Max mastering luminance
                hdrStaticInfo.putShort(hdrMetadata.short) // Min mastering luminance
                hdrStaticInfo.putShort(hdrMetadata.short) // Max content luminance
                hdrStaticInfo.putShort(hdrMetadata.short) // Max frame average luminance

                hdrStaticInfo.rewind()
                format.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, hdrStaticInfo)
            } else if (requestedHdr && (getActiveVideoFormat() and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0) {
                // HLG streams from Sunshine typically have no SMPTE 2086 static metadata.
                // Without metadata, the display pipeline doesn't know the content's target
                // luminance range, causing conservative tone mapping that makes HDR look dark.
                // Provide default BT.2020 metadata with typical HDR display parameters
                // (matching HarmonyOS behavior for consistent brightness across platforms).
                val hdrStaticInfo = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN)
                hdrStaticInfo.put(0.toByte())                 // Metadata type (HDMI Static Metadata Type 1)
                // BT.2020 color primaries (in 0.00002 units per CTA-861.3)
                hdrStaticInfo.putShort(35400.toShort())       // RX: 0.708
                hdrStaticInfo.putShort(14600.toShort())       // RY: 0.292
                hdrStaticInfo.putShort(8500.toShort())        // GX: 0.170
                hdrStaticInfo.putShort(39850.toShort())       // GY: 0.797
                hdrStaticInfo.putShort(6550.toShort())        // BX: 0.131
                hdrStaticInfo.putShort(2300.toShort())        // BY: 0.046
                hdrStaticInfo.putShort(15635.toShort())       // White X: 0.3127 (D65)
                hdrStaticInfo.putShort(16450.toShort())       // White Y: 0.3290 (D65)
                hdrStaticInfo.putShort(1000.toShort())        // Max mastering luminance (cd/m²)
                hdrStaticInfo.putShort(10.toShort())          // Min mastering luminance (0.0001 cd/m² units → 0.001 nits)
                hdrStaticInfo.putShort(1000.toShort())        // Max content light level (cd/m²)
                hdrStaticInfo.putShort(400.toShort())         // Max frame average light level (cd/m²)

                hdrStaticInfo.rewind()
                format.setByteBuffer(MediaFormat.KEY_HDR_STATIC_INFO, hdrStaticInfo)
                LimeLog.info("Using default BT.2020 HDR static metadata (no server metadata available)")
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                format.removeKey(MediaFormat.KEY_HDR_STATIC_INFO)
            }
        }

        LimeLog.info("Configuring with format: $format")

        // Framegen starts on the direct SurfaceView, then switches to ImageReader
        // after the first visible frame. Native framegen presents back to this same
        // SurfaceView and mirrors the HDR dataspace when HDR passthrough is active.
        val pendingFramegenSurface = framegenSurface
        framegenOutputSwitchRequested.set(false)
        framegenOutputSwitchRetryCount.set(0)
        framegenOutputSwitchPending =
            pendingFramegenSurface != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
        // The render target is released concurrently with codec recovery (activity relaunch,
        // stream stop). Fail with the exception type every configureAndStartDecoder caller
        // already treats as an invalid surface instead of crashing on a null dereference.
        fun directOutputSurface(): Surface =
            renderTarget?.surface
                ?: throw IllegalArgumentException("Render target was released before decoder configuration")
        val outSurface = if (framegenOutputSwitchPending) {
            LimeLog.info(
                "Framegen delayed capture active: decoder starts on SurfaceView " +
                    "and will switch to ImageReader after first direct frame"
            )
            directOutputSurface()
        } else {
            if (pendingFramegenSurface != null) {
                LimeLog.info("Framegen capture surface active (decoder output redirected to ImageReader)")
            }
            pendingFramegenSurface ?: directOutputSurface()
        }
        try {
            videoDecoder!!.configure(format, outSurface, null, 0)
        } catch (e: IllegalArgumentException) {
            // Keep growth rejection out of recovery's invalid-surface handlers. The state-error
            // path tries reset/recreation and all configuration candidates before reporting failure.
            if (requiredInputBufferSize > 0 && !stopping && outSurface.isValid) {
                throw IllegalStateException(
                    "Decoder rejected input buffer size $requiredInputBufferSize: ${e.message}", e
                )
            }
            throw e
        }

        // Set DataSpace on the output Surface for HDR content.
        // Equivalent to HarmonyOS OH_NativeWindow_SetColorSpace().
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            requestedHdr && (getActiveVideoFormat() and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0
        ) {
            hdrDataSpace = ColorRangePolicy.hdrDataSpace(
                prefs.hdrMode,
                getPreferredColorRange(),
            )
            applyHdrDataSpace(directOutputSurface(), "decoder output")
        }

        configuredFormat = format

        // After reconfiguration, we must resubmit CSD buffers
        submittedCsd = false
        vpsBuffers.clear()
        spsBuffers.clear()
        ppsBuffers.clear()
        spsPatcher?.onCodecConfigured()
        clearTimestampTracking()

        // This will contain the actual accepted input format attributes
        inputFormat = videoDecoder!!.inputFormat
        LimeLog.info("Input format: $inputFormat")

        videoDecoder!!.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT)

        // stop/reset can reuse the codec. Give each configuration its own callback window.
        val intervals = FrameIntervalTracker()
        codecGeneration.intervals = intervals
        videoDecoder!!.start()
        setupFrameRenderedListener(intervals)
        hdr10PlusOutputObserver.onCodecStarted()
        if (framegenOutputSwitchPending && framegenOutputSwitchReady.get()) {
            requestFramegenOutputSurfaceSwitch("decoder started after framegen prewarm")
        }
    }

    private fun logSupportedVendorParametersOnce(
        codec: MediaCodec,
        decoderName: String,
        mimeType: String?,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val key = "$decoderName|${mimeType ?: "unknown"}"
        if (key in loggedVendorParamsKeys) return
        try {
            val vendorParams = codec.supportedVendorParameters
            LimeLog.info(
                "Codec supportedVendorParameters [$decoderName / $mimeType] (${vendorParams.size}): " +
                    if (vendorParams.isEmpty()) "<none>" else vendorParams.joinToString(", ")
            )
            loggedVendorParamsKeys.add(key)
        } catch (e: Exception) {
            LimeLog.warning(
                "Failed to query supportedVendorParameters for $decoderName ($mimeType): " +
                    "${e.javaClass.simpleName}: ${e.message ?: "unknown"}"
            )
        }
    }

    private fun operatingRateSummary(format: MediaFormat): String {
        if (!format.containsKey(MediaFormat.KEY_OPERATING_RATE)) return "unset"
        return try {
            format.getFloat(MediaFormat.KEY_OPERATING_RATE).toString()
        } catch (_: ClassCastException) {
            try {
                format.getInteger(MediaFormat.KEY_OPERATING_RATE).toString()
            } catch (_: Exception) {
                "set"
            }
        } catch (_: Exception) {
            "set"
        }
    }

    private fun applyXringStandardLowLatencyOptions(
        format: MediaFormat,
        streamFps: Float,
        preserveExistingMaxOperatingRate: Boolean,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (!preserveExistingMaxOperatingRate ||
                !format.containsKey(MediaFormat.KEY_OPERATING_RATE)
            ) {
                format.setFloat(MediaFormat.KEY_OPERATING_RATE, streamFps)
            }
        }
    }

    private fun configureXringDecoderWithFallback(
        decoderInfo: MediaCodecInfo,
        mimeType: String,
        configuration: DecoderConfigurationSnapshot,
        inputSizeOverride: Int?,
        profile: Int?,
        configuringHdr10Plus: Boolean,
        isLastOuterAttempt: Boolean,
        throwOnCodecError: Boolean,
    ): Boolean {
        val advertisedLowLatency = MediaCodecHelper.decoderSupportsAndroidRLowLatency(
            decoderInfo,
            mimeType,
            logIfSupported = false,
        )
        val streamFps = (if (refreshRate > 0) refreshRate else prefs.fps).coerceAtLeast(1).toFloat()
        val hdr10PlusModeSelected = HdrModePolicy.isHdr10PlusMode(prefs.hdrMode)

        return StandardLowLatencyPolicy.configureWithFallback(
            maxAttempts = MAX_DECODER_CONFIGURATION_TRIES,
            attemptStage = { stage, isFinalAttempt ->
                LimeLog.info(
                    "Decoder configuration try: profile=${hdrProfileSelector.profileName(mimeType, profile)} " +
                        "stage=$stage"
                )
                val attemptFormat = createBaseMediaFormat(
                    mimeType,
                    inputSizeOverride,
                    configuration,
                )
                if (profile != null) {
                    attemptFormat.setInteger(MediaFormat.KEY_PROFILE, profile)
                }
                hdr10PlusOutputObserver.beginCodecConfiguration(configuringHdr10Plus)

                when (stage) {
                    StandardLowLatencyPolicy.ConfigureStage.EXTRA_AND_STANDARD -> {
                        MediaCodecHelper.setDecoderLowLatencyOptions(
                            attemptFormat,
                            decoderInfo,
                            0,
                            prefs.forceMtkMaxOperatingRate,
                            mimeType,
                            prefs.hevcLowLatencyMode,
                            hdr10PlusModeSelected = hdr10PlusModeSelected,
                        )
                        applyXringStandardLowLatencyOptions(
                            attemptFormat,
                            streamFps,
                            preserveExistingMaxOperatingRate = true,
                        )
                    }
                    StandardLowLatencyPolicy.ConfigureStage.STANDARD_ONLY -> {
                        applyXringStandardLowLatencyOptions(
                            attemptFormat,
                            streamFps,
                            preserveExistingMaxOperatingRate = false,
                        )
                    }
                    StandardLowLatencyPolicy.ConfigureStage.DEFAULT_NO_LOW_LATENCY -> Unit
                }

                val lowLatencyRequested = attemptFormat.containsKey("low-latency") &&
                    runCatching { attemptFormat.getInteger("low-latency") == 1 }.getOrDefault(false)
                LimeLog.info(
                    "Low-latency config: decoder=${decoderInfo.name}, mime=$mimeType, stage=$stage, " +
                        "FEATURE_LowLatency advertised=$advertisedLowLatency, " +
                        "KEY_LOW_LATENCY requested=$lowLatencyRequested, " +
                        "KEY_PRIORITY=${if (attemptFormat.containsKey(MediaFormat.KEY_PRIORITY)) runCatching { attemptFormat.getInteger(MediaFormat.KEY_PRIORITY) }.getOrNull() else "unset"}, " +
                        "KEY_OPERATING_RATE=${operatingRateSummary(attemptFormat)}"
                )

                var failureReason: String? = null
                val configured = tryConfigureDecoder(
                    selectedDecoderInfo = decoderInfo,
                    format = attemptFormat,
                    throwOnCodecError = isFinalAttempt && isLastOuterAttempt && throwOnCodecError,
                    stageLabel = stage.name,
                    onCodecCreated = { codec ->
                        logSupportedVendorParametersOnce(codec, decoderInfo.name, mimeType)
                    },
                    onFailure = { reason -> failureReason = reason },
                )
                if (!configured) {
                    hdr10PlusOutputObserver.beginCodecConfiguration(false)
                }
                StandardLowLatencyPolicy.ConfigureAttempt(configured, failureReason)
            },
            onFallback = { from, to, reason ->
                LimeLog.warning(
                    "Low-latency configure fallback: decoder=${decoderInfo.name}, mime=$mimeType, " +
                        "$from -> $to, reason=${reason ?: "configure failed"}"
                )
            },
        )
    }

    private fun tryConfigureDecoder(
        selectedDecoderInfo: MediaCodecInfo,
        format: MediaFormat,
        throwOnCodecError: Boolean,
        stageLabel: String? = null,
        onCodecCreated: ((MediaCodec) -> Unit)? = null,
        onFailure: ((String) -> Unit)? = null,
    ): Boolean {
        var configured = false
        dolbyVisionRoutingActive = false
        dolbyVisionInputTrimActive = false
        val mimeType = format.getString(MediaFormat.KEY_MIME)
        try {
            val codec = MediaCodec.createByCodecName(selectedDecoderInfo.name)
            videoDecoder = codec
            onCodecCreated?.invoke(codec)

            configureAndStartDecoder(format)
            dolbyVisionInputTrimActive = isDolbyVisionMime(mimeType)
            dolbyVisionRoutingActive =
                dolbyVisionInputTrimActive &&
                    format.containsKey(DV_COLOR_MODE_KEY) &&
                    format.getInteger(DV_COLOR_MODE_KEY) == 1
            LimeLog.info(
                "Using codec " + selectedDecoderInfo.name + " for hardware decoding " + mimeType +
                    if (stageLabel != null) " (stage=$stageLabel)" else ""
            )
            configured = true
        } catch (e: IllegalArgumentException) {
            val reason = "${e.javaClass.simpleName}: ${e.message ?: "invalid argument"}"
            onFailure?.invoke(reason)
            if (stageLabel != null) {
                LimeLog.warning("Decoder configure failed [${selectedDecoderInfo.name} / $mimeType / $stageLabel]: $reason")
            }
            e.printStackTrace()
            if (throwOnCodecError) {
                throw e
            }
        } catch (e: IllegalStateException) {
            val reason = "${e.javaClass.simpleName}: ${e.message ?: "illegal state"}"
            onFailure?.invoke(reason)
            if (stageLabel != null) {
                LimeLog.warning("Decoder configure failed [${selectedDecoderInfo.name} / $mimeType / $stageLabel]: $reason")
            }
            e.printStackTrace()
            if (throwOnCodecError) {
                throw e
            }
        } catch (e: IOException) {
            val reason = "${e.javaClass.simpleName}: ${e.message ?: "I/O error"}"
            onFailure?.invoke(reason)
            if (stageLabel != null) {
                LimeLog.warning("Decoder configure failed [${selectedDecoderInfo.name} / $mimeType / $stageLabel]: $reason")
            }
            e.printStackTrace()
            if (throwOnCodecError) {
                throw IllegalStateException(e)
            }
        } finally {
            if (!configured && videoDecoder != null) {
                videoDecoder!!.release()
                videoDecoder = null
            }
        }
        return configured
    }

    private fun isDolbyVisionMime(mimeType: String?): Boolean =
        mimeType == "video/dolby-vision"

    /**
     * Whether this session should ride the HEVC base layer through the native
     * video/dolby-vision decoder: the host negotiated Dolby Vision Profile
     * 8.1 (PQ base) or 8.4 (HLG base), a DvheSt decoder was found, and the
     * stream is 10-bit (the RPU only pairs with Main10). Direct-surface
     * output is implicit: frame generation is already incompatible with HDR
     * input, and DV requests were gated on framegen being off at connection
     * time.
     */
    private fun isDolbyVisionRoutingEligible(): Boolean =
        dolbyVisionDecoder != null &&
            (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0 &&
            (MoonBridge.getNegotiatedDynamicHdrFormat() == MoonBridge.NEGOTIATED_DYNAMIC_HDR_DOLBY_VISION_PROFILE_81 ||
                MoonBridge.getNegotiatedDynamicHdrFormat() == MoonBridge.NEGOTIATED_DYNAMIC_HDR_DOLBY_VISION_PROFILE_84)

    private fun initializeDolbyVisionDecoder(
        configuration: DecoderConfigurationSnapshot,
    ): Int {
        val dvDecoder = dolbyVisionDecoder ?: return -1
        val mimeType = "video/dolby-vision"

        adaptivePlayback = MediaCodecHelper.decoderSupportsAdaptivePlayback(dvDecoder, mimeType)
        fusedIdrFrame = MediaCodecHelper.decoderSupportsFusedIdrFrame(dvDecoder, mimeType)

        // The stream is HEVC; RPU semantics match the HEVC invalidation model.
        refFrameInvalidationActive = refFrameInvalidationHevc

        hdr10PlusOutputObserver.beginCodecConfiguration(false)

        // Signaling ladder for engaging the native DV display path. Each entry
        // is tried (with the low-latency option sweep) before falling back:
        //  1. dvcC record + OPPO color-mode vendor key — the OPPO/Qualcomm
        //     c2.qti.dv.decoder declares <Feature name="oplus-dolby-vision-
        //     color-mode"/> in media_codecs_dolby_vision.xml, so the non-secure
        //     path can switch the DV mapping on; it reports the mode in the
        //     output format as feature-oplus-dolby-vision-color-mode.
        //  2. color-mode vendor key alone.
        //  3. Plain Annex-B (approach 1): decodes, but devices that need the
        //     signaling above present the compatibility BL as HDR10.
        val dvcC = DolbyVisionConfig.build(
            width = configuration.width,
            height = configuration.height,
            fps = if (refreshRate > 0) refreshRate else prefs.fps,
            bitrateKbps = prefs.bitrate,
            // Manual changes take effect in dvcC the next time we build the decoder.
            abrMode = prefs.abrMode.takeIf { prefs.enableAdaptiveBitrate },
            hlg = MoonBridge.getNegotiatedDynamicHdrFormat() == MoonBridge.NEGOTIATED_DYNAMIC_HDR_DOLBY_VISION_PROFILE_84,
        )
        val attempts = buildList<Pair<String, (MediaFormat) -> Unit>> {
            if (dvcC != null) {
                add("dvcC+colorMode" to { f ->
                    f.setByteBuffer("csd-0", ByteBuffer.wrap(dvcC))
                    f.setInteger(DV_COLOR_MODE_KEY, 1)
                })
            }
            add("colorMode" to { f -> f.setInteger(DV_COLOR_MODE_KEY, 1) })
            add("plain" to { })
        }

        val sizingPlan = inputSizingPlan(dvDecoder, mimeType, configuration)
        for ((sizingIndex, applyInputSizeOverride) in sizingPlan.overrideAttempts.withIndex()) {
            for ((label, applyExtras) in attempts) {
                var tryNumber = 0
                while (true) {
                    LimeLog.info("Decoder configuration try: profile=DvheSt+$label options=$tryNumber")

                    val attemptFormat = createBaseMediaFormat(
                        mimeType,
                        sizingPlan.requestedSize.takeIf { applyInputSizeOverride },
                        configuration,
                    )
                    attemptFormat.setInteger(MediaFormat.KEY_PROFILE, DV_PROFILE_DVHE_ST)
                    applyExtras(attemptFormat)

                    val newFormat = MediaCodecHelper.setDecoderLowLatencyOptions(
                        attemptFormat,
                        dvDecoder,
                        tryNumber,
                        prefs.forceMtkMaxOperatingRate,
                        mimeType,
                        prefs.hevcLowLatencyMode,
                        hdr10PlusModeSelected = false,
                    )

                    val isLastTry = !newFormat || tryNumber >= MAX_DECODER_CONFIGURATION_TRIES - 1
                    if (tryConfigureDecoder(dvDecoder, attemptFormat, false)) {
                        LimeLog.info("Dolby Vision decoder configured: ${dvDecoder.name} " +
                            "(signaling=$label, nativeMapping=$dolbyVisionRoutingActive)")
                        return 0
                    }

                    if (isLastTry) {
                        break
                    }
                    tryNumber++
                }
                LimeLog.warning("Dolby Vision signaling '$label' rejected by decoder; trying next")
            }
            if (sizingIndex < sizingPlan.overrideAttempts.lastIndex) {
                LimeLog.warning("Dolby Vision input-size override rejected; retrying codec defaults")
            }
        }
        return -5
    }

    fun initializeDecoder(throwOnCodecError: Boolean): Int {
        val configuration = synchronized(decoderConfigurationLock) {
            decoderConfigurationTracker.snapshot()
        }
        val result = initializeDecoder(throwOnCodecError, configuration)
        if (result == 0) {
            synchronized(decoderConfigurationLock) {
                decoderConfigurationDirty =
                    !decoderConfigurationTracker.markConfigured(configuration)
            }
        }
        return result
    }

    private fun initializeDecoder(
        throwOnCodecError: Boolean,
        configuration: DecoderConfigurationSnapshot,
    ): Int {
        val mimeType: String
        val selectedDecoderInfo: MediaCodecInfo
        dolbyVisionRoutingActive = false
        dolbyVisionInputTrimActive = false

        if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H264) != 0) {
            mimeType = "video/avc"
            selectedDecoderInfo = avcDecoder ?: run {
                LimeLog.severe("No available AVC decoder!")
                return -1
            }

            if (configuration.width > 4096 || configuration.height > 4096) {
                LimeLog.severe("> 4K streaming only supported on HEVC")
                return -1
            }

            // These fixups only apply to H264 decoders
            needsSpsBitstreamFixup = MediaCodecHelper.decoderNeedsSpsBitstreamRestrictions(selectedDecoderInfo.name)
            val needsBaselineSpsHack = MediaCodecHelper.decoderNeedsBaselineSpsHack(selectedDecoderInfo.name)
            constrainedHighProfile = MediaCodecHelper.decoderNeedsConstrainedHighProfile(selectedDecoderInfo.name)
            isExynos4 = MediaCodecHelper.isExynos4Device()
            if (needsSpsBitstreamFixup) {
                LimeLog.info("Decoder " + selectedDecoderInfo.name + " needs SPS bitstream restrictions fixup")
            }
            if (needsBaselineSpsHack) {
                LimeLog.info("Decoder " + selectedDecoderInfo.name + " needs baseline SPS hack")
            }
            if (constrainedHighProfile) {
                LimeLog.info("Decoder " + selectedDecoderInfo.name + " needs constrained high profile")
            }
            if (isExynos4) {
                LimeLog.info("Decoder " + selectedDecoderInfo.name + " is on Exynos 4")
            }

            refFrameInvalidationActive = refFrameInvalidationAvc

            spsPatcher = SpsPatcher(
                constrainedHighProfile, needsSpsBitstreamFixup,
                isExynos4, hevcDecoder != null, av1Decoder != null, needsBaselineSpsHack
            )
        } else if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H265) != 0) {
            // Dolby Vision Profile 8 routing: the wire stream is HEVC either
            // way, but configuring the device's video/dolby-vision decoder lets
            // the terminal Dolby engine consume the RPU and perform the tone
            // mapping. Falls back to the plain HEVC decoder on any configure
            // failure — the base layer remains decodable.
            var dolbyVisionDecoderConfigured = false
            if (isDolbyVisionRoutingEligible()) {
                if (initializeDolbyVisionDecoder(configuration) == 0) {
                    dolbyVisionDecoderConfigured = true
                } else {
                    LimeLog.warning("Dolby Vision decoder configuration failed; falling back to HEVC")
                }
            }

            if (dolbyVisionDecoderConfigured) {
                mimeType = "video/dolby-vision"
                selectedDecoderInfo = dolbyVisionDecoder!!
            } else {
                mimeType = "video/hevc"
                selectedDecoderInfo = hevcDecoder ?: run {
                    LimeLog.severe("No available HEVC decoder!")
                    return -2
                }

                refFrameInvalidationActive = refFrameInvalidationHevc
            }
        } else if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_AV1) != 0) {
            mimeType = "video/av01"
            selectedDecoderInfo = av1Decoder ?: run {
                LimeLog.severe("No available AV1 decoder!")
                return -2
            }

            refFrameInvalidationActive = refFrameInvalidationAv1
        } else {
            // Unknown format
            LimeLog.severe("Unknown format")
            return -3
        }

        adaptivePlayback = MediaCodecHelper.decoderSupportsAdaptivePlayback(selectedDecoderInfo, mimeType)
        fusedIdrFrame = MediaCodecHelper.decoderSupportsFusedIdrFrame(selectedDecoderInfo, mimeType)

        var decoderConfigured = false
        if (isDolbyVisionMime(mimeType)) {
            // initializeDolbyVisionDecoder() already configured the codec; the
            // shared tail below still owns post-configure setup.
            decoderConfigured = true
        } else {
            val profileCandidates = getDecoderProfileCandidates(
                mimeType,
                selectedDecoderInfo,
                configuration,
            )
            hdr10PlusOutputObserver.beginCodecConfiguration(false)

            val sizingPlan = inputSizingPlan(selectedDecoderInfo, mimeType, configuration)
            val xringTwoStageEligible = StandardLowLatencyPolicy.isEligible(
                sdkInt = Build.VERSION.SDK_INT,
                decoderName = selectedDecoderInfo.name,
                mimeType = mimeType,
                hevcLowLatencyMode = prefs.hevcLowLatencyMode,
            )
            sizingLoop@ for ((sizingIndex, applyInputSizeOverride) in sizingPlan.overrideAttempts.withIndex()) {
                for ((profileIndex, profile) in profileCandidates.withIndex()) {
                    val isLastProfile = profileIndex == profileCandidates.lastIndex
                    val isLastSizingAttempt = sizingIndex == sizingPlan.overrideAttempts.lastIndex
                    val configuringHdr10Plus = hdrProfileSelector.isHdr10PlusProfile(mimeType, profile)
                    val requestedInputSize = sizingPlan.requestedSize.takeIf { applyInputSizeOverride }

                    if (xringTwoStageEligible) {
                        if (configureXringDecoderWithFallback(
                                decoderInfo = selectedDecoderInfo,
                                mimeType = mimeType,
                                configuration = configuration,
                                inputSizeOverride = requestedInputSize,
                                profile = profile,
                                configuringHdr10Plus = configuringHdr10Plus,
                                isLastOuterAttempt = isLastProfile && isLastSizingAttempt,
                                throwOnCodecError = throwOnCodecError,
                            )
                        ) {
                            decoderConfigured = true
                            break@sizingLoop
                        }
                        hdr10PlusOutputObserver.beginCodecConfiguration(false)
                    } else {
                        var tryNumber = 0
                        while (true) {
                            LimeLog.info(
                                "Decoder configuration try: profile=${hdrProfileSelector.profileName(mimeType, profile)} " +
                                    "options=$tryNumber"
                            )

                            val mediaFormat = createBaseMediaFormat(
                                mimeType,
                                requestedInputSize,
                                configuration,
                            )
                            if (profile != null) {
                                mediaFormat.setInteger(MediaFormat.KEY_PROFILE, profile)
                            }
                            hdr10PlusOutputObserver.beginCodecConfiguration(configuringHdr10Plus)

                            // Try low latency options while omitting Qualcomm output fences for HDR10+.
                            val newFormat = MediaCodecHelper.setDecoderLowLatencyOptions(
                                mediaFormat,
                                selectedDecoderInfo,
                                tryNumber,
                                prefs.forceMtkMaxOperatingRate,
                                mimeType,
                                prefs.hevcLowLatencyMode,
                                hdr10PlusModeSelected = HdrModePolicy.isHdr10PlusMode(prefs.hdrMode),
                            )

                            if (tryConfigureDecoder(
                                    selectedDecoderInfo,
                                    mediaFormat,
                                    !newFormat && isLastProfile && isLastSizingAttempt && throwOnCodecError,
                                )
                            ) {
                                decoderConfigured = true
                                break@sizingLoop
                            }

                            hdr10PlusOutputObserver.beginCodecConfiguration(false)

                            if (!newFormat || tryNumber >= MAX_DECODER_CONFIGURATION_TRIES - 1) {
                                break
                            }
                            tryNumber++
                        }
                    }

                    if (profileIndex < profileCandidates.lastIndex) {
                        LimeLog.warning(
                            "Decoder rejected ${hdrProfileSelector.profileName(mimeType, profile)} profile; trying " +
                                hdrProfileSelector.profileName(mimeType, profileCandidates[profileIndex + 1])
                        )
                    }
                }
                if (sizingIndex < sizingPlan.overrideAttempts.lastIndex) {
                    LimeLog.warning("Decoder input-size override rejected; retrying codec defaults")
                }
            }
        }

        if (!decoderConfigured) {
            return -5
        }

        if (hdr10PlusOutputObserver.snapshot().configured) {
            LimeLog.info("HDR10+ decoder profile configured for $mimeType")
        } else if (requestedHdr10Plus && mimeType == "video/hevc" && hevcHdr10PlusEligible) {
            LimeLog.warning("HDR10+ profile fallback active; HEVC SEI remains preserved for this connection")
        }

        // Check LinearBlock copy-free compatibility (API 30+)
        // Disabled: Many vendor HEVC/HDR decoders have LinearBlock bugs causing crashes
        linearBlockEnabled = false

        return 0
    }

    private fun setupFrameRenderedListener(intervals: FrameIntervalTracker) {
        if (USE_FRAME_RENDER_TIME && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            videoDecoder!!.setOnFrameRenderedListener({ codec, presentationTimeUs, renderTimeNanos ->
                if (codec === videoDecoder && framePacingController.isHostCadencePreciseSyncActive()) {
                    intervals.recordRendered(renderTimeNanos)
                }
                resolutionFramePresented(codec, presentationTimeUs)
                // 首帧实际显示到 surface 的时刻（最准的"画面已上屏"时机）
                if (!firstFrameDelivered) {
                    firstFrameDelivered = true
                    try { firstFrameCallback?.invoke() } catch (_: Throwable) {}
                    requestFramegenOutputSurfaceSwitch("first rendered frame")
                }

                // presentationTimeUs: 我们告诉系统这一帧应该在什么时间点显示
                // renderTimeNanos: 系统报告的这一帧实际显示在屏幕上的时间点
                val presentationTimeMs = presentationTimeUs / 1000
                val renderTimeMs = renderTimeNanos / 1000000L

                // 计算从"应该显示"到"实际显示"的延迟
                val delta = renderTimeMs - presentationTimeMs

                // 过滤掉异常值
                if (delta >= 0 && delta < 1000) {
                    activeWindowVideoStats.renderingTimeMs += delta
                    activeWindowVideoStats.totalTimeMs += delta
                }
            }, null)
        }
    }

    override fun setup(format: Int, width: Int, height: Int, redrawRate: Int): Int {
        this.initialWidth = width
        this.initialHeight = height
        requiredInputBufferSize = 0
        synchronized(decoderConfigurationLock) {
            decoderConfigurationTracker.reset(width, height)
            decoderConfigurationDirty = false
        }
        this.videoFormat = format
        this.refreshRate = redrawRate

        if (format == MoonBridge.VIDEO_FORMAT_PYROWAVE) {
            pyrowaveDecoder.reset()
            pyrowaveStopPosted.set(false)
            val hdrMode = pyrowaveHdrMode()
            pyrowaveNegotiatedDynamicHdr = MoonBridge.getNegotiatedDynamicHdrFormat()
            val requestedDynamic = if (hdrMode != 0) PyrowaveDynamicHdrPolicy.formatForSelection(prefs.hdrMode) else 0
            if (pyrowaveNegotiatedDynamicHdr != requestedDynamic) {
                LimeLog.warning("PyroWave dynamic HDR mismatch: requested=$requestedDynamic negotiated=$pyrowaveNegotiatedDynamicHdr")
                return -1
            }
            if (!recreatePyrowaveDecoder(width, height)) {
                LimeLog.warning("PyroWave decoder initialization failed")
                return -1
            }
            LimeLog.info("PyroWave decoder initialized for ${width}x$height gpu=${pyrowaveDecoder.isGpu}")
            return 0
        }

        val negotiatedBitDepth = if ((format and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0) 10 else 8
        LimeLog.info("Decoder setup: videoFormat=0x${format.toString(16)} negotiatedBitDepth=$negotiatedBitDepth")

        // Async codec mode (API 30+)
        this.asyncModeEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        if (asyncModeEnabled) {
            codecCallbackThread = HandlerThread("Video - Codec", Process.THREAD_PRIORITY_DISPLAY)
            codecCallbackThread!!.start()
            codecCallbackHandler = Handler(codecCallbackThread!!.looper)
            LimeLog.info("MediaCodec async mode enabled")
        }

        return initializeDecoder(false)
    }

    private fun isCodecRecoveryActive(recovery: CodecGeneration): Boolean =
        !stopping && recovery === codecGeneration

    private fun requestCodecRecovery(recovery: CodecGeneration, type: Int): Boolean {
        val recoveryType = recovery.recoveryType
        while (isCodecRecoveryActive(recovery)) {
            val pending = recoveryType.get()
            // Requests only promote existing work. STOPPED also defeats a CAS from a thread that
            // observed an active decoder just before prepareForStop() retired its request state.
            if (pending >= type) return false
            if (recoveryType.compareAndSet(pending, type)) return true
        }
        return false
    }

    // All threads that interact with the MediaCodec instance must call this function regularly!
    private fun doCodecRecoveryIfRequired(quiescenceFlag: Int, recovery: CodecGeneration): Boolean {
        val recoveryType = recovery.recoveryType
        if (!isCodecRecoveryActive(recovery) || recoveryType.get() == CR_RECOVERY_TYPE_NONE) return false

        var recoveryFailure: RendererException? = null

        // We need some sort of recovery, so quiesce all threads before starting that
        synchronized(codecRecoveryMonitor) {
            // Stop or recovery may have completed while this thread waited for the monitor.
            if (!isCodecRecoveryActive(recovery)) return false
            if (recoveryType.get() == CR_RECOVERY_TYPE_NONE) return true

            if (!framePacingController.hasActiveTimingThread()) {
                // If we have no frame pacing thread, mark it as quiesced right now.
                codecRecoveryThreadQuiescedFlags = codecRecoveryThreadQuiescedFlags or CR_FLAG_CHOREOGRAPHER
            }

            if (asyncModeEnabled) {
                // In async mode there is no renderer thread; auto-quiesce its flag
                codecRecoveryThreadQuiescedFlags = codecRecoveryThreadQuiescedFlags or CR_FLAG_RENDER_THREAD
            }

            codecRecoveryThreadQuiescedFlags = codecRecoveryThreadQuiescedFlags or quiescenceFlag

            // This is the final thread to quiesce, so let's perform the codec recovery now.
            if (codecRecoveryThreadQuiescedFlags == CR_FLAG_ALL) {
                var recoveryComplete = false
                var recoveryPasses = 0
                while (!recoveryComplete) {
                    if (recoveryPasses >= CR_MAX_TRIES) {
                        val failure = IllegalStateException(
                            "Decoder configuration did not settle after $recoveryPasses recovery passes"
                        )
                        notifyCrashOnce(failure)
                        throw RendererException(createDiagnostics(), failure)
                    }
                    recoveryPasses++

                    // Input and output buffers are invalidated by stop() and reset().
                    recovery.nextInputBuffer = null
                    recovery.nextInputBufferIndex = -1
                    framePacingController.clearBuffers()
                    recovery.availableInputBuffers?.clear()

                    // If we just need a flush, do so now with all threads quiesced.
                    if (recoveryType.get() == CR_RECOVERY_TYPE_FLUSH) {
                        LimeLog.warning("Flushing decoder")
                        try {
                            videoDecoder!!.flush()
                            if (asyncModeEnabled) {
                                videoDecoder!!.start() // Resume async callbacks after flush
                            }
                            recoveryType.set(CR_RECOVERY_TYPE_NONE)
                        } catch (e: IllegalStateException) {
                            e.printStackTrace()

                            // Something went wrong during the restart, let's use a bigger hammer
                            // and try a reset instead.
                            recoveryType.set(CR_RECOVERY_TYPE_RESTART)
                        }
                    }

                    // We don't count flushes as codec recovery attempts
                    if (recoveryType.get() != CR_RECOVERY_TYPE_NONE) {
                        codecRecoveryAttempts++
                        LimeLog.info("Codec recovery attempt: $codecRecoveryAttempts")
                    }

                    // For "recoverable" exceptions, we can just stop, reconfigure, and restart.
                    if (!decoderConfigurationDirty && recoveryType.get() == CR_RECOVERY_TYPE_RESTART) {
                        LimeLog.warning("Trying to restart decoder after CodecException")
                        try {
                            videoDecoder!!.stop()
                            configureAndStartDecoder(configuredFormat!!)
                            recoveryType.set(CR_RECOVERY_TYPE_NONE)
                        } catch (e: IllegalArgumentException) {
                            e.printStackTrace()

                            // Our Surface is probably invalid, so just stop
                            stopping = true
                            recoveryType.set(CR_RECOVERY_TYPE_NONE)
                        } catch (e: IllegalStateException) {
                            e.printStackTrace()

                            // Something went wrong during the restart, let's use a bigger hammer
                            // and try a reset instead.
                            recoveryType.set(CR_RECOVERY_TYPE_RESET)
                        }
                    }

                    // For "non-recoverable" exceptions on L+, we can call reset() to recover
                    // without having to recreate the entire decoder again.
                    if (!decoderConfigurationDirty && recoveryType.get() == CR_RECOVERY_TYPE_RESET) {
                        LimeLog.warning("Trying to reset decoder after CodecException")
                        try {
                            videoDecoder!!.reset()
                            configureAndStartDecoder(configuredFormat!!)
                            recoveryType.set(CR_RECOVERY_TYPE_NONE)
                        } catch (e: IllegalArgumentException) {
                            e.printStackTrace()

                            // Our Surface is probably invalid, so just stop
                            stopping = true
                            recoveryType.set(CR_RECOVERY_TYPE_NONE)
                        } catch (e: IllegalStateException) {
                            e.printStackTrace()

                            // Something went wrong during the reset, we'll have to resort to
                            // releasing and recreating the decoder now.
                        }
                    }

                    // If we _still_ haven't managed to recover, go for the nuclear option and just
                    // throw away the old decoder and reinitialize a new one from scratch.
                    if (decoderConfigurationDirty || recoveryType.get() == CR_RECOVERY_TYPE_RESET) {
                        LimeLog.warning(
                            if (decoderConfigurationDirty) {
                                "Recreating decoder for updated stream dimensions"
                            } else {
                                "Trying to recreate decoder after CodecException"
                            }
                        )
                        videoDecoder!!.release()

                        try {
                            val err = initializeDecoder(true)
                            if (err != 0) {
                                throw IllegalStateException("Decoder reset failed: $err")
                            }
                            recoveryType.set(CR_RECOVERY_TYPE_NONE)
                        } catch (e: IllegalArgumentException) {
                            e.printStackTrace()

                            // Our Surface is probably invalid, so just stop
                            stopping = true
                            recoveryType.set(CR_RECOVERY_TYPE_NONE)
                        } catch (e: IllegalStateException) {
                            // End the stream and let the existing recovery cleanup wake waiters.
                            stopping = true
                            recoveryFailure = RendererException(createDiagnostics(), e)
                        }
                    }

                    // A resolution callback may arrive while initializeDecoder() is configuring
                    // an older snapshot. Finish only after the latest required generation has
                    // been configured and the quiescence state can be released atomically with it.
                    synchronized(decoderConfigurationLock) {
                        if (decoderConfigurationDirty && !stopping) {
                            if (recoveryType.get() == CR_RECOVERY_TYPE_NONE) {
                                recoveryType.set(CR_RECOVERY_TYPE_RESTART)
                            }
                        } else {
                            if (stopping) {
                                decoderConfigurationDirty = false
                            }
                            recoveryType.set(CR_RECOVERY_TYPE_NONE)
                            videoDecoder?.let(framePacingController::updateDecoder)
                            codecRecoveryThreadQuiescedFlags = 0
                            (codecRecoveryMonitor as Object).notifyAll()
                            recoveryComplete = true
                        }
                    }
                }
            } else {
                // If we haven't quiesced all threads yet, wait to be signalled after recovery.
                // The final thread to be quiesced will handle the codec recovery.
                while (isCodecRecoveryActive(recovery) && recoveryType.get() != CR_RECOVERY_TYPE_NONE) {
                    try {
                        LimeLog.info("Waiting to quiesce decoder threads: $codecRecoveryThreadQuiescedFlags")
                        (codecRecoveryMonitor as Object).wait(1000)
                    } catch (e: InterruptedException) {
                        e.printStackTrace()

                        // InterruptedException clears the thread's interrupt status. Since we can't
                        // handle that here, we will re-interrupt the thread to set the interrupt
                        // status back to true.
                        Thread.currentThread().interrupt()

                        break
                    }
                }
            }
        }

        // Report after releasing the monitor so connection teardown can join recovery waiters.
        recoveryFailure?.let {
            it.printStackTrace()
            notifyCrashOnce(it)
        }
        return true
    }

    // Returns true if the exception is transient
    /** Report a fatal renderer error to the crash listener exactly once. */
    private fun notifyCrashOnce(e: Exception) {
        if (!reportedCrash) {
            reportedCrash = true
            crashListener.notifyCrash(e)
        }
    }

    private fun handleDecoderException(e: IllegalStateException, recovery: CodecGeneration): Boolean {
        if (!isCodecRecoveryActive(recovery)) return false

        if (e is CodecException) {
            if (e.isTransient) {
                LimeLog.warning(e.diagnosticInfo)
                return true
            }
            LimeLog.severe(e.diagnosticInfo)
        }

        if (codecRecoveryAttempts < CR_MAX_TRIES) {
            val recoverable = e is CodecException && e.isRecoverable
            val type = if (recoverable) CR_RECOVERY_TYPE_RESTART else CR_RECOVERY_TYPE_RESET
            if (requestCodecRecovery(recovery, type)) {
                val action = if (recoverable) "restart" else "reset"
                LimeLog.info("Decoder requires $action for ${e.javaClass.simpleName}")
                e.printStackTrace()
            }
            // Recovery happens when all active workers reach doCodecRecoveryIfRequired().
            return false
        }

        // Only throw if we're not in the middle of codec recovery
        if (isCodecRecoveryActive(recovery) && recovery.recoveryType.get() == CR_RECOVERY_TYPE_NONE) {
            //
            // There seems to be a race condition with decoder/surface teardown causing some
            // decoders to to throw IllegalStateExceptions even before 'stopping' is set.
            // To workaround this while allowing real exceptions to propagate, we will eat the
            // first exception. If we are still receiving exceptions 3 seconds later, we will
            // throw the original exception again.
            //
            if (initialException != null) {
                // This isn't the first time we've had an exception processing video
                if (SystemClock.uptimeMillis() - initialExceptionTimestamp >= EXCEPTION_REPORT_DELAY_MS) {
                    // It's been over 3 seconds and we're still getting exceptions. Stop the
                    // decode pipeline first (the crash listener terminates the stream via
                    // the standard failure path, which does network work), then report the
                    // failure. Throwing from here would escape the codec callback (or sync
                    // submit) thread and kill the whole process.
                    stopping = true
                    notifyCrashOnce(initialException!!)
                }
            } else {
                // This is the first exception we've hit
                initialException = RendererException(createDiagnostics(), e)
                initialExceptionTimestamp = SystemClock.uptimeMillis()
            }
        }

        // Not transient
        return false
    }

    /**
     * Delivers a decoded frame to the appropriate output path based on frame pacing mode.
     * Called only from the async output callback (onOutputBufferAvailable); the sync
     * renderer thread in startRendererThread() releases output buffers directly and does
     * not go through this method.
     */
    private fun deliverDecodedFrame(
        pacing: FramePacingController, codec: MediaCodec, recovery: CodecGeneration,
        bufferIndex: Int, senderPtsUs: Long, pacingPtsUs: Long,
    ) {
        if (prefs.framePacing == PreferenceConfiguration.FRAME_PACING_BALANCED ||
            prefs.framePacing == PreferenceConfiguration.FRAME_PACING_EXPERIMENTAL_LOW_LATENCY ||
            prefs.framePacing == PreferenceConfiguration.FRAME_PACING_PRECISE_SYNC
        ) {
            // Buffered modes - queue for frame pacing controller
            pacing.offerOutputBuffer(bufferIndex, senderPtsUs, pacingPtsUs)
        } else {
            // Direct render modes (MIN_LATENCY, MAX_SMOOTHNESS, CAP_FPS)
            try {
                if (prefs.framePacing == PreferenceConfiguration.FRAME_PACING_MAX_SMOOTHNESS ||
                    prefs.framePacing == PreferenceConfiguration.FRAME_PACING_CAP_FPS
                ) {
                    if (useHostCadencePacing && pacingPtsUs >= 0) {
                        // host-cadence 呈现：按主机出帧节奏复现，去抖时钟给出精确呈现时刻。
                        // 偏平滑档(MAX_SMOOTHNESS/CAP_FPS)权衡少量缓冲延迟换取无判抖，语义相符。
                        val fps = if (refreshRate > 0) refreshRate else 60
                        val frameIntervalNs = 1_000_000_000L / fps
                        codec.releaseOutputBuffer(bufferIndex, hostCadenceClock.presentTimeNs(pacingPtsUs, frameIntervalNs))
                    } else {
                        codec.releaseOutputBuffer(bufferIndex, 0)
                    }
                } else {
                    codec.releaseOutputBuffer(bufferIndex, System.nanoTime())
                }
                activeWindowVideoStats.totalFramesRendered++
                recovery.intervals.recordFrame()
                // 兜底首帧通知（API < 23 没有 OnFrameRenderedListener，buffered 模式也走这里之外的路径）
                // 这里 release 已发出，SurfaceFlinger 会在下一次 vsync 合成；UI 层 dismiss 时再延一帧能避开缝隙。
                if (!firstFrameDelivered) {
                    firstFrameDelivered = true
                    try { firstFrameCallback?.invoke() } catch (_: Throwable) {}
                    requestFramegenOutputSurfaceSwitch("first released frame")
                }
            } catch (e: IllegalStateException) {
                handleDecoderException(e, recovery)
            }
        }
    }

    /**
     * Sets up the async MediaCodec callback for event-driven input/output buffer handling.
     * Must be called before configure() on API 30+.
     */
    private fun setupAsyncCallback() {
        if (!asyncModeEnabled || videoDecoder == null) return

        val pacing = framePacingController
        val recovery = codecGeneration
        val inputs = recovery.availableInputBuffers!!
        inputs.clear()
        videoDecoder!!.setCallback(object : MediaCodec.Callback() {
            private fun active(codec: MediaCodec) =
                isCodecRecoveryActive(recovery) && pacing === framePacingController && codec === videoDecoder

            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                if (active(codec)) {
                    if (!inputs.offer(index)) {
                        LimeLog.warning("Async input buffer queue overflow; flushing decoder")
                        requestCodecRecovery(recovery, CR_RECOVERY_TYPE_FLUSH)
                    }
                }
            }

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: BufferInfo) {
                if (!active(codec)) return

                recordResolutionOutput(codec, index, info.presentationTimeUs)

                numFramesOut++
                hdr10PlusOutputObserver.observeOutput(codec, index, info.presentationTimeUs)

                // Deliver to frame pacing. Remove the host PTS before decoder-time tracking,
                // because calculateDecoderTime() removes the paired enqueue entry.
                val hostPtsUs = if (needsHostPtsMapping) {
                    frameTimestampTracker.takeHostPresentationTime(info.presentationTimeUs, -1L)
                } else {
                    -1L
                }

                val pacingPtsUs = if (hostPtsUs < 0 && needsHostPtsMapping) {
                    frameTimestampTracker.takeLocalPresentationTime(info.presentationTimeUs)
                } else hostPtsUs

                // Calculate decoder time
                val delta = calculateDecoderTime(info.presentationTimeUs)
                if (delta >= 0 && delta < 1000) {
                    activeWindowVideoStats.decoderTimeMs += delta
                    if (!USE_FRAME_RENDER_TIME) {
                        activeWindowVideoStats.totalTimeMs += delta
                    }
                }

                deliverDecodedFrame(pacing, codec, recovery, index, hostPtsUs, pacingPtsUs)

                if (active(codec)) doCodecRecoveryIfRequired(CR_FLAG_RENDER_THREAD, recovery)
            }

            override fun onError(codec: MediaCodec, e: CodecException) {
                if (!active(codec)) return
                handleDecoderException(e, recovery)
                doCodecRecoveryIfRequired(CR_FLAG_RENDER_THREAD, recovery)
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                if (active(codec)) handleOutputFormatChanged(format, "async")
            }
        }, codecCallbackHandler)
    }

    private fun startRendererThread() {
        if (asyncModeEnabled) {
            // In async mode, output is handled by onOutputBufferAvailable callback.
            // No renderer thread needed.
            return
        }

        val pacing = framePacingController
        val recovery = codecGeneration
        rendererThread = object : Thread() {
            override fun run() {
                // Create PerformanceHint session for this thread
                perfBoostManager.createHintSession(refreshRate)

                val info = BufferInfo()
                while (!stopping) {
                    val codec = videoDecoder ?: return
                    if (pacing !== framePacingController) return
                    try {
                        // Try to output a frame
                        var outIndex = codec.dequeueOutputBuffer(info, 50000)
                        if (stopping || pacing !== framePacingController) return
                        if (outIndex >= 0) {
                            hdr10PlusOutputObserver.observeOutput(codec, outIndex, info.presentationTimeUs)
                            var presentationTimeUs = info.presentationTimeUs
                            var lastIndex = outIndex

                            numFramesOut++

                            // Render the latest frame now if frame pacing isn't in balanced mode or Surface Flinger mode
                            if (prefs.framePacing != PreferenceConfiguration.FRAME_PACING_BALANCED &&
                                prefs.framePacing != PreferenceConfiguration.FRAME_PACING_EXPERIMENTAL_LOW_LATENCY &&
                                prefs.framePacing != PreferenceConfiguration.FRAME_PACING_PRECISE_SYNC
                            ) {
                                // Get the last output buffer in the queue
                                while (codec.dequeueOutputBuffer(info, 0).also { outIndex = it } >= 0) {
                                    hdr10PlusOutputObserver.observeOutput(codec, outIndex, info.presentationTimeUs)
                                    codec.releaseOutputBuffer(lastIndex, false)

                                    numFramesOut++

                                    lastIndex = outIndex
                                    presentationTimeUs = info.presentationTimeUs
                                }

                                recordResolutionOutput(codec, lastIndex, presentationTimeUs)
                                if (prefs.framePacing == PreferenceConfiguration.FRAME_PACING_MAX_SMOOTHNESS ||
                                    prefs.framePacing == PreferenceConfiguration.FRAME_PACING_CAP_FPS
                                ) {
                                    // In max smoothness or cap FPS mode, we want to never drop frames
                                    // Use a PTS that will cause this frame to never be dropped
                                    codec.releaseOutputBuffer(lastIndex, 0)
                                } else {
                                    // Use a PTS that will cause this frame to be dropped if another comes in within
                                    // the same V-sync period
                                    codec.releaseOutputBuffer(lastIndex, System.nanoTime())
                                }

                                activeWindowVideoStats.totalFramesRendered++
                                recovery.intervals.recordFrame()
                            } else {
                                // Buffered modes: deliver to frame pacing controller
                                recordResolutionOutput(codec, lastIndex, presentationTimeUs)
                                val hostPtsUs = if (pacing.burstBufferEnabled) {
                                    frameTimestampTracker.takeHostPresentationTime(presentationTimeUs, -1L)
                                } else -1L
                                pacing.offerOutputBuffer(lastIndex, hostPtsUs, pacingPtsUs = -1L)
                            }

                            // Add delta time to the totals (excluding probable outliers)
                            val delta = calculateDecoderTime(presentationTimeUs)
                            if (delta >= 0 && delta < 1000) {
                                activeWindowVideoStats.decoderTimeMs += delta
                                if (!USE_FRAME_RENDER_TIME) {
                                    activeWindowVideoStats.totalTimeMs += delta
                                }
                                // Report to PerformanceHintManager for DVFS optimization
                                perfBoostManager.reportActualWorkDuration(delta * 1000000L)
                            }
                        } else {
                            when (outIndex) {
                                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                    handleOutputFormatChanged(codec.outputFormat, "sync")
                                }
                                MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                                else -> {}
                            }
                        }
                    } catch (e: IllegalStateException) {
                        if (pacing === framePacingController) handleDecoderException(e, recovery)
                    } finally {
                        if (pacing === framePacingController) doCodecRecoveryIfRequired(CR_FLAG_RENDER_THREAD, recovery)
                    }
                }
            }
        }
        rendererThread!!.name = "Video - Renderer (MediaCodec)"
        rendererThread!!.priority = Thread.NORM_PRIORITY + 2
        rendererThread!!.start()
    }

    private fun fetchNextInputBuffer(recovery: CodecGeneration): Boolean {
        if (!isCodecRecoveryActive(recovery)) return false
        val startTime: Long
        val codecRecovered: Boolean

        if (recovery.nextInputBuffer != null) {
            // We already have an input buffer
            return true
        }

        startTime = SystemClock.uptimeMillis()

        // A failed codec reset/reconfiguration leaves videoDecoder null. Use one snapshot so a
        // concurrent release surfaces as a handled IllegalStateException rather than an NPE.
        val decoder = videoDecoder ?: return false
        if (!isCodecRecoveryActive(recovery)) return false

        try {
            // If we don't have an input buffer index yet, fetch one now
            if (asyncModeEnabled) {
                // Async mode: input buffers arrive via onInputBufferAvailable callback
                val inputs = recovery.availableInputBuffers!!
                while (recovery.nextInputBufferIndex < 0 && isCodecRecoveryActive(recovery)) {
                    try {
                        val index = inputs.poll(1, TimeUnit.SECONDS)
                        if (!isCodecRecoveryActive(recovery)) return false
                        if (index != null) {
                            recovery.nextInputBufferIndex = index
                        }
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
            } else {
                // Sync mode: poll the decoder directly
                while (recovery.nextInputBufferIndex < 0 && isCodecRecoveryActive(recovery)) {
                    val index = decoder.dequeueInputBuffer(5000)
                    if (!isCodecRecoveryActive(recovery)) return false
                    recovery.nextInputBufferIndex = index
                }
            }

            // Get the backing ByteBuffer for the input buffer index
            if (!isCodecRecoveryActive(recovery)) return false
            if (recovery.nextInputBufferIndex >= 0) {
                // Using the new getInputBuffer() API on Lollipop allows
                // the framework to do some performance optimizations for us
                recovery.nextInputBuffer = decoder.getInputBuffer(recovery.nextInputBufferIndex)
                if (recovery.nextInputBuffer == null) {
                    // According to the Android docs, getInputBuffer() can return null "if the
                    // index is not a dequeued input buffer". I don't think this ever should
                    // happen but if it does, let's try to get a new input buffer next time.
                    recovery.nextInputBufferIndex = -1
                }
            }
        } catch (e: IllegalStateException) {
            handleDecoderException(e, recovery)
            return false
        } finally {
            codecRecovered = doCodecRecoveryIfRequired(CR_FLAG_INPUT_THREAD, recovery)
        }

        // If codec recovery is required, always return false to ensure the caller will request
        // an IDR frame to complete the codec recovery.
        if (codecRecovered) {
            return false
        }

        // prepareForStop() deliberately breaks the input-buffer wait above. If the codec was
        // backpressured for several seconds (for example after heavy packet loss), deltaMs may
        // exceed the decoder-hang threshold by the time the user exits the stream. Treating that
        // expected shutdown wake-up as a hang records a false decoder crash on the next launch.
        if (!isCodecRecoveryActive(recovery)) {
            return false
        }

        val deltaMs = (SystemClock.uptimeMillis() - startTime).toInt()

        if (deltaMs >= 20) {
            LimeLog.warning("Dequeue input buffer ran long: $deltaMs ms")
        }

        if (recovery.nextInputBuffer == null) {
            // We've been hung for 5 seconds and no other exception was reported,
            // so generate a decoder hung exception
            if (deltaMs >= 5000 && initialException == null) {
                val decoderHungException = DecoderHungException(deltaMs)
                notifyCrashOnce(decoderHungException)
                throw RendererException(createDiagnostics(), decoderHungException)
            }

            return false
        }

        return true
    }

    override fun start() {
        if (pyrowaveDecoderActive) {
            return
        }
        startRendererThread()
        framePacingController.start(videoDecoder!!, refreshRate)

        // Start thermal monitoring to warn about throttling
        perfBoostManager.startThermalMonitoring { status ->
            LimeLog.warning("Severe thermal throttling (status $status), consider reducing stream quality")
        }
    }

    // !!! May be called even if setup()/start() fails !!!
    fun prepareForStop() {
        // Let the decoding code know to ignore codec exceptions now
        stopping = true

        // Release waiters before stopping the timing thread that participates in recovery.
        synchronized(codecRecoveryMonitor) {
            codecGeneration.recoveryType.set(CR_RECOVERY_TYPE_STOPPED)
            codecRecoveryThreadQuiescedFlags = 0
            (codecRecoveryMonitor as Object).notifyAll()
        }

        // Clear timestamp tracking map
        clearTimestampTracking()

        // Halt the rendering thread
        rendererThread?.interrupt()

        // Stop frame pacing threads (Choreographer, PreciseSync)
        framePacingController.prepareForStop()
    }

    override fun stop() {
        cancelResolutionFrameWait()
        if (pyrowaveDecoderActive) {
            stopping = true
            return
        }
        // May be called already, but we'll call it now to be safe
        prepareForStop()

        // Wait for frame pacing threads (Choreographer, PreciseSync)
        framePacingController.joinThreads()

        // Wait for the renderer thread to shut down (sync mode only)
        if (rendererThread != null) {
            try {
                rendererThread!!.join()
            } catch (e: InterruptedException) {
                e.printStackTrace()
                Thread.currentThread().interrupt()
            }
        }

        // Close performance management
        perfBoostManager.close()
    }

    override fun cleanup() {
        destroyPyrowaveDecoder()
        currentHdrMetadata = null
        dolbyVisionRoutingActive = false
        dolbyVisionInputTrimActive = false
        if (videoDecoder != null) {
            try {
                videoDecoder!!.release()
            } catch (e: Exception) {
                // Ignore exceptions during shutdown
                LimeLog.warning("Exception during decoder release: " + e.message)
            }
        }
        clearTimestampTracking()

        // Stop codec callback thread (async mode)
        if (codecCallbackThread != null) {
            codecCallbackThread!!.quitSafely()
            codecCallbackThread = null
        }
    }

    override fun setHdrMode(enabled: Boolean, hdrMetadata: ByteArray?) {
        // The host state is still needed by diagnostics even though PyroWave
        // does not use a MediaCodec instance or its recovery state machine.
        hdr10PlusOutputObserver.onHostHdrMode(enabled)
        if (videoFormat == MoonBridge.VIDEO_FORMAT_PYROWAVE) {
            val negotiatedPyrowaveHdr = pyrowaveHdrMode() != 0
            if (enabled != negotiatedPyrowaveHdr) {
                // The PyroWave bitstream and swapchain color space are fixed
                // for the RTSP session. Do not keep presenting SDR through an
                // HDR swapchain (or vice versa); let the existing connection
                // recovery path renegotiate a compatible codec.
                failPyrowaveSession("PyroWave HDR mode changed during the session")
                return
            }
            val negotiatedPyrowaveHdrMode = pyrowaveHdrMode()
            if (pyrowaveDecoder.setHdrMetadata(enabled, hdrMetadata)) {
                currentHdrMetadata = PyrowaveHdrMetadata.updatedSnapshot(currentHdrMetadata, enabled, hdrMetadata)
            } else if (negotiatedPyrowaveHdrMode != 0) {
                failPyrowaveSession("Static HDR metadata could not be applied to the Vulkan Surface")
            }
            return
        }
        // The enabled flag is the authoritative stream HDR state. Static metadata may be absent
        // for HLG, NVIDIA GameStream, or a valid Sunshine HDR transition.

        // Dolby Vision mastering and mapping updates are carried in-band by the RPU.
        // Restarting an active DV codec for generic HDR static metadata can leave some
        // Qualcomm components with stale output-buffer IDs and a permanently black Surface.
        if (dolbyVisionRoutingActive) {
            // Keep the latest host metadata available if a later codec recovery must fall
            // back to HEVC. With no host metadata, the existing default metadata path remains.
            if (enabled && hdrMetadata != null) {
                currentHdrMetadata = hdrMetadata
            }
            LimeLog.info("Dolby Vision HDR state updated without codec restart: enabled=$enabled")
            return
        }

        // HDR metadata is only supported in Android 7.0 and later, so don't bother
        // restarting the codec on anything earlier than that.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (currentHdrMetadata != null && (!enabled || hdrMetadata == null)) {
                currentHdrMetadata = null
            } else if (enabled && hdrMetadata != null && !currentHdrMetadata.contentEquals(hdrMetadata)) {
                currentHdrMetadata = hdrMetadata
            } else {
                // Nothing to do
                return
            }

            // If we reach this point, we need to restart the MediaCodec instance to
            // pick up the HDR metadata change. This will happen on the next input
            // or output buffer.

            // HACK: Reset codec recovery attempt counter, since this is an expected "recovery"
            codecRecoveryAttempts = 0

            // Host metadata applies to the current decoder, even across a pause/resume.
            requestCodecRecovery(codecGeneration, CR_RECOVERY_TYPE_RESTART)
        }
    }

    override fun onResolutionChanged(width: Int, height: Int) {
        // The control channel can report the desktop size even when the stream is
        // scaled. For H.264 the SPS supplies the dimensions of the actual IDR.
        if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H264) != 0) return

        if (videoFormat == MoonBridge.VIDEO_FORMAT_PYROWAVE) {
            val changed = synchronized(decoderConfigurationLock) {
                width != initialWidth || height != initialHeight
            }
            if (!changed) {
                return
            }

            // Remember the new geometry before creating the replacement. If
            // creation fails, the bounded recovery path must retry the new
            // dimensions rather than repeatedly recreating the old decoder.
            synchronized(decoderConfigurationLock) {
                decoderConfigurationTracker.updateResolution(width, height)
                initialWidth = width
                initialHeight = height
            }

            // Create the replacement before destroying the current decoder. If
            // creation fails, the old handle cannot consume the new dimensions.
            if (!recreatePyrowaveDecoder(width, height)) {
                LimeLog.warning("PyroWave decoder could not be recreated for ${width}x$height")
                pyrowaveDecoder.destroy()
                recoverPyrowaveDecoder("resolution change to ${width}x$height")
                return
            }
            firstFrameDelivered = false
            lastFrameNumber = 0
            pyrowavePendingDiscardedFrames = 0
            activeWindowVideoStats.clear()
            activeWindowVideoStats.measurementStartTimestamp = SystemClock.uptimeMillis()
            LimeLog.info("PyroWave decoder recreated for ${width}x$height")
            return
        }

        updateMediaCodecResolution(width, height)
    }

    private fun updateMediaCodecResolution(
        width: Int, height: Int, recovery: CodecGeneration? = null,
    ): Boolean {
        val (previousWidth, previousHeight, needsRestart) = synchronized(decoderConfigurationLock) {
            // An old SPS belongs to its input worker. Host notifications update the current
            // stream configuration and target the decoder active when the change is recorded.
            if (recovery != null && !isCodecRecoveryActive(recovery)) return false
            if (width == initialWidth && height == initialHeight) {
                return false
            }

            val oldWidth = initialWidth
            val oldHeight = initialHeight
            val restartRequired = decoderConfigurationTracker.updateResolution(width, height)
            initialWidth = width
            initialHeight = height

            if (restartRequired) {
                decoderConfigurationDirty = true
                codecRecoveryAttempts = 0

                // Promote to restart: None->Restart or Flush->Restart. An in-progress full
                // rebuild observes the newer tracker generation and performs another pass.
                requestCodecRecovery(recovery ?: codecGeneration, CR_RECOVERY_TYPE_RESTART)
            }
            Triple(oldWidth, oldHeight, restartRequired)
        }

        LimeLog.info("Decoder notified of resolution change: ${previousWidth}x${previousHeight} -> ${width}x${height}")
        if (needsRestart) {
            LimeLog.info("New resolution exceeds decoder config, triggering codec restart")
        }
        return needsRestart
    }

    private fun publishPyrowavePerformanceIfDue(nowMs: Long) {
        if (activeWindowVideoStats.measurementStartTimestamp == 0L ||
            nowMs < activeWindowVideoStats.measurementStartTimestamp + 1000
        ) {
            return
        }

        val lastTwo = VideoStats()
        lastTwo.add(lastWindowVideoStats)
        lastTwo.add(activeWindowVideoStats)
        val fps = lastTwo.getFps()
        val renderedFrames = lastTwo.totalFramesRendered.coerceAtLeast(1)
        val totalFrames = lastTwo.totalFrames.coerceAtLeast(1)
        val decoderTimeMs = lastTwo.decoderTimeMs.toFloat() / renderedFrames
        val lostFrameRate = lastTwo.framesLost.toFloat() / totalFrames * 100
        val minHostProcessingLatency = lastTwo.minHostProcessingLatency.code.toFloat() / 10
        val maxHostProcessingLatency = lastTwo.maxHostProcessingLatency.code.toFloat() / 10
        val hostLatencyFrames = lastTwo.framesWithHostProcessingLatency.coerceAtLeast(1)
        val aveHostProcessingLatency =
            lastTwo.totalHostProcessingLatency.toFloat() / 10 / hostLatencyFrames
        val pyrowaveTimingFrames = lastTwo.pyrowaveTimingFrames
        val avePyrowaveDecodeTimeMs = if (pyrowaveTimingFrames > 0) {
            lastTwo.pyrowaveDecodeTimeUs.toFloat() / pyrowaveTimingFrames / 1000f
        } else {
            0f
        }
        val avePyrowavePresentTimeMs = if (pyrowaveTimingFrames > 0) {
            lastTwo.pyrowavePresentTimeUs.toFloat() / pyrowaveTimingFrames / 1000f
        } else {
            0f
        }
        val aveTotalProcessingTimeMs = if (lastTwo.totalFramesRendered > 0) {
            lastTwo.totalTimeMs.toFloat() / lastTwo.totalFramesRendered
        } else {
            0f
        }

        val performanceInfo = PerformanceInfo()
        performanceInfo.context = context
        performanceInfo.initialWidth = initialWidth
        performanceInfo.initialHeight = initialHeight
        performanceInfo.decoder = if (pyrowaveDecoder.isGpu) {
            "PyroWave (Vulkan Surface)"
        } else {
            "PyroWave (CPU staging)"
        }
        performanceInfo.totalFps = fps.totalFps
        performanceInfo.receivedFps = fps.receivedFps
        performanceInfo.renderedFps = fps.renderedFps
        performanceInfo.lostFrameRate = lostFrameRate
        performanceInfo.rttInfo = MoonBridge.getEstimatedRttInfo()
        performanceInfo.framesWithHostProcessingLatency = lastTwo.framesWithHostProcessingLatency
        val hdr10PlusRuntime = hdr10PlusOutputObserver.snapshot()
        performanceInfo.hdrFormat = PyrowaveHdrFormatPolicy.resolve(
            hdrEnabled = hdr10PlusRuntime.streamState == HdrStreamState.ENABLED,
            hdrStateKnown = hdr10PlusRuntime.streamState != HdrStreamState.UNKNOWN,
            hdrMode = pyrowaveHdrMode(),
            appliedDynamicFormat = pyrowaveDecoder.appliedDynamicHdrFormat,
        )
        performanceInfo.minHostProcessingLatency = minHostProcessingLatency
        performanceInfo.maxHostProcessingLatency = maxHostProcessingLatency
        performanceInfo.aveHostProcessingLatency = aveHostProcessingLatency
        performanceInfo.decodeTimeMs = decoderTimeMs
        performanceInfo.pyrowaveDecodeTimeMs = avePyrowaveDecodeTimeMs
        performanceInfo.pyrowavePresentTimeMs = avePyrowavePresentTimeMs
        performanceInfo.pyrowaveTimingFrames = pyrowaveTimingFrames
        performanceInfo.renderingLatencyMs = maxOf(0f, aveTotalProcessingTimeMs - decoderTimeMs)
        performanceInfo.totalTimeMs = aveTotalProcessingTimeMs
        performanceInfo.onePercentLowFps = codecGeneration.intervals.getOnePercentLowFps()

        perfListener.onPerfUpdateV(performanceInfo)
        perfListener.onPerfUpdateWG(performanceInfo)
        globalVideoStats.add(activeWindowVideoStats)
        lastWindowVideoStats.copy(activeWindowVideoStats)
        activeWindowVideoStats.clear()
        activeWindowVideoStats.measurementStartTimestamp = nowMs
    }

    private fun queueNextInputBuffer(
        recovery: CodecGeneration,
        timestampUs: Long,
        codecFlags: Int,
        hostPresentationTimeUs: Long = -1L,
        hasSenderTimestamp: Boolean = false,
    ): Boolean {
        val codecRecovered: Boolean
        val decoder = videoDecoder ?: return false
        if (!isCodecRecoveryActive(recovery)) return false

        try {
            // Record the enqueue time for this timestamp
            recordQueuedTimestamp(timestampUs, codecFlags, hostPresentationTimeUs, hasSenderTimestamp)

            val inputBuffer = recovery.nextInputBuffer!!
            val origSize = inputBuffer.position()
            val submitSize = if (dolbyVisionInputTrimActive) {
                DolbyVisionRpuTrimmer.trimmedLength(
                    inputBuffer,
                    offset = 0,
                    length = origSize,
                    isCodecConfig = (codecFlags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0,
                )
            } else {
                origSize
            }

            if (linearBlockEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Modern QueueRequest API with LinearBlock for potential copy-free path
                try {
                    val block = MediaCodec.LinearBlock.obtain(
                        Math.max(submitSize, 4096), codecNameArray!!
                    )!!
                    try {
                        val mapped = block.map()
                        inputBuffer.flip()
                        inputBuffer.limit(submitSize)
                        mapped.put(inputBuffer)

                        decoder.getQueueRequest(recovery.nextInputBufferIndex)
                            .setLinearBlock(block, 0, submitSize)
                            .setPresentationTimeUs(timestampUs)
                            .setFlags(codecFlags)
                            .queue()
                    } finally {
                        block.recycle()
                    }
                } catch (e: Exception) {
                    // Fall back to standard path on any failure
                    LimeLog.warning("LinearBlock failed, falling back: " + e.message)
                    linearBlockEnabled = false
                    inputBuffer.limit(submitSize)
                    inputBuffer.position(0)
                    decoder.queueInputBuffer(
                        recovery.nextInputBufferIndex,
                        0, submitSize, timestampUs, codecFlags
                    )
                }
            } else {
                decoder.queueInputBuffer(
                    recovery.nextInputBufferIndex,
                    0, submitSize,
                    timestampUs, codecFlags
                )
            }

            // We need a new buffer now
            recovery.nextInputBufferIndex = -1
            recovery.nextInputBuffer = null
        } catch (e: IllegalStateException) {
            if (handleDecoderException(e, recovery)) {
                // We encountered a transient error. In this case, just hold onto the buffer
                // (to avoid leaking it), clear it, and keep it for the next frame. We'll return
                // false to trigger an IDR frame to recover.
                recovery.nextInputBuffer!!.clear()
            } else {
                // We encountered a non-transient error. In this case, we will simply leak the
                // buffer because we cannot be sure we will ever succeed in queuing it.
                recovery.nextInputBufferIndex = -1
                recovery.nextInputBuffer = null
            }
            return false
        } finally {
            codecRecovered = doCodecRecoveryIfRequired(CR_FLAG_INPUT_THREAD, recovery)
        }

        // If codec recovery is required, always return false to ensure the caller will request
        // an IDR frame to complete the codec recovery.
        if (codecRecovered) {
            return false
        }

        // Fetch a new input buffer now while we have some time between frames
        // to have it ready immediately when the next frame arrives.
        //
        // We must propagate the return value here in order to properly handle
        // codec recovery happening in fetchNextInputBuffer(). If we don't, we'll
        // never get an IDR frame to complete the recovery process.
        return fetchNextInputBuffer(recovery)
    }

    private fun recordQueuedTimestamp(
        timestampUs: Long,
        codecFlags: Int,
        hostPresentationTimeUs: Long,
        hasSenderTimestamp: Boolean,
    ) {
        if ((codecFlags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return

        val trackHostPresentationTime = needsHostPtsMapping && hostPresentationTimeUs >= 0 &&
            (asyncModeEnabled || hasSenderTimestamp)
        frameTimestampTracker.recordFrame(
            timestampUs,
            SystemClock.uptimeMillis(),
            hostPresentationTimeUs,
            trackHostPresentationTime,
            fromSender = hasSenderTimestamp,
        )
    }

    private fun clearTimestampTracking() {
        frameTimestampTracker.clear()
    }

    @Suppress("deprecation")
    override fun submitDecodeUnit(
        decodeUnitData: ByteArray,
        decodeUnitLength: Int,
        decodeUnitType: Int,
        frameNumber: Int,
        frameType: Int,
        frameHostProcessingLatency: Char,
        receiveTimeUs: Long,
        enqueueTimeUs: Long,
        hostPresentationTimeUs: Long,
        hasSenderTimestamp: Boolean,
    ): Int = submitDecodeUnitWithMetadata(decodeUnitData, decodeUnitLength, decodeUnitType, frameNumber,
                                         frameType, frameHostProcessingLatency, receiveTimeUs, enqueueTimeUs,
                                         hostPresentationTimeUs, null, 0, hasSenderTimestamp)

    override fun submitPyrowaveDecodeUnit(
        decodeUnitData: ByteArray, decodeUnitLength: Int, decodeUnitType: Int,
        frameNumber: Int, frameType: Int, frameHostProcessingLatency: Char,
        receiveTimeUs: Long, enqueueTimeUs: Long, hostPresentationTimeUs: Long,
        frameMetadata: ByteArray?,
        locallyDiscardedFrames: Int,
    ): Int = submitDecodeUnitWithMetadata(decodeUnitData, decodeUnitLength, decodeUnitType, frameNumber,
                                         frameType, frameHostProcessingLatency, receiveTimeUs, enqueueTimeUs,
                                         hostPresentationTimeUs, frameMetadata, locallyDiscardedFrames, false)

    private fun codecConfigSize(): Long =
        vpsBuffers.sumOf { it.size.toLong() } +
            spsBuffers.sumOf { it.size.toLong() } + ppsBuffers.sumOf { it.size.toLong() }

    /** Returns false when reconfiguration invalidated the current frame and a new IDR is needed. */
    private fun ensureInputBufferCapacity(recovery: CodecGeneration, additionalBytes: Long): Boolean {
        if (!isCodecRecoveryActive(recovery)) return false
        val buffer = recovery.nextInputBuffer!!
        if (additionalBytes <= buffer.remaining()) return true

        val requiredSize = buffer.position().toLong() + additionalBytes
        val expandedSize = if (prefs.decoderInputBufferMode != DecoderInputBufferMode.FORCE_DISABLED &&
            codecRecoveryAttempts < CR_MAX_TRIES
        ) {
            DecoderInputBufferSizing.expandedInputSize(requiredSize, buffer.limit(), requiredInputBufferSize)
        } else null

        if (expandedSize == null) {
            val exception = IllegalArgumentException(
                "Decode unit length $requiredSize too large for input buffer ${buffer.limit()} " +
                    "(requested $requiredInputBufferSize)"
            )
            notifyCrashOnce(exception)
            throw RendererException(createDiagnostics(), exception)
        }

        LimeLog.warning("Growing decoder input buffer: ${buffer.limit()} -> $expandedSize (required $requiredSize)")
        requiredInputBufferSize = expandedSize
        // Reuse the existing quiescence protocol; never reconfigure while output threads use the codec.
        requestCodecRecovery(recovery, CR_RECOVERY_TYPE_RESTART)
        doCodecRecoveryIfRequired(CR_FLAG_INPUT_THREAD, recovery)
        return false
    }

    @Suppress("deprecation")
    private fun submitDecodeUnitWithMetadata(
        decodeUnitData: ByteArray, decodeUnitLength: Int, decodeUnitType: Int,
        frameNumber: Int, frameType: Int, frameHostProcessingLatency: Char,
        receiveTimeUs: Long, enqueueTimeUs: Long, hostPresentationTimeUs: Long,
        frameMetadata: ByteArray?,
        locallyDiscardedFrames: Int,
        hasSenderTimestamp: Boolean,
    ): Int {
        val recovery = codecGeneration
        if (!isCodecRecoveryActive(recovery) || isProcessingPaused) {
            // Don't bother if we're stopping or paused
            return MoonBridge.DR_OK
        }

        if (pyrowaveDecoderActive) {
            pyrowavePendingDiscardedFrames += locallyDiscardedFrames.coerceAtLeast(0)
            val decodeStartNs = SystemClock.elapsedRealtimeNanos()
            when (pyrowaveDecoder.submit(decodeUnitData, decodeUnitLength, frameMetadata)) {
                PyrowaveDecoderSession.SubmitResult.SUCCESS -> Unit
                PyrowaveDecoderSession.SubmitResult.FRAME_DROPPED ->
                    // Keep the last successfully presented frame visible.
                    // A single incomplete frame must not recreate the
                    // decoder or request an IDR.
                    return MoonBridge.DR_OK
                PyrowaveDecoderSession.SubmitResult.SURFACE_UNAVAILABLE -> return MoonBridge.DR_OK
                PyrowaveDecoderSession.SubmitResult.INACTIVE ->
                    return recoverPyrowaveDecoder("decoder handle unavailable at frame $frameNumber")
                PyrowaveDecoderSession.SubmitResult.RECOVERED,
                PyrowaveDecoderSession.SubmitResult.RETRYING,
                PyrowaveDecoderSession.SubmitResult.FATAL -> {
                    LimeLog.warning("PyroWave decode/present failed for frame $frameNumber")
                    // The session has already bounded the recovery attempt and
                    // recreated the handle when possible. Ask the host for a
                    // fresh intra frame; a fatal session is reported through
                    // the existing connection callback path.
                    return MoonBridge.DR_NEED_IDR
                }
            }
            pendingResolutionFrame?.let { pending ->
                val presentedSize = pyrowaveDecoder.lastPresentedSize
                if (presentedSize?.first == pending.tracker.width && presentedSize.second == pending.tracker.height) {
                    if (pendingResolutionFrame === pending) pendingResolutionFrame = null
                    pending.callback(presentedSize.first, presentedSize.second)
                }
            }
            val nowMs = SystemClock.uptimeMillis()
            if (activeWindowVideoStats.measurementStartTimestamp == 0L) {
                activeWindowVideoStats.measurementStartTimestamp = nowMs
            }
            val discardedFrames = pyrowavePendingDiscardedFrames
            pyrowavePendingDiscardedFrames = 0
            val framesLost = PyrowaveFrameAccounting.missingFrames(lastFrameNumber, frameNumber, discardedFrames)
            if (framesLost > 0) {
                activeWindowVideoStats.framesLost += framesLost
                activeWindowVideoStats.totalFrames += framesLost
                activeWindowVideoStats.frameLossEvents++
                perfListener.onVideoFrameLoss(framesLost, frameNumber)
            }
            lastFrameNumber = frameNumber
            activeWindowVideoStats.totalFramesReceived += 1 + discardedFrames
            activeWindowVideoStats.totalFrames += 1 + discardedFrames
            activeWindowVideoStats.totalFramesRendered++
            val pyrowaveTimings = pyrowaveDecoder.latestFrameTimings
            if (pyrowaveTimings.isValid) {
                activeWindowVideoStats.pyrowaveDecodeTimeUs += pyrowaveTimings.decodeTimeUs
                activeWindowVideoStats.pyrowavePresentTimeUs += pyrowaveTimings.presentTimeUs
                activeWindowVideoStats.pyrowaveTimingFrames++
            }
            recovery.intervals.recordFrame()
            val decodeTimeMs = (SystemClock.elapsedRealtimeNanos() - decodeStartNs) / 1_000_000L
            activeWindowVideoStats.decoderTimeMs += decodeTimeMs
            activeWindowVideoStats.totalTimeMs += decodeTimeMs
            if (frameHostProcessingLatency.code != 0) {
                if (activeWindowVideoStats.minHostProcessingLatency.code != 0) {
                    activeWindowVideoStats.minHostProcessingLatency =
                        minOf(activeWindowVideoStats.minHostProcessingLatency, frameHostProcessingLatency)
                } else {
                    activeWindowVideoStats.minHostProcessingLatency = frameHostProcessingLatency
                }
                activeWindowVideoStats.framesWithHostProcessingLatency++
            }
            activeWindowVideoStats.maxHostProcessingLatency =
                maxOf(activeWindowVideoStats.maxHostProcessingLatency, frameHostProcessingLatency)
            activeWindowVideoStats.totalHostProcessingLatency += frameHostProcessingLatency.code
            publishPyrowavePerformanceIfDue(nowMs)
            numFramesIn++
            if (!firstFrameDelivered) {
                firstFrameDelivered = true
                try { firstFrameCallback?.invoke() } catch (_: Throwable) {}
            }
            return MoonBridge.DR_OK
        }

        if (videoFormat == MoonBridge.VIDEO_FORMAT_PYROWAVE) {
            // Do not route a failed PyroWave session into MediaCodec with an
            // incompatible bitstream. Retry creation for a bounded period,
            // then stop the connection so the next connection can negotiate a
            // legacy format instead of displaying a permanent black frame.
            if (recreatePyrowaveDecoder()) {
                return MoonBridge.DR_NEED_IDR
            }
            return recoverPyrowaveDecoder("decoder handle unavailable")
        }

        if (needsIdrOnResume) {
            if (frameType != MoonBridge.FRAME_TYPE_IDR) {
                // Request an IDR frame to recover after resume
                return MoonBridge.DR_NEED_IDR
            }
            // We got our IDR frame
            needsIdrOnResume = false
        }

        if (lastFrameNumber == 0) {
            activeWindowVideoStats.measurementStartTimestamp = SystemClock.uptimeMillis()
        } else if (frameNumber > lastFrameNumber + 1) {
            // We can receive the same "frame" multiple times if it's an IDR frame.
            // In that case, each frame start NALU is submitted independently.
            val framesLost = frameNumber - lastFrameNumber - 1
            activeWindowVideoStats.framesLost += framesLost
            activeWindowVideoStats.totalFrames += framesLost
            activeWindowVideoStats.frameLossEvents++
            perfListener.onVideoFrameLoss(framesLost, frameNumber)
        }

        // Reset CSD data for each IDR frame
        if (lastFrameNumber != frameNumber && frameType == MoonBridge.FRAME_TYPE_IDR) {
            vpsBuffers.clear()
            spsBuffers.clear()
            ppsBuffers.clear()
        }

        lastFrameNumber = frameNumber

        // Flip stats windows roughly every second
        if (SystemClock.uptimeMillis() >= activeWindowVideoStats.measurementStartTimestamp + 1000) {
            val lastTwo = VideoStats()
            lastTwo.add(lastWindowVideoStats)
            lastTwo.add(activeWindowVideoStats)
            val fps = lastTwo.getFps()
            val decoder: String

            if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H264) != 0) {
                decoder = avcDecoder!!.name
            } else if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H265) != 0) {
                decoder = hevcDecoder!!.name
            } else if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_AV1) != 0) {
                decoder = av1Decoder!!.name
            } else {
                decoder = "(unknown)"
            }
            val decodeTimeMs = lastTwo.decoderTimeMs.toFloat() / lastTwo.totalFramesReceived
            val rttInfo = MoonBridge.getEstimatedRttInfo()
            val lostFrameRate = lastTwo.framesLost.toFloat() / lastTwo.totalFrames * 100
            val minHostProcessingLatency = lastTwo.minHostProcessingLatency.code.toFloat() / 10
            val maxHostProcessingLatency = lastTwo.minHostProcessingLatency.code.toFloat() / 10
            val aveHostProcessingLatency = lastTwo.totalHostProcessingLatency.toFloat() / 10 / lastTwo.framesWithHostProcessingLatency

            // 计算平均"解码+渲染"总时间
            var aveTotalProcessingTimeMs = 0f
            if (lastTwo.totalFramesRendered > 0) {
                aveTotalProcessingTimeMs = lastTwo.totalTimeMs.toFloat() / lastTwo.totalFramesRendered
            }

            // 计算平均"纯渲染延迟"
            // 注意：这里用总处理时间减去解码时间。如果结果为负，说明数据有抖动，取0即可。
            val avePureRenderingLatencyMs = Math.max(0f, aveTotalProcessingTimeMs - decodeTimeMs)

            val performanceInfo = PerformanceInfo()
            performanceInfo.context = context
            performanceInfo.initialWidth = initialWidth
            performanceInfo.initialHeight = initialHeight
            performanceInfo.decoder = decoder
            performanceInfo.sdr10ColorSpace = if (!requestedHdr &&
                (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0) {
                ColorRangePolicy.colorSpaceName(getPreferredColorSpace())
            } else null
            performanceInfo.totalFps = fps.totalFps
            performanceInfo.receivedFps = fps.receivedFps
            performanceInfo.renderedFps = fps.renderedFps
            performanceInfo.lostFrameRate = lostFrameRate
            performanceInfo.rttInfo = rttInfo
            performanceInfo.framesWithHostProcessingLatency = frameHostProcessingLatency.code
            val hdr10PlusRuntime = hdr10PlusOutputObserver.snapshot()
            val negotiatedDynamicHdr = MoonBridge.getNegotiatedDynamicHdrFormat()
            performanceInfo.hdrFormat = StreamHdrFormatPolicy.resolve(
                hdrEnabled = hdr10PlusRuntime.streamState == HdrStreamState.ENABLED,
                hdrStateKnown = hdr10PlusRuntime.streamState != HdrStreamState.UNKNOWN,
                isTenBitStream = (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_10BIT) != 0,
                isPqHdr = requestedHdr && HdrModePolicy.isPqMode(prefs.hdrMode),
                // An 8.4 selection whose negotiation fell through still rides
                // an HLG base layer — classify it as HLG, never SDR.
                isHlg = prefs.hdrMode == MoonBridge.HDR_MODE_HLG ||
                    prefs.hdrMode == MoonBridge.HDR_MODE_DOLBY_VISION_84,
                hdr10PlusConfigured = hdr10PlusRuntime.configured,
                hdr10PlusMetadataObserved = hdr10PlusRuntime.metadataObserved,
                dolbyVisionNegotiated = negotiatedDynamicHdr ==
                    MoonBridge.NEGOTIATED_DYNAMIC_HDR_DOLBY_VISION_PROFILE_81,
                dolbyVisionNegotiatedHlg = negotiatedDynamicHdr ==
                    MoonBridge.NEGOTIATED_DYNAMIC_HDR_DOLBY_VISION_PROFILE_84,
            )
            performanceInfo.minHostProcessingLatency = minHostProcessingLatency
            performanceInfo.maxHostProcessingLatency = maxHostProcessingLatency
            performanceInfo.aveHostProcessingLatency = aveHostProcessingLatency
            performanceInfo.decodeTimeMs = decodeTimeMs
            performanceInfo.renderingLatencyMs = avePureRenderingLatencyMs
            performanceInfo.totalTimeMs = aveTotalProcessingTimeMs
            performanceInfo.onePercentLowFps = codecGeneration.intervals.getOnePercentLowFps()

            perfListener.onPerfUpdateV(performanceInfo)
            perfListener.onPerfUpdateWG(performanceInfo)

            globalVideoStats.add(activeWindowVideoStats)
            lastWindowVideoStats.copy(activeWindowVideoStats)
            activeWindowVideoStats.clear()
            activeWindowVideoStats.measurementStartTimestamp = SystemClock.uptimeMillis()
        }

        var csdSubmittedForThisFrame = false

        // IDR frames require special handling for CSD buffer submission
        if (frameType == MoonBridge.FRAME_TYPE_IDR) {
            // H264 SPS
            if (decodeUnitType == MoonBridge.BUFFER_TYPE_SPS && (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H264) != 0) {
                numSpsIn++

                val sps = SpsPatcher.parseSps(decodeUnitData, decodeUnitLength)
                val size = SpsPatcher.pictureSize(sps)
                if (size.width <= 0 || size.height <= 0) return MoonBridge.DR_NEED_IDR
                if (updateMediaCodecResolution(size.width, size.height, recovery)) {
                    // Reconfiguration clears cached CSD and resets the SPS workarounds.
                    // Finish it before caching this SPS so the new codec gets this same IDR.
                    doCodecRecoveryIfRequired(CR_FLAG_INPUT_THREAD, recovery)
                    if (!isCodecRecoveryActive(recovery)) return MoonBridge.DR_OK
                    if (decoderConfigurationDirty) return MoonBridge.DR_NEED_IDR
                }
                if (!isCodecRecoveryActive(recovery)) return MoonBridge.DR_OK
                val patchedNalu = spsPatcher!!.patchSps(
                    sps, decodeUnitData, decodeUnitLength,
                    refFrameInvalidationActive, size, refreshRate
                )

                spsBuffers.add(patchedNalu)
                return MoonBridge.DR_OK
            } else if (decodeUnitType == MoonBridge.BUFFER_TYPE_VPS) {
                numVpsIn++

                // Batch this to submit together with other CSD per AOSP docs
                val naluBuffer = ByteArray(decodeUnitLength)
                System.arraycopy(decodeUnitData, 0, naluBuffer, 0, decodeUnitLength)
                vpsBuffers.add(naluBuffer)
                return MoonBridge.DR_OK
            }
            // Only the HEVC SPS hits this path (H.264 is handled above)
            else if (decodeUnitType == MoonBridge.BUFFER_TYPE_SPS) {
                numSpsIn++

                // Batch this to submit together with other CSD per AOSP docs
                val naluBuffer = ByteArray(decodeUnitLength)
                System.arraycopy(decodeUnitData, 0, naluBuffer, 0, decodeUnitLength)
                spsBuffers.add(naluBuffer)
                return MoonBridge.DR_OK
            } else if (decodeUnitType == MoonBridge.BUFFER_TYPE_PPS) {
                numPpsIn++

                // Batch this to submit together with other CSD per AOSP docs
                val naluBuffer = ByteArray(decodeUnitLength)
                System.arraycopy(decodeUnitData, 0, naluBuffer, 0, decodeUnitLength)
                ppsBuffers.add(naluBuffer)
                return MoonBridge.DR_OK
            } else if ((videoFormat and (MoonBridge.VIDEO_FORMAT_MASK_H264 or MoonBridge.VIDEO_FORMAT_MASK_H265)) != 0) {
                // If this is the first CSD blob or we aren't supporting fused IDR frames, we will
                // submit the CSD blob in a separate input buffer for each IDR frame.
                if (!submittedCsd || !fusedIdrFrame) {
                    if (!fetchNextInputBuffer(recovery)) {
                        return MoonBridge.DR_NEED_IDR
                    }

                    if (!ensureInputBufferCapacity(recovery, codecConfigSize())) {
                        return MoonBridge.DR_NEED_IDR
                    }

                    // Submit all CSD when we receive the first non-CSD blob in an IDR frame
                    for (vpsBuffer in vpsBuffers) {
                        recovery.nextInputBuffer!!.put(vpsBuffer)
                    }
                    for (spsBuffer in spsBuffers) {
                        recovery.nextInputBuffer!!.put(spsBuffer)
                    }
                    for (ppsBuffer in ppsBuffers) {
                        recovery.nextInputBuffer!!.put(ppsBuffer)
                    }

                    if (!queueNextInputBuffer(recovery, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) {
                        return MoonBridge.DR_NEED_IDR
                    }

                    // Remember that we already submitted CSD for this frame, so we don't do it
                    // again in the fused IDR case below.
                    csdSubmittedForThisFrame = true

                    // Remember that we submitted CSD globally for this MediaCodec instance
                    submittedCsd = true

                    if ((videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H264) != 0 && spsPatcher!!.needsBaselineSpsReplay) {
                        if (!replaySps(recovery)) {
                            return MoonBridge.DR_NEED_IDR
                        }

                        LimeLog.info("SPS replay complete")
                    }
                }
            }
        }

        if (frameHostProcessingLatency.code != 0) {
            if (activeWindowVideoStats.minHostProcessingLatency.code != 0) {
                activeWindowVideoStats.minHostProcessingLatency = minOf(activeWindowVideoStats.minHostProcessingLatency, frameHostProcessingLatency)
            } else {
                activeWindowVideoStats.minHostProcessingLatency = frameHostProcessingLatency
            }
            activeWindowVideoStats.framesWithHostProcessingLatency += 1
        }
        activeWindowVideoStats.maxHostProcessingLatency = maxOf(activeWindowVideoStats.maxHostProcessingLatency, frameHostProcessingLatency)
        activeWindowVideoStats.totalHostProcessingLatency += frameHostProcessingLatency.code

        activeWindowVideoStats.totalFramesReceived++
        activeWindowVideoStats.totalFrames++

        if (!FRAME_RENDER_TIME_ONLY) {
            // Count time from first packet received to enqueue time as receive time
            // We will count DU queue time as part of decoding, because it is directly
            // caused by a slow decoder.
            // receiveTimeUs and enqueueTimeUs are in microseconds, convert to milliseconds
            activeWindowVideoStats.totalTimeMs += (enqueueTimeUs - receiveTimeUs) / 1000
        }

        if (!fetchNextInputBuffer(recovery)) {
            return MoonBridge.DR_NEED_IDR
        }

        // Check the whole access unit before writing any CSD or payload into the codec buffer.
        val fusedCsdSize = if (frameType == MoonBridge.FRAME_TYPE_IDR && fusedIdrFrame && !csdSubmittedForThisFrame) {
            codecConfigSize()
        } else 0L
        if (!ensureInputBufferCapacity(recovery, decodeUnitLength.toLong() + fusedCsdSize)) {
            return MoonBridge.DR_NEED_IDR
        }

        var codecFlags = 0

        if (frameType == MoonBridge.FRAME_TYPE_IDR) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_SYNC_FRAME

            // If we are using fused IDR frames, submit the CSD with each IDR frame
            if (fusedIdrFrame && !csdSubmittedForThisFrame) {
                for (vpsBuffer in vpsBuffers) {
                    recovery.nextInputBuffer!!.put(vpsBuffer)
                }
                for (spsBuffer in spsBuffers) {
                    recovery.nextInputBuffer!!.put(spsBuffer)
                }
                for (ppsBuffer in ppsBuffers) {
                    recovery.nextInputBuffer!!.put(ppsBuffer)
                }
            }
        }

        var timestampUs = enqueueTimeUs
        if (timestampUs <= lastTimestampUs) {
            // We can't submit multiple buffers with the same timestamp
            // so bump it up by one before queuing
            timestampUs = lastTimestampUs + 1
        }
        lastTimestampUs = timestampUs

        numFramesIn++

        // Copy data from our buffer list into the input buffer
        recovery.nextInputBuffer!!.put(decodeUnitData, 0, decodeUnitLength)

        if (!queueNextInputBuffer(recovery, timestampUs, codecFlags, hostPresentationTimeUs, hasSenderTimestamp)) {
            return MoonBridge.DR_NEED_IDR
        }

        return MoonBridge.DR_OK
    }

    private fun replaySps(recovery: CodecGeneration): Boolean {
        if (!fetchNextInputBuffer(recovery)) {
            return false
        }

        val replayNalu = spsPatcher!!.buildReplaySps()
        if (!ensureInputBufferCapacity(recovery, replayNalu.size.toLong())) {
            return false
        }
        recovery.nextInputBuffer!!.put(replayNalu)

        // Queue the new SPS
        if (!queueNextInputBuffer(recovery, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) {
            return false
        }
        spsPatcher!!.onReplaySubmitted()
        return true
    }

    override fun getCapabilities(): Int {
        var capabilities = 0

        // Request the optimal number of slices per frame for this decoder
        capabilities = capabilities or MoonBridge.CAPABILITY_SLICES_PER_FRAME(optimalSlicesPerFrame)

        // Enable reference frame invalidation on supported hardware
        if (refFrameInvalidationAvc) {
            capabilities = capabilities or MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AVC
        }
        if (refFrameInvalidationHevc) {
            capabilities = capabilities or MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_HEVC
        }
        if (refFrameInvalidationAv1) {
            capabilities = capabilities or MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AV1
        }

        // common-c strips prepended HEVC SEI by default for legacy renderer compatibility.
        // Opt in only after the display/decoder HDR10+ preflight succeeds.
        if (hevcHdr10PlusEligible) {
            capabilities = capabilities or MoonBridge.CAPABILITY_PRESERVE_HEVC_SEI
        }

        // Enable direct submit for legacy codecs on supported hardware. The
        // common-c depacketizer explicitly suppresses this capability after
        // PyroWave is negotiated because PyroWave submission is blocking.
        if (directSubmit) {
            capabilities = capabilities or MoonBridge.CAPABILITY_DIRECT_SUBMIT
        }

        // Keep the capability flag in sync with the explicit format gate in
        // Game. Auto mode must not advertise PyroWave. Static and dynamic HDR
        // are eligible only when the GPU Surface decoder and color contract
        // are available; the negotiated dynamic format is checked by common-c
        // and the decoder session before media starts.
        val pyrowaveHdr = pyrowaveHdrMode() != 0
        if (prefs.videoFormat == PreferenceConfiguration.FormatOption.FORCE_PYROWAVE &&
            framegenSurface == null &&
            getPreferredColorSpace() == MoonBridge.COLORSPACE_REC_709 &&
            (!requestedHdr || pyrowaveHdr) &&
            pyrowavePreflightAvailable
        ) {
            capabilities = capabilities or MoonBridge.CAPABILITY_PYROWAVE
        }

        return capabilities
    }

    internal fun createDiagnostics(): RendererDiagnostics {
        val hdr10PlusRuntime = hdr10PlusOutputObserver.snapshot()
        val hdr10PlusSnapshot = hdr10PlusRuntime.metadata
        return RendererDiagnostics(
            numVpsIn = numVpsIn,
            numSpsIn = numSpsIn,
            numPpsIn = numPpsIn,
            numFramesIn = numFramesIn,
            numFramesOut = numFramesOut,
            videoFormat = videoFormat,
            initialWidth = initialWidth,
            initialHeight = initialHeight,
            refreshRate = refreshRate,
            bitrate = prefs.bitrate,
            framePacing = prefs.framePacing,
            consecutiveCrashCount = consecutiveCrashCount,
            adaptivePlayback = adaptivePlayback,
            refFrameInvalidationActive = refFrameInvalidationActive,
            fusedIdrFrame = fusedIdrFrame,
            hdr10PlusEligible = when {
                (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_H265) != 0 -> hevcHdr10PlusEligible
                (videoFormat and MoonBridge.VIDEO_FORMAT_MASK_AV1) != 0 -> av1Hdr10PlusEligible
                else -> false
            },
            hdr10PlusConfigured = hdr10PlusRuntime.configured,
            hdr10PlusOutputFramesQueried = hdr10PlusSnapshot.outputFramesQueried,
            hdr10PlusMetadataFrames = hdr10PlusSnapshot.metadataFrames,
            hdr10PlusMetadataChanges = hdr10PlusSnapshot.metadataChanges,
            hdr10PlusLastMetadataSize = hdr10PlusSnapshot.lastMetadataSize,
            hdr10PlusLastPresentationTimeUs = hdr10PlusSnapshot.lastPresentationTimeUs,
            hdr10PlusMetadataQueryFailures = hdr10PlusSnapshot.queryFailures,
            glRenderer = glRenderer,
            avcDecoder = avcDecoder,
            hevcDecoder = hevcDecoder,
            av1Decoder = av1Decoder,
            configuredFormat = configuredFormat,
            inputFormat = inputFormat,
            outputFormat = outputFormat,
            totalFramesReceived = globalVideoStats.totalFramesReceived.toLong(),
            totalFramesRendered = globalVideoStats.totalFramesRendered.toLong(),
            framesLost = globalVideoStats.framesLost.toLong(),
            frameLossEvents = globalVideoStats.frameLossEvents.toLong(),
            averageEndToEndLatency = getAverageEndToEndLatency(),
            averageDecoderLatency = getAverageDecoderLatency(),
        )
    }

    fun getAverageEndToEndLatency(): Int {
        val frameCount = if (videoFormat == MoonBridge.VIDEO_FORMAT_PYROWAVE) {
            globalVideoStats.totalFramesRendered
        } else {
            globalVideoStats.totalFramesReceived
        }
        if (frameCount == 0) {
            return 0
        }
        return (globalVideoStats.totalTimeMs / frameCount).toInt()
    }

    fun getAverageDecoderLatency(): Int {
        val frameCount = if (videoFormat == MoonBridge.VIDEO_FORMAT_PYROWAVE) {
            globalVideoStats.totalFramesRendered
        } else {
            globalVideoStats.totalFramesReceived
        }
        if (frameCount == 0) {
            return 0
        }
        return (globalVideoStats.decoderTimeMs / frameCount).toInt()
    }

    @SuppressLint("DefaultLocale")
    fun getSurfaceFlingerStats(): String? {
        if (prefs.framePacing != PreferenceConfiguration.FRAME_PACING_PRECISE_SYNC) {
            return null
        }

        if (globalVideoStats.totalFramesReceived == 0) {
            return null
        }

        return context.getString(
            R.string.stats_precise_sync,
            globalVideoStats.totalFramesRendered,
            globalVideoStats.totalFramesReceived,
            framePacingController.preciseSyncSkipRate()
        )
    }

    // Calculate decoder time using the enqueue time we recorded
    // presentationTimeUs: presentation timestamp in microseconds (from MediaCodec)
    // Returns: decoder time in milliseconds
    private fun calculateDecoderTime(presentationTimeUs: Long): Long {
        // Look up the enqueue time for this timestamp (stored in milliseconds)
        val enqueueTimeMs = frameTimestampTracker.takeEnqueueTime(presentationTimeUs, -1L)
        if (enqueueTimeMs >= 0) {
            val delta = SystemClock.uptimeMillis() - enqueueTimeMs
            return if (delta > 0 && delta < 1000) delta else 0
        }
        // If we can't find the enqueue time, return 0
        return 0
    }
}
