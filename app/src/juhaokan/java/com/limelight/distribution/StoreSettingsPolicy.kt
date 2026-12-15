package com.limelight.distribution

import android.annotation.SuppressLint
import android.content.Context
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import com.limelight.R
import com.limelight.legal.LegalDocument
import com.limelight.legal.LegalDocumentActivity
import com.limelight.preferences.BackgroundSource
import com.limelight.preferences.SearchablePreferenceCategory

/**
 * 渠道包的设置页调整，在 [com.limelight.preferences.StreamSettings] 解析完设置树之后调用。
 * 只在这个 flavor 里存在，开源版的设置页不受影响。
 */
@SuppressLint("RestrictedApi")
internal object StoreSettingsPolicy {
    private const val LEGAL_CATEGORY_KEY = "category_legal"
    private const val PRIVACY_POLICY_ENTRY_KEY = "store_privacy_policy"
    private const val USER_AGREEMENT_ENTRY_KEY = "store_user_agreement"

    /** 法律入口排在所有分类最前面，位置突出、不用滚动就能看到。 */
    private const val LEGAL_CATEGORY_ORDER = -1

    /** 渠道包不提供的设置项，都是主设置树里已有的 key。 */
    internal val hiddenEntryKeys = listOf(
        // 应用内更新：更新统一走应用商店
        "check_for_updates",
        // 指向 GitHub 的开源版隐私说明，渠道包改用随包的《隐私政策》
        "privacy_policy",
        // GitHub 账号登录及其依赖的功能
        "pref_developer_unlock",
        "crown_store_view",
        "category_framegen_settings",
        // 渠道包没有统计组件，也不做后台同步
        "checkbox_enable_analytics",
        "checkbox_config_sync_background_sync",
        "config_sync_select_directory",
        "config_sync_import_external_snapshot",
        // STUN 服务器在境外，渠道包不提供
        "checkbox_enable_stun"
    )

    /** 需要访问境外图片接口的背景图来源，渠道包的选项列表里也没有它们（见 res/values/arrays.xml）。 */
    private val remoteBackgroundSources = setOf(
        BackgroundSource.Pipw.prefValue,
        BackgroundSource.Picsum.prefValue
    )

    fun apply(screen: PreferenceScreen, context: Context) {
        val emptiedGroups = hiddenEntryKeys.mapNotNull { key ->
            screen.findPreference<Preference>(key)?.let { entry ->
                (entry.parent as? PreferenceGroup)?.also { it.removePreference(entry) }
            }
        }
        removeEmptyGroups(screen, emptiedGroups.distinct())
        resetRemovedBackgroundSource(context)
        addLegalEntries(screen, context)
    }

    private fun removeEmptyGroups(screen: PreferenceScreen, candidates: List<PreferenceGroup>) {
        candidates.forEach { group ->
            var current: PreferenceGroup? = group
            while (current != null && current !== screen && current.preferenceCount == 0) {
                val parent = current.parent as? PreferenceGroup
                parent?.removePreference(current)
                current = parent
            }
        }
    }

    private fun addLegalEntries(screen: PreferenceScreen, context: Context) {
        val category = SearchablePreferenceCategory(context).apply {
            key = LEGAL_CATEGORY_KEY
            title = context.getString(R.string.legal_category_title)
            layoutResource = R.layout.preference_category_material
            order = LEGAL_CATEGORY_ORDER
        }
        // 先挂到设置树再放条目：分类没有挂上去之前没有 PreferenceManager，往里加条目会空指针。
        screen.addPreference(category)
        category.addPreference(
            legalEntry(context, PRIVACY_POLICY_ENTRY_KEY, R.string.legal_privacy_policy, LegalDocument.PRIVACY_POLICY)
        )
        category.addPreference(
            legalEntry(context, USER_AGREEMENT_ENTRY_KEY, R.string.legal_user_agreement, LegalDocument.USER_AGREEMENT)
        )
    }

    private fun legalEntry(
        context: Context,
        key: String,
        titleRes: Int,
        document: LegalDocument
    ): Preference = Preference(context).apply {
        this.key = key
        title = context.getString(titleRes)
        isPersistent = false
        onPreferenceClickListener = Preference.OnPreferenceClickListener {
            LegalDocumentActivity.open(context, document)
            true
        }
    }

    /** 旧安装如果把背景图选成了渠道包没有的来源，退回随包的默认图，设置页才不会显示成空白。 */
    private fun resetRemovedBackgroundSource(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val storedSource = prefs.getString(BackgroundSource.KEY_SOURCE, null)
        if (storedSource != null && storedSource in remoteBackgroundSources) {
            BackgroundSource.setActive(context, BackgroundSource.Auto)
        }
    }
}
