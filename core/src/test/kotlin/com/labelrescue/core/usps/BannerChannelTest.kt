package com.labelrescue.core.usps

import com.labelrescue.core.candidates.StructurePrior
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerChannelTest {
    @Test
    fun evsBannerMeansChannel92() {
        // Banner spellings as OCR returned them on the user's eVS labels.
        for (t in listOf("USPS TRACKING #eVS", "USPS TRACKING # EVS", "USPS TRACKING #e-VS", "USPS TRACKING #-VS", "USPS TRACKING #VS", "USPS TRACKING #e VS"))
            assertEquals(t, "92", ServiceHints.bannerChannel("SHIP TO:\n$t\n9261 2909"))
    }

    @Test
    fun otherBannersSayNothing() {
        for (t in listOf("USPS TRACKING #", "USPS TRACKING # HAZMAT", "USPS SIGNATURE TRACKING #", "TRACKING #: 1Z 3Y5", "USPS TRACKING #\nVSA LLC"))
            assertNull(t, ServiceHints.bannerChannel(t))
    }

    @Test
    fun priorFavours92OnEvsLabels() {
        val f = TrackingFormat.IMPB_22
        val p = StructurePrior(bannerChannel = "92")
        assertTrue(p.logPrior("9261290981590581324003", f) > p.logPrior("9461290981590581324003", f) + 4)
    }
}
