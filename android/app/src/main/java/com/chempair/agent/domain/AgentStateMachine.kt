package com.chempair.agent.domain

import org.json.JSONArray
import org.json.JSONObject

/**
 * Core On-Device Agent Decision Engine for hazardous-chemical storage & SDS compliance.
 * Coordinates VLM structured scene extraction, fail-closed CAS checksum verification,
 * P30 Pro optical tool routing (native 2.5cm macro / 5x telephoto fallback),
 * deterministic graph conflict evaluation, and closed-loop remediation verification.
 */
class AgentStateMachine(private val store: RuleStore) {
    private val compatibility = CompatibilityEngine(store)

    fun processInspectionFrame(
        quality: ImageQualityReport?,
        rawVlmOutput: String,
        inferenceMillis: Long = 0L,
        skipQualityGate: Boolean = false,
        priorOverviewDecision: AgentDecision? = null,
    ): AgentDecision {
        // Gate 1: Optical signal sanity BEFORE or ALONGSIDE VLM
        if (!skipQualityGate && quality != null && !quality.passed) {
            val tool = if (quality.isBlurry) RecommendedTool.REQUEST_P30_NATIVE_MACRO else RecommendedTool.REQUEST_CLOSEUP_RESCAN
            val reason = buildString {
                if (quality.isBlurry) append("画面对焦模糊 (清晰度=${"%.1f".format(quality.blurVariance)})；")
                if (quality.isOverexposed) append("强光反光过曝 (${(quality.overexposedFraction * 100).toInt()}%)，请微侧角度或关闪光灯；")
                if (quality.isTooDark) append("光线过暗，请开启 P30 Pro 补光灯；")
                append("为避免小字体误判，已拦截分析，请重新拍摄。")
            }
            return AgentDecision(
                phase = AgentPhase.NEEDS_MACRO_RECAPTURE,
                tool = tool,
                toolPromptZh = reason,
                observations = emptyList(),
                findings = emptyList(),
                qualityReport = quality,
                modelRawOutput = rawVlmOutput,
                canSealReport = false,
                inferenceMillis = inferenceMillis,
            )
        }

        val parsedContainers = parseVlmContainers(rawVlmOutput)
        val freshlyResolved = parsedContainers.map { compatibility.resolveContainer(it) }
        val shouldMergeMacro = priorOverviewDecision != null &&
            priorOverviewDecision.phase == AgentPhase.NEEDS_MACRO_RECAPTURE &&
            priorOverviewDecision.observations.isNotEmpty() &&
            freshlyResolved.isNotEmpty() &&
            freshlyResolved.size <= priorOverviewDecision.observations.size

        val resolvedContainers = if (shouldMergeMacro) {
            mergeMacroObservations(priorOverviewDecision!!.observations, freshlyResolved)
        } else {
            freshlyResolved
        }
        val mergeNotePrefix = if (shouldMergeMacro) "（已将微距特写结果合并回当前同托盘前序容器列表）" else ""

        // Gate 2: Fail-Closed Neuro-Symbolic check (checksum invalid, unreadable without valid resolution, etc.)
        val badCasContainers = resolvedContainers.filter { it.casCheckPassed == false }
        val unreadableContainers = resolvedContainers.filter {
            it.labelCorrodedOrUnreadable && it.casCheckPassed != true && it.resolvedChemicals.isEmpty()
        }
        val unresolvedContainers = resolvedContainers.filter {
            it.resolvedChemicals.isEmpty() && !it.ghsLabelMissing && !it.labelCorrodedOrUnreadable
        }

        if (badCasContainers.isNotEmpty() || unreadableContainers.isNotEmpty()) {
            val detail = buildString {
                if (mergeNotePrefix.isNotEmpty()) appendLine(mergeNotePrefix)
                if (badCasContainers.isNotEmpty()) {
                    val badList = badCasContainers.joinToString("、") {
                        "#${it.index} 识别到疑似错误 CAS「${it.rawCasCandidate}」"
                    }
                    append("CAS 数学校验位校验失败：$badList。1B 端侧模型可能将小数位看花，禁止瞎猜！请点击【微距特写补拍】用 P30 Pro 原生 2.5cm 超级微距贴近 3cm 单独拍清瓶签。")
                }
                if (unreadableContainers.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    val ur = unreadableContainers.joinToString("、") { "#${it.index}「${it.labelText}」" }
                    append("检测到标签模糊/腐蚀反光：$ur。安全起见，请调用原生超级微距特写补拍确认实体身份。")
                }
            }
            return AgentDecision(
                phase = AgentPhase.NEEDS_MACRO_RECAPTURE,
                tool = RecommendedTool.REQUEST_P30_NATIVE_MACRO,
                toolPromptZh = detail,
                observations = resolvedContainers,
                findings = compatibility.evaluate(resolvedContainers),
                qualityReport = quality,
                modelRawOutput = rawVlmOutput,
                canSealReport = false,
                inferenceMillis = inferenceMillis,
            )
        }

        val findings = compatibility.evaluate(resolvedContainers)
        val hasBlockingFinding = findings.any { it.severity == Severity.FATAL || it.severity == Severity.DANGER }

        if (hasBlockingFinding || findings.isNotEmpty()) {
            val fatalCount = findings.count { it.severity == Severity.FATAL }
            val dangerCount = findings.count { it.severity == Severity.DANGER }
            val warnCount = findings.count { it.severity == Severity.WARNING }
            val summary = buildString {
                append(mergeNotePrefix)
                append("检出隐患：")
                if (fatalCount > 0) append("${fatalCount} 项致命禁忌 ")
                if (dangerCount > 0) append("${dangerCount} 项高危混放/违规 ")
                if (warnCount > 0) append("${warnCount} 项隔离警告")
                append("。请按下方整改动作将冲突容器隔离/搬离或补全标贴后，再次拍摄【整改复核图】才可签发封条。")
            }
            return AgentDecision(
                phase = AgentPhase.REMEDIATION_REQUIRED,
                tool = RecommendedTool.SEPARATE_CONTAINERS_AND_REVERIFY,
                toolPromptZh = summary,
                observations = resolvedContainers,
                findings = findings,
                qualityReport = quality,
                modelRawOutput = rawVlmOutput,
                canSealReport = false,
                inferenceMillis = inferenceMillis,
            )
        }

        if (resolvedContainers.isEmpty() || unresolvedContainers.size == resolvedContainers.size) {
            return AgentDecision(
                phase = AgentPhase.NEEDS_MACRO_RECAPTURE,
                tool = RecommendedTool.REQUEST_P30_NATIVE_MACRO,
                toolPromptZh = "${mergeNotePrefix}未能从当前画面可靠识别到词典内已知化学品（识别候选数=${resolvedContainers.size}）。请拉近用微距或调整灯光拍清品名/CAS号。",
                observations = resolvedContainers,
                findings = emptyList(),
                qualityReport = quality,
                modelRawOutput = rawVlmOutput,
                canSealReport = false,
                inferenceMillis = inferenceMillis,
            )
        }

        if (unresolvedContainers.isNotEmpty()) {
            val names = unresolvedContainers.joinToString("、") { "#${it.index}「${it.labelText}」" }
            return AgentDecision(
                phase = AgentPhase.NEEDS_MACRO_RECAPTURE,
                tool = RecommendedTool.REQUEST_P30_NATIVE_MACRO,
                toolPromptZh = "${mergeNotePrefix}容器 $names 尚未命中本地安全词库/SDS（疑因距离过远或未先扫描厂家 SDS）。请先微距补拍该瓶身或通过【扫SDS入库】导入该试剂说明书。",
                observations = resolvedContainers,
                findings = emptyList(),
                qualityReport = quality,
                modelRawOutput = rawVlmOutput,
                canSealReport = false,
                inferenceMillis = inferenceMillis,
            )
        }

        val okNames = resolvedContainers.flatMap { it.resolvedChemicals }.map { it.nameZh }.distinct().joinToString("、")
        return AgentDecision(
            phase = AgentPhase.PASS_SEALABLE,
            tool = RecommendedTool.EXPORT_SIGNED_PDF_SEAL,
            toolPromptZh = "${mergeNotePrefix}同域已核验 ${resolvedContainers.size} 个容器（$okNames），经 GB 15603-2022 与本地 SDS 图引擎交叉计算：零混放禁忌冲突，可安全签发离线防篡改验货/巡检封条 PDF。",
            observations = resolvedContainers,
            findings = emptyList(),
            qualityReport = quality,
            modelRawOutput = rawVlmOutput,
            canSealReport = true,
            inferenceMillis = inferenceMillis,
        )
    }

    /**
     * Merges a close-up macro frame back into an unresolved wide-shot shelf/tray observation list.
     * Replaces matching/unverified wide containers in-place while preserving their original shelf `zoneName`
     * so inter-container compatibility checks compare all co-located bottles together.
     */
    private fun mergeMacroObservations(
        prior: List<ObservedContainer>,
        macro: List<ObservedContainer>,
    ): List<ObservedContainer> {
        val merged = prior.toMutableList()
        val unverifiedIndices = merged.indices.filter { idx -> needsMacroClarification(merged[idx]) }

        fun norm(s: String): String = s.trim().lowercase().replace(Regex("[\\s\\-_（）()]+"), "")

        val fallbackZone = prior.firstOrNull()?.zoneName ?: "默认同托盘/同隔层"
        val consumedPrior = mutableSetOf<Int>()

        for (m in macro) {
            val mNorm = norm(m.labelText)
            val mCas = m.resolvedChemicals.firstOrNull()?.cas ?: m.rawCasCandidate

            // 1) Prefer unverified/bad-CAS container with matching label or chemical identity
            var matchIdx = unverifiedIndices.firstOrNull { idx ->
                idx !in consumedPrior && containersReferToSameBottle(merged[idx], m, mNorm, mCas, ::norm)
            }
            // 2) If there is exactly one unverified container left, replace it directly with the macro shot
            if (matchIdx == null && unverifiedIndices.count { it !in consumedPrior } == 1 && macro.size == 1) {
                matchIdx = unverifiedIndices.first { it !in consumedPrior }
            }
            // 3) Otherwise match any already-known container with the same label/CAS to refresh it
            if (matchIdx == null) {
                matchIdx = merged.indices.firstOrNull { idx ->
                    idx !in consumedPrior && containersReferToSameBottle(merged[idx], m, mNorm, mCas, ::norm)
                }
            }

            if (matchIdx != null) {
                consumedPrior.add(matchIdx)
                val targetZone = merged[matchIdx].zoneName
                merged[matchIdx] = m.copy(index = matchIdx + 1, zoneName = targetZone)
            } else {
                merged.add(m.copy(index = merged.size + 1, zoneName = fallbackZone))
            }
        }

        return merged.mapIndexed { idx, obs -> obs.copy(index = idx + 1) }
    }

    private fun needsMacroClarification(obs: ObservedContainer): Boolean {
        return obs.casCheckPassed == false ||
            (obs.labelCorrodedOrUnreadable && obs.casCheckPassed != true && obs.resolvedChemicals.isEmpty()) ||
            obs.resolvedChemicals.isEmpty()
    }

    private fun containersReferToSameBottle(
        priorObs: ObservedContainer,
        macroObs: ObservedContainer,
        macroNormLabel: String,
        macroCas: String?,
        normFn: (String) -> String,
    ): Boolean {
        val pNorm = normFn(priorObs.labelText)
        if (pNorm.length >= 2 && macroNormLabel.length >= 2 && (pNorm.contains(macroNormLabel) || macroNormLabel.contains(pNorm))) {
            return true
        }
        val pResolvedCas = priorObs.resolvedChemicals.map { it.cas }.toSet()
        val mResolvedCas = macroObs.resolvedChemicals.map { it.cas }.toSet()
        if (pResolvedCas.isNotEmpty() && pResolvedCas.intersect(mResolvedCas).isNotEmpty()) {
            return true
        }
        return macroCas != null && macroCas in pResolvedCas
    }

    /**
     * Parses MiniCPM-V 4.7 1B structured JSON output with resilient extraction
     * (strips code fences, <think> blocks, or surrounds) and falls back cleanly.
     */
    fun parseVlmContainers(rawOutput: String): List<ObservedContainer> {
        val stripped = rawOutput
            .replace(Regex("<think>[\\s\\S]*?</think>"), "")
            .replace("```json", "")
            .replace("```", "")
            .trim()

        val jsonPayload = extractJsonBlock(stripped)
        if (jsonPayload != null) {
            try {
                val root = if (jsonPayload.startsWith("[")) {
                    JSONObject().put("containers", JSONArray(jsonPayload))
                } else {
                    JSONObject(jsonPayload)
                }
                val arr = root.optJSONArray("containers") ?: root.optJSONArray("items") ?: JSONArray()
                val zone = root.optString("zone", "默认同托盘/同隔层").ifBlank { "默认同托盘/同隔层" }
                val out = mutableListOf<ObservedContainer>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val compArr = obj.optJSONArray("components")
                    val comps = mutableListOf<String>()
                    if (compArr != null) {
                        for (k in 0 until compArr.length()) {
                            compArr.optString(k).trim().takeIf { it.isNotEmpty() }?.let { comps.add(it) }
                        }
                    }
                    val fillVal = if (obj.has("fill_percent") && !obj.isNull("fill_percent")) {
                        obj.optInt("fill_percent", -1).takeIf { it >= 0 }
                    } else null

                    val label = obj.optString("name", obj.optString("label", "")).trim()
                    val explicitCas = obj.optString("cas", "").trim()
                        .takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                    val fallbackCas = if (explicitCas == null) {
                        val combinedText = "$label ${comps.joinToString(" ")}"
                        CasValidator.extractCandidates(combinedText).firstOrNull()?.first
                    } else null
                    val cas = explicitCas ?: fallbackCas
                    if (label.isEmpty() && cas == null && comps.isEmpty()) continue

                    out.add(
                        ObservedContainer(
                            index = i + 1,
                            labelText = label.ifBlank { cas ?: comps.joinToString("+") },
                            rawCasCandidate = cas,
                            components = comps,
                            zoneName = obj.optString("zone", zone).ifBlank { zone },
                            isWasteDrum = obj.optBoolean("is_waste_drum", obj.optBoolean("is_waste", false)),
                            fillPercent = fillVal,
                            capOpen = obj.optBoolean("cap_open", false),
                            ghsLabelMissing = obj.optBoolean("ghs_label_missing", obj.optBoolean("missing_ghs", false)),
                            labelCorrodedOrUnreadable = obj.optBoolean("label_unreadable", obj.optBoolean("unreadable", false)),
                        )
                    )
                }
                if (out.isNotEmpty()) return out
            } catch (_: Exception) {
                // Fall back to line/token parsing if VLM produced partial JSON
            }
        }

        // Resilient fallback if VLM emitted free-form text or broken JSON
        val casMatches = CasValidator.extractCandidates(stripped)
        if (casMatches.isNotEmpty()) {
            return casMatches.mapIndexed { idx, (cas, _) ->
                ObservedContainer(
                    index = idx + 1,
                    labelText = "CAS $cas",
                    rawCasCandidate = cas,
                )
            }
        }

        val lines = stripped.lines()
            .map { it.trim().trimStart('-', '*', '•', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', '.', ' ') }
            .filter { it.length >= 2 }
        return lines.take(12).mapIndexed { idx, text ->
            ObservedContainer(
                index = idx + 1,
                labelText = text.take(80),
            )
        }
    }

    private fun extractJsonBlock(s: String): String? {
        val objStart = s.indexOf('{')
        val arrStart = s.indexOf('[')
        return when {
            objStart >= 0 && (arrStart < 0 || objStart < arrStart) -> {
                val end = s.lastIndexOf('}')
                if (end > objStart) s.substring(objStart, end + 1) else null
            }
            arrStart >= 0 -> {
                val end = s.lastIndexOf(']')
                if (end > arrStart) s.substring(arrStart, end + 1) else null
            }
            else -> null
        }
    }
}
