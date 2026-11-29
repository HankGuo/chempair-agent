package com.chempair.agent.domain

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Cryptographic SHA-256 hash-chain builder & verifier for tamper-evident
 * offline safety inspection logs (`prevHash -> entryHash`).
 */
object EvidenceChain {
    private const val GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000"

    fun computeEntryHash(
        stepIndex: Int,
        timestampEpochMs: Long,
        phase: String,
        actionNote: String,
        payloadJson: String,
        imageSha256: String?,
        prevHash: String,
    ): String {
        val canonical = "$stepIndex|$timestampEpochMs|$phase|$actionNote|$payloadJson|${imageSha256 ?: ""}|$prevHash"
        val bytes = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun append(
        chain: MutableList<EvidenceRecord>,
        phase: String,
        actionNote: String,
        payloadJson: String,
        imageSha256: String? = null,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): EvidenceRecord {
        val stepIndex = chain.size
        val prevHash = chain.lastOrNull()?.entryHash ?: GENESIS_HASH
        val hash = computeEntryHash(stepIndex, timestampEpochMs, phase, actionNote, payloadJson, imageSha256, prevHash)
        val record = EvidenceRecord(
            stepIndex = stepIndex,
            timestampEpochMs = timestampEpochMs,
            phase = phase,
            actionNote = actionNote,
            payloadJson = payloadJson,
            imageSha256 = imageSha256,
            prevHash = prevHash,
            entryHash = hash,
        )
        chain.add(record)
        return record
    }

    fun verify(chain: List<EvidenceRecord>): Boolean {
        var expectedPrev = GENESIS_HASH
        for ((idx, rec) in chain.withIndex()) {
            if (rec.stepIndex != idx) return false
            if (rec.prevHash != expectedPrev) return false
            val recomputed = computeEntryHash(
                rec.stepIndex,
                rec.timestampEpochMs,
                rec.phase,
                rec.actionNote,
                rec.payloadJson,
                rec.imageSha256,
                rec.prevHash,
            )
            if (recomputed != rec.entryHash) return false
            expectedPrev = rec.entryHash
        }
        return true
    }
}
