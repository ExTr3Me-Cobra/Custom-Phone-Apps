package com.labelrescue.core.usps

import com.labelrescue.core.barcode.BarcodeKind
import com.labelrescue.core.barcode.BarcodeRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveConfirmTest {
    private val usps = "9234690275075500211709"
    private fun c128(t: String) = listOf(BarcodeRead(BarcodeKind.CODE_128, "42012345\u001D$t", "ML Kit"))

    @Test fun code128NeedsTwoFrames() {
        val c = LiveConfirm()
        assertNull(c.feed(c128(usps), 1, 0))
        assertNull(c.feed(c128(usps), 1, 100)) // same frame again: not a confirmation
        assertEquals(usps, c.feed(c128(usps), 2, 400))
    }

    @Test fun readsTooFarApartDontCount() {
        val c = LiveConfirm(windowMs = 3_000)
        assertNull(c.feed(c128(usps), 1, 0))
        assertNull(c.feed(c128(usps), 2, 5_000))
    }

    @Test fun badCheckDigitAndUpsNeverConfirm() {
        val c = LiveConfirm()
        val bad = usps.dropLast(1) + ((usps.last() - '0' + 1) % 10)
        assertNull(c.feed(c128(bad), 1, 0)); assertNull(c.feed(c128(bad), 2, 10))
        val ups = listOf(BarcodeRead(BarcodeKind.CODE_128, "1Z410E7W0392751591", "ML Kit"))
        assertNull(c.feed(ups, 1, 0)); assertNull(c.feed(ups, 2, 10))
    }

    @Test fun dataMatrixOnce() {
        assertEquals(usps, LiveConfirm().feed(listOf(BarcodeRead(BarcodeKind.DATA_MATRIX, "42012345\u001D$usps", "ML Kit")), 1, 0))
    }
}
