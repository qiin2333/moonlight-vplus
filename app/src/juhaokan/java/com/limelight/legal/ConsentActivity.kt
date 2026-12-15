package com.limelight.legal

import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.limelight.PcView
import com.limelight.R
import com.limelight.distribution.DistributionChannel
import com.limelight.ui.ThemedActivity
import com.limelight.ui.UiDismissKeyHandler
import com.limelight.utils.AppDialogStyler
import com.limelight.utils.UiHelper

/**
 * 首次启动、以及更新后首次启动时的《用户协议》《隐私政策》同意页（协议附件三第 4、5 项）。
 *
 * 用户同意之前，除本页外不初始化任何组件；不同意、按返回键都直接退出，不进入应用。
 */
class ConsentActivity : ThemedActivity() {
    private var consentDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiHelper.setLocale(this)
        if (PrivacyConsent.isGranted(this)) {
            openMainScreen()
            return
        }
        UiHelper.notifyNewRootView(this)
        val dialog = createConsentDialog()
        consentDialog = dialog
        dialog.show()
    }

    override fun onDestroy() {
        consentDialog?.dismiss()
        consentDialog = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        decline()
    }

    private fun createConsentDialog(): AlertDialog {
        val message = TextView(this).apply {
            setText(R.string.legal_consent_message)
            setTextSize(bodyTextSizeSp)
            setTextColor(ContextCompat.getColor(context, R.color.app_dialog_text_primary))
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        val documentLinks = listOf(
            documentLink(R.string.legal_user_agreement, LegalDocument.USER_AGREEMENT),
            documentLink(R.string.legal_privacy_policy, LegalDocument.PRIVACY_POLICY)
        )
        val sideBySide = !linksStackVertically
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(24), dp(4), dp(24), dp(8))
            addView(
                message,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                LinearLayout(this@ConsentActivity).apply {
                    orientation = if (sideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                    documentLinks.forEach { link ->
                        val linkParams = if (sideBySide) {
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        } else {
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                        }.apply {
                            marginStart = dp(6)
                            marginEnd = dp(6)
                        }
                        addView(link, linkParams)
                    }
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(18) }
            )
        }
        // 屏幕高度不够时（手机横屏加最大字号）内容在标题和按钮之间滚动，不会被按钮盖住
        val scrollableContent = ScrollView(this).apply {
            isFocusable = false
            addView(content)
        }

        val dialog = AlertDialog.Builder(this, R.style.AppDialogStyle)
            .setTitle(R.string.legal_consent_title)
            .setView(scrollableContent)
            .setPositiveButton(R.string.legal_consent_agree) { _, _ -> agree() }
            .setNegativeButton(R.string.legal_consent_decline) { _, _ -> decline() }
            .setCancelable(false)
            .create()
        AppDialogStyler.apply(dialog, this)
        // 弹窗不能关掉：返回键、手柄 B、Esc 都视为不同意，否则遥控器用户无法离开。
        dialog.setOnKeyListener { _, keyCode, event ->
            UiDismissKeyHandler.handle(event.action, keyCode, ::decline)
        }
        dialog.setOnShowListener {
            // 遥控器上初始焦点落在查看协议上，而不是“同意”。往下不会离开协议和“同意”这一路，
            // 不会因为方向键落在哪一边而误触“不同意并退出”。
            val agreeButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            agreeButton.id = View.generateViewId()
            val (firstLink, secondLink) = documentLinks
            secondLink.id = View.generateViewId()
            firstLink.nextFocusDownId = if (sideBySide) agreeButton.id else secondLink.id
            secondLink.nextFocusDownId = agreeButton.id
            firstLink.requestFocus()
        }
        return dialog
    }

    /**
     * 两个标题并排时各占一半宽度。窄屏或大字号下英文会在单词中间折行，这时改成上下排列。
     * 按字号折算后屏宽不足 600dp 就上下排：电视（960dp）在 1.3 倍字号以内仍然并排。
     */
    private val linksStackVertically: Boolean
        get() {
            val configuration = resources.configuration
            @Suppress("DEPRECATION")
            val fontScale = configuration.fontScale
            return configuration.screenWidthDp / fontScale.coerceAtLeast(0.1f) < 600
        }

    /** 查看法律文本的入口：强调色加下划线，整块可点，遥控器下有焦点底色。 */
    private fun documentLink(@StringRes label: Int, document: LegalDocument): TextView =
        TextView(this).apply {
            setText(label)
            setTextSize(bodyTextSizeSp)
            setTypeface(typeface, Typeface.BOLD)
            paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
            setTextColor(UiHelper.accentColor(context))
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPaddingRelative(dp(8), dp(8), dp(8), dp(8))
            isFocusable = true
            // 触摸模式下普通控件拿不到焦点；电视只靠遥控器操作，没有焦点就没有任何提示，所以电视上例外
            isFocusableInTouchMode = UiHelper.isTvDevice(context)
            background = ContextCompat.getDrawable(context, R.drawable.legal_document_link_bg)
            setOnClickListener { LegalDocumentActivity.open(context, document) }
        }

    private fun agree() {
        PrivacyConsent.grant(this)
        DistributionChannel.onConsentGranted(application)
        openMainScreen()
    }

    private fun decline() {
        finish()
    }

    private fun openMainScreen() {
        startActivity(Intent(this, PcView::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        finish()
    }

    private val bodyTextSizeSp: Float
        get() = if (UiHelper.isTvDevice(this)) 16f else 15f

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()
}
