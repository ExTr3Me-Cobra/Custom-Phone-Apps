package com.labelrescue.core.usps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MisreadPayloadTest {
    /** A damaged barcode ML Kit decoded wrongly on a phone: check digit valid by chance, starts with 86. */
    @Test fun misreadStartingWith86IsNotAUspsNumber() {
        assertTrue(ImpbParser.extractFromPayload("]C14203060579558605185905000305029428").isEmpty())
    }

    @Test fun theRealNumberStillParses() {
        val p = ImpbParser.extractFromPayload("]C1420306057955\u001D9400136208000305029428")
        assertEquals(listOf("9400136208000305029428"), p.map { it.tracking })
    }
}
