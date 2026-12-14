package com.labelrescue.core.ups

import kotlin.math.ln
import kotlin.math.exp

/**
 * UPS Ranked Reading: the UPS 1Z number read the way USPS digits are. Every raw 1Z read (every frame,
 * every image variant, check digit failed or not) votes per position; positions 10-17 (package number
 * and check digit) are digits only, so letters there count as their lookalike digit; the digit model's
 * reads of those positions vote too. The best numbers that pass the check digit are ranked (beam search),
 * with the UPS Shipper Patterns as a light prior. Never confident: a ranked answer stays under 0.85,
 * so it is checked on UPS.com, never taken on its own.
 */
object UpsRanker {
    /** UPS Ranked Reading on/off (Report Card). */
    @JvmStatic var ON = System.getenv("LR_NO_UPS_RANK") == null
    const val MAX_CONFIDENCE = 0.85
    private const val ALNUM = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val DIGITS = "0123456789"
    /** Mass spread over every allowed character: lets the check digit fix a position no read got right. */
    private const val FLOOR = 0.02
    private val LOOK = mapOf('O' to '0', 'D' to '0', 'Q' to '0', 'U' to '0', 'I' to '1', 'L' to '1', 'T' to '7',
        'S' to '5', 'B' to '8', 'Z' to '2', 'G' to '6', 'A' to '4')

    data class Ranked(val number: String, val share: Double) {
        val confidence: Double get() = minOf(MAX_CONFIDENCE, share * MAX_CONFIDENCE)
    }

    private fun allowed(i: Int) = if (i >= 10) DIGITS else ALNUM

    /**
     * Ranks valid 1Z numbers. [reads]: raw 18-character reads (as from [UpsBurstFusion.rawReads]), weight 1 each;
     * [digitVotes]: per read line, position (10..17) -> 10 digit probabilities, weight [modelWeight] each.
     */
    fun rank(reads: List<String>, digitVotes: List<Map<Int, DoubleArray>> = emptyList(), top: Int = 5, modelWeight: Double = 0.5): List<Ranked> {
        val rs = reads.filter { it.length == 18 }
        if (rs.isEmpty() && digitVotes.isEmpty()) return emptyList()
        val dist = (0 until 18).map { i ->
            val al = allowed(i); val c = DoubleArray(al.length)
            for (r in rs) {
                val ch = r[i].let { if (i >= 10) LOOK[it] ?: it else it }
                val k = al.indexOf(ch); if (k >= 0) c[k] += 1.0
            }
            if (i >= 10) for (v in digitVotes) v[i]?.let { p -> for (d in 0..9) c[d] += modelWeight * p[d] }
            val tot = c.sum()
            if (tot <= 0) DoubleArray(al.length) { 1.0 / al.length }
            else DoubleArray(al.length) { (1 - FLOOR) * c[it] / tot + FLOOR / al.length }
        }
        // Beam over positions 2..16 keeping the check-digit sum; position 17 is then fixed.
        data class B(val s: String, val sum: Int, val lp: Double)
        var beam = listOf(B("1Z", 0, 0.0))
        for (i in 2 until 17) {
            val al = allowed(i); val p = dist[i]
            val next = ArrayList<B>(beam.size * 6)
            val opts = al.indices.sortedByDescending { p[it] }.take(8)
            for (b in beam) for (k in opts) {
                val ch = al[k]
                val v = UpsNumber.charValue(ch) * (if ((i - 2) % 2 == 1) 2 else 1)
                next += B(b.s + ch, b.sum + v, b.lp + ln(p[k]))
            }
            beam = next.sortedByDescending { it.lp }.take(3000)
        }
        val out = beam.map { b ->
            val check = ((10 - b.sum % 10) % 10)
            val t = b.s + ('0' + check)
            t to b.lp + ln(dist[17][check]) + 0.4 * UpsPatterns.score(t)
        }.filter { UpsNumber.isValid(it.first) }.sortedByDescending { it.second }.distinctBy { it.first }.take(top)
        if (out.isEmpty()) return emptyList()
        val m = out[0].second
        val w = out.map { exp(it.second - m) }; val z = w.sum()
        return out.mapIndexed { k, (t, _) -> Ranked(t, w[k] / z) }
    }

    /** The 18 characters of a 1Z line read by the text reader (start = the "1Z"), or null. */
    fun window(chars: List<Char>): Int? = (0..chars.size - 18).firstOrNull { s ->
        chars[s] in "1IL" && chars[s + 1] in "Z2" && (s == 0 || !chars[s - 1].isLetterOrDigit())
    }
}
