package com.labelrescue.mltools.debug

import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.RefNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.ln

/**
 * Digit Reader Team check (Dec 22): on held-out Digit Crops only (damaged exam + the photo-exam packages' real Digit
 * Crops), each member alone with its five looks, the team with the five looks dealt round (the app), and the team with
 * every member taking every look. TEAM_DIR = folder with digit_classifier.lrw, digit_classifier_b.lrw, ... (default
 * ../models). Prints right / wrong at >= 90% / right under 90% / mean log-probability of the true digit per variant.
 * WHY_DIR (optional): a folder of Digit Crops named ..._<digit>.png, each one's reading printed per variant.
 */
class DigitTeamTest {
    private val n = CharCrop.SIZE
    @Test fun team() {
        assumeTrue(System.getenv("TEAM") != null)
        val dir = File(System.getenv("TEAM_DIR") ?: "../models")
        val files = listOf("digit_classifier") + com.labelrescue.core.ml.Models.DIGIT_TEAM
        val nets = files.map { File(dir, "$it.lrw") }.filter { it.exists() }.map { RefNet.load(it.readBytes()).runner() }
        val variants = ArrayList<Pair<String, (FloatArray) -> DoubleArray>>()
        for ((i, net) in nets.withIndex()) variants += "member ${i + 1} alone, five looks" to { a: FloatArray -> DigitModel(net).classify(a) }
        if (nets.size > 1) {
            variants += "team, five looks dealt round (app)" to { a: FloatArray -> DigitModel.TEAM_SPREAD = true; DigitModel(nets).classify(a) }
            variants += "team, every member every look" to { a: FloatArray -> DigitModel.TEAM_SPREAD = false; DigitModel(nets).classify(a).also { DigitModel.TEAM_SPREAD = true } }
        }
        fun load(f: File): FloatArray { val bi = ImageIO.read(f); return FloatArray(n * n) { (255 - bi.raster.getSample(it % n, it / n, 0)) / 255f } }
        val sets = listOf(
            Triple("damaged exam", File("../training/real_damaged_test")) { _: String -> true },
            Triple("photo-exam packages' real Digit Crops", File("../training/real_crops")) { t: String -> com.labelrescue.mltools.ExamSplit.isEveryday(t) })   // final-exam packages never in an everyday verdict
        val out = StringBuilder()
        for ((name, d, keep) in sets) {
            val rows = File(d, "labels.csv").readLines().drop(1).map { it.split(",") }.filter { keep(it[0].substringBefore("_")) }
            out.appendLine("TEAM $name: ${rows.size} digits")
            val xs = rows.map { load(File(d, it[0])) }
            for ((vn, f) in variants) {
                var right = 0; var sure = 0; var unsure = 0; var ll = 0.0; var ll3 = 0.0; val t0 = System.nanoTime()
                // Fair-test audit (Dec 23): the plain mean is ruled by a few digits (one at 1e-6 costs 0.024 of a 582 mean)
                // and a label's digits are not independent: also the mean clipped at 0.001, and labels with any wrong digit.
                val badLabels = HashSet<String>(); val labels = HashSet<String>()
                for ((r, x) in rows.zip(xs)) {
                    val p = f(x); val truth = r[1].toInt(); val best = p.indices.maxBy { p[it] }
                    if (best == truth) { right++; if (p[best] < 0.9) unsure++ } else if (p[best] >= 0.9) sure++
                    ll += ln(p[truth].coerceAtLeast(1e-6)); ll3 += ln(p[truth].coerceAtLeast(1e-3))
                    val lab = r[0].substringBeforeLast("_").substringBeforeLast("_"); labels += lab; if (best != truth) badLabels += lab
                }
                out.appendLine("TEAM   $vn: right $right, wrong at >= 90%: $sure, right under 90%: $unsure, mean log p(true) ${"%.4f".format(ll / rows.size)} (clipped at 0.001: ${"%.4f".format(ll3 / rows.size)}), labels with a wrong digit ${badLabels.size} of ${labels.size}, ${"%.2f".format((System.nanoTime() - t0) / 1e6 / rows.size)} ms per digit")
            }
        }
        System.getenv("WHY_DIR")?.let { w ->
            for (f in File(w).listFiles { x -> x.name.endsWith(".png") }!!.sortedBy { it.name }) {
                val truth = f.name.removeSuffix(".png").substringAfterLast("_").toIntOrNull() ?: continue
                val x = load(f)
                out.appendLine("TEAM ${f.name} (true $truth): " + variants.joinToString("; ") { (vn, g) -> val p = g(x); val b = p.indices.maxBy { p[it] }
                    "${vn.substringBefore(",")}${if (vn.contains("every")) " full" else ""} $b ${"%.2f".format(p[b])} (true ${"%.2f".format(p[truth])})" })
            }
        }
        print(out); File("build/digit-team.txt").writeText(out.toString())
    }
}
