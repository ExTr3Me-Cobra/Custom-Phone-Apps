package com.labelrescue.mltools.debug

import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Reads the "model input" tiles of a Digit Cropper flagged sheet (SHEET=<png>) back into 32x32 inputs and runs
 * every digit model in ../models on them (Dec 7: clean 3s read as 8 by the exam model; is the shipped one the same?).
 */
class SheetInputsTest {
    @Test fun run() {
        val path = System.getenv("SHEET"); assumeTrue("SHEET not set", path != null)
        val img = ImageIO.read(File(path!!))
        val cw = 96; val ch = 112; val cols = 10; val sc = 88.0 / CharCrop.SIZE
        val models = File("../models").listFiles { f -> f.name.startsWith("digit_classifier") && f.name.endsWith(".lrw") }!!.sortedBy { it.name }
        val nets = models.map { it.name to RefNet.load(it.readBytes()).runner() }
        val n = (img.width / cw) * (img.height / ch)
        for (i in 1 until n step 2) {
            val x0 = (i % cols) * cw + 4; val y0 = (i / cols) * ch + 4
            if (y0 + 88 > img.height) break
            val inp = FloatArray(CharCrop.SIZE * CharCrop.SIZE) { k ->
                val x = ((k % CharCrop.SIZE + 0.5) * sc).toInt(); val y = ((k / CharCrop.SIZE + 0.5) * sc).toInt()
                (255 - (img.getRGB(x0 + x, y0 + y) and 0xff)) / 255f
            }
            if (inp.sum() < 5f) break
            val reads = nets.joinToString("  ") { (name, net) ->
                val p = net.run(inp, CharCrop.SIZE, CharCrop.SIZE); val b = p.indices.maxBy { p[it] }
                "${name.removePrefix("digit_classifier").removeSuffix(".lrw").ifEmpty { "shipped" }}: $b (${"%.2f".format(p[b])}; 3=${"%.2f".format(p[3])} 5=${"%.2f".format(p[5])})"
            }
            println("tile ${i / 2}: $reads")
        }
    }

    /** Every real Digit Crop (training/real_crops) through every digit model, by digit and train/exam package. */
    @Test fun realCrops() {
        assumeTrue("REALCROPS not set", System.getenv("REALCROPS") != null)
        val dir = File("../training/real_crops")
        val nets = File("../models").listFiles { f -> f.name.startsWith("digit_classifier") && f.name.endsWith(".lrw") }!!.sortedBy { it.name }
            .map { it.name to RefNet.load(it.readBytes()).runner() }
        val tally = java.util.TreeMap<String, IntArray>()
        for (line in File(dir, "labels.csv").readLines().drop(1)) {
            val c = line.split(","); val f = File(dir, c[0]); if (!f.exists()) continue
            val want = c[1].toInt(); val exam = com.labelrescue.mltools.ExamSplit.isExam(c[4])
            val only = System.getenv("TRACKING"); if (only != null && c[4] !in only.split(",")) continue
            val im = ImageIO.read(f)
            val inp = FloatArray(CharCrop.SIZE * CharCrop.SIZE) { k -> (255 - (im.getRGB(k % CharCrop.SIZE, k / CharCrop.SIZE) and 0xff)) / 255f }
            for ((name, net) in nets) {
                val p = net.run(inp, CharCrop.SIZE, CharCrop.SIZE); val b = p.indices.maxBy { p[it] }
                val key = "$name ${if (exam) "exam" else "train"} digit $want"
                if (only != null && b != want) println("MISREAD ${f.name}: $name reads $b (${"%.2f".format(p[b])})")
                tally.getOrPut(key) { IntArray(2) }.let { it[0]++; if (b == want) it[1]++ }
            }
        }
        for ((k, v) in tally) if (k.endsWith(" 3") || k.endsWith(" 5") || k.endsWith(" 8")) println("$k: ${v[1]}/${v[0]} right")
    }
}
