package com.chempair.agent.report

import android.content.Context
import android.os.Build
import com.chempair.agent.domain.AgentDecision
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.EvidenceRecord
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

    fun export(
        context: Context,
        siteLabel: String,
        modelId: String,
        decisions: List<AgentDecision>,
        chain: List<EvidenceRecord>,
    ): File {
        require(decisions.isNotEmpty()) { "Cannot export CSV ledger without inspection decisions" }

        val outDir = File(context.filesDir, "reports").apply { mkdirs() }
        val sdfFile = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        val sdfRow = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val outFile = File(outDir, "chempair_ledger_${sdfFile.format(Date())}.csv")

        val chainValid = EvidenceChain.verify(chain)
        val tailHash = chain.lastOrNull()?.entryHash ?: "GENESIS"
        val deviceTag = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"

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

            val nowStr = sdfRow.format(Date())
            decisions.forEachIndexed { idx, decision ->
                val stepNo = idx + 1
                val containersSummary = decision.observations.joinToString(" ; ") { obs ->
                    val casPart = obs.rawCasCandidate ?: "无CAS"
                    val resolvedPart = obs.resolvedChemicals.joinToString("+") { it.nameZh }.ifBlank { "未命中" }
                    "#${obs.index} ${obs.labelText} ($casPart -> $resolvedPart)"
                }.ifBlank { "未检出容器" }

                if (decision.findings.isEmpty()) {
                    appendLine(
                        listOf(
                            nowStr,
                            siteLabel,
                            deviceTag,
                            modelId,
                            stepNo.toString(),
                            decision.phase.name,
                            containersSummary,
                            "SAFE",
                            "当前区域未检出混放禁忌或违规项",
                            "-",
                            "GB 15603-2022",
                            "常规合规留档",
                            decision.inferenceMillis.toString(),
                            if (chainValid) "VALID" else "BROKEN",
                            tailHash,
                        ).joinToString(",") { escapeCsv(it) }
                    )
                } else {
                    for (finding in decision.findings) {
                        appendLine(
                            listOf(
                                nowStr,
                                siteLabel,
                                deviceTag,
                                modelId,
                                stepNo.toString(),
                                decision.phase.name,
                                containersSummary,
                                finding.severity.name,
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

        FileOutputStream(outFile).use { fos ->
            fos.write(UTF8_BOM)
            fos.write(csvContent.toByteArray(Charsets.UTF_8))
        }
        return outFile
    }

    private fun escapeCsv(raw: String): String {
        val cleaned = raw.replace("\r\n", " ").replace('\n', ' ')
        return if (cleaned.any { it == ',' || it == '"' }) {
            "\"${cleaned.replace("\"", "\"\"")}\""
        } else {
            cleaned
        }
    }
}
