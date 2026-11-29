package com.chempair.agent.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.chempair.agent.domain.ImageQualityReport
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.max

/**
 * Deterministic CPU image signal-quality gate before trusting 1B VLM text extraction.
 * Measures discrete Laplacian edge variance (focus sharpness), specular reflection
 * overexposure fraction (glossy HDPE/glass glare), and dark underexposure.
 */
object ImageQualityGate {

    private const val ANALYSIS_MAX_DIM = 384

    fun analyzeBitmap(bitmap: Bitmap): ImageQualityReport {
        val origW = bitmap.width
        val origH = bitmap.height
        val longSide = max(origW, origH)
        val scaled = if (longSide > ANALYSIS_MAX_DIM) {
            val ratio = ANALYSIS_MAX_DIM.toFloat() / longSide
            Bitmap.createScaledBitmap(
                bitmap,
                max(3, (origW * ratio).toInt()),
                max(3, (origH * ratio).toInt()),
                true,
            )
        } else {
            bitmap
        }

        return try {
            val w = scaled.width
            val h = scaled.height
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            analyzeArgb(pixels, w, h, reportedWidth = origW, reportedHeight = origH)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    /** Pure pixel array implementation so JVM unit tests run without Android framework mocks. */
    fun analyzeArgb(
        argb: IntArray,
        width: Int,
        height: Int,
        reportedWidth: Int = width,
        reportedHeight: Int = height,
    ): ImageQualityReport {
        require(width >= 3 && height >= 3) { "Image too small for Laplacian analysis: ${width}x${height}" }
        require(argb.size >= width * height) { "Pixel buffer size mismatch" }

        val n = width * height
        val luma = DoubleArray(n)
        var lumaSum = 0.0
        var overexposed = 0

        for (i in 0 until n) {
            val c = argb[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val y = 0.299 * r + 0.587 * g + 0.114 * b
            luma[i] = y
            lumaSum += y
            if (y >= 248.0) overexposed++
        }

        // Standard 3x3 4-neighbor Laplacian kernel [0, 1, 0; 1, -4, 1; 0, 1, 0]
        var lapSum = 0.0
        var lapSqSum = 0.0
        var lapCount = 0
        for (row in 1 until height - 1) {
            val rowOffset = row * width
            for (col in 1 until width - 1) {
                val idx = rowOffset + col
                val lap = luma[idx - width] + luma[idx + width] + luma[idx - 1] + luma[idx + 1] - 4.0 * luma[idx]
                lapSum += lap
                lapSqSum += lap * lap
                lapCount++
            }
        }
        val meanLap = if (lapCount > 0) lapSum / lapCount else 0.0
        val lapVar = if (lapCount > 0) max(0.0, (lapSqSum / lapCount) - meanLap * meanLap) else 0.0

        return ImageQualityReport(
            width = reportedWidth,
            height = reportedHeight,
            blurVariance = lapVar,
            overexposedFraction = overexposed.toDouble() / n,
            meanLuma = lumaSum / n,
        )
    }

    /**
     * Prepare a compact JPEG (<= maxSide px on long edge) for 1B CPU VLM prefill
     * while returning original quality metrics and raw SHA-256 hash.
     */
    fun prepareVlmImageBytes(bitmap: Bitmap, maxSide: Int = 960, jpegQuality: Int = 90): ByteArray {
        val longSide = max(bitmap.width, bitmap.height)
        val target = if (longSide > maxSide) {
            val scale = maxSide.toFloat() / longSide
            Bitmap.createScaledBitmap(
                bitmap,
                max(1, (bitmap.width * scale).toInt()),
                max(1, (bitmap.height * scale).toInt()),
                true,
            )
        } else {
            bitmap
        }
        return try {
            ByteArrayOutputStream().use { out ->
                target.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                out.toByteArray()
            }
        } finally {
            if (target !== bitmap) target.recycle()
        }
    }

    fun decodeBoundedBitmap(imageFile: File, maxDim: Int = 1600): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imageFile.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while ((opts.outWidth / sample) > maxDim || (opts.outHeight / sample) > maxDim) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(imageFile.absolutePath, decodeOpts)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
