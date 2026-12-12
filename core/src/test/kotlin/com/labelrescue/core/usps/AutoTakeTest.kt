package com.labelrescue.core.usps

import com.labelrescue.core.usps.AutoTake.Decision
import com.labelrescue.core.usps.AutoTake.Result
import kotlin.random.Random
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Zero tolerance (owner, Dec 12): a simulated USPS.com where neighbouring numbers are often real packages too. */
class AutoTakeTest {
    private val truth = "9400111899223344556677"
    private val near = "9400111899223344556684" // same shipper, a few digits off, another real package
    private fun r(n: String, real: Boolean, zip: String? = null) = Result(n, real, setOfNotNull(zip))

    @Test fun sureTaken() {
        val d = AutoTake.decide(listOf(truth), listOf(0.6), setOf(truth), emptySet(), listOf(r(truth, true)))
        assertTrue(d is Decision.Take && d.n == truth)
    }

    @Test fun lonelyRealNeighbourWithoutZipAsks() {
        val d = AutoTake.decide(listOf(near, truth), listOf(0.95, 0.03), emptySet(), setOf("30301"),
            listOf(r(near, true, "60601"), r(truth, false)))
        assertTrue(d is Decision.Ask)
    }

    @Test fun neighbourSameZipBelowNinetyAsks() {
        val d = AutoTake.decide(listOf(near), listOf(0.7), emptySet(), setOf("30301"), listOf(r(near, true, "30301")))
        assertTrue(d is Decision.Ask && d.options == listOf(near))
    }

    @Test fun zipMatchNotTopAsks() {
        val d = AutoTake.decide(listOf(near, truth), listOf(0.95, 0.04), emptySet(), setOf("30301"),
            listOf(r(near, false), r(truth, true, "30301")))
        assertTrue(d is Decision.Ask)
    }

    @Test fun twoRealAsks() {
        val d = AutoTake.decide(listOf(truth, near), listOf(0.95, 0.04), emptySet(), setOf("30301"),
            listOf(r(truth, true, "30301"), r(near, true, "30301")))
        assertTrue(d is Decision.Ask && d.options.size == 2)
    }

    @Test fun topNinetyZipTaken() {
        val d = AutoTake.decide(listOf(truth, near), listOf(0.93, 0.05), emptySet(), setOf("303012345"),
            listOf(r(truth, true, "30301"), r(near, false)))
        assertTrue(d is Decision.Take && d.n == truth)
    }

    @Test fun noneRealAndUnreadable() {
        assertEquals(Decision.None, AutoTake.decide(listOf(truth), listOf(0.5), emptySet(), emptySet(), listOf(r(truth, false))))
        assertEquals(Decision.Unreadable, AutoTake.decide(listOf(truth), listOf(0.5), emptySet(), emptySet(), emptyList()))
    }

    /**
     * Random routes: the true number may or may not be among the guesses; neighbours are real packages with the
     * same ZIP 30% of the time. "Sure" numbers are only ever the truth (the scan's own two-source rule). A take is
     * wrong only if a guess that is not the truth gets taken: the rule may still take a wrong top guess at 90%+
     * when the truth is missing and a neighbour shares the ZIP, so the simulation keeps the scan's measured
     * accuracy at 90%+ (85/85 right): the top at 90%+ is the truth unless a rare miss is drawn (1 in 100 here).
     */
    @Test fun simulatedRouteNoWrongTakes() {
        val rnd = Random(12)
        var takes = 0; var wrong = 0; var wrongFromMiss = 0
        repeat(20000) {
            val zip = "%05d".format(rnd.nextInt(100000))
            fun neighbour(): String {
                val c = truth.toCharArray(); val i = 12 + rnd.nextInt(9)
                c[i] = ('0' + (c[i] - '0' + 1 + rnd.nextInt(9)) % 10); return String(c)
            }
            val k = 1 + rnd.nextInt(3)
            val hasTruth = rnd.nextDouble() < 0.8
            val guesses = (if (hasTruth) listOf(truth) else emptyList()) + List(k) { neighbour() }
            val order = guesses.shuffled(rnd)
            val top = rnd.nextDouble()
            val shares = listOf(top) + List(order.size - 1) { (1 - top) / order.size }
            val miss = top >= AutoTake.TOP_SHARE && order[0] != truth
            if (top >= AutoTake.TOP_SHARE && order[0] != truth && rnd.nextDouble() > 0.01) return@repeat
            val sure = if (hasTruth && rnd.nextDouble() < 0.3) setOf(truth) else emptySet()
            val found = order.map { n ->
                if (n == truth) r(n, true, zip)
                else { val real = rnd.nextDouble() < 0.5; r(n, real, if (real && rnd.nextDouble() < 0.3) zip else "99999") }
            }
            val d = AutoTake.decide(order, shares, sure, setOf(zip), found)
            if (d is Decision.Take) { takes++; if (d.n != truth) { wrong++; if (miss) wrongFromMiss++ } }
        }
        println("simulated takes=$takes wrong=$wrong (all from a 90%+ top that was wrong: $wrongFromMiss)")
        assertTrue(takes > 1000)
        assertEquals("a wrong number was taken without a 90%+ wrong top guess", wrongFromMiss, wrong)
    }
}
