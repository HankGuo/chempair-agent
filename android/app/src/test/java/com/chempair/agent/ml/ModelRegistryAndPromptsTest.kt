package com.chempair.agent.ml

import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.AgentStateMachine
import com.chempair.agent.domain.CompatibilityAndAgentIntegrationTest
import com.chempair.agent.domain.ImageQualityReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.DriverManager

class ModelRegistryAndPromptsTest {

    @Test
    fun `modelspecs align with universal arm64 cpu v471 contract`() {
        assertEquals(471, ModelRegistry.SCENE_V47_1B.minicpmvVersion)
        assertEquals(471, ModelRegistry.OCR_1_0.minicpmvVersion)
        assertNotNull(ModelRegistry.OCR_1_0.layoutFileName)
        assertTrue(ModelRegistry.SCENE_V47_1B.msDownloadUrl(ModelRegistry.SCENE_V47_1B.ggufRemotePath).contains("OpenBMB"))
        assertTrue(ModelRegistry.OCR_1_0.msDownloadUrl(ModelRegistry.OCR_1_0.ggufRemotePath).contains("FilePath="))
        assertTrue(OcrPrompts.promptFor("table").prompt.contains("Table"))
    }

    @Test
    fun `all UI offline benchmark presets execute deterministically against real rules db`() {
        val candidates = listOf(
            File("src/main/assets/chempair_rules.db"),
            File("app/src/main/assets/chempair_rules.db"),
            File("/Users/hankia/Movies/AIGC/chempair-agent/android/app/src/main/assets/chempair_rules.db"),
        )
        val dbFile = candidates.first { it.exists() }
        val tmp = File.createTempFile("preset_test_", ".db").apply { deleteOnExit() }
        dbFile.copyTo(tmp, overwrite = true)

        val conn = DriverManager.getConnection("jdbc:sqlite:${tmp.absolutePath}")
        try {
            val store = CompatibilityAndAgentIntegrationTest.JdbcRuleStore(conn)
            val machine = AgentStateMachine(store)
            val sharp = ImageQualityReport(1280, 960, blurVariance = 135.0, overexposedFraction = 0.01, meanLuma = 128.0)

            val decisions = AgentInferenceService.OFFLINE_BENCHMARK_PRESETS.associate { preset ->
                preset.id to machine.processInspectionFrame(sharp, preset.simulatedVlmJson, inferenceMillis = 10L)
            }

            assertEquals(AgentPhase.REMEDIATION_REQUIRED, decisions["bleach_acid_fatal"]?.phase)
            assertEquals(AgentPhase.NEEDS_MACRO_RECAPTURE, decisions["cas_checksum_macro_gate"]?.phase)
            assertEquals(AgentPhase.REMEDIATION_REQUIRED, decisions["mixed_waste_drum_overload"]?.phase)
            assertEquals(AgentPhase.PASS_SEALABLE, decisions["remediated_pass_seal"]?.phase)
            assertEquals(AgentPhase.REMEDIATION_REQUIRED, decisions["lithium_electrolyte_acid_hf"]?.phase)
            assertTrue(
                decisions["lithium_electrolyte_acid_hf"]!!.findings.any {
                    it.emergencyGuide.contains("葡萄糖酸钙")
                }
            )
            assertEquals(AgentPhase.REMEDIATION_REQUIRED, decisions["semicon_piranha_tmah"]?.phase)
            assertTrue(
                decisions["semicon_piranha_tmah"]!!.findings.any {
                    it.emergencyGuide.contains("葡萄糖酸钙") || it.emergencyGuide.contains("敌腐特灵")
                }
            )
            assertFalse(decisions["bleach_acid_fatal"]!!.canSealReport)
            assertTrue(decisions["remediated_pass_seal"]!!.canSealReport)
        } finally {
            conn.close()
        }
    }
}
