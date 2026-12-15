package com.chempair.agent.report

import androidx.test.platform.app.InstrumentationRegistry
import com.chempair.agent.domain.AgentDecision
import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.EvidenceRecord
import com.chempair.agent.domain.RecommendedTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Public Android export entry point, no camera, model, network or field data. */
class ComplianceCsvExportInstrumentedTest {
    @Test
    fun blockedFrameCannotBecomeAClearanceInTheSharedFile() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val decision = AgentDecision(
            phase = AgentPhase.NEEDS_MACRO_RECAPTURE,
            tool = RecommendedTool.NONE,
            toolPromptZh = "",
            observations = emptyList(),
            findings = emptyList(),
            qualityReport = null,
            modelRawOutput = "",
            canSealReport = false,
        )
        val chain = mutableListOf<EvidenceRecord>()
        val time = 1_700_000_000_000L
        EvidenceChain.append(chain, AgentPhase.IDLE.name, "session", "{}")
        EvidenceChain.append(
            chain, decision.phase.name, "fixture", """{"findings":0,"sealable":false}""", "a".repeat(64), time,
        )
        val file = ComplianceCsvExporter.export(context, "unit,1", "fixture", listOf(decision), chain)
        try {
            assertEquals(File(context.filesDir, "reports"), file.parentFile)
            val lines = file.readLines()
            assertEquals(2, lines.size)
            assertTrue(lines.first().startsWith("\uFEFF巡检时间,"))
            val expected = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(time))
            assertTrue(lines.last().startsWith("${expected},\"unit,1\","))
            assertTrue(lines.last().contains(",NEEDS_REVIEW,"))
            assertFalse(lines.last().contains(",SAFE,"))
            assertTrue(lines.last().endsWith(",VALID,${chain.last().entryHash}"))
        } finally {
            file.delete()
        }
    }
}
