package com.labelrescue.core.fusion

import com.labelrescue.core.candidates.SlotDist
import com.labelrescue.core.usps.TrackingFormat
import org.junit.Assert.assertEquals
import org.junit.Test

/** Label 0164 (Dec 12): UPS Mail Innovations text, but a 22-digit number read clearly in every frame. */
class GroundSaverFormatTest {
    private fun read(n: String, frame: Int) =
        Observation(Source.OCR, TrackingFormat.IMPB_22, n.map { SlotDist.known(it) }, 0.95, frame, "gray")

    @Test fun clearWhole22BeatsTheUpsBoost() {
        val obs = listOf(read("9261290310477211261697", 0), read("9261290310477211261697", 7))
        assertEquals(TrackingFormat.IMPB_22, Fusion.chooseFormat(obs, emptyList(), groundSaver = true))
    }

    @Test fun oneReadOrBadCheckDigitKeepsTheBoost() {
        assertEquals(TrackingFormat.IMPB_26, Fusion.chooseFormat(listOf(read("9261290310477211261697", 0)), emptyList(), groundSaver = true))
        val bad = listOf(read("9261290310477211261698", 0), read("9261290310477211261698", 1))
        assertEquals(TrackingFormat.IMPB_26, Fusion.chooseFormat(bad, emptyList(), groundSaver = true))
    }
}
