package com.labelrescue.core.usps

/**
 * When a USPS.com look-up takes a number without asking. Used by every website check (early, the 50% top-3
 * check mid-scan, and the end-of-scan look-up). The picker is a last resort (owner, Dec 12): it shows only when
 * more than one guess is a real package and nothing breaks the tie. Tie-breakers, in order:
 *  1. one of them the scan was sure of without the website (barcode read twice, Data Matrix, barcode + printed number);
 *  2. one of them goes to a ZIP read on the label;
 *  3. one of them goes to [HOME_ZIP] (every label scanned is for 05641; used only to break ties).
 */
object AutoTake {
    /** Every label scanned goes to this ZIP (owner, Dec 12). Only breaks ties between real packages. */
    const val HOME_ZIP = "05641"

    /** One number's USPS.com result: is it a real package, and the 5-digit ZIPs its result shows. */
    class Result(val n: String, val real: Boolean, val zips: Set<String>)

    sealed class Decision {
        class Take(val n: String, val why: String) : Decision()
        class Ask(val options: List<String>, val why: String) : Decision()
        /** USPS knows none of the guesses. */
        object None : Decision()
        /** The results page couldn't be read. */
        object Unreadable : Decision()
    }

    fun decide(sure: Set<String>, labelZips: Set<String>, found: List<Result>): Decision {
        if (found.isEmpty()) return Decision.Unreadable
        val real = found.filter { it.real }
        if (real.isEmpty()) return Decision.None
        if (real.size == 1) return Decision.Take(real[0].n, "USPS confirmed it: the only real package among the guesses.")
        real.filter { it.n in sure }.singleOrNull()?.let { return Decision.Take(it.n, "Read clearly on the label, and the only such one USPS knows.") }
        val zips = labelZips.map { it.take(5) }.filter { it.length == 5 }.toSet()
        val zipMatch = real.filter { r -> r.zips.any { it in zips } }
        zipMatch.singleOrNull()?.let { return Decision.Take(it.n, "USPS confirmed it: the only real package going to the label's ZIP.") }
        val home = real.filter { HOME_ZIP in it.zips }
        home.singleOrNull()?.let { return Decision.Take(it.n, "USPS confirmed it: the only real package going to $HOME_ZIP.") }
        val why = when {
            zips.isEmpty() && home.isEmpty() -> "The label's ZIP wasn't readable."
            zipMatch.isEmpty() && home.isEmpty() -> "None goes to a ZIP read on the label."
            else -> "More than one goes to the label's ZIP."
        }
        return Decision.Ask(real.map { it.n }, why)
    }
}
