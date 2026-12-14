package com.labelrescue.core.barcode

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.synth.Synth
import com.labelrescue.core.usps.ImpbParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class BarStraightenerTest {
    private val truth = "9434650106151175671291"
    private val bc = Synth.renderBarcode(Code128.impbValues(truth, null), 3.0, height = 160)

    /** The barcode with each row shifted sideways by [dx] (bars bent, sheared or waved). */
    private fun warp(dx: (Int) -> Double): GrayImage {
        val pad = 40
        val out = GrayImage.filled(bc.width + 2 * pad, bc.height, 235)
        for (y in 0 until bc.height) for (x in 0 until out.width) {
            val sx = x - pad - dx(y); val x0 = sx.toInt()
            if (sx >= 0 && x0 < bc.width - 1) { val f = sx - x0; out[x, y] = (bc[x0, y] * (1 - f) + bc[x0 + 1, y] * f).roundToInt() }
        }
        return out
    }

    private fun reads(img: GrayImage) = ZxingDecoder().decode(img).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } }
    private fun straightReads(img: GrayImage): Boolean { val s = BarStraightener.straighten(img); assertNotNull(s); return reads(s!!.image) }

    @Test fun plainBarcodeStillReads() = assertTrue(straightReads(warp { 0.0 }))

    @Test fun slantedBars() = assertTrue(straightReads(warp { y -> 0.2 * (y - 80) }))

    @Test fun slantedBarsWithCrossScratchesNoCleanRow() {
        // Bars leaning, plus thin scratches running across them at a steep angle: every row has gaps, so no
        // straight scan line crosses all bars, but each bar keeps most of its ink along its own length.
        val img = warp { y -> 0.15 * (y - 80) }
        for (x0 in -200 until img.width step 25) for (y in 0 until img.height) {
            val x = x0 + (y * 1.6).roundToInt()
            for (dx in 0..0) if (x + dx in 0 until img.width) img[x + dx, y] = 235
        }
        assertFalse(reads(img))
        assertTrue(straightReads(img))
    }

    @Test fun spotsAndScratchesDropOut() {
        val img = warp { y -> 0.1 * (y - 80) }
        val rnd = Random(7)
        repeat(40) { // dark blots
            val cx = rnd.nextInt(img.width); val cy = rnd.nextInt(img.height); val r = 4 + rnd.nextInt(6)
            for (y in cy - r..cy + r) for (x in cx - r..cx + r) if (x in 0 until img.width && y in 0 until img.height) img[x, y] = 20
        }
        for (y in listOf(50, 51, 52, 110, 111)) for (x in 0 until img.width) img[x, y] = 235 // white scratches
        assertTrue(straightReads(img))
    }

    @Test fun blankOrTinyGivesNothing() {
        assertFalse(BarStraightener.straighten(GrayImage.filled(300, 100, 200)) != null)
        assertFalse(BarStraightener.straighten(GrayImage.filled(20, 8, 0)) != null)
    }
}
