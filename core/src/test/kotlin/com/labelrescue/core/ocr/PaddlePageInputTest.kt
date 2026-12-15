package com.labelrescue.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

/** The detector input lookup table must hold exactly the per-pixel formula's floats. */
class PaddlePageInputTest {
    @Test
    fun lutMatchesFormula() {
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (g in 0 until 256) for (c in 0 until 3) {
            val v = g / 255f
            assertEquals((v - mean[c]) / std[c], PaddlePage.LUT[g * 3 + c], 0f)
        }
    }
}
