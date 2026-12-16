package com.labelrescue.core.fusion

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.NetRunner
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Digit Locator: where every printed digit of the number line sits, drawn by a vision model instead of worked out
 * from the text reader's character boxes.
 *
 * 1. The number line is cut out as a straight strip ([strip]): [H] px tall, digits about [DIGIT] px tall, with room
 *    left and right for digits the text reader missed.
 * 2. The Digit Locator Model marks, for every column of the strip, how likely a digit's centre is there, how likely
 *    the gap between two digit groups is there, and where the digits' top and bottom edges are.
 * 3. [align] lays the number's known shape (n digits in groups) over those marks. The spacing may stretch or shrink
 *    smoothly along the line (a label seen at an angle, curved over a package, wavy), the group gap is the label's
 *    own, and digits with no mark (worn off, torn away) still get their place from their neighbours.
 *
 * Unlike [DigitGrid] it needs no clear digits read by the text reader and doesn't depend on which position the
 * reader gave each character: only on roughly where the line is.
 */
object DigitLocator {
    const val H = 48
    const val DIGIT = 22.0
    const val STRIDE = 2
    const val CHANNELS = 4
    /** Widest strip the model is run on (strip pixels). */
    const val MAX_W = 960

    /** A straight cut-out of the number line. Strip point (u, v) -> frame point ([fx], [fy]); [k] = frame px per strip px. */
    class Strip(val img: GrayImage, val ox: Double, val oy: Double, val ux: Double, val uy: Double, val k: Double) {
        fun fx(u: Double, v: Double) = ox + k * (u * ux - (v - H / 2.0) * uy)
        fun fy(u: Double, v: Double) = oy + k * (u * uy + (v - H / 2.0) * ux)
    }

    /**
     * The strip along the line from ([x0], [y0]) to ([x1], [y1]) (the centre of the first and the last digit known,
     * frame pixels) for digits [digitH] px tall, with [pad] digit heights of room at each end.
     */
    fun strip(frame: GrayImage, x0: Double, y0: Double, x1: Double, y1: Double, digitH: Double, pad: Double = 4.0): Strip? {
        val len = hypot(x1 - x0, y1 - y0)
        if (len < 1 || digitH < 4) return null
        val ux = (x1 - x0) / len; val uy = (y1 - y0) / len
        val k = digitH / DIGIT
        var p = pad * digitH
        var w = ceil((len + 2 * p) / k).toInt()
        if (w > MAX_W) { p = max(0.5 * digitH, (MAX_W * k - len) / 2); w = min(MAX_W, ceil((len + 2 * p) / k).toInt()) }
        w = (w + 3) / 4 * 4
        if (w < 32) return null
        val ox = x0 - p * ux; val oy = y0 - p * uy
        val img = GrayImage(w, H)
        val s = Strip(img, ox, oy, ux, uy, k)
        // Shrinking by more than 1.5x: each strip pixel is the mean of 2x2 frame samples (no aliasing of thin strokes).
        val sub = if (k > 1.5) doubleArrayOf(-0.25, 0.25) else doubleArrayOf(0.0)
        for (v in 0 until H) for (u in 0 until w) {
            var a = 0.0
            for (dv in sub) for (du in sub) a += frame.sample(s.fx(u + 0.5 + du, v + 0.5 + dv), s.fy(u + 0.5 + du, v + 0.5 + dv), outside = 255)
            img[u, v] = (a / (sub.size * sub.size)).roundToInt().coerceIn(0, 255)
        }
        return Strip(normalized(img), ox, oy, ux, uy, k)
    }

    /** Contrast stretched so the darkest 2% is black and the brightest 10% white (photos differ in light). */
    fun normalized(img: GrayImage): GrayImage {
        val hist = IntArray(256); for (b in img.data) hist[b.toInt() and 0xFF]++
        val n = img.data.size
        var lo = 0; var acc = 0; while (lo < 255 && acc + hist[lo] < n * 0.02) acc += hist[lo++]
        var hi = 255; acc = 0; while (hi > 0 && acc + hist[hi] < n * 0.10) acc += hist[hi--]
        if (hi - lo < 24) return img
        val out = GrayImage(img.width, img.height)
        for (i in img.data.indices) out.data[i] = (((img.data[i].toInt() and 0xFF) - lo) * 255 / (hi - lo)).coerceIn(0, 255).toByte()
        return out
    }

    /** The model's marks per strip column block ([STRIDE] px each). */
    class Marks(val centre: FloatArray, val gap: FloatArray, val top: FloatArray, val bottom: FloatArray)

    fun marks(net: NetRunner, strip: GrayImage): Marks {
        val x = FloatArray(strip.width * strip.height) { (strip.data[it].toInt() and 0xFF) / 255f }
        val out = net.run(x, strip.height, strip.width)
        val m = strip.width / STRIDE
        val rows = out.size / (m * CHANNELS)
        fun ch(c: Int) = FloatArray(m) { j -> var a = 0f; for (r in 0 until rows) a += out[(r * m + j) * CHANNELS + c]; a / rows }
        return Marks(ch(0), ch(1), ch(2), ch(3))
    }

    /** One digit's place in the strip. [mark] = the model's centre mark there (0..1): low = no digit seen at this place. */
    class Place(val centre: Double, val pitch: Double, val top: Double, val bottom: Double, val mark: Double)
    class Fit(val places: List<Place>, val gapRatio: Double, val score: Double)

    private val GAP_RATIOS = doubleArrayOf(0.0, 0.2, 0.35, 0.5, 0.65, 0.8, 1.0, 1.25)
    private const val P_MIN = 9.0
    private const val P_MAX = 26.0
    private const val P_STEP = 0.5
    /** Cost of the spacing changing by one step between neighbours (it may drift, not jump). */
    private const val DRIFT_COST = 0.04
    private const val GAP_WEIGHT = 0.5

    /**
     * The number's shape laid over the marks: [n] digits in [groups], or null when fewer than a third of them
     * land on a mark. The digits may start before or end after the strip (a torn label).
     */
    fun align(marks: Marks, n: Int, groups: List<Int>, why: ((String) -> Unit)? = null): Fit? {
        val m = marks.centre.size
        val margin = (8 * DIGIT).toInt()
        val w = m * STRIDE + 2 * margin
        // Marks per strip pixel, with empty room either side for digits off the strip.
        fun spread(a: FloatArray) = FloatArray(w) { x ->
            val t = (x - margin - (STRIDE - 1) / 2.0) / STRIDE
            if (t < -0.5 || t > m - 0.5) 0f else { val j = floor(t).toInt().coerceIn(0, m - 1); val j1 = min(m - 1, j + 1); val f = (t - j).coerceIn(0.0, 1.0).toFloat(); a[j] * (1 - f) + a[j1] * f }
        }
        val heat = spread(marks.centre); val gap = spread(marks.gap)
        val boundary = BooleanArray(n).also { b -> var i = 0; for (g in groups) { i += g; if (i < n) b[i] = true } }   // digit i starts a group
        val kN = ((P_MAX - P_MIN) / P_STEP).toInt() + 1
        var best: Fit? = null
        val neg = -1e9f
        for (r in GAP_RATIOS) {
            if (r > 0 && groups.size < 2) continue
            var cur = FloatArray(w * kN) { heat[it / kN] }
            val back = Array(n) { ByteArray(w * kN) }
            for (i in 1 until n) {
                val nxt = FloatArray(w * kN) { neg }
                val bi = back[i]
                val mul = if (boundary[i]) 1 + r else 1.0
                for (x in 0 until w) for (k in 0 until kN) {
                    val s0 = cur[x * kN + k]; if (s0 <= neg) continue
                    for (dk in -1..1) {
                        val k2 = k + dk; if (k2 < 0 || k2 >= kN) continue
                        val step = (P_MIN + k2 * P_STEP) * mul
                        val f = floor(step).toInt()
                        for (c in 0..1) {
                            val x2 = x + f + c; if (x2 >= w) continue
                            val mid = (x + x2) / 2
                            val s = s0 + heat[x2] - (if (dk != 0) DRIFT_COST.toFloat() else 0f) + (if (boundary[i] && r > 0) GAP_WEIGHT.toFloat() * gap[mid] else -GAP_WEIGHT.toFloat() * gap[mid])
                            val t = x2 * kN + k2
                            if (s > nxt[t]) { nxt[t] = s; bi[t] = ((dk + 1) * 2 + c).toByte() }
                        }
                    }
                }
                cur = nxt
            }
            var bt = -1; var bs = neg
            for (t in cur.indices) if (cur[t] > bs) { bs = cur[t]; bt = t }
            if (bt < 0 || (best != null && bs <= best.score)) continue
            // Walk back.
            val xs = IntArray(n); val ks = IntArray(n)
            var x = bt / kN; var k = bt % kN
            for (i in n - 1 downTo 0) {
                xs[i] = x; ks[i] = k
                if (i == 0) break
                val ch = back[i][x * kN + k].toInt(); val dk = ch / 2 - 1; val c = ch % 2
                val step = (P_MIN + k * P_STEP) * (if (boundary[i]) 1 + r else 1.0)
                x -= floor(step).toInt() + c; k -= dk
            }
            val places = (0 until n).map { i ->
                // The mark's own peak near the fitted place (the fit moves in whole pixels).
                var c = xs[i].toDouble()
                val x0 = xs[i]
                if (x0 in 2 until w - 2 && heat[x0] >= 0.3f) {
                    var px = x0; for (d in -2..2) if (heat[x0 + d] > heat[px]) px = x0 + d
                    if (px in 1 until w - 1) {
                        val a = heat[px - 1]; val b = heat[px]; val cc = heat[px + 1]; val den = a - 2 * b + cc
                        c = px + if (abs(den) > 1e-6) (0.5 * (a - cc) / den).coerceIn(-0.5, 0.5) else 0.0
                    }
                }
                val u = c - margin + 0.5
                val j = ((u - (STRIDE - 1) / 2.0) / STRIDE).roundToInt()
                val inside = j in 0 until m
                Place(u, P_MIN + ks[i] * P_STEP, if (inside) marks.top[j] * H.toDouble() else Double.NaN, if (inside) marks.bottom[j] * H.toDouble() else Double.NaN,
                    if (x0 in 0 until w) heat[x0].toDouble() else 0.0)
            }
            best = Fit(places, r, bs.toDouble())
        }
        val f = best ?: run { why?.invoke("no fit"); return null }
        val seen = f.places.count { it.mark >= 0.5 }
        if (seen < max(4, n / 3)) { why?.invoke("only $seen of $n digits marked"); return null }
        return f
    }

    /**
     * Frame boxes for all [n] digits, or null (the caller keeps its own boxes). ([x0], [y0])-([x1], [y1]) = the
     * line through the digits the text reader boxed, [digitH] their height.
     */
    fun locate(net: NetRunner, frame: GrayImage, x0: Double, y0: Double, x1: Double, y1: Double, digitH: Double, n: Int, groups: List<Int>,
               why: ((String) -> Unit)? = null): Located? {
        val st = strip(frame, x0, y0, x1, y1, digitH) ?: run { why?.invoke("no strip"); return null }
        val fit = align(marks(net, st.img), n, groups, why) ?: return null
        return Located(boxes(st, fit), fit, st)
    }

    /** The Digit Locator Model, when one is loaded and switched on (null = the digit grid is used as before). */
    @JvmStatic @Volatile var NET: NetRunner? = null

    /** [locate] along the line through the text reader's character [boxes] (any of them; which position each is doesn't matter). */
    fun locateFromBoxes(net: NetRunner, frame: GrayImage, boxes: List<IntRect?>, n: Int, groups: List<Int>, why: ((String) -> Unit)? = null): Located? {
        val bs = boxes.filterNotNull().filter { !it.isEmpty }.sortedBy { it.left + it.right }
        if (bs.size < 2) { why?.invoke("fewer than 2 reader boxes"); return null }
        val h = bs.map { it.height }.sorted()[bs.size / 2].toDouble()
        val cx = bs.map { (it.left + it.right) / 2.0 }; val cy = bs.map { (it.top + it.bottom) / 2.0 }
        // Slope: the median over box pairs at least 2 heights apart (one stray box doesn't tilt the line).
        val slopes = ArrayList<Double>()
        for (i in bs.indices) for (j in i + 1 until bs.size) if (cx[j] - cx[i] >= 2 * h) slopes += (cy[j] - cy[i]) / (cx[j] - cx[i])
        val sl = if (slopes.isEmpty()) 0.0 else slopes.sorted()[slopes.size / 2]
        val ic = cx.indices.map { cy[it] - sl * cx[it] }.sorted()[cx.size / 2]
        val xa = cx.first(); val xb = max(cx.last(), xa + 1)
        return locate(net, frame, xa, ic + sl * xa, xb, ic + sl * xb, h, n, groups, why)
    }

    class Located(val boxes: List<IntRect>, val fit: Fit, val strip: Strip) {
        /** Positions with no digit mark (worn off or off the label). */
        val unmarked: Set<Int> get() = fit.places.indices.filter { fit.places[it].mark < 0.25 }.toSet()
    }

    /** Each fitted place as a frame box: as wide as the digit's cell, top and bottom from the marked edges (smoothed along the line). */
    fun boxes(st: Strip, fit: Fit): List<IntRect> {
        val p = fit.places; val n = p.size
        val good = p.indices.filter { p[it].mark >= 0.5 && !p[it].top.isNaN() && p[it].bottom - p[it].top >= 6 }
        // Edges along the line: a straight fit through the marked digits' edges, with each digit pulled toward its own.
        fun lineFit(v: (Place) -> Double): (Double) -> Double {
            if (good.size < 2) { val c = if (good.isEmpty()) Double.NaN else v(p[good[0]]); return { c } }
            val mx = good.map { p[it].centre }.average(); val my = good.map { v(p[it]) }.average()
            val sxx = good.sumOf { (p[it].centre - mx) * (p[it].centre - mx) }
            val sl = if (sxx < 1e-6) 0.0 else good.sumOf { (p[it].centre - mx) * (v(p[it]) - my) } / sxx
            return { c -> my + sl * (c - mx) }
        }
        val topL = lineFit { it.top }; val botL = lineFit { it.bottom }
        return (0 until n).map { i ->
            val c = p[i].centre
            val half = 0.5 * (if (i > 0 && i < n - 1) min(p[i].centre - p[i - 1].centre, p[i + 1].centre - p[i].centre) else if (i > 0) p[i].centre - p[i - 1].centre else if (n > 1) p[1].centre - p[0].centre else p[i].pitch)
                .coerceIn(0.6 * p[i].pitch, 1.1 * p[i].pitch)
            var top = topL(c); var bot = botL(c)
            if (top.isNaN() || bot.isNaN()) { top = (H - DIGIT) / 2; bot = (H + DIGIT) / 2 }
            if (i in good) { top = 0.5 * top + 0.5 * p[i].top; bot = 0.5 * bot + 0.5 * p[i].bottom }
            val us = doubleArrayOf(c - half, c + half); val vs = doubleArrayOf(top - 1, bot + 1)
            var l = Double.MAX_VALUE; var t = Double.MAX_VALUE; var rr = -Double.MAX_VALUE; var b = -Double.MAX_VALUE
            for (u in us) for (v in vs) { val fx = st.fx(u, v); val fy = st.fy(u, v); l = min(l, fx); rr = max(rr, fx); t = min(t, fy); b = max(b, fy) }
            IntRect(floor(l).toInt(), floor(t).toInt(), ceil(rr).toInt(), ceil(b).toInt())
        }
    }

    /** Training targets for one strip: digit boxes in strip pixels ([left, top, right, bottom]) and which digits start a group. */
    fun targets(width: Int, boxes: List<DoubleArray>, groupStart: Set<Int>): ByteArray {
        val m = width / STRIDE
        val y = ByteArray(m * CHANNELS)
        val cs = boxes.map { (it[0] + it[2]) / 2 }
        for (j in 0 until m) {
            val u = j * STRIDE + STRIDE / 2.0
            var h = 0.0; var near = -1; var nd = Double.MAX_VALUE
            for ((i, c) in cs.withIndex()) { val d = abs(u - c); h = max(h, exp(-d * d / (2 * 2.0 * 2.0))); if (d < nd) { nd = d; near = i } }
            var g = 0.0
            for (i in groupStart) if (i in 1 until cs.size) { val c = (boxes[i - 1][2] + boxes[i][0]) / 2; val d = abs(u - c); g = max(g, exp(-d * d / (2 * 2.5 * 2.5))) }
            y[j * CHANNELS] = (h * 255).roundToInt().toByte(); y[j * CHANNELS + 1] = (g * 255).roundToInt().toByte()
            // Edges only near a digit (0 = not taught there).
            if (near >= 0 && nd <= (boxes[near][2] - boxes[near][0]) * 0.75 + 2) {
                y[j * CHANNELS + 2] = (boxes[near][1] / H * 255).roundToInt().coerceIn(1, 255).toByte()
                y[j * CHANNELS + 3] = (boxes[near][3] / H * 255).roundToInt().coerceIn(1, 255).toByte()
            }
        }
        return y
    }
}
