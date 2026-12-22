package com.limelight.distribution

import android.app.Activity
import android.app.Application
import android.util.Log
import androidx.preference.PreferenceScreen
import com.google.firebase.FirebaseApp

/**
 * 发行渠道差异的总入口。每个产品 flavor 各有一份同名实现，主代码只调用这里的方法：
 * - 开源渠道（root / nonRoot）：本文件，保持原有行为；
 * - 应用商店合规渠道（juhaokan）：`src/juhaokan/java` 下的同名文件。
 *
 * 不需要渠道专属类的差异，直接在主代码里用 `BuildConfig.STORE_CHANNEL` 关掉渠道包不提供的功能；
 * 不要在主代码里判断具体渠道名。
 */
object DistributionChannel {

    /** 在 Application.onCreate 里、恢复主题之后调用。 */
    fun onApplicationCreate(app: Application) {
        // Firebase 的自动初始化已在 AndroidManifest.xml 里用 `tools:node="remove"` 禁用
        // FirebaseInitProvider（issue #310），这里改为手动初始化，并捕获无 GMS 设备上的
        // SecurityException 等异常，避免在 Application.onCreate 之前闪退。
        //
        // 必须先于 CrashReporter.install 调用，让 Crashlytics 的 UncaughtExceptionHandler
        // 有机会安装；CrashReporter 会链式接在它后面。
        try {
            FirebaseApp.initializeApp(app)
        } catch (t: Throwable) {
            // 无 GMS / 缺 google-services.json / 系统权限异常等：静默降级
            Log.w(TAG, "Firebase init skipped: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** 用户是否已同意渠道要求的法律文本。开源版没有这一步，始终放行。 */
    fun ensureLegalConsent(activity: Activity): Boolean = true

    /** 页面是否因为缺少同意而被结束、后续的生命周期回调应当什么都不做。开源版不会出现这种情况。 */
    @Suppress("UNUSED_PARAMETER")
    fun isSuspended(activity: Activity): Boolean = false

    /** 设置页解析完成后调用，让渠道增删设置项。开源版不调整。 */
    fun applySettingsPolicy(screen: PreferenceScreen) = Unit

    private const val TAG = "LimelightApp"
}
