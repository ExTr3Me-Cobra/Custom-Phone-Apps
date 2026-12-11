package com.labelrescue.core.fusion

import com.labelrescue.core.candidates.SlotDist
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.usps.TrackingFormat
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** A digit no read boxed is placed between its boxed neighbours, not shown as a barcode strip. */
class LocationBetweenTest {
    private val f = TrackingFormat.IMPB_22
    private fun read(missing: Set<Int>, frame: Int = 0) = Observation(
        Source.OCR, f, List(f.length) { SlotDist.known('1') }, 1.0, frame, "gray",
        boxes = List(f.length) { i -> if (i in missing) null else IntRect(100 + 30 * i, 50, 124 + 30 * i, 90) },
        boxQuality = List(f.length) { 1.0 },
    )
    private val strip = Location(0, IntRect(0, 0, 10, 500), Source.BARCODE_PARTIAL)

    @Test fun missingDigitSitsBetweenItsNeighbours() {
        val locs = Fusion.locations(f, listOf(read(setOf(9))), null) { _, _ -> strip }
        val l = locs.getValue(9)
        assertTrue(l.estimated)
        assertEquals(Source.OCR, l.source)
        assertEquals(IntRect(370, 50, 394, 90), l.box)
        assertTrue(!locs.getValue(8).estimated)
    }

    @Test fun twoMissingInARowAreSpacedEvenly() {
        val l = Fusion.locations(f, listOf(read(setOf(9, 10))), null) { _, _ -> strip }
        assertEquals(IntRect(400, 50, 424, 90), l.getValue(10).box)
    }

    @Test fun aLongGapOrAnEdgeIsNotGuessed() {
        assertNull(Fusion.between(f, listOf(read(setOf(8, 9, 10, 11))), 9))
        assertNull(Fusion.between(f, listOf(read(setOf(0))), 0))
    }
}
