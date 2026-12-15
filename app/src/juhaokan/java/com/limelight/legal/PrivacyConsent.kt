package com.limelight.legal

import android.content.Context
import com.limelight.BuildConfig

/**
 * 决定要不要再次向用户征求同意。纯函数，便于单测。
 *
 * 首次安装、以及应用更新后的第一次启动，都要重新征得同意（协议附件三第 4 项）；
 * 《用户协议》《隐私政策》有实质修改时递增 [LEGAL_REVISION]，同样会重新征求。
 */
internal object ConsentPolicy {
    /** 法律文本有实质修改时递增。 */
    const val LEGAL_REVISION = 1

    fun isConsentValid(
        consentedVersionCode: Int,
        consentedLegalRevision: Int,
        currentVersionCode: Int,
        currentLegalRevision: Int
    ): Boolean =
        currentVersionCode > 0 &&
                consentedVersionCode == currentVersionCode &&
                consentedLegalRevision == currentLegalRevision
}

/** 用户对《用户协议》《隐私政策》的同意记录，只保存在本机，不随配置导出或备份。 */
internal object PrivacyConsent {
    private const val FILE_NAME = "store_legal_consent"
    private const val KEY_VERSION_CODE = "consented_version_code"
    private const val KEY_LEGAL_REVISION = "consented_legal_revision"

    fun isGranted(context: Context): Boolean {
        val preferences = preferences(context)
        return ConsentPolicy.isConsentValid(
            consentedVersionCode = preferences.getInt(KEY_VERSION_CODE, 0),
            consentedLegalRevision = preferences.getInt(KEY_LEGAL_REVISION, 0),
            currentVersionCode = currentVersionCode(),
            currentLegalRevision = ConsentPolicy.LEGAL_REVISION
        )
    }

    /** 同步写盘：同意之后马上启动主界面，记录不能还留在异步队列里。 */
    fun grant(context: Context) {
        preferences(context).edit()
            .putInt(KEY_VERSION_CODE, currentVersionCode())
            .putInt(KEY_LEGAL_REVISION, ConsentPolicy.LEGAL_REVISION)
            .commit()
    }

    private fun currentVersionCode(): Int = BuildConfig.VERSION_CODE.toInt()

    private fun preferences(context: Context) =
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
}
