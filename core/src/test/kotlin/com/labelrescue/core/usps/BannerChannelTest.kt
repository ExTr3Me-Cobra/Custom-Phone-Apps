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
            assertEquals(t, "92", ServiceHints.postageHint("SHIP TO:\n$t\n9261 2909")?.channel)
    }

    @Test
    fun otherBannersSayNothing() {
        for (t in listOf("USPS TRACKING #", "USPS TRACKING # HAZMAT", "USPS SIGNATURE TRACKING #", "TRACKING #: 1Z 3Y5", "USPS TRACKING #\nVSA LLC"))
            assertNull(t, ServiceHints.postageHint(t))
    }

    @Test
    fun priorFavours92OnEvsLabels() {
        val f = TrackingFormat.IMPB_22
        val p = StructurePrior(postage = ServiceHints.PostageHint("92", "eVS", true))
        assertTrue(p.logPrior("9261290981590581324003", f) > p.logPrior("9461290981590581324003", f) + 4)
    }

    @Test
    fun postageBoxAndVendors() {
        assertEquals("92", ServiceHints.postageHint("PARCEL SELECT\nU.S. POSTAGE PAID\nCOMPANY NAME\nPERMIT NO #\neVS")?.channel)
        assertEquals("93", ServiceHints.postageHint("PRIORITY MAIL\nUS POSTAGE PAID\nABC CO\nePostage")?.channel)
        assertEquals("93", ServiceHints.postageHint("USPS TRACKING # e-Postage")?.channel)
        for (v in listOf("Click-N-Ship", "Click N Ship", "stamps.com", "Endicia", "Pitney Bowes", "easypost", "PayPal", "eBay", "Pirate Ship")) {
            val h = ServiceHints.postageHint("USPS PRIORITY MAIL\n$v\nUSPS TRACKING #")
            assertEquals(v, "94", h?.channel)
            assertTrue(v, h?.strong == false)
        }
        // As the app's text reader read the logos on real Click-N-Ship and EasyPost labels.
        assertEquals("94", ServiceHints.postageHint("UNSTEPSEAVE.\nClick-N-Ship@\nusps.com")?.channel)
        assertEquals("94", ServiceHints.postageHint("Ceasypost\nUS POSTAGE PAID MI")?.channel)
        assertNull(ServiceHints.postageHint("1 EVERGREEN AVE\nDEVS LLC\nPOSTAGE DUE"))
    }
}
