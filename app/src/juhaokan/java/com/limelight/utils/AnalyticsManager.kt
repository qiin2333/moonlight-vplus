package com.limelight.utils

import android.content.Context
import android.os.Bundle

/**
 * 渠道包的统计入口：不做任何事。
 *
 * 应用商店合规渠道不集成 Firebase，也不带任何统计分析或崩溃上报组件。
 * 这里保留与开源版 [AnalyticsManager] 相同的调用入口，主代码无需区分渠道。
 * 两份实现的公开方法要保持一致，改动其中一份时同步另一份。
 */
class AnalyticsManager private constructor() {

    fun startUsageTracking() = Unit

    fun stopUsageTracking() = Unit

    fun logGameStreamStart(computerName: String, appName: String?) = Unit

    fun logGameStreamEnd(computerName: String, appName: String?, durationMs: Long) = Unit

    fun logGameStreamEnd(
        computerName: String, appName: String?, effectiveDurationMs: Long,
        decoderMessage: String?, resolutionWidth: Int, resolutionHeight: Int,
        averageEndToEndLatency: Int, averageDecoderLatency: Int
    ) = Unit

    fun logAppLaunch() = Unit

    fun logCustomEvent(eventName: String, parameters: Bundle?) = Unit

    fun setUserProperty(propertyName: String, propertyValue: String) = Unit

    fun isSessionActive(): Boolean = false

    fun getCurrentSessionDuration(): Long = 0

    fun cleanup() = Unit

    companion object {
        @Volatile
        private var instance: AnalyticsManager? = null

        @Synchronized
        fun getInstance(context: Context): AnalyticsManager {
            if (instance == null) {
                instance = AnalyticsManager()
            }
            return instance!!
        }
    }
}
