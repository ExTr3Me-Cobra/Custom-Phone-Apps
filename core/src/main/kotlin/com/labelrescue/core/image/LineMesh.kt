package com.labelrescue.core.image

import com.labelrescue.core.image.LabelCorners.Pt
import com.labelrescue.core.image.LabelCorners.Quad
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Printed Line Mesh (Dec 16): the label's perspective from its own printing, for photos where the Label Corner
 * Finder sees no outline (white label on a white mailer, label filling the photo, torn edges).
 *
 * Long straight printed lines (rules, box edges, text baselines) and barcode bars form two families; under
 * perspective each family meets in a vanishing point. The quad is bounded by the outermost lines through each
 * vanishing point that still hold printing, so warping it makes the printing upright and square. No outline means
 * the label's own margin may be trimmed slightly; nothing printed is cut (a small pad is kept).
 * Returns null when the printing doesn't give two clear families or the photo is already square.
 */
object LineMesh {
    class Seg(val theta: Double, val rho: Double, val a: Pt, val b: Pt, val hits: Int) {
        val dir get() = Pt(b.x - a.x, b.y - a.y).let { val l = hypot(it.x, it.y); Pt(it.x / l, it.y / l) }
        val mid get() = Pt((a.x + b.x) / 2, (a.y + b.y) / 2)
    }

    /** Lines in each family that must agree on a vanishing point. */
    const val MIN_LINES = 3
    /** Angle error (degrees) a line may have against its family's vanishing point. */
    const val VP_TOL_DEG = 1.0
    /** Share of each family's printing (by edge votes) that must meet at its vanishing point (one flat plane). */
    // Dec 16 sheets: does not split folds from good warps (good 41.3 at 38%, bad 52-60%), so no threshold.
    @JvmStatic var MIN_AGREE = 0.0
    /** Margin around the printing's bounds (1.18 = 18% out from the middle): number lines the mesh missed at the edge stay in. */
    const val PAD = 1.18

    fun find(img: GrayImage, why: ((String) -> Unit)? = null, segs: ((List<Seg>) -> Unit)? = null): Quad? {
        val s = min(1.0, 900.0 / max(img.width, img.height))
        val sm = if (s < 1.0) img.scaled(max(1, (img.width * s).roundToInt()), max(1, (img.height * s).roundToInt())) else img
        val w = sm.width; val h = sm.height
        if (w < 60 || h < 60) { why?.invoke("photo too small"); return null }
        val cx = w / 2.0; val cy = h / 2.0
        val d = hypot(w.toDouble(), h.toDouble()) / 2

        // Sobel gradients; strong edges only.
        val mag = FloatArray(w * h); val ang = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val gx = (sm[x + 1, y - 1] + 2 * sm[x + 1, y] + sm[x + 1, y + 1]) - (sm[x - 1, y - 1] + 2 * sm[x - 1, y] + sm[x - 1, y + 1])
            val gy = (sm[x - 1, y + 1] + 2 * sm[x, y + 1] + sm[x + 1, y + 1]) - (sm[x - 1, y - 1] + 2 * sm[x, y - 1] + sm[x + 1, y - 1])
            val i = y * w + x
            mag[i] = (abs(gx) + abs(gy)).toFloat()
            var a = Math.toDegrees(atan2(gy.toDouble(), gx.toDouble()))
            while (a < -45) a += 180.0; while (a >= 135) a -= 180.0
            ang[i] = a.toFloat()
        }
        val sorted = mag.filter { it > 0f }.sorted()
        if (sorted.size < 500) { why?.invoke("too few edges"); return null }
        val thr = max(120f, sorted[(sorted.size * 0.88).toInt()])
        val edge = BooleanArray(w * h) { mag[it] >= thr }

        // Hough over line normals theta in [-45, 135) (both upright families away from the wrap), 0.5 degree bins.
        val nT = 360; val nR = 2 * ceil(d).toInt() + 1; val r0 = ceil(d).toInt()
        val cs = DoubleArray(nT) { cos(Math.toRadians(-45.0 + it * 0.5)) }
        val sn = DoubleArray(nT) { sin(Math.toRadians(-45.0 + it * 0.5)) }
        val acc = IntArray(nT * nR)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            if (!edge[i]) continue
            val tb = ((ang[i] + 45.0) / 0.5).roundToInt()
            for (t in tb - 6..tb + 6) {
                if (t < 0 || t >= nT) continue
                val r = ((x - cx) * cs[t] + (y - cy) * sn[t]).roundToInt() + r0
                if (r in 0 until nR) acc[t * nR + r]++
            }
        }
        val minVotes = max(25, (0.06 * max(w, h)).toInt())
        val peaks = ArrayList<Triple<Int, Int, Int>>()
        for (t in 0 until nT) for (r in 0 until nR) {
            val v = acc[t * nR + r]
            if (v < minVotes) continue
            var isMax = true
            loop@ for (dt in -3..3) for (dr in -3..3) {
                val tt = t + dt; val rr = r + dr
                if (tt < 0 || tt >= nT || rr < 0 || rr >= nR || (dt == 0 && dr == 0)) continue
                val o = acc[tt * nR + rr]
                if (o > v || (o == v && (dt < 0 || (dt == 0 && dr < 0)))) { isMax = false; break@loop }
            }
            if (isMax) peaks += Triple(t, r, v)
        }
        peaks.sortByDescending { it.third }

        // Each peak -> its densest printed run along the line (the segment), strongest first, near-duplicates dropped.
        val gapMax = 0.04 * max(w, h); val minLen = 0.08 * max(w, h)
        val out = ArrayList<Seg>()
        for ((t, r, _) in peaks.take(400)) {
            if (out.size >= 80) break
            val th = -45.0 + t * 0.5; val rho = (r - r0).toDouble()
            if (out.any { abs(it.theta - th) <= 1.5 && abs(it.rho - rho) <= 6 }) continue
            val nx = cs[t]; val ny = sn[t]
            val fx = cx + rho * nx; val fy = cy + rho * ny
            val tx = -ny; val ty = nx
            val hits = ArrayList<Double>()
            var u = -d
            while (u <= d) {
                val px = fx + u * tx; val py = fy + u * ty
                var hit = false
                for (o in -1..1) {
                    val qx = (px + o * nx).roundToInt(); val qy = (py + o * ny).roundToInt()
                    if (qx < 1 || qy < 1 || qx >= w - 1 || qy >= h - 1) continue
                    val i = qy * w + qx
                    if (edge[i] && angDiff(ang[i].toDouble(), th) <= 4.0) { hit = true; break }
                }
                if (hit) hits += u
                u += 1.0
            }
            if (hits.isEmpty()) continue
            var best = 0 to 0; var st = 0
            for (k in 1..hits.size) {
                if (k == hits.size || hits[k] - hits[k - 1] > gapMax) {
                    if (k - st > best.second - best.first) best = st to k
                    st = k
                }
            }
            val n = best.second - best.first
            val u0 = hits[best.first]; val u1 = hits[best.second - 1]
            if (n < minVotes * 0.7 || u1 - u0 < minLen || n < 0.35 * (u1 - u0)) continue
            out += Seg(th, rho, Pt(fx + u0 * tx, fy + u0 * ty), Pt(fx + u1 * tx, fy + u1 * ty), n)
        }
        if (out.size < 2 * MIN_LINES) { why?.invoke("only ${out.size} printed lines"); return null }

        // Two families: the dominant line direction (mod 90) and the one across it.
        val hist = DoubleArray(90)
        for (sg in out) { val a = dirDeg(sg); for (k in -2..2) hist[Math.floorMod(a.roundToInt() + k, 90)] += sg.hits * (3 - abs(k)) }
        val base = hist.indices.maxByOrNull { hist[it] }!!.toDouble()
        val famA = out.filter { angDiff(dirDeg(it), base) <= 25 }
        val famB = out.filter { angDiff(dirDeg(it), base + 90) <= 25 }
        val vA = vanish(famA, cx, cy, d); val vB = vanish(famB, cx, cy, d)
        if (vA == null || vB == null) { why?.invoke("no vanishing point (lines ${famA.size}/${famB.size})"); return null }
        val inA = famA.filter { lineErr(it, vA.first) <= VP_TOL_DEG }; val inB = famB.filter { lineErr(it, vB.first) <= VP_TOL_DEG }
        segs?.invoke((inA + inB).map { Seg(it.theta, it.rho, sc(it.a, s), sc(it.b, s), it.hits) })
        // One plane: nearly all of each family's printing meets at its vanishing point. A label folded over a box
        // corner gives a second set (the other face) that doesn't, and one projective warp can't flatten both.
        val agree = min(inA.sumOf { it.hits }.toDouble() / famA.sumOf { it.hits }, inB.sumOf { it.hits }.toDouble() / famB.sumOf { it.hits })

        // Already square: little perspective, little turn, families at right angles -> nothing to gain.
        val spread = max(spreadDeg(inA), spreadDeg(inB))
        val turn = angDiff(base, 0.0).let { min(it, 90 - it) }
        val skew = abs(angDiff(meanDir(inA), meanDir(inB)) - 90)
        if (agree < MIN_AGREE) { why?.invoke("two planes? only %.0f%% of the lines meet (spread %.1f)".format(100 * agree, spread)); return null }
        if (spread < 1.5 && turn < 3.0 && skew < 2.0) { why?.invoke("already square (spread %.1f, turn %.1f, skew %.1f)".format(spread, turn, skew)); return null }

        // Bound all printing by the outermost lines through each vanishing point.
        val pts = (inA + inB).flatMap { listOf(it.a, it.b) }
        val lA = bounds(vA.first, vB.first, pts, cx, cy, d) ?: run { why?.invoke("vanishing point inside the printing"); return null }
        val lB = bounds(vB.first, vA.first, pts, cx, cy, d) ?: run { why?.invoke("vanishing point inside the printing"); return null }
        val corners = listOf(lA.first to lB.first, lA.first to lB.second, lA.second to lB.second, lA.second to lB.first).map { (p, q) ->
            val c = cross(p, q)
            if (abs(c[2]) < 1e-12) { why?.invoke("bounding lines parallel"); return null }
            Pt(c[0] / c[2] * d + cx, c[1] / c[2] * d + cy)
        }
        val mx = corners.sumOf { it.x } / 4; val my = corners.sumOf { it.y } / 4
        val padded = corners.map { Pt(mx + (it.x - mx) * PAD, my + (it.y - my) * PAD) }
        val ord = LabelCorners.order(padded)
        if (!convex(ord)) { why?.invoke("quad not convex"); return null }
        if (ord.any { it.x < -0.25 * w || it.y < -0.25 * h || it.x > 1.25 * w || it.y > 1.25 * h }) { why?.invoke("quad leaves the photo"); return null }
        val area = abs(LabelCorners.polyArea(ord))
        if (area < 0.12 * w * h) { why?.invoke("printing covers too little of the photo"); return null }
        val q = Quad(ord[0], ord[1], ord[2], ord[3]).let { k -> Quad(sc(k.tl, s), sc(k.tr, s), sc(k.br, s), sc(k.bl, s)) }
        if (LabelCorners.aspect(q) > 5.0) { why?.invoke("quad too thin"); return null }
        why?.invoke("mesh: ${inA.size}+${inB.size} lines, %.0f%% meet, spread %.1f, turn %.1f, skew %.1f".format(100 * agree, spread, turn, skew))
        return q
    }

    private fun sc(p: Pt, s: Double) = Pt(p.x / s, p.y / s)
    private fun dirDeg(sg: Seg) = (((sg.theta + 90) % 180) + 180) % 180
    /** Difference of two line angles (degrees, lines: mod 180), 0..90. */
    private fun angDiff(a: Double, b: Double): Double { var x = abs(a - b) % 180.0; if (x > 90) x = 180 - x; return x }
    private fun meanDir(f: List<Seg>): Double {
        var sx = 0.0; var sy = 0.0
        for (sg in f) { val a = Math.toRadians(2 * dirDeg(sg)); sx += sg.hits * cos(a); sy += sg.hits * sin(a) }
        return ((Math.toDegrees(atan2(sy, sx)) / 2) + 180) % 180
    }
    private fun spreadDeg(f: List<Seg>): Double {
        var m = 0.0
        for (i in f.indices) for (j in i + 1 until f.size) m = max(m, angDiff(dirDeg(f[i]), dirDeg(f[j])))
        return m
    }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun homLine(sg: Seg, cx: Double, cy: Double, d: Double): DoubleArray {
        val a = doubleArrayOf((sg.a.x - cx) / d, (sg.a.y - cy) / d, 1.0); val b = doubleArrayOf((sg.b.x - cx) / d, (sg.b.y - cy) / d, 1.0)
        val l = cross(a, b); val n = hypot(l[0], l[1]); return doubleArrayOf(l[0] / n, l[1] / n, l[2] / n)
    }

    /** Vanishing point (normalised homogeneous, with the line set) agreed by the most printing; RANSAC over pairs then a least-squares refit. */
    private class Vp(val v: DoubleArray, val cx: Double, val cy: Double, val d: Double)
    private fun vanish(f: List<Seg>, cx: Double, cy: Double, d: Double): Pair<Vp, Int>? {
        if (f.size < MIN_LINES) return null
        val ls = f.map { homLine(it, cx, cy, d) }
        var best: DoubleArray? = null; var bestScore = 0
        for (i in f.indices) for (j in i + 1 until f.size) {
            val v = cross(ls[i], ls[j]); val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (n < 1e-12) continue
            val vp = Vp(doubleArrayOf(v[0] / n, v[1] / n, v[2] / n), cx, cy, d)
            val inl = f.filter { lineErr(it, vp) <= VP_TOL_DEG }
            val sc = inl.sumOf { it.hits }
            if (inl.size >= MIN_LINES && sc > bestScore) { bestScore = sc; best = vp.v }
        }
        val b = best ?: return null
        val inl = f.indices.filter { lineErr(f[it], Vp(b, cx, cy, d)) <= VP_TOL_DEG }
        // Least squares: the unit vector minimising sum hits * (l . v)^2 (smallest eigenvector).
        val m = Array(3) { DoubleArray(3) }
        for (k in inl) { val l = ls[k]; val wt = f[k].hits.toDouble(); for (r in 0..2) for (c in 0..2) m[r][c] += wt * l[r] * l[c] }
        val v = smallestEigen(m)
        val vp = Vp(if (v[0] * b[0] + v[1] * b[1] + v[2] * b[2] < 0) doubleArrayOf(-v[0], -v[1], -v[2]) else v, cx, cy, d)
        return if (f.count { lineErr(it, vp) <= VP_TOL_DEG } >= MIN_LINES) vp to bestScore else Vp(b, cx, cy, d) to bestScore
    }

    /** Angle (degrees) between a segment and the line from its middle to the vanishing point. */
    private fun lineErr(sg: Seg, vp: Vp): Double {
        val v = vp.v
        val mx = (sg.mid.x - vp.cx) / vp.d; val my = (sg.mid.y - vp.cy) / vp.d
        val dx: Double; val dy: Double
        if (abs(v[2]) < 1e-9) { dx = v[0]; dy = v[1] } else { dx = v[0] / v[2] - mx; dy = v[1] / v[2] - my }
        if (hypot(dx, dy) < 1e-9) return 90.0
        val a = Math.toDegrees(atan2(dy, dx)); val b = Math.toDegrees(atan2(sg.dir.y, sg.dir.x))
        return angDiff(a, b)
    }

    /** The two outermost lines through [vp] that hold all of [pts], ordered across the other family's direction. */
    private fun bounds(vp: Vp, other: Vp, pts: List<Pt>, cx: Double, cy: Double, d: Double): Pair<DoubleArray, DoubleArray>? {
        val v = vp.v
        val hp = pts.map { doubleArrayOf((it.x - cx) / d, (it.y - cy) / d, 1.0) }
        val mx = hp.sumOf { it[0] } / hp.size; val my = hp.sumOf { it[1] } / hp.size
        if (abs(v[2]) > 1e-9) {
            val px = v[0] / v[2]; val py = v[1] / v[2]
            val lo = hp.minOf { it[0] }; val hi = hp.maxOf { it[0] }; val lo2 = hp.minOf { it[1] }; val hi2 = hp.maxOf { it[1] }
            if (px in lo..hi && py in lo2..hi2) return null
        }
        // Reference line: through the printing's middle, toward the other vanishing point.
        val c = doubleArrayOf(mx, my, 1.0)
        val ref = cross(c, other.v)
        val o = other.v
        val rdx: Double; val rdy: Double
        if (abs(o[2]) < 1e-9) { rdx = o[0]; rdy = o[1] } else { rdx = o[0] / o[2] - mx; rdy = o[1] / o[2] - my }
        val rn = hypot(rdx, rdy); if (rn < 1e-12) return null
        var minT = Double.MAX_VALUE; var maxT = -Double.MAX_VALUE; var lo: DoubleArray? = null; var hi: DoubleArray? = null
        for (p in hp) {
            val l = cross(v, p)
            val q = cross(l, ref)
            if (abs(q[2]) < 1e-12) continue
            val t = ((q[0] / q[2] - mx) * rdx + (q[1] / q[2] - my) * rdy) / rn
            if (t < minT) { minT = t; lo = l }
            if (t > maxT) { maxT = t; hi = l }
        }
        return if (lo != null && hi != null && maxT - minT > 1e-6) lo to hi else null
    }

    private fun convex(p: List<Pt>): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val a = p[i]; val b = p[(i + 1) % 4]; val c = p[(i + 2) % 4]
            val z = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            val sg = if (z > 0) 1 else if (z < 0) -1 else 0
            if (sg == 0) return false
            if (sign == 0) sign = sg else if (sg != sign) return false
        }
        return true
    }

    /** Smallest-eigenvalue eigenvector of a symmetric 3x3 matrix (Jacobi). */
    internal fun smallestEigen(m0: Array<DoubleArray>): DoubleArray {
        val a = Array(3) { m0[it].copyOf() }
        val v = Array(3) { r -> DoubleArray(3) { c -> if (r == c) 1.0 else 0.0 } }
        repeat(50) {
            var p = 0; var q = 1
            if (abs(a[0][2]) > abs(a[p][q])) { p = 0; q = 2 }
            if (abs(a[1][2]) > abs(a[p][q])) { p = 1; q = 2 }
            if (abs(a[p][q]) < 1e-15) return@repeat
            val th = 0.5 * atan2(2 * a[p][q], a[q][q] - a[p][p])
            val c = cos(th); val s = sin(th)
            for (k in 0..2) { val akp = a[k][p]; val akq = a[k][q]; a[k][p] = c * akp - s * akq; a[k][q] = s * akp + c * akq }
            for (k in 0..2) { val apk = a[p][k]; val aqk = a[q][k]; a[p][k] = c * apk - s * aqk; a[q][k] = s * apk + c * aqk }
            for (k in 0..2) { val vkp = v[k][p]; val vkq = v[k][q]; v[k][p] = c * vkp - s * vkq; v[k][q] = s * vkp + c * vkq }
        }
        val i = (0..2).minByOrNull { a[it][it] }!!
        return doubleArrayOf(v[0][i], v[1][i], v[2][i])
    }
}
