package com.limelight.binding.video

import android.annotation.SuppressLint
import android.app.Activity
import android.media.MediaCodec
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.SparseLongArray
import android.view.Choreographer
import com.limelight.BuildConfig
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.preferences.PreferenceConfiguration
import java.util.ArrayDeque
import java.util.concurrent.locks.LockSupport

/**
 * Controls frame output timing for decoded video frames.
 * Supports Choreographer-based (balanced/experimental), PreciseSync (busy-wait),
 * and VsyncCallback (API 33+) modes.
 *
 * Extracted from MediaCodecDecoderRenderer for separation of concerns.
 */
internal class FramePacingController(
    private val callbacks: Callbacks,
    private val prefs: PreferenceConfiguration,
    private val activity: Activity,
) : Choreographer.FrameCallback {

    companion object {
        private val EMPTY_TIMES = LongArray(0)
        private const val HOST_CADENCE_MAX_FUTURE_FRAMES = 3L
        private const val HOST_CADENCE_INVALID_LOG_INTERVAL_NS = 1_000_000_000L
    }

    interface Callbacks {
        fun onFrameRendered()
        fun onDecoderException(e: IllegalStateException): Boolean
        fun onCodecRecoveryCheck(flag: Int): Boolean
    }

    @Volatile private var videoDecoder: MediaCodec? = null
    private var refreshRate = 0

    @Volatile
    private var stopping = false

    // Output buffer queue for buffered pacing modes (BALANCED, EXPERIMENTAL, PRECISE_SYNC).
    private val baseQueueLimit = PreciseSyncBurstQueue.baseLimit(prefs.outputBufferQueueLimit)
    private val burstQueue = PreciseSyncBurstQueue.forSetting(
        prefs.outputBufferQueueLimit, prefs.framePacing == PreferenceConfiguration.FRAME_PACING_PRECISE_SYNC
    )
    private val outputBufferQueue = ArrayDeque<Int>(baseQueueLimit + 2)
    val burstBufferEnabled: Boolean get() = burstQueue != null

    // ---- PRECISE_SYNC 两步 host-cadence 呈现（step1: host-PI 去抖 → step2: snap 到本地 vsync）----
    private val preciseHostCadenceClock =
        HostCadenceClock(cushionMul = 0.5, cushionFloorNs = 0L, enableDebugStats = BuildConfig.DEBUG)

    // 旁挂 host-cadence step1 目标(纳秒,本地单调钟)通道，键为 bufferIndex；不改 outputBufferQueue 的 Int 类型，
    // 故 BALANCED/EXPERIMENTAL 路径零影响。仅 PRECISE_SYNC 时填充，poll/丢弃/清空时同步移除，无泄漏。
    // 关键：step1 时钟在"帧到达时"(offerOutputBuffer, 解码回调线程)采样，避免把 pacing 排队抖动注入 instOffset；
    // loop 出队时只做 step2 的 vsync snap。时钟因此仅被到达线程单线程访问，无需线程安全。
    private val hostTargetByIndex = SparseLongArray(baseQueueLimit + 1)
    private val hostTargetLock = Any()
    // Guard sender metadata with the queue. Only the pacing thread mutates the slot plan.
    private val senderPtsByIndex = SparseLongArray(baseQueueLimit + 1)
    private var observingTimelines = false
    @Volatile private var frameTimelines = FrameTimelines()
    @Volatile private var waitingForOutput = false
    private var lastSubmitNs = 0L
    @Volatile private var lastSubmittedPtsUs = -1L
    @Volatile private var timeline: PreciseSyncTimeline? = null
    private var lastHostCadenceInvalidLogNs = 0L

    private val presentStats = if (BuildConfig.DEBUG) PresentStats() else null

    // Choreographer state
    private var lastRenderedFrameTimeNanos = 0L
    private var choreographerHandlerThread: HandlerThread? = null
    private var choreographerHandler: Handler? = null
    private var appVsyncOffsetNs = 0L
    private var presentationDeadlineNs = 0L

    // PreciseSync state
    @Volatile private var surfaceFlingerThread: Thread? = null

    private var surfaceFlingerLastFrameTime = 0L
    private var surfaceFlingerFrameInterval = 0L
    private var pacingStats = PreciseSyncStats()
    private var queueDrops = 0
    private var surfaceFlingerTargetTime = 0L
    private var surfaceFlingerTimingError = 0L

    fun start(decoder: MediaCodec, refreshRate: Int) {
        this.videoDecoder = decoder
        this.refreshRate = refreshRate
        // A resumed decoder reuses this controller. Retire both the observer and
        // its buffer before clearing stopping, even if its last callback is still queued.
        if (stopping) {
            synchronized(outputBufferQueue) {
                frameTimelines = FrameTimelines()
                observingTimelines = false
                lastSubmitNs = 0L
            }
        }
        this.stopping = false
        JitterMonitor.reset(refreshRate, framePacingLabel())
        startChoreographerThread()
        startSurfaceFlingerThread()
    }

    fun updateDecoder(decoder: MediaCodec) {
        this.videoDecoder = decoder
    }

    fun hasActiveTimingThread(): Boolean =
        choreographerHandlerThread != null || surfaceFlingerThread != null

    fun prepareForStop() {
        if (stopping) return
        stopping = true

        surfaceFlingerThread?.interrupt()

        val currentChoreographerThread = choreographerHandlerThread
        choreographerHandler?.post {
            Choreographer.getInstance().removeFrameCallback(this)
            currentChoreographerThread?.quit()
        }

        // Signal any pacing loop that happens to observe the queue during shutdown.
        synchronized(outputBufferQueue) { outputBufferQueue.addLast(-1) }
    }

    fun joinThreads() {
        choreographerHandlerThread?.runCatching { join() }
        surfaceFlingerThread?.runCatching { join() }
        if (surfaceFlingerThread != null) {
            LimeLog.info("Precise Sync queue: missed slots=${pacingStats.skipped}, " +
                "discarded=$queueDrops, burst expansions=${burstQueue?.expansions ?: 0}")
        }
    }

    fun clearBuffers() {
        synchronized(outputBufferQueue) {
            outputBufferQueue.clear()
            burstQueue?.reset()
            senderPtsByIndex.clear()
            waitingForOutput = false
            lastSubmittedPtsUs = -1L
            frameTimelines.clear()
            pacingStats.discontinuity()
            timeline = null
        }
        clearHostTargets()
    }

    /**
     * Enqueues a decoded frame for pacing. If the queue is full, the oldest frame
     * is released without rendering to prevent decoder starvation.
     *
     * @param senderPtsUs Original RTP-derived timestamp, or -1 if unavailable.
     * @param pacingPtsUs Async presentation time, which may use the legacy local fallback.
     */
    fun offerOutputBuffer(bufferIndex: Int, senderPtsUs: Long, pacingPtsUs: Long) {
        val decoder = videoDecoder
        if (pacingPtsUs >= 0 &&
            prefs.framePacing == PreferenceConfiguration.FRAME_PACING_PRECISE_SYNC
        ) {
            // step1: 帧到达即用 host-PI 去抖时钟算目标(时钟内部采样 nowNs=到达时刻)
            val targetNs =
                preciseHostCadenceClock.presentTimeNs(pacingPtsUs, effectiveFrameIntervalNs())
            synchronized(hostTargetLock) {
                hostTargetByIndex.put(bufferIndex, targetNs)
            }
        }
        val discardedBuffers = synchronized(outputBufferQueue) {
            if (stopping) {
                intArrayOf(bufferIndex)
            } else {
                // Count, trim and enqueue against the same depth the policy observed.
                val limit = burstQueue?.limitForOffer(
                    System.nanoTime(), effectiveFrameIntervalNs(), outputBufferQueue.size, senderPtsUs
                ) ?: baseQueueLimit
                val count = outputBufferQueue.size + 1 - limit
                val dropped = if (count > 0) IntArray(count) { outputBufferQueue.removeFirst() } else null
                if (dropped != null) queueDrops += dropped.size
                if (Build.VERSION.SDK_INT >= 33 && isHostCadencePreciseSyncActive() &&
                    (refreshRate == 60 || refreshRate == 120)
                ) {
                    dropped?.forEach { senderPtsByIndex.delete(it) }
                    if (senderPtsUs >= 0 && pacingPtsUs >= 0) {
                        senderPtsByIndex.put(bufferIndex, senderPtsUs)
                        if (!observingTimelines) {
                            observingTimelines = true
                            observeTimelines()
                        }
                    }
                }
                outputBufferQueue.addLast(bufferIndex)
                if (waitingForOutput) LockSupport.unpark(surfaceFlingerThread)
                dropped
            }
        } ?: return
        for (dropped in discardedBuffers) {
            takeHostTarget(dropped)
            try {
                decoder?.releaseOutputBuffer(dropped, false)
            } catch (_: IllegalStateException) {
                // Buffer index may be stale after codec recovery
            }
        }
    }

    fun preciseSyncSkipRate(): Float = pacingStats.skipRate()

    /** 安全的帧间隔（纳秒）：surfaceFlinger 未初始化时回退到 refreshRate 推导，避免除零/0 间隔。 */
    private fun effectiveFrameIntervalNs(): Long =
        if (surfaceFlingerFrameInterval > 0) surfaceFlingerFrameInterval
        else 1_000_000_000L / (if (refreshRate > 0) refreshRate else 60)

    /** PRECISE_SYNC 两步 host-cadence 呈现是否处于激活态（需要上游注入 host PTS）。 */
    fun isHostCadencePreciseSyncActive(): Boolean =
            prefs.framePacing == PreferenceConfiguration.FRAME_PACING_PRECISE_SYNC

    /** 抖动图表标题用的 pacing 模式短标签。 */
    private fun framePacingLabel(): String = when {
        prefs.framePacing == PreferenceConfiguration.FRAME_PACING_PRECISE_SYNC -> activity.getString(R.string.pacing_label_precise_sync)
        prefs.framePacing == PreferenceConfiguration.FRAME_PACING_EXPERIMENTAL_LOW_LATENCY -> activity.getString(R.string.pacing_label_low_latency)
        prefs.framePacing == PreferenceConfiguration.FRAME_PACING_BALANCED -> activity.getString(R.string.pacing_label_balanced)
        else -> activity.getString(R.string.pacing_label_smooth)
    }

    // ==================== Choreographer mode ====================

    override fun doFrame(frameTimeNanos: Long) {
        if (stopping) return

        var adjustedTime = frameTimeNanos - appVsyncOffsetNs

        // Don't render unless a new frame is due. This prevents microstutter when streaming
        // at a frame rate that doesn't match the display (such as 60 FPS on 120 Hz).
        val actualFrameTimeDeltaNs = adjustedTime - lastRenderedFrameTimeNanos
        val expectedFrameTimeDeltaNs = 800_000_000L / refreshRate // within 80% of the next frame

        if (actualFrameTimeDeltaNs >= expectedFrameTimeDeltaNs) {
            val nextOutputBuffer = synchronized(outputBufferQueue) { outputBufferQueue.pollFirst() }
            if (nextOutputBuffer != null && nextOutputBuffer >= 0) {
                if (prefs.framePacing == PreferenceConfiguration.FRAME_PACING_EXPERIMENTAL_LOW_LATENCY) {
                    // 实验性低延迟模式：安全的提前量不超过V-Sync周期的1/2
                    adjustedTime -= 500_000_000L / refreshRate
                }
                try {
                    videoDecoder?.releaseOutputBuffer(nextOutputBuffer, adjustedTime)
                    lastRenderedFrameTimeNanos = adjustedTime
                    JitterMonitor.recordPresent(adjustedTime)
                    callbacks.onFrameRendered()
                } catch (_: IllegalStateException) {
                    try {
                        videoDecoder?.releaseOutputBuffer(nextOutputBuffer, false)
                    } catch (e: IllegalStateException) {
                        e.printStackTrace()
                        callbacks.onDecoderException(e)
                    }
                }
            }
        }

        // Attempt codec recovery even if we have nothing to render right now.
        if (stopping) return
        callbacks.onCodecRecoveryCheck(MediaCodecDecoderRenderer.CR_FLAG_CHOREOGRAPHER)

        // Request another callback for next frame
        if (!stopping) Choreographer.getInstance().postFrameCallback(this)
    }

    private fun startChoreographerThread() {
        if (prefs.framePacing != PreferenceConfiguration.FRAME_PACING_BALANCED &&
            prefs.framePacing != PreferenceConfiguration.FRAME_PACING_EXPERIMENTAL_LOW_LATENCY
        ) return

        cacheDisplayTiming(includePresentationDeadline = false)

        val thread = HandlerThread(
            "Video - Choreographer",
            if (prefs.framePacing == PreferenceConfiguration.FRAME_PACING_EXPERIMENTAL_LOW_LATENCY)
                Process.THREAD_PRIORITY_DISPLAY
            else
                Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_MORE_FAVORABLE
        ).also { it.start() }

        choreographerHandlerThread = thread
        choreographerHandler = Handler(thread.looper).also { handler ->
            handler.post { Choreographer.getInstance().postFrameCallback(this) }
        }
    }

    // ==================== PreciseSync mode ====================

    @androidx.annotation.RequiresApi(33)
    private fun observeTimelines() {
        val session = frameTimelines
        activity.runOnUiThread {
            if (!stopping && session === frameTimelines) {
                NativeVsync({ stopping || session !== frameTimelines }, session) {
                    observeJavaTimelines(session)
                }.observe()
            }
        }
    }

    @androidx.annotation.RequiresApi(33)
    private fun observeJavaTimelines(session: FrameTimelines) {
        LimeLog.warning("Native frame timelines unavailable, using Java Choreographer")
        val choreographer = Choreographer.getInstance()
        choreographer.postVsyncCallback(object : Choreographer.VsyncCallback {
            private var scratch = EMPTY_TIMES

            override fun onVsync(data: Choreographer.FrameData) {
                if (stopping || session !== frameTimelines) return
                val frames = data.frameTimelines
                if (scratch.size < frames.size * 2) scratch = LongArray(frames.size * 2)
                for (i in frames.indices) {
                    scratch[2 * i] = frames[i].deadlineNanos
                    scratch[2 * i + 1] = frames[i].expectedPresentationTimeNanos
                }
                session.publish(scratch, frames.size, System.nanoTime())
                choreographer.postVsyncCallback(this)
            }
        })
    }

    private fun startSurfaceFlingerThread() {
        if (prefs.framePacing != PreferenceConfiguration.FRAME_PACING_PRECISE_SYNC) return

        LimeLog.info("启动精确同步模式")
        cacheDisplayTiming(includePresentationDeadline = true)
        surfaceFlingerFrameInterval = (1_000_000_000.0 / refreshRate).toLong()
        surfaceFlingerTargetTime = System.nanoTime() + surfaceFlingerFrameInterval
        surfaceFlingerLastFrameTime = System.nanoTime()
        pacingStats = PreciseSyncStats()
        queueDrops = 0
        surfaceFlingerTimingError = 0

        val fVsyncOffset = appVsyncOffsetNs
        val fDeadline = presentationDeadlineNs

        val worker = Thread {
            Thread.currentThread().name = "Video - Precise Sync"
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            } catch (e: Exception) {
                LimeLog.warning("无法设置精确同步线程优先级: ${e.message}")
            }
            runSurfaceFlingerLoop(fVsyncOffset, fDeadline)
            LimeLog.info("精确同步模式线程结束")
        }
        surfaceFlingerThread = worker
        worker.start()
    }

    @Suppress("DEPRECATION")
    private fun cacheDisplayTiming(includePresentationDeadline: Boolean) {
        presentationDeadlineNs = 0L
        val display = try {
            activity.windowManager.defaultDisplay
        } catch (e: Exception) {
            appVsyncOffsetNs = 0L
            LimeLog.warning("无法获取显示设备: ${e.message}")
            return
        }

        try {
            appVsyncOffsetNs = display.appVsyncOffsetNanos
        } catch (e: Exception) {
            appVsyncOffsetNs = 0L
            LimeLog.warning("无法获取 Vsync 偏移: ${e.message}")
        }

        if (includePresentationDeadline && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                presentationDeadlineNs = display.presentationDeadlineNanos
            } catch (e: Exception) {
                LimeLog.warning("无法获取 Presentation Deadline: ${e.message}")
            }
        }
    }

    private fun isCurrentWorker(): Boolean {
        val worker = Thread.currentThread()
        return !stopping && !worker.isInterrupted && worker === surfaceFlingerThread
    }

    @SuppressLint("DefaultLocale")
    private fun runSurfaceFlingerLoop(vsyncOffsetNs: Long, presentationDeadlineNs: Long) {
        while (isCurrentWorker()) {
            try {
                val currentTime = System.nanoTime()
                val times = frameTimelines.snapshot()
                val period = PreciseSyncTimeline.periodNs(times, currentTime)
                val useTimeline = period > 0 && synchronized(outputBufferQueue) {
                    outputBufferQueue.isEmpty() || senderPtsByIndex.get(outputBufferQueue.first, -1L) >= 0
                }
                if (useTimeline) {
                    // Poll even when empty so automatic burst buffering sees starvation.
                    renderNextFrame(currentTime, vsyncOffsetNs, presentationDeadlineNs, times, period)
                    // Keep the legacy clock ready for missing PTS or a display mode switch.
                    surfaceFlingerTargetTime = currentTime
                } else if (currentTime >= surfaceFlingerTargetTime) {
                    if (!canWake(currentTime) || currentTime - lastSubmitNs >= surfaceFlingerFrameInterval / 2) {
                        renderNextFrame(currentTime, vsyncOffsetNs, presentationDeadlineNs)
                    }
                    updateTargetTime(currentTime)
                }

                if (!isCurrentWorker()) return
                // Participate in codec recovery quiescence (same as Choreographer path)
                callbacks.onCodecRecoveryCheck(MediaCodecDecoderRenderer.CR_FLAG_CHOREOGRAPHER)

                if (!useTimeline) {
                    if (waitingForOutput) awaitLateOutput(vsyncOffsetNs, presentationDeadlineNs)
                    if (!stopping) pacingStats.finishPoll()
                    waitForNextFrame()
                } else {
                    // Arm under the offer lock so an enqueue cannot race the empty check.
                    synchronized(outputBufferQueue) {
                        waitingForOutput = outputBufferQueue.isEmpty()
                    }
                    if (waitingForOutput) {
                        LockSupport.parkNanos(surfaceFlingerFrameInterval)
                        waitingForOutput = false
                    }
                }
            } catch (e: Exception) {
                LimeLog.warning("Surface Flinger线程异常: ${e.message}")
                e.printStackTrace()
            }
        }
    }

    private fun waitUntil(deadline: Long): Long {
        var now = System.nanoTime()
        while (isCurrentWorker() && now < deadline) {
            LockSupport.parkNanos(deadline - now)
            now = System.nanoTime()
        }
        return now
    }

    private fun canWake(now: Long): Boolean =
        PreciseSyncWake.eligible(refreshRate, now, frameTimelines.last60HzNs, surfaceFlingerFrameInterval)

    // An empty poll opens one extra submission opportunity without moving the regular grid.
    private fun awaitLateOutput(offset: Long, deadline: Long) {
        try {
            while (waitingForOutput && isCurrentWorker()) {
                val now = System.nanoTime()
                if (now >= surfaceFlingerTargetTime || !canWake(now)) return
                val due = synchronized(outputBufferQueue) { lateOutputDue() }
                if (due <= now) {
                    renderNextFrame(now, offset, deadline, late = true)
                    // A trim may have replaced the head before the locked dequeue.
                    continue
                }
                if (due > surfaceFlingerTargetTime) return
                LockSupport.parkNanos(due - System.nanoTime())
            }
        } finally {
            waitingForOutput = false
        }
    }

    // Caller holds outputBufferQueue. An empty queue waits for an offer or the next poll.
    private fun lateOutputDue(): Long {
        val index = outputBufferQueue.peekFirst() ?: return surfaceFlingerTargetTime
        val target = synchronized(hostTargetLock) { hostTargetByIndex.get(index, 0L) }
        return PreciseSyncWake.due(lastSubmittedPtsUs, senderPtsByIndex.get(index, -1L),
            target, lastSubmitNs, surfaceFlingerFrameInterval)
    }

    @SuppressLint("DefaultLocale")
    private fun renderNextFrame(
        currentTime: Long, vsyncOffsetNs: Long, presentationDeadlineNs: Long,
        times: LongArray = EMPTY_TIMES, period: Long = 0L, late: Boolean = false,
    ) {
        var ptsUs = -1L
        val alone: Boolean
        val decoder: MediaCodec
        val nextOutputBuffer = synchronized(outputBufferQueue) {
            if (!isCurrentWorker()) return
            decoder = videoDecoder ?: return
            // Recheck under the queue lock in case a newer offer trimmed the head.
            if (late) {
                if (lateOutputDue() > currentTime) return
                waitingForOutput = false
            }
            alone = outputBufferQueue.size == 1
            outputBufferQueue.pollFirst().also {
                if (it == null) {
                    burstQueue?.onEmptyPoll(currentTime)
                    waitingForOutput = period == 0L && lastSubmittedPtsUs >= 0 && canWake(currentTime)
                } else if (observingTimelines) {
                    ptsUs = senderPtsByIndex.get(it, -1L)
                    senderPtsByIndex.delete(it)
                }
            }
        }
        if (nextOutputBuffer == null) {
            if (period == 0L) pacingStats.emptyPoll()
            return
        }
        if (nextOutputBuffer < 0) return // shutdown sentinel
        val hostTargetNs = takeHostTarget(nextOutputBuffer)
        try {
            val planner = if (period > 0L && ptsUs >= 0 && hostTargetNs > 0L) {
                timeline ?: PreciseSyncTimeline(refreshRate).also { timeline = it }
            } else null
            val slot = planner?.choose(times, period, hostTargetNs, ptsUs, alone,
                System.nanoTime(), ::waitUntil) ?: PreciseSyncTimeline.FALLBACK
            // Extreme Resume can replace the codec while choose() waits. The old
            // codec reclaims its buffers on release, even if the new one reuses the index.
            if (!isCurrentWorker() || decoder !== videoDecoder) return
            if (slot == PreciseSyncTimeline.DROP) {
                decoder.releaseOutputBuffer(nextOutputBuffer, false)
                return
            }
            val submitTime = if (slot == 0L && timeline != null) System.nanoTime() else currentTime
            val presentationTimeNs =
                if (slot > 0L) slot - PreciseSyncTimeline.SUBMIT_MARGIN_NS
                else if (hostTargetNs != Long.MIN_VALUE && vsyncOffsetNs != 0L) {
                    computeHostCadenceSnapTime(
                        hostTargetNs, submitTime, vsyncOffsetNs, presentationDeadlineNs
                    )
                } else {
                    calculatePresentationTime(currentTime, vsyncOffsetNs, presentationDeadlineNs)
                }
            if (slot == 0L && timeline?.conflictsWithFallback(submitTime, presentationTimeNs) == true) {
                decoder.releaseOutputBuffer(nextOutputBuffer, false)
                return
            }
            val sentAt = if (period == 0L && refreshRate == 60) System.nanoTime() else 0L
            decoder.releaseOutputBuffer(nextOutputBuffer, presentationTimeNs)
            if (!isCurrentWorker() || decoder !== videoDecoder) return
            lastSubmitNs = sentAt
            lastSubmittedPtsUs = if (sentAt != 0L) ptsUs else -1L
            if (planner != null) {
                planner.submitted(if (slot > 0L) slot else maxOf(submitTime, presentationTimeNs), ptsUs)
            } else if (timeline != null) {
                timeline = null
            }
            if (presentStats != null || JitterMonitor.enabled) {
                // presentationTimeNs==0 表示立即呈现 → 用 currentTime snap 近似 SurfaceFlinger 落点
                val effectivePresentNs = when {
                    slot > 0L -> slot
                    presentationTimeNs > 0L -> presentationTimeNs
                    else -> snapUpToVsync(submitTime, vsyncOffsetNs)
                }
                presentStats?.record(effectivePresentNs)
                JitterMonitor.recordPresent(effectivePresentNs)
            }
            pacingStats.submitted(slot, period, refreshRate)
            updateTimingStats(currentTime)
        } catch (e: IllegalStateException) {
            if (!isCurrentWorker() || decoder !== videoDecoder) return
            LimeLog.warning("精确同步模式渲染异常: ${e.message}")
            callbacks.onDecoderException(e)
        }
    }

    /**
     * PRECISE_SYNC 两步呈现的 step2：把已在帧到达时算好的 host-cadence 目标 snap 到最近 vsync 上沿。
     * step1(host-PI 去抖)已在 offerOutputBuffer 完成，这里不再触碰时钟(保持时钟单线程访问)。
     * @param hostTargetNs offerOutputBuffer 里由时钟算出的目标呈现时刻(本地单调钟)。
     */
    private fun computeHostCadenceSnapTime(
        hostTargetNs: Long, currentTime: Long, vsyncOffsetNs: Long, presentationDeadlineNs: Long
    ): Long {
        val frameIntervalNs = effectiveFrameIntervalNs()
        // 迟到帧：目标已过去 → 以当前时刻为基准 snap（等价立即呈现语义），绝不把网格拽回到达时刻
        val rawNs = if (hostTargetNs < currentTime) currentTime else hostTargetNs

        // step2: snap 向上取整到最近 vsync 边界
        val nextVsyncNs = ((rawNs - vsyncOffsetNs + frameIntervalNs - 1) /
            frameIntervalNs) * frameIntervalNs + vsyncOffsetNs

        if (presentationDeadlineNs > 0) {
            val timeUntilDeadline = nextVsyncNs - presentationDeadlineNs - currentTime
            if (timeUntilDeadline < 0) return 0
        }
        val timeUntilVsync = nextVsyncNs - currentTime
        val maxFutureNs = frameIntervalNs * HOST_CADENCE_MAX_FUTURE_FRAMES
        if (timeUntilVsync < 0 || timeUntilVsync > maxFutureNs) {
            resetInvalidHostCadence(
                "host-cadence 时间戳无效 (距离: ${timeUntilVsync / 1_000_000}ms, " +
                    "上限: ${maxFutureNs / 1_000_000}ms)，重置时钟并立即渲染"
            )
            return 0
        }
        return nextVsyncNs
    }

    private fun resetInvalidHostCadence(message: String) {
        preciseHostCadenceClock.reset()
        clearHostTargets()

        val nowNs = System.nanoTime()
        if (nowNs - lastHostCadenceInvalidLogNs >= HOST_CADENCE_INVALID_LOG_INTERVAL_NS) {
            lastHostCadenceInvalidLogNs = nowNs
            LimeLog.warning(message)
        }
    }

    private fun snapUpToVsync(rawNs: Long, vsyncOffsetNs: Long): Long {
        if (surfaceFlingerFrameInterval <= 0) return rawNs
        return ((rawNs - vsyncOffsetNs + surfaceFlingerFrameInterval - 1) /
            surfaceFlingerFrameInterval) * surfaceFlingerFrameInterval + vsyncOffsetNs
    }

    private fun calculatePresentationTime(
        currentTime: Long, vsyncOffsetNs: Long, presentationDeadlineNs: Long
    ): Long {
        if (vsyncOffsetNs == 0L) return 0

        val nextVsyncNs = ((currentTime - vsyncOffsetNs + surfaceFlingerFrameInterval - 1) /
            surfaceFlingerFrameInterval) * surfaceFlingerFrameInterval + vsyncOffsetNs

        if (presentationDeadlineNs > 0) {
            val timeUntilDeadline = nextVsyncNs - presentationDeadlineNs - currentTime
            if (timeUntilDeadline < 0) return 0
        }

        val timeUntilVsync = nextVsyncNs - currentTime
        if (timeUntilVsync < 0 || timeUntilVsync > 1_000_000_000L) {
            LimeLog.warning("时间戳无效 (距离: ${timeUntilVsync / 1_000_000}ms)，使用立即渲染")
            return 0
        }
        return nextVsyncNs
    }

    @SuppressLint("DefaultLocale")
    private fun updateTimingStats(currentTime: Long) {
        val actualInterval = currentTime - surfaceFlingerLastFrameTime
        if (actualInterval > 0) {
            surfaceFlingerTimingError += (actualInterval - surfaceFlingerFrameInterval)
        }
        surfaceFlingerLastFrameTime = currentTime
        val surfaceFlingerFrameCount = pacingStats.submitted
        callbacks.onFrameRendered()

        if (BuildConfig.DEBUG && surfaceFlingerFrameCount % 12000 == 0) {
            val avgError = surfaceFlingerTimingError / 1_000_000.0f / surfaceFlingerFrameCount
            LimeLog.info(
                String.format(
                    "精确同步: %d帧, 跳帧: %d, 平均误差: %.3fms",
                    surfaceFlingerFrameCount, pacingStats.skipped, avgError
                )
            )
        }
    }

    private fun updateTargetTime(currentTime: Long) {
        surfaceFlingerTargetTime += surfaceFlingerFrameInterval
        val timeDrift = Math.abs(currentTime - surfaceFlingerTargetTime)
        if (timeDrift > surfaceFlingerFrameInterval * 2) {
            LimeLog.warning("精确同步: 时间漂移过大 (${timeDrift / 1_000_000}ms)，重新同步")
            surfaceFlingerTargetTime = currentTime + surfaceFlingerFrameInterval
            surfaceFlingerTimingError = 0
        }
    }

    private fun waitForNextFrame() {
        val sleepTimeNs = surfaceFlingerTargetTime - System.nanoTime()
        if (sleepTimeNs <= 0) return

        // Use LockSupport.parkNanos() for efficient waiting, wake early for precision
        if (sleepTimeNs > 1_000_000) { // > 1ms
            waitUntil(surfaceFlingerTargetTime - 500_000) // Ignore early offer wakeups.
        } else if (sleepTimeNs > 100_000) { // > 0.1ms
            LockSupport.parkNanos(sleepTimeNs shr 1) // Wait half the time
        }

        // Busy-wait for sub-microsecond precision
        @Suppress("ControlFlowWithEmptyBody")
        while (isCurrentWorker() && System.nanoTime() < surfaceFlingerTargetTime) {
        }
    }

    /**
     * present-interval 对照埋点（仅 DEBUG）。统计相邻呈现时间戳间隔（四舍五入到 vsync 个数），
     * 以直方图形式每 [PERIOD] 帧打一行到 logcat：
     *   PS[present] n=.. mode=..vsync judder=..%(非众数占比) hist={1:..,2:..,3:..}
     * 众数即"每帧几个 vsync"(如 60fps@120Hz 应为 2)；非众数占比越低越平滑。
     * 两步开/关都记录同一指标，用同一把尺对比错拍判抖。单线程(surfaceFlinger)访问。
     */
    private inner class PresentStats {
        private var lastPresentNs = 0L
        private var frames = 0L
        private val hist = HashMap<Long, Long>()

        fun record(presentNs: Long) {
            if (surfaceFlingerFrameInterval <= 0) return
            if (lastPresentNs != 0L) {
                val units = Math.round((presentNs - lastPresentNs).toDouble() / surfaceFlingerFrameInterval)
                if (units in 0..8) {
                    hist[units] = (hist[units] ?: 0L) + 1
                    frames++
                    if (frames % PERIOD == 0L) printAndReset()
                }
            }
            lastPresentNs = presentNs
        }

        private fun printAndReset() {
            var mode = 0L; var modeCount = 0L; var total = 0L
            for ((u, c) in hist) { total += c; if (c > modeCount) { modeCount = c; mode = u } }
            val judderPct = if (total > 0) 100.0 * (total - modeCount) / total else 0.0
            val sorted = hist.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }
            LimeLog.info(
                String.format(
                    "PS[present] n=%d mode=%dvsync judder=%.2f%% hist={%s}",
                    total, mode, judderPct, sorted
                )
            )
            frames = 0; hist.clear()
        }

        private val PERIOD = 600L
    }

    private fun takeHostTarget(bufferIndex: Int): Long = synchronized(hostTargetLock) {
        val targetNs = hostTargetByIndex.get(bufferIndex, Long.MIN_VALUE)
        hostTargetByIndex.delete(bufferIndex)
        targetNs
    }

    private fun clearHostTargets() {
        synchronized(hostTargetLock) {
            hostTargetByIndex.clear()
        }
    }

}
