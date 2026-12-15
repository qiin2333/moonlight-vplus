package com.limelight.distribution

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import androidx.annotation.RequiresApi
import androidx.core.app.CoreComponentFactory
import com.limelight.legal.ConsentPlaceholderActivity

/**
 * 渠道包的组件工厂（Android 9 及以上）。
 *
 * 用户同意《用户协议》《隐私政策》之前，除了同意页和协议全文页，其余页面一律换成空壳
 * [ConsentPlaceholderActivity]。系统在安装或更新后的第一次启动时，可能从最近任务直接恢复到
 * 串流页、手册页这类非入口页面；换成空壳后，这些页面自己的 onCreate 不会执行，
 * 同意之前就不会联网或读取数据。Android 8.1 及以下没有组件工厂，退回到
 * [DistributionChannel] 里的入口检查和生命周期兜底。
 */
@SuppressLint("RestrictedApi")
@RequiresApi(29)
class StoreComponentFactory : CoreComponentFactory() {
    override fun instantiateActivity(cl: ClassLoader, className: String, intent: Intent?): Activity {
        if (DistributionChannel.allowsActivity(className)) {
            return super.instantiateActivity(cl, className, intent)
        }
        return ConsentPlaceholderActivity()
    }
}
