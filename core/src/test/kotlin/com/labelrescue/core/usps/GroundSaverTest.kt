package com.labelrescue.core.usps

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class GroundSaverTest {
    private val start = GroundSaver.STARTS.first()
    private val shipper = GroundSaver.SHIPPERS.entries.first()

    @Test fun fixedDigitsLeanOnlyOnGroundSaverNumbers() {
        val good = start + "012345678"
        assertEquals(26, good.length)
        val bad15 = good.substring(0, 14) + "3" + good.substring(15)
        assertTrue(GroundSaver.logPrior(good, emptyList()) > GroundSaver.logPrior(bad15, emptyList()))
        assertEquals(0.0, GroundSaver.logPrior("9400136208000312293331", emptyList()), 0.0)
        assertEquals(0.0, GroundSaver.logPrior("92001903925896002789500000", emptyList()), 0.0)
    }

    @Test fun shipperNamesTheStart() {
        assertEquals(shipper.value, GroundSaver.startFor(listOf(shipper.key)))
        assertNull(GroundSaver.startFor(listOf("ZZZZZZ")))
        val right = shipper.value + "012345678"
        val other = GroundSaver.STARTS.first { it != shipper.value } + "012345678"
        assertTrue(GroundSaver.logPrior(right, listOf(shipper.key)) > GroundSaver.logPrior(other, listOf(shipper.key)))
        assertEquals(listOf(shipper.value), GroundSaver.suggestions(listOf(shipper.key), true))
    }

    @Test fun everyStartKeepsTheFixedDigits() {
        for (s in GroundSaver.STARTS + GroundSaver.SHIPPERS.values) { assertEquals(17, s.length); assertEquals('5', s[14]); assertTrue(s[15] in "4578") }
    }
}
