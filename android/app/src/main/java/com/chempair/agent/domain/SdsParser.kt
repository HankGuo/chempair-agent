package com.chempair.agent.domain

import java.security.MessageDigest

/**
 * Deterministic parser that compiles unstructured Markdown from MiniCPM-OCR 1.0
 * scans of supplier Safety Data Sheets (SDS Sections 2, 7, and 10) into
 * local storage & incompatibility rules.
 */
object SdsParser {
    private val SECTION_HEADERS = listOf(
        2 to listOf("第2部分", "第二部分", "2.", "2 ", "SECTION 2", "危险性概述", "HAZARD IDENTIFICATION"),
        7 to listOf("第7部分", "第七部分", "7.", "7 ", "SECTION 7", "操作处置与储存", "HANDLING AND STORAGE"),
        10 to listOf("第10部分", "第十部分", "10.", "10 ", "SECTION 10", "稳定性和反应性", "STABILITY AND REACTIVITY"),
    )

    private val KNOWN_INCOMPAT_KEYWORDS = listOf(
        "强酸" to "INORG_ACID",
        "酸类" to "CORR_ACID_INORG",
        "盐酸" to "7647-01-0",
        "硫酸" to "7664-93-9",
        "硝酸" to "7697-37-2",
        "strong acids" to "CORR_ACID_INORG",
        "acids" to "CORR_ACID_INORG",
        "强碱" to "CORR_BASE",
        "碱类" to "CORR_BASE",
        "strong bases" to "CORR_BASE",
        "alkalis" to "CORR_BASE",
        "强氧化剂" to "OXIDIZER",
        "氧化剂" to "OXIDIZER",
        "oxidizing agents" to "OXIDIZER",
        "oxidizers" to "OXIDIZER",
        "次氯酸钠" to "7681-52-9",
        "hypochlorite" to "HYPOCHLORITE",
        "氨" to "1336-21-6",
        "ammonia" to "1336-21-6",
        "易燃物" to "FLAM_LIQ",
        "还原剂" to "REDUCER",
        "reducing agents" to "REDUCER",
        "活泼金属" to "WATER_REACT",
        "碱金属" to "WATER_REACT",
        "水" to "WATER",
        "氰化物" to "CYANIDE",
        "丙酮" to "67-64-1",
        "乙醇" to "64-17-5",
        "有机溶剂" to "FLAM_LIQ",
        "organic materials" to "FLAM_LIQ",
    )

    fun parseMarkdown(
        id: String,
        ocrMarkdown: String,
        createdAt: Long = System.currentTimeMillis(),
    ): SdsCompiledEntry {
        val lines = ocrMarkdown.lines()
        var currentSection = 0
        val sec2 = StringBuilder()
        val sec7 = StringBuilder()
        val sec10 = StringBuilder()

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val upper = trimmed.uppercase()

            var matchedSection = 0
            if (trimmed.startsWith("#") || upper.contains("部分") || upper.contains("SECTION")) {
                for ((secNum, keys) in SECTION_HEADERS) {
                    if (keys.any { k -> upper.contains(k.uppercase()) }) {
                        matchedSection = secNum
                        break
                    }
                }
            }
            if (matchedSection != 0) {
                currentSection = matchedSection
                continue
            }

            when (currentSection) {
                2 -> sec2.appendLine(trimmed)
                7 -> sec7.appendLine(trimmed)
                10 -> sec10.appendLine(trimmed)
            }
        }

        val casCandidates = CasValidator.extractCandidates(ocrMarkdown)
        val validCas = casCandidates.firstOrNull { it.second }?.first

        val titleLine = lines.firstOrNull { it.trim().startsWith("#") }
            ?.trimStart('#', ' ')
            ?: lines.firstOrNull { it.contains("化学品") || it.contains("Name", ignoreCase = true) }
            ?: "未命名 SDS 文档"

        val cleanName = titleLine
            .replace(Regex("(?i)(安全技术说明书|SDS|MSDS|Material Safety Data Sheet|[:：])"), " ")
            .trim()
            .take(48)
            .ifBlank { validCas ?: "未命名化学品" }

        val sec10Text = sec10.toString().ifBlank { ocrMarkdown }
        val incompats = KNOWN_INCOMPAT_KEYWORDS
            .filter { (kw, _) -> sec10Text.contains(kw, ignoreCase = true) }
            .map { "${it.first}:${it.second}" }
            .distinct()

        return SdsCompiledEntry(
            id = id,
            cas = validCas,
            chemicalName = cleanName,
            section2Hazards = sec2.toString().trim().take(500),
            section7Storage = sec7.toString().trim().take(500),
            section10Incompatibles = incompats,
            rawOcrMarkdown = ocrMarkdown,
            sha256Hash = sha256Hex(ocrMarkdown.toByteArray(Charsets.UTF_8)),
            createdAt = createdAt,
        )
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
