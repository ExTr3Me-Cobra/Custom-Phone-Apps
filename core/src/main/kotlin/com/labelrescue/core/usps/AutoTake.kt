package com.labelrescue.core.usps

/**
 * When a USPS.com look-up takes a number without asking. Used by every website check. The picker is a last resort
 * (owner, Dec 12): it shows only at the end of a scan, when more than one guess is a real package and nothing breaks
 * the tie.
 *
 * [HOME_ZIP] check on every look-up (owner, Dec 12): every label scanned goes to 05641. A real package whose USPS
 * page shows ZIPs but not 05641 is "elsewhere" and is never taken without asking unless the scan was sure of it
 * without the website (the page's ZIPs can be origin or facility ZIPs, so elsewhere is not proof it's wrong). A page
 * with no ZIP changes nothing.
 *
 * Mid-scan ([midScan]): only one way to take: exactly one real package, going to 05641 (or sure). Anything else -> the scan
 * goes on (never the picker mid-scan).
 *
 * End of scan, among the real packages not elsewhere (all of them when [sure] covers one), tie-breakers in order:
 *  1. one the scan was sure of without the website (barcode read twice, Data Matrix, barcode + printed number);
 *  2. one the scan gave [CONF_TAKE] or more (its page may show only ZIPs printed on the label) (owner, Dec 14: a bulk shipper's consecutive serials are all real and all
 *     share the sender's ZIP, so a 100% answer went to the picker), unless another one goes to [HOME_ZIP] and it doesn't;
 *  3. one going to a ZIP read on the label (often the sender's ZIP, so it can match several);
 *  4. one going to [HOME_ZIP].
 */
object AutoTake {
    /** Every label scanned goes to this ZIP (owner, Dec 12). */
    const val HOME_ZIP = "05641"

    /** Scan confidence that takes a real package at the end of a scan (the Report Card's confident-wrong line). */
    const val CONF_TAKE = 0.90

    /** One number's USPS.com result: is it a real package, and the 5-digit ZIPs its result shows. */
    class Result(val n: String, val real: Boolean, val zips: Set<String>) {
        /** The page shows ZIPs, none of them 05641. */
        val elsewhere get() = zips.isNotEmpty() && HOME_ZIP !in zips
    }

    sealed class Decision {
        class Take(val n: String, val why: String) : Decision()
        class Ask(val options: List<String>, val why: String) : Decision()
        /** USPS knows none of the guesses (or, mid-scan, none is safe to take: the scan goes on). */
        object None : Decision()
        /** The results page couldn't be read. */
        object Unreadable : Decision()
    }

    fun decide(sure: Set<String>, labelZips: Set<String>, found: List<Result>, midScan: Boolean = false,
               conf: Map<String, Double> = emptyMap()): Decision {
        if (found.isEmpty()) return Decision.Unreadable
        val real = found.filter { it.real }
        if (real.isEmpty()) return Decision.None
        val surely = real.filter { it.n in sure }
        val ok = real.filter { !it.elsewhere || it.n in sure }
        if (midScan) {
            if (real.size != 1) return Decision.None
            val r = real[0]
            // Mid-scan needs a positive sign (Edge Case Pass, Dec 12): sure without the website, or the page shows
            // 05641. A page with no ZIP waits for the end of the scan (where it can still be taken).
            return if (r in ok && (r.n in sure || HOME_ZIP in r.zips))
                Decision.Take(r.n, "USPS confirmed it mid-scan: a real package going to $HOME_ZIP.")
            else Decision.None
        }
        if (real.size == 1 && ok.size == 1) return Decision.Take(ok[0].n, "USPS confirmed it: the only real package among the guesses.")
        surely.singleOrNull()?.let { return Decision.Take(it.n, "Read clearly on the label, and the only such one USPS knows.") }
        val zips = labelZips.map { it.take(5) }.filter { it.length == 5 }.toSet()
        // A page whose only ZIPs are printed on this very label (the sender's) doesn't say it goes elsewhere.
        val consistent = real.filter { r -> !r.elsewhere || r.n in sure || r.zips.all { it in zips } }
        consistent.filter { (conf[it.n] ?: 0.0) >= CONF_TAKE }.singleOrNull()?.let { c ->
            if (HOME_ZIP in c.zips || consistent.none { it !== c && HOME_ZIP in it.zips })
                return Decision.Take(c.n, "USPS confirmed it, and the scan was ${Math.round((conf[c.n] ?: 0.0) * 100)}% sure of it.")
        }
        val zipMatch = ok.filter { r -> r.zips.any { it in zips } }
        zipMatch.singleOrNull()?.let { return Decision.Take(it.n, "USPS confirmed it: the only real package going to the label's ZIP.") }
        val home = ok.filter { HOME_ZIP in it.zips }
        home.singleOrNull()?.let { return Decision.Take(it.n, "USPS confirmed it: the only real package going to $HOME_ZIP.") }
        val why = when {
            ok.isEmpty() -> "USPS knows it, but its page doesn't show $HOME_ZIP."
            zips.isEmpty() && home.isEmpty() -> "The label's ZIP wasn't readable."
            zipMatch.isEmpty() && home.isEmpty() -> "None goes to a ZIP read on the label."
            else -> "More than one goes to the label's ZIP."
        }
        return Decision.Ask(real.map { it.n }, why)
    }
}
