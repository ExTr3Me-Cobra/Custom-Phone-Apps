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
    data class Quad(val tl: Pt, val tr: Pt, val br: Pt, val bl: Pt) {
        val points get() = listOf(tl, tr, br, bl)
        /** Upright size the label warps to (mean of opposite sides). */
        val outW get() = ((dist(tl, tr) + dist(bl, br)) / 2).roundToInt()
        val outH get() = ((dist(tl, bl) + dist(tr, br)) / 2).roundToInt()
    }

    private fun dist(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)

    const val WORK = 320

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
        var area = 0
        val rowMin = IntArray(h) { -1 }; val rowMax = IntArray(h) { -1 }
        for (y in 0 until h) for (x in 0 until w) if (!outside[y * w + x]) {
            area++; if (rowMin[y] < 0) rowMin[y] = x; rowMax[y] = x
        }
        val pts = ArrayList<Pt>()
        for (y in 0 until h) if (rowMin[y] >= 0) { pts += Pt(rowMin[y].toDouble(), y.toDouble()); pts += Pt(rowMax[y] + 1.0, y.toDouble()) }
        for (y in h - 1 downTo 0) if (rowMin[y] >= 0) { pts += Pt(rowMax[y] + 1.0, y + 1.0); pts += Pt(rowMin[y].toDouble(), y + 1.0); break }
        for (y in 0 until h) if (rowMin[y] >= 0) { pts += Pt(rowMin[y].toDouble(), y.toDouble()); pts += Pt(rowMax[y] + 1.0, y.toDouble()); break }
        val quad = reduceToFour(hull(pts)) ?: run { why?.invoke("outline has under 4 corners"); return null }
        val qa = polyArea(quad)
        candidate?.let { val o = order(quad.map { Pt(it.x / f, it.y / f) }); it(Quad(o[0], o[1], o[2], o[3])) }
        val fill = area / qa
        if (fill < 0.90) { why?.invoke("patch fills only ${(fill * 100).roundToInt()}% of its four-sided shape"); return null }
        val edge = 0.02 * max(w, h)
        val onBorder = quad.count { it.x < edge || it.y < edge || it.x > w - edge || it.y > h - edge }
        if (onBorder >= 2) { why?.invoke("label runs off the photo ($onBorder corners at the edge)"); return null }
        val ordered = order(quad.map { Pt(it.x / f, it.y / f) })
        val q = Quad(ordered[0], ordered[1], ordered[2], ordered[3])
        if (min(q.outW, q.outH) < 0.15 * max(img.width, img.height)) { why?.invoke("label too thin"); return null }
        why?.invoke("label corners found (fills ${(fill * 100).roundToInt()}%, ${q.outW}x${q.outH})")
        return q
    }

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
        val out = GrayImage(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val X = x + 0.5; val Y = y + 0.5
            val d = m[6] * X + m[7] * Y + m[8]
            val u = (m[0] * X + m[1] * Y + m[2]) / d; val v = (m[3] * X + m[4] * Y + m[5]) / d
            out[x, y] = if (u < 0 || v < 0 || u > img.width - 1 || v > img.height - 1) 255 else img.sample(u, v).roundToInt()
        }
        return out
    }
}
