package com.labelrescue.core.ups

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpsStickerMergeTest {
    private val truth = "1Z16D1R3YW17862826"
    private var was = true
    @Before fun on() { was = UpsStickerMerge.ON; UpsStickerMerge.ON = true }
    @After fun back() { UpsStickerMerge.ON = was }

    private fun swap(s: String, i: Int, c: Char) = s.substring(0, i) + c + s.substring(i + 1)

    @Test fun truthIsValid() = assertTrue(UpsNumber.isValid(truth))

    @Test fun eachSideMissesAnotherCharacter() {
        // the sticker reads position 5 wrong every time, the label position 14: together they give the true number
        val sticker = List(4) { swap(truth, 5, 'B') }
        val label = List(4) { swap(truth, 14, '8') }
        val m = UpsStickerMerge.merge(sticker + truth, label + truth)
        assertNotNull(m); assertEquals(truth, m!!.number.tracking)
        assertTrue(m.number.corrected); assertTrue(m.number.confidence < UpsStickerMerge.SURE)
    }

    @Test fun anotherPackageIsNotMerged() {
        val other = "1Z16D13WYW98410406"
        assertTrue(UpsNumber.isValid(other))
        assertNull(UpsStickerMerge.merge(List(4) { truth }, List(4) { other }, listOf(other)))
    }

    @Test fun labelsWholeValidReadWinsWhenTheStickerAgrees() {
        val sticker = List(3) { swap(truth, 16, '7') }            // sticker misses one character, no valid read
        val label = listOf(truth, truth, swap(truth, 3, '8'))
        val m = UpsStickerMerge.merge(sticker, label, listOf(truth))
        assertEquals(truth, m!!.number.tracking); assertTrue(!m.number.corrected); assertTrue(m.number.confidence >= UpsStickerMerge.SURE)
    }

    @Test fun tooFewSharedClearCharactersIsNoMerge() {
        assertNull(UpsStickerMerge.merge(listOf(truth), listOf(truth)))   // one read a side: nothing is clear
    }

    @Test fun offMeansNoMerge() { UpsStickerMerge.ON = false; assertNull(UpsStickerMerge.merge(List(4) { truth }, List(4) { truth })) }
}
