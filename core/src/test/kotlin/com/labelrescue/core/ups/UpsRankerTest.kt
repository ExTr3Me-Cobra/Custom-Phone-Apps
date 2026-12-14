package com.labelrescue.core.ups

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpsRankerTest {
    private val truth = "1Z2K1W60YW66542860"

    @Test fun noisyReadsThatEachFailTheCheckDigitStillRankTheTruthFirst() {
        // Each read is wrong somewhere else (one reads a letter in the digit part); none passes the check digit.
        val reads = listOf("1Z2K1W60YW66542869", "1Z2K1W60YW6654Z860", "1Z2K1W6OYW66542360")
        reads.forEach { assertTrue(!UpsNumber.isValid(it)) }
        assertEquals(null, UpsBurstFusion.fuse(reads.take(2)))
        val r = UpsRanker.rank(reads)
        assertEquals(truth, r.first().number)
        assertTrue(r.first().confidence <= UpsRanker.MAX_CONFIDENCE)
        r.forEach { assertTrue(UpsNumber.isValid(it.number)) }
    }

    @Test fun oneBadReadStillGivesValidCandidatesNeverSure() {
        val r = UpsRanker.rank(listOf("1Z2K1W60YW66542869"))
        assertTrue(r.isNotEmpty())
        r.forEach { assertTrue(UpsNumber.isValid(it.number) && it.confidence < 0.9) }
        assertTrue(r.any { it.number == truth })
    }

    @Test fun digitModelVotesSettleAContestedDigit() {
        val reads = listOf("1Z2K1W60YW66542?60".replace('?', '8'), "1Z2K1W60YW66542?60".replace('?', '3'))
        val p = DoubleArray(10) { 0.01 }.also { it[8] = 0.91 }
        val r = UpsRanker.rank(reads, listOf(mapOf(15 to p), mapOf(15 to p)))
        assertEquals(truth, r.first().number)
    }

    @Test fun windowFindsThe1Z() {
        assertEquals(2, UpsRanker.window("# 1Z2K1W60YW66542860".toList()))
        assertEquals(null, UpsRanker.window("A1Z2K1W60YW66542860".toList()))
    }
}
