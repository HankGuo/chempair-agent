package com.chempair.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.chempair.agent.R
import com.chempair.agent.camera.ImageQualityGate
import com.chempair.agent.camera.MacroCaptureHelper
import com.chempair.agent.camera.NativeCameraCaptureContract
import com.chempair.agent.databinding.ActivityInspectionBinding
import com.chempair.agent.domain.AgentDecision
import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.ImageQualityReport
import com.chempair.agent.ml.AgentInferenceService
import com.chempair.agent.report.ComplianceCsvExporter
import com.chempair.agent.report.CompliancePdfExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Field hazardous-chemical compatibility & closed-loop remediation inspector.
 * Supports:
 * - CameraX handheld preview + torch toggle (low-light cabinets/basements)
 * - System native camera intent for close-up / optical macro recapture
 * - Gallery image evaluation & offline deterministic redline scenario walkthrough
 * - SHA-256 hash-chain logging + offline PDF seal generation
 */
class InspectionActivity : AppCompatActivity() {

    private lateinit var binding: ActivityInspectionBinding
    private lateinit var service: AgentInferenceService

    private var imageCapture: ImageCapture? = null
    private var boundCamera: Camera? = null
    private var torchEnabled = false
    private var pendingMacroFile: File? = null

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCameraPreview()
        else binding.tvLiveProgress.text = "未授予相机权限：仍可通过【原生相机近距/特写】、【导入实拍图】或【内置红线用例】工作。"
    }

    private val nativeMacroLauncher = registerForActivityResult(NativeCameraCaptureContract()) { ok ->
        val file = pendingMacroFile
        if (!ok || file == null || !file.exists() || file.length() == 0L) {
            binding.tvLiveProgress.text = "已取消原生近距拍摄。"
            return@registerForActivityResult
        }
        val bmp = ImageQualityGate.decodeBoundedBitmap(file, maxDim = 1600)
        if (bmp == null) {
            binding.tvLiveProgress.text = "解码近距照片失败，请重试。"
            return@registerForActivityResult
        }
        analyzeCapturedBitmap(bmp, "系统原生相机近距特写")
    }

    private val pickGalleryLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
            if (bmp == null) {
                Toast.makeText(this@InspectionActivity, "无法读取所选图片", Toast.LENGTH_SHORT).show()
                return@launch
            }
            analyzeCapturedBitmap(bmp, "本地实拍导入")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityInspectionBinding.inflate(layoutInflater)
        setContentView(binding.root)

        service = AgentInferenceService(applicationContext)
        service.startFreshSession("现场危化品存贮区")

        binding.btnBack.setOnClickListener { finish() }
        binding.btnResetSession.setOnClickListener {
            service.startFreshSession("新建现场巡检")
            binding.ivCapturedPreview.visibility = View.GONE
            binding.tvVerdictBadge.text = "状态: 新会话就绪"
            binding.tvToolPrompt.text = "请对准试剂架、危化品防爆柜或危废收集桶拍摄第一帧画面。"
            binding.tvContainersSection.text = "容器识别与 CAS 校验："
            binding.tvFindingsSection.text = "相容性冲突与法规依据："
            binding.tvEvidenceStatus.text = "SHA-256 链已初始化 (1 步)"
        }
        binding.btnToggleTorch.setOnClickListener {
            torchEnabled = !torchEnabled
            boundCamera?.cameraControl?.enableTorch(torchEnabled)
            binding.btnToggleTorch.text = if (torchEnabled) "关灯" else "补光灯"
        }
        binding.btnCaptureCamera.setOnClickListener { captureFromCameraX() }
        binding.btnNativeMacro.setOnClickListener { launchNativeMacro() }
        binding.btnPickGallery.setOnClickListener { pickGalleryLauncher.launch("image/*") }
        binding.btnRunOfflinePreset.setOnClickListener { showPresetSelectorDialog() }
        binding.btnGeneratePdf.setOnClickListener { exportOfflinePdf() }
        binding.btnExportCsv.setOnClickListener { exportOfflineCsvLedger() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCameraPreview()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCameraPreview() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            runCatching {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(binding.cameraPreview.surfaceProvider)
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .build()
                provider.unbindAll()
                val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                    CameraSelector.DEFAULT_BACK_CAMERA
                } else {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                }
                boundCamera = provider.bindToLifecycle(this, selector, preview, capture)
                imageCapture = capture
            }.onFailure {
                binding.tvLiveProgress.text = "CameraX 不可用 (${it.message})，可使用【导入实拍图】或【内置红线用例】。"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun captureFromCameraX() {
        val capture = imageCapture
        if (capture == null) {
            launchNativeMacro()
            return
        }
        binding.tvLiveProgress.text = "正在捕获高精度帧..."
        capture.takePicture(
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bmp = try {
                        val raw = image.toBitmap()
                        val deg = image.imageInfo.rotationDegrees
                        if (deg != 0) {
                            val m = Matrix().apply { postRotate(deg.toFloat()) }
                            val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                            if (rotated !== raw) raw.recycle()
                            rotated
                        } else {
                            raw
                        }
                    } finally {
                        image.close()
                    }
                    analyzeCapturedBitmap(bmp, "CameraX 现场实拍")
                }

                override fun onError(exception: ImageCaptureException) {
                    binding.tvLiveProgress.text = "CameraX 拍照失败 (${exception.message})，改用系统原生相机..."
                    launchNativeMacro()
                }
            },
        )
    }

    private fun launchNativeMacro() {
        val (file, uri) = MacroCaptureHelper.createCaptureOutput(this, "native_macro")
        pendingMacroFile = file
        runCatching {
            nativeMacroLauncher.launch(uri)
        }.onFailure {
            Toast.makeText(this, "未找到系统相机，请使用【导入实拍图】", Toast.LENGTH_SHORT).show()
        }
    }

    private fun analyzeCapturedBitmap(bitmap: Bitmap, sourceTag: String) {
        binding.ivCapturedPreview.setImageBitmap(bitmap)
        binding.ivCapturedPreview.visibility = View.VISIBLE
        setControlsEnabled(false)

        lifecycleScope.launch {
            val decision = runCatching {
                service.inspectBitmapWithRealVlm(bitmap, sourceTag, sliceCap = 2) { status ->
                    runOnUiThread { binding.tvLiveProgress.text = status }
                }
            }.getOrElse { err ->
                binding.tvLiveProgress.text = "端侧分析异常: ${err.message}"
                setControlsEnabled(true)
                return@launch
            }
            renderDecision(decision)
            setControlsEnabled(true)
        }
    }

    private fun showPresetSelectorDialog() {
        val presets = AgentInferenceService.OFFLINE_BENCHMARK_PRESETS
        val titles = presets.map { "${it.titleZh}\n  ${it.subtitleZh}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择标准危化品红线基准场景")
            .setItems(titles) { _, which ->
                val p = presets[which]
                lifecycleScope.launch {
                    val decision = withContext(Dispatchers.IO) {
                        val sharp = p.qualityOverride ?: ImageQualityReport(
                            width = 1280,
                            height = 960,
                            blurVariance = 138.0,
                            overexposedFraction = 0.01,
                            meanLuma = 128.0,
                        )
                        service.inspectVerifiedExtraction(
                            rawJsonOutput = p.simulatedVlmJson,
                            quality = sharp,
                            note = p.titleZh,
                            inferenceMillis = 12L,
                            mergeWithPendingOverview = false,
                        )
                    }
                    binding.ivCapturedPreview.visibility = View.GONE
                    renderDecision(decision)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renderDecision(decision: AgentDecision) {
        val badgeColor = when (decision.phase) {
            AgentPhase.PASS_SEALABLE, AgentPhase.SEALED -> getColor(R.color.severity_safe)
            AgentPhase.NEEDS_MACRO_RECAPTURE -> getColor(R.color.severity_warning)
            AgentPhase.REMEDIATION_REQUIRED -> getColor(R.color.severity_fatal)
            else -> getColor(R.color.text_primary)
        }
        binding.tvVerdictBadge.setTextColor(badgeColor)
        binding.cardVerdict.strokeColor = badgeColor
        binding.tvVerdictBadge.text = "决策状态: ${decision.phase.name} | 推荐工具: ${decision.tool.name}"
        binding.tvToolPrompt.text = decision.toolPromptZh

        val q = decision.qualityReport
        binding.tvQualityMetrics.text = if (q != null) {
            "清晰度方差=${"%.1f".format(q.blurVariance)} (>=42通过) | 过曝=${"%.1f".format(q.overexposedFraction * 100)}% | 亮度=${"%.1f".format(q.meanLuma)} | 推理=${decision.inferenceMillis}ms"
        } else {
            ""
        }

        binding.tvContainersSection.text = buildString {
            appendLine("容器识别与 CAS 数学校验 (${decision.observations.size} 个):")
            for (obs in decision.observations) {
                val casTag = when (obs.casCheckPassed) {
                    true -> "CAS校验✔(${obs.rawCasCandidate})"
                    false -> "CAS校验✘(${obs.rawCasCandidate})"
                    null -> "无CAS/别名解析"
                }
                val resolved = obs.resolvedChemicals.joinToString("+") { "${it.nameZh}[${it.primaryGroup}]" }
                    .ifBlank { "待补拍/未解析" }
                appendLine("  #${obs.index} ${obs.labelText} -> $casTag -> $resolved")
            }
        }

        binding.tvFindingsSection.text = buildString {
            if (decision.findings.isEmpty()) {
                append("相容性判定：当前区域未发现禁忌混放或超限红线。")
            } else {
                appendLine("检出违规/冲突 (${decision.findings.size} 项):")
                for (f in decision.findings) {
                    appendLine("  [${f.severity.labelZh} | ${f.action}] ${f.title}")
                    appendLine("    风险: ${f.reactionOrHazard}")
                    appendLine("    依据: ${f.regulation}")
                    if (f.emergencyGuide.isNotBlank()) {
                        appendLine("    应急: ${f.emergencyGuide}")
                    }
                }
            }
        }

        val valid = EvidenceChain.verify(service.evidenceChain)
        binding.tvEvidenceStatus.text = "SHA-256 闭环证据链: ${service.evidenceChain.size} 步 | 完整性校验=${if (valid) "VALID" else "BROKEN"}"
        binding.tvLiveProgress.text = "研判完成 (${decision.phase.name})。"
    }

    private fun exportOfflinePdf() {
        if (service.decisionHistory.isEmpty()) {
            Toast.makeText(this, "请先至少完成一帧巡检或运行内置基准场景", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val pdfFile = withContext(Dispatchers.IO) {
                CompliancePdfExporter.export(
                    context = applicationContext,
                    siteLabel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} 现场巡检区",
                    modelId = service.bridge.currentModelId() ?: "MiniCPM-V-4.7-1B / ChemPair-RuleGraph",
                    decisions = service.decisionHistory,
                    chain = service.evidenceChain,
                    lastBitmap = service.lastBitmap,
                )
            }
            binding.tvLiveProgress.text = "PDF 已签发: ${pdfFile.absolutePath}"
            val uri = MacroCaptureHelper.uriForFile(this@InspectionActivity, pdfFile)
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/pdf")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(viewIntent) }
                .onFailure {
                    Toast.makeText(this@InspectionActivity, "PDF 已保存至 ${pdfFile.name}", Toast.LENGTH_LONG).show()
                }
        }
    }

    private fun exportOfflineCsvLedger() {
        if (service.decisionHistory.isEmpty()) {
            Toast.makeText(this, "请先至少完成一帧巡检或运行内置基准场景", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val csvFile = withContext(Dispatchers.IO) {
                ComplianceCsvExporter.export(
                    context = applicationContext,
                    siteLabel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} 现场巡检区",
                    modelId = service.bridge.currentModelId() ?: "MiniCPM-V-4.7-1B / ChemPair-RuleGraph",
                    decisions = service.decisionHistory,
                    chain = service.evidenceChain,
                )
            }
            binding.tvLiveProgress.text = "EHS 台账 CSV 已导出: ${csvFile.absolutePath}"
            val uri = MacroCaptureHelper.uriForFile(this@InspectionActivity, csvFile)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(Intent.createChooser(shareIntent, "导出 EHS 危化巡检台账 CSV")) }
                .onFailure {
                    Toast.makeText(this@InspectionActivity, "CSV 已保存至 ${csvFile.name}", Toast.LENGTH_LONG).show()
                }
        }
    }

    private fun setControlsEnabled(enabled: Boolean) {
        binding.btnCaptureCamera.isEnabled = enabled
        binding.btnNativeMacro.isEnabled = enabled
        binding.btnPickGallery.isEnabled = enabled
        binding.btnRunOfflinePreset.isEnabled = enabled
    }
}
