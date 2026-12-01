package com.chempair.agent.ml

import android.content.Context
import android.graphics.Bitmap
import com.chempair.agent.camera.ImageQualityGate
import com.chempair.agent.data.LocalRuleDatabase
import com.chempair.agent.domain.AgentDecision
import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.AgentStateMachine
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.EvidenceRecord
import com.chempair.agent.domain.ImageQualityReport
import com.chempair.agent.domain.RecommendedTool
import com.chempair.agent.domain.SdsCompiledEntry
import com.chempair.agent.domain.SdsParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

data class BenchmarkPreset(
    val id: String,
    val titleZh: String,
    val subtitleZh: String,
    val simulatedVlmJson: String,
    val qualityOverride: ImageQualityReport? = null,
)

/**
 * End-to-end on-device Agent orchestrator binding:
 * 1) CPU ImageQualityGate (sharpness/glare/dark pre-check)
 * 2) Native MiniCPM-V 4.7 1B / MiniCPM-OCR 1.0 inference
 * 3) Deterministic Neuro-Symbolic AgentStateMachine + LocalRuleDatabase (GB 15603-2022 + SDS)
 * 4) Tamper-evident SHA-256 EvidenceChain
 */
class AgentInferenceService(private val context: Context) {

    val ruleDb = LocalRuleDatabase(context)
    val bridge = NativeLlamaBridge.getInstance(context)
    private val machine = AgentStateMachine(ruleDb)

    val decisionHistory = mutableListOf<AgentDecision>()
    val evidenceChain = mutableListOf<EvidenceRecord>()

    @Volatile
    private var pendingOverviewDecision: AgentDecision? = null

    @Volatile
    var lastBitmap: Bitmap? = null
        private set

    fun startFreshSession(siteLabel: String) {
        decisionHistory.clear()
        evidenceChain.clear()
        pendingOverviewDecision = null
        EvidenceChain.append(
            chain = evidenceChain,
            phase = AgentPhase.IDLE.name,
            actionNote = "巡检会话启动: $siteLabel",
            payloadJson = """{"site":"$siteLabel"}""",
        )
    }

    suspend fun inspectBitmapWithRealVlm(
        bitmap: Bitmap,
        zoneLabel: String,
        sliceCap: Int = 3,
        mergeWithPendingOverview: Boolean = true,
        onProgress: (String) -> Unit = {},
    ): AgentDecision = withContext(Dispatchers.Default) {
        if (evidenceChain.isEmpty()) startFreshSession(zoneLabel)
        lastBitmap = bitmap

        onProgress("1/3 正在运行端侧光学信号质量门控 (拉普拉斯清晰度/反光检查)...")
        val quality = ImageQualityGate.analyzeBitmap(bitmap)
        val jpegBytes = ImageQualityGate.prepareVlmImageBytes(bitmap, maxSide = 960, jpegQuality = 90)
        val imgSha = ImageQualityGate.sha256Hex(jpegBytes)

        if (!quality.passed) {
            val gated = machine.processInspectionFrame(
                quality = quality,
                rawVlmOutput = "",
                inferenceMillis = 0L,
            )
            recordStep(gated, "光学门控拦截 -> 触发原生微距工具", imgSha)
            return@withContext gated
        }

        val resolved = ModelRegistry.resolve(context, ModelRegistry.SCENE_V47_1B)
        if (!resolved.ready) {
            val missingDecision = AgentDecision(
                phase = AgentPhase.IDLE,
                tool = RecommendedTool.REQUEST_CLOSEUP_RESCAN,
                toolPromptZh = "未检测到端侧模型文件 (${resolved.spec.ggufFileName})。请前往【端侧模型管理】下载，或连接电脑运行 scripts/push_models_to_phone.sh 推送模型后离线运行。",
                observations = emptyList(),
                findings = emptyList(),
                qualityReport = quality,
                modelRawOutput = "MODEL_NOT_INSTALLED",
                canSealReport = false,
            )
            return@withContext missingDecision
        }

        onProgress("2/3 正在加载 MiniCPM-V 4.7 1B 端侧多模态引擎...")
        bridge.ensureLoaded(resolved, imageMaxSliceNums = sliceCap, temperature = 0.0f)

        onProgress("3/3 MiniCPM-V 4.7 1B 纯离线识别瓶签与 CAS 编号中...")
        val t0 = System.currentTimeMillis()
        val rawVlm = bridge.runVisionTurn(
            imageBytes = jpegBytes,
            systemPrompt = SCENE_SYSTEM_PROMPT,
            userPrompt = buildSceneUserPrompt(zoneLabel),
            maxTokens = 448,
            clearBefore = true,
            onToken = null,
        )
        val elapsed = System.currentTimeMillis() - t0

        val prior = if (mergeWithPendingOverview) pendingOverviewDecision else null
        val decision = machine.processInspectionFrame(
            quality = quality,
            rawVlmOutput = rawVlm,
            inferenceMillis = elapsed,
            priorOverviewDecision = prior,
        )
        updatePendingOverview(decision)
        recordStep(decision, "MiniCPM-V 4.7 1B 视觉提取 + GB 15603 图谱裁决", imgSha)
        decision
    }

    /**
     * Evaluates a structured extraction JSON or fixture through the real on-device SQLite DB,
     * CAS validator, AgentStateMachine, and EvidenceChain (used both by Instrumentation tests
     * and the UI offline deterministic benchmark walkthrough).
     */
    fun inspectVerifiedExtraction(
        rawJsonOutput: String,
        quality: ImageQualityReport,
        note: String,
        imageSha256: String? = null,
        bitmapForReport: Bitmap? = null,
        inferenceMillis: Long = 0L,
        mergeWithPendingOverview: Boolean = true,
    ): AgentDecision {
        if (evidenceChain.isEmpty()) startFreshSession(note)
        if (bitmapForReport != null) lastBitmap = bitmapForReport
        val prior = if (mergeWithPendingOverview) pendingOverviewDecision else null
        val decision = machine.processInspectionFrame(
            quality = quality,
            rawVlmOutput = rawJsonOutput,
            inferenceMillis = inferenceMillis,
            priorOverviewDecision = prior,
        )
        updatePendingOverview(decision)
        recordStep(decision, note, imageSha256)
        return decision
    }

    private fun updatePendingOverview(decision: AgentDecision) {
        pendingOverviewDecision = when {
            decision.phase == AgentPhase.NEEDS_MACRO_RECAPTURE && decision.observations.isNotEmpty() -> decision
            decision.phase == AgentPhase.NEEDS_MACRO_RECAPTURE -> pendingOverviewDecision
            else -> null
        }
    }

    suspend fun compileSdsFromBitmap(
        page: Bitmap,
        onStatus: (String) -> Unit,
    ): Pair<SdsCompiledEntry, String> = withContext(Dispatchers.Default) {
        val ocrSpec = ModelRegistry.resolve(context, ModelRegistry.OCR_1_0)
        check(ocrSpec.ready && ocrSpec.layoutFile != null) {
            "未检测到 MiniCPM-OCR 1.0 模型与 PP-DocLayoutV3 ONNX 文件，请先在【模型管理】准备。"
        }

        // Release VLM memory before loading OCR model on 6GB+ Android devices.
        // LayoutDetector already crops into tight semantic regions, so sliceCap=1 avoids redundant 3x slicing per crop.
        bridge.unloadCurrentModel()
        onStatus("加载 PP-DocLayoutV3 版面分析 + MiniCPM-OCR 1.0...")
        bridge.ensureLoaded(ocrSpec, imageMaxSliceNums = 1, temperature = 0.0f)

        val blocks = mutableListOf<OcrMarkdown.Block>()
        LayoutDetector(ocrSpec.layoutFile.absolutePath).use { detector ->
            val boxes = detector.detect(page)
            val crops = OcrLayout.crops(boxes, page)
            if (crops.isEmpty()) {
                onStatus("整页 OCR 文本抽取...")
                val raw = ocrBitmapSingleTurn(page, OcrPrompts.defaultPrompt.prompt, 1536)
                blocks.add(OcrMarkdown.Block("text", raw, 0))
            } else {
                for ((idx, crop) in crops.withIndex()) {
                    val spec = OcrPrompts.promptFor(crop.label)
                    if (spec.skip || spec.prompt.isEmpty()) continue
                    onStatus("识别区块 ${idx + 1}/${crops.size} (${crop.label})...")
                    val raw = ocrBitmapSingleTurn(crop.image, spec.prompt, spec.maxTokens.coerceAtMost(1536))
                    if (crop.image !== page) crop.image.recycle()
                    val cleaned = OcrMarkdown.classifyEngineText(raw)
                    val content = OcrMarkdown.postprocess(cleaned, spec.outputFormat, crop.label)
                    blocks.add(OcrMarkdown.Block(crop.label, content, crop.order))
                }
            }
        }

        val markdown = OcrMarkdown.assemble(OcrMarkdown.normalize(blocks))
        val entry = SdsParser.parseMarkdown(
            id = "sds_${System.currentTimeMillis()}",
            ocrMarkdown = markdown,
        )
        ruleDb.saveSds(entry)
        EvidenceChain.append(
            chain = evidenceChain,
            phase = AgentPhase.OCR_COMPILING_SDS.name,
            actionNote = "OCR 编译供应商 SDS 入库: ${entry.chemicalName} (CAS=${entry.cas ?: "未知"})",
            payloadJson = """{"sdsId":"${entry.id}","incompatibles":${entry.section10Incompatibles.size}}""",
            imageSha256 = entry.sha256Hash,
        )
        bridge.unloadCurrentModel()
        entry to markdown
    }

    private suspend fun ocrBitmapSingleTurn(bitmap: Bitmap, prompt: String, maxTokens: Int): String {
        val png = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        return bridge.runVisionTurn(
            imageBytes = png,
            systemPrompt = null,
            userPrompt = prompt,
            maxTokens = maxTokens,
            clearBefore = true,
        )
    }

    private fun recordStep(decision: AgentDecision, note: String, imageSha256: String?) {
        decisionHistory.add(decision)
        EvidenceChain.append(
            chain = evidenceChain,
            phase = decision.phase.name,
            actionNote = note,
            payloadJson = """{"findings":${decision.findings.size},"sealable":${decision.canSealReport}}""",
            imageSha256 = imageSha256,
        )
    }

    companion object {
        const val SCENE_SYSTEM_PROMPT =
            "你是危化品存储安全视觉检查员。禁止输出任何解释、开场白或 Markdown 列表，必须严格以 { 开头并只输出一段合法 JSON。"

        fun buildSceneUserPrompt(zoneName: String): String = """
请识别画面中所有试剂瓶、危化品桶或危废收集桶上的标签文字。不要写分析说明，直接以 { 开头只输出合法 JSON：
{
  "zone": "$zoneName",
  "containers": [
    {
      "name": "瓶身主要化学品或试剂名称",
      "cas": "完整CAS号如7664-93-9，看不清填null",
      "components": ["若为混合危废桶，列出手写成分列表"],
      "is_waste_drum": false,
      "fill_percent": null,
      "cap_open": false,
      "ghs_label_missing": false,
      "label_unreadable": false
    }
  ]
}
注意：如果某个数字模糊无法看清，不要猜测，请将 label_unreadable 设为 true；如无数字请填 null。第一个输出字符必须是 {。
        """.trimIndent()

        val OFFLINE_BENCHMARK_PRESETS = listOf(
            BenchmarkPreset(
                id = "bleach_acid_fatal",
                titleZh = "场景A: 地下保洁库 84消毒液+洁厕灵(盐酸)",
                subtitleZh = "演示 GB 15603 + 反应产毒气(Cl2) 致命拦截与整改闭环",
                simulatedVlmJson = """
                    {"zone":"地下清洁间托盘A","containers":[
                      {"name":"84消毒液(次氯酸钠溶液)","cas":"7681-52-9","cap_open":false},
                      {"name":"强力洁厕灵(含盐酸)","cas":"7647-01-0","cap_open":false}
                    ]}
                """.trimIndent(),
            ),
            BenchmarkPreset(
                id = "cas_checksum_macro_gate",
                titleZh = "场景B: 1B端侧模型看错浓硫酸CAS尾号 -> 触发近距特写复拍",
                subtitleZh = "故意把 7664-93-9 误读为 7664-93-8，验证CAS数学门控Fail-Closed不瞎猜",
                simulatedVlmJson = """
                    {"zone":"腐蚀品实验台","containers":[
                      {"name":"浓硫酸(远景小字)","cas":"7664-93-8","label_unreadable":false},
                      {"name":"丙酮","cas":"67-64-1"}
                    ]}
                """.trimIndent(),
            ),
            BenchmarkPreset(
                id = "mixed_waste_drum_overload",
                titleZh = "场景C: 危废暂存间 手写有机废液桶(含硝酸+丙酮,92%满,未盖)",
                subtitleZh = "演示桶内多组分自反应爆炸红线 + 液位>80%超限 + 敞口挥发检测",
                simulatedVlmJson = """
                    {"zone":"室外危废暂存柜","containers":[
                      {
                        "name":"有机废液收集桶",
                        "components":["丙酮","浓硝酸"],
                        "is_waste_drum":true,
                        "fill_percent":92,
                        "cap_open":true,
                        "ghs_label_missing":true
                      }
                    ]}
                """.trimIndent(),
            ),
            BenchmarkPreset(
                id = "remediated_pass_seal",
                titleZh = "场景D: 整改复核通过 (仅保留丙酮并入合规防爆柜)",
                subtitleZh = "移除强氧化/强酸混放后重新扫图 -> 签发不可篡改 SHA-256 合规封条",
                simulatedVlmJson = """
                    {"zone":"防爆溶剂柜-格口1","containers":[
                      {"name":"丙酮","cas":"67-64-1","cap_open":false,"ghs_label_missing":false}
                    ]}
                """.trimIndent(),
            ),
            BenchmarkPreset(
                id = "lithium_electrolyte_acid_hf",
                titleZh = "场景E: 新能源锂电车间 六氟磷酸锂电解液+盐酸混存",
                subtitleZh = "演示 LiPF6 遇酸/水瞬时释放剧毒 HF 毒雾阻断 + 2.5%葡萄糖酸钙涉氟急救卡",
                simulatedVlmJson = """
                    {"zone":"锂电中试注液间暂存盘","containers":[
                      {"name":"六氟磷酸锂电解液","cas":"21324-40-3","cap_open":false},
                      {"name":"稀盐酸清洗液","cas":"7647-01-0","cap_open":false}
                    ]}
                """.trimIndent(),
            ),
            BenchmarkPreset(
                id = "semicon_piranha_tmah",
                titleZh = "场景F: 半导体湿法台 氢氟酸(HF)+光刻显影液(TMAH)混放",
                subtitleZh = "演示 SEMI S2 洁净室湿法腐蚀/神经毒素双杀阻断 + 敌腐特灵/葡萄糖酸钙双急救指引",
                simulatedVlmJson = """
                    {"zone":"洁净室湿法刻蚀槽托盘2","containers":[
                      {"name":"氢氟酸蚀刻液 (HF 49%)","cas":"7664-39-3","cap_open":false},
                      {"name":"TMAH 2.38% 光刻显影液","cas":"75-59-2","cap_open":false}
                    ]}
                """.trimIndent(),
            ),
        )
    }
}
