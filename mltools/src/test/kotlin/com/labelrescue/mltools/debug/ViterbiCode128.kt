package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.Code128
import com.labelrescue.core.barcode.Gs1Structure
import com.labelrescue.core.image.GrayImage
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PROTOTYPE (desktop only, Dec 18): Viterbi Code 128 decoder for misprinted / damaged USPS GS1-128 barcodes.
 *
 * 1-D darkness profile (median over a row band) -> dynamic programme over symbol boundaries, each symbol with its own
 * width (pitch 0.80-1.50 x nominal), its own bar gain (ink spread) and an optional "narrow space closed" variant, scored
 * as a template match of the profile. The best segmentation is then decoded exactly under the GS1 layout (Start C, FNC1,
 * [420 ZIP, FNC1], digits in code set C), the mod-103 checksum and the USPS mod-10 check digit (Viterbi over
 * checksum x mod-10 states). Reports how many symbols the checks had to change (corrections) against the free argmax.
 */
object ViterbiCode128 {
    const val SPM = 3                    // profile samples per module after rescaling
    val GAINS = doubleArrayOf(-0.15, 0.1, 0.35, 0.6)   // bar gain in modules (both edges together)
    var CLOSE_PEN = 4.0                  // log penalty for a closed 1-module space
    var KSSE = 6.0                       // log-likelihood per unit squared error
    var LAM = 30.0                       // pitch prior: -LAM * ln(w / W0)^2
    var WMIN = 0.80; var WMAX = 1.50

    class Variant(val t: FloatArray, val pen: Double)
    /** Per symbol value: template variants (11-module symbols at 11*SPM samples, stop at 13*SPM). */
    val variants: Array<List<Variant>> = Array(107) { v -> build(v) }

    private fun build(v: Int): List<Variant> {
        val p = Code128.PATTERNS[v]; val m = p.sum()
        val bars = ArrayList<DoubleArray>(); var x = 0.0
        for ((k, w) in p.withIndex()) { if (k % 2 == 0) bars += doubleArrayOf(x, x + w); x += w }
        val closings = ArrayList<Int?>(); closings += null
        for (k in 1 until p.size - 1 step 2) if (p[k] == 1) closings += k / 2   // space between bar k/2 and k/2+1
        val out = ArrayList<Variant>()
        for (c in closings) {
            val bs = ArrayList<DoubleArray>()
            for ((i, b) in bars.withIndex()) {
                if (c != null && i == c + 1) { bs.last()[1] = b[1]; continue }
                bs += b.copyOf()
            }
            for (g in GAINS) {
                val n = m * SPM
                val t = FloatArray(n) { j ->
                    val a = j.toDouble() / SPM; val b = (j + 1).toDouble() / SPM
                    var cov = 0.0
                    for (bb in bs) { val l = max(0.0, bb[0] - g / 2); val r = min(m.toDouble(), bb[1] + g / 2); cov += max(0.0, min(b, r) - max(a, l)) }
                    (min(1.0, cov * SPM)).toFloat()
                }
                out += Variant(t, if (c == null) 0.0 else CLOSE_PEN)
            }
        }
        return out
    }

    class Profile(val name: String, val d: DoubleArray, val first: Int, val last: Int) {
        val prefix = DoubleArray(d.size + 1).also { for (i in d.indices) it[i + 1] = it[i] + d[i] }
        fun integral(t: Double): Double {
            if (t <= 0) return 0.0
            if (t >= d.size) return prefix[d.size]
            val i = t.toInt(); return prefix[i] + (t - i) * d[i]
        }
    }

    /** Profiles of a horizontal barcode crop (quiet zones painted paper), rescaled to ~SPM samples per module. */
    fun profiles(img: GrayImage, bands: List<Pair<Double, Double>> = listOf(0.25 to 0.75, 0.1 to 0.4, 0.6 to 0.9)): List<Profile> {
        val out = ArrayList<Profile>()
        for ((b0, b1) in bands) {
            val y0 = (img.height * b0).toInt(); val y1 = max(y0 + 1, (img.height * b1).toInt())
            val col = DoubleArray(img.width) { x -> val v = IntArray(y1 - y0) { img[x, y0 + it] }; v.sort(); 255.0 - v[v.size / 2] }
            val lo0 = col.sorted()[(col.size * 0.05).toInt()]; val hi0 = col.sorted()[(col.size * 0.95).toInt().coerceAtMost(col.size - 1)]
            val mid = (lo0 + hi0) / 2
            val f = col.indexOfFirst { it > mid }; val l = col.indexOfLast { it > mid }
            if (f < 0 || l - f < 60) continue
            // 420+ZIP5+22 layout = 222 modules.
            val scale = SPM * 222.0 / (l - f + 1)
            val n = (img.width * scale).toInt()
            val pre = DoubleArray(col.size + 1).also { for (i in col.indices) it[i + 1] = it[i] + col[i] }
            fun integ(t: Double): Double { if (t <= 0) return 0.0; if (t >= col.size) return pre[col.size]; val i = t.toInt(); return pre[i] + (t - i) * col[i] }
            val r = DoubleArray(n) { i -> val a = i / scale; val b = (i + 1) / scale; (integ(b) - integ(a)) / (b - a) }
            val win = 40
            val d = DoubleArray(n) { i ->
                var lo = 1e9; var hi = -1e9
                for (k in max(0, i - win)..min(n - 1, i + win)) { lo = min(lo, r[k]); hi = max(hi, r[k]) }
                ((r[i] - lo) / max(40.0, hi - lo)).coerceIn(0.0, 1.0)
            }
            val ff = d.indexOfFirst { it > 0.5 }; val ll = d.indexOfLast { it > 0.5 }
            out += Profile("band${"%.2f".format(b0)}", d, ff, ll)
            val rd = d.reversedArray()
            out += Profile("band${"%.2f".format(b0)}-rev", rd, n - 1 - ll, n - 1 - ff)
        }
        return out
    }

    class Result(
        val structure: Gs1Structure, val tracking: String, val corrections: Int, val margin: Double,
        val meanSse: Double, val profile: String, val widths: IntArray,
    ) {
        override fun toString() = "$tracking [$structure] corr=$corrections margin=${"%.1f".format(margin)} sse=${"%.3f".format(meanSse)} $profile"
    }

    private class Scorer(val p: Profile) {
        val cache = HashMap<Long, DoubleArray>()
        val sseCache = HashMap<Long, DoubleArray>()
        /** Log-score per value 0..105 for an 11-module symbol at [x] of width [w], and the best squared error per sample. */
        fun em(x: Int, w: Int): DoubleArray = cache.getOrPut(x.toLong() * 100000 + w) {
            val n = 11 * SPM; val obs = DoubleArray(n) { j -> val a = x + j * w.toDouble() / n; val b = x + (j + 1) * w.toDouble() / n; (p.integral(b) - p.integral(a)) / (b - a) }
            val sc = DoubleArray(106); val ss = DoubleArray(106)
            for (v in 0 until 106) {
                var best = Double.NEGATIVE_INFINITY; var bs = 0.0
                for (va in variants[v]) {
                    var e = 0.0; val t = va.t
                    for (j in 0 until n) { val dd = obs[j] - t[j]; e += dd * dd }
                    val s = -KSSE * e - va.pen
                    if (s > best) { best = s; bs = e / n }
                }
                sc[v] = best; ss[v] = bs
            }
            sseCache[x.toLong() * 100000 + w] = ss
            sc
        }
        fun stop(x: Int, w: Int): Pair<Double, Double> {
            val n = 13 * SPM; val len = w * 13.0 / 11
            val obs = DoubleArray(n) { j -> val a = x + j * len / n; val b = x + (j + 1) * len / n; (p.integral(b) - p.integral(a)) / (b - a) }
            var best = Double.NEGATIVE_INFINITY; var bs = 0.0
            for (va in variants[Code128.STOP]) {
                var e = 0.0; for (j in 0 until n) { val dd = obs[j] - va.t[j]; e += dd * dd }
                val s = -KSSE * e - va.pen; if (s > best) { best = s; bs = e / n }
            }
            return best to bs
        }
    }

    fun decode(profiles: List<Profile>, structures: List<Gs1Structure> = Gs1Structure.ALL): List<Result> {
        val out = ArrayList<Result>()
        for (p in profiles) {
            if (p.first < 0 || p.last - p.first < 100) continue
            val sc = Scorer(p)
            for (st in structures) out += decodeOne(sc, st) ?: continue
        }
        return out.sortedWith(compareBy<Result>({ it.corrections }, { -it.margin }, { it.meanSse }))
    }

    private fun allowed(st: Gs1Structure, slot: Int, nData: Int): IntRange? = null

    private fun decodeOne(sc: Scorer, st: Gs1Structure): Result? {
        val p = sc.p
        val nData = st.slots.size               // data symbols before the checksum
        val nSlots = nData + 3                  // start, data..., check, stop
        val modules = 11 * (nData + 2) + 13
        val w0 = 11.0 * (p.last - p.first + 1) / modules
        val wmin = (w0 * WMIN).toInt(); val wmax = (w0 * WMAX).roundToInt() + 1
        val size = p.d.size + wmax * 2 + 2
        fun allows(s: Int, v: Int): Boolean = when {
            s == 0 -> v == Code128.START_C
            s <= nData -> st.allows(s - 1, v)
            else -> v in 0..102                 // checksum symbol
        }
        val allowedLists = Array(nData + 2) { s -> (0 until 106).filter { allows(s, it) }.toIntArray() }
        val dp = Array(nSlots) { DoubleArray(size) { Double.NEGATIVE_INFINITY } }
        val back = Array(nSlots) { IntArray(size) { -1 } }
        for (x in max(0, p.first - 3)..p.first + 3) dp[0][x] = 0.0
        for (s in 0 until nSlots - 1) {
            val remaining = nSlots - 1 - s  // slots after this one
            for (x in 0 until size) {
                val base = dp[s][x]; if (base == Double.NEGATIVE_INFINITY) continue
                for (w in wmin..wmax) {
                    val nx = x + w
                    // Feasibility: the rest (incl. stop at 13/11) must fit before last.
                    val restMin = (remaining - 1) * wmin + wmin * 13 / 11; val restMax = (remaining - 1) * wmax + wmax * 13 / 11
                    if (nx + restMin > p.last + 6 || nx + restMax < p.last - 6) continue
                    if (nx + 2 * wmax >= size) continue
                    val e = sc.em(x, w); var best = Double.NEGATIVE_INFINITY
                    for (v in allowedLists[s]) if (e[v] > best) best = e[v]
                    val r = ln(w / w0); val tot = base + best - LAM * r * r
                    if (tot > dp[s + 1][nx]) { dp[s + 1][nx] = tot; back[s + 1][nx] = x }
                }
            }
        }
        // Stop slot.
        var bestEnd = Double.NEGATIVE_INFINITY; var bx = -1; var bw = -1
        val sLast = nSlots - 1
        for (x in 0 until size) {
            val base = dp[sLast][x]; if (base == Double.NEGATIVE_INFINITY) continue
            for (w in wmin..wmax) {
                val end = x + w * 13.0 / 11
                if (end < p.last - 3 || end > p.last + 4) continue
                val r = ln(w / w0); val tot = base + sc.stop(x, w).first - LAM * r * r
                if (tot > bestEnd) { bestEnd = tot; bx = x; bw = w }
            }
        }
        if (bx < 0) return null
        val xs = IntArray(nSlots); xs[sLast] = bx
        for (s in sLast downTo 1) xs[s - 1] = back[s][xs[s]]
        val ws = IntArray(nSlots) { if (it < sLast) xs[it + 1] - xs[it] else bw }
        // Per-slot score vectors along the segmentation.
        val e = Array(nData + 2) { s -> sc.em(xs[s], ws[s]) }
        // Constrained Viterbi: state = checksum (mod 103) * 10 + mod-10 sum.
        val NS = 103 * 10
        var cur = DoubleArray(NS) { Double.NEGATIVE_INFINITY }
        cur[(Code128.START_C % 103) * 10] = 0.0
        val bp = Array(nData) { IntArray(NS) { -1 } }; val bv = Array(nData) { IntArray(NS) { -1 } }
        for (i in 0 until nData) {
            val nxt = DoubleArray(NS) { Double.NEGATIVE_INFINITY }
            val slot = st.slots[i]; val wgt = i + 1
            val (wt, wu) = if (slot is Gs1Structure.Slot.Pair) st.mod10Weight(slot.digitIndex) to st.mod10Weight(slot.digitIndex + 1) else 0 to 0
            val ev = e[i + 1]
            for (s in 0 until NS) {
                val a = cur[s]; if (a == Double.NEGATIVE_INFINITY) continue
                val cs = s / 10; val m = s % 10
                for (v in allowedLists[i + 1]) {
                    val ncs = (cs + wgt * v) % 103
                    val nm = if (v < 100) (m + wt * (v / 10) + wu * (v % 10)) % 10 else m
                    val ns = ncs * 10 + nm; val t = a + ev[v]
                    if (t > nxt[ns]) { nxt[ns] = t; bp[i][ns] = s; bv[i][ns] = v }
                }
            }
            cur = nxt
        }
        var best = Double.NEGATIVE_INFINITY; var bs = -1
        val ec = e[nData + 1]
        for (cs in 0 until 103) { val s = cs * 10; if (cur[s] == Double.NEGATIVE_INFINITY) continue; val t = cur[s] + ec[cs]; if (t > best) { best = t; bs = s } }
        if (bs < 0) return null
        val vals = IntArray(nData + 1); vals[nData] = bs / 10
        var s = bs
        for (i in nData - 1 downTo 0) { vals[i] = bv[i][s]; s = bp[i][s] }
        // Free argmax and corrections.
        var free = 0.0; var corr = 0
        for (k in 0..nData) {
            val ev = e[k + 1]; var am = -1; var mx = Double.NEGATIVE_INFINITY
            for (v in allowedLists[k + 1]) if (ev[v] > mx) { mx = ev[v]; am = v }
            free += mx; if (ev[vals[k]] < mx - 1.0) corr++   // ties (closed-space variants) are not corrections
        }
        val digits = StringBuilder()
        for ((i, sl) in st.slots.withIndex()) if (sl is Gs1Structure.Slot.Pair) digits.append("%02d".format(vals[i]))
        val tracking = digits.substring(st.routingDigits)
        var sse = 0.0
        for (k in 0..nData + 1) sse += sc.sseCache[xs[k].toLong() * 100000 + ws[k]]!![if (k == 0) Code128.START_C else vals[k - 1]]
        sse += sc.stop(bx, bw).second
        return Result(st, tracking, corr, best - free, sse / (nData + 3), p.name, ws)
    }
}
