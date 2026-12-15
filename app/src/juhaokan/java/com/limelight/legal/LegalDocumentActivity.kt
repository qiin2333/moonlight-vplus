package com.limelight.legal

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import androidx.core.view.WindowCompat
import com.limelight.R
import com.limelight.ui.ThemedComponentActivity
import com.limelight.utils.UiHelper
import com.limelight.utils.appAccentColor
import java.util.Locale

/**
 * 《用户协议》《隐私政策》阅读页。文本随 APK 打包，阅读时不联网；
 * 版式与开源许可页一致，遥控器上下键翻页，返回键关闭。
 */
class LegalDocumentActivity : ThemedComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiHelper.setLocale(this)
        val document = LegalDocument.fromName(intent.getStringExtra(EXTRA_DOCUMENT))
        val text = document?.let(::readDocument)
        if (document == null || text == null) {
            finish()
            return
        }
        val blocks = LegalText.parse(text)
        setContent { LegalDocumentScreen(document, blocks) }
        UiHelper.notifyNewRootView(this)
    }

    /** 中文界面读中文文本，其余语言读英文文本。 */
    private fun readDocument(document: LegalDocument): String? {
        val language = ConfigurationCompat.getLocales(resources.configuration)[0]?.language
            ?: Locale.getDefault().language
        val suffix = if (language.equals("zh", ignoreCase = true)) "zh" else "en"
        return runCatching {
            assets.open("legal/${document.assetName}_$suffix.md").bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    @Composable
    private fun LegalDocumentScreen(document: LegalDocument, blocks: List<LegalBlock>) {
        val dark = isSystemInDarkTheme()
        val base = if (dark) darkColorScheme() else lightColorScheme()
        val colors = base.copy(
            primary = appAccentColor(),
            onPrimary = Color.White,
            background = colorResource(R.color.game_menu_dialog_background),
            onBackground = colorResource(R.color.game_menu_text_primary),
            surface = colorResource(R.color.game_menu_card_background),
            onSurface = colorResource(R.color.game_menu_text_primary),
            onSurfaceVariant = colorResource(R.color.game_menu_text_secondary),
            outline = colorResource(R.color.game_menu_dialog_border)
        )
        val bodyFocus = remember { FocusRequester() }
        SideEffect {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        MaterialTheme(colorScheme = colors) {
            BackHandler { finish() }
            Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
                Column(
                    modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        TextButton(
                            onClick = { finish() },
                            modifier = Modifier.heightIn(min = 48.dp).align(Alignment.Start)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_arrow_back_24),
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(stringResource(R.string.open_source_back))
                            }
                        }
                        Text(
                            stringResource(document.titleRes),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 14.dp)
                        )
                        // 正文自己就是焦点目标：打开即聚焦，遥控器的上下键直接滚动，不需要先移到某个控件上。
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .focusRequester(bodyFocus)
                                .focusable(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            blocks.forEach { LegalBlockText(it) }
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { bodyFocus.requestFocus() }
    }

    @Composable
    private fun LegalBlockText(block: LegalBlock) {
        val textColor = MaterialTheme.colorScheme.onBackground
        when (block) {
            is LegalBlock.Heading -> Text(
                text = block.text,
                style = when (block.level) {
                    1 -> MaterialTheme.typography.titleLarge
                    2 -> MaterialTheme.typography.titleMedium
                    else -> MaterialTheme.typography.titleSmall
                },
                fontWeight = FontWeight.Bold,
                color = textColor,
                modifier = Modifier.padding(top = 10.dp)
            )
            is LegalBlock.Paragraph -> Text(
                text = block.text,
                style = MaterialTheme.typography.bodyLarge,
                color = textColor
            )
            is LegalBlock.ListItem -> Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp * block.depth)
            ) {
                Text(
                    text = block.marker,
                    style = MaterialTheme.typography.bodyLarge,
                    color = textColor
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = textColor,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    companion object {
        private const val EXTRA_DOCUMENT = "extra_legal_document"

        internal fun open(context: Context, document: LegalDocument) {
            context.startActivity(
                Intent(context, LegalDocumentActivity::class.java)
                    .putExtra(EXTRA_DOCUMENT, document.name)
            )
        }
    }
}
