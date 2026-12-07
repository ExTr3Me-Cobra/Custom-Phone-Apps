package com.labelrescue.mltools.debug

import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Owner's question (Dec 7): would simple edits help unsure digits? Reads each Digit Crop once (as the app does) and,
 * when the model is unsure (< 90%), also reads edited copies (1 px shifts, thinner/thicker strokes, contrast boost)
 * and averages. Scored with the EXAM model on exam packages' real crops and on the damaged-digit exam (never trained
 * on). TTA=1 to run.
 */
class DigitTtaTest {
    private val n = CharCrop.SIZE

    private fun shift(a: FloatArray, dx: Int, dy: Int) = FloatArray(a.size) { k ->
        val x = k % n - dx; val y = k / n - dy; if (x in 0 until n && y in 0 until n) a[y * n + x] else 0f }

    private fun morph(a: FloatArray, grow: Boolean) = FloatArray(a.size) { k ->
        val x = k % n; val y = k / n; var v = a[k]
        for (d in intArrayOf(-1, 1)) { val xx = x + d; if (xx in 0 until n) v = if (grow) maxOf(v, a[y * n + xx]) else minOf(v, a[y * n + xx]) }
        v }

    private fun boost(a: FloatArray) = FloatArray(a.size) { (a[it] * a[it] * (3 - 2 * a[it])).coerceIn(0f, 1f) }

    private fun load(f: File): FloatArray {
        val im = ImageIO.read(f)
        return FloatArray(n * n) { k -> (255 - (im.getRGB(k % n, k / n) and 0xff)) / 255f }
    }

    @Test fun run() {
        assumeTrue("TTA not set", System.getenv("TTA") != null)
        val net = RefNet.load(File("../models/digit_classifier_exam.lrw").readBytes()).runner()
        fun probs(a: FloatArray) = net.run(a, n, n).map { it.toDouble() }
        val sets = ArrayList<Pair<String, List<Pair<File, Int>>>>()
        val rc = File("../training/real_crops")
        sets += "real exam crops" to File(rc, "labels.csv").readLines().drop(1).map { it.split(",") }
            .filter { com.labelrescue.mltools.ExamSplit.isExam(it[4]) }.map { File(rc, it[0]) to it[1].toInt() }.filter { it.first.exists() }
        val dt = File("../training/real_damaged_test")
        val csv = dt.listFiles { f -> f.name.endsWith(".csv") }!!.first()
        sets += "damaged exam" to csv.readLines().drop(1).map { it.split(",") }.map { File(dt, it[0]) to it[1].toInt() }.filter { it.first.exists() }
        for ((name, items) in sets) {
            var plain = 0; var tta = 0; var unsure = 0; var unsurePlain = 0; var unsureTta = 0; var cwPlain = 0; var cwTta = 0
            for ((f, want) in items) {
                val a = load(f); val p = probs(a); val b = p.indices.maxBy { p[it] }
                var q = p
                if (p[b] < 0.9) {
                    val copies = listOf(a, shift(a, 1, 0), shift(a, -1, 0), shift(a, 0, 1), shift(a, 0, -1), morph(a, true), morph(a, false), boost(a))
                    val ps = copies.map { probs(it) }
                    q = List(10) { d -> ps.sumOf { it[d] } / ps.size }
                    unsure++; if (b == want) unsurePlain++
                }
                val c = q.indices.maxBy { q[it] }
                if (b == want) plain++; if (c == want) tta++
                if (p[b] < 0.9 && c == want) unsureTta++
                if (b != want && p[b] >= 0.9) cwPlain++; if (c != want && q[c] >= 0.9) cwTta++
                if (b != c) println("CHANGED ${f.name}: true $want, plain $b (${"%.2f".format(p[b])}) -> tta $c (${"%.2f".format(q[c])})")
            }
            println("TTA $name: ${items.size} digits; plain $plain right, tta $tta right; unsure $unsure: plain $unsurePlain -> tta $unsureTta; confident-wrong plain $cwPlain, tta $cwTta")
        }
    }
}
