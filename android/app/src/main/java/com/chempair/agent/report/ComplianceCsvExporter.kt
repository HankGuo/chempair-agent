package com.chempair.agent.report

import android.content.Context
import android.os.Build
import com.chempair.agent.domain.AgentDecision
import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.EvidenceRecord
import com.chempair.agent.domain.Severity
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports field chemical compatibility inspection records & SHA-256 evidence hashes
 * into an Excel-compatible UTF-8 (with BOM) CSV ledger for campus/industrial EHS systems.
 */
object ComplianceCsvExporter {

    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val IMAGE_DIGEST = Regex("[0-9a-fA-F]{64}")

    fun export(
        context: Context,
        siteLabel: String,
        modelId: String,
        decisions: List<AgentDecision>,
        chain: List<EvidenceRecord>,
    ): File = export(
        filesDir = context.filesDir,
        deviceTag = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})",
        siteLabel = siteLabel,
        modelId = modelId,
        decisions = decisions.toList(),
        chain = chain.toList(),
    )

    internal fun export(
        filesDir: File,
        deviceTag: String,
        siteLabel: String,
        modelId: String,
        decisions: List<AgentDecision>,
        chain: List<EvidenceRecord>,
    ): File {
        require(decisions.isNotEmpty()) { "Cannot export CSV ledger without inspection decisions" }

        val outDir = File(filesDir, "reports").apply { mkdirs() }
        val sdfFile = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        val sdfRow = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)

        // Session start and document-import records are not decisions. Never shift a
        // timestamp onto another row after a missing or mismatched event.
        val frames = chain.filterNot {
            it.phase == AgentPhase.IDLE.name || it.phase == AgentPhase.OCR_COMPILING_SDS.name
        }
        val chainValid = frames.size == decisions.size &&
            EvidenceChain.verify(chain) && frames.indices.all { frames[it].matches(decisions[it]) }
        val tailHash = chain.lastOrNull()?.entryHash ?: "GENESIS"

        val csvContent = buildString {
            appendLine(
                listOf(
                    "巡检时间",
                    "巡检区域",
                    "终端机型",
                    "端侧推理引擎",
                    "帧序号",
                    "决策状态",
                    "识别容器清单",
                    "风险等级",
                    "冲突/隐患标题",
                    "化学反应与危害机理",
                    "法规标准依据",
                    "现场一分钟应急处置指引",
                    "耗时(ms)",
                    "SHA256证据链校验",
                    "链尾哈希摘要",
                ).joinToString(",") { escapeCsv(it) }
            )

            decisions.forEachIndexed { idx, decision ->
                val stepNo = idx + 1
                val frame = if (chainValid) frames[idx] else null
                val recordedAt = frame?.timestampEpochMs?.takeIf { it > 0 }?.let { sdfRow.format(Date(it)) }.orEmpty()
                // No finding is not a clearance. A missing image reference (including
                // offline presets) cannot support an affirmative inspection result.
                val verifiedPass = recordedAt.isNotEmpty() && IMAGE_DIGEST.matches(frame?.imageSha256.orEmpty()) &&
                    decision.canSealReport && decision.observations.isNotEmpty() &&
                    (decision.phase == AgentPhase.PASS_SEALABLE || decision.phase == AgentPhase.SEALED)
                val containersSummary = decision.observations.joinToString(" ; ") { obs ->
                    val casPart = obs.rawCasCandidate ?: "无CAS"
                    val resolvedPart = obs.resolvedChemicals.joinToString("+") { it.nameZh }.ifBlank { "未命中" }
                    "#${obs.index} ${obs.labelText} ($casPart -> $resolvedPart)"
                }.ifBlank { "未检出容器" }

                if (decision.findings.isEmpty()) {
                    appendLine(
                        listOf(
                            recordedAt,
                            siteLabel,
                            deviceTag,
                            modelId,
                            stepNo.toString(),
                            decision.phase.name,
                            containersSummary,
                            if (verifiedPass) "SAFE" else "NEEDS_REVIEW",
                            if (verifiedPass) "当前区域未检出混放禁忌或违规项" else "待复核：未完成核验或记录不完整",
                            "-",
                            if (verifiedPass) "GB 15603-2022" else "-",
                            if (verifiedPass) "常规合规留档" else "-",
                            decision.inferenceMillis.toString(),
                            if (chainValid) "VALID" else "BROKEN",
                            tailHash,
                        ).joinToString(",") { escapeCsv(it) }
                    )
                } else {
                    for (finding in decision.findings) {
                        appendLine(
                            listOf(
                                recordedAt,
                                siteLabel,
                                deviceTag,
                                modelId,
                                stepNo.toString(),
                                decision.phase.name,
                                containersSummary,
                                if (finding.severity == Severity.SAFE && !verifiedPass) {
                                    "NEEDS_REVIEW"
                                } else {
                                    finding.severity.name
                                },
                                finding.title,
                                finding.reactionOrHazard,
                                finding.regulation,
                                finding.emergencyGuide,
                                decision.inferenceMillis.toString(),
                                if (chainValid) "VALID" else "BROKEN",
                                tailHash,
                            ).joinToString(",") { escapeCsv(it) }
                        )
                    }
                }
            }
        }

        val outFile = File.createTempFile("chempair_ledger_${sdfFile.format(Date())}_", ".csv", outDir)
        try {
            FileOutputStream(outFile).use { fos ->
                fos.write(UTF8_BOM)
                fos.write(csvContent.toByteArray(Charsets.UTF_8))
            }
        } catch (e: Exception) {
            outFile.delete()
            throw e
        }
        return outFile
    }

    private fun EvidenceRecord.matches(decision: AgentDecision): Boolean {
        if (phase != decision.phase.name) return false
        // Only aggregate metadata is recorded by recordStep, not the complete row.
        val payload = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return false
        return payload.opt("findings") == decision.findings.size &&
            payload.opt("sealable") == decision.canSealReport
    }

    private fun escapeCsv(raw: String): String {
        val cleaned = raw.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        return if (cleaned.any { it == ',' || it == '"' }) {
            "\"${cleaned.replace("\"", "\"\"")}\""
        } else {
            cleaned
        }
    }
}
