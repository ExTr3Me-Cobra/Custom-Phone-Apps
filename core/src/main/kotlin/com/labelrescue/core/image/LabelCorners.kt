package com.labelrescue.core.image

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Label Corner Finder (whole-label perspective correction, step 1; owner's plan Dec 7).
 * Finds the four corners of the shipping label (white paper) in a photo, so the label can be warped to
 * an upright rectangle before any cutting or reading. Works on a small copy (~320 px): paper with print,
 * averaged down, is brighter than cardboard/tape; the bright patch at the middle of the photo is taken,
 * its holes filled, its outline's convex hull cut down to the four-sided shape that keeps the most area.
 * Gives up (null) when the label isn't clearly a four-sided patch: too small, not filling its own
 * four-sided shape (torn/odd outline, label on white mailer), or running off the photo on two or more
 * corners (close-ups: the perspective can't be told from the outline).
 */
object LabelCorners {
    data class Pt(val x: Double, val y: Double)

    /** Corners in photo pixels, in order top-left, top-right, bottom-right, bottom-left. */
    data class Quad(val tl: Pt, val tr: Pt, val br: Pt, val bl: Pt, val curves: List<Curve?>? = null) {
        val points get() = listOf(tl, tr, br, bl)
        /** Upright size the label warps to (mean of opposite sides). */
        val outW get() = ((dist(tl, tr) + dist(bl, br)) / 2).roundToInt()
        val outH get() = ((dist(tl, bl) + dist(tr, br)) / 2).roundToInt()
    }

    /**
     * A bowed side (label on a rounded package or a soft bag): point = o + s*u + d(s)*n with d(s) = c0 + c1*s + c2*s^2
     * (u along the side, n across it; photo pixels). Sides are numbered top, right, bottom, left.
     */
    data class Curve(val o: Pt, val u: Pt, val n: Pt, val c0: Double, val c1: Double, val c2: Double) {
        fun at(s: Double) = (c0 + c1 * s + c2 * s * s).let { d -> Pt(o.x + s * u.x + d * n.x, o.y + s * u.y + d * n.y) }
        /** The curve's offset from point p, measured across the side (curve point minus p). */
        fun offset(p: Pt): Pt {
            val s = (p.x - o.x) * u.x + (p.y - o.y) * u.y; val d = (p.x - o.x) * n.x + (p.y - o.y) * n.y
            val e = c0 + c1 * s + c2 * s * s - d
            return Pt(e * n.x, e * n.y)
        }
        fun scaled(k: Double) = Curve(Pt(o.x * k, o.y * k), u, n, c0 * k, c1, c2 / k)
    }

    private fun dist(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)

    const val WORK = 320
    @JvmStatic var MIN_OVERLAP = 0.92
    /** A flat label photographed by hand: opposite sides nearly parallel and of similar length. */
    @JvmStatic var MAX_BEND = 7.0
    @JvmStatic var MIN_SIDE_RATIO = 0.85
    /** Edge stage (Dec 13): corners from the paper's border lines, plus a self-check of the warped label. */
    @JvmStatic var EDGES = true
    @JvmStatic var MIN_OVERLAP_EDGES = 0.80
    @JvmStatic var MIN_EDGE_SUPPORT = 0.55
    const val EDGE_WORK = 800
    private const val FAR = 18
    /** Search band either side of the rough side, as a share of the label's shorter side. */
    @JvmStatic var EDGE_BAND = 0.2
    @JvmStatic var MIN_STEP = 18.0
    @JvmStatic var MIN_INK = 0.02
    @JvmStatic var MAX_SKEW = 2.5
    /**
     * Known label shapes (long/short side), measured on the eye-checked right warps of the owner's whole-label photos
     * (Dec 13, 38 labels, upright and sideways alike: 4x6 USPS ~1.5 is most of them). Photos add perspective, so each
     * counts within SHAPE_TOL. Grow this list from new whole-label photos.
     */
    @JvmStatic var KNOWN_SHAPES = doubleArrayOf(1.31, 1.38, 1.44, 1.49, 1.54, 1.58, 1.73, 2.0)
    @JvmStatic var SHAPE_TOL = 0.04
    @JvmStatic var SHAPE_FIT = true
    /** Border Rescue: re-find the borders of an outline the old rules reject (see find). */
    @JvmStatic var RESCUE = true
    /** Curved Edge Fit: a side whose border points follow a bow clearly better than a line is fitted as a curve.
     *  Off (Dec 13 eye check, 200 photos): 16 of 18 curved warps looked the same, 1 better, 1 worse, and it changed which
     *  outlines pass (1 good warp lost, 3 bad added: box folds, a top-third crop). Kept behind this switch for curved items. */
    @JvmStatic var CURVES = false
    @JvmStatic var CURVE_GAIN = 0.10

    /** Largest angle between opposite sides (degrees) and smallest shorter/longer length ratio of opposite sides. */
    internal fun shape(q: Quad): Pair<Double, Double> {
        val p = q.points
        fun ang(a: Pt, b: Pt) = Math.toDegrees(kotlin.math.atan2(b.y - a.y, b.x - a.x))
        fun len(a: Pt, b: Pt) = kotlin.math.hypot(b.x - a.x, b.y - a.y)
        fun diff(a: Double, b: Double): Double { var d = kotlin.math.abs(a - b) % 360.0; if (d > 180) d = 360 - d; return min(d, 180 - d) }
        val bend = max(diff(ang(p[0], p[1]), ang(p[3], p[2])), diff(ang(p[1], p[2]), ang(p[0], p[3])))
        fun r(a: Double, b: Double) = min(a, b) / max(a, b)
        val ratio = min(r(len(p[0], p[1]), len(p[3], p[2])), r(len(p[1], p[2]), len(p[0], p[3])))
        return bend to ratio
    }

    fun find(img: GrayImage, why: ((String) -> Unit)? = null, candidate: ((Quad) -> Unit)? = null): Quad? {
        val f = WORK.toDouble() / max(img.width, img.height)
        if (f >= 1.0) { why?.invoke("photo too small"); return null }
        // Brightest-then-darkest over a few pixels wipes out the print, leaving paper vs background.
        val s = close(img.scaled((img.width * f).roundToInt(), (img.height * f).roundToInt()), 3)
        val w = s.width; val h = s.height
        val t = Filters.otsu(IntArray(w * h) { s.data[it].toInt() and 0xFF })
        val bright = BooleanArray(w * h) { (s.data[it].toInt() and 0xFF) > t }
        // The bright patch nearest the middle of the photo (photos are aimed at the label).
        val comp = IntArray(w * h) { -1 }
        var best = -1; var bestScore = -1.0; var bestSize = 0
        val stack = IntArray(w * h)
        var id = 0
        for (start in 0 until w * h) {
            if (!bright[start] || comp[start] >= 0) continue
            var sp = 0; stack[sp++] = start; comp[start] = id
            var size = 0; var sx = 0.0; var sy = 0.0
            while (sp > 0) {
                val p = stack[--sp]; size++; sx += p % w; sy += p / w
                val x = p % w; val y = p / w
                if (x > 0 && bright[p - 1] && comp[p - 1] < 0) { comp[p - 1] = id; stack[sp++] = p - 1 }
                if (x < w - 1 && bright[p + 1] && comp[p + 1] < 0) { comp[p + 1] = id; stack[sp++] = p + 1 }
                if (y > 0 && bright[p - w] && comp[p - w] < 0) { comp[p - w] = id; stack[sp++] = p - w }
                if (y < h - 1 && bright[p + w] && comp[p + w] < 0) { comp[p + w] = id; stack[sp++] = p + w }
            }
            val cx = sx / size / w - 0.5; val cy = sy / size / h - 0.5
            val score = size / (1.0 + 4 * (cx * cx + cy * cy))
            if (score > bestScore) { bestScore = score; best = id; bestSize = size }
            id++
        }
        if (best < 0 || bestSize < 0.08 * w * h) { why?.invoke("no bright patch big enough"); return null }
        // Fill holes: everything not reachable from the border without crossing the patch.
        val outside = BooleanArray(w * h)
        var sp = 0
        fun push(p: Int) { if (!outside[p] && comp[p] != best) { outside[p] = true; stack[sp++] = p } }
        for (x in 0 until w) { push(x); push((h - 1) * w + x) }
        for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
        while (sp > 0) {
            val p = stack[--sp]; val x = p % w; val y = p / w
            if (x > 0) push(p - 1); if (x < w - 1) push(p + 1); if (y > 0) push(p - w); if (y < h - 1) push(p + w)
        }
        val rowMin = IntArray(h) { -1 }; val rowMax = IntArray(h) { -1 }
        for (y in 0 until h) for (x in 0 until w) if (!outside[y * w + x]) {
            if (rowMin[y] < 0) rowMin[y] = x; rowMax[y] = x
        }
        val pts = ArrayList<Pt>()
        for (y in 0 until h) if (rowMin[y] >= 0) { pts += Pt(rowMin[y].toDouble(), y.toDouble()); pts += Pt(rowMax[y] + 1.0, y.toDouble()) }
        for (y in h - 1 downTo 0) if (rowMin[y] >= 0) { pts += Pt(rowMax[y] + 1.0, y + 1.0); pts += Pt(rowMin[y].toDouble(), y + 1.0); break }
        for (y in 0 until h) if (rowMin[y] >= 0) { pts += Pt(rowMin[y].toDouble(), y.toDouble()); pts += Pt(rowMax[y] + 1.0, y.toDouble()); break }
        val hl = hull(pts)
        val mask = BooleanArray(w * h) { !outside[it] }
        // Two starting shapes (hull cut to four corners; hull points furthest out diagonally), each moved corner by
        // corner to cover the most paper and the least background (thin leaks onto tape or glare don't pay).
        val starts = listOfNotNull(reduceToFour(hl)?.let(::order), order(listOf(
            hl.minByOrNull { it.x + it.y }!!, hl.maxByOrNull { it.x - it.y }!!, hl.maxByOrNull { it.x + it.y }!!, hl.minByOrNull { it.x - it.y }!!)))
        val fits = starts.map { fit(it, mask, w, h) }
        val quad = fits.maxByOrNull { score(it, mask, w, h) } ?: run { why?.invoke("outline has under 4 corners"); return null }
        candidate?.let { val o = quad.map { Pt(it.x / f, it.y / f) }; it(Quad(o[0], o[1], o[2], o[3])) }
        val (inter, union) = overlap(quad, mask, w, h)
        val fill = inter.toDouble() / union
        if (fill < (if (EDGES) MIN_OVERLAP_EDGES else MIN_OVERLAP)) { why?.invoke("paper matches its four-sided shape only ${(fill * 100).roundToInt()}%"); return null }
        var q = Quad(Pt(quad[0].x / f, quad[0].y / f), Pt(quad[1].x / f, quad[1].y / f), Pt(quad[2].x / f, quad[2].y / f), Pt(quad[3].x / f, quad[3].y / f))
        var note = "matches ${(fill * 100).roundToInt()}%"
        val roughProblem = if (fill < MIN_OVERLAP) "paper matches its four-sided shape only ${(fill * 100).roundToInt()}%" else shapeProblem(img, q)
        if (EDGES) {
            // The bright patch only roughly places the label (it leaks onto bags, tape, stickers, stops at printed rules);
            // the paper's own border lines, found from contrast near each rough side, give the corners.
            val r = edgeFit(img, q)
            val sup = r.support.joinToString("/") { (it * 100).roundToInt().toString() }
            // An outline the old rules accept keeps rough lines where the border is faint; an outline they reject is
            // taken only when all four border lines are clearly found.
            val weak = r.support.indices.filter { r.support[it] < MIN_EDGE_SUPPORT && (roughProblem != null || !r.atBorder[it]) }
            if (roughProblem != null && weak.isNotEmpty()) {
                // Border Rescue (Dec 13): the rough outline is often wrong on one side only (white mailer, other paper
                // touching), with a corner snapped to the photo's corner. Re-find the borders from the lines found so
                // far; with three clear sides, the fourth is the clearest border parallel to its opposite side.
                val rescued = if (RESCUE) borderRescue(img, r, roughProblem) else null
                if (rescued == null) { why?.invoke("$roughProblem; label border not clear on ${weak.size} side(s) (edge support $sup%)"); return null }
                q = rescued.first; note = "matches ${(fill * 100).roundToInt()}%, edges $sup%, ${rescued.second}"
                shapeProblem(img, q)?.let { why?.invoke("border rescue: $it"); return null }
            } else {
                // Refined lines that break the shape rules fall back to the accepted rough outline.
                if (roughProblem == null && shapeProblem(img, r.quad) != null) note += ", rough outline kept (edges $sup%)"
                else {
                    q = r.quad; note = "matches ${(fill * 100).roundToInt()}%, edges $sup%"
                    q.curves?.let { c -> note += ", curved side(s) ${c.indices.filter { c[it] != null }.joinToString("+") { (it + 1).toString() }}" }
                }
            }
        } else if (roughProblem != null) { why?.invoke(roughProblem); return null }
        shapeProblem(img, q)?.let { why?.invoke(it); return null }
        if (EDGES && SHAPE_FIT) {
            // Label Shape Fit: an outline that matches no known label shape usually stopped at a printed rule or took
            // in a box face; try each known shape by sliding one side along its neighbours, keep the one whose new
            // side sits on the clearest paper border.
            val a = aspect(q)
            if (!knownShape(a)) {
                val fit = shapeFit(img, q) ?: run { why?.invoke("matches no known label shape (${"%.2f".format(a)} long/short) and no known shape finds a border"); return null }
                q = fit.first; note += ", shape ${"%.2f".format(a)} -> ${"%.2f".format(fit.second)} (border ${(fit.third * 100).roundToInt()}%)"
                shapeProblem(img, q)?.let { why?.invoke("shape fit: $it"); return null }
            }
        }
        val (bend, ratio) = shape(q)
        if (EDGES) {
            // Self-check: a real label warped upright has print on it and its text/barcode rows come out square.
            val small = warp(img, q, max(8, (q.outW * 400.0 / max(q.outW, q.outH)).roundToInt()), max(8, (q.outH * 400.0 / max(q.outW, q.outH)).roundToInt()))
            val ink = small.data.count { (it.toInt() and 0xFF) < 110 }.toDouble() / small.data.size
            if (ink < MIN_INK) { why?.invoke("warped label has no print (${(ink * 100).roundToInt()}% ink)"); return null }
            val skew = Filters.estimateSkew(small)
            if (abs(skew) > MAX_SKEW) { why?.invoke("print still tilted ${"%.1f".format(skew)} deg after warping"); return null }
            note += ", print ${"%.1f".format(skew)} deg"
        }
        why?.invoke("label corners found ($note, ${q.outW}x${q.outH}, sides ${bend.roundToInt()} deg, ${(ratio * 100).roundToInt()}%)")
        return q
    }

    /** The old outline rules: at most one photo side touched, not too thin, a flat label's shape. */
    private fun shapeProblem(img: GrayImage, q: Quad): String? {
        val ew = 0.02 * max(img.width, img.height)
        fun side(p: Pt) = when { p.y < ew -> 0; p.x > img.width - ew -> 1; p.y > img.height - ew -> 2; p.x < ew -> 3; else -> -1 }
        val sides = q.points.map(::side).filter { it >= 0 }
        // One side of the label at the photo's edge is fine (its corners are still along the right lines); more is a close-up.
        if (sides.size > 2 || (sides.size == 2 && sides[0] != sides[1])) return "label runs off the photo (${sides.size} corners at the edge)"
        if (min(q.outW, q.outH) < 0.15 * max(img.width, img.height)) return "label too thin"
        val (bend, ratio) = shape(q)
        if (bend > MAX_BEND || ratio < MIN_SIDE_RATIO) return "not a flat label's shape (sides ${bend.roundToInt()} deg apart, ${(ratio * 100).roundToInt()}% length)"
        return null
    }

    class EdgeFit(val quad: Quad, val support: DoubleArray, val atBorder: BooleanArray)

    /**
     * Each side's border line from contrast: across the side at ~48 places, the strongest bright-inside to
     * darker-outside step within a band either side of the rough line that does not turn bright again just beyond it
     * (printed rules and box print do), then the straight line through the most of those steps (RANSAC). A side
     * along the photo's edge with no border keeps its rough line. Support = share of places on the line.
     */
    fun edgeFit(img: GrayImage, rough: Quad): EdgeFit {
        val g = min(1.0, EDGE_WORK.toDouble() / max(img.width, img.height))
        val s = Filters.gaussianBlur(img.scaled((img.width * g).roundToInt(), (img.height * g).roundToInt()), 1.0)
        val p = rough.points.map { Pt(it.x * g, it.y * g) }
        val cx = p.sumOf { it.x } / 4; val cy = p.sumOf { it.y } / 4
        val band = max(8, (EDGE_BAND * min(rough.outW, rough.outH) * g).roundToInt())
        val lines = arrayOfNulls<Pair<Pt, Pt>>(4)
        val support = DoubleArray(4); val atBorder = BooleanArray(4)
        val curves = arrayOfNulls<Curve>(4)
        val n = 48
        for (i in 0 until 4) {
            val a = p[i]; val b = p[(i + 1) % 4]
            val len = max(1e-6, dist(a, b)); val ux = (b.x - a.x) / len; val uy = (b.y - a.y) / len
            var nx = -uy; var ny = ux
            if (((a.x + b.x) / 2 - cx) * nx + ((a.y + b.y) / 2 - cy) * ny < 0) { nx = -nx; ny = -ny }
            val bw = 0.02 * max(s.width, s.height)
            fun nearEdge(q: Pt) = q.x < bw || q.y < bw || q.x > s.width - bw || q.y > s.height - bw
            atBorder[i] = nearEdge(a) && nearEdge(b)
            val found = ArrayList<Pt>()
            val prof = DoubleArray(2 * band + 2 * FAR)
            for (k in 0 until n) {
                val t = 0.08 + 0.84 * k / (n - 1)
                val bx = a.x + t * (b.x - a.x); val by = a.y + t * (b.y - a.y)
                for (j in prof.indices) {
                    val d = j - band - FAR
                    val x = bx + d * nx; val y = by + d * ny
                    if (x < 0 || y < 0 || x > s.width - 1 || y > s.height - 1) { prof[j] = Double.NaN } else prof[j] = s.sample(x, y)
                }
                val bestD = bestStep(prof, band)
                if (bestD != null) found += Pt(bx + bestD * nx, by + bestD * ny)
            }
            val fit = ransacLine(found, 1.5)
            support[i] = fit.second.size.toDouble() / n
            lines[i] = if (fit.first != null && support[i] >= MIN_EDGE_SUPPORT) fit.first else a to b
            if (CURVES && fit.first != null) {
                val cf = ransacCurve(found, fit.first!!, Pt(nx, ny), 1.5)
                if (cf != null && cf.second.toDouble() / n >= max(MIN_EDGE_SUPPORT, support[i] + CURVE_GAIN)) {
                    // Bowed enough to matter (>= 2 px at 800 px) but not wild (<= 8% of the side).
                    val cu = cf.first; val l = dist(a, b)
                    val sa = (a.x - cu.o.x) * cu.u.x + (a.y - cu.o.y) * cu.u.y; val sb = (b.x - cu.o.x) * cu.u.x + (b.y - cu.o.y) * cu.u.y
                    val sag = abs(cu.c2) * (sb - sa) * (sb - sa) / 4
                    if (sag >= 2.0 && sag <= 0.08 * l) { curves[i] = cu; support[i] = cf.second.toDouble() / n }
                }
            }
        }
        val c = (0 until 4).map { i ->
            val l0 = lines[(i + 3) % 4]!!; val l1 = lines[i]!!
            val m = lineMeet(l0.first, l0.second, l1.first, l1.second) ?: p[i]
            curveMeet(curves[(i + 3) % 4], l0, curves[i], l1, m)
        }
        val o = c.map { Pt(it.x / g, it.y / g) }
        val cv = if (curves.any { it != null }) curves.map { it?.scaled(1 / g) } else null
        return EdgeFit(Quad(o[0], o[1], o[2], o[3], cv), support, atBorder)
    }

    /**
     * In a profile across a border (index j = offset + band + FAR, inside first), the offset of the strongest
     * bright-inside to darker-outside step within +-limit that does not turn bright again just beyond it.
     */
    private fun bestStep(prof: DoubleArray, band: Int, limit: Int = band): Int? {
        var bestD: Int? = null; var bestStep = MIN_STEP
        for (j in max(FAR, band + FAR - limit) until min(prof.size - FAR, band + FAR + limit + 1)) {
            var inn = 0.0; var out = 0.0
            for (m in 1..4) { inn += prof[j - m]; out += prof[j + m] }
            if (inn.isNaN() || out.isNaN()) continue
            inn /= 4; out /= 4
            val step = inn - out
            if (step < bestStep) continue
            // Brightness back up just beyond: a printed rule or a gap, not the paper's end (off the photo counts as dark).
            var back = false
            for (m in 4..FAR - 2) {
                val v = (prof[j + m] + prof[j + m + 1] + prof[j + m + 2]) / 3
                if (!v.isNaN() && v > inn - step * 0.4) { back = true; break }
            }
            if (back) continue
            bestStep = step; bestD = j - band - FAR
        }
        return bestD
    }

    /** Share of 48 places along a-b (800-px scale, image s) that sit on a paper border within +-tol px. */
    private fun borderSupport(s: GrayImage, a: Pt, b: Pt, cx: Double, cy: Double, tol: Int = 3): Double {
        val prof = DoubleArray(2 * tol + 2 * FAR)
        val len = max(1e-6, dist(a, b)); val ux = (b.x - a.x) / len; val uy = (b.y - a.y) / len
        var nx = -uy; var ny = ux
        if (((a.x + b.x) / 2 - cx) * nx + ((a.y + b.y) / 2 - cy) * ny < 0) { nx = -nx; ny = -ny }
        val n = 48; var hit = 0
        for (k in 0 until n) {
            val t = 0.08 + 0.84 * k / (n - 1)
            val bx = a.x + t * (b.x - a.x); val by = a.y + t * (b.y - a.y)
            for (j in prof.indices) {
                val d = j - tol - FAR; val x = bx + d * nx; val y = by + d * ny
                prof[j] = if (x < 0 || y < 0 || x > s.width - 1 || y > s.height - 1) Double.NaN else s.sample(x, y)
            }
            if (bestStep(prof, tol) != null) hit++
        }
        return hit.toDouble() / n
    }

    /**
     * Border Rescue for an outline the old rules reject: a second Edge Fit from the first one's lines; if all four
     * borders are then clear, that outline; if three are, the fourth side is slid parallel to its opposite side
     * (labels are photographed nearly square-on) to the place with the clearest paper border. The result still has
     * to pass the outline rules, the shape fit and the warp self-check.
     */
    private fun borderRescue(img: GrayImage, first: EdgeFit, roughProblem: String): Pair<Quad, String>? {
        fun weakOf(e: EdgeFit) = e.support.indices.filter { e.support[it] < MIN_EDGE_SUPPORT }
        var e = first
        if (weakOf(e).size > 1) {
            val again = edgeFit(img, e.quad)
            if (weakOf(again).size < weakOf(e).size) e = again
        }
        val weak = weakOf(e)
        val sup = e.support.joinToString("/") { (it * 100).roundToInt().toString() }
        if (weak.isEmpty()) return e.quad to "rescued by a second edge pass ($sup%)"
        if (weak.size > 1) return null
        val i = weak[0]
        val g = min(1.0, EDGE_WORK.toDouble() / max(img.width, img.height))
        val s = Filters.gaussianBlur(img.scaled((img.width * g).roundToInt(), (img.height * g).roundToInt()), 1.0)
        val c = e.quad.points.map { Pt(it.x * g, it.y * g) }
        // Side i runs c[i] -> c[i+1]; its neighbours are the lines c[i-1]-c[i] and c[i+1]-c[i+2]; opposite c[i+2]-c[i+3].
        val o0 = c[(i + 3) % 4]; val o1 = c[(i + 2) % 4]
        val ol = dist(o0, o1); if (ol < 10) return null
        val ux = (o1.x - o0.x) / ol; val uy = (o1.y - o0.y) / ol
        var nx = -uy; var ny = ux
        val mid = Pt((c[i].x + c[(i + 1) % 4].x) / 2, (c[i].y + c[(i + 1) % 4].y) / 2)
        if ((mid.x - o0.x) * nx + (mid.y - o0.y) * ny < 0) { nx = -nx; ny = -ny }
        val pa = c[(i + 3) % 4]; val qa = c[i]          // neighbour line through the opposite side's start
        val pb = c[(i + 2) % 4]; val qb = c[(i + 1) % 4]
        val tried = ArrayList<Triple<Pt, Pt, Double>>(); val dist0 = ArrayList<Double>()
        var d = 0.3 * ol
        while (d <= 3.0 * ol) {
            val l0 = Pt(o0.x + d * nx, o0.y + d * ny); val l1 = Pt(l0.x + ux, l0.y + uy)
            val na = lineMeet(pa, qa, l0, l1); val nb = lineMeet(pb, qb, l0, l1)
            d += 1.0
            if (na == null || nb == null) continue
            if (listOf(na, nb).any { it.x < 0 || it.y < 0 || it.x > s.width - 1 || it.y > s.height - 1 }) continue
            // The side's two ends must stay on the far side of the opposite corners (no crossed outline).
            if ((na.x - o0.x) * nx + (na.y - o0.y) * ny < 10 || (nb.x - o0.x) * nx + (nb.y - o0.y) * ny < 10) continue
            val cx = (na.x + nb.x + o0.x + o1.x) / 4; val cy = (na.y + nb.y + o0.y + o1.y) / 4
            tried += Triple(na, nb, borderSupport(s, na, nb, cx, cy)); dist0 += d
        }
        // The paper's edge is the outermost clear border: a printed rule or banner above a barcode inside the label
        // can be as clear, so take the farthest place nearly as clear as the clearest one.
        val top = tried.maxOfOrNull { it.third } ?: return null
        if (top < MIN_EDGE_SUPPORT) return null
        val bi = tried.indices.filter { tried[it].third >= max(MIN_EDGE_SUPPORT, 0.8 * top) }.maxByOrNull { dist0[it] }!!
        val b = tried[bi]
        val np = c.toMutableList(); np[i] = b.first; np[(i + 1) % 4] = b.second
        val o = np.map { Pt(it.x / g, it.y / g) }
        return Quad(o[0], o[1], o[2], o[3]) to "side ${i + 1} rebuilt parallel to its opposite (border ${(b.third * 100).roundToInt()}%, edges $sup%)"
    }

    internal fun aspect(q: Quad): Double = max(q.outW, q.outH).toDouble() / max(1, min(q.outW, q.outH))
    internal fun knownShape(a: Double) = KNOWN_SHAPES.any { abs(a / it - 1) <= SHAPE_TOL }

    /**
     * For each side and each known shape (either way round), slide that side along its two neighbours until the
     * outline has the shape, and measure how much of the moved side lies on a paper border (+-3 px at 800 px).
     * Returns the outline, its shape and its border share for the best one, if that share is >= MIN_EDGE_SUPPORT.
     */
    fun shapeFit(img: GrayImage, q: Quad): Triple<Quad, Double, Double>? {
        val g = min(1.0, EDGE_WORK.toDouble() / max(img.width, img.height))
        val s = Filters.gaussianBlur(img.scaled((img.width * g).roundToInt(), (img.height * g).roundToInt()), 1.0)
        val p = q.points.map { Pt(it.x * g, it.y * g) }
        val cx = p.sumOf { it.x } / 4; val cy = p.sumOf { it.y } / 4
        val tol = 3
        val prof = DoubleArray(2 * tol + 2 * FAR)
        fun support(a: Pt, b: Pt): Double {
            val len = max(1e-6, dist(a, b)); val ux = (b.x - a.x) / len; val uy = (b.y - a.y) / len
            var nx = -uy; var ny = ux
            if (((a.x + b.x) / 2 - cx) * nx + ((a.y + b.y) / 2 - cy) * ny < 0) { nx = -nx; ny = -ny }
            val n = 48; var hit = 0
            for (k in 0 until n) {
                val t = 0.08 + 0.84 * k / (n - 1)
                val bx = a.x + t * (b.x - a.x); val by = a.y + t * (b.y - a.y)
                for (j in prof.indices) {
                    val d = j - tol - FAR; val x = bx + d * nx; val y = by + d * ny
                    prof[j] = if (x < 0 || y < 0 || x > s.width - 1 || y > s.height - 1) Double.NaN else s.sample(x, y)
                }
                if (bestStep(prof, tol) != null) hit++
            }
            return hit.toDouble() / n
        }
        var best: Triple<Quad, Double, Double>? = null
        for (i in 0 until 4) {
            val a = p[i]; val b = p[(i + 1) % 4]; val c = p[(i + 2) % 4]; val d = p[(i + 3) % 4]
            val len = (dist(a, d) + dist(b, c)) / 2; val wid = (dist(a, b) + dist(c, d)) / 2
            if (len < 1 || wid < 1) continue
            for (r in KNOWN_SHAPES) for (target in doubleArrayOf(r * wid, wid / r)) {
                val k = target / len
                if (k < 0.5 || k > 2.5 || abs(k - 1) < 0.03) continue
                val na = Pt(d.x + (a.x - d.x) * k, d.y + (a.y - d.y) * k); val nb = Pt(c.x + (b.x - c.x) * k, c.y + (b.y - c.y) * k)
                if (listOf(na, nb).any { it.x < 0 || it.y < 0 || it.x > s.width - 1 || it.y > s.height - 1 }) continue
                val sup = support(na, nb)
                if (sup >= MIN_EDGE_SUPPORT && sup > (best?.third ?: 0.0)) {
                    val np = p.toMutableList(); np[i] = na; np[(i + 1) % 4] = nb
                    val o = np.map { Pt(it.x / g, it.y / g) }
                    val nq = Quad(o[0], o[1], o[2], o[3])
                    best = Triple(nq, aspect(nq), sup)
                }
            }
        }
        return best
    }

    /** The line through the most points (within tol px), refitted by least squares on those points. */
    private fun ransacLine(pts: List<Pt>, tol: Double): Pair<Pair<Pt, Pt>?, List<Pt>> {
        if (pts.size < 2) return null to emptyList()
        var best: List<Pt> = emptyList()
        for (i in pts.indices) for (j in i + 1 until pts.size) {
            val a = pts[i]; val b = pts[j]; val l = dist(a, b); if (l < 4) continue
            val nx = -(b.y - a.y) / l; val ny = (b.x - a.x) / l
            val inl = pts.filter { abs((it.x - a.x) * nx + (it.y - a.y) * ny) <= tol }
            if (inl.size > best.size) best = inl
        }
        if (best.size < 2) return null to emptyList()
        // Total least squares through the inliers.
        val mx = best.sumOf { it.x } / best.size; val my = best.sumOf { it.y } / best.size
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        for (q in best) { val dx = q.x - mx; val dy = q.y - my; sxx += dx * dx; syy += dy * dy; sxy += dx * dy }
        val th = 0.5 * kotlin.math.atan2(2 * sxy, sxx - syy)
        val dx = kotlin.math.cos(th); val dy = kotlin.math.sin(th)
        return (Pt(mx, my) to Pt(mx + dx * 100, my + dy * 100)) to best
    }

    /**
     * The parabola (in the line's frame) through the most points within tol px, refitted by least squares on them;
     * returns it with its inlier count. n = the side's outward normal.
     */
    private fun ransacCurve(pts: List<Pt>, line: Pair<Pt, Pt>, n0: Pt, tol: Double): Pair<Curve, Int>? {
        if (pts.size < 6) return null
        val o = line.first; val l = max(1e-9, dist(line.first, line.second))
        val u = Pt((line.second.x - o.x) / l, (line.second.y - o.y) / l)
        val n = Pt(-u.y, u.x).let { if (it.x * n0.x + it.y * n0.y < 0) Pt(-it.x, -it.y) else it }
        val sd = pts.map { Pt((it.x - o.x) * u.x + (it.y - o.y) * u.y, (it.x - o.x) * n.x + (it.y - o.y) * n.y) }
        fun solve(q: List<Pt>): DoubleArray? {
            // Least squares d = c0 + c1 s + c2 s^2 (s centred for stability).
            val m = q.sumOf { it.x } / q.size
            val a = Array(3) { DoubleArray(4) }
            for (p in q) { val x = p.x - m; val v = doubleArrayOf(1.0, x, x * x); for (r in 0..2) { for (c in 0..2) a[r][c] += v[r] * v[c]; a[r][3] += v[r] * p.y } }
            for (c in 0..2) {
                val piv = (c..2).maxByOrNull { abs(a[it][c]) }!!; val t = a[c]; a[c] = a[piv]; a[piv] = t
                if (abs(a[c][c]) < 1e-9) return null
                for (r in 0..2) if (r != c) { val k = a[r][c] / a[c][c]; for (j in c..3) a[r][j] -= k * a[c][j] }
            }
            val b0 = a[0][3] / a[0][0]; val b1 = a[1][3] / a[1][1]; val b2 = a[2][3] / a[2][2]
            return doubleArrayOf(b0 - b1 * m + b2 * m * m, b1 - 2 * b2 * m, b2)
        }
        fun inl(c: DoubleArray) = sd.filter { abs(c[0] + c[1] * it.x + c[2] * it.x * it.x - it.y) <= tol }
        val sorted = sd.sortedBy { it.x }
        var best: List<Pt> = emptyList()
        // Triples spread along the side (one from each third), every combination: deterministic.
        val k = sorted.size / 3
        val span = max(1.0, sorted.last().x - sorted.first().x)
        for (i in 0 until k) for (j in k until 2 * k) for (h in 2 * k until sorted.size) {
            val c = solve(listOf(sorted[i], sorted[j], sorted[h])) ?: continue
            if (abs(c[2]) * span * span / 4 > 0.1 * span) continue
            val q = inl(c); if (q.size > best.size) best = q
        }
        if (best.size < 6) return null
        var c = solve(best) ?: return null
        val again = inl(c); if (again.size >= best.size) { c = solve(again) ?: c; best = again }
        return Curve(o, u, n, c[0], c[1], c[2]) to best.size
    }

    /** Where two sides meet: for curves, refine the straight lines' meeting point along the curves' tangents. */
    private fun curveMeet(ca: Curve?, la: Pair<Pt, Pt>, cb: Curve?, lb: Pair<Pt, Pt>, start: Pt): Pt {
        if (ca == null && cb == null) return start
        fun tangentAt(c: Curve?, l: Pair<Pt, Pt>, p: Pt): Pair<Pt, Pt> {
            if (c == null) return l
            val s = (p.x - c.o.x) * c.u.x + (p.y - c.o.y) * c.u.y
            val q = c.at(s); val sl = c.c1 + 2 * c.c2 * s
            return q to Pt(q.x + c.u.x + sl * c.n.x, q.y + c.u.y + sl * c.n.y)
        }
        var p = start
        repeat(8) {
            val ta = tangentAt(ca, la, p); val tb = tangentAt(cb, lb, p)
            p = lineMeet(ta.first, ta.second, tb.first, tb.second) ?: return p
        }
        return if (dist(p, start) > 40) start else p
    }

    private fun inQuad(q: List<Pt>, x: Double, y: Double): Boolean {
        var pos = false; var neg = false
        for (i in 0 until 4) {
            val a = q[i]; val b = q[(i + 1) % 4]
            val c = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            if (c > 0) pos = true else if (c < 0) neg = true
            if (pos && neg) return false
        }
        return true
    }

    /** Paper pixels inside the shape, and paper-or-shape pixels (sampled every 2nd pixel). */
    private fun overlap(q: List<Pt>, m: BooleanArray, w: Int, h: Int): Pair<Int, Int> {
        var inter = 0; var union = 0
        for (y in 0 until h step 2) for (x in 0 until w step 2) {
            val a = m[y * w + x]; val b = inQuad(q, x + 0.5, y + 0.5)
            if (a && b) inter++; if (a || b) union++
        }
        return inter to max(1, union)
    }

    private fun score(q: List<Pt>, m: BooleanArray, w: Int, h: Int): Double {
        var s = 0.0
        val xs = q.map { it.x }; val ys = q.map { it.y }
        val x0 = max(0, xs.min().toInt()); val x1 = min(w - 1, xs.max().toInt() + 1)
        val y0 = max(0, ys.min().toInt()); val y1 = min(h - 1, ys.max().toInt() + 1)
        for (y in (y0 / 2) * 2..y1 step 2) for (x in (x0 / 2) * 2..x1 step 2) if (inQuad(q, x + 0.5, y + 0.5)) s += if (m[y * w + x]) 1.0 else -1.5
        // Outside the photo counts as background too (a label can't be warped from pixels that aren't there).
        return s
    }

    /** Moves one corner at a time (8 directions, steps 8 -> 1 px) while the score rises. */
    private fun fit(start: List<Pt>, m: BooleanArray, w: Int, h: Int): List<Pt> {
        val q = start.map { Pt(it.x.coerceIn(0.0, w.toDouble()), it.y.coerceIn(0.0, h.toDouble())) }.toMutableList()
        var best = score(q, m, w, h)
        for (step in intArrayOf(8, 4, 2, 1)) {
            var moved = true; var rounds = 0
            while (moved && rounds++ < 30) {
                moved = false
                for (i in 0 until 4) for ((dx, dy) in DIRS) {
                    val old = q[i]
                    q[i] = Pt((old.x + dx * step).coerceIn(0.0, w.toDouble()), (old.y + dy * step).coerceIn(0.0, h.toDouble()))
                    val sc = score(q, m, w, h)
                    if (sc > best + 1e-9) { best = sc; moved = true } else q[i] = old
                }
            }
        }
        return order(q)
    }

    private val DIRS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)

    /** Grey closing (max filter then min filter, square of radius r). */
    internal fun close(img: GrayImage, r: Int): GrayImage = extreme(extreme(img, r, true), r, false)

    private fun extreme(img: GrayImage, r: Int, max: Boolean): GrayImage {
        val w = img.width; val h = img.height
        val tmp = IntArray(w * h); val out = GrayImage(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = if (max) 0 else 255
            for (k in max(0, x - r)..min(w - 1, x + r)) { val p = img[k, y]; v = if (max) max(v, p) else min(v, p) }
            tmp[y * w + x] = v
        }
        for (y in 0 until h) for (x in 0 until w) {
            var v = if (max) 0 else 255
            for (k in max(0, y - r)..min(h - 1, y + r)) { val p = tmp[k * w + x]; v = if (max) max(v, p) else min(v, p) }
            out[x, y] = v
        }
        return out
    }

    private fun cross(o: Pt, a: Pt, b: Pt) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    /** Convex hull (monotone chain), counter-clockwise in image coordinates. */
    internal fun hull(points: List<Pt>): List<Pt> {
        val p = points.distinct().sortedWith(compareBy({ it.x }, { it.y }))
        if (p.size < 3) return p
        val lo = ArrayList<Pt>(); val up = ArrayList<Pt>()
        for (q in p) { while (lo.size >= 2 && cross(lo[lo.size - 2], lo[lo.size - 1], q) <= 0) lo.removeAt(lo.size - 1); lo += q }
        for (q in p.asReversed()) { while (up.size >= 2 && cross(up[up.size - 2], up[up.size - 1], q) <= 0) up.removeAt(up.size - 1); up += q }
        return lo.dropLast(1) + up.dropLast(1)
    }

    internal fun polyArea(p: List<Pt>): Double {
        var a = 0.0
        for (i in p.indices) { val j = (i + 1) % p.size; a += p[i].x * p[j].y - p[j].x * p[i].y }
        return abs(a) / 2
    }

    /**
     * Cuts a convex hull down to four corners: repeatedly drops the corner whose removal loses the least
     * area... except that dropping corners shrinks the shape, so each step instead replaces the two ends of
     * the shortest-loss edge by where their neighbouring edges meet (the area GROWS a little, keeping the
     * label's real corners where an edge was rounded off by a torn or curled corner) when that point is close.
     */
    internal fun reduceToFour(h0: List<Pt>): List<Pt>? {
        val h = h0.toMutableList()
        while (h.size > 4) {
            var bi = -1; var bCost = Double.MAX_VALUE; var bPt: Pt? = null
            for (i in h.indices) {
                val a = h[(i - 1 + h.size) % h.size]; val b = h[i]; val c = h[(i + 1) % h.size]; val d = h[(i + 2) % h.size]
                // Option 1: drop b (area lost = triangle a,b,c).
                val lose = abs(cross(a, b, c)) / 2
                if (lose < bCost) { bCost = lose; bi = i; bPt = null }
                // Option 2: replace edge b-c by the meeting point of lines a-b and c-d (area gained).
                val m = meet(a, b, c, d)
                if (m != null) {
                    val gain = abs(cross(b, m, c)) / 2
                    if (gain < bCost) { bCost = gain; bi = i; bPt = m }
                }
            }
            if (bi < 0) return null
            if (bPt == null) h.removeAt(bi)
            else { val ci = (bi + 1) % h.size; h[bi] = bPt; h.removeAt(ci) }
        }
        return if (h.size == 4) h else null
    }

    /** Where line a-b meets line c-d, if it lies beyond b and before c (convex side). */
    /** Where the infinite lines a-b and c-d cross (null if parallel). */
    private fun lineMeet(a: Pt, b: Pt, c: Pt, d: Pt): Pt? {
        val rx = b.x - a.x; val ry = b.y - a.y; val sx = d.x - c.x; val sy = d.y - c.y
        val den = rx * sy - ry * sx
        if (abs(den) < 1e-9) return null
        val t = ((c.x - a.x) * sy - (c.y - a.y) * sx) / den
        return Pt(a.x + t * rx, a.y + t * ry)
    }

    private fun meet(a: Pt, b: Pt, c: Pt, d: Pt): Pt? {
        val r = Pt(b.x - a.x, b.y - a.y); val s = Pt(d.x - c.x, d.y - c.y)
        val den = r.x * s.y - r.y * s.x
        if (abs(den) < 1e-9) return null
        val t = ((c.x - a.x) * s.y - (c.y - a.y) * s.x) / den
        val u = ((c.x - a.x) * r.y - (c.y - a.y) * r.x) / den
        if (t < 1.0 || u > 0.0) return null
        return Pt(a.x + t * r.x, a.y + t * r.y)
    }

    /** Orders four corners top-left, top-right, bottom-right, bottom-left. */
    internal fun order(p: List<Pt>): List<Pt> {
        val tl = p.minByOrNull { it.x + it.y }!!; val br = p.maxByOrNull { it.x + it.y }!!
        val rest = p.filter { it !== tl && it !== br }
        val tr = rest.maxByOrNull { it.x - it.y } ?: p[1]; val bl = rest.minByOrNull { it.x - it.y } ?: p[3]
        return listOf(tl, tr, br, bl)
    }

    /** 3x3 homography (row-major, h[8] = 1) mapping the upright rectangle (0..w, 0..h) onto the quad. */
    fun homography(q: Quad, w: Int, h: Int): DoubleArray {
        val src = listOf(Pt(0.0, 0.0), Pt(w.toDouble(), 0.0), Pt(w.toDouble(), h.toDouble()), Pt(0.0, h.toDouble()))
        val dst = q.points
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val (x, y) = src[i]; val (u, v) = dst[i]
            a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
            a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        }
        for (c in 0 until 8) {
            val p = (c until 8).maxByOrNull { abs(a[it][c]) }!!
            val tmp = a[c]; a[c] = a[p]; a[p] = tmp
            for (r in 0 until 8) if (r != c) {
                val k = a[r][c] / a[c][c]
                for (j in c..8) a[r][j] -= k * a[c][j]
            }
        }
        return DoubleArray(9) { if (it == 8) 1.0 else a[it][8] / a[it][it] }
    }

    /** The label warped to an upright rectangle (bilinear; outside the photo = white). */
    fun warp(img: GrayImage, q: Quad, w: Int = q.outW, h: Int = q.outH): GrayImage {
        val m = homography(q, w, h)
        fun hp(X: Double, Y: Double): Pt { val d = m[6] * X + m[7] * Y + m[8]; return Pt((m[0] * X + m[1] * Y + m[2]) / d, (m[3] * X + m[4] * Y + m[5]) / d) }
        // Bowed sides: each side's offset from its straight chord, blended across the label (Coons patch); it is zero
        // at the corners, so straight sides and the corners keep the plain homography.
        val cv = q.curves
        val zero = Pt(0.0, 0.0)
        fun off(c: Curve?, p: Pt) = c?.offset(p) ?: zero
        val top = if (cv == null) null else Array(w) { off(cv[0], hp(it + 0.5, 0.0)) }
        val bot = if (cv == null) null else Array(w) { off(cv[2], hp(it + 0.5, h.toDouble())) }
        val lef = if (cv == null) null else Array(h) { off(cv[3], hp(0.0, it + 0.5)) }
        val rig = if (cv == null) null else Array(h) { off(cv[1], hp(w.toDouble(), it + 0.5)) }
        val out = GrayImage(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val X = x + 0.5; val Y = y + 0.5
            val b = hp(X, Y)
            var u = b.x; var v = b.y
            if (cv != null) {
                val a = X / w; val c = Y / h
                u += (1 - c) * top!![x].x + c * bot!![x].x + (1 - a) * lef!![y].x + a * rig!![y].x
                v += (1 - c) * top[x].y + c * bot[x].y + (1 - a) * lef[y].y + a * rig[y].y
            }
            out[x, y] = if (u < 0 || v < 0 || u > img.width - 1 || v > img.height - 1) 255 else img.sample(u, v).roundToInt()
        }
        return out
    }
}
