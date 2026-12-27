package com.labelrescue.core.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class HaltJudgeTest {
    /** Looks once a second; the second at which the app is called halted, or null. */
    private fun run(seconds: Int, sign: (Int) -> Any?, showing: (Int) -> Boolean = { true }, clock: (Int) -> Long = { it * 1000L }): Int? {
        val j = HaltJudge()
        return (0 until seconds).firstOrNull { j.look(clock(it), sign(it), showing(it)) }
    }

    @Test fun haltedOnScreenIsCalledAfterTheLimit() = assertEquals(60 + 25, run(200, { minOf(it, 60) / 2 }))
    @Test fun livingAppIsNeverCalled() = assertNull(run(5000, { it / 2 }))
    @Test fun slowSignsUnderHeavyLoadAreNotAHalt() = assertNull(run(5000, { it / 20 }))
    @Test fun frozenInTheBackgroundIsLeftAlone() = assertNull(run(5000, { minOf(it, 60) / 2 }, { it < 60 }))
    @Test fun noSignEverMeansTheChannelDoesNotWork() = assertNull(run(5000, { null }))
    @Test fun timeTheWatcherWasHeldDoesNotCount() {
        // both held together for 10 minutes at second 60, then the app lives on
        assertNull(run(300, { it / 2 }, clock = { it * 1000L + if (it >= 60) 600_000L else 0L }))
        // held together, and the app is still halted afterwards: the limit counts from the watcher's return
        assertEquals(60 + 25, run(300, { minOf(it, 59) / 2 }, clock = { it * 1000L + if (it >= 60) 600_000L else 0L }))
    }
    @Test fun firstLookNeverCalls() = assertFalse(HaltJudge(limitMs = 0).look(0, "x", true))
}
