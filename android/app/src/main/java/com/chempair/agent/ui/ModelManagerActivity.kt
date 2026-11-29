package com.chempair.agent.ui

import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chempair.agent.databinding.ActivityModelManagerBinding
import com.chempair.agent.ml.ChemPairModelSpec
import com.chempair.agent.ml.CpuFeatures
import com.chempair.agent.ml.ModelRegistry
import com.chempair.agent.ml.NativeLlamaBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Manages offline MiniCPM-V 4.7 1B and MiniCPM-OCR 1.0 GGUF artifacts
 * and displays ARM64 Kirin 980 native acceleration diagnostics.
 */
class ModelManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityModelManagerBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModelManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBackModels.setOnClickListener { finish() }
        binding.btnDownloadV47.setOnClickListener { startDownload(ModelRegistry.SCENE_V47_1B) }
        binding.btnDownloadOcr.setOnClickListener { startDownload(ModelRegistry.OCR_1_0) }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        lifecycleScope.launch {
            val bridge = NativeLlamaBridge.getInstance(applicationContext)
            val sysInfo = runCatching { bridge.ensureInitialized() }.getOrElse { it.message ?: "init error" }
            val rss = runCatching { bridge.getRssMb() }.getOrDefault(-1L)

            val (v47Text, ocrText, dirPath) = withContext(Dispatchers.IO) {
                val v47 = ModelRegistry.resolve(applicationContext, ModelRegistry.SCENE_V47_1B)
                val ocr = ModelRegistry.resolve(applicationContext, ModelRegistry.OCR_1_0)
                val vStr = if (v47.ready) {
                    "已就绪: ${v47.ggufFile.name} (${v47.ggufFile.length() / (1024 * 1024)} MB) + mmproj (${v47.mmprojFile.length() / (1024 * 1024)} MB)"
                } else {
                    "未就绪。目录: ${v47.ggufFile.parent}"
                }
                val oStr = if (ocr.ready) {
                    "已就绪: ${ocr.ggufFile.name} + mmproj + PPDocLayoutV3"
                } else {
                    "未就绪。目录: ${ocr.ggufFile.parent}"
                }
                Triple(vStr, oStr, v47.ggufFile.parentFile?.parent ?: "")
            }

            binding.tvHardwareInfo.text = buildString {
                appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} | ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
                appendLine(CpuFeatures.summary())
                appendLine("当前进程 RSS: $rss MB")
                appendLine("ADB 免Root推送根目录: $dirPath")
                append("Native Info: $sysInfo")
            }
            binding.tvV47Status.text = v47Text
            binding.tvOcrStatus.text = ocrText
        }
    }

    private fun startDownload(spec: ChemPairModelSpec) {
        binding.btnDownloadV47.isEnabled = false
        binding.btnDownloadOcr.isEnabled = false
        binding.tvDownloadProgress.text = "正在并行测速 ModelScope 与 HuggingFace 节点: ${spec.displayName}..."

        lifecycleScope.launch {
            runCatching {
                ModelRegistry.downloadModel(applicationContext, spec) { msg ->
                    runOnUiThread { binding.tvDownloadProgress.text = msg }
                }
            }.onSuccess {
                binding.tvDownloadProgress.text = "完成: ${spec.displayName} 已就绪，可断开所有网络离线运行！"
                refreshStatus()
            }.onFailure { err ->
                binding.tvDownloadProgress.text = "下载失败: ${err.message}（若在室内无网，可在电脑端执行 scripts/push_models_to_phone.sh）"
            }
            binding.btnDownloadV47.isEnabled = true
            binding.btnDownloadOcr.isEnabled = true
        }
    }
}
