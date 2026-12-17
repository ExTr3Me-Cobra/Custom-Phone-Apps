package com.labelrescue.core.ups

import com.labelrescue.core.barcode.Code128Partial
import com.labelrescue.core.barcode.SymbolEvidence
import com.labelrescue.core.synth.Synth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class UpsBarcodeRepairTest {
    private val number = "1Z3Y568WYW12345678".let { fix(it) }

    /** Replaces the last digit with the right check digit. */
    private fun fix(t: String): String = (0..9).map { t.dropLast(1) + it }.first { UpsNumber.isValid(it) }

    private fun evidence(values: IntArray, damage: Map<Int, Int?> = emptyMap()): SymbolEvidence {
        val probs = values.mapIndexed { slot, v ->
            val p = DoubleArray(106) { if (v < 106) 0.1 / 105 else 1.0 / 106 }
            when {
                v >= 106 -> {}
                slot !in damage -> p[v] = 0.9
                damage[slot] == null -> p.fill(1.0 / 106)
                else -> { p[damage[slot]!!] = 0.5; p[v] = 0.3 }
            }
            p
        }
        val n = values.size - 2
        return SymbolEvidence(n, probs, DoubleArray(values.size) { 1.0 }, DoubleArray(values.size) { it * 11.0 },
            1.0, false, 5, 0, 10)
    }

    @Test fun encodeRoundTrip() {
        val v = UpsBarcodeRepair.encode(number)
        assertEquals(number, UpsBarcodeRepair.repair(listOf(evidence(v)))!!.number)
    }

    @Test fun repairsErasedAndWrongSymbols() {
        val v = UpsBarcodeRepair.encode(number)
        val dmg = mapOf(4 to null, 7 to (v[7] + 1) % 100)
        val r = UpsBarcodeRepair.repair(listOf(evidence(v, dmg)))
        assertNotNull(r)
        assertEquals(number, r!!.number)
    }

    @Test fun cleanRenderedBarcode() {
        val img = Synth.renderBarcode(UpsBarcodeRepair.encode(number), 3.0)
        val r = UpsBarcodeRepair.repair(Code128Partial().measureUps(img))
        assertEquals(number, r?.number)
    }

    @Test fun manyRandomNumbers() {
        val rnd = Random(7)
        var ok = 0
        repeat(30) {
            val ship = UpsPatterns.KNOWN_SHIPPERS.random(rnd)
            val t = fix("1Z" + ship + "YW" + (1..8).map { rnd.nextInt(10) }.joinToString(""))
            val v = UpsBarcodeRepair.encode(t)
            val dmg = mapOf(1 + rnd.nextInt(v.size - 3) to null)
            if (UpsBarcodeRepair.repair(listOf(evidence(v, dmg)))?.number == t) ok++
        }
        assertEquals(30, ok)
    }

    /** The judge: bars of 22X54J tell it apart from the look-alike read 22X541 (same check digit), even with damage. */
    @Test fun barsPickBetweenLookAlikes() {
        val truth = fix("1Z22X54JYW81194470"); val wrong = truth.replace("22X54J", "22X541")
        assertTrue(UpsNumber.isValid(wrong))
        val v = UpsBarcodeRepair.encode(truth)
        val ev = List(5) { evidence(v, mapOf(3 to null, 11 to null)) }
        val p = UpsBarcodeRepair.pick(listOf(wrong, truth), ev)!!
        assertEquals(truth, p.number); assertEquals(5, p.votes); assertEquals(0, p.runnerUp)
    }

    /** Bars that can't tell the candidates apart (the differing symbol is destroyed) give no vote. */
    @Test fun noVoteWhenTheDifferenceIsDestroyed() {
        val truth = fix("1Z22X54JYW81194470"); val wrong = truth.replace("22X54J", "22X541")
        val v = UpsBarcodeRepair.encode(truth); val w = UpsBarcodeRepair.encode(wrong)
        val diff = v.indices.filter { v[it] != w[it] }
        val ev = List(5) { evidence(v, diff.associateWith { null }) }
        assertEquals(null, UpsBarcodeRepair.pick(listOf(wrong, truth), ev))
    }
}
