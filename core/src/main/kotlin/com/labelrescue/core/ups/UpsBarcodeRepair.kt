package com.labelrescue.core.ups

import com.labelrescue.core.barcode.Code128
import com.labelrescue.core.barcode.SymbolEvidence
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * UPS Barcode Repair: rebuilds a 1Z number from a damaged UPS Code 128 barcode (Code Set B, often
 * switching to Code Set C for digit pairs). Beam search over per-symbol probabilities, kept only
 * when the text is a valid 1Z number (UPS check digit) and the Code 128 checksum matches; UPS
 * Shipper Patterns break ties between candidates the two checks can't tell apart.
 */
object UpsBarcodeRepair {
    data class Result(val number: String, val confidence: Double, val alternatives: List<Pair<String, Double>>)

    private const val CODE_C = 99
    private const val CODE_B = 100
    private const val FLOOR = 1e-4

    private data class State(val setC: Boolean, val text: String, val sum: Int)

    /** Combines every usable evidence (start B read, or grid placed from the outer bars). */
    fun repair(evidence: List<SymbolEvidence>, beam: Int = 2000): Result? {
        val usable = evidence.filter { it.extentAnchored || it.probs[0][Code128.START_B] >= 0.3 }
        if (usable.isEmpty()) return null
        val total = HashMap<String, Double>()
        for (e in usable) {
            val cands = decode(e, beam)
            if (cands.isEmpty()) continue
            val top = cands.maxOf { it.second }
            val z = cands.sumOf { exp(it.second - top) }
            for ((t, s) in cands) total.merge(t, exp(s - top) / z / usable.size, Double::plus)
        }
        if (total.isEmpty()) return null
        val weighted = total.mapValues { (t, p) -> p * exp(0.3 * UpsPatterns.score(t)) }
        val norm = weighted.values.sum()
        val ranked = weighted.entries.sortedByDescending { it.value }.map { it.key to it.value / norm }
        return Result(ranked[0].first, ranked[0].second, ranked.drop(1).take(4))
    }

    /** Valid 1Z candidates with their log scores for one evidence. */
    fun decode(e: SymbolEvidence, beam: Int = 2000): List<Pair<String, Double>> {
        val n = e.symbolCount
        if (n < 10) return emptyList()
        fun lp(slot: Int, v: Int) = ln(max(e.probs[slot][v], FLOOR))
        var states = HashMap<State, Double>()
        states[State(false, "", Code128.START_B)] = lp(0, Code128.START_B)
        for (slot in 1 until n) {
            val left = n - 1 - slot // data slots after this one
            val next = HashMap<State, Double>()
            fun add(s: State, score: Double) {
                if (s.text.length > 18 || s.text.length + 2 * left < 18) return
                if (s.text.length >= 1 && s.text[0] != '1') return
                if (s.text.length >= 2 && s.text[1] != 'Z') return
                val old = next[s]
                if (old == null || score > old) next[s] = score
            }
            for ((st, sc) in states) {
                val w = slot
                if (!st.setC) {
                    for (c in "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ") {
                        val v = c.code - 32
                        add(State(false, st.text + c, (st.sum + w * v) % 103), sc + lp(slot, v))
                    }
                    add(State(true, st.text, (st.sum + w * CODE_C) % 103), sc + lp(slot, CODE_C))
                } else {
                    if (st.text.length <= 16) for (v in 0..99) {
                        add(State(true, st.text + v.toString().padStart(2, '0'), (st.sum + w * v) % 103), sc + lp(slot, v))
                    }
                    add(State(false, st.text, (st.sum + w * CODE_B) % 103), sc + lp(slot, CODE_B))
                }
            }
            states = if (next.size <= beam) next
            else HashMap(next.entries.sortedByDescending { it.value }.take(beam).associate { it.key to it.value })
        }
        val best = HashMap<String, Double>()
        for ((st, sc) in states) {
            if (st.text.length != 18 || !UpsNumber.isValid(st.text)) continue
            var s = sc + lp(n, st.sum % 103)
            val old = best[st.text]
            if (old == null || s > old) best[st.text] = s
        }
        return best.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    /** Code 128 values (start B ... checksum, stop) for a 1Z number: B for "1Z" + letters, C for digit pairs. */
    fun encode(t: String): IntArray {
        val v = ArrayList<Int>()
        v += Code128.START_B
        var i = 0
        var setC = false
        while (i < t.length) {
            val run = t.drop(i).takeWhile { it.isDigit() }.length
            if (run >= 4 && run % 2 == 0 || run >= 4 && setC) {
                if (!setC) { v += CODE_C; setC = true }
                val pairs = run / 2
                repeat(pairs) { v += t.substring(i, i + 2).toInt(); i += 2 }
                if (run % 2 == 1) { v += CODE_B; setC = false; v += t[i].code - 32; i++ }
            } else {
                if (setC) { v += CODE_B; setC = false }
                v += t[i].code - 32; i++
            }
        }
        var sum = Code128.START_B
        for (k in 1 until v.size) sum += k * v[k]
        v += sum % 103
        v += Code128.STOP
        return v.toIntArray()
    }
}
