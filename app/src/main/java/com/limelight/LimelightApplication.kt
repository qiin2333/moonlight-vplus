package com.limelight

import android.app.Application
import com.limelight.distribution.DistributionChannel
import com.limelight.utils.AppTheme
import com.limelight.binding.crypto.AndroidCryptoProvider
import com.limelight.crash.CrashReporter
import com.limelight.utils.ConfigurationSyncScheduler

/**
 * Custom Application that wires up crash diagnostics as early as possible.
 *
 * Firebase 自动初始化已通过 AndroidManifest.xml 中 `tools:node="remove"` 禁用
 * FirebaseInitProvider（issue #310）。开源版改为在 [DistributionChannel.onApplicationCreate]
 * 里用 try-catch 手动初始化，防止无 GMS 框架的 ROM（峰米投影仪 / 国产盒子 / 车机）在
 * Application.onCreate 之前因 ContentProvider 自动初始化触发 SecurityException 导致
 * app 闪退。
 *
 * 有 google-services.json 且 GMS 可用的设备：手动 initializeApp 成功，
 * Crashlytics + Analytics 正常工作。
 *
 * 无 GMS 或缺失配置的设备：initializeApp 抛异常被吞，AnalyticsManager / Crashlytics
 * 调用全部静默失败（这些类内部都已包了 try-catch + 空指针守卫）。本地崩溃文件
 * 上报路径仍然有效。
 *
 * 应用商店渠道包（BuildConfig.STORE_CHANNEL）不集成 Firebase，用户同意《隐私政策》
 * 之前也不做任何初始化；两个版本的差异见 `app/src/juhaokan/README.md`。
 */
class LimelightApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        AppTheme.applyStoredAppTheme(this)
        DistributionChannel.onApplicationCreate(this)
        if (BuildConfig.STORE_CHANNEL) {
            // 渠道包到这里为止，其余初始化等用户同意《隐私政策》之后再做。
            return
        }
        CrashReporter.install(this)
        ConfigurationSyncScheduler.runNow(this)
        warmUpClientCertificate()
    }

    /**
     * 异步预热客户端证书。
     *
     * 冷启动首次进入 PcView → ComputerManagerService.poll → NvHTTP 时会同步调用
     * `cryptoProvider.getClientCertificate()`，首次使用要么从磁盘加载（数十毫秒
     * 的 IO），要么生成 RSA 2048 密钥对（数百毫秒甚至秒级 CPU）。这段耗时正好卡
     * 在用户最关心的 "PC 卡片何时亮起绿点" 路径上。
     *
     * 把这次访问提前到 Application.onCreate 里、用最低优先级线程做，等用户走到
     * PcView 时证书已经在内存里，`getClientCertificate()` 直接返回缓存。
     *
     * 用低优先级 Thread 而不是协程是为了：
     * - 避免拉起 CoroutineScope / Dispatchers 体系，减少冷启动模块加载
     * - 显式 `MIN_PRIORITY` 让出 CPU 给 UI 线程的首帧绘制
     */
    internal fun warmUpClientCertificate() {
        Thread({
            try {
                AndroidCryptoProvider(this).getClientCertificate()
            } catch (t: Throwable) {
                // 预热失败不影响后续真实路径——它会自己重试。
                t.printStackTrace()
            }
        }, "cert-warmup").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = true
            start()
        }
    }
}
