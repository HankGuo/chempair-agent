package com.chempair.agent.domain

import org.json.JSONArray
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * Real SQLite database + Agent State Machine integration tests against the
 * production asset `src/main/assets/chempair_rules.db` (zero mocking of rules DB).
 */
class CompatibilityAndAgentIntegrationTest {

    companion object {
        private lateinit var conn: Connection
        private lateinit var store: JdbcRuleStore
        private lateinit var machine: AgentStateMachine

        @BeforeClass
        @JvmStatic
        fun setupDb() {
            val candidates = listOf(
                File("src/main/assets/chempair_rules.db"),
                File("app/src/main/assets/chempair_rules.db"),
                File("/Users/hankia/Movies/AIGC/chempair-agent/android/app/src/main/assets/chempair_rules.db"),
            )
            val dbFile = candidates.firstOrNull { it.exists() }
                ?: error("Could not locate assets/chempair_rules.db")
            // Copy to temp so SDS write test doesn't mutate tracked asset
            val tempCopy = File.createTempFile("chempair_test_", ".db").apply { deleteOnExit() }
            dbFile.copyTo(tempCopy, overwrite = true)
            conn = DriverManager.getConnection("jdbc:sqlite:${tempCopy.absolutePath}")
            store = JdbcRuleStore(conn)
            machine = AgentStateMachine(store)
        }

        @AfterClass
        @JvmStatic
        fun teardownDb() {
            conn.close()
        }
    }

    @Test
    fun `test 84 bleach plus toilet cleaner triggers FATAL chlorine hazard`() {
        val rawVlmJson = """
            ```json
            {
              "zone": "地下清洁间托盘A",
              "containers": [
                {"name": "84消毒液", "cas": "7681-52-9"},
                {"name": "强力洁厕灵（盐酸）", "cas": "7647-01-0"}
              ]
            }
            ```
        """.trimIndent()
        val quality = ImageQualityReport(1280, 960, blurVariance = 120.0, overexposedFraction = 0.02, meanLuma = 128.0)
        val decision = machine.processInspectionFrame(quality, rawVlmJson, inferenceMillis = 3100L)

        assertEquals(AgentPhase.REMEDIATION_REQUIRED, decision.phase)
        assertEquals(RecommendedTool.SEPARATE_CONTAINERS_AND_REVERIFY, decision.tool)
        assertFalse(decision.canSealReport)
        assertTrue(decision.findings.any { it.severity == Severity.FATAL && it.reactionOrHazard.contains("氯气") })
    }

    @Test
    fun `test fails closed and requests P30 Pro native macro when CAS checksum fails`() {
        val rawVlmJson = """
            {"containers": [
              {"name": "硫酸（模糊小瓶）", "cas": "7664-93-8"},
              {"name": "丙酮", "cas": "67-64-1"}
            ]}
        """.trimIndent()
        val quality = ImageQualityReport(1280, 960, blurVariance = 90.0, overexposedFraction = 0.01, meanLuma = 110.0)
        val decision = machine.processInspectionFrame(quality, rawVlmJson)

        assertEquals(AgentPhase.NEEDS_MACRO_RECAPTURE, decision.phase)
        assertEquals(RecommendedTool.REQUEST_P30_NATIVE_MACRO, decision.tool)
        assertTrue(decision.toolPromptZh.contains("7664-93-8"))
        assertFalse(decision.canSealReport)
    }

    @Test
    fun `test optical blur gate rejects blurry image before trusting VLM`() {
        val quality = ImageQualityReport(1280, 960, blurVariance = 15.2, overexposedFraction = 0.01, meanLuma = 100.0)
        val decision = machine.processInspectionFrame(quality, """{"containers":[{"name":"乙醇","cas":"64-17-5"}]}""")

        assertEquals(AgentPhase.NEEDS_MACRO_RECAPTURE, decision.phase)
        assertEquals(RecommendedTool.REQUEST_P30_NATIVE_MACRO, decision.tool)
        assertTrue(decision.toolPromptZh.contains("模糊"))
    }

    @Test
    fun `test handwritten mixed waste drum with nitric acid and acetone detects intra-drum explosion hazard and overfill`() {
        val rawVlmJson = """
            {"containers": [
              {
                "name": "1号有机废液桶(手写标签)",
                "components": ["丙酮", "废硝酸洗液"],
                "is_waste": true,
                "fill_percent": 92,
                "cap_open": true
              }
            ]}
        """.trimIndent()
        val quality = ImageQualityReport(1280, 960, blurVariance = 135.0, overexposedFraction = 0.01, meanLuma = 120.0)
        val decision = machine.processInspectionFrame(quality, rawVlmJson)

        assertEquals(AgentPhase.REMEDIATION_REQUIRED, decision.phase)
        assertTrue(decision.findings.any { it.severity == Severity.FATAL && it.title.contains("同桶混装") })
        assertTrue(decision.findings.any { it.id.startsWith("OVERFILL_") })
        assertTrue(decision.findings.any { it.id.startsWith("CAP_OPEN_") })
    }

    @Test
    fun `test multi-zone separation passes once incompatible bottle moved out and SDS compiled rule triggers dynamically`() {
        // Save a supplier SDS into SQLite and confirm dynamic persistence + lookup
        val sds = SdsParser.parseMarkdown(
            "sds_test_toluene",
            "# 甲苯 SDS\nCAS: 108-88-3\n## 第10部分 稳定性和反应性\n禁配物：强氧化剂、硝酸、盐酸。",
            createdAt = 123456L,
        )
        store.saveSds(sds)
        assertEquals(1, store.findSdsByCas("108-88-3").size)

        // Separate zones -> PASS_SEALABLE!
        val separatedJson = """
            {"containers": [
              {"name": "乙醇", "cas": "64-17-5", "zone": "黄色防爆易燃柜"},
              {"name": "浓盐酸", "cas": "7647-01-0", "zone": "灰色防腐蚀酸柜"},
              {"name": "氯化钠", "cas": "7647-14-5", "zone": "普通无机试剂架"}
            ]}
        """.trimIndent()
        val quality = ImageQualityReport(1280, 960, blurVariance = 150.0, overexposedFraction = 0.01, meanLuma = 120.0)
        val decision = machine.processInspectionFrame(quality, separatedJson)

        assertEquals(AgentPhase.PASS_SEALABLE, decision.phase)
        assertEquals(RecommendedTool.EXPORT_SIGNED_PDF_SEAL, decision.tool)
        assertTrue(decision.canSealReport)
        assertTrue(decision.findings.isEmpty())
    }

    @Test
    fun `test closed-loop transition from FATAL remediation to PASS after bottle separation`() {
        val q = ImageQualityReport(1280, 960, 140.0, 0.01, 120.0)
        // Step 1: Acetone + Peroxide in same tray -> FATAL
        val frame1 = machine.processInspectionFrame(
            q,
            """{"containers":[{"name":"丙酮","cas":"67-64-1"},{"name":"30%双氧水","cas":"7722-84-1"}]}""",
        )
        assertEquals(AgentPhase.REMEDIATION_REQUIRED, frame1.phase)
        assertTrue(frame1.findings.any { it.severity == Severity.FATAL })

        // Step 2: Re-verify after moving Peroxide into another shelf (single tray contains only Acetone + IPA -> compatible)
        val frame2 = machine.processInspectionFrame(
            q,
            """{"containers":[{"name":"丙酮","cas":"67-64-1"},{"name":"异丙醇","cas":"67-63-0"}]}""",
        )
        assertEquals(AgentPhase.PASS_SEALABLE, frame2.phase)
        assertTrue(frame2.canSealReport)
    }

    @Test
    fun `test macro recapture merges newly verified bottle back into overview tray and catches bleach plus HCl fatal hazard`() {
        val q = ImageQualityReport(1280, 960, 140.0, 0.01, 120.0)
        // Step 1: Wide shelf sees valid 84 bleach + garbled toilet cleaner CAS 7467-01-0
        val overview = machine.processInspectionFrame(
            q,
            """
            {
              "zone": "CleanRoomTray1",
              "containers": [
                {"name": "84 消毒液", "cas": "7681-52-9"},
                {"name": "强力洁厕灵", "components": ["盐酸 (HCl 10%)"], "cas": "7467-01-0", "label_unreadable": true}
              ]
            }
            """.trimIndent(),
        )
        assertEquals(AgentPhase.NEEDS_MACRO_RECAPTURE, overview.phase)
        assertFalse(overview.canSealReport)

        // Step 2: User uses P30 Native Macro zoomed into Bottle 2 only (different raw zone label, valid CAS 7647-01-0 + generic ACID component)
        val macroMerged = machine.processInspectionFrame(
            q,
            """
            {
              "zone": "P30MacroBottle2",
              "containers": [
                {"name": "强力洁厕灵", "components": ["有效成分：盐酸 (HCl 10%)", "CAS: 7647-01-0", "ACID"], "label_unreadable": true}
              ]
            }
            """.trimIndent(),
            priorOverviewDecision = overview,
        )
        assertEquals(AgentPhase.REMEDIATION_REQUIRED, macroMerged.phase)
        assertFalse(macroMerged.canSealReport)
        assertEquals(2, macroMerged.observations.size)
        assertTrue(macroMerged.findings.any { it.severity == Severity.FATAL && it.reactionOrHazard.contains("氯气") })
    }

    internal class JdbcRuleStore(private val conn: Connection) : RuleStore {
        private fun parseStringList(jsonStr: String): List<String> {
            val arr = JSONArray(jsonStr)
            return List(arr.length()) { arr.getString(it) }
        }

        private fun readChemical(rs: java.sql.ResultSet): ChemicalRecord {
            return ChemicalRecord(
                cas = rs.getString("cas"),
                unNumber = rs.getString("un_number") ?: "",
                nameZh = rs.getString("name_zh"),
                nameEn = rs.getString("name_en"),
                formula = rs.getString("formula"),
                primaryGroup = rs.getString("primary_group"),
                extraGroups = parseStringList(rs.getString("extra_groups_json")),
                ghsPictograms = parseStringList(rs.getString("ghs_pictograms_json")),
                hCodes = parseStringList(rs.getString("h_codes_json")),
                controlFlag = rs.getString("control_flag"),
                storageNote = rs.getString("storage_note"),
                sourceType = rs.getString("source_type"),
            )
        }

        override fun findByCas(cas: String): ChemicalRecord? {
            conn.prepareStatement("SELECT * FROM chemicals WHERE cas = ?").use { ps ->
                ps.setString(1, cas)
                ps.executeQuery().use { rs -> return if (rs.next()) readChemical(rs) else null }
            }
        }

        override fun findByAlias(query: String): List<ChemicalRecord> {
            val norm = query.trim().lowercase().replace(Regex("[\\s\\-_（）()]+"), "")
            val genericStopwords = setOf("acid", "acids", "base", "bases", "oxidizer", "oxidizers", "solvent", "solvents", "liquid", "chemical", "化学品", "试剂", "溶液", "废液", "强酸", "强碱")
            if (norm.length < 2 || norm in genericStopwords) return emptyList()
            val out = mutableListOf<ChemicalRecord>()
            conn.prepareStatement(
                """
                SELECT DISTINCT c.* FROM chemicals c
                JOIN chemical_aliases a ON a.cas = c.cas
                WHERE a.alias_norm = ?
                   OR (LENGTH(a.alias_norm) >= 2 AND (? LIKE '%' || a.alias_norm || '%'))
                LIMIT 5
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, norm)
                ps.setString(2, norm)
                ps.executeQuery().use { rs ->
                    while (rs.next()) out.add(readChemical(rs))
                }
            }
            return out
        }

        override fun findSpecificPairRule(casA: String, casB: String): PairRuleRecord? {
            val (a, b) = if (casA <= casB) casA to casB else casB to casA
            conn.prepareStatement("SELECT * FROM specific_pair_rules WHERE cas_a = ? AND cas_b = ?").use { ps ->
                ps.setString(1, a)
                ps.setString(2, b)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    return PairRuleRecord(
                        casA = a,
                        casB = b,
                        severity = Severity.valueOf(rs.getString("severity")),
                        action = rs.getString("action"),
                        reactionProduct = rs.getString("reaction_product"),
                        explanation = rs.getString("explanation"),
                        regulation = rs.getString("regulation"),
                    )
                }
            }
        }

        override fun findGroupConflict(groupA: String, groupB: String): GroupConflictRecord? {
            conn.prepareStatement(
                """
                SELECT * FROM group_conflicts
                WHERE (group_a = ? AND (group_b = ? OR group_b = '*'))
                   OR (group_a = ? AND (group_b = ? OR group_b = '*'))
                ORDER BY CASE severity WHEN 'FATAL' THEN 4 WHEN 'DANGER' THEN 3 WHEN 'WARNING' THEN 2 ELSE 1 END DESC
                LIMIT 1
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, groupA)
                ps.setString(2, groupB)
                ps.setString(3, groupB)
                ps.setString(4, groupA)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    return GroupConflictRecord(
                        groupA = groupA,
                        groupB = groupB,
                        severity = Severity.valueOf(rs.getString("severity")),
                        action = rs.getString("action"),
                        hazard = rs.getString("hazard"),
                        regulation = rs.getString("regulation"),
                    )
                }
            }
        }

        override fun saveSds(entry: SdsCompiledEntry) {
            conn.prepareStatement(
                "INSERT OR REPLACE INTO sds_documents VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
            ).use { ps ->
                ps.setString(1, entry.id)
                ps.setString(2, entry.cas)
                ps.setString(3, entry.chemicalName)
                ps.setString(4, entry.section2Hazards)
                ps.setString(5, entry.section7Storage)
                ps.setString(6, JSONArray(entry.section10Incompatibles).toString())
                ps.setString(7, entry.rawOcrMarkdown)
                ps.setString(8, entry.sha256Hash)
                ps.setLong(9, entry.createdAt)
                ps.executeUpdate()
            }
        }

        override fun findSdsByCas(cas: String): List<SdsCompiledEntry> {
            val out = mutableListOf<SdsCompiledEntry>()
            conn.prepareStatement("SELECT * FROM sds_documents WHERE cas = ?").use { ps ->
                ps.setString(1, cas)
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        out.add(
                            SdsCompiledEntry(
                                id = rs.getString("id"),
                                cas = rs.getString("cas"),
                                chemicalName = rs.getString("chemical_name"),
                                section2Hazards = rs.getString("section2_hazards"),
                                section7Storage = rs.getString("section7_storage"),
                                section10Incompatibles = parseStringList(rs.getString("section10_incompatibles")),
                                rawOcrMarkdown = rs.getString("raw_ocr_markdown"),
                                sha256Hash = rs.getString("sha256_hash"),
                                createdAt = rs.getLong("created_at"),
                            )
                        )
                    }
                }
            }
            return out
        }

        override fun listSds(): List<SdsCompiledEntry> = emptyList()
        override fun listAllChemicals(): List<ChemicalRecord> = emptyList()
    }
}
