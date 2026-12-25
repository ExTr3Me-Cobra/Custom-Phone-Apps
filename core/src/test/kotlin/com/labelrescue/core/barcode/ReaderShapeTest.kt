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
        assertNull(ReaderShape.fit(GrayImage.filled(2440, 185, 200)))
        assertNull(ReaderShape.fit(GrayImage.filled(1400, 60, 200)))
        assertNull(ReaderShape.fit(GrayImage.filled(2187, 107, 200)))
        assertNull(ReaderShape.fit(GrayImage.filled(3060, 900, 200)))
    }

    @Test fun everyStripOnRecordIsFittedAndStillReads() {
        for (w in intArrayOf(1514, 2158, 2436, 3374, 3750, 3970, 4786, 4954, 5748)) {
            val f = ReaderShape.fit(strip(w)); assertNotNull("width $w", f)
            val img = f!!.image
            assertTrue("width $w -> ${img.width}", img.width <= ReaderShape.LONG)
            assertTrue("odd size ${img.width}x${img.height}", img.width % 2 == 0 && img.height % 2 == 0)
            assertTrue("width $w -> ${img.width}x${img.height}", img.width <= ReaderShape.ROOMY * img.height)
            assertTrue("width $w no longer reads", reads(img))
        }
    }

    @Test fun boxesComeBackInTheStripsOwnPixels() {
        val f = ReaderShape.fit(GrayImage.filled(4800, 60, 255))!!
        assertEquals(2400, f.image.width); assertEquals(300, f.image.height)
        assertEquals(IntRect(1000, 0, 3000, 60), f.back(IntRect(500, 120, 1500, 180)))
        assertEquals(IntRect(0, 0, 4800, 60), f.back(IntRect(-5, 0, 2400, 300)))
    }

    @Test fun uprightStripsToo() {
        val f = ReaderShape.fit(GrayImage.filled(60, 4800, 255))!!
        assertEquals(300, f.image.width); assertEquals(2400, f.image.height)
        assertEquals(IntRect(0, 1000, 60, 3000), f.back(IntRect(120, 500, 180, 1500)))
    }

    @Test fun aLongImageThatIsNotThinIsMadeSmallerAsAWhole() {
        val f = ReaderShape.fit(GrayImage.filled(4080, 1000, 255))!!
        assertEquals(3072, f.image.width); assertTrue(f.image.height in 752..754)
        assertEquals(IntRect(0, 0, 4080, 1000), f.back(IntRect(0, 0, f.image.width, f.image.height)))
    }
}
