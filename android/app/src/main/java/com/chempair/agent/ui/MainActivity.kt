package com.chempair.agent.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chempair.agent.data.LocalRuleDatabase
import com.chempair.agent.databinding.ActivityMainBinding
import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.ImageQualityReport
import com.chempair.agent.ml.AgentInferenceService
import com.chempair.agent.ml.CpuFeatures
import com.chempair.agent.ml.ModelRegistry
import com.chempair.agent.ml.NativeLlamaBridge
import com.chempair.agent.report.CompliancePdfExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Outdoor handheld entry dashboard for ChemPair Agent (standalone Huawei P30 Pro / Android).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnStartInspection.setOnClickListener {
            startActivity(Intent(this, InspectionActivity::class.java))
        }
        binding.btnScanSds.setOnClickListener {
            startActivity(Intent(this, SdsScannerActivity::class.java))
        }
        binding.btnModelManager.setOnClickListener {
            startActivity(Intent(this, ModelManagerActivity::class.java))
        }
        binding.btnRunQuickSelfTest.setOnClickListener {
            runDeterministicSelfTest()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshDashboardStatus()
    }

    private fun refreshDashboardStatus() {
        lifecycleScope.launch {
            val sysInfo = runCatching {
                NativeLlamaBridge.getInstance(applicationContext).ensureInitialized()
            }.getOrElse { "JNI 未就绪: ${it.message}" }

            val statusText = withContext(Dispatchers.IO) {
                val stats = LocalRuleDatabase(applicationContext).use { it.getStats() }
                val v47 = ModelRegistry.resolve(applicationContext, ModelRegistry.SCENE_V47_1B)
                val ocr = ModelRegistry.resolve(applicationContext, ModelRegistry.OCR_1_0)
                val v47Tag = if (v47.ready) "已就绪 (${v47.ggufFile.length() / (1024 * 1024)} MB)" else "未推送 (可使用内置基准/去下载)"
                val ocrTag = if (ocr.ready) "已就绪" else "未推送"

                buildString {
                    appendLine("设备型号: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                    appendLine("CPU 指令: dotprod=${CpuFeatures.hasDotprod}, fp16=${CpuFeatures.hasFp16}, variant=${CpuFeatures.bestGgmlCpuVariant() ?: "baseline"}")
                    appendLine("本地图谱: ${stats.chemicalCount} 种危化品 | ${stats.aliasCount} 条别名 | ${stats.groupConflictCount} 类禁忌 | ${stats.pairRuleCount} 组反应规则 | ${stats.compiledSdsCount} 份自编译 SDS")
                    appendLine("MiniCPM-V 4.7 1B: $v47Tag")
                    appendLine("MiniCPM-OCR 1.0: $ocrTag")
                    append("原生加速后端: ${sysInfo.lineSequence().firstOrNull() ?: "ggml-cpu"}")
                }
            }
            binding.tvDeviceStatus.text = statusText
        }
    }

    private fun runDeterministicSelfTest() {
        binding.btnRunQuickSelfTest.isEnabled = false
        binding.tvQuickSelfTestResult.visibility = View.VISIBLE
        binding.tvQuickSelfTestResult.text = "正在执行端侧 DB + CAS + 状态机 + SHA-256 + PDF 闭环自检..."

        lifecycleScope.launch {
            val summary = withContext(Dispatchers.IO) {
                val svc = AgentInferenceService(applicationContext)
                svc.startFreshSession("全链路离线确定性自检")
                val sharp = ImageQualityReport(1280, 960, blurVariance = 135.0, overexposedFraction = 0.01, meanLuma = 128.0)

                val p0 = AgentInferenceService.OFFLINE_BENCHMARK_PRESETS[0]
                val d0 = svc.inspectVerifiedExtraction(p0.simulatedVlmJson, sharp, p0.titleZh)

                val p1 = AgentInferenceService.OFFLINE_BENCHMARK_PRESETS[1]
                val d1 = svc.inspectVerifiedExtraction(p1.simulatedVlmJson, sharp, p1.titleZh)

                val p3 = AgentInferenceService.OFFLINE_BENCHMARK_PRESETS[3]
                val d3 = svc.inspectVerifiedExtraction(p3.simulatedVlmJson, sharp, p3.titleZh)

                val chainValid = EvidenceChain.verify(svc.evidenceChain)
                val pdf = CompliancePdfExporter.export(
                    context = applicationContext,
                    siteLabel = "自检基准防爆区",
                    modelId = "Chempair-Deterministic-Suite",
                    decisions = svc.decisionHistory,
                    chain = svc.evidenceChain,
                    lastBitmap = null,
                )
                val passed = d0.phase == AgentPhase.REMEDIATION_REQUIRED &&
                    d1.phase == AgentPhase.NEEDS_MACRO_RECAPTURE &&
                    d3.phase == AgentPhase.PASS_SEALABLE &&
                    chainValid &&
                    pdf.exists() && pdf.length() > 1024L

                "自检结果=${if (passed) "ALL PASSED" else "FAILED"} | " +
                    "84+酸=${d0.phase.name} (${d0.findings.size}项) | " +
                    "CAS门控=${d1.phase.name} | " +
                    "复核=${d3.phase.name} | " +
                    "哈希链=${chainValid} (${svc.evidenceChain.size}步) | " +
                    "PDF=${pdf.name} (${pdf.length() / 1024} KB)"
            }
            binding.tvQuickSelfTestResult.text = summary
            binding.btnRunQuickSelfTest.isEnabled = true
        }
    }
}
