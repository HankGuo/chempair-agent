package com.chempair.agent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chempair.agent.camera.ImageQualityGate
import com.chempair.agent.data.LocalRuleDatabase
import com.chempair.agent.domain.AgentPhase
import com.chempair.agent.domain.EvidenceChain
import com.chempair.agent.domain.ImageQualityReport
import com.chempair.agent.domain.RecommendedTool
import com.chempair.agent.domain.SdsParser
import com.chempair.agent.domain.Severity
import com.chempair.agent.ml.AgentInferenceService
import com.chempair.agent.ml.ModelRegistry
import com.chempair.agent.ml.NativeLlamaBridge
import com.chempair.agent.report.ComplianceCsvExporter
import com.chempair.agent.report.CompliancePdfExporter
import com.chempair.agent.ui.InspectionActivity
import com.chempair.agent.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileInputStream

@RunWith(AndroidJUnit4::class)
class EndToEndInstrumentationTest {

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun test01_nativeLlamaSoLoadsCleanlyOnArm64() = runBlocking {
        val bridge = NativeLlamaBridge.getInstance(ctx)
        val info = bridge.ensureInitialized()
        assertTrue("Expected llama/ggml system info, got: $info", info.isNotBlank())
        val rss = bridge.getRssMb()
        assertTrue("Expected valid RSS MB reading, got $rss", rss > 0)
    }

    @Test
    fun test02_localAssetDbCopiesAndDynamicSdsCompiles() {
        LocalRuleDatabase(ctx).use { db ->
            val stats = db.getStats()
            assertTrue("Expected >= 40 chemicals, got ${stats.chemicalCount}", stats.chemicalCount >= 40)
            assertTrue("Expected >= 20 group conflicts, got ${stats.groupConflictCount}", stats.groupConflictCount >= 20)
            assertTrue("Expected GB 15603-2022 standardRef, got ${stats.standardRef}", stats.standardRef.contains("GB 15603-2022"))

            val md = """
                化学品中文名：氨水
                CAS号：1336-21-6
                ## 第10部分 稳定性和反应性
                禁配物：强酸（盐酸、硫酸）、次氯酸钠（84消毒液）、铜盐
            """.trimIndent()
            val entry = SdsParser.parseMarkdown("e2e_test_sds", md, createdAt = 1764400000000L)
            db.saveSds(entry)
            val saved = db.findSdsByCas("1336-21-6")
            assertTrue(saved.any { it.id == "e2e_test_sds" })
            db.deleteSds("e2e_test_sds")
        }
    }

    @Test
    fun test03_opticalQualityGateAndMacroRouting() {
        val crisp = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        val c = Canvas(crisp).apply { drawColor(Color.WHITE) }
        val p = Paint().apply { color = Color.BLACK; textSize = 32f; isFakeBoldText = true }
        c.drawText("CAS 7664-93-9 H2SO4", 16f, 110f, p)
        c.drawText("DANGER CORROSIVE", 16f, 170f, p)

        val sharpReport = ImageQualityGate.analyzeBitmap(crisp)
        assertTrue("Crisp label bitmap must pass gate, blurVar=${sharpReport.blurVariance}", sharpReport.passed)

        val blurry = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        Canvas(blurry).drawColor(Color.rgb(120, 120, 120))
        val blurReport = ImageQualityGate.analyzeBitmap(blurry)
        assertFalse(blurReport.passed)
        assertTrue(blurReport.isBlurry)
    }

    @Test
    fun test04_fullClosedLoopRemediationChainAndOfflinePdf() {
        val svc = AgentInferenceService(ctx)
        svc.startFreshSession("Emulator_Warehouse_Bay_01")
        val sharp = ImageQualityReport(1280, 960, 140.0, 0.01, 128.0)

        // 1. Bleach + HCl -> FATAL block
        val d1 = svc.inspectVerifiedExtraction(
            rawJsonOutput = AgentInferenceService.OFFLINE_BENCHMARK_PRESETS[0].simulatedVlmJson,
            quality = sharp,
            note = "Step1 Bleach+HCl",
        )
        assertEquals(AgentPhase.REMEDIATION_REQUIRED, d1.phase)
        assertTrue(d1.findings.any { it.severity == Severity.FATAL })

        // 2. CAS check-digit error -> fail closed to native close-up / macro tool
        val d2 = svc.inspectVerifiedExtraction(
            rawJsonOutput = AgentInferenceService.OFFLINE_BENCHMARK_PRESETS[1].simulatedVlmJson,
            quality = sharp,
            note = "Step2 Bad CAS 7664-93-8",
        )
        assertEquals(AgentPhase.NEEDS_MACRO_RECAPTURE, d2.phase)
        assertEquals(RecommendedTool.REQUEST_NATIVE_MACRO, d2.tool)

        // 3. Remediated -> PASS_SEALABLE
        val d3 = svc.inspectVerifiedExtraction(
            rawJsonOutput = AgentInferenceService.OFFLINE_BENCHMARK_PRESETS[3].simulatedVlmJson,
            quality = sharp,
            note = "Step3 Remediated Acetone Only",
        )
        assertEquals(AgentPhase.PASS_SEALABLE, d3.phase)
        assertTrue(d3.canSealReport)
        assertTrue(EvidenceChain.verify(svc.evidenceChain))

        // Export genuine Android PDF & assert magic header
        val thumb = Bitmap.createBitmap(200, 150, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.DKGRAY) }
        val pdfFile = CompliancePdfExporter.export(
            context = ctx,
            siteLabel = "E2E 验证库房",
            modelId = "MiniCPM-V-4.7-1B",
            decisions = svc.decisionHistory,
            chain = svc.evidenceChain,
            lastBitmap = thumb,
        )
        assertTrue(pdfFile.exists() && pdfFile.length() > 1500)
        val header = ByteArray(5)
        FileInputStream(pdfFile).use { it.read(header) }
        assertEquals("%PDF-", String(header))

        val csvFile = ComplianceCsvExporter.export(
            context = ctx,
            siteLabel = "E2E 验证库房",
            modelId = "MiniCPM-V-4.7-1B",
            decisions = svc.decisionHistory,
            chain = svc.evidenceChain,
        )
        assertTrue(csvFile.exists() && csvFile.length() > 250)
        val bom = ByteArray(3)
        FileInputStream(csvFile).use { it.read(bom) }
        assertEquals(0xEF.toByte(), bom[0])
        assertEquals(0xBB.toByte(), bom[1])
        assertEquals(0xBF.toByte(), bom[2])
    }

    @Test
    fun test05_realMiniCpmV47MacroFlowOnArm64() = runBlocking {
        val requireReal = InstrumentationRegistry.getArguments().getString("requireRealModels") == "true"
        val resolvedV47 = ModelRegistry.resolve(ctx, ModelRegistry.SCENE_V47_1B)
        if (!resolvedV47.ready) {
            if (requireReal) error("requireRealModels=true but V4.7 1B model missing")
            return@runBlocking
        }

        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val svc = AgentInferenceService(ctx)
        svc.startFreshSession("ARM64_Android_Real_V47_E2E")

        // 1. Real blurred bottle image must fail optical gate BEFORE VLM is even invoked
        val blurryBmp = testAssets.open("case2_blurry_frame.jpg").use { BitmapFactory.decodeStream(it) }
        val gatedDecision = svc.inspectBitmapWithRealVlm(blurryBmp, "BlurryPrecheck", sliceCap = 1)
        assertEquals(AgentPhase.NEEDS_MACRO_RECAPTURE, gatedDecision.phase)
        assertEquals(RecommendedTool.REQUEST_NATIVE_MACRO, gatedDecision.tool)
        assertEquals(0L, gatedDecision.inferenceMillis)

        // 2. Real MiniCPM-V 4.7 1B JNI overview pass on wide tray (`case1_bleach_acid_tray.jpg`, sliceCap=1)
        val trayBmp = testAssets.open("case1_bleach_acid_tray.jpg").use { BitmapFactory.decodeStream(it) }
        val overviewDecision = svc.inspectBitmapWithRealVlm(trayBmp, "Arm64RealBleachAcidTray", sliceCap = 1)
        val rssAfterVlm = svc.bridge.getRssMb()
        Log.i(
            "CHEMPAIR_E2E",
            "REAL_V47_OVERVIEW phase=${overviewDecision.phase} ms=${overviewDecision.inferenceMillis} rssMb=$rssAfterVlm raw=${overviewDecision.modelRawOutput.replace('\n', ' ')}",
        )
        assertTrue("Expected non-blank MiniCPM-V 4.7 1B output", overviewDecision.modelRawOutput.isNotBlank())
        assertTrue("Expected positive inference time", overviewDecision.inferenceMillis > 0)
        assertTrue(
            "Overview pass must block (FATAL) or fail-closed to macro recapture: ${overviewDecision.phase}",
            overviewDecision.phase == AgentPhase.REMEDIATION_REQUIRED ||
                overviewDecision.phase == AgentPhase.NEEDS_MACRO_RECAPTURE,
        )
        assertTrue(
            "Expected FATAL Bleach+HCl incompatibility finding: ${overviewDecision.findings}",
            overviewDecision.findings.any { it.severity == Severity.FATAL },
        )

        // 2b. Simulate user invoking close-up recapture on Bottle 2 (unclipped right bottle).
        // AgentInferenceService must merge the clarified Bottle 2 (7647-01-0 HCl) back into Bottle 1 (84 bleach)
        // from the wide overview session and trigger FATAL REMEDIATION_REQUIRED rather than falsely passing!
        if (overviewDecision.phase == AgentPhase.NEEDS_MACRO_RECAPTURE) {
            val startX = (trayBmp.width * 0.48f).toInt()
            val macroCrop = Bitmap.createBitmap(
                trayBmp,
                startX,
                0,
                trayBmp.width - startX,
                trayBmp.height,
            )
            val macroDecision = svc.inspectBitmapWithRealVlm(macroCrop, "Arm64MacroBottle2", sliceCap = 1)
            Log.i(
                "CHEMPAIR_E2E",
                "REAL_V47_MACRO phase=${macroDecision.phase} ms=${macroDecision.inferenceMillis} findings=${macroDecision.findings.size} obs=${macroDecision.observations}",
            )
            assertTrue(
                "Macro close-up on Bottle 2 must resolve valid CAS 7647-01-0 cleanly: ${macroDecision.modelRawOutput}",
                macroDecision.observations.any { it.rawCasCandidate == "7647-01-0" && it.casCheckPassed == true },
            )
            assertEquals(AgentPhase.REMEDIATION_REQUIRED, macroDecision.phase)
            assertFalse(macroDecision.canSealReport)
            assertTrue(
                "Merged overview+macro tray must catch FATAL Bleach+HCl chlorine hazard: ${macroDecision.findings}",
                macroDecision.findings.any { it.severity == Severity.FATAL && it.reactionOrHazard.contains("氯气") },
            )
        }
        svc.bridge.unloadCurrentModel()
    }

    @Test
    fun test06_realMiniCpmOcr10AndLayoutOnArm64() = runBlocking {
        val requireReal = InstrumentationRegistry.getArguments().getString("requireRealModels") == "true"
        val resolvedOcr = ModelRegistry.resolve(ctx, ModelRegistry.OCR_1_0)
        if (!resolvedOcr.ready) {
            if (requireReal) error("requireRealModels=true but MiniCPM-OCR 1.0 model missing")
            return@runBlocking
        }

        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val svc = AgentInferenceService(ctx)
        svc.startFreshSession("ARM64_Android_Real_OCR_E2E")

        val sdsBmp = testAssets.open("case4_sds_section10.jpg").use { BitmapFactory.decodeStream(it) }
        val (sdsEntry, markdown) = svc.compileSdsFromBitmap(sdsBmp) { status ->
            Log.i("CHEMPAIR_E2E", "OCR status: $status")
        }
        val rssAfterOcr = svc.bridge.getRssMb()
        Log.i(
            "CHEMPAIR_E2E",
            "REAL_OCR cas=${sdsEntry.cas} incompat=${sdsEntry.section10Incompatibles} rssMb=$rssAfterOcr mdLen=${markdown.length} md=${markdown.replace('\n', ' ')}",
        )
        assertTrue("Expected OCR markdown output", markdown.isNotBlank())
        assertTrue(
            "Expected SDS Section 10 extraction to capture CAS or acid incompatibility: $markdown",
            sdsEntry.cas == "7681-52-9" || markdown.contains("7681-52-9") || sdsEntry.section10Incompatibles.isNotEmpty(),
        )
        svc.ruleDb.deleteSds(sdsEntry.id)
    }

    @Test
    fun test07_uiMainAndInspectionActivitiesE2E() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.tvAppTitle)).check(matches(isDisplayed()))
            onView(withId(R.id.btnRunQuickSelfTest)).perform(click())
            val deadline = System.currentTimeMillis() + 8000L
            var passed = false
            while (System.currentTimeMillis() < deadline) {
                val ok = runCatching {
                    onView(withId(R.id.tvQuickSelfTestResult)).check(matches(withText(containsString("ALL PASSED"))))
                }.isSuccess
                if (ok) {
                    passed = true
                    break
                }
                Thread.sleep(150)
            }
            assertTrue("Expected self-test result to show ALL PASSED within 8s", passed)
            onView(withId(R.id.btnStartInspection)).perform(click())
        }
        ActivityScenario.launch(InspectionActivity::class.java).use {
            onView(withId(R.id.btnNativeMacro)).check(matches(isDisplayed()))
            onView(withId(R.id.btnRunOfflinePreset)).perform(click())
            onView(withText(containsString("场景A: 地下保洁库 84消毒液+洁厕灵(盐酸)"))).perform(click())
            val deadline = System.currentTimeMillis() + 5000L
            var matched = false
            while (System.currentTimeMillis() < deadline) {
                val ok = runCatching {
                    onView(withId(R.id.tvVerdictBadge)).check(matches(withText(containsString("REMEDIATION_REQUIRED"))))
                }.isSuccess
                if (ok) {
                    matched = true
                    break
                }
                Thread.sleep(100)
            }
            assertTrue("Expected InspectionActivity verdict to show REMEDIATION_REQUIRED", matched)
        }
    }
}
