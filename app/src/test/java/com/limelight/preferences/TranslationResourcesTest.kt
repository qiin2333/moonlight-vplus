package com.limelight.preferences

import com.limelight.utils.PerformanceTemplateTokens
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class TranslationResourcesTest {
    private val src = listOf(File("src"), File("app/src")).first { File(it, "main/res/values").isDirectory }
    private val locale = Regex("values-[a-z]{2,3}(-r[A-Z]{2})?")
    private val parser = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder()

    private fun resources(dir: File): Map<String, Element> = buildMap {
        dir.listFiles().orEmpty().filter { it.extension == "xml" }.forEach { file ->
            val nodes = parser.parse(file).documentElement.childNodes
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as? Element ?: continue
                if (element.tagName != "string" && element.tagName != "string-array") continue
                val key = element.tagName + "/" + element.getAttribute("name")
                check(put(key, element) == null) { "Duplicate $key in $dir" }
            }
        }
    }

    // Locales can reorder indexed arguments and change precision (e.g. MP vs. 万像素).
    private val token = Regex("%(?:(\\d+)\\$)?([-#+0,(<]*)(?:\\d+)?(?:\\.\\d+)?([tT][A-Za-z]|[bBhHsScCdoxXeEfgGaA%n])")

    private fun signature(text: String): List<String> {
        var implicit = 0
        var previous = 0
        return token.findAll(text).map { match ->
            val (index, flags, type) = match.destructured
            if (type == "%" || type == "n") return@map type
            previous = when {
                index.isNotEmpty() -> index.toInt()
                '<' in flags -> previous
                else -> ++implicit
            }
            "$previous:$type"
        }.sorted().toList()
    }

    private fun hasUnescapedPercent(text: String) = '%' in token.replace(text, "")

    private val template = Regex("##([^#]+)##|HH:MM:SS")

    private fun metricTokens(text: String) = template.findAll(text).map {
        PerformanceTemplateTokens.canonicalize(it.groups[1]?.value ?: it.value)
    }.sorted().toList()

    @Test
    fun translatedResourcesPreserveRuntimeContracts() {
        val main = resources(File(src, "main/res/values"))
        val problems = mutableListOf<String>()
        for (sourceSet in listOf("main", "root", "nonRoot", "debug")) {
            val res = File(src, "$sourceSet/res")
            val defaults = if (sourceSet == "main") main else main + resources(File(res, "values"))
            for (dir in res.listFiles().orEmpty().filter { locale.matches(it.name) }) {
                val localized = resources(dir)
                if (sourceSet == "main" && File(dir, "strings.xml").isFile) {
                    for (key in main.keys.filter { it.startsWith("string-array/settings_search_alias_") }) {
                        if (key !in localized) problems += "$dir is missing $key"
                    }
                }
                for ((key, translation) in localized) {
                    val original = defaults[key] ?: continue
                    val label = "$dir/$key"
                    if (original.getAttribute("translatable") == "false") problems += "$label is fixed"
                    if (translation.tagName == "string-array") {
                        // Search aliases are synonyms, not positional preference choices.
                        val items = translation.getElementsByTagName("item")
                        if (key.startsWith("string-array/settings_search_alias_")) {
                            if (items.length == 0 || (0 until items.length).any { items.item(it).textContent.isBlank() }) {
                                problems += "$label has empty search terms"
                            }
                        } else if (items.length != original.getElementsByTagName("item").length) {
                            problems += "$label has a different option count"
                        }
                        continue
                    }
                    if (translation.textContent.replace("\\t", "").isBlank() && original.textContent.isNotBlank()) {
                        problems += "$label is blank"
                    }
                    if ("##" in original.textContent && metricTokens(original.textContent) != metricTokens(translation.textContent)) {
                        problems += "$label changed Crown performance tokens"
                    }
                    if (key == "string/layout_page_group_button_text_e1a27" && "DELETE" !in translation.textContent) {
                        problems += "$label must show the literal DELETE confirmation"
                    }
                    if (original.getAttribute("formatted") == "false") continue
                    val expected = signature(original.textContent)
                    val actual = signature(translation.textContent)
                    if (actual != expected) problems += "$label expected $expected but found $actual"
                    if (expected.isNotEmpty() && hasUnescapedPercent(translation.textContent)) {
                        problems += "$label contains an invalid percent escape"
                    }
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun indexedArgumentsMayMoveButCannotChangeType() {
        val expected = signature("%1\$s %2\$.1f%%")
        assertEquals(expected, signature("%2\$.0f%% %1\$s"))
        assertTrue(expected != signature("%1\$s %2\$d%%"))
        assertTrue(expected != signature("%1\$s %2\$.1f"))
        assertTrue(hasUnescapedPercent("%1\$d%%%"))
        assertTrue(!hasUnescapedPercent("%1\$d%%"))
    }
}
