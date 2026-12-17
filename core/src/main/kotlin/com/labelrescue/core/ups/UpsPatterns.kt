package com.labelrescue.core.ups

/**
 * UPS Shipper Patterns: what real 1Z numbers on the owner's labels look like (33 distinct archived
 * numbers, Dec 2026), used to pick between reads the check digit can't tell apart.
 *
 * Signs (held on 33/33): service code starts with Y (YW 26, YN 6, YP 1); the 7-digit package part is
 * all digits. Shipper codes repeat (a few shippers send most UPS packages on a route).
 *
 * Check-digit blind spot: at the doubled positions (4th, 6th ... 16th character) a letter and a digit
 * whose values differ by 5 give the same check digit: B/8, S/5, Z/2, D/0, J/Y. Real misreads seen:
 * 22X54Y for 22X54J, YBF962 for Y8F962. [prefer] settles these with the signs above.
 */
object UpsPatterns {
    val KNOWN_SHIPPERS = setOf(
        "3Y568W", "22X54J", "1BR496", "Y8F962", "Y8R144", "Y64289", "K6B764", "K120V4", "H5A091",
        "971V0R", "92EY53", "8WY430", "877Y28", "596A4F", "3004Y3", "3004X4", "2V8757", "2K2880",
        "2K1W60", "299312", "207R7Y", "201266", "1W14X8", "1969JF", "16D1R0", "0368FH",
    )
    val SERVICE_PRIOR = setOf("YW", "YN", "YP")

    private val TWIN = mapOf('B' to '8', '8' to 'B', 'S' to '5', '5' to 'S', 'Z' to '2', '2' to 'Z',
        'D' to '0', '0' to 'D', 'J' to 'Y', 'Y' to 'J')

    /** How well [t] (a valid 1Z number) fits the known signs; higher is likelier. */
    /** UPS Shipper Patterns on/off (Report Card). */
    @JvmStatic var ON = System.getenv("LR_NO_UPS_PATTERNS") == null

    fun score(t: String): Int {
        var s = 0
        if (t.substring(2, 8) in KNOWN_SHIPPERS) s += 4
        if (t.substring(10, 17).all { it in '0'..'9' }) s += 2
        if (t.substring(8, 10) in SERVICE_PRIOR) s += 1
        return s
    }

    /** Look-alikes with the SAME check-digit value (J = 1, T = 1, Z = 7): invisible to the check digit at every position (Dec 17: 22X541 read for 22X54J at 93%). */
    private val SAME = mapOf('J' to "1", '1' to "JT", 'T' to "1", 'Z' to "7", '7' to "Z")

    /** Same-check-digit twins of [t]: one blind-spot swap at a doubled position, or one same-value look-alike anywhere. */
    fun twins(t: String): List<String> = ((3 until 17 step 2).mapNotNull { i ->
        TWIN[t[i]]?.let { t.substring(0, i) + it + t.substring(i + 1) }
    } + (2 until 17).flatMap { i -> SAME[t[i]].orEmpty().map { c -> t.substring(0, i) + c + t.substring(i + 1) } }).distinct()

    /** [t], or the one twin that fits the signs clearly better (ties keep [t]). */
    fun prefer(t: String): String {
        if (!ON) return t
        val own = score(t)
        val better = twins(t).map { it to score(it) }.filter { it.second > own }
        val top = better.maxOfOrNull { it.second } ?: return t
        val best = better.filter { it.second == top }
        return if (best.size == 1) best[0].first else t
    }

    /** The single best of several valid reads by [score], or null when the top is shared. */
    fun best(reads: Collection<String>): String? {
        if (!ON) return null
        val scored = reads.map { it to score(it) }
        val top = scored.maxOfOrNull { it.second } ?: return null
        val best = scored.filter { it.second == top }
        return if (best.size == 1) best[0].first else null
    }
}
