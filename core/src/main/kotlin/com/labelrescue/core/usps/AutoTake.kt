package com.labelrescue.core.usps

/**
 * When a USPS.com look-up may take a number without asking (owner, Dec 12: a wrong number taken is never
 * acceptable, zero tolerance). Used by every website check: early (mid-scan), the 50% top-3 check and the
 * end-of-scan look-up.
 *
 * Taken without asking only if:
 *  1. the scan was already sure of it without the website ([sure]: a barcode read twice, a Data Matrix read,
 *     a barcode read the printed number agrees with) and USPS knows it; or
 *  2. it is the scan's top guess at [TOP_SHARE]+ (90%+ tops were right on 85 of 85 Report Card scans), the only
 *     real package among the guesses looked up, and USPS shows it going to a ZIP read on the label.
 * "The only real one" (even with the ZIP) is not enough below that: on a route, packages from one shipper to one
 * ZIP often carry numbers a few digits apart, and the true number may be missing from the guesses looked up.
 * Anything else asks the person (even a single real guess).
 */
object AutoTake {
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

    /** The top guess's share needed for a website-only take. */
    const val TOP_SHARE = 0.9

    /** [guesses] best first with their [shares] (the scan's confidences). */
    fun decide(guesses: List<String>, shares: List<Double>, sure: Set<String>, labelZips: Set<String>, found: List<Result>): Decision {
        if (found.isEmpty()) return Decision.Unreadable
        val real = found.filter { it.real }
        if (real.isEmpty()) return Decision.None
        val zips = labelZips.map { it.take(5) }.filter { it.length == 5 }.toSet()
        val sureReal = real.filter { it.n in sure }
        if (sureReal.size == 1) return Decision.Take(sureReal[0].n, "Read clearly on the label, and USPS knows it.")
        val zipMatch = real.filter { r -> r.zips.any { it in zips } }
        val topSure = (shares.firstOrNull() ?: 0.0) >= TOP_SHARE
        if (sureReal.isEmpty() && real.size == 1 && zipMatch.size == 1 && zipMatch[0].n == guesses.firstOrNull() && topSure)
            return Decision.Take(zipMatch[0].n, "USPS confirmed it: the only real package among the guesses, going to the label's ZIP.")
        val why = when {
            real.size > 1 -> if (zipMatch.size == 1) "More than one is real; one goes to the label's ZIP." else "More than one guess is a real package."
            zips.isEmpty() -> "The label's ZIP wasn't readable."
            zipMatch.isEmpty() -> "It doesn't go to a ZIP read on the label."
            zipMatch[0].n != guesses.firstOrNull() -> "It goes to the label's ZIP but wasn't the top guess."
            else -> "It goes to the label's ZIP, but the scan was under ${(TOP_SHARE * 100).toInt()}% sure."
        }
        return Decision.Ask(real.map { it.n }, why)
    }
}
