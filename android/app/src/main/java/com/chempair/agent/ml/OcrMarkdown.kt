package com.chempair.agent.ml

/**
 * Crop cleanup and Markdown assembly adapted from OpenBMB MiniCPM-OCR 1.0 Android demo,
 * adding plain-text table flattening helper for SDS Section 10 rule compilation.
 */
object OcrMarkdown {
    data class Block(
        val label: String,
        val content: String,
        val order: Int,
    )

    private val textBlockLabels = setOf(
        "text", "content", "abstract", "reference", "reference_content",
        "vertical_text", "vision_footnote", "algorithm", "header", "footer",
        "footnote", "aside_text",
    )
    private val failureMarkers = listOf(
        "failed", "cuda out of memory", "outofmemoryerror", "enginecore", "traceback",
    )
    private val commentRE = Regex("""^\s*<!--\s*(.*?)\s*-->\s*$""", RegexOption.DOT_MATCHES_ALL)
    private val htmlTagRE = Regex("""<[^>]+>""")

    fun classifyEngineText(raw: String): String {
        val match = commentRE.matchEntire(raw) ?: return raw
        val msg = match.groupValues[1].trim().lowercase()
        if (failureMarkers.any { msg.contains(it) }) return ""
        return raw
    }

    fun postprocess(raw: String, outputFormat: String, label: String): String {
        var content = truncateRepetitive(raw.trim(), if (label == "table") 5000 else 50)
        if (outputFormat == "html") {
            if (content.startsWith("```html")) content = content.drop(7)
            if (content.startsWith("```")) content = content.drop(3)
            if (content.endsWith("```")) content = content.dropLast(3)
            content = content.trim()
            if (label == "table") {
                content = OcrOtsl.convert(content).ifEmpty { content }
                content = stripHtmlTableToLines(content)
            }
        }
        return content
    }

    fun normalize(blocks: List<Block>): List<Block> {
        val seen = HashSet<String>()
        val out = ArrayList<Block>()
        for (block in blocks.sortedBy { it.order }) {
            var content = block.content.trim()
            content = Regex("""[ \t]+""").replace(content, " ")
            content = Regex("""\n{3,}""").replace(content, "\n\n")
            if (block.label == "table" || block.label == "chart") {
                val html = OcrOtsl.convert(content)
                if (html.isNotEmpty()) content = stripHtmlTableToLines(html)
            }
            if (block.label in textBlockLabels) {
                content = content.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            }
            val key = "${block.order}|${block.label}|$content"
            if (content.isEmpty() || !seen.add(key)) continue
            out.add(block.copy(content = content))
        }
        return out
    }

    fun assemble(blocks: List<Block>): String {
        val parts = ArrayList<String>()
        for (block in blocks.sortedBy { it.order }) {
            val label = block.label
            val content = block.content
            if (label in OcrPrompts.ignoreLabels) continue
            if (content.isEmpty()) continue
            val title = OcrPrompts.titleFormat[label]
            parts.add(title?.replace("{content}", content) ?: content)
        }
        return parts.joinToString("\n\n")
    }

    private fun stripHtmlTableToLines(html: String): String {
        return html
            .replace(Regex("""</tr>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""</t[dh]>""", RegexOption.IGNORE_CASE), " | ")
            .replace(htmlTagRE, "")
            .lines()
            .map { it.trim().trim('|').trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    private fun truncateRepetitive(content: String, minCount: Int): String {
        if (content.isEmpty() || content.length < minCount) return content
        val stripped = content.trim()
        if (!stripped.contains('\n') && stripped.length > 100) {
            val n = stripped.length
            val upper = n / 5
            if (upper >= 8) {
                for (unitLen in 8..upper) {
                    val unit = stripped.substring(n - unitLen)
                    var count = 0
                    var pos = n - unitLen
                    while (pos >= 0 && stripped.substring(pos, pos + unitLen) == unit) {
                        count++
                        pos -= unitLen
                    }
                    if (count >= 5 && unit.length * count > n * 0.5) {
                        return stripped.substring(0, n - count * unitLen)
                    }
                }
            }
        }
        return content
    }
}

object OcrOtsl {
    private const val NL = "<nl>"
    private const val FCEL = "<fcel>"
    private const val ECEL = "<ecel>"
    private const val LCEL = "<lcel>"
    private const val UCEL = "<ucel>"
    private const val XCEL = "<xcel>"
    private val tokenRE = Regex("""(<nl>|<fcel>|<ecel>|<lcel>|<ucel>|<xcel>)""")

    fun convert(otsl: String): String {
        if (!otsl.contains(FCEL) && !otsl.contains(NL)) return ""
        val rows = otsl.split(NL).map { it.trim() }.filter { it.isNotEmpty() }
        if (rows.isEmpty()) return ""
        val sb = StringBuilder("<table>")
        for (row in rows) {
            sb.append("<tr>")
            val cells = row.split(tokenRE).filter { it.isNotBlank() }
            for (cell in cells) {
                sb.append("<td>").append(cell.trim()).append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
        return sb.toString()
    }
}
