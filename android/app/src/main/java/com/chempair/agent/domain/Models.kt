package com.chempair.agent.domain

enum class Severity(val weight: Int, val labelZh: String) {
    FATAL(4, "致命禁止"),
    DANGER(3, "高危禁止"),
    WARNING(2, "警告隔离"),
    SAFE(0, "相容合规"),
}

enum class AgentPhase {
    IDLE,
    OCR_COMPILING_SDS,
    SCANNING_SCENE,
    NEEDS_MACRO_RECAPTURE,
    REMEDIATION_REQUIRED,
    PASS_SEALABLE,
    SEALED,
}

enum class RecommendedTool {
    NONE,
    REQUEST_NATIVE_MACRO,
    REQUEST_OPTICAL_ZOOM,
    REQUEST_CLOSEUP_RESCAN,
    SEPARATE_CONTAINERS_AND_REVERIFY,
    EXPORT_SIGNED_PDF_SEAL,
}

data class ChemicalRecord(
    val cas: String,
    val unNumber: String,
    val nameZh: String,
    val nameEn: String,
    val formula: String,
    val primaryGroup: String,
    val extraGroups: List<String>,
    val ghsPictograms: List<String>,
    val hCodes: List<String>,
    val controlFlag: String,
    val storageNote: String,
    val sourceType: String = "BUILTIN_SEED",
) {
    val allGroups: Set<String>
        get() = buildSet {
            add(primaryGroup)
            addAll(extraGroups)
        }
}

data class SdsCompiledEntry(
    val id: String,
    val cas: String?,
    val chemicalName: String,
    val section2Hazards: String,
    val section7Storage: String,
    val section10Incompatibles: List<String>,
    val rawOcrMarkdown: String,
    val sha256Hash: String,
    val createdAt: Long,
)

data class ImageQualityReport(
    val width: Int,
    val height: Int,
    val blurVariance: Double,
    val overexposedFraction: Double,
    val meanLuma: Double,
) {
    val isBlurry: Boolean get() = blurVariance < 42.0
    // Saturated glare only rejects frames when blown-out highlights wipe out edge detail;
    // crisp white paper SDS or bright bottle labels with sharp typography must pass.
    val isOverexposed: Boolean get() = overexposedFraction > 0.35 && blurVariance < 250.0
    val isTooDark: Boolean get() = meanLuma < 32.0
    val passed: Boolean get() = !isBlurry && !isOverexposed && !isTooDark
}

data class ObservedContainer(
    val index: Int,
    val labelText: String,
    val rawCasCandidate: String? = null,
    val components: List<String> = emptyList(),
    val zoneName: String = "默认同托盘/同隔层",
    val isWasteDrum: Boolean = false,
    val fillPercent: Int? = null,
    val capOpen: Boolean = false,
    val ghsLabelMissing: Boolean = false,
    val labelCorrodedOrUnreadable: Boolean = false,
    val resolvedChemicals: List<ChemicalRecord> = emptyList(),
    val casCheckPassed: Boolean? = null,
)

data class ConflictFinding(
    val id: String,
    val severity: Severity,
    val action: String,
    val title: String,
    val reactionOrHazard: String,
    val regulation: String,
    val involvedContainers: List<Int>,
    val emergencyGuide: String = "",
)

data class AgentDecision(
    val phase: AgentPhase,
    val tool: RecommendedTool,
    val toolPromptZh: String,
    val observations: List<ObservedContainer>,
    val findings: List<ConflictFinding>,
    val qualityReport: ImageQualityReport?,
    val modelRawOutput: String,
    val canSealReport: Boolean,
    val inferenceMillis: Long = 0L,
)

data class EvidenceRecord(
    val stepIndex: Int,
    val timestampEpochMs: Long,
    val phase: String,
    val actionNote: String,
    val payloadJson: String,
    val imageSha256: String?,
    val prevHash: String,
    val entryHash: String,
)
