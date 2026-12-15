package com.limelight.legal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class LegalTextTest {
    private val moduleDir = listOf(File("app"), File(".")).first { File(it, "src/juhaokan").isDirectory }

    /** 随包的中英文文本要一起改：标题层级和列表结构不一致，说明其中一份漏了内容。 */
    @Test
    fun chineseAndEnglishTextsShareTheSameOutline() {
        LegalDocument.entries.forEach { document ->
            val outlines = listOf("zh", "en").map { language ->
                val text = File(moduleDir, "src/juhaokan/assets/legal/${document.assetName}_$language.md").readText()
                assertFalse("${document.assetName}_$language 用了“·”", text.contains('·'))
                LegalText.parse(text).map { block ->
                    when (block) {
                        is LegalBlock.Heading -> "H${block.level}"
                        is LegalBlock.Paragraph -> "P"
                        is LegalBlock.ListItem -> "L${block.depth}"
                    }
                }
            }
            assertEquals("${document.assetName} 的中英文结构不一致", outlines[0], outlines[1])
        }
    }

    @Test
    fun headingsParagraphsAndListsBecomeBlocksInReadingOrder() {
        val markdown = """
            ## 我们收集哪些信息
            第一段的第一行。
            - 第一项
              - 子项
            1. 带序号的一项
            它的说明行。
            2. 第二项

            空行之后的段落。
        """.trimIndent()

        assertEquals(
            listOf(
                LegalBlock.Heading(2, "我们收集哪些信息"),
                LegalBlock.Paragraph("第一段的第一行。"),
                LegalBlock.ListItem("•", "第一项", 0),
                LegalBlock.ListItem("•", "子项", 1),
                LegalBlock.ListItem("1.", "带序号的一项它的说明行。", 0),
                LegalBlock.ListItem("2.", "第二项", 0),
                LegalBlock.Paragraph("空行之后的段落。")
            ),
            LegalText.parse(markdown)
        )
    }

    @Test
    fun wrappedEnglishParagraphsKeepTheirWordBreaks() {
        val markdown = "Moonlight V+ connects to your own computer.\nIt does not use a relay server."

        assertEquals(
            listOf(LegalBlock.Paragraph("Moonlight V+ connects to your own computer. It does not use a relay server.")),
            LegalText.parse(markdown)
        )
    }

    @Test
    fun inlineMarkupIsRemovedAndLinksAreSpelledOut() {
        val markdown = "请阅读 **《用户协议》**、`版本 1.0` 和 [隐私政策](https://example.com/policy) 与 *可选* 功能。"

        assertEquals(
            listOf(LegalBlock.Paragraph("请阅读 《用户协议》、版本 1.0 和 隐私政策（https://example.com/policy） 与 可选 功能。")),
            LegalText.parse(markdown)
        )
    }
}
