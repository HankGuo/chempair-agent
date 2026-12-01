package com.chempair.agent.report

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import com.chempair.agent.domain.AgentDecision
import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.EvidenceRecord
import com.chempair.agent.domain.Severity
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Generates an offline, court/EHS-auditable PDF safety compliance report & seal
 * using Android's native `PdfDocument` canvas (works completely offline on Android 9+).
 * Embeds device attestation, container CAS mathematical checksum status, GB 15603-2022
 * findings, optional thumbnails, and the verified SHA-256 chain.
 */
object CompliancePdfExporter {

    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 36f

    fun export(
        context: Context,
        siteLabel: String,
        modelId: String,
        decisions: List<AgentDecision>,
        chain: List<EvidenceRecord>,
        lastBitmap: Bitmap? = null,
    ): File {
        require(decisions.isNotEmpty()) { "Cannot export PDF without at least one inspection decision" }
        val chainValid = EvidenceChain.verify(chain)
        val latest = decisions.last()
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val fileSdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

        val reportsDir = File(context.filesDir, "reports").apply { mkdirs() }
        val outFile = File(reportsDir, "chempair_seal_${fileSdf.format(Date())}.pdf")

        val pdf = PdfDocument()
        try {
            var pageNum = 1
            var page = pdf.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNum).create())
            var canvas = page.canvas
            var y = MARGIN

            fun ensureSpace(needed: Float) {
                if (y + needed > PAGE_H - MARGIN) {
                    pdf.finishPage(page)
                    pageNum++
                    page = pdf.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNum).create())
                    canvas = page.canvas
                    y = MARGIN
                }
            }

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F172A")
                textSize = 18f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val h2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1E293B")
                textSize = 12.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#334155")
                textSize = 9.8f
            }
            val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#475569")
                textSize = 8f
                typeface = Typeface.MONOSPACE
            }

            // Header Banner
            canvas.drawText("ChemPair Agent · 相容哨兵 现场离线安全核验报告", MARGIN, y + 18f, titlePaint)
            y += 28f
            canvas.drawText(
                "依据标准: GB 15603-2022《危险化学品仓库储存通则》 · 2026《危险化学品安全法》 · PubChem GHS Rev.11",
                MARGIN,
                y + 10f,
                bodyPaint,
            )
            y += 20f

            // Verdict Banner
            val sealable = latest.phase == AgentPhase.PASS_SEALABLE || latest.phase == AgentPhase.SEALED
            val bannerBg = Paint().apply {
                color = Color.parseColor(if (sealable) "#DCFCE7" else "#FEE2E2")
            }
            val bannerBorder = Paint().apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = Color.parseColor(if (sealable) "#16A34A" else "#DC2626")
            }
            val verdictRect = RectF(MARGIN, y, PAGE_W - MARGIN, y + 48f)
            canvas.drawRoundRect(verdictRect, 6f, 6f, bannerBg)
            canvas.drawRoundRect(verdictRect, 6f, 6f, bannerBorder)
            val verdictPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor(if (sealable) "#14532D" else "#7F1D1D")
                textSize = 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val verdictTitle = if (sealable) {
                "核验结论: PASS / 可签发离线相容封条 (无禁忌冲突)"
            } else {
                "核验结论: BLOCKED / 检出未闭环隐患，禁止封条 (${latest.findings.size} 项)"
            }
            canvas.drawText(verdictTitle, MARGIN + 12f, y + 20f, verdictPaint)
            canvas.drawText(
                "现场区域: $siteLabel  |  端侧引擎: $modelId  |  设备: ${Build.MODEL}  |  哈希链校验: ${if (chainValid) "VALID" else "BROKEN"}",
                MARGIN + 12f,
                y + 38f,
                bodyPaint,
            )
            y += 62f

            // Thumbnail (if present)
            if (lastBitmap != null && lastBitmap.width > 0 && lastBitmap.height > 0) {
                val targetW = 190f
                val targetH = targetW * lastBitmap.height.toFloat() / lastBitmap.width.toFloat()
                val clampedH = targetH.coerceAtMost(135f)
                val finalW = clampedH * lastBitmap.width.toFloat() / lastBitmap.height.toFloat()
                ensureSpace(clampedH + 22f)
                val dest = RectF(MARGIN, y, MARGIN + finalW, y + clampedH)
                canvas.drawBitmap(lastBitmap, null, dest, null)
                canvas.drawText("复核现场留痕缩略图 (${lastBitmap.width}x${lastBitmap.height})", MARGIN + finalW + 12f, y + 16f, bodyPaint)
                canvas.drawText("生成时间: ${sdf.format(Date())}", MARGIN + finalW + 12f, y + 32f, bodyPaint)
                canvas.drawText("端侧推理耗时: ${latest.inferenceMillis} ms (纯离线零联网)", MARGIN + finalW + 12f, y + 48f, bodyPaint)
                y += clampedH + 16f
            }

            // Section 1: Container Inventory
            ensureSpace(36f)
            canvas.drawText("一、识别容器与 CAS 数学校验状态 (${latest.observations.size} 个)", MARGIN, y + 12f, h2Paint)
            y += 20f
            for (obs in latest.observations) {
                val casBadge = when (obs.casCheckPassed) {
                    true -> "CAS校验通过(${obs.rawCasCandidate})"
                    false -> "CAS校验失败(${obs.rawCasCandidate})"
                    null -> if (obs.resolvedChemicals.isNotEmpty()) {
                        "别名匹配(${obs.resolvedChemicals.joinToString { it.cas }})"
                    } else {
                        "未读取CAS"
                    }
                }
                val resolvedNames = obs.resolvedChemicals.joinToString(" + ") { "${it.nameZh}[${it.primaryGroup}]" }
                    .ifBlank { "未命中已知条目" }
                val line = "#${obs.index} ${obs.labelText} | $casBadge | 归类: $resolvedNames"
                y = drawWrappedText(canvas, line, MARGIN, y, PAGE_W - 2 * MARGIN, bodyPaint, ::ensureSpace)
                y += 4f
            }
            y += 8f

            // Section 2: Findings
            ensureSpace(36f)
            canvas.drawText("二、GB 15603-2022 / SDS 第10部分 相容性判定结果", MARGIN, y + 12f, h2Paint)
            y += 20f
            if (latest.findings.isEmpty()) {
                y = drawWrappedText(canvas, "未发现混放禁忌、危废桶超限或标贴缺失问题。", MARGIN, y, PAGE_W - 2 * MARGIN, bodyPaint, ::ensureSpace)
            } else {
                for (f in latest.findings) {
                    val severityPaint = Paint(bodyPaint).apply {
                        color = when (f.severity) {
                            Severity.FATAL -> Color.parseColor("#991B1B")
                            Severity.DANGER -> Color.parseColor("#C2410C")
                            Severity.WARNING -> Color.parseColor("#A16207")
                            Severity.SAFE -> Color.parseColor("#166534")
                        }
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    }
                    y = drawWrappedText(
                        canvas,
                        "[${f.severity.labelZh} | ${f.action}] ${f.title}",
                        MARGIN,
                        y,
                        PAGE_W - 2 * MARGIN,
                        severityPaint,
                        ::ensureSpace,
                    )
                    y = drawWrappedText(
                        canvas,
                        "反应与依据: ${f.reactionOrHazard} (${f.regulation})",
                        MARGIN + 10f,
                        y,
                        PAGE_W - 2 * MARGIN - 10f,
                        bodyPaint,
                        ::ensureSpace,
                    )
                    if (f.emergencyGuide.isNotBlank()) {
                        y = drawWrappedText(
                            canvas,
                            "应急处置: ${f.emergencyGuide}",
                            MARGIN + 10f,
                            y,
                            PAGE_W - 2 * MARGIN - 10f,
                            bodyPaint,
                            ::ensureSpace,
                        )
                    }
                    y += 4f
                }
            }
            y += 8f

            // Section 3: Cryptographic Evidence Chain
            ensureSpace(40f)
            canvas.drawText("三、防篡改 SHA-256 闭环证据链 (${chain.size} 步, 完整性=$chainValid)", MARGIN, y + 12f, h2Paint)
            y += 20f
            for (rec in chain) {
                val ts = sdf.format(Date(rec.timestampEpochMs))
                val line = "Step#${rec.stepIndex} [$ts] ${rec.phase} | ${rec.actionNote}"
                y = drawWrappedText(canvas, line, MARGIN, y, PAGE_W - 2 * MARGIN, bodyPaint, ::ensureSpace)
                val hashLine = "  hash=${rec.entryHash.take(24)}.. prev=${rec.prevHash.take(16)}.. img=${rec.imageSha256?.take(16) ?: "none"}"
                y = drawWrappedText(canvas, hashLine, MARGIN, y, PAGE_W - 2 * MARGIN, monoPaint, ::ensureSpace)
                y += 3f
            }

            pdf.finishPage(page)
            FileOutputStream(outFile).use { fos ->
                pdf.writeTo(fos)
                fos.flush()
            }
        } finally {
            pdf.close()
        }
        return outFile
    }

    private inline fun drawWrappedText(
        canvas: Canvas,
        text: String,
        x: Float,
        startY: Float,
        maxWidth: Float,
        paint: Paint,
        ensureSpace: (Float) -> Unit,
    ): Float {
        var y = startY
        val lineHeight = paint.textSize * 1.38f
        var start = 0
        while (start < text.length) {
            val count = paint.breakText(text, start, text.length, true, maxWidth, null)
            val safeCount = if (count <= 0) 1 else count
            ensureSpace(lineHeight)
            canvas.drawText(text, start, start + safeCount, x, y + paint.textSize, paint)
            y += lineHeight
            start += safeCount
        }
        if (text.isEmpty()) y += lineHeight
        return y
    }
}
