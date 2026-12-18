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
    private val variants: List<Pair<String, List<Pair<Int, Int>>>> = listOf(
        "one look (app)" to listOf(0 to 0),
        "5 looks (1 px up/down/left/right)" to listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1),
        "9 looks (all 1 px shifts)" to (-1..1).flatMap { dy -> (-1..1).map { dx -> dx to dy } },
        "3 looks (left/right)" to listOf(0 to 0, 1 to 0, -1 to 0))

    @Test fun looks() {
        assumeTrue(System.getenv("LOOKS") != null)
        val sets = listOf(
            Triple("damaged exam", File("../training/real_damaged_test"), File("../models/digit_classifier.lrw")) to { _: String -> true },
            Triple("photo-exam packages' real Digit Crops", File("../training/real_crops"), File("../models/digit_classifier_exam.lrw")) to
                { t: String -> com.labelrescue.mltools.ExamSplit.isExam(t) })
        for ((set, keep) in sets) {
            val (name, dir, model) = set
            val net = RefNet.load(model.readBytes()).runner()
            val rows = File(dir, "labels.csv").readLines().drop(1).map { it.split(",") }.filter { keep(it[0].substringBefore("_")) }
            val right = IntArray(variants.size); val sure = IntArray(variants.size); val ll = DoubleArray(variants.size)
            val flips = Array(variants.size) { ArrayList<String>() }
            var t = 0L
            for (r in rows) {
                val bi = ImageIO.read(File(dir, r[0])); val truth = r[1].toInt()
                val x = FloatArray(n * n) { (255 - bi.raster.getSample(it % n, it / n, 0)) / 255f }
                var base = -1
                for ((vi, v) in variants.withIndex()) {
                    val p = DoubleArray(10)
                    val t0 = System.nanoTime()
                    for ((dx, dy) in v.second) { val q = net.run(CharCrop.closer(shift(x, dx, dy)), n, n); for (d in 0..9) p[d] += q[d] / v.second.size }
                    if (vi == 0) t += System.nanoTime() - t0
                    val best = p.indices.maxBy { p[it] }
                    if (vi == 0) base = best
                    if (best == truth) right[vi]++ else if (p[best] >= 0.9) sure[vi]++
                    ll[vi] += ln(p[truth].coerceAtLeast(1e-6))
                    if (vi > 0 && (best == truth) != (base == truth)) flips[vi] += "${r[0]} ${if (best == truth) "FIXED" else "BROKE"} (${"%.2f".format(p[best])})"
                }
            }
            println("LOOKS $name: ${rows.size} digits, one look ${"%.2f".format(t / 1e6 / rows.size)} ms each")
            for ((vi, v) in variants.withIndex()) println("LOOKS   ${v.first}: right ${right[vi]}, confident-wrong ${sure[vi]}, mean log p(true) ${"%.4f".format(ll[vi] / rows.size)}" +
                if (flips[vi].isEmpty()) "" else "  " + flips[vi].joinToString("; "))
        }
    }
}
