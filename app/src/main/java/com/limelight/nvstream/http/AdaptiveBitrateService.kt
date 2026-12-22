/*
 * Moonlight for Android - Adaptive Bitrate Service
 *
 * 智能码率调节，移植自 HarmonyOS 版本：
 *   1. 优先让 Sunshine 服务端做码率决策（ABR API feedback 模式）
 *   2. 服务端不支持时回退到客户端本地控制器（PID 风格）
 *
 * 客户端每秒上报网络指标 → 服务端返回码率调整指令 → 客户端执行
 */
package com.limelight.nvstream.http

import com.limelight.LimeLog
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class AdaptiveBitrateService(
    private val nvHttpFactory: () -> NvHTTP,
    private val statsProvider: () -> AbrStats?,
    /** 码率成功调整后的回调（已在 service 线程发到服务端）。仅用于更新本地 prefConfig / UI。*/
    private val onBitrateChanged: (bitrateKbps: Int, reason: String) -> Unit
) {
    data class AbrStats(
        val packetLoss: Float,    // %
        val rttMs: Int,           // 网络 RTT
        val decodeFps: Float,     // 解码 FPS
        val droppedFrames: Int    // 累计丢帧
    )

    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "AdaptiveBitrateService").apply { isDaemon = true }
    }
    private var future: ScheduledFuture<*>? = null

    @Volatile private var nvHttp: NvHTTP? = null
    @Volatile var enabled: Boolean = false
        private set
    @Volatile var serverSupported: Boolean = false
        private set
    @Volatile var currentBitrate: Int = 0
        private set

    /** UI 可订阅码率变更事件（在 service 线程上回调，召者需自行 post 到主线程）。*/
    @Volatile var bitrateListener: ((bitrateKbps: Int, reason: String) -> Unit)? = null

    private var initialBitrate: Int = 0
    private var mode: String = MODE_BALANCED
    private var minBitrate: Int = 3000
    private var maxBitrate: Int = 100_000

    // 本地 fallback 控制器状态
    private var stableSeconds = 0
    private var lossStreak = 0
    private var lastAdjustWallClock = 0L
    private var lastDirection = DIR_NONE

    // 服务端启用重试
    private var serverEnableRetries = 0
    private var serverRetryTickCounter = 0

    /**
     * 启动 ABR。会在后台线程探测服务端能力。
     * @param initialBitrate 当前码率（kbps），ABR 围绕此值上下浮动
     */
    fun start(initialBitrate: Int, mode: String) {
        if (enabled) return
        this.initialBitrate = initialBitrate
        this.currentBitrate = initialBitrate
        this.mode = mode
        applyModePreset(mode)
        resetState()
        enabled = true

        executor.execute {
            try {
                val http = nvHttpFactory()
                nvHttp = http
                val caps = http.getAbrCapabilities()
                serverSupported = caps.supported
                if (caps.supported) serverEnableRetries = 1
                LimeLog.info("[ABR] 启动: bitrate=${initialBitrate}kbps, mode=$mode, server=${caps.supported} (v${caps.version})")
            } catch (e: Exception) {
                LimeLog.warning("[ABR] 服务端能力探测失败: ${e.message}")
            }
        }

        // 使用 scheduleWithFixedDelay 而非 scheduleAtFixedRate：
        // Android 进程被 cached 后唤醒时，fixedRate 会"补跑"积压的几百上千次 tick，
        // 而 fixedDelay 只在每次执行完成后再等待 1 秒，避免突发风暴。
        future = executor.scheduleWithFixedDelay({
            try {
                tick()
            } catch (e: Exception) {
                LimeLog.warning("[ABR] tick 异常: ${e.message}")
            }
        }, START_DELAY_SECONDS, 1, TimeUnit.SECONDS)
    }

    /** 用户手动调了码率（如游戏菜单滑块），ABR 同步基准并重置探测状态。*/
    fun notifyManualOverride(kbps: Int) {
        if (!enabled) return
        val bitrate = kbps.coerceIn(500, 800_000)
        executor.execute {
            // 手动写入在独立线程完成，无法和已在执行的 ABR 写入排序。
            // 重用 ABR 单线程队列补写一次；失败时保留最近已确认的服务端码率。
            val serverConfirmed = applyBitrateInternal(bitrate, "manual override")
            initialBitrate = bitrate
            applyModePreset(mode)
            if (!serverConfirmed) {
                LimeLog.warning("[ABR] 手动覆盖确认失败，保持 ${currentBitrate}kbps")
                return@execute
            }

            stableSeconds = 0
            lossStreak = 0
            lastAdjustWallClock = System.currentTimeMillis()
            lastDirection = DIR_NONE

            if (serverSupported && serverEnableRetries == 0) {
                val refreshed = try {
                    nvHttp?.setAbrMode(AbrConfig(true, minBitrate, maxBitrate, mode)) == true
                } catch (_: Exception) {
                    false
                }
                if (!refreshed) {
                    serverEnableRetries = 1
                }
            }

            LimeLog.info("[ABR] 手动覆盖码率 -> ${bitrate}kbps，更新恢复基准和调整范围")
        }
    }

    fun stop() {
        if (!enabled) return
        enabled = false
        future?.cancel(false)
        future = null

        // 通知服务端关闭并恢复初始码率
        executor.execute {
            try {
                if (serverSupported) {
                    nvHttp?.setAbrMode(AbrConfig(false, 0, 0, MODE_BALANCED))
                }
                if (currentBitrate != initialBitrate) {
                    applyBitrateInternal(initialBitrate, "restore")
                }
            } catch (e: Exception) {
                LimeLog.warning("[ABR] stop 异常: ${e.message}")
            }
            LimeLog.info("[ABR] 停止，恢复码率: ${initialBitrate}kbps")
        }
        executor.shutdown()
    }

    /** 用于性能面板显示当前 ABR 状态。*/
    fun getStatusText(): String {
        if (!enabled) return ""
        val sub = when {
            serverSupported && serverEnableRetries == 0 -> "server"
            serverSupported && serverEnableRetries > 0 -> "connecting"
            else -> "local"
        }
        return "ABR:$sub ${currentBitrate / 1000}M"
    }

    // -----------------------------------------------------------------------
    // 内部
    // -----------------------------------------------------------------------

    private fun applyModePreset(mode: String) {
        val range = bitrateRange(initialBitrate, mode)
        minBitrate = range.first
        maxBitrate = range.last
    }

    private fun resetState() {
        stableSeconds = 0
        lossStreak = 0
        lastAdjustWallClock = 0L
        lastDirection = DIR_NONE
        serverEnableRetries = 0
        serverRetryTickCounter = 0
    }

    private fun tick() {
        val http = nvHttp ?: return
        val stats = statsProvider() ?: return

        // 服务端启用惰性重试
        if (serverSupported && serverEnableRetries > 0) {
            if (++serverRetryTickCounter >= SERVER_RETRY_INTERVAL_TICKS) {
                serverRetryTickCounter = 0
                val ok = http.setAbrMode(AbrConfig(true, minBitrate, maxBitrate, mode))
                if (ok) {
                    LimeLog.info("[ABR] 服务端 ABR 启用成功（第 $serverEnableRetries 次）")
                    serverEnableRetries = 0
                } else if (++serverEnableRetries > MAX_SERVER_ENABLE_RETRIES) {
                    serverSupported = false
                    LimeLog.warning("[ABR] 服务端重试 $MAX_SERVER_ENABLE_RETRIES 次失败，降级到本地控制器")
                }
            }
        }

        if (serverSupported && serverEnableRetries == 0) {
            tickServer(http, stats)
        } else {
            tickLocal(stats)
        }
    }

    private fun tickServer(http: NvHTTP, stats: AbrStats) {
        val feedback = NetworkFeedback(
            packetLoss = stats.packetLoss,
            rttMs = stats.rttMs,
            decodeFps = stats.decodeFps,
            droppedFrames = stats.droppedFrames,
            currentBitrate = currentBitrate
        )
        val action = http.reportNetworkFeedback(feedback) ?: return
        val newBitrate = action.newBitrate ?: return
        if (newBitrate == currentBitrate) return
        val clamped = newBitrate.coerceIn(minBitrate, maxBitrate)
        applyBitrateInternal(clamped, action.reason ?: "server", source = "server")
    }

    /** 内部统一码率应用：复用缓存的 nvHttp 实例，避免每次新建 OkHttpClient + TLS。*/
    private fun applyBitrateInternal(kbps: Int, reason: String, source: String = "local"): Boolean {
        val http = nvHttp ?: return false
        val from = currentBitrate
        return try {
            if (http.setBitrate(kbps)) {
                currentBitrate = kbps
                LimeLog.info("[ABR][$source] ${from}kbps -> ${kbps}kbps ($reason)")
                onBitrateChanged(kbps, reason)
                try { bitrateListener?.invoke(kbps, reason) } catch (_: Exception) {}
                true
            } else false
        } catch (e: Exception) {
            LimeLog.warning("[ABR] setBitrate 失败: ${e.message}")
            false
        }
    }

    private fun tickLocal(stats: AbrStats) {
        val now = System.currentTimeMillis()
        val cooldown = if (mode == MODE_LOW_LATENCY) 1500 else 2000
        if (now - lastAdjustWallClock < cooldown) return

        var newBitrate = currentBitrate.toDouble()
        var reason = ""

        when {
            stats.packetLoss > 5f -> {
                newBitrate = currentBitrate * 0.7
                reason = "loss=%.1f%% emergency".format(stats.packetLoss)
                stableSeconds = 0
                lossStreak++
            }
            stats.packetLoss > 2f -> {
                lossStreak++
                if (lossStreak >= 2) {
                    newBitrate = currentBitrate * 0.9
                    reason = "loss=%.1f%% sustained".format(stats.packetLoss)
                    stableSeconds = 0
                }
            }
            stats.packetLoss > 0.5f -> {
                lossStreak++
                stableSeconds = 0
                if (lossStreak >= 4) {
                    newBitrate = currentBitrate * 0.95
                    reason = "loss=%.1f%% mild".format(stats.packetLoss)
                }
            }
            else -> {
                lossStreak = 0
                stableSeconds++
                val probeThreshold = if (mode == MODE_QUALITY) 3 else 5
                if (stableSeconds >= probeThreshold && currentBitrate < maxBitrate) {
                    val step = if (lastDirection == DIR_DOWN) 1.02 else 1.05
                    newBitrate = currentBitrate * step
                    reason = "stable ${stableSeconds}s probe"
                    stableSeconds = 0
                }
            }
        }

        val target = newBitrate.toInt().coerceIn(minBitrate, maxBitrate)
        if (target != currentBitrate) {
            val direction = if (target > currentBitrate) DIR_UP else DIR_DOWN
            if (applyBitrateInternal(target, reason, source = "local")) {
                lastDirection = direction
                lastAdjustWallClock = now
            }
        }
    }

    companion object {
        const val MODE_QUALITY = "quality"
        const val MODE_BALANCED = "balanced"
        const val MODE_LOW_LATENCY = "lowLatency"

        // Manual changes reset the ABR baseline and modes can change during playback.
        internal fun sessionCeilingKbps(initialKbps: Int, manualMaxKbps: Int): Int {
            val baseline = maxOf(initialKbps, manualMaxKbps)
            return maxOf(
                baseline,
                bitrateRange(baseline, MODE_QUALITY).last,
                bitrateRange(baseline, MODE_BALANCED).last,
                bitrateRange(baseline, MODE_LOW_LATENCY).last,
            )
        }

        /** Preset bounds must remain valid and contain the selected starting bitrate. */
        fun bitrateRange(initialBitrate: Int, mode: String): IntRange {
            val baseline = initialBitrate.coerceIn(500, 800_000)
            val preset = when (mode) {
                MODE_QUALITY -> maxOf(5000, baseline / 2) to minOf(150_000, (baseline * 1.5).toInt())
                MODE_LOW_LATENCY -> 2000 to (baseline * 1.2).toInt()
                else -> maxOf(3000, (baseline * 0.3).toInt()) to minOf(150_000, baseline * 2)
            }
            return minOf(baseline, preset.first).coerceAtLeast(500)..
                maxOf(baseline, preset.second).coerceAtMost(800_000)
        }

        private const val START_DELAY_SECONDS = 3L
        private const val SERVER_RETRY_INTERVAL_TICKS = 5
        private const val MAX_SERVER_ENABLE_RETRIES = 10

        private const val DIR_NONE = 0
        private const val DIR_UP = 1
        private const val DIR_DOWN = -1
    }
}
