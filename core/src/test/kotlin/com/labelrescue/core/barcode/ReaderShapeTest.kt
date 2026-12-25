package com.labelrescue.core.barcode

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.synth.Synth
import com.labelrescue.core.usps.ImpbParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reader Shape Guard: the strips that ended ML Kit's barcode library must leave here in an ordinary photo's shape, still readable. */
import kotlin.math.max
import kotlin.math.min

class ReaderShapeTest {
    private val truth = "9434650106151175671291"
    private fun reads(img: GrayImage) = ZxingDecoder().decode(img).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } }

    /** A Bar Straightener copy as the phone made it: the widths on record (3,750 / 3,970 / 4,786 / 4,954 px), 60 px high. */
    private fun strip(width: Int): GrayImage {
        val bc = Synth.renderBarcode(Code128.impbValues(truth, null), 9.0, height = 160)
        val s = BarStraightener.straighten(bc)!!.image
        return s.scaled(width, 60)
    }

    @Test fun ordinaryShapesAreLeftAlone() {
        assertNull(ReaderShape.fit(GrayImage.filled(2304, 3072, 200)))
        assertNull(ReaderShape.fit(GrayImage.filled(2440, 400, 200)))
        assertNull(ReaderShape.fit(GrayImage.filled(3060, 900, 200)))
        assertNull(ReaderShape.fit(GrayImage.filled(640, 480, 200)))
    }

    @Test fun everyStripOnRecordIsStretchedAndStillReads() {
        for (w in intArrayOf(1514, 2158, 2436, 3374, 3750, 3970, 4786, 4954, 5748)) {
            val f = ReaderShape.fit(strip(w)); assertNotNull("width $w", f)
            val img = f!!.image
            assertEquals("width $w keeps its length", w + (w and 1), img.width)
            assertTrue("width $w -> ${img.width}x${img.height}", img.width <= ReaderShape.ROOMY * img.height)
            assertTrue("width $w no longer reads", reads(img))
        }
    }

    /** Whatever comes in, what goes to the reader is far inside the line the lab measured (42 to 1) and no side is under 32 px. */
    @Test fun nothingNearTheLineEverGoesToTheReader() {
        val rnd = java.util.Random(7)
        val sizes = ArrayList<Pair<Int, Int>>()
        for (h in intArrayOf(1, 2, 7, 16, 31, 32, 33, 60, 61, 90, 120, 200, 301)) for (w in intArrayOf(1, 31, 40, 640, 1344, 1400, 2436, 2600, 3970, 4954, 8000, 8001, 12000)) { sizes += w to h; sizes += h to w }
        repeat(400) { sizes += (1 + rnd.nextInt(9000)) to (1 + rnd.nextInt(if (it % 2 == 0) 120 else 3000)) }
        for ((w, h) in sizes) {
            val img = ReaderShape.fit(GrayImage.filled(w, h, 200))?.image
            val ow = img?.width ?: w; val oh = img?.height ?: h
            assertTrue("$w x $h -> $ow x $oh", max(ow, oh) <= (ReaderShape.ROOMY + 1) * min(ow, oh))
            assertTrue("$w x $h -> $ow x $oh", min(ow, oh) >= 32)
            assertTrue("$w x $h -> $ow x $oh", max(ow, oh) <= ReaderShape.LONG)
            assertTrue(ReaderShape.ROOMY + 1 < ReaderShape.ENDS_BEYOND / 4)
        }
    }

    @Test fun boxesComeBackInTheStripsOwnPixels() {
        val f = ReaderShape.fit(GrayImage.filled(4800, 60, 255))!!
        assertEquals(4800, f.image.width); assertEquals(600, f.image.height)
        assertEquals(IntRect(500, 12, 1500, 18), f.back(IntRect(500, 120, 1500, 180)))
        assertEquals(IntRect(0, 0, 4800, 60), f.back(IntRect(-5, 0, 4800, 600)))
    }

    @Test fun uprightStripsToo() {
        val f = ReaderShape.fit(GrayImage.filled(60, 4800, 255))!!
        assertEquals(600, f.image.width); assertEquals(4800, f.image.height)
        assertEquals(IntRect(12, 500, 18, 1500), f.back(IntRect(120, 500, 180, 1500)))
    }

    @Test fun aTinyImageGetsPaperAroundIt() {
        val f = ReaderShape.fit(GrayImage.filled(100, 20, 255))!!
        assertEquals(100, f.image.width); assertEquals(36, f.image.height)
        assertEquals(IntRect(10, 2, 50, 12), f.back(IntRect(10, 10, 50, 20)))
    }

    @Test fun aLongImageThatIsNotThinIsMadeSmallerAsAWhole() {
        val f = ReaderShape.fit(GrayImage.filled(4080, 1000, 255))!!
        assertEquals(3072, f.image.width); assertTrue(f.image.height in 752..754)
        assertEquals(IntRect(0, 0, 4080, 1000), f.back(IntRect(0, 0, f.image.width, f.image.height)))
    }
}
