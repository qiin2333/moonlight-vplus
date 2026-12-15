package com.limelight.legal

import android.app.Activity
import android.os.Bundle
import com.limelight.distribution.DistributionChannel

/**
 * 同意《隐私政策》之前顶替其他页面的空壳，见 `StoreComponentFactory`。
 * 它不加载任何内容，创建后立刻把前台交给 [ConsentActivity] 并结束自己。
 */
class ConsentPlaceholderActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 生命周期回调已经在 super.onCreate 里接管过，这里只兜底。
        if (!isFinishing) DistributionChannel.ensureLegalConsent(this)
    }
}
