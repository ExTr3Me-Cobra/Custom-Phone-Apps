package com.labelrescue.core.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedSummaryTest {
    private fun entry(id: String, s: Double, path: String, stages: String?) =
        "=== Scan $id · now\napp 1.2.3 · Pixel · Android 15 · models: x\nframes 14 · variants 3 · OCR reads 9 · ${s}s\nscan path: $path\n" +
            (stages?.let { SpeedSummary.STAGES_PREFIX + it + "\n" } ?: "") + "REAL NUMBER (fill in): ___\n"

    @Test fun summarizes() {
        val r = entry("a", 10.0, "full decode", "barcode decoders 4.0 s, text reading 1.0 s") + "\n" +
            entry("b", 80.0, "barcode rescue + text", "text reading (2nd) 50.0 s, barcode decoders 6.0 s") + "\n" +
            entry("c", 20.0, "full decode", null)
        val t = SpeedSummary.summarize(r)!!
        assertTrue(t, t.contains("app 1.2.3: 3 scans, median 20.0 s, slowest 80.0 s"))
        assertTrue(t, t.contains("full decode: 2, 15.0, 20.0"))
        assertTrue(t, t.contains("text reading (2nd): 82%, 50.0, 50.0"))
        assertTrue(t, t.contains("barcode decoders: 16%, 5.0, 6.0"))
        assertTrue(t, t.contains("over 60 s: 1 (barcode rescue + text 1)"))
        assertEquals(1, Regex("by stage over 2 timed scans").findAll(t).count())
    }

    @Test fun emptyReport() = assertNull(SpeedSummary.summarize("nothing"))
}
