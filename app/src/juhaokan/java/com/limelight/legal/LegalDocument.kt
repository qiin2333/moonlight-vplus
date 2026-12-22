package com.limelight.legal

import com.limelight.R

/** 渠道包内置的法律文本，随 APK 打包，查看时不联网。 */
internal enum class LegalDocument(val assetName: String, val titleRes: Int) {
    USER_AGREEMENT("user_agreement", R.string.legal_doc_user_agreement),
    PRIVACY_POLICY("privacy_policy", R.string.legal_doc_privacy_policy);

    companion object {
        fun fromName(name: String?): LegalDocument? = values().firstOrNull { it.name == name }
    }
}

/** 法律文本的一小节，供阅读页逐块排版。 */
internal sealed class LegalBlock {
    data class Heading(val level: Int, val text: String) : LegalBlock()
    data class Paragraph(val text: String) : LegalBlock()
    /** [marker] 是“•”或“1.”，[depth] 是缩进层级，从 0 起。 */
    data class ListItem(val marker: String, val text: String, val depth: Int) : LegalBlock()
}

/**
 * 把随包的 Markdown 法律文本切成 [LegalBlock]。支持标题、段落、无序和有序列表（含缩进的子项）；
 * 行内只去掉加粗、斜体、代码标记，并把链接展开成“文字（网址）”，电视上没法点链接。
 */
internal object LegalText {
    private val heading = Regex("^(#{1,6})\\s+(.+)$")
    private val bullet = Regex("^[-*+]\\s+(.+)$")
    private val numbered = Regex("^(\\d+)[.、)]\\s+(.+)$")
    private val emphasis = Regex("(\\*\\*|\\*|`)(.+?)\\1")
    private val link = Regex("\\[([^\\]]+)]\\(([^)\\s]+)\\)")

    fun parse(markdown: String): List<LegalBlock> {
        val blocks = mutableListOf<LegalBlock>()
        val paragraph = mutableListOf<String>()
        // 列表项后面不空行的说明行属于这一条；[openItemIndex] 是它的下标，-1 表示没有打开的列表项。
        var openItemIndex = -1

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks += LegalBlock.Paragraph(paragraph.reduce(::joinLines))
                paragraph.clear()
            }
        }

        for (rawLine in markdown.lineSequence()) {
            if (rawLine.isBlank()) {
                flushParagraph()
                openItemIndex = -1
                continue
            }

            val text = rawLine.trim()
            val depth = ((rawLine.length - rawLine.trimStart().length) / 2).coerceAtMost(3)
            val headingMatch = heading.find(text)
            if (headingMatch != null) {
                flushParagraph()
                blocks += LegalBlock.Heading(headingMatch.groupValues[1].length, inline(headingMatch.groupValues[2]))
                openItemIndex = -1
                continue
            }

            val bulletMatch = bullet.find(text)
            val numberedMatch = numbered.find(text)
            val item = when {
                bulletMatch != null ->
                    LegalBlock.ListItem("•", inline(bulletMatch.groupValues[1]), depth)
                numberedMatch != null ->
                    LegalBlock.ListItem(numberedMatch.groupValues[1] + ".", inline(numberedMatch.groupValues[2]), depth)
                else -> null
            }
            if (item != null) {
                flushParagraph()
                blocks += item
                openItemIndex = blocks.lastIndex
                continue
            }

            val lineText = inline(text)
            val openItem = blocks.getOrNull(openItemIndex) as? LegalBlock.ListItem
            if (openItem != null) {
                blocks[openItemIndex] = openItem.copy(text = joinLines(openItem.text, lineText))
            } else {
                paragraph += lineText
            }
        }
        flushParagraph()
        return blocks
    }

    /** 排版时被折开的行重新接上：西文之间保留空格，中文之间直接相连。 */
    private fun joinLines(previous: String, next: String): String =
        if (previous.last().code <= 0x7F && next.first().code <= 0x7F) "$previous $next" else previous + next

    private fun inline(text: String): String {
        var result = link.replace(text) { match ->
            val label = match.groupValues[1]
            val url = match.groupValues[2]
            if (label == url) label else "$label（$url）"
        }
        while (true) {
            val next = emphasis.replace(result, "$2")
            if (next == result) break
            result = next
        }
        return result.trim()
    }
}
