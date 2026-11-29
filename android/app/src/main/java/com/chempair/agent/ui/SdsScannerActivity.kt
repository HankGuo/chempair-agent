package com.chempair.agent.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chempair.agent.camera.ImageQualityGate
import com.chempair.agent.camera.MacroCaptureHelper
import com.chempair.agent.camera.NativeCameraCaptureContract
import com.chempair.agent.data.LocalRuleDatabase
import com.chempair.agent.databinding.ActivitySdsScannerBinding
import com.chempair.agent.domain.SdsCompiledEntry
import com.chempair.agent.domain.SdsParser
import com.chempair.agent.ml.AgentInferenceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Compiles supplier Safety Data Sheets (SDS Sections 2/7/10) into local SQLite rules
 * offline using MiniCPM-OCR 1.0 + PP-DocLayoutV3.
 */
class SdsScannerActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySdsScannerBinding
    private lateinit var service: AgentInferenceService
    private var pendingPhoto: File? = null

    private val captureLauncher = registerForActivityResult(NativeCameraCaptureContract()) { ok ->
        val f = pendingPhoto
        if (!ok || f == null || !f.exists()) return@registerForActivityResult
        val bmp = ImageQualityGate.decodeBoundedBitmap(f, maxDim = 1800) ?: return@registerForActivityResult
        runOcrCompile(bmp)
    }

    private val galleryLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            } ?: return@launch
            runOcrCompile(bmp)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySdsScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        service = AgentInferenceService(applicationContext)

        binding.btnBackSds.setOnClickListener { finish() }
        binding.btnCaptureSds.setOnClickListener {
            val (f, uri) = MacroCaptureHelper.createCaptureOutput(this, "sds_page")
            pendingPhoto = f
            captureLauncher.launch(uri)
        }
        binding.btnPickSdsImage.setOnClickListener { galleryLauncher.launch("image/*") }
        binding.btnCompileSampleSds.setOnClickListener { compileSampleSds() }

        refreshCompiledList()
    }

    private fun runOcrCompile(bitmap: Bitmap) {
        setBusy(true, "正在释放 VLM 内存并启动 MiniCPM-OCR 1.0...")
        lifecycleScope.launch {
            val result = runCatching {
                service.compileSdsFromBitmap(bitmap) { msg ->
                    runOnUiThread { binding.tvSdsStatus.text = msg }
                }
            }
            result.onSuccess { (entry, _) ->
                binding.tvSdsStatus.text = "已编译入库: ${entry.chemicalName} (第10部分禁忌 ${entry.section10Incompatibles.size} 项)"
                refreshCompiledList()
            }.onFailure { err ->
                binding.tvSdsStatus.text = "OCR 编译失败: ${err.message}"
            }
            setBusy(false, null)
        }
    }

    private fun compileSampleSds() {
        lifecycleScope.launch {
            val entry = withContext(Dispatchers.IO) {
                val sampleMd = """
                    # 化学品安全技术说明书 (SDS)
                    化学品中文名：特种碱性电镀槽液 X-201
                    CAS号：7681-52-9
                    ## 第2部分 危险性概述
                    强碱性液体，与强酸反应剧烈放热并释放有毒气体，遇氨水或铵盐产生刺激性气雾。
                    ## 第7部分 操作处置与储存
                    储存于阴凉通风库房，远离火源及酸类库区。
                    ## 第10部分 稳定性和反应性
                    禁配物：强酸（盐酸、硝酸、磷酸）、酸性废水、还原剂、铵盐。
                """.trimIndent()
                val parsed = SdsParser.parseMarkdown("sds_sample_${System.currentTimeMillis()}", sampleMd)
                service.ruleDb.saveSds(parsed)
                parsed
            }
            binding.tvSdsStatus.text = "已编译标准 SDS: ${entry.chemicalName} | 禁配物=${entry.section10Incompatibles.joinToString("、")}"
            refreshCompiledList()
        }
    }

    private fun refreshCompiledList() {
        lifecycleScope.launch {
            val list: List<SdsCompiledEntry> = withContext(Dispatchers.IO) {
                LocalRuleDatabase(applicationContext).use { it.listSds() }
            }
            binding.tvSdsCompiledList.text = buildString {
                appendLine("本地已编译入库供应商 SDS (${list.size} 份):")
                if (list.isEmpty()) {
                    append("（暂无自编译 SDS。可拍照导入供应商纸质 SDS，或点击上方按钮运行示例编译）")
                } else {
                    for (e in list) {
                        appendLine("• ${e.chemicalName} [CAS: ${e.cas ?: "未知"}]")
                        appendLine("  第10部分禁配: ${e.section10Incompatibles.joinToString("、").ifBlank { "无显式关键词" }}")
                        appendLine("  SHA-256: ${e.sha256Hash.take(20)}...")
                    }
                }
            }
        }
    }

    private fun setBusy(busy: Boolean, msg: String?) {
        binding.btnCaptureSds.isEnabled = !busy
        binding.btnPickSdsImage.isEnabled = !busy
        binding.btnCompileSampleSds.isEnabled = !busy
        if (msg != null) binding.tvSdsStatus.text = msg
    }
}
