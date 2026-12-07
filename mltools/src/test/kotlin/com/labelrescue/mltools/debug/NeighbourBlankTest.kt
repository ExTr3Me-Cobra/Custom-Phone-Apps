package com.labelrescue.mltools.debug

import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Owner's job (Dec 7): would tighter neighbour blanking fix 3s read as 8 / 5s as 6? Cheap check on the saved
 * 32x32 Digit Crops before changing CharCrop.extract: keep only the run of inked columns at (or nearest) the
 * middle and blank runs split off from it by a clear column. Exam Digit Reader Model, real exam Digit Crops and
 * the damaged exam. BLANK=1 to run.
 */
class NeighbourBlankTest {
    private val n = CharCrop.SIZE
    private val EDGE = System.getenv("EDGE") != null

    /** [a] with every column run not joined to the central one blanked ([t]: ink level). */
    fun blank(a: FloatArray, t: Float): FloatArray {
        val ink = IntArray(n) { x -> (0 until n).count { y -> a[y * n + x] >= t } }
        val runs = ArrayList<IntArray>(); var x = 0
        while (x < n) { if (ink[x] == 0) { x++; continue }; var e = x; while (e + 1 < n && ink[e + 1] > 0) e++; runs += intArrayOf(x, e); x = e + 1 }
        if (runs.size < 2) return a
        val mass = runs.map { r -> (r[0]..r[1]).sumOf { ink[it] } }
        // The digit: the heaviest run (a neighbour sliver is thin); ties to the middle.
        val keep = runs.indices.maxWith(compareBy<Int> { mass[it] }.thenBy { -kotlin.math.abs((runs[it][0] + runs[it][1]) / 2 - n / 2) })
        val out = a.copyOf()
        for ((i, r) in runs.withIndex()) if (i != keep && (!EDGE || ((r[0] == 0 || r[1] == n - 1) && r[1] - r[0] < 4))) for (xx in r[0]..r[1]) for (y in 0 until n) out[y * n + xx] = 0f
        return out
    }

    private fun load(f: File): FloatArray { val im = ImageIO.read(f); return FloatArray(n * n) { k -> (255 - (im.getRGB(k % n, k / n) and 0xff)) / 255f } }

    @Test fun run() {
        assumeTrue("BLANK not set", System.getenv("BLANK") != null)
        val net = RefNet.load(File("../models/digit_classifier_exam.lrw").readBytes()).runner()
        fun read(a: FloatArray): Pair<Int, Float> { val p = net.run(a, n, n); val b = p.indices.maxBy { p[it] }; return b to p[b] }
        val rc = File("../training/real_crops")
        val all = File(rc, "labels.csv").readLines().drop(1).map { it.split(",") }.map { Triple(File(rc, it[0]), it[1].toInt(), it[4]) }.filter { it.first.exists() }
        val dt = File("../training/real_damaged_test"); val csv = dt.listFiles { f -> f.name.endsWith(".csv") }!!.first()
        val sets = listOf(
            "real exam Digit Crops" to all.filter { com.labelrescue.mltools.ExamSplit.isExam(it.third) }.map { it.first to it.second },
            "real train Digit Crops" to all.filter { !com.labelrescue.mltools.ExamSplit.isExam(it.third) }.map { it.first to it.second },
            "damaged exam" to csv.readLines().drop(1).map { it.split(",") }.map { File(dt, it[0]) to it[1].toInt() }.filter { it.first.exists() },
        )
        for (t in floatArrayOf(0.5f, 0.35f)) for ((name, items) in sets) {
            var plain = 0; var bl = 0; var changed = 0; var cwP = 0; var cwB = 0
            for ((f, want) in items) {
                val a = load(f); val b = blank(a, t)
                if (!a.contentEquals(b)) changed++
                val (p, pc) = read(a); val (q, qc) = read(b)
                if (p == want) plain++; if (q == want) bl++
                if (p != want && pc >= 0.9f) cwP++; if (q != want && qc >= 0.9f) cwB++
                if (p != q) println("FLIP t=$t ${f.name}: true $want, plain $p (${"%.2f".format(pc)}) -> blanked $q (${"%.2f".format(qc)})")
            }
            println("BLANK t=$t $name: ${items.size} digits, $changed changed; plain $plain right, blanked $bl right; confident-wrong $cwP -> $cwB")
        }
    }
}
