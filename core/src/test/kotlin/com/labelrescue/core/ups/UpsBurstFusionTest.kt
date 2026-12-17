package com.labelrescue.core.ups

import org.junit.Assert.*
import org.junit.Test

class UpsBurstFusionTest {
    private val good = "1Z5R89390357567127"

    @Test fun votesOutSingleFrameErrors() {
        assertTrue(UpsNumber.isValid(good))
        val reads = listOf("1Z5R8939035756712Z", "1Z5R89390357S67127", "1Z5R8939O357567127", good)
        val r = UpsBurstFusion.fuse(reads)!!
        assertEquals(good, r.number); assertFalse(r.swapped)
    }

    @Test fun needsThreeReads() { assertNull(UpsBurstFusion.fuse(listOf(good, good))) }

    @Test fun noMajorityNoAnswer() {
        val reads = listOf(good, "1Z5R89390357567327", "1Z5R89390357567927")
        assertNull(UpsBurstFusion.fuse(reads))
    }

    @Test fun oneContestedSwap() {
        // Two of three frames read the 7th package digit as 9; the runner-up (7) is the only valid fix.
        val bad = good.substring(0, 16) + "9" + good.substring(17)
        val r = UpsBurstFusion.fuse(listOf(bad, bad, good))
        assertNotNull(r); assertEquals(good, r!!.number); assertTrue(r.swapped)
    }

    @Test fun rawReadsSkipsUspsLines() {
        assertEquals(listOf(good), UpsBurstFusion.rawReads("TRACKING #: 1Z 5R8 939 03 5756 712 7"))
        assertTrue(UpsBurstFusion.rawReads("9400 1000 0000 0000 0000 00").isEmpty())
        // A "12..." start is a 1Z guess; with literalZ only a real Z counts (eBay "ID 1220835 3672 ..." line, Dec 17).
        assertEquals(1, UpsBurstFusion.rawReads("ID 12 20835 3672 4010 063").size)
        assertTrue(UpsBurstFusion.rawReads("ID 12 20835 3672 4010 063", literalZ = true).isEmpty())
        assertEquals(listOf(good), UpsBurstFusion.rawReads("TRACKING #: 1Z 5R8 939 03 5756 712 7", literalZ = true))
    }
}
