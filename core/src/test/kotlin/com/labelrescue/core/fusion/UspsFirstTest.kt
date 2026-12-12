package com.labelrescue.core.fusion

import com.labelrescue.core.barcode.BarcodeDecoder
import com.labelrescue.core.barcode.BarcodeKind
import com.labelrescue.core.barcode.BarcodeRead
import com.labelrescue.core.image.GrayImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** User mode, a USPS label with a UPS sticker: a readable USPS barcode wins over the UPS stop (owner, Dec 12). */
class UspsFirstTest {
    private val usps = "9234690275075500211709"
    private val ups = "1Z410E7W0392751591"
    private val frames = List(6) { GrayImage(200, 100).also { it.data.fill(-1) } }

    private fun run(decoders: List<BarcodeDecoder>) =
        RecoveryPipeline(decoders, null).run(frames, RecoveryPipeline.Options(stopOnUps = true, earlyStop = true, giveUpWhenEmpty = true, timeBudgetMs = 5_000))

    @Test fun uspsBeatsUpsInTheSameFrames() {
        // Both barcodes in every frame, UPS listed first (it used to win: two UPS reads before the USPS read was confirmed).
        val out = run(listOf(BarcodeDecoder { listOf(BarcodeRead(BarcodeKind.CODE_128, ups, "a"), BarcodeRead(BarcodeKind.CODE_128, "420" + "12345" + "\u001D" + usps, "a")) }))
        assertEquals(usps, out.fullDecode?.tracking)
    }

    @Test fun upsOnlyLabelStillStopsFast() {
        val out = run(listOf(BarcodeDecoder { listOf(BarcodeRead(BarcodeKind.CODE_128, ups, "a")) }))
        assertNull(out.fullDecode)
        assertTrue(out.ups.any { it.tracking == ups })
    }
}
