package com.labelrescue.core.ups

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpsDropFillTest {
    private val full = UpsNumber.withCheckDigit("1Z22X54J03" + "1234567")!!
    private val shippers = setOf("22X54J")

    @Test fun `a character lost in the shipper number is put back`() {
        val raw = full.removeRange(4, 5)
        assertEquals(17, raw.length)
        assertTrue(full in UpsNumber.dropFill(raw, shippers))
    }

    @Test fun `an unknown shipper gives nothing`() {
        assertTrue(UpsNumber.dropFill(full.removeRange(4, 5), setOf("ABC123")).isEmpty())
    }

    @Test fun `a whole number or a wrong length gives nothing`() {
        assertTrue(UpsNumber.dropFill(full, shippers).isEmpty())
        assertTrue(UpsNumber.dropFill(full.take(15), shippers).isEmpty())
    }

    @Test fun `a label line one character short is filled, a whole line is left alone`() {
        // UPS card photo 0039: the J touching the box line was read as nothing.
        val text = "TRACKING #:1Z22X 54 YW 8374 7209\nTRACKING #: 1Z 22X54 YW 8374 7209\nUPS GROUND SAVER"
        assertEquals(mapOf("1Z22X54JYW83747209" to 2), UpsNumber.findDropped(text, setOf("22X54J")))
        assertTrue(UpsNumber.findDropped("TRACKING #: 1Z 22X 54J YW 8374 7209", setOf("22X54J")).isEmpty())
        assertTrue(UpsNumber.findDropped(text, setOf("ABC123")).isEmpty())
    }
}
