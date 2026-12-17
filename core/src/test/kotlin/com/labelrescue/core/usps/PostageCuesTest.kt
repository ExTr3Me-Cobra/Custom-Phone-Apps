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
        assertEquals(listOf("IMI", "EasyPost"), names("Ceasypost\nUS POSTAGE PAID IMI"))
        for (t in listOf("USPS TRACKING #eVS", "USPS TRACKING # EVS", "USPS TRACKING #e-VS", "USPS TRACKING #-VS", "USPS TRACKING #VS", "PERMIT NO #\neVS"))
            assertEquals(t, listOf("eVS, not Amazon"), names(t))
        assertEquals(listOf("Amazon"), names("U.S. POSTAGE PAID AFS eVS\nUSPS TRACKING # eVS"))
        assertEquals(listOf("Amazon"), names("5 HCAFST1\nUSPS TRACKING #eVS\nBIOS5\n10525"))
        assertEquals(listOf("USPS Ship"), names("USPS TRACKING # USPS Ship"))
        assertEquals(listOf("plain USPS TRACKING #"), names("USPS GROUND ADVANTAGE\nUSPS TRACKING #\n9400 1362"))
        // The banner word on its own line still counts as a banner word, not a plain banner.
        assertEquals(listOf("USPS Ship"), names("USPS TRACKING #\nUSPS Ship"))
        for (t in listOf("USPS TRACKING # HAZMAT", "1 EVERGREEN AVE\nDEVS LLC"))
            assertTrue(t, names(t).isEmpty())
    }

    /** Signs no UPS label has carried rule UPS out; signs UPS labels do carry (or too few labels) don't. */
    @Test fun notUpsSigns() {
        assertEquals("Vinted", PostageCues.notUps("SHIP TO:\nID # 12220835 3b72\nVinted.com")?.name)
        assertTrue(PostageCues.notUps("US POSTAGE PAID IMI\neasypost") != null)
        assertNull(PostageCues.notUps("UPS GROUND SAVER\nUSPS TRACKING # eVS"))
        assertNull(PostageCues.notUps("Amazon Fulfillment Services\nUSPS TRACKING # eVS"))
        assertNull(PostageCues.notUps("USPS TRACKING # USPS Ship"))
        // Every cue that rules UPS out was never seen on a 92 label, on at least NOT_UPS_MIN labels.
        for (c in PostageCues.CUES) if ("92" in c.counts) assertNull(c.name, PostageCues.notUps(c.name).takeIf { it?.name == c.name })
    }

    @Test fun weightFollowsTheCounts() {
        val evs = PostageCues.found("USPS TRACKING #eVS")
        assertEquals("92", PostageCues.likelyChannel(evs))
        // Amazon + eVS: leans 93, but Amazon via UPS SurePost starts 92 (Dec 11 export: 3 of 28), so no longer settled.
        val amz = PostageCues.found("amazon\nUSPS TRACKING #eVS")
        assertTrue(PostageCues.logRatio("93", amz) > PostageCues.logRatio("92", amz))
        assertNull(PostageCues.likelyChannel(amz))
        // USPS Ship: 92 or 93, never 94.
        val ship = PostageCues.found("USPS TRACKING # USPS Ship")
        assertTrue(PostageCues.logRatio("94", ship) < -3)
        assertNull(PostageCues.likelyChannel(ship))
        assertEquals("94", PostageCues.likelyChannel(PostageCues.found("US POSTAGE PAID IMI\nCommercial\n15.9 OZ ZONE 8\nUSPS TRACKING #")))
        // Commercial (16 of 16) weighs more than Stamps.com (1 of 1).
        assertTrue(PostageCues.logRatio("92", PostageCues.found("Commercial")) < PostageCues.logRatio("92", PostageCues.found("stamps.com")) - 1)
        assertTrue(PostageCues.found("paypal pirate ship").isEmpty())
        // Retail counter label, its banner read without the ®.
        // Only 2 retail labels so far: 95 comes out well ahead, but not yet settled (90%).
        val retail = PostageCues.found("UNITED STATES POSTAL SERVICE Retail\nUS POSTAGE PAID\n$13.05\nUSPS TRACKING #")
        assertEquals(listOf("Retail"), retail.map { it.name })
        for (ch in listOf("92", "93", "94")) assertTrue(ch, PostageCues.logRatio("95", retail) > PostageCues.logRatio(ch, retail) + 4)
        assertTrue(PostageCues.logRatio("95", evs) <= 0.0)
    }

    @Test fun priorUsesThem() {
        val p = StructurePrior(postage = PostageCues.found("easypost"))
        val f = TrackingFormat.IMPB_22
        assertTrue(p.logPrior("9400136208000316579783", f) > p.logPrior("9300136208000316579783", f) + 2)
    }

    @Test fun shipperStarts() {
        val amazon = PostageCues.found("AMAZON FULFILLMENT SERVICES\nUSPS TRACKING # eVS")
        val p = StructurePrior(postage = amazon)
        val f = TrackingFormat.IMPB_22
        assertTrue(p.logPrior("9361289684071042579041", f) > p.logPrior("9361555555071042579041", f) + 2)
        assertTrue(p.suggestions(f).any { it[0] == '9' && it[11] == '7' })
    }
}
