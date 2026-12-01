package com.labelrescue.core.usps

import com.labelrescue.core.candidates.StructurePrior
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PostageCuesTest {
    private fun names(t: String) = PostageCues.found(t).map { it.name }

    @Test fun readerTextFindsSigns() {
        // As the app's text reader read real labels.
        assertEquals(listOf("Click-N-Ship"), names("UNSTEPSEAVE.\nClick-N-Ship@\nusps.com"))
        assertEquals(listOf("EasyPost", "IMI"), names("Ceasypost\nUS POSTAGE PAID IMI"))
        for (t in listOf("USPS TRACKING #eVS", "USPS TRACKING # EVS", "USPS TRACKING #e-VS", "USPS TRACKING #-VS", "USPS TRACKING #VS", "PERMIT NO #\neVS"))
            assertEquals(t, listOf("eVS"), names(t))
        for (t in listOf("USPS TRACKING #", "USPS TRACKING # HAZMAT", "1 EVERGREEN AVE\nDEVS LLC", "USPS TRACKING #\nVSA LLC"))
            assertTrue(t, names(t).isEmpty())
    }

    @Test fun weightFollowsTheCounts() {
        val evs = PostageCues.found("USPS TRACKING #eVS")
        // eVS went with 92 and 93 alike: it rules out 94 but doesn't choose between 92 and 93.
        assertTrue(PostageCues.logRatio("94", evs) < -3)
        assertEquals(PostageCues.logRatio("92", evs), PostageCues.logRatio("93", evs), 0.1)
        assertNull(PostageCues.likelyChannel(evs))
        // eVS + Amazon: 93.
        assertEquals("93", PostageCues.likelyChannel(PostageCues.found("amazon\nUSPS TRACKING #eVS")))
        // Commercial (12 of 12 with 94) weighs more than Endicia (2 of 2).
        assertTrue(PostageCues.logRatio("92", PostageCues.found("Commercial")) < PostageCues.logRatio("92", PostageCues.found("endicia")) - 1)
        // Never-seen signs do nothing; never-seen channels are never raised.
        assertTrue(PostageCues.found("ePostage stamps.com").isEmpty())
        assertTrue(PostageCues.logRatio("95", evs) <= 0.0)
    }

    @Test fun priorUsesThem() {
        val p = StructurePrior(postage = PostageCues.found("easypost"))
        val f = TrackingFormat.IMPB_22
        assertTrue(p.logPrior("9400136208000316579783", f) > p.logPrior("9300136208000316579783", f) + 2)
    }
}
