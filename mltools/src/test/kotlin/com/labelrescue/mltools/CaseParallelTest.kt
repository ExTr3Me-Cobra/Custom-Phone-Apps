package com.labelrescue.mltools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CaseParallelTest {
    /** Results come back in the original order, and a slow first case no longer holds the others up. */
    @Test fun slowHeadDoesNotIdleTheWorkers() {
        val n = 40; val running = AtomicInteger(); val most = AtomicInteger(); val seen = ArrayList<Int>()
        val t0 = System.nanoTime()
        CaseParallel.forEachOrdered((0 until n).asSequence(), { i ->
            val r = running.incrementAndGet(); most.accumulateAndGet(r) { a, b -> maxOf(a, b) }
            Thread.sleep(if (i == 0) 1200 else 60); running.decrementAndGet(); i * i
        }, atOnce = 4) { i, r -> assertEquals(i * i, r); seen += i }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals((0 until n).toList(), seen)
        assertTrue("never more than 4 at once (was ${most.get()})", most.get() <= 4)
        // 39 short cases on the 3 free workers = ~0.8 s, done while the slow one runs; the old rule (wait for the oldest
        // once 8 are out) took ~1.2 s + 32 x 60 ms / 4 = ~1.7 s.
        assertTrue("took $ms ms", ms < 1500)
    }

    @Test fun failuresStillSurface() {
        var threw = false
        try { CaseParallel.forEachOrdered((0 until 20).asSequence(), { i -> if (i == 3) error("boom"); i }, atOnce = 3) { _, _ -> } }
        catch (e: IllegalStateException) { threw = e.message == "boom" }
        assertTrue(threw)
    }
}
