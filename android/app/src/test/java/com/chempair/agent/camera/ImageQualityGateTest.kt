package com.chempair.agent.camera

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageQualityGateTest {

    @Test
    fun `sharp high contrast label passes quality gate`() {
        val w = 120
        val h = 120
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val darkStripe = ((x / 4 + y / 4) % 2 == 0)
                val v = if (darkStripe) 25 else 210
                pixels[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        val report = ImageQualityGate.analyzeArgb(pixels, w, h)
        assertTrue("Expected sharp frame to pass, got var=${report.blurVariance}", report.passed)
        assertFalse(report.isBlurry)
        assertFalse(report.isOverexposed)
        assertFalse(report.isTooDark)
    }

    @Test
    fun `uniform blurry image fails blur variance gate`() {
        val w = 120
        val h = 120
        val pixels = IntArray(w * h) { i ->
            val v = 120 + (i % 120) / 30
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val report = ImageQualityGate.analyzeArgb(pixels, w, h)
        assertFalse(report.passed)
        assertTrue("Expected blur gate trigger, got var=${report.blurVariance}", report.isBlurry)
    }

    @Test
    fun `glare blown out frame triggers overexposure check`() {
        val w = 100
        val h = 100
        val pixels = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        val report = ImageQualityGate.analyzeArgb(pixels, w, h)
        assertFalse(report.passed)
        assertTrue(report.isOverexposed)
    }

    @Test
    fun `pitch dark cabinet frame triggers dark check`() {
        val w = 100
        val h = 100
        val pixels = IntArray(w * h) { 0xFF0A0A0A.toInt() }
        val report = ImageQualityGate.analyzeArgb(pixels, w, h)
        assertFalse(report.passed)
        assertTrue(report.isTooDark)
    }
}
