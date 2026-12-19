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
}
