package com.chempair.agent.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CasValidatorAndEvidenceTest {

    @Test
    fun `validates official CAS check digits accurately`() {
        assertTrue(CasValidator.isValid("7664-93-9"))  // Sulfuric acid
        assertTrue(CasValidator.isValid("7647-01-0"))  // Hydrochloric acid
        assertTrue(CasValidator.isValid("7681-52-9"))  // Sodium hypochlorite
        assertTrue(CasValidator.isValid("67-64-1"))    // Acetone
        assertTrue(CasValidator.isValid("107-07-3"))   // CAS official doc example
        assertTrue(CasValidator.isValid("7664—93—9"))  // Em-dash OCR normalization

        // Off-by-one OCR hallucinations MUST fail mathematical verification
        assertFalse(CasValidator.isValid("7664-93-8"))
        assertFalse(CasValidator.isValid("7681-52-0"))
        assertFalse(CasValidator.isValid("67-64-2"))
        assertFalse(CasValidator.isValid("123456"))
        assertNull(CasValidator.normalize("not a cas"))
    }

    @Test
    fun `extracts and verifies mixed valid and corrupted CAS numbers`() {
        val text = "Bottle A: Sulfuric Acid CAS 7664-93-9, Bottle B degraded label: 7681-52-1"
        val results = CasValidator.extractCandidates(text)
        assertEquals(2, results.size)
        assertEquals("7664-93-9" to true, results[0])
        assertEquals("7681-52-1" to false, results[1])
    }

    @Test
    fun `parses MiniCPM-OCR markdown SDS sections into structured rules`() {
        val sampleSds = """
            # 实验室危险化学品安全技术说明书 (SDS) —— 发烟硫酸 Oleum
            ## 第2部分 危险性概述
            GHS 分类：金属腐蚀物 类别1，皮肤腐蚀/刺激 类别1A。H314 造成严重皮肤灼伤和眼损伤。
            CAS 登记号：7664-93-9
            ## 第7部分 操作处置与储存
            储存于阴凉、干燥、通风良好的专用防酸柜内，保持容器密闭，配备防泄漏托盘。
            ## 第10部分 稳定性和反应性
            禁配物：强碱、碱金属、氯酸盐、高锰酸钾、有机溶剂（如乙醇、丙酮）、次氯酸钠、水。
        """.trimIndent()

        val entry = SdsParser.parseMarkdown("sds_h2so4", sampleSds, createdAt = 1732840000000L)
        assertEquals("7664-93-9", entry.cas)
        assertTrue(entry.chemicalName.contains("发烟硫酸"))
        assertTrue(entry.section2Hazards.contains("H314"))
        assertTrue(entry.section7Storage.contains("防酸柜"))
        assertTrue(entry.section10Incompatibles.any { it.contains("CORR_BASE") })
        assertTrue(entry.section10Incompatibles.any { it.contains("7681-52-9") })
        assertTrue(entry.section10Incompatibles.any { it.contains("64-17-5") })
        assertNotNull(entry.sha256Hash)
        assertEquals(64, entry.sha256Hash.length)
    }

    @Test
    fun `tamper evident evidence chain detects single character modification`() {
        val chain = mutableListOf<EvidenceRecord>()
        EvidenceChain.append(chain, "SCANNING_SCENE", "Captured tray photo", """{"count":2}""", "imgsha1", 1000L)
        EvidenceChain.append(chain, "REMEDIATION_REQUIRED", "Detected Cl2 hazard", """{"fatal":1}""", "imgsha1", 2000L)
        EvidenceChain.append(chain, "PASS_SEALABLE", "Re-verified separated tray", """{"fatal":0}""", "imgsha2", 3000L)

        assertTrue(EvidenceChain.verify(chain))

        // Tamper with middle record verdict -> chain MUST fail verification
        val tampered = chain.toMutableList()
        tampered[1] = tampered[1].copy(payloadJson = """{"fatal":0}""")
        assertFalse(EvidenceChain.verify(tampered))
    }
}
