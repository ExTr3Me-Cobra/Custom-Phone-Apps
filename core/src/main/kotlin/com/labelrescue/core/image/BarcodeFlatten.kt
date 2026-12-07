package com.labelrescue.core.image

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The barcode as a ruler (owner, Dec 7: labels over a box corner, photos 20261204-155039 vs -155058). The bars
 * are long, straight and right above the printed number; even when the barcode doesn't decode, they show how
 * the label bends and shrinks at every point. Each column's bar top and bottom give two smooth curves; the
 * strip under the bars (where the number is) is resampled into a flat image whose scale follows the local bar
 * height, so a bent, tilted or receding number line comes out straight and even, as one line for the text
 * readers (the chunk-splitting on 155039 left no full read of the number).
 */
object BarcodeFlatten {
    /** A flattened strip and an approximate (least-squares affine) map back to the frame. */
    class Strip(val image: GrayImage, val toFrame: Affine, val barHeight: Double)

    /** Strip under the bars, from the bars' bottom to [depth] bar heights below; null if no clear bars. */
    fun numberStrip(frame: GrayImage, bar: IntRect, depth: Double = 0.32): Strip? {
        val h = bar.height
        if (h < 12 || bar.width < 40) return null
        val y0 = max(0, bar.top - h / 3); val y1 = min(frame.height, bar.bottom + h / 3)
        val x0 = max(0, bar.left); val x1 = min(frame.width, bar.right)
        if (x1 - x0 < 40) return null
        // Ink threshold from the barcode area itself.
        val vals = IntArray(((x1 - x0) / 2) * ((y1 - y0) / 2)); var n = 0
        for (y in y0 until y1 step 2) for (x in x0 until x1 step 2) if (n < vals.size) vals[n++] = frame[x, y]
        val s = vals.copyOf(n).sorted()
        if (s.isEmpty()) return null
        val lo = s[(s.size * 0.05).toInt()]; val hi = s[(s.size * 0.95).toInt()]
        if (hi - lo < 40) return null
        val t = (lo + hi) / 2
        // Per column: the longest dark vertical run (a bar), allowing 1-px breaks.
        val xs = ArrayList<Double>(); val tops = ArrayList<Double>(); val bots = ArrayList<Double>()
        val step = max(1, (x1 - x0) / 300)
        // The located box is often much taller than the bars: the bar height comes from the runs themselves
        // (the typical length among the longest 40%), and a column counts as a bar if its run is >= 70% of it.
        val runs = ArrayList<IntArray>()
        // Bars lean under perspective (0139: a straight column crossed only part of each bar): each column is
        // followed at the lean (x shift per row) that gives it the longest dark run.
        val yc = (y0 + y1) / 2.0
        val leans = (0..24).map { (if (it % 2 == 0) 1 else -1) * ((it + 1) / 2) * 0.03 }   // 0 first, then +-0.03, +-0.06 ...
        val runLean = ArrayList<Double>()
        for (x in x0 until x1 step step) {
            var best = intArrayOf(-1, -1); var bestLean = 0.0
            for (ln in leans) {
                var bestA = -1; var bestB = -1; var a = -1; var last = -10
                for (y in y0 until y1) {
                    val xx = (x + ln * (y - yc)).roundToInt()
                    if (xx < 0 || xx >= frame.width) continue
                    if (frame[xx, y] < t) {
                        if (a < 0 || y - last > 2) a = y
                        last = y
                        if (last - a > bestB - bestA) { bestA = a; bestB = last }
                    }
                }
                // A lean must clearly lengthen the run (>= 8%) over a smaller one, or noise picks random leans.
                val len = bestB - bestA; val cur = best[1] - best[0]
                if (best[0] < 0 || len > cur * (if (kotlin.math.abs(ln) > kotlin.math.abs(bestLean)) 1.08 else 1.0) ||
                    (len >= cur && kotlin.math.abs(ln) < kotlin.math.abs(bestLean))) { best = intArrayOf(bestA, bestB); bestLean = ln }
            }
            if (best[0] >= 0) {
                // Record the run by where it crosses its bottom, so the curves and the lean refer to the same x.
                val xb = x + bestLean * (best[1] + 1 - yc)
                runs += intArrayOf(xb.roundToInt(), best[0], best[1] + 1); runLean += bestLean
            }
        }
        if (runs.size < 15) return null
        val lens = runs.map { it[2] - it[1] }.sortedDescending()
        val barH = lens[(lens.size * 0.2).toInt()]
        if (barH < 12) return null
        val lns = ArrayList<Double>()
        for ((ri, r) in runs.withIndex()) if (r[2] - r[1] >= 0.7 * barH && r[2] - r[1] <= 1.3 * barH) {
            xs += r[0].toDouble(); tops += r[1].toDouble(); bots += r[2].toDouble(); lns += runLean[ri]
        }
        val order = xs.indices.sortedBy { xs[it] }
        val sx = order.map { xs[it] }; val st = order.map { tops[it] }; val sb = order.map { bots[it] }; val sl = order.map { lns[it] }
        xs.clear(); xs += sx; tops.clear(); tops += st; bots.clear(); bots += sb; lns.clear(); lns += sl
        if (xs.size < 15 || xs.last() - xs.first() < 0.4 * (x1 - x0)) return null
        val top = robustQuad(xs, tops) ?: return null
        val bot = robustQuad(xs, bots) ?: return null
        val lean = robustQuad(xs, lns) ?: return null
        val xa = xs.first() - 0.04 * (xs.last() - xs.first()); val xb = xs.last() + 0.04 * (xs.last() - xs.first())
        fun ev(c: DoubleArray, x: Double) = c[0] + c[1] * x + c[2] * x * x
        fun hAt(x: Double) = ev(bot, x) - ev(top, x)
        val hs = (0..20).map { hAt(xa + (xb - xa) * it / 20.0) }
        if (hs.any { it < 8 || it > 1.6 * barH || it < 0.5 * barH }) return null
        val h0 = hs.sorted()[hs.size / 2]
        // Output column u advances by h0/h(x) per frame pixel: equal scale where the label recedes.
        val us = ArrayList<Double>(); val xsOut = ArrayList<Double>()
        var u = 0.0; var x = xa
        while (x <= xb) { xsOut += x; us += u; u += h0 / hAt(x); x += 1.0 }
        val outW = u.roundToInt(); val outH = (depth * h0).roundToInt()
        if (outW < 40 || outH < 8) return null
        val img = GrayImage(outW, outH)
        var k = 0
        val pu = ArrayList<DoubleArray>()
        for (ou in 0 until outW) {
            while (k < us.size - 2 && us[k + 1] < ou) k++
            val f = if (us[k + 1] > us[k]) ((ou - us[k]) / (us[k + 1] - us[k])).coerceIn(0.0, 1.0) else 0.0
            val fx = xsOut[k] + f * (xsOut[k + 1] - xsOut[k])
            val yb = ev(bot, fx); val sc = hAt(fx) / h0
            for (ov in 0 until outH) {
                val fy = yb + ov * sc; val gx = fx + ev(lean, fx) * (fy - yb)   // continue along the bars' lean
                img[ou, ov] = frame.sample(gx, fy, 255).roundToInt().coerceIn(0, 255)
                if (ou % 8 == 0 && ov % 4 == 0) pu += doubleArrayOf(ou.toDouble(), ov.toDouble(), gx, fy)
            }
        }
        val aff = fitAffine(pu) ?: return null
        return Strip(img, aff, h0)
    }

    /** Least-squares affine (u, v) -> (x, y). */
    private fun fitAffine(p: List<DoubleArray>): Affine? {
        if (p.size < 3) return null
        val m = Array(3) { DoubleArray(3) }; val bx = DoubleArray(3); val by = DoubleArray(3)
        for (q in p) {
            val r = doubleArrayOf(q[0], q[1], 1.0)
            for (i in 0..2) { for (j in 0..2) m[i][j] += r[i] * r[j]; bx[i] += r[i] * q[2]; by[i] += r[i] * q[3] }
        }
        val cx = solve3(m, bx) ?: return null; val cy = solve3(m, by) ?: return null
        return Affine(cx[0], cx[1], cx[2], cy[0], cy[1], cy[2])
    }

    /** Quadratic y = c0 + c1 x + c2 x^2, three rounds dropping points beyond 3x the median residual. */
    private fun robustQuad(xs: List<Double>, ys: List<Double>): DoubleArray? {
        // A curve only when it fits clearly better than a straight line (a few outliers, like a dark box edge,
        // otherwise bend it into an arch that cuts through the bars; 155058, Dec 7).
        val line = robustFit(xs, ys, false) ?: return null
        val quad = robustFit(xs, ys, true) ?: return line
        fun med(c: DoubleArray) = xs.indices.map { abs(ys[it] - (c[0] + c[1] * xs[it] + c[2] * xs[it] * xs[it])) }.sorted()[xs.size / 2]
        return if (med(quad) < 0.6 * med(line)) quad else line
    }

    private fun robustFit(xs: List<Double>, ys: List<Double>, curved: Boolean): DoubleArray? {
        var keep = xs.indices.toList(); var c: DoubleArray? = null
        repeat(3) {
            if (keep.size < 6) return c
            val m = Array(3) { DoubleArray(3) }; val b = DoubleArray(3)
            for (i in keep) { val r = doubleArrayOf(1.0, xs[i], xs[i] * xs[i]); for (p in 0..2) { for (q in 0..2) m[p][q] += r[p] * r[q]; b[p] += r[p] * ys[i] } }
            if (!curved) { m[2][0] = 0.0; m[2][1] = 0.0; m[0][2] = 0.0; m[1][2] = 0.0; m[2][2] = 1.0; b[2] = 0.0 }
            c = solve3(m, b) ?: return c
            val res = keep.map { abs(ys[it] - (c!![0] + c!![1] * xs[it] + c!![2] * xs[it] * xs[it])) }
            val med = res.sorted()[res.size / 2]
            keep = keep.filterIndexed { j, _ -> res[j] <= max(1.0, 3 * med) }
        }
        return c
    }

    private fun solve3(m0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
        val m = Array(3) { m0[it].copyOf() }; val b = b0.copyOf()
        for (col in 0..2) {
            val piv = (col..2).maxBy { abs(m[it][col]) }
            if (abs(m[piv][col]) < 1e-12) return null
            val tr = m[col]; m[col] = m[piv]; m[piv] = tr; val tb = b[col]; b[col] = b[piv]; b[piv] = tb
            for (r in 0..2) if (r != col) { val f = m[r][col] / m[col][col]; for (c in col..2) m[r][c] -= f * m[col][c]; b[r] -= f * b[col] }
        }
        return DoubleArray(3) { b[it] / m[it][it] }
    }
}
