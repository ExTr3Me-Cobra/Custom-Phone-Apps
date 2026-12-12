package com.labelrescue.core.fusion

import com.labelrescue.core.barcode.BarcodeDecoder
import com.labelrescue.core.barcode.BarcodeKind
import com.labelrescue.core.barcode.BarcodeRead
import com.labelrescue.core.image.GrayImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Early website check (owner, Dec 12): a sure leading number is offered once, mid-scan; nothing below the bar is. */
class EarlyCheckTest {
    private val usps = "9234690275075500211709"
    private val frames = List(6) { GrayImage(200, 100).also { it.data.fill(-1) } }

    private fun offers(decoder: BarcodeDecoder): List<Pair<String, Double>> {
        val got = java.util.Collections.synchronizedList(ArrayList<Pair<String, Double>>())
        RecoveryPipeline(listOf(decoder), null).run(frames, RecoveryPipeline.Options(earlyStop = true, timeBudgetMs = 5_000,
            onLeader = { l -> l.numbers.zip(l.confidences).forEach { got += it } }))
        return got
    }

    @Test fun barcodeReadOnceIsOfferedOnce() {
        val calls = AtomicInteger()
        // One USPS read only (the audit frame): no second read confirms it, so the scan goes on; the number is offered.
        val got = offers(BarcodeDecoder { if (calls.getAndIncrement() == 0) listOf(BarcodeRead(BarcodeKind.CODE_128, "420" + "12345" + "\u001D" + usps, "a")) else emptyList() })
        assertEquals(listOf(usps), got.map { it.first })
        assertTrue(got.all { it.second >= 0.999 })
    }

    @Test fun nothingReadNothingOffered() {
        assertEquals(emptyList<Pair<String, Double>>(), offers(BarcodeDecoder { emptyList() }))
    }
}
