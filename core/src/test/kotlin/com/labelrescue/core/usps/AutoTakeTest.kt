package com.labelrescue.core.usps

import com.labelrescue.core.usps.AutoTake.Decision
import com.labelrescue.core.usps.AutoTake.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTakeTest {
    private val a = "9400111899223344556677"
    private val b = "9400111899223344556684"
    private fun r(n: String, real: Boolean, vararg zip: String) = Result(n, real, zip.toSet())
    private fun took(d: Decision, n: String) = d is Decision.Take && d.n == n

    @Test fun singleRealTakenNoPopup() = assertTrue(took(AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true), r(b, false))), a))
    @Test fun sureBreaksTie() = assertTrue(took(AutoTake.decide(setOf(b), emptySet(), listOf(r(a, true), r(b, true))), b))
    @Test fun labelZipBreaksTie() = assertTrue(took(AutoTake.decide(emptySet(), setOf("303012345"), listOf(r(a, true, "30301", "05641"), r(b, true, "60601", "05641"))), a))
    @Test fun homeZipBreaksTie() = assertTrue(took(AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true, "60601"), r(b, true, "05641"))), b))
    @Test fun bothHomeAsks() {
        val d = AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true, "05641"), r(b, true, "05641")))
        assertTrue(d is Decision.Ask && d.options.size == 2)
    }
    @Test fun noneAndUnreadable() {
        assertEquals(Decision.None, AutoTake.decide(emptySet(), emptySet(), listOf(r(a, false))))
        assertEquals(Decision.Unreadable, AutoTake.decide(emptySet(), emptySet(), emptyList()))
    }

    @Test fun elsewhereNeverTakenAlone() {
        val d = AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true, "60601"), r(b, false)))
        assertTrue(d is Decision.Ask && d.options == listOf(a))
        assertEquals(Decision.None, AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true, "60601")), midScan = true))
    }
    @Test fun noZipOnPageDoesntHinder() {
        assertTrue(took(AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true))), a))
        // Mid-scan needs a positive sign: 05641, a label ZIP, or sure.
        assertEquals(Decision.None, AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true)), midScan = true))
        assertTrue(took(AutoTake.decide(setOf(a), emptySet(), listOf(r(a, true)), midScan = true), a))
    }
    @Test fun midScanTakesHomeZip() {
        assertTrue(took(AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true, "05641")), midScan = true), a))
        // A non-05641 ZIP is "elsewhere" (owner rule): never taken mid-scan without being sure, label ZIP or not.
        assertEquals(Decision.None, AutoTake.decide(emptySet(), setOf("60601"), listOf(r(a, true, "60601")), midScan = true))
    }
    @Test fun sureOverridesElsewhere() = assertTrue(took(AutoTake.decide(setOf(a), emptySet(), listOf(r(a, true, "60601"))), a))
    @Test fun elsewhereLosesTieToHome() = assertTrue(took(AutoTake.decide(emptySet(), setOf("60601"), listOf(r(a, true, "60601"), r(b, true, "05641"))), b))
    @Test fun midScanNeverAsks() = assertEquals(Decision.None, AutoTake.decide(emptySet(), emptySet(), listOf(r(a, true, "05641"), r(b, true, "05641")), midScan = true))
    @Test fun confidentBreaksTie() = assertTrue(took(AutoTake.decide(emptySet(), setOf("32799"),
        listOf(r(a, true, "32799"), r(b, true, "32799")), conf = mapOf(a to 1.0, b to 0.0)), a))
    @Test fun confidentNotOverHomeConflict() = assertTrue(took(AutoTake.decide(emptySet(), emptySet(),
        listOf(r(a, true), r(b, true, "05641")), conf = mapOf(a to 0.95)), b))
    @Test fun confidentElsewhereNotTaken() = assertTrue(AutoTake.decide(emptySet(), emptySet(),
        listOf(r(a, true, "60601"), r(b, true)), conf = mapOf(a to 0.99)) is Decision.Ask)
    @Test fun belowConfAsks() = assertTrue(AutoTake.decide(emptySet(), emptySet(),
        listOf(r(a, true), r(b, true)), conf = mapOf(a to 0.89)) is Decision.Ask)
    @Test fun midScanIgnoresConf() = assertEquals(Decision.None, AutoTake.decide(emptySet(), emptySet(),
        listOf(r(a, true), r(b, true)), midScan = true, conf = mapOf(a to 1.0)))
    @Test fun confidentOtherZipNotTaken() = assertTrue(AutoTake.decide(emptySet(), setOf("32799"),
        listOf(r(a, true, "32799", "60601"), r(b, true, "32799")), conf = mapOf(a to 0.99)) is Decision.Ask)
}
