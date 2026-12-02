package com.labelrescue.core.usps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LayoutFamilyTest {
    @Test
    fun upsGroundSaverIsOneFamilyWhateverTheMailerId() {
        assertEquals(LayoutFamily.UPS_MAIL_INNOVATIONS, LayoutFamily.of("92612903767162541400083545"))
        assertEquals(LayoutFamily.UPS_MAIL_INNOVATIONS, LayoutFamily.of("92612901003027000000000000".dropLast(1) + "0"))
    }

    @Test
    fun easyPostsTwoIdsAreOneFamily() {
        assertEquals(LayoutFamily.EASYPOST, LayoutFamily.of("9400136208000312293331"))
        assertEquals(LayoutFamily.EASYPOST, LayoutFamily.ofMailer("208122"))
        assertEquals(LayoutFamily.ENDICIA, LayoutFamily.ofMailer("899563"))
        assertEquals(LayoutFamily.PITNEY_BOWES, LayoutFamily.ofMailer("106245"))
    }

    @Test
    fun otherShippersKeepTheirMailerId() {
        val amazon = LayoutFamily.of("9361289684070000000000")
        assertEquals("896840", amazon)
        assertNotEquals(LayoutFamily.EASYPOST, LayoutFamily.of("9581713762416335986820"))
    }

    @Test
    fun oldLearnedPositionsWithRawIdsGroupByFamily() {
        val s = listOf("208000", "208122").flatMap { id -> List(5) { LayoutSample(LayoutSample.Target.USPS, LayoutSample.Anchor.NUMBER, 0.0, 1.0, -8.0, -1.0, id) } }
        assertEquals(LearnedLayout.PER_SHIPPER, LearnedLayout(s).size)
    }
}
