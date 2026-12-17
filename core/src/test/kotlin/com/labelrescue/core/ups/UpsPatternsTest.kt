package com.labelrescue.core.ups

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class UpsPatternsTest {
    private fun withCheck(body: String): String {
        var sum = 0
        for (i in 0 until 15) sum += UpsNumber.charValue(body[i]) * (if (i % 2 == 1) 2 else 1)
        return "1Z" + body + ((10 - sum % 10) % 10)
    }

    @Test fun twinsShareTheCheckDigit() {
        val t = withCheck("22X54JYW1234567")
        assertTrue(UpsPatterns.twins(t).all { UpsNumber.isValid(it) })
        assertTrue(UpsNumber.isValid(t.replace("54J", "54Y")))
    }

    @Test fun knownShipperWinsTheBlindSpot() {
        val right = withCheck("22X54JYW1234567")
        val read = right.replace("54J", "54Y")
        assertEquals(listOf(right), UpsNumber.find(read, "ocr", allowCorrection = true).map { it.tracking })
        val right2 = withCheck("Y8F962YN7654321")
        val read2 = right2.replace("Y8F", "YBF")
        val found = UpsNumber.find(read2, "ocr", allowCorrection = true).single()
        assertEquals(right2, found.tracking)
        assertTrue(found.corrected)
    }

    @Test fun packageLetterTurnsDigit() {
        val right = withCheck("A1B2C3YW1550000")   // package position 12 (1-based) is doubled
        val read = right.substring(0, 11) + 'S' + right.substring(12)
        assertTrue(UpsNumber.isValid(read))
        assertEquals(right, UpsPatterns.prefer(read))
    }

    @Test fun barcodeReadsAreNotChanged() {
        val read = withCheck("22X54JYW1234567").replace("54J", "54Y")
        assertEquals(listOf(read), UpsNumber.find(read, "barcode").map { it.tracking })
    }

    @Test fun handoffServices() {
        assertTrue(UpsNumber(withCheck("ABC123YN1234567"), "t").isUspsHandoff)
        assertTrue(UpsNumber(withCheck("ABC123YP1234567"), "t").isUspsHandoff)
    }

    /** J and 1 have the same check-digit value at every position: the known shipper wins (Dec 17, exam 0159). */
    @Test fun sameValueLookAlikeGoesToTheKnownShipper() {
        val right = (0..9).map { "1Z22X54JYW8119447$it" }.first { UpsNumber.isValid(it) }
        val read = right.replace("22X54J", "22X541")
        assertTrue(UpsNumber.isValid(read))
        assertEquals(right, UpsPatterns.prefer(read))
    }
}
