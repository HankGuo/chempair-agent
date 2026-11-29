package com.chempair.agent.domain

/**
 * Mathematical validator for Chemical Abstracts Service (CAS) Registry Numbers.
 * Implements the official ACS check-digit checksum so low-res VLM digit errors
 * (e.g., reading 7664-93-9 as 7664-93-8) trigger deterministic fail-closed re-capture.
 */
object CasValidator {
    private val CAS_REGEX = Regex("""\b(\d{2,7})-(\d{2})-(\d)\b""")

    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace('—', '-')
            .replace('–', '-')
            .replace(" ", "")
        return CAS_REGEX.find(cleaned)?.value
    }

    fun isValid(casRaw: String?): Boolean {
        val norm = normalize(casRaw) ?: return false
        val parts = norm.split('-')
        if (parts.size != 3) return false
        val digits = parts[0] + parts[1]
        val expectedCheck = parts[2].toIntOrNull() ?: return false
        var weightedSum = 0
        var weight = 1
        for (i in digits.length - 1 downTo 0) {
            val d = digits[i].digitToIntOrNull() ?: return false
            weightedSum += d * weight
            weight++
        }
        return (weightedSum % 10) == expectedCheck
    }

    fun extractCandidates(text: String): List<Pair<String, Boolean>> {
        val normalizedText = text.replace('—', '-').replace('–', '-')
        return CAS_REGEX.findAll(normalizedText)
            .map { match ->
                val v = match.value
                v to isValid(v)
            }
            .distinctBy { it.first }
            .toList()
    }
}
