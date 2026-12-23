package com.labelrescue.mltools.debug

import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.ln

/**
 * More looks per digit (owner, Dec 18: spend spare CPU on accuracy?): the Digit Reader reads each saved Digit Crop
 * once (as the app does) and as the average of several 1 px shifted copies. Held-out Digit Crops only: the damaged
 * exam (shipped model) and the photo-exam packages' real Digit Crops (photo-exam model). LOOKS=1 runs it.
 * Prints right / confident-wrong (>= 90%) / mean log-probability of the true digit per variant.
 */
class DigitLooksTest {
    private val n = CharCrop.SIZE
    private fun shift(a: FloatArray, dx: Int, dy: Int) = FloatArray(n * n) { i ->
        val x = i % n - dx; val y = i / n - dy
        if (x in 0 until n && y in 0 until n) a[y * n + x] else 0f
    }
    private fun thin(a: FloatArray, corners: Boolean) = FloatArray(n * n) { i ->
        val x = i % n; val y = i / n; var m = a[i]
        for (dy in -1..1) for (dx in -1..1) {
            if (!corners && dx != 0 && dy != 0) continue
            val xx = x + dx; val yy = y + dy
            m = minOf(m, if (xx in 0 until n && yy in 0 until n) a[yy * n + xx] else 0f)
        }
        m
    }
    /** Stroke thickness: the median length of the ink runs along rows and columns (ink = over half dark). */
    private fun stroke(a: FloatArray): Double {
        val runs = ArrayList<Int>()
        for (dir in 0..1) for (i in 0 until n) { var r = 0
            for (j in 0..n) { val on = j < n && (if (dir == 0) a[i * n + j] else a[j * n + i]) > 0.5f
                if (on) r++ else { if (r > 0) runs += r; r = 0 } } }
        if (runs.isEmpty()) return 0.0
        runs.sort(); return runs[runs.size / 2].toDouble()
    }
    private val variants: List<Pair<String, List<Pair<Int, Int>>>> = listOf(
        "one look (app)" to listOf(0 to 0),
        "5 looks (1 px up/down/left/right)" to listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1),
        "9 looks (all 1 px shifts)" to (-1..1).flatMap { dy -> (-1..1).map { dx -> dx to dy } },
        "3 looks (left/right)" to listOf(0 to 0, 1 to 0, -1 to 0),
        "thinned only (4 neighbours)" to listOf(9 to 0),
        "thinned only (8 neighbours)" to listOf(8 to 0),
        "5 looks + thinned (4)" to listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1, 9 to 0),
        "thinned five looks when the stroke is over 4 px" to listOf(140 to 0), "over 5 px" to listOf(150 to 0), "over 6 px" to listOf(160 to 0),
        "over 7 px" to listOf(170 to 0), "over 8 px" to listOf(180 to 0), "always thinned five looks" to listOf(100 to 0),
        "5 looks + thinned (4) + thinned (8)" to listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1, 9 to 0, 8 to 0))

    @Test fun looks() {
        assumeTrue(System.getenv("LOOKS") != null)
        val sets = listOf(
            Triple("damaged exam", File("../training/real_damaged_test"), File("../models/digit_classifier.lrw")) to { _: String -> true },
            Triple("photo-exam packages' real Digit Crops", File("../training/real_crops"), File("../models/digit_classifier_exam.lrw")) to
                { t: String -> com.labelrescue.mltools.ExamSplit.isEveryday(t) })
        for ((set, keep) in sets) {
            val (name, dir, model) = set
            val net = RefNet.load(model.readBytes()).runner()
            val rows = File(dir, "labels.csv").readLines().drop(1).map { it.split(",") }.filter { keep(it[0].substringBefore("_")) }
            val right = IntArray(variants.size); val sure = IntArray(variants.size); val ll = DoubleArray(variants.size)
            val flips = Array(variants.size) { ArrayList<String>() }
            var t = 0L; val inks = ArrayList<Double>()
            for (r in rows) {
                val bi = ImageIO.read(File(dir, r[0])); val truth = r[1].toInt()
                val x = FloatArray(n * n) { (255 - bi.raster.getSample(it % n, it / n, 0)) / 255f }
                var first = -1; inks += stroke(x)
                for ((vi, v) in variants.withIndex()) {
                    val p = DoubleArray(10)
                    val t0 = System.nanoTime()
                    // A shift of 9 = the ink thinned by one pixel (4 neighbours), 8 = thinned (8 neighbours): heavy print fills openings.
                    // First value 100 + t: thinned five looks when the mean ink is over t percent, else the plain five looks.
                    val gate = v.second[0].first
                    val ink = stroke(x) * 10
                    val base = if (gate >= 100 && ink > gate - 100) thin(x, false) else x
                    val list = if (gate >= 100) listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1) else v.second
                    for ((dx, dy) in list) {
                        val look = if (dx == 9) thin(x, false) else if (dx == 8) thin(x, true) else shift(base, dx, dy)
                        val q = net.run(CharCrop.closer(look), n, n); for (d in 0..9) p[d] += q[d] / list.size
                    }
                    if (vi == 0) t += System.nanoTime() - t0
                    val best = p.indices.maxBy { p[it] }
                    if (vi == 0) first = best
                    if (best == truth) right[vi]++ else if (p[best] >= 0.9) sure[vi]++
                    ll[vi] += ln(p[truth].coerceAtLeast(1e-6))
                    if (vi > 0 && (best == truth) != (first == truth)) flips[vi] += "${r[0]} ${if (best == truth) "FIXED" else "BROKE"} (${"%.2f".format(p[best])})"
                }
            }
            println("LOOKS $name: ${rows.size} digits, stroke px (10/25/50/75/90%) ${inks.sorted().let { q -> listOf(q[q.size / 10], q[q.size / 4], q[q.size / 2], q[3 * q.size / 4], q[9 * q.size / 10]).joinToString { "%.1f".format(it) } }}, one look ${"%.2f".format(t / 1e6 / rows.size)} ms each")
            for ((vi, v) in variants.withIndex()) println("LOOKS   ${v.first}: right ${right[vi]}, confident-wrong ${sure[vi]}, mean log p(true) ${"%.4f".format(ll[vi] / rows.size)}" +
                if (flips[vi].isEmpty()) "" else "  " + flips[vi].joinToString("; "))
        }
    }
}
