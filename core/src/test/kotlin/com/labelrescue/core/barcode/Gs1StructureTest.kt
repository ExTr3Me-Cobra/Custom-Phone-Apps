package com.labelrescue.core.barcode

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Gs1StructureTest {
    private fun firstTrackingSlot(s: Gs1Structure) =
        s.slots.indexOfFirst { it is Gs1Structure.Slot.Pair && it.digitIndex == s.routingDigits }

    @Test
    fun `22 and 26 digit numbers must start 91 to 95`() {
        // Export 1204, scan 160533: a torn "420 ZIP + 26" barcode was taken as a bare 26-digit
        // number starting "4200564...". Every confirmed 22/26-digit number starts 92-95.
        for (s in Gs1Structure.ALL.filter { it.trackingDigits != 20 }) {
            val i = firstTrackingSlot(s)
            assertFalse("$s allowed 42", s.allows(i, 42))
            assertFalse("$s allowed 90", s.allows(i, 90))
            for (v in 91..95) assertTrue("$s refused $v", s.allows(i, v))
        }
    }

    @Test
    fun `20 digit and routing pairs are unaffected`() {
        for (s in Gs1Structure.ALL.filter { it.trackingDigits == 20 }) assertTrue(s.allows(firstTrackingSlot(s), 42))
        val routed = Gs1Structure.ALL.first { it.routingDigits == 8 && it.trackingDigits == 26 }
        // ZIP pair after "420x" stays free.
        val zip = routed.slots.indexOfFirst { it is Gs1Structure.Slot.Pair && it.digitIndex == 4 }
        assertTrue(routed.allows(zip, 7))
    }
}
