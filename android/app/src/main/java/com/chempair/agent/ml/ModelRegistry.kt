package com.chempair.agent.ml

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class ModelRole {
    SCENE_INSPECTOR_VLM,
    SDS_DOCUMENT_OCR,
}

data class ChemPairModelSpec(
    val id: String,
    val role: ModelRole,
    val displayName: String,
    val descriptionZh: String,
    val minicpmvVersion: Int,
    val recommendedNCtx: Int,
    val ggufFileName: String,
    val mmprojFileName: String,
    val layoutFileName: String? = null,
    val msRepo: String,
    val hfRepo: String,
    val ggufRemotePath: String = ggufFileName,
    val mmprojRemotePath: String = mmprojFileName,
    val layoutRemotePath: String? = layoutFileName,
    val ggufMd5: String? = null,
    val mmprojMd5: String? = null,
    val layoutMd5: String? = null,
    val approxSizeMb: Int,
) {
    val requiredFiles: List<ModelArtifactFile>
        get() = buildList {
            add(ModelArtifactFile(ggufFileName, ggufRemotePath, ggufMd5))
            add(ModelArtifactFile(mmprojFileName, mmprojRemotePath, mmprojMd5))
            if (layoutFileName != null && layoutRemotePath != null) {
                add(ModelArtifactFile(layoutFileName, layoutRemotePath, layoutMd5))
            }
        }

    fun msDownloadUrl(remotePath: String): String =
        if (msRepo.contains("MiniCPM-V-Apps-gguf")) {
            "https://modelscope.cn/api/v1/models/$msRepo/repo?Revision=master&FilePath=$remotePath"
        } else {
            "https://modelscope.cn/models/$msRepo/resolve/master/$remotePath"
        }

    fun hfDownloadUrl(remotePath: String): String =
        "https://huggingface.co/$hfRepo/resolve/main/$remotePath"
}

data class ModelArtifactFile(
    val localName: String,
    val remotePath: String,
    val expectedMd5: String?,
)

data class ResolvedModelPaths(
    val spec: ChemPairModelSpec,
    val ggufFile: File,
    val mmprojFile: File,
    val layoutFile: File?,
    val ready: Boolean,
)

/**
 * Registry & ModelScope/HuggingFace racing downloader for on-device MiniCPM weights.
 * Supports unrooted P30 Pro `adb push` into `/sdcard/Android/data/com.chempair.agent/files/models/<id>/`
 * as well as internal `filesDir/models/<id>/`.
 */
object ModelRegistry {

    val SCENE_V47_1B = ChemPairModelSpec(
        id = "minicpm-v-4_7-1b",
        role = ModelRole.SCENE_INSPECTOR_VLM,
        displayName = "MiniCPM-V 4.7 1B (Q4_K_M)",
        descriptionZh = "主力现场视觉巡检模型：1B 轻量级多模态 (~1.6 GB)，专为华为 P30 Pro 6-8GB 内存及 Kirin 980 纯端侧推理优化",
        minicpmvVersion = 471,
        recommendedNCtx = 2048,
        ggufFileName = "MiniCPM-V-4_7-1B-Q4_K_M.gguf",
        mmprojFileName = "mmproj-model-f16.gguf",
        msRepo = "OpenBMB/MiniCPM-V-4.7-1B-gguf",
        hfRepo = "openbmb/MiniCPM-V-4.7-1B-gguf",
        approxSizeMb = 1650,
    )

    val OCR_1_0 = ChemPairModelSpec(
        id = "minicpm-ocr-1.0",
        role = ModelRole.SDS_DOCUMENT_OCR,
        displayName = "MiniCPM-OCR 1.0 (PP-DocLayout + Q4_K_M)",
        descriptionZh = "SDS 安全技术说明书离线编译器 (~1.5 GB)：含 PP-DocLayoutV3 版面分析与表格抽取，解析供应商第10部分禁忌物质",
        minicpmvVersion = 471,
        recommendedNCtx = 4096,
        ggufFileName = "MiniCPM-OCR-1_0-Q4_K_M.gguf",
        mmprojFileName = "MiniCPM-OCR-1_0-mmproj-F16-4x.gguf",
        layoutFileName = "PPDocLayoutV3_fix4.onnx",
        msRepo = "zerg13/MiniCPM-V-Apps-gguf",
        hfRepo = "tc-mb/MiniCPM-V-Apps-gguf",
        ggufRemotePath = "MiniCPM-OCR-1.0/MiniCPM-OCR-1_0-Q4_K_M.gguf",
        mmprojRemotePath = "MiniCPM-OCR-1.0/MiniCPM-OCR-1_0-mmproj-F16-4x.gguf",
        layoutRemotePath = "MiniCPM-OCR-1.0/PPDocLayoutV3_fix4.onnx",
        ggufMd5 = "4f8f6f58429dc9a584c70c490a120dfd",
        mmprojMd5 = "5dc7d0b598700f10581bbbcc0e420056",
        layoutMd5 = "d1a03f12240c5ae0cad14155e6c2c41b",
        approxSizeMb = 1570,
    )

    val ALL_MODELS = listOf(SCENE_V47_1B, OCR_1_0)

    fun candidateModelDirs(context: Context, specId: String): List<File> = buildList {
        context.getExternalFilesDir("models")?.let { add(File(it, specId)) }
        add(File(context.filesDir, "models/$specId"))
    }

    fun preferredWritableDir(context: Context, specId: String): File {
        val dir = context.getExternalFilesDir("models")?.let { File(it, specId) }
            ?: File(context.filesDir, "models/$specId")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun resolve(context: Context, spec: ChemPairModelSpec): ResolvedModelPaths {
        val dirs = candidateModelDirs(context, spec.id)
        for (dir in dirs) {
            val gguf = File(dir, spec.ggufFileName)
            val mmproj = File(dir, spec.mmprojFileName)
            val layout = spec.layoutFileName?.let { File(dir, it) }
            val ready = gguf.isFile && gguf.length() > 1024 &&
                mmproj.isFile && mmproj.length() > 1024 &&
                (layout == null || (layout.isFile && layout.length() > 1024))
            if (ready) {
                return ResolvedModelPaths(spec, gguf, mmproj, layout, ready = true)
            }
        }
        val fallbackDir = preferredWritableDir(context, spec.id)
        return ResolvedModelPaths(
            spec = spec,
            ggufFile = File(fallbackDir, spec.ggufFileName),
            mmprojFile = File(fallbackDir, spec.mmprojFileName),
            layoutFile = spec.layoutFileName?.let { File(fallbackDir, it) },
            ready = false,
        )
    }

    suspend fun downloadModel(
        context: Context,
        spec: ChemPairModelSpec,
        onProgress: (String) -> Unit,
    ): ResolvedModelPaths = withContext(Dispatchers.IO) {
        val targetDir = preferredWritableDir(context, spec.id)
        for (artifact in spec.requiredFiles) {
            val targetFile = File(targetDir, artifact.localName)
            if (targetFile.isFile && targetFile.length() > 1024) {
                onProgress("已存在: ${artifact.localName} (${targetFile.length() / (1024 * 1024)} MB)")
                continue
            }
            val msUrl = spec.msDownloadUrl(artifact.remotePath)
            val hfUrl = spec.hfDownloadUrl(artifact.remotePath)
            val winnerUrl = raceHeadUrls(msUrl, hfUrl)
            downloadWithResume(winnerUrl, targetFile, artifact.expectedMd5, onProgress)
        }
        resolve(context, spec)
    }

    private suspend fun raceHeadUrls(primaryUrl: String, secondaryUrl: String): String =
        withContext(Dispatchers.IO) {
            val winner = CompletableDeferred<String>()
            val scope = CoroutineScope(Dispatchers.IO)
            val urls = listOf(primaryUrl, secondaryUrl)
            val remaining = java.util.concurrent.atomic.AtomicInteger(urls.size)
            for (u in urls) {
                scope.launch {
                    val ok = runCatching {
                        val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            setRequestProperty("Range", "bytes=0-0")
                            connectTimeout = 10_000
                            readTimeout = 10_000
                            instanceFollowRedirects = true
                        }
                        try {
                            conn.connect()
                            val code = conn.responseCode
                            code in 200..399
                        } finally {
                            conn.disconnect()
                        }
                    }.getOrDefault(false)
                    if (ok) winner.complete(u)
                    if (remaining.decrementAndGet() == 0 && !winner.isCompleted) {
                        winner.complete(primaryUrl)
                    }
                }
            }
            winner.await()
        }

    private fun downloadWithResume(
        urlStr: String,
        targetFile: File,
        expectedMd5: String?,
        onProgress: (String) -> Unit,
    ) {
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        val existingBytes = if (tmpFile.exists()) tmpFile.length() else 0L
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            if (existingBytes > 0) setRequestProperty("Range", "bytes=$existingBytes-")
        }
        try {
            val code = conn.responseCode
            val resumeOk = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code 下载失败: $urlStr")
            }
            val startOffset = if (resumeOk) existingBytes else 0L
            val contentLen = conn.contentLengthLong
            val total = if (contentLen > 0) startOffset + contentLen else -1L
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile, resumeOk).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var readTotal = startOffset
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        readTotal += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 450) {
                            lastReport = now
                            val mb = readTotal / (1024 * 1024)
                            val msg = if (total > 0) {
                                val totalMb = total / (1024 * 1024)
                                "${targetFile.name}: ${readTotal * 100 / total}% ($mb/$totalMb MB)"
                            } else {
                                "${targetFile.name}: 已下载 $mb MB"
                            }
                            onProgress(msg)
                        }
                    }
                    output.flush()
                }
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            if (!expectedMd5.isNullOrBlank()) {
                onProgress("校验 MD5: ${targetFile.name}...")
                val md5 = computeMd5(targetFile)
                if (!md5.equals(expectedMd5, ignoreCase = true)) {
                    targetFile.delete()
                    throw IllegalStateException("${targetFile.name} MD5 校验失败 ($md5 != $expectedMd5)")
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun computeMd5(file: File): String {
        val md = MessageDigest.getInstance("MD5")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
