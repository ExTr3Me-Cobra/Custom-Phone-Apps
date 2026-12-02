package com.labelrescue.mltools.debug

import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** The digit model's reading of each real damaged test digit (MODEL = .lrw, OUT = csv file,prediction,p). */
class DamagedTestPredictTest {
    @Test fun predict() {
        val out = System.getenv("OUT")?.let { File(it) }; assumeTrue(out != null)
        val net = RefNet.load(File(System.getenv("MODEL") ?: "../models/digit_classifier.lrw").readBytes()).runner()
        val dir = File("../training/real_damaged_test")
        val sb = StringBuilder()
        for (row in File(dir, "labels.csv").readLines().drop(1)) {
            val f = row.split(",")[0]
            val bi = ImageIO.read(File(dir, f))
            val x = FloatArray(CharCrop.SIZE * CharCrop.SIZE) { (255 - bi.raster.getSample(it % CharCrop.SIZE, it / CharCrop.SIZE, 0)) / 255f }
            val p = net.run(x, CharCrop.SIZE, CharCrop.SIZE)
            val best = p.indices.maxBy { p[it] }
            sb.append("$f,$best,${"%.2f".format(p[best])}\n")
        }
        out!!.writeText(sb.toString())
    }
}
