package com.labelrescue.core.barcode

import com.labelrescue.core.image.Affine
import com.labelrescue.core.image.GrayImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Bar Straightener (owner's idea, Dec 14): most barcode readers need one straight line that crosses every bar.
 * A barcode cut along a wavy edge, torn, folded or spotted has no such line, but each bar still has ink along
 * its own length. For every column this measures the darkest stretch of a bar's typical length along the bar's
 * own direction (picked per part of the barcode from a few slants, the one giving the sharpest bar edges), and
 * draws the result as a clean, full-height barcode that ZXing and the Damaged Barcode Solver read as usual.
 */
object BarStraightener {
    class Result(val image: GrayImage, val toSource: Affine, val slants: Int)

    @JvmStatic var winFrac = System.getenv("LR_STRAIGHT_WIN")?.toDoubleOrNull() ?: 0.4
    @JvmStatic var zoom = System.getenv("LR_STRAIGHT_ZOOM")?.toIntOrNull() ?: 2
    @JvmStatic var binar = System.getenv("LR_STRAIGHT_BIN")?.toIntOrNull() ?: 8
    @JvmStatic var median = System.getenv("LR_STRAIGHT_MEAN") == null
    private val SLANTS = if (System.getenv("LR_STRAIGHT_FLAT") != null) doubleArrayOf(0.0) else (System.getenv("LR_STRAIGHT_STEP")?.toDoubleOrNull() ?: 0.012).let { st -> val n = (0.36 / st).roundToInt(); DoubleArray(2 * n + 1) { (it - n) * st } }

    /** [img]: a barcode area with the bars roughly upright. Null when it shows no clear bars. */
    fun straighten(img: GrayImage): Result? {
        val w = img.width
        if (w < 40 || img.height < 12) return null
        val step = max(1, img.height / 200)
        val h = img.height / step
        val hist = IntArray(256)
        for (v in img.data) hist[v.toInt() and 0xFF]++
        fun pct(p: Double): Int { var acc = 0; val n = img.data.size * p; for (i in 0..255) { acc += hist[i]; if (acc >= n) return i }; return 255 }
        val lo = pct(0.05).toDouble(); val hi = pct(0.95).toDouble()
        if (hi - lo < 30) return null
        val dark = Array(h) { yy -> val y = yy * step; FloatArray(w) { x -> ((hi - img[x, y]) / (hi - lo)).coerceIn(0.0, 1.0).toFloat() } }

        // Typical bar length: the longest upright dark run of the bar columns.
        val runs = ArrayList<Int>()
        for (x in 0 until w) {
            var best = 0; var cur = 0
            for (y in 0 until h) { if (dark[y][x] > 0.5f) { cur++; if (cur > best) best = cur } else cur = 0 }
            if (best >= h / 10) runs += best
        }
        if (runs.size < 10) return null
        runs.sort()
        val barLen = runs[(runs.size * 0.75).toInt().coerceAtMost(runs.size - 1)]
        val win = max(6, (barLen * winFrac).roundToInt()).coerceAtMost(h)

        // Per slant: each column's darkest stretch of [win] rows along that slant.
        val mid = h / 2.0
        // Bar band: rows with many dark/light changes (the bars, not text or blank paper).
        val trans = IntArray(h) { y -> var c = 0; for (x in 1 until w) if ((dark[y][x] > 0.5f) != (dark[y][x - 1] > 0.5f)) c++; c }
        val tMax = trans.maxOrNull() ?: 0
        val bandRows = (0 until h).filter { trans[it] >= tMax * 0.4 }
        val prof = if (median && bandRows.size >= 6) Array(SLANTS.size) { si ->
            val t = SLANTS[si]; val buf = DoubleArray(bandRows.size)
            DoubleArray(w) { x ->
                for ((i, y) in bandRows.withIndex()) {
                    val xs = x + (y - mid) * t * step
                    val x0 = xs.toInt(); val f = xs - x0
                    buf[i] = if (xs < 0 || x0 >= w - 1) 0.0 else dark[y][x0] * (1 - f) + dark[y][x0 + 1] * f
                }
                buf.sort(); buf[buf.size / 2]
            }
        } else Array(SLANTS.size) { si ->
            val t = SLANTS[si]
            val col = DoubleArray(h + 1)
            DoubleArray(w) { x ->
                for (y in 0 until h) {
                    val xs = x + (y - mid) * t * step
                    val x0 = xs.toInt(); val f = xs - x0
                    val v = if (xs < 0 || x0 >= w - 1) 0.0 else dark[y][x0] * (1 - f) + dark[y][x0 + 1] * f
                    col[y + 1] = col[y] + v
                }
                var m = 0.0
                for (y in win..h) m = max(m, col[y] - col[y - win])
                m / win
            }
        }
        // Per part of the barcode: the slant with the sharpest edges (ties to the most upright).
        val r = max(10, barLen / 2)
        val sharp = Array(SLANTS.size) { si -> val p = prof[si]; DoubleArray(w + 1).also { c -> for (x in 0 until w) c[x + 1] = c[x] + if (x + 1 < w) abs(p[x + 1] - p[x]) else 0.0 } }
        val used = HashSet<Int>()
        val out = DoubleArray(w) { x ->
            val a = max(0, x - r); val b = min(w, x + r + 1)
            var bi = SLANTS.size / 2; var bs = -1.0
            for (si in SLANTS.indices) {
                val s = (sharp[si][b] - sharp[si][a]) * (1 - 0.33 * abs(SLANTS[si]))
                if (s > bs) { bs = s; bi = si }
            }
            used += bi
            prof[bi][x]
        }
        val sorted = out.sortedArray()
        val pl = sorted[(w * 0.05).toInt()]; val ph = sorted[(w * 0.95).toInt().coerceAtMost(w - 1)]
        if (ph - pl < 0.25) return null
        val q = max(12, w / 15); val oh = 60; val z = zoom
        val res = GrayImage.filled((w + 2 * q) * z, oh, 255)
        for (X in 0 until w * z) {
            val xf = X.toDouble() / z; val x0 = xf.toInt().coerceAtMost(w - 1); val x1 = (x0 + 1).coerceAtMost(w - 1); val f = xf - x0
            val d = out[x0] * (1 - f) + out[x1] * f
            var v = (255 * (1 - ((d - pl) / (ph - pl)).coerceIn(0.0, 1.0))).roundToInt()
            if (binar > 0) {
                var lo2 = 1e9; var hi2 = -1e9
                for (k in max(0, x0 - binar)..min(w - 1, x0 + binar)) { lo2 = min(lo2, out[k]); hi2 = max(hi2, out[k]) }
                v = if (hi2 - lo2 < 0.15 * (ph - pl)) (if (d > (pl + ph) / 2) 0 else 255) else if (d > (lo2 + hi2) / 2) 0 else 255
            }
            for (y in 0 until oh) res[X + q * z, y] = v
        }
        return Result(res, Affine(1.0 / z, 0.0, -q.toDouble(), 0.0, 0.0, img.height / 2.0), used.size)
    }
}
