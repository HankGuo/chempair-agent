package com.chempair.agent.report

import com.chempair.agent.domain.AgentDecision
import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.ConflictFinding
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.EvidenceRecord
import com.chempair.agent.domain.ObservedContainer
import com.chempair.agent.domain.RecommendedTool
import com.chempair.agent.domain.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Uses the production chain and file writer, with inert synthetic metadata only. */
class ComplianceCsvExporterTest {
    @get:Rule val dir = TemporaryFolder()

    private val blocked = AgentDecision(
        phase = AgentPhase.NEEDS_MACRO_RECAPTURE,
        tool = RecommendedTool.NONE,
        toolPromptZh = "",
        observations = emptyList(),
        findings = emptyList(),
        qualityReport = null,
        modelRawOutput = "",
        canSealReport = false,
    )
    private val complete = blocked.copy(
        phase = AgentPhase.PASS_SEALABLE,
        canSealReport = true,
        observations = listOf(ObservedContainer(index = 1, labelText = "fixture")),
    )
    private val t0 = 1_700_000_000_000L
    private val fixtureHash = "b".repeat(64)

    private fun MutableList<EvidenceRecord>.record(
        d: AgentDecision,
        time: Long = t0,
        image: String? = fixtureHash,
        payload: String = """{"findings":${d.findings.size},"sealable":${d.canSealReport}}""",
    ) {
        EvidenceChain.append(this, d.phase.name, "fixture", payload, image, time)
    }

    private fun write(decisions: List<AgentDecision>, chain: List<EvidenceRecord>): File =
        ComplianceCsvExporter.export(dir.root, "device", "test", "fixture", decisions, chain)

    private fun File.rows(): List<List<String>> {
        assertTrue(readText().startsWith("\uFEFF巡检时间,"))
        return readLines().drop(1).map {
            // Fixtures in this suite deliberately have no embedded commas.
            it.split(',').also { cells -> assertEquals(15, cells.size) }
        }
    }

    @Test
    fun mixedSessionWritesRecordedTimesAndKeepsBlockedRowsPending() {
        val chain = mutableListOf<EvidenceRecord>().apply {
            EvidenceChain.append(this, AgentPhase.IDLE.name, "start", "{}")
            record(blocked)
            EvidenceChain.append(this, AgentPhase.OCR_COMPILING_SDS.name, "other event", "{}")
            record(complete, t0 + 90_000)
        }
        val report = write(listOf(blocked, complete), chain)
        val rows = report.rows()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        assertEquals(listOf(fmt.format(Date(t0)), fmt.format(Date(t0 + 90_000))), rows.map { it[0] })
        assertEquals(listOf("NEEDS_REVIEW", "SAFE"), rows.map { it[7] })
        assertTrue(rows.first()[8].contains("待复核"))
        assertFalse(rows.first().contains("常规合规留档"))
        assertTrue(rows.all { it[13] == "VALID" && it[14] == chain.last().entryHash })
        assertNotEquals(report, write(listOf(blocked, complete), chain))
    }

    @Test
    fun emptyMissingOrUnmatchedEvidenceNeverSubstitutesExportTimeOrClearance() {
        val valid = mutableListOf<EvidenceRecord>().apply { record(complete) }
        val cases = listOf(
            emptyList(),
            listOf(valid.single().copy(timestampEpochMs = t0 + 1)),
            mutableListOf<EvidenceRecord>().apply { record(blocked) },
            mutableListOf<EvidenceRecord>().apply { record(complete); record(complete) },
            mutableListOf<EvidenceRecord>().apply { record(complete, payload = "{}") },
            mutableListOf<EvidenceRecord>().apply { record(complete, payload = "invalid") },
        )
        for (chain in cases) {
            val row = write(listOf(complete), chain).rows().single()
            assertEquals("", row[0])
            assertEquals("NEEDS_REVIEW", row[7])
            assertEquals("BROKEN", row[13])
        }
    }

    @Test
    fun phaseAuthorityImageAndTimeAreAllRequiredForAnAffirmativeResult() {
        val records = listOf(
            complete.copy(canSealReport = false),
            complete.copy(phase = AgentPhase.NEEDS_MACRO_RECAPTURE),
            complete.copy(observations = emptyList()),
            complete,
            complete,
            complete,
        )
        val chain = mutableListOf<EvidenceRecord>().apply {
            record(records[0])
            record(records[1])
            record(records[2])
            record(complete, image = null)
            record(complete, image = "not a digest")
            record(complete, time = 0)
        }
        val rows = write(records, chain).rows()
        assertTrue(rows.all { it[7] == "NEEDS_REVIEW" })
        assertTrue(rows[3][0].isNotEmpty())
        assertEquals("", rows.last()[0])
    }

    @Test
    fun nonemptyAlertsSurviveEvenWhenMetadataIsMissing() {
        val item = ConflictFinding("id", Severity.WARNING, "", "fixture", "-", "-", emptyList())
        val d = blocked.copy(findings = listOf(item, item.copy(severity = Severity.SAFE)))
        val rows = write(listOf(d), emptyList()).rows()
        assertEquals(listOf("WARNING", "NEEDS_REVIEW"), rows.map { it[7] })
        assertEquals(listOf("fixture", "fixture"), rows.map { it[8] })
    }
}
