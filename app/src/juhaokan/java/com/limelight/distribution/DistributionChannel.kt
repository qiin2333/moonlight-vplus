package com.limelight.distribution

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.preference.PreferenceScreen
import com.limelight.LimelightApplication
import com.limelight.crash.CrashReporter
import com.limelight.legal.ConsentActivity
import com.limelight.legal.LegalDocumentActivity
import com.limelight.legal.PrivacyConsent
import com.limelight.utils.ConfigurationSyncScheduler

/**
 * 应用商店合规渠道（juhaokan flavor）的发行差异。与开源渠道的同名类方法签名一致，
 * 规则见 `app/src/juhaokan/README.md`。
 */
object DistributionChannel {

    /** 本进程里用户是否已经同意《用户协议》《隐私政策》。 */
    @Volatile
    private var consentGranted = false

    @Volatile
    private var initializedAfterConsent = false

    /**
     * 用户同意《用户协议》《隐私政策》之前什么都不做，之后创建的任何页面都先交给同意页。
     * 开源版的实现在这里初始化 Firebase，渠道包没有这一步。
     */
    fun onApplicationCreate(app: Application) {
        consentGranted = PrivacyConsent.isGranted(app)
        if (!consentGranted) {
            app.registerActivityLifecycleCallbacks(ConsentGate)
            return
        }
        initializeAfterConsent(app)
    }

    /**
     * 已有有效同意时返回 true；否则把前台交给同意页、结束 [activity]，并返回 false，
     * 调用方必须直接从 onCreate 返回，不再初始化。同一个页面重复调用只交接一次。
     */
    fun ensureLegalConsent(activity: Activity): Boolean {
        if (consentGranted) return true
        if (!activity.isFinishing) {
            handOverToConsentScreen(activity)
            activity.finish()
        }
        return false
    }

    /** `StoreComponentFactory` 据此决定一个页面要不要换成空壳。 */
    internal fun allowsActivity(className: String): Boolean =
        consentGranted ||
            className == ConsentActivity::class.java.name ||
            className == LegalDocumentActivity::class.java.name

    /**
     * 入口页面因为没有同意而被结束以后，系统的生命周期回调还会把它走完。
     * 返回 true 表示这次回调应当什么都不做。
     */
    fun isSuspended(activity: Activity): Boolean = !consentGranted && activity.isFinishing

    /** 用户在同意页点了“同意”后调用，这时才初始化崩溃记录等组件。 */
    fun onConsentGranted(app: Application) {
        consentGranted = true
        initializeAfterConsent(app)
    }

    fun applySettingsPolicy(screen: PreferenceScreen) {
        StoreSettingsPolicy.apply(screen, screen.context)
    }

    @Synchronized
    private fun initializeAfterConsent(app: Application) {
        if (initializedAfterConsent) return
        initializedAfterConsent = true
        // 从开源版升级上来时可能还留着定时同步的闹钟，渠道包不做后台同步，一并清掉。
        ConfigurationSyncScheduler.cancel(app)
        CrashReporter.install(app)
        (app as? LimelightApplication)?.warmUpClientCertificate()
    }

    private fun handOverToConsentScreen(activity: Activity) {
        // CLEAR_TASK 只能配 NEW_TASK：入口页面可能运行在别的应用的任务里
        // （例如桌面的小组件选机页），这样清的始终是本应用自己的任务。
        activity.startActivity(
            Intent(activity, ConsentActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        )
    }

    /**
     * 兜底：安装或更新后的第一次启动，系统可能从最近任务直接恢复到设置页、应用列表页
     * 这类非入口页面，绕过入口页面上的检查。这里在任何一个页面创建时都把前台交还给同意页。
     */
    private object ConsentGate : Application.ActivityLifecycleCallbacks {
        override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) =
            handOver(activity)

        // API 29 以下没有 preCreated 回调，改在 onCreate 里（页面自己的代码执行之前）接管。
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) =
            handOver(activity)

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit

        private fun handOver(activity: Activity) {
            if (activity.isFinishing || activity is ConsentActivity || activity is LegalDocumentActivity) {
                return
            }
            ensureLegalConsent(activity)
        }
    }
}
