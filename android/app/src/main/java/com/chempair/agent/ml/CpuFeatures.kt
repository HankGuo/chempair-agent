package com.chempair.agent.ml

import android.util.Log
import java.io.File

/**
 * Probes `/proc/cpuinfo` flags so Kirin 980 (Huawei P30 Pro, Cortex-A76/A55, dotprod/fp16,
 * no i8mm/bf16) safely uses baseline arm64-v8a libraries without SIGILL.
 */
object CpuFeatures {
    private const val TAG = "CpuFeatures"
    private val features: Set<String> by lazy { readFeatures() }

    val hasI8mm: Boolean get() = "i8mm" in features
    val hasBf16: Boolean get() = "bf16" in features
    val hasSve2: Boolean get() = "sve2" in features
    val hasDotprod: Boolean get() = "asimddp" in features
    val hasFp16: Boolean get() = "fphp" in features

    fun bestGgmlCpuVariant(): String? =
        if (hasI8mm && hasBf16) "v86" else null

    fun summary(): String = buildString {
        append("CPU features: ${features.joinToString()}")
        append(" | dotprod=$hasDotprod fp16=$hasFp16 i8mm=$hasI8mm bf16=$hasBf16")
        append(" | variant=${bestGgmlCpuVariant() ?: "baseline"}")
    }

    private fun readFeatures(): Set<String> = try {
        File("/proc/cpuinfo").readLines()
            .firstOrNull { it.startsWith("Features") }
            ?.substringAfter(":")
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()
    } catch (e: Exception) {
        Log.w(TAG, "Unable to read /proc/cpuinfo: ${e.message}")
        emptySet()
    }
}
