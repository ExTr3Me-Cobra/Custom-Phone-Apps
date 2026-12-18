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
    const val MAX_W = 1280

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

    /**
     * A model that only takes strips exactly [fixedW] wide (the phone's LiteRT copy) made to take any strip up to
     * that width: the strip is padded with white on the right and the marks for the padding are dropped.
     */
    fun fixedWidth(net: NetRunner, fixedW: Int): NetRunner = NetRunner { input, h, w ->
        if (w == fixedW) return@NetRunner net.run(input, h, w)
        require(w < fixedW) { "strip $w px wider than the model's $fixedW" }
        val x = FloatArray(h * fixedW) { 1f }
        for (r in 0 until h) System.arraycopy(input, r * w, x, r * fixedW, w)
        val out = net.run(x, h, fixedW)
        val mF = fixedW / STRIDE; val m = w / STRIDE; val rows = out.size / (mF * CHANNELS)
        FloatArray(rows * m * CHANNELS).also { o -> for (r in 0 until rows) System.arraycopy(out, r * mF * CHANNELS, o, r * m * CHANNELS, m * CHANNELS) }
    }

    /** One digit's place in the strip. [mark] = the model's centre mark there (0..1): low = no digit seen at this place. */
    class Place(val centre: Double, val pitch: Double, val top: Double, val bottom: Double, val mark: Double)
    class Fit(val places: List<Place>, val gapRatio: Double, val score: Double)

    private val GAP_RATIOS = doubleArrayOf(0.0, 0.2, 0.35, 0.5, 0.65, 0.8, 1.0, 1.25)
    private const val P_MIN = 9.0
    private const val P_MAX = 26.0
    /** The fit works in half strip pixels (positions and spacing), so a steady spacing adds up exactly. */
    private const val SUB = 2
    /** Cost of the spacing changing by one step (half a pixel) between neighbours: it may drift, not jump. */
    private const val DRIFT_COST = 0.04f
    private const val GAP_WEIGHT = 0.5f
    /** What a digit landing where the text reader boxed that position is worth (a hint: a mark counts for 1). */
    private const val HINT_WEIGHT = 0.2f

    /**
     * The number's shape laid over the marks: [n] digits in [groups], or null when fewer than a third of them
     * land on a mark. The digits may start before or end after the strip (a torn label). [hint]: where the text
     * reader boxed each position (strip u, NaN = not boxed); only a nudge, the marks decide.
     */
    fun align(marks: Marks, n: Int, groups: List<Int>, hint: DoubleArray? = null, why: ((String) -> Unit)? = null): Fit? {
        val m = marks.centre.size
        val margin = (10 * DIGIT).toInt()
        val wPx = m * STRIDE + 2 * margin
        val w = wPx * SUB
        // Marks per half pixel, with empty room either side for digits off the strip.
        fun spread(a: FloatArray) = FloatArray(w) { xi ->
            val t = (xi.toDouble() / SUB - margin - (STRIDE - 1) / 2.0) / STRIDE
            if (t < -0.5 || t > m - 0.5) 0f else { val j = floor(t).toInt().coerceIn(0, m - 1); val j1 = min(m - 1, j + 1); val f = (t - j).coerceIn(0.0, 1.0).toFloat(); a[j] * (1 - f) + a[j1] * f }
        }
        val heat = spread(marks.centre); val gap = spread(marks.gap)
        val boundary = BooleanArray(n).also { b -> var i = 0; for (g in groups) { i += g; if (i < n) b[i] = true } }   // digit i starts a group
        val k0 = (P_MIN * SUB).toInt(); val kN = ((P_MAX - P_MIN) * SUB).toInt() + 1
        // The reader's hint per digit as a bump around its place.
        val hintAt: Array<FloatArray?> = Array(n) { i ->
            val u = hint?.getOrNull(i)?.takeIf { !it.isNaN() } ?: return@Array null
            val c = (u + margin) * SUB
            FloatArray(w) { xi -> val d = (xi - c) / SUB; if (abs(d) > 20) 0f else HINT_WEIGHT * exp(-d * d / (2 * 6.0 * 6.0)).toFloat() }
        }
        // The reader's boxes also give the spacing roughly (from pairs of boxed positions): the fit stays near it.
        var kLo = 0; var kHi = kN - 1
        if (hint != null) {
            val idx = hint.indices.filter { !hint[it].isNaN() }
            val est = ArrayList<Double>()
            for (a in idx.indices) for (b in a + 1 until idx.size) { val i = idx[a]; val j = idx[b]; if (j - i >= 2) { val nb = (i + 1..j).count { boundary[it] }; est += (hint[j] - hint[i]) / (j - i + 0.5 * nb) } }
            if (est.size >= 3) { val p0 = est.sorted()[est.size / 2]
                if (p0 in P_MIN..P_MAX) { kLo = ((p0 * 0.78 - P_MIN) * SUB).toInt().coerceIn(0, kN - 1); kHi = ((p0 * 1.28 - P_MIN) * SUB).toInt().coerceIn(kLo, kN - 1) } }
        }
        var best: Fit? = null
        val neg = -1e9f
        for (r in GAP_RATIOS) {
            if (r > 0 && groups.size < 2) continue
            val h0 = hintAt[0]
            var cur = FloatArray(w * kN) { if (it % kN < kLo || it % kN > kHi) neg else heat[it / kN] + (h0?.get(it / kN) ?: 0f) }
            val back = Array(n) { ByteArray(w * kN) }
            for (i in 1 until n) {
                val nxt = FloatArray(w * kN) { neg }
                val bi = back[i]; val hi = hintAt[i]
                val isB = boundary[i] && r > 0
                for (k2 in kLo..kHi) {
                    val step = if (isB) ((k0 + k2) * (1 + r)).roundToInt() else k0 + k2
                    for (dk in -1..1) {
                        val k = k2 - dk; if (k < kLo || k > kHi) continue
                        val cost = if (dk != 0) DRIFT_COST else 0f
                        for (x2 in step until w) {
                            val x = x2 - step
                            val s0 = cur[x * kN + k]; if (s0 <= neg) continue
                            val gm = gap[(x + x2) / 2]
                            val s = s0 + heat[x2] - cost + (if (isB) GAP_WEIGHT * gm else -GAP_WEIGHT * gm) + (hi?.get(x2) ?: 0f)
                            val t = x2 * kN + k2
                            if (s > nxt[t]) { nxt[t] = s; bi[t] = (dk + 1).toByte() }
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
                val dk = back[i][x * kN + k].toInt() - 1
                val step = if (boundary[i] && r > 0) ((k0 + k) * (1 + r)).roundToInt() else k0 + k
                x -= step; k -= dk
            }
            val places = (0 until n).map { i ->
                // The mark's own peak near the fitted place.
                var c = xs[i].toDouble()
                val x0 = xs[i]
                if (x0 in 4 until w - 4 && heat[x0] >= 0.3f) {
                    var px = x0; for (d in -3..3) if (heat[x0 + d] > heat[px]) px = x0 + d
                    val a = heat[px - 1]; val b = heat[px]; val cc = heat[px + 1]; val den = a - 2 * b + cc
                    c = px + if (abs(den) > 1e-6) (0.5 * (a - cc) / den).coerceIn(-0.5, 0.5) else 0.0
                }
                val u = c / SUB - margin
                val j = ((u - (STRIDE - 1) / 2.0) / STRIDE).roundToInt()
                val inside = j in 0 until m
                Place(u, (k0 + ks[i]).toDouble() / SUB, if (inside) marks.top[j] * H.toDouble() else Double.NaN, if (inside) marks.bottom[j] * H.toDouble() else Double.NaN,
                    heat[x0].toDouble())
            }
            best = Fit(places, r, bs.toDouble())
        }
        val f0 = best ?: run { why?.invoke("no fit"); return null }
        val seen = f0.places.count { it.mark >= 0.5 }
        if (seen < max(4, n / 3)) { why?.invoke("only $seen of $n digits marked"); return null }
        return settleUnmarked(f0, boundary)
    }

    /**
     * Digits with no mark (worn off, torn away) take their place from the marked ones: the line's own spacing,
     * group gap and stretch, fitted through every marked digit, instead of the last few steps of the fit.
     */
    private fun settleUnmarked(f: Fit, boundary: BooleanArray): Fit {
        val p = f.places; val n = p.size
        val marked = p.indices.filter { p[it].mark >= 0.5 }
        if (marked.size < 6 || marked.size == n) return f
        val nb = IntArray(n).also { var c = 0; for (i in 0 until n) { if (boundary[i]) c++; it[i] = c } }
        val curved = marked.size >= 10 && marked.last() - marked.first() >= 0.6 * n
        val useGap = f.gapRatio > 0 && marked.map { nb[it] }.distinct().size >= 3
        // centre = a + b * i [+ g * groups before i] [+ q * i^2], least squares over the marked digits.
        fun row(i: Int): DoubleArray { val v = ArrayList<Double>(); v += 1.0; v += i.toDouble(); if (useGap) v += nb[i].toDouble(); if (curved) v += (i.toDouble() * i); return v.toDoubleArray() }
        val dim = row(0).size
        val ata = Array(dim) { DoubleArray(dim + 1) }
        for (i in marked) { val rw = row(i); for (a in 0 until dim) { for (b in 0 until dim) ata[a][b] += rw[a] * rw[b]; ata[a][dim] += rw[a] * p[i].centre } }
        for (c in 0 until dim) {
            var piv = c; for (rr in c + 1 until dim) if (abs(ata[rr][c]) > abs(ata[piv][c])) piv = rr
            if (abs(ata[piv][c]) < 1e-9) return f
            val t = ata[c]; ata[c] = ata[piv]; ata[piv] = t
            for (rr in 0 until dim) if (rr != c) { val m = ata[rr][c] / ata[c][c]; for (cc in c..dim) ata[rr][cc] -= m * ata[c][cc] }
        }
        val beta = DoubleArray(dim) { ata[it][dim] / ata[it][it] }
        fun at(i: Int): Double { val rw = row(i); var s = 0.0; for (a in 0 until dim) s += beta[a] * rw[a]; return s }
        // Without a fitted gap term the fit's own gap stays in: offsets are taken relative to the nearest marked digit.
        val places = p.mapIndexed { i, pl ->
            if (pl.mark >= 0.5) pl else {
                val near = marked.minBy { abs(it - i) }
                val c = if (useGap) at(i) else p[near].centre + (at(i) - at(near)) + f.gapRatio * p[near].pitch * (nb[i] - nb[near])
                // Order kept: never past a neighbour's place.
                Place(c, pl.pitch, pl.top, pl.bottom, pl.mark)
            }
        }
        for (i in 1 until n) if (places[i].centre <= places[i - 1].centre) return f
        return Fit(places, f.gapRatio, f.score)
    }

    /**
     * Frame boxes for all [n] digits, or null (the caller keeps its own boxes). ([x0], [y0])-([x1], [y1]) = the
     * line through the digits the text reader boxed, [digitH] their height.
     */
    fun locate(net: NetRunner, frame: GrayImage, x0: Double, y0: Double, x1: Double, y1: Double, digitH: Double, n: Int, groups: List<Int>,
               why: ((String) -> Unit)? = null): Located? = locateWith({ marks(net, it) }, frame, x0, y0, x1, y1, digitH, n, groups, why)

    /** [locate] with the marks from [marker] (the model, or another way of marking digits along the strip). */
    fun locateWith(marker: (GrayImage) -> Marks, frame: GrayImage, x0: Double, y0: Double, x1: Double, y1: Double, digitH: Double, n: Int, groups: List<Int>,
               why: ((String) -> Unit)? = null, pad: Double = 4.0, hint: ((Strip) -> DoubleArray)? = null): Located? {
        fun cut(xa: Double, ya: Double, xb: Double, yb: Double, h: Double): Located? {
            val st = strip(frame, xa, ya, xb, yb, h, pad * digitH / h) ?: return null
            val fit = align(marker(st.img), n, groups, hint?.invoke(st)) ?: return null
            return Located(boxes(st, fit), fit, st)
        }
        fun marked(l: Located?) = l?.fit?.places?.count { it.mark >= 0.5 } ?: 0
        var best = cut(x0, y0, x1, y1, digitH)
        // The reader's line can be the wrong height or off-centre (a ruled line or a second text line caught in its
        // boxes): the strip is cut again at the height and centre the marks themselves show. No fit at all: other heights are tried.
        val seen = best?.fit?.places?.filter { it.mark >= 0.5 && !it.top.isNaN() && it.bottom - it.top >= 4 }.orEmpty()
        if (best != null && seen.size >= 4) {
            val hm = seen.map { it.bottom - it.top }.sorted()[seen.size / 2]; val vm = seen.map { (it.top + it.bottom) / 2 }.sorted()[seen.size / 2]
            if (hm < 0.85 * DIGIT || hm > 1.2 * DIGIT || abs(vm - H / 2.0) > 4) {
                val st = best.strip; val d = (vm - H / 2.0) * st.k
                val again = cut(x0 - d * st.uy, y0 + d * st.ux, x1 - d * st.uy, y1 + d * st.ux, digitH * hm / DIGIT)
                if (marked(again) >= marked(best)) { why?.invoke("strip cut again: digits %.0f px tall, not %.0f".format(digitH * hm / DIGIT, digitH)); best = again }
            }
        } else if (best == null) for (f in doubleArrayOf(0.6, 1.5, 0.45)) {
            val again = cut(x0, y0, x1, y1, digitH * f)
            if (marked(again) > marked(best)) best = again
        }
        if (best == null) why?.invoke("no fit at any strip height")
        return best
    }

    /** Test hook: the text reader's character boxes the Digit Cropper starts from (frame index, frame, boxes). */
    @JvmStatic @Volatile var TAP: ((Int, GrayImage, List<IntRect?>) -> Unit)? = null

    /** The Digit Locator Model, when one is loaded and switched on (null = the digit grid is used as before). */
    @JvmStatic @Volatile var NET: NetRunner? = null
        set(v) { field = v; MARKER = v?.let { n -> { s: GrayImage -> marks(n, s) } } }

    /** How the strip is marked when the Digit Locator is on (the model's marks, or another marker in tests). Null = off. */
    @JvmStatic @Volatile var MARKER: ((GrayImage) -> Marks)? = null

    /** The scan's recent answers, so the two places of a scan that ask for the same frame's boxes mark the strip once. */
    private val recent = java.util.Collections.synchronizedMap(object : LinkedHashMap<List<Any?>, Located?>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<List<Any?>, Located?>?) = size > 320 })   // a whole burst (the two places ask far apart in time), times the scans a test job runs side by side

    /** The Digit Locator's boxes for this frame when it is on, else null. */
    fun located(frame: GrayImage, boxes: List<IntRect?>, n: Int, groups: List<Int>, why: ((String) -> Unit)? = null): Located? {
        val marker = MARKER ?: return null
        val key = listOf(System.identityHashCode(frame), frame.width, frame.height, boxes, n, System.identityHashCode(marker))
        synchronized(recent) { if (recent.containsKey(key)) return recent[key] }
        val t0 = System.nanoTime()
        // Any failure (a model that won't take the strip, a bad output size) means "no fit": the digit grid places the boxes.
        val r = try { locateFromBoxes(marker, frame, boxes, n, groups, why) }
                catch (e: Exception) { why?.invoke("failed (${e.javaClass.simpleName}: ${e.message}); digit grid used"); failures.incrementAndGet(); null }
        spentNs.addAndGet(System.nanoTime() - t0); calls.incrementAndGet()
        recent[key] = r
        return r
    }

    /** Time and calls since [resetTimes] (the scan log's "digit locator" line; the phone's real cost). */
    private val spentNs = java.util.concurrent.atomic.AtomicLong(); private val calls = java.util.concurrent.atomic.AtomicInteger()
    private val failures = java.util.concurrent.atomic.AtomicInteger()
    fun resetTimes() { spentNs.set(0); calls.set(0); failures.set(0); recent.clear() }
    fun timeLine(): String? = calls.get().takeIf { it > 0 }?.let { c ->
        "digit locator: $c number lines placed in %.2f s (%.0f ms each)".format(spentNs.get() / 1e9, spentNs.get() / 1e6 / c) +
            (failures.get().takeIf { it > 0 }?.let { ", $it failed (digit grid used)" } ?: "") }

    /** [locate] along the line through the text reader's character [boxes] (any of them; which position each is doesn't matter). */
    fun locateFromBoxes(net: NetRunner, frame: GrayImage, boxes: List<IntRect?>, n: Int, groups: List<Int>, why: ((String) -> Unit)? = null): Located? =
        locateFromBoxes({ marks(net, it) }, frame, boxes, n, groups, why)

    fun locateFromBoxes(marker: (GrayImage) -> Marks, frame: GrayImage, boxes: List<IntRect?>, n: Int, groups: List<Int>, why: ((String) -> Unit)? = null): Located? {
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
        // Room for the digits the reader didn't box: the whole number may lie to either side of the ones it did.
        val spanned = (xb - xa) / (0.75 * h) + 1
        val pad = (4.0 + 0.85 * max(0.0, n * 1.15 - spanned)).coerceAtMost(n.toDouble())
        return locateWith(marker, frame, xa, ic + sl * xa, xb, ic + sl * xb, h, n, groups, why, pad) { st ->
            DoubleArray(n) { i -> boxes.getOrNull(i)?.takeIf { !it.isEmpty }?.let { b ->
                val dx = (b.left + b.right) / 2.0 - st.ox; val dy = (b.top + b.bottom) / 2.0 - st.oy
                (dx * st.ux + dy * st.uy) / st.k } ?: Double.NaN }
        }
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
