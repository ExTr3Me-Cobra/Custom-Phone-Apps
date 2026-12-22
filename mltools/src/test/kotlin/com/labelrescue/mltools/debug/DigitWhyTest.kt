package com.labelrescue.mltools.debug

import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.RefNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Why does the Digit Reader misread this saved Digit Crop? WHY = file names in training/real_damaged_test (comma list;
 * WHY_DIR = another folder of Digit Crops named ..._<digit>.png, MODEL = another Digit Reader .lrw).
 * Prints the Digit Crop as text, the model's reading as cut / closer / shifted / five looks, and the nearest real
 * training Digit Crops (pixel distance): any digit, and of the true digit only.
 */
class DigitWhyTest {
    private val n = CharCrop.SIZE
    private fun load(f: File): FloatArray { val bi = ImageIO.read(f); return FloatArray(n * n) { (255 - bi.raster.getSample(it % n, it / n, 0)) / 255f } }
    private fun art(a: FloatArray) = (0 until n).joinToString("\n") { y -> (0 until n).joinToString("") { x -> val v = a[y * n + x]; if (v > 0.66f) "#" else if (v > 0.33f) "+" else if (v > 0.12f) "." else " " } }
    private fun top(p: FloatArray) = p.indices.sortedByDescending { p[it] }.take(3).joinToString(" ") { "$it:${"%.2f".format(p[it])}" }

    @Test fun why() {
        val files = System.getenv("WHY")?.split(","); assumeTrue(files != null)
        val net = RefNet.load(File(System.getenv("MODEL") ?: "../models/digit_classifier.lrw").readBytes()).runner()
        val dir = File(System.getenv("WHY_DIR") ?: "../training/real_damaged_test"); val tr = File("../training/real_crops")
        val train = File(tr, "labels.csv").readLines().drop(1).map { it.split(",") }.map { Triple(it[0], it[1].toInt(), load(File(tr, it[0]))) }
        for (f in files!!) {
            val x = load(File(dir, f)); val truth = f.substringAfterLast("_").substringBefore(".").toInt()
            println("WHY $f (true $truth)\n" + art(x))
            println("WHY as cut: ${top(net.run(x, n, n))} | closer (app): ${top(net.run(CharCrop.closer(x), n, n))}")
            for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 2 to 0, -2 to 0, 0 to 2, 0 to -2))
                println("WHY   moved $dx,$dy: ${top(net.run(CharCrop.closer(DigitModel.shifted(x, dx, dy)), n, n))}")
            fun dist(a: FloatArray, b: FloatArray): Double { var s = 0.0; for (i in a.indices) { val d = a[i] - b[i]; s += d * d }; return s }
            val near = train.map { it to dist(x, it.third) }.sortedBy { it.second }
            println("WHY nearest training Digit Crops: " + near.take(8).joinToString("; ") { "${it.first.first} d=${"%.0f".format(it.second)}" })
            val same = near.filter { it.first.second == truth }
            println("WHY nearest of the true digit: " + same.take(5).joinToString("; ") { "${it.first.first} d=${"%.0f".format(it.second)}" } + " (of ${same.size})")
            println("WHY nearest true-digit training Digit Crop:\n" + art(same[0].first.third))
            println("WHY nearest training Digit Crop of the digit it read:\n" + art(near.first { it.first.second != truth }.first.third))
        }
    }
}
